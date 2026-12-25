package com.example.personalassistant.data

import android.content.Context
import android.util.Log
import androidx.room.Room
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.example.personalassistant.semantic.ImageTextRecognizer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Reads image text locally after the user starts image indexing.
 * Runs in bounded batches so memory/heat stay controlled; can be chained by re-enqueue.
 */
class ImageOcrWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        if (!inputData.getBoolean(KEY_API_REQUEST, false)) return@withContext Result.success()
        val database = Room.databaseBuilder(applicationContext, AssistantDatabase::class.java, "assistant-assets.db")
            .enableMultiInstanceInvalidation()
            .addMigrations(splitOfficeMigration, sourceFolderMigration, imageLabelsMigration, imageDescriptionMigration, searchableTextMigration, assetChunksMigration, visualDescriptionMigration)
            .build()
        val recognizer = ImageTextRecognizer(applicationContext)
        try {
            val dao = database.assetDao()
            val selectedIds = inputData.getLongArray(KEY_ASSET_IDS)?.distinct()?.toList().orEmpty()
            val allPending = inputData.getBoolean(KEY_ALL_PENDING, false)
            val deadline = System.currentTimeMillis() + TIME_BUDGET_MS
            val failed = mutableSetOf<Long>()
            var recognized = 0
            var withText = 0
            // Keep pulling batches within this run; don't rely on WorkManager re-enqueue chaining.
            while (!isStopped && System.currentTimeMillis() < deadline) {
                val pending = when {
                    allPending -> dao.getPendingImageIndexes(DEFAULT_BATCH + failed.size)
                    selectedIds.isEmpty() -> dao.imagesNeedingOcr(DEFAULT_BATCH + failed.size)
                    else -> dao.imagesNeedingOcrByIds(selectedIds, DEFAULT_BATCH + failed.size)
                }.filterNot { it.id in failed }
                if (pending.isEmpty()) break
                for (asset in pending) {
                    if (isStopped || System.currentTimeMillis() >= deadline) break
                    val description = try {
                        val uri = android.net.Uri.parse(asset.uri)
                        suspend fun read(bitmap: android.graphics.Bitmap): String = try {
                            cn.zds.pocketledger.readLocalScreen(bitmap)
                        } finally {
                            bitmap.recycle()
                        }
                        if (asset.category == "VIDEO") {
                            val captions = linkedSetOf<String>()
                            for (frame in loadIndexVideoFrames(applicationContext, uri)) {
                                val bitmap = android.graphics.BitmapFactory.decodeByteArray(frame, 0, frame.size)
                                    ?: throw java.io.IOException("无法解码视频帧")
                                val text = read(bitmap).trim()
                                if (text.isNotEmpty()) captions.add(text)
                            }
                            captions.joinToString("\n")
                        } else {
                            read(recognizer.decodeDownscaled(applicationContext, uri, 2048)
                                ?: throw java.io.IOException("图片无法解码"))
                        }
                    } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                    catch (e: Exception) {
                        Log.w(TAG, "Cannot read image id=${asset.id}", e)
                        failed.add(asset.id)
                        continue
                    }
                    if (description.isNotBlank()) withText++
                    dao.updateImageIndex(asset.id, description, maxOf(asset.modifiedAt, System.currentTimeMillis()))
                    recognized++
                }
                Log.i(TAG, "OCR progress: $recognized images ($withText had text)")
            }
            Log.i(TAG, "OCR run done: $recognized images ($withText had text)")
            val remaining = when {
                allPending -> dao.countPendingImageIndexes()
                selectedIds.isEmpty() -> dao.countImagesNeedingOcr()
                else -> dao.countImagesNeedingOcrByIds(selectedIds)
            }
            // Re-enqueue ourselves only if there is more work. APPEND avoids KEEP dropping it
            // while this run is still marked active.
            if (!isStopped && remaining > failed.size) enqueueContinue(applicationContext, selectedIds, allPending)
            Result.success(workDataOf(KEY_RECOGNIZED to recognized, KEY_REMAINING to remaining))
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (t: Throwable) {
            Log.e(TAG, "OCR worker failed: ${t.message}", t)
            Result.retry()
        } finally {
            database.close()
        }
    }

    companion object {
        const val TAG = "AssistantImageOcr"
        const val UNIQUE_WORK = "image-ocr-index"
        const val KEY_LIMIT = "limit"
        const val KEY_ASSET_IDS = "assetIds"
        const val KEY_ALL_PENDING = "allPending"
        private const val KEY_API_REQUEST = "apiRequest"
        const val KEY_RECOGNIZED = "recognized"
        const val KEY_REMAINING = "remaining"
        const val DEFAULT_BATCH = 40
        const val TIME_BUDGET_MS = 6 * 60 * 1000L

        fun enqueue(context: Context, limit: Int = DEFAULT_BATCH, assetIds: List<Long>? = null) {
            val data = if (assetIds.isNullOrEmpty()) workDataOf(KEY_API_REQUEST to true, KEY_LIMIT to limit)
                else workDataOf(KEY_API_REQUEST to true, KEY_LIMIT to limit, KEY_ASSET_IDS to assetIds.distinct().toLongArray())
            val request = OneTimeWorkRequestBuilder<ImageOcrWorker>().setInputData(data).build()
            // A targeted batch must queue behind any running OCR pass instead of being dropped by KEEP.
            val policy = if (assetIds.isNullOrEmpty()) ExistingWorkPolicy.KEEP else ExistingWorkPolicy.APPEND_OR_REPLACE
            WorkManager.getInstance(context).enqueueUniqueWork(UNIQUE_WORK, policy, request)
        }

        fun enqueueAllPending(context: Context) {
            val request = OneTimeWorkRequestBuilder<ImageOcrWorker>()
                .setInputData(workDataOf(KEY_API_REQUEST to true, KEY_ALL_PENDING to true))
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(UNIQUE_WORK, ExistingWorkPolicy.APPEND_OR_REPLACE, request)
        }

        internal fun enqueueContinue(context: Context, assetIds: List<Long> = emptyList(), allPending: Boolean = false) {
            val data = when {
                allPending -> workDataOf(KEY_API_REQUEST to true, KEY_ALL_PENDING to true)
                assetIds.isNotEmpty() -> workDataOf(KEY_API_REQUEST to true, KEY_ASSET_IDS to assetIds.toLongArray())
                else -> workDataOf(KEY_API_REQUEST to true)
            }
            val request = OneTimeWorkRequestBuilder<ImageOcrWorker>().setInputData(data).build()
            WorkManager.getInstance(context).enqueueUniqueWork(UNIQUE_WORK, ExistingWorkPolicy.APPEND, request)
        }

        fun cancel(context: Context) = WorkManager.getInstance(context).cancelUniqueWork(UNIQUE_WORK)
    }
}
