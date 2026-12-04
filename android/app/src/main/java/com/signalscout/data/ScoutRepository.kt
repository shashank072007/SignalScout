package com.signalscout.data

import android.content.Context
import androidx.room.Room
import androidx.room.withTransaction
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import okio.Buffer
import okhttp3.OkHttpClient
import okhttp3.ResponseBody
import retrofit2.HttpException
import retrofit2.Response
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import retrofit2.http.*
import okhttp3.MediaType.Companion.toMediaType
import java.io.IOException
import java.util.concurrent.TimeUnit

interface ScoutApi {
    @Streaming
    @GET("api/regions/download")
    suspend fun download(
        @Query("latitude") lat: Double, @Query("longitude") lon: Double,
        @Query("radius_km") radiusKm: Double, @Query("walking_map") walkingMap: Boolean,
        @Query("demo") demo: Boolean, @Header("If-None-Match") etag: String?,
    ): Response<ResponseBody>

    @POST("api/observations")
    suspend fun send(@Body sample: Observation): Response<Unit>

    @POST("api/observations/batch")
    suspend fun sendBatch(@Body samples: List<Observation>): Response<Unit>
}

class ScoutRepository private constructor(private val context: Context) {
    val settings = Settings(context)
    val json = Json { ignoreUnknownKeys = true }
    private val db = Room.databaseBuilder(context, ScoutDb::class.java, "scout.db").build()
    private val dao = db.dao()
    private val downloads = Mutex()
    val pending = dao.watchPending()
    val regions = dao.watchRegions().map { rows ->
        rows.mapNotNull { row -> runCatching { row to json.decodeFromString<Region>(row.body) }.getOrNull() }
    }.flowOn(Dispatchers.Default)

    private val http = OkHttpClient.Builder().callTimeout(55, TimeUnit.SECONDS)
        .readTimeout(50, TimeUnit.SECONDS)
        .followRedirects(false).followSslRedirects(false).build()

    private fun api(preferences: Preferences) = Retrofit.Builder().baseUrl(preferences.endpoint)
        .client(http).addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
        .build().create(ScoutApi::class.java)

    suspend fun preload(point: Point, demo: Boolean, manual: Boolean,
                        progress: suspend (String) -> Unit): String = downloads.withLock {
        val pref = settings.read()
        // Snap nearby fixes to the same region to avoid overlapping downloads and improve ETag reuse.
        val walkingMap = !demo && manual
        val (lat, lon) = when {
            demo -> demoPoint
            walkingMap -> Point(kotlin.math.round(point.lat * 500) / 500, kotlin.math.round(point.lon * 500) / 500)
            else -> point.preloadCenter()
        }
        val radius = if (demo) 5.0 else OFFLINE_SEARCH_KM
        val key = if (demo) "true:$lat:$lon" else "$walkingMap:$radius:$lat:$lon"
        val old = dao.region(key)
        val now = System.currentTimeMillis()
        if (!manual && old != null && now - old.checkedAt < DAY) return@withLock "Region current"
        if (walkingMap) progress("Fetching nearby walking paths")
        val response = api(pref).download(lat, lon, radius, walkingMap, demo, old?.etag)
        val replacement = if (response.code() == 304 && old != null) {
            response.errorBody()?.close()
            old.copy(checkedAt = now)
        } else {
            if (!response.isSuccessful) {
                response.errorBody()?.close()
                throw HttpException(response)
            }
            val maximum = minOf(pref.limitMb * 1024L * 1024, 4 * 1024 * 1024L)
            val body = requireNotNull(response.body()).use {
                val source = it.source()
                val chunks = Buffer()
                val length = it.contentLength()
                var reported = -1L
                while (source.read(chunks, 32_768) != -1L) {
                    if (chunks.size > maximum) throw IOException("Region exceeds download limit")
                    val kilobytes = chunks.size / 1024
                    if (kilobytes / 64 != reported) {
                        reported = kilobytes / 64
                        progress(if (length > 0) "Downloading ${chunks.size * 100 / length}%"
                            else "Downloading $kilobytes KB")
                    }
                }
                chunks.readUtf8()
            }
            val region = json.decodeFromString<Region>(body)
            if (region.schema_version != 1 || region.synthetic != demo ||
                region.nodes.any { it.size != 2 } ||
                region.edges.any { it.size != 2 || it.any { node -> node !in region.nodes.indices } }) {
                throw IOException("Unsupported region package")
            }
            CachedRegion(key, body, response.headers()["ETag"], now, body.toByteArray().size.toLong())
        }
        db.withTransaction {
            if (settings.read().endpoint != pref.endpoint) return@withTransaction
            dao.store(replacement)
            trimRows(settings.read().limitMb)
        }
        if (response.code() == 304) "Region already current" else "Region saved"
    }

