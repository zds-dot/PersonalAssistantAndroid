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
 * Background worker that reads text out of screenshots/photos with on-device OCR and
 * stores it in imageDescription, making images searchable by meaning via the semantic index.
 * Runs in bounded batches so memory/heat stay controlled; can be chained by re-enqueue.
 */
class ImageOcrWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val database = Room.databaseBuilder(applicationContext, AssistantDatabase::class.java, "assistant-assets.db")
            .addMigrations(splitOfficeMigration, sourceFolderMigration, imageLabelsMigration, imageDescriptionMigration, searchableTextMigration, assetChunksMigration, visualDescriptionMigration)
            .build()
        val recognizer = ImageTextRecognizer()
        try {
            val dao = database.assetDao()
            val deadline = System.currentTimeMillis() + TIME_BUDGET_MS
            var recognized = 0
            var withText = 0
            // Keep pulling batches within this run; don't rely on WorkManager re-enqueue chaining.
            while (!isStopped && System.currentTimeMillis() < deadline) {
                val pending = dao.imagesNeedingOcr(DEFAULT_BATCH)
                if (pending.isEmpty()) break
                for (asset in pending) {
                    if (isStopped || System.currentTimeMillis() >= deadline) break
                    val ocr = recognizer.recognize(applicationContext, asset.uri)
                    val description = when {
                        ocr.isNotBlank() -> { withText++; ocr }
                        else -> fallbackFromFolder(asset) // photo with no text: use Chinese folder name
                    }
                    dao.updateImageIndex(asset.id, description, System.currentTimeMillis())
                    recognized++
                }
                Log.i(TAG, "OCR progress: $recognized images ($withText had text)")
            }
            Log.i(TAG, "OCR run done: $recognized images ($withText had text)")
            // Feed freshly-read descriptions into the semantic vector index.
            SemanticIndexWorker.enqueue(applicationContext)
            val remaining = dao.countImagesNeedingOcr()
            // Re-enqueue ourselves only if there is more work. APPEND avoids KEEP dropping it
            // while this run is still marked active.
            if (!isStopped && remaining > 0) enqueueContinue(applicationContext)
            Result.success(workDataOf(KEY_RECOGNIZED to recognized, KEY_REMAINING to remaining))
        } catch (t: Throwable) {
            Log.e(TAG, "OCR worker failed: ${t.message}", t)
            Result.retry()
        } finally {
            recognizer.close()
            database.close()
        }
    }

    /** For photos without readable text, derive a Chinese description from the folder path, e.g. A4古装汉服古风图片. */
    private fun fallbackFromFolder(asset: Asset): String {
        val folder = asset.sourceFolder.orEmpty()
        val leaf = folder.trimEnd('/').substringAfterLast('/')
        val cleaned = leaf.replace(Regex("^\\d{4}[_-]?\\d{2}[_-]?\\d{2}"), "")
            .replace(Regex("^\\d+"), "")
            .replace(Regex("[._\\-]+"), " ")
            .trim()
        // Only use it when it carries Chinese characters (meaningful category), else leave blank.
        return if (cleaned.length >= 2 && cleaned.any { it.code in 0x4E00..0x9FFF }) "图片分类：$cleaned" else ""
    }

    companion object {
        const val TAG = "AssistantImageOcr"
        const val UNIQUE_WORK = "image-ocr-index"
        const val KEY_LIMIT = "limit"
        const val KEY_RECOGNIZED = "recognized"
        const val KEY_REMAINING = "remaining"
        const val DEFAULT_BATCH = 40
        const val TIME_BUDGET_MS = 6 * 60 * 1000L

        fun enqueue(context: Context, limit: Int = DEFAULT_BATCH) {
            val request = OneTimeWorkRequestBuilder<ImageOcrWorker>()
                .setInputData(workDataOf(KEY_LIMIT to limit))
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(UNIQUE_WORK, ExistingWorkPolicy.KEEP, request)
        }

        internal fun enqueueContinue(context: Context) {
            val request = OneTimeWorkRequestBuilder<ImageOcrWorker>().build()
            WorkManager.getInstance(context).enqueueUniqueWork(UNIQUE_WORK, ExistingWorkPolicy.APPEND, request)
        }

        fun cancel(context: Context) = WorkManager.getInstance(context).cancelUniqueWork(UNIQUE_WORK)
    }
}
