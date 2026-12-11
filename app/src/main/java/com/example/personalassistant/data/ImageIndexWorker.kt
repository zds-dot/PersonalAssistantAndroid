package com.example.personalassistant.data

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkManager
import androidx.work.WorkerParameters

/**
 * Local image inference is intentionally disabled in the API-only build.
 * Keep the worker class name so any WorkManager job persisted by an older APK
 * is safely completed instead of trying to load the removed local model.
 */
object ImageIndexScheduler {
    private const val UNIQUE_WORK = "asset-image-content-index"

    fun enqueue(context: Context) = Unit
    fun restart(context: Context) = pause(context)
    fun pause(context: Context) { WorkManager.getInstance(context).cancelUniqueWork(UNIQUE_WORK) }
    internal fun enqueueContinuation(context: Context) = Unit
    internal fun enqueueCoolingResume(context: Context) = Unit
}

class ImageIndexWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result = Result.success()
}
