package com.example.personalassistant.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.room.Room
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.example.personalassistant.inference.CompatibleApiClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream

/** Creates searchable, local visual captions through the configured InferWay Qwen 35B channel. */
class VisionImageIndexWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val database = Room.databaseBuilder(applicationContext, AssistantDatabase::class.java, "assistant-assets.db")
            .addMigrations(splitOfficeMigration, sourceFolderMigration, imageLabelsMigration, imageDescriptionMigration, searchableTextMigration, assetChunksMigration, visualDescriptionMigration)
            .build()
        try {
            val api = CompatibleApiClient(applicationContext)
            check(api.hasInferWayQwen35BChannel()) { "尚未配置 InferWay 的 Qwen 35B 渠道和 API Key；图片画面识别不会改用其他模型。" }
            val dao = database.assetDao()
            val ids = inputData.getLongArray(KEY_ASSET_IDS)?.distinct()?.toList().orEmpty()
            check(ids.isNotEmpty()) { "请先选择要用于试验的图片。不会自动扫描整个图库。" }
            check(ids.size <= MAX_SELECTED_IMAGES) { "一次最多选择 $MAX_SELECTED_IMAGES 张试验图片。" }
            val batch = dao.getPendingVisualIndexesForIds(ids, BATCH_SIZE)
            if (batch.isEmpty()) return@withContext Result.success(workDataOf(KEY_REMAINING to 0, KEY_DONE to ids.size))
            var completed = 0
            for (asset in batch) {
                if (isStopped) break
                setProgress(workDataOf(KEY_PROGRESS to completed, KEY_TOTAL to batch.size, KEY_REMAINING to dao.countPendingVisualIndexes()))
                val jpeg = try { loadJpeg(Uri.parse(asset.uri)) } catch (e: Exception) {
                    throw IllegalStateException("读取图片“${asset.displayName}”失败：原图可能已移动，或系统读取授权已失效。请重新扫描媒体库后重试。", e)
                }
                val description = api.describeImageWithInferWayQwen35B(jpeg)
                dao.updateVisualIndex(asset.id, description.take(MAX_DESCRIPTION_CHARS), System.currentTimeMillis())
                completed++
            }
            SemanticIndexWorker.enqueue(applicationContext)
            val remaining = dao.countPendingVisualIndexesForIds(ids)
            if (!isStopped && remaining > 0) enqueueContinue(applicationContext, ids)
            Result.success(workDataOf(KEY_DONE to (ids.size - remaining).coerceAtLeast(0), KEY_REMAINING to remaining, KEY_BATCH_DONE to completed))
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(workDataOf(KEY_ERROR to (e.message ?: "图片画面识别失败"), KEY_REMAINING to runCatching { database.assetDao().countPendingVisualIndexes() }.getOrDefault(-1)))
        } finally { database.close() }
    }

    private fun loadJpeg(uri: Uri): ByteArray {
        val resolver = applicationContext.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        val boundsInput = resolver.openInputStream(uri) ?: error("无法读取图片")
        boundsInput.use { BitmapFactory.decodeStream(it, null, bounds) }
        require(bounds.outWidth > 0 && bounds.outHeight > 0) { "图片格式无法读取" }
        var sample = 1
        while (bounds.outWidth / sample > MAX_EDGE * 2 || bounds.outHeight / sample > MAX_EDGE * 2) sample *= 2
        val options = BitmapFactory.Options().apply { inSampleSize = sample; inPreferredConfig = Bitmap.Config.RGB_565 }
        val decoded = resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
            ?: error("无法解码图片")
        val scaled = if (maxOf(decoded.width, decoded.height) > MAX_EDGE) {
            val ratio = MAX_EDGE.toFloat() / maxOf(decoded.width, decoded.height)
            Bitmap.createScaledBitmap(decoded, (decoded.width * ratio).toInt().coerceAtLeast(1), (decoded.height * ratio).toInt().coerceAtLeast(1), true)
        } else decoded
        return try {
            ByteArrayOutputStream().use { out ->
                check(scaled.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)) { "图片压缩失败" }
                out.toByteArray()
            }
        } finally {
            if (scaled !== decoded) scaled.recycle()
            decoded.recycle()
        }
    }

    companion object {
        const val UNIQUE_WORK = "image-visual-caption-index"
        const val KEY_PROGRESS = "progress"
        const val KEY_ASSET_IDS = "assetIds"
        const val KEY_TOTAL = "total"
        const val KEY_DONE = "done"
        const val KEY_REMAINING = "remaining"
        const val KEY_BATCH_DONE = "batchDone"
        const val KEY_ERROR = "error"
        private const val BATCH_SIZE = 8
        const val MAX_SELECTED_IMAGES = 100
        private const val MAX_EDGE = 1152
        private const val JPEG_QUALITY = 78
        private const val MAX_DESCRIPTION_CHARS = 1200

        fun enqueue(context: Context, assetIds: List<Long>) {
            require(assetIds.isNotEmpty()) { "请先选择至少一张图片" }
            val request = OneTimeWorkRequestBuilder<VisionImageIndexWorker>()
                .setInputData(workDataOf(KEY_ASSET_IDS to assetIds.distinct().toLongArray()))
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(UNIQUE_WORK, ExistingWorkPolicy.APPEND_OR_REPLACE, request)
        }

        private fun enqueueContinue(context: Context, assetIds: List<Long>) {
            val request = OneTimeWorkRequestBuilder<VisionImageIndexWorker>()
                .setInputData(workDataOf(KEY_ASSET_IDS to assetIds.toLongArray()))
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(UNIQUE_WORK, ExistingWorkPolicy.APPEND_OR_REPLACE, request)
        }

        fun cancel(context: Context) = WorkManager.getInstance(context).cancelUniqueWork(UNIQUE_WORK)
    }
}
