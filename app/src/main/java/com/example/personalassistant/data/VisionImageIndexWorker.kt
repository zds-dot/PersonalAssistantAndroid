package com.example.personalassistant.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.media.MediaMetadataRetriever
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

/** Creates searchable visual captions through the API channel active in the chat screen. */
class VisionImageIndexWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val database = Room.databaseBuilder(applicationContext, AssistantDatabase::class.java, "assistant-assets.db")
            .addMigrations(splitOfficeMigration, sourceFolderMigration, imageLabelsMigration, imageDescriptionMigration, searchableTextMigration, assetChunksMigration, visualDescriptionMigration)
            .build()
        try {
            val api = CompatibleApiClient(applicationContext)
            val channelId = inputData.getString(KEY_CHANNEL_ID).orEmpty()
            check(channelId.isNotBlank()) { "没有记录当前聊天 API 渠道，请重新启动图片索引。" }
            val channel = api.channels().firstOrNull { it.id == channelId }
                ?: error("图片索引使用的聊天 API 渠道已不存在。")
            val dao = database.assetDao()
            val ids = inputData.getLongArray(KEY_ASSET_IDS)?.distinct()?.toList().orEmpty()
            val allPending = inputData.getBoolean(KEY_ALL_PENDING, false)
            check(ids.isNotEmpty() || allPending) { "请先选择要索引的图片或视频。" }
            if (!allPending) check(ids.size <= MAX_SELECTED_IMAGES) { "一次最多选择 $MAX_SELECTED_IMAGES 个图片或视频。" }
            val batch = if (allPending) dao.getPendingVisualIndexes(BATCH_SIZE) else dao.getPendingVisualIndexesForIds(ids, BATCH_SIZE)
            if (batch.isEmpty()) return@withContext Result.success(workDataOf(KEY_REMAINING to 0, KEY_DONE to ids.size))
            var completed = 0
            for (asset in batch) {
                if (isStopped) break
                setProgress(workDataOf(KEY_PROGRESS to completed, KEY_TOTAL to batch.size, KEY_REMAINING to dao.countPendingVisualIndexes()))
                val frames = try {
                    if (asset.category == AssetCategory.VIDEO.name) loadVideoFrames(Uri.parse(asset.uri)) else listOf(loadJpeg(Uri.parse(asset.uri)))
                } catch (e: Exception) {
                    throw IllegalStateException("读取媒体“${asset.displayName}”失败：源文件可能已移动，或系统读取授权已失效。请重新扫描媒体库后重试。", e)
                }
                val description = if (asset.category == AssetCategory.VIDEO.name) api.describeVideoFramesWithChannel(frames, channelId)
                    else api.describeImageWithChannel(frames.single(), channelId)
                dao.updateVisualIndex(asset.id, description.take(MAX_DESCRIPTION_CHARS), System.currentTimeMillis())
                completed++
            }
            SemanticIndexWorker.enqueue(applicationContext)
            val remaining = if (allPending) dao.countPendingVisualIndexes() else dao.countPendingVisualIndexesForIds(ids)
            if (!isStopped && remaining > 0) enqueueContinue(applicationContext, ids, allPending, channelId)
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

    private fun loadVideoFrames(uri: Uri): List<ByteArray> {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(applicationContext, uri)
            val duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()?.coerceAtLeast(1L)
                ?: error("无法读取视频时长")
            val count = 5
            return (0 until count).mapNotNull { index ->
                val timeMs = duration * index / (count - 1)
                val frame = retriever.getScaledFrameAtTime(timeMs * 1_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, MAX_EDGE, MAX_EDGE) ?: return@mapNotNull null
                try { ByteArrayOutputStream().use { out -> if (frame.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)) out.toByteArray() else null } }
                finally { frame.recycle() }
            }.also { check(it.isNotEmpty()) { "视频中没有可读取的关键帧" } }
        } finally { runCatching { retriever.release() } }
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
        const val KEY_ALL_PENDING = "allPending"
        const val KEY_CHANNEL_ID = "channelId"
        private const val BATCH_SIZE = 8
        const val MAX_SELECTED_IMAGES = 100
        private const val MAX_EDGE = 1152
        private const val JPEG_QUALITY = 78
        private const val MAX_DESCRIPTION_CHARS = 1200

        fun enqueue(context: Context, assetIds: List<Long>, channelId: String) {
            require(assetIds.isNotEmpty()) { "请先选择至少一张图片" }
            val request = OneTimeWorkRequestBuilder<VisionImageIndexWorker>()
                .setInputData(workDataOf(KEY_ASSET_IDS to assetIds.distinct().toLongArray(), KEY_CHANNEL_ID to channelId))
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(UNIQUE_WORK, ExistingWorkPolicy.APPEND_OR_REPLACE, request)
        }

        fun enqueueAllPending(context: Context, channelId: String) {
            val request = OneTimeWorkRequestBuilder<VisionImageIndexWorker>()
                .setInputData(workDataOf(KEY_ALL_PENDING to true, KEY_CHANNEL_ID to channelId))
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(UNIQUE_WORK, ExistingWorkPolicy.APPEND_OR_REPLACE, request)
        }

        private fun enqueueContinue(context: Context, assetIds: List<Long>, allPending: Boolean, channelId: String) {
            val data = if (allPending) workDataOf(KEY_ALL_PENDING to true, KEY_CHANNEL_ID to channelId)
                else workDataOf(KEY_ASSET_IDS to assetIds.toLongArray(), KEY_CHANNEL_ID to channelId)
            val request = OneTimeWorkRequestBuilder<VisionImageIndexWorker>()
                .setInputData(data)
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(UNIQUE_WORK, ExistingWorkPolicy.APPEND_OR_REPLACE, request)
        }

        fun cancel(context: Context) = WorkManager.getInstance(context).cancelUniqueWork(UNIQUE_WORK)
    }
}