    suspend fun trim(limitMb: Int) = db.withTransaction { trimRows(limitMb) }

    private suspend fun trimRows(limitMb: Int) {
        var bytes = 0L
        val excess = dao.regions().filter { row ->
            val fits = bytes + row.bytes <= limitMb * 1024L * 1024
            if (fits) bytes += row.bytes
            !fits
        }
        if (excess.isNotEmpty()) dao.remove(excess.map { it.key })
    }

    suspend fun save(sample: Observation) {
        if (settings.read().contribute) {
            dao.enqueue(PendingSample(sample.id, json.encodeToString(Observation.serializer(), sample), System.currentTimeMillis()))
        }
    }

    suspend fun sync() {
        val pref = settings.read()
        if (!pref.contribute) return
        expireSamples()
        while (settings.read().let { it.contribute && it.endpoint == pref.endpoint }) {
            val batch = dao.nextBatch(50)
            if (batch.isEmpty()) return
            val decoded = batch.mapNotNull { row ->
                runCatching { row to json.decodeFromString<Observation>(row.body) }.getOrNull()
            }
            if (decoded.isEmpty()) {
                dao.sentBatch(batch.map { it.id })
                continue
            }
            val response = api(pref).sendBatch(decoded.map { it.second })
            response.errorBody()?.close()
            when {
                response.isSuccessful -> dao.sentBatch(batch.map { it.id })
                response.code() == 422 -> {
                    // Fall back to individual sends so one rejected sample does not block valid ones.
                    for ((row, obs) in decoded) {
                        val single = api(pref).send(obs)
                        single.errorBody()?.close()
                        if (single.isSuccessful || single.code() == 422) dao.sent(row.id)
                        else throw HttpException(single)
                    }
                }
                else -> throw HttpException(response)
            }
        }
    }

    suspend fun clearCache() = downloads.withLock { dao.clearRegions() }
    suspend fun clearSamples() = dao.clearPending()
    suspend fun expireSamples() = dao.expire(System.currentTimeMillis() - 30 * DAY)

    suspend fun loadBundledDemo() = downloads.withLock {
        val data = context.assets.open("demo-region.json").bufferedReader().use { it.readText() }
        val region = json.decodeFromString<Region>(data)
        val now = System.currentTimeMillis()
        fun shift(utc: String): String {
            val hours = utc.substring(11, 13).toInt()
            return iso(now - (24 - hours) * 3_600_000L)
        }
        val fresh = region.copy(
            cells = region.cells.map { it.copy(observed_at = shift(it.observed_at)) },
            observations = region.observations.map { it.copy(observed_at = shift(it.observed_at)) },
        )
        val body = json.encodeToString(Region.serializer(), fresh)
        db.withTransaction {
            dao.store(CachedRegion("true:${demoPoint.lat}:${demoPoint.lon}", body, null,
                now, body.toByteArray().size.toLong()))
            trimRows(settings.read().limitMb)
        }
    }

    companion object {
        @Volatile private var instance: ScoutRepository? = null
        fun get(context: Context): ScoutRepository = instance ?: synchronized(this) {
            instance ?: ScoutRepository(context.applicationContext).also { instance = it }
        }
    }
}
