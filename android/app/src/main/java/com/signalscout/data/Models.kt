package com.signalscout.data

import kotlinx.serialization.Serializable
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.PriorityQueue
import java.util.TimeZone
import kotlin.math.*

const val DAY = 86_400_000L
val demoPoint = Point(12.9082569, 77.5665571)

data class Point(val lat: Double, val lon: Double) {
    fun distance(other: Point): Double {
        val a = sin(Math.toRadians(other.lat - lat) / 2).pow(2) +
            cos(Math.toRadians(lat)) * cos(Math.toRadians(other.lat)) *
            sin(Math.toRadians(other.lon - lon) / 2).pow(2)
        return 12742 * asin(sqrt(a.coerceIn(0.0, 1.0)))
    }

    fun bearingTo(other: Point): Double {
        val from = Math.toRadians(lat)
        val to = Math.toRadians(other.lat)
        val longitudeDelta = Math.toRadians(other.lon - lon)
        return (Math.toDegrees(atan2(sin(longitudeDelta) * cos(to),
            cos(from) * sin(to) - sin(from) * cos(to) * cos(longitudeDelta))) + 360) % 360
    }

    fun offset(distanceKm: Double, bearing: Double): Point {
        val angular = distanceKm / 6371
        val from = Math.toRadians(lat)
        val direction = Math.toRadians(bearing)
        val to = asin((sin(from) * cos(angular) + cos(from) * sin(angular) * cos(direction)).coerceIn(-1.0, 1.0))
        val delta = atan2(sin(direction) * sin(angular) * cos(from), cos(angular) - sin(from) * sin(to))
        return Point(Math.toDegrees(to), (lon + Math.toDegrees(delta) + 540) % 360 - 180)
    }

    fun preloadCenter() = Point(round(lat * 40) / 40, round(lon * 40) / 40)
}

private fun utcFormat() = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US).apply {
    timeZone = TimeZone.getTimeZone("UTC")
}

fun iso(time: Long) = utcFormat().format(Date(time)) + "Z"
fun ageDays(utc: String): Double = runCatching {
    (System.currentTimeMillis() - requireNotNull(utcFormat().parse(utc.take(19))).time) / DAY.toDouble()
}.getOrDefault(Double.POSITIVE_INFINITY).coerceAtLeast(0.0)

@Serializable
data class Observation(
    val id: String, val latitude: Double, val longitude: Double, val operator: String,
    val technology: String, val dbm: Int? = null, val accuracy_m: Float, val observed_at: String,
)

@Serializable
data class Cell(
    val id: String, val latitude: Double, val longitude: Double, val operator: String,
    val score: Int?, val confidence: String, val count: Int, val observed_at: String,
    val mean_dbm: Int?,
) {
    val point get() = Point(latitude, longitude)
}

@Serializable
data class Region(
    val schema_version: Int, val synthetic: Boolean, val latitude: Double, val longitude: Double,
    val radius_km: Double, val cells: List<Cell>, val observations: List<Observation>,
    val nodes: List<List<Double>>, val edges: List<List<Int>>,
) {
    val center get() = Point(latitude, longitude)
    val roads get() = nodes.map { Point(it[0], it[1]) }
}

data class Candidate(val cell: Cell, val distance: Double)

const val OFFLINE_SEARCH_KM = 1.0

fun nearestStrongSignal(cells: List<Cell>, origin: Point, operator: String): Candidate? =
    cells.asSequence()
        .filter { it.operator.equals(operator, ignoreCase = true) }
        .filter { (it.score ?: 0) >= 65 && it.count >= 3 && ageDays(it.observed_at) <= 7 }
        .map { Candidate(it, origin.distance(it.point)) }
        .filter { it.distance <= OFFLINE_SEARCH_KM }
        .minWithOrNull(compareBy<Candidate> { it.distance }.thenByDescending { it.cell.score })

fun recommend(cells: List<Cell>, origin: Point?, operator: String?): List<Candidate> {
    if (origin == null) return emptyList()
    return cells.asSequence()
        .filter { (operator == null || it.operator == operator) && (it.score ?: 0) >= 45 && ageDays(it.observed_at) <= 30 }
        .map { Candidate(it, origin.distance(it.point)) }.filter { it.distance <= 5 }
        .sortedByDescending {
            (it.cell.score ?: 0) - 6 * it.distance - ageDays(it.cell.observed_at) +
                if (it.cell.confidence == "higher") 8 else 0
        }.take(20).toList()
}

/** Offline walking route. Both endpoints must be close to mapped paths. */
fun route(region: Region?, start: Point?, end: Point?): List<Point> {
    if (region == null || start == null || end == null) return emptyList()
    val nodes = region.roads
    val first = nodes.indices.minByOrNull { nodes[it].distance(start) } ?: return emptyList()
    val last = nodes.indices.minByOrNull { nodes[it].distance(end) } ?: return emptyList()
    if (nodes[first].distance(start) > 0.025 || nodes[last].distance(end) > 0.045 || first == last) return emptyList()
    val costs = MutableList(nodes.size) { Double.POSITIVE_INFINITY }
    val previous = MutableList(nodes.size) { -1 }
    val links = List(nodes.size) { mutableListOf<Int>() }
    for ((a, b) in region.edges) {
        links[a].add(b)
        links[b].add(a)
    }
    val pending = PriorityQueue(compareBy<Pair<Int, Double>> { it.second })
    costs[first] = 0.0
    pending.add(first to 0.0)
    while (pending.isNotEmpty()) {
        val (current, distance) = pending.remove()
        if (distance != costs[current]) continue
        if (current == last) break
        for (next in links[current]) {
            val cost = distance + nodes[current].distance(nodes[next])
            if (cost < costs[next]) {
                costs[next] = cost
                previous[next] = current
                pending.add(next to cost)
            }
        }
    }
    if (!costs[last].isFinite()) return emptyList()
    return generateSequence(last) { previous[it].takeIf { parent -> parent >= 0 } }
        .map { nodes[it] }.toList().asReversed()
}
