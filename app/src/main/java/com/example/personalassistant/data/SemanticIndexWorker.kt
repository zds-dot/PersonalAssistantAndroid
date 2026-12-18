package com.example.personalassistant.data

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.example.personalassistant.semantic.OnnxEmbeddingEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Background job that builds the semantic (vector) index for the resource library.
 * Runs only when the embedding model has been imported into app storage.
 */
class SemanticIndexWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        try {
            val db = androidx.room.Room.databaseBuilder(applicationContext, AssistantDatabase::class.java, "assistant-assets.db")
                .addMigrations(assetChunksMigration, visualDescriptionMigration)
                .build()
            val engine = OnnxEmbeddingEngine(applicationContext)
            if (!engine.isModelPresent()) return@withContext Result.success()
            val searchEngine = SemanticSearchEngine(applicationContext, db.semanticDao(), engine)
            val limit = inputData.getInt(KEY_LIMIT, 400)
            val n = searchEngine.indexPending(limit)
            searchEngine.pruneStale()
            engine.close()
            Result.success(workDataOf(KEY_INDEXED to n))
        } catch (t: Throwable) {
            Result.retry()
        }
    }

    companion object {
        const val UNIQUE_WORK = "asset-semantic-index"
        const val KEY_LIMIT = "limit"
        const val KEY_INDEXED = "indexed"

        fun enqueue(context: Context, limit: Int = 400) {
            val request = OneTimeWorkRequestBuilder<SemanticIndexWorker>()
                .setInputData(workDataOf(KEY_LIMIT to limit))
                .build()
            // OCR can finish while an older index job is still running. APPEND_OR_REPLACE
            // guarantees a fresh pass is queued instead of silently dropping the OCR results.
            WorkManager.getInstance(context).enqueueUniqueWork(UNIQUE_WORK, ExistingWorkPolicy.APPEND_OR_REPLACE, request)
        }

        fun cancel(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(UNIQUE_WORK)
        }
    }
}
