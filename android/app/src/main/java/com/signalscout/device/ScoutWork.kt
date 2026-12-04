package com.signalscout.device

import android.content.Context
import androidx.work.*
import com.signalscout.data.Point
import com.signalscout.data.ScoutRepository
import kotlinx.coroutines.CancellationException
import retrofit2.HttpException
import java.util.concurrent.TimeUnit

object ScoutWork {
    const val TAG = "regional-download"
    private const val SYNC = "sync"

    fun schedule(context: Context) {
        val pref = ScoutRepository.get(context).settings.read()
        val wm = WorkManager.getInstance(context)
        if (!pref.contribute) {
            wm.cancelUniqueWork(SYNC)
            wm.cancelUniqueWork("sync-periodic")
            return
        }
        wm.enqueueUniquePeriodicWork("sync-periodic", ExistingPeriodicWorkPolicy.UPDATE,
            PeriodicWorkRequestBuilder<ScoutWorker>(30, TimeUnit.MINUTES)
                .setConstraints(constraints(pref.wifi)).build())
        wm.enqueueUniqueWork(SYNC, ExistingWorkPolicy.KEEP,
            OneTimeWorkRequestBuilder<ScoutWorker>().setConstraints(constraints(pref.wifi)).build())
    }

    fun preload(context: Context, point: Point, demo: Boolean, manual: Boolean) {
        val pref = ScoutRepository.get(context).settings.read()
        val key = if (manual) "manual-preload" else "auto-preload"
        WorkManager.getInstance(context).enqueueUniqueWork(key,
            if (manual) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP,
            OneTimeWorkRequestBuilder<ScoutWorker>()
                .addTag(TAG).setConstraints(constraints(pref.wifi))
                .setInputData(workDataOf("lat" to point.lat, "lon" to point.lon, "demo" to demo, "manual" to manual))
                .build())
    }

    private fun constraints(wifi: Boolean) = Constraints.Builder()
        .setRequiredNetworkType(if (wifi) NetworkType.UNMETERED else NetworkType.CONNECTED)
        .build()
}

class ScoutWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        val repo = ScoutRepository.get(applicationContext)
        val region = inputData.hasKeyWithValueOfType<Double>("lat")
        val manual = inputData.getBoolean("manual", false)
        val pref = repo.settings.read()
        if (region && !manual && !pref.auto) return Result.success()
        if (pref.wifi && !link(applicationContext).wifi) return Result.retry()
        return try {
            if (region) {
                setProgress(workDataOf("stage" to "Checking for updated data"))
                val message = repo.preload(Point(inputData.getDouble("lat", 0.0),
                    inputData.getDouble("lon", 0.0)), inputData.getBoolean("demo", false), manual) {
                    setProgress(workDataOf("stage" to it))
                }
                Result.success(workDataOf("stage" to message, "finished" to System.currentTimeMillis()))
            } else {
                repo.sync()
                Result.success()
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            val code = (failure as? HttpException)?.code()
            if (runAttemptCount < 3 && (code == null || code >= 500 || code == 429)) Result.retry()
            else Result.failure(workDataOf("finished" to System.currentTimeMillis(),
                "stage" to if (code == null) "Download or sync unavailable" else "Server returned HTTP $code"))
        }
    }
}
