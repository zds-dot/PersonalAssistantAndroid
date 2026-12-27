package com.example.personalassistant.data

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.room.Room
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.example.personalassistant.inference.CompatibleApiClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Transcribes supported audio files with the API/model selected in the chat screen. */
class AudioTranscriptionIndexWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val database = Room.databaseBuilder(applicationContext, AssistantDatabase::class.java, "assistant-assets.db")
            .enableMultiInstanceInvalidation()
            .addMigrations(splitOfficeMigration, sourceFolderMigration, imageLabelsMigration, imageDescriptionMigration, searchableTextMigration, assetChunksMigration, visualDescriptionMigration)
            .build()
        try {
            val dao = database.assetDao()
            val channelId = inputData.getString(KEY_CHANNEL_ID).orEmpty()
            val ids = inputData.getLongArray(KEY_ASSET_IDS)?.distinct()?.toList().orEmpty()
            check(channelId.isNotBlank()) { "没有记录当前聊天 API 渠道，音频索引无法继续。" }
            val api = CompatibleApiClient(applicationContext)
            val batch = if (ids.isEmpty()) dao.getPendingAudioIndexes(BATCH_SIZE) else dao.getPendingAudioIndexesForIds(ids, BATCH_SIZE)
            for ((position, asset) in batch.withIndex()) {
                if (isStopped) break
                setProgress(workDataOf(KEY_PROGRESS to position, KEY_TOTAL to batch.size, KEY_REMAINING to dao.countPendingAudioIndexes()))
                val ext = asset.displayName.substringAfterLast('.', "").lowercase()
                val format = if (channelId == CodexPhotos.ID) ext else when (ext) {
                    "mp3", "mpga" -> "mp3"
                    "wav" -> "wav"
                    "m4a", "mp4" -> "m4a"
                    "aac" -> "aac"
                    "ogg", "opus" -> "ogg"
                    "webm" -> "webm"
                    else -> error("音频格式暂不支持：${asset.displayName}")
                }
                val bytes = applicationContext.contentResolver.openInputStream(Uri.parse(asset.uri))?.use { input ->
                    val out = java.io.ByteArrayOutputStream()
                    val buffer = ByteArray(64 * 1024)
                    var total = 0
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        total += n
                        require(total <= MAX_BYTES) { "音频超过 20 MB，暂不能转写：${asset.displayName}" }
                        out.write(buffer, 0, n)
                    }
                    out.toByteArray()
                } ?: error("无法读取音频：${asset.displayName}")
                val mime = asset.mimeType.ifBlank { "audio/$format" }
                val transcript = if (channelId == CodexPhotos.ID) CodexPhotos.transcribe(applicationContext, bytes)
                    else api.transcribeAudioWithChannel(bytes, mime, asset.displayName, format, channelId)
                require(transcript.isNotBlank()) { "音频未提取到可识别的语音" }
                dao.updateTextIndex(asset.id, transcript.take(MAX_TRANSCRIPT_CHARS), System.currentTimeMillis().coerceAtLeast(asset.modifiedAt))
            }

            val remaining = if (ids.isEmpty()) dao.countPendingAudioIndexes() else dao.countPendingAudioIndexesForIds(ids)
            if (!isStopped && remaining > 0) enqueueContinue(applicationContext, channelId, ids)
            Result.success(workDataOf(KEY_REMAINING to remaining))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (inputData.getString(KEY_CHANNEL_ID) == CodexPhotos.ID && e is java.io.IOException &&
                !e.message.orEmpty().startsWith("Codex")) return@withContext Result.retry()
            Log.e(TAG, "Audio transcription indexing failed: ${e.message}", e)
            Result.failure(workDataOf(KEY_ERROR to (e.message ?: "音频转写失败"), KEY_REMAINING to runCatching { database.assetDao().countPendingAudioIndexes() }.getOrDefault(-1)))
        } finally { database.close() }
    }

    companion object {
        const val UNIQUE_WORK = "audio-transcription-index"
        const val KEY_CHANNEL_ID = "channelId"
        const val KEY_ASSET_IDS = "assetIds"
        const val KEY_PROGRESS = "progress"
        const val KEY_TOTAL = "total"
        const val KEY_REMAINING = "remaining"
        const val KEY_ERROR = "error"
        private const val TAG = "AssistantAudioIndex"
        private const val BATCH_SIZE = 1
        private const val MAX_BYTES = 20 * 1024 * 1024
        private const val MAX_TRANSCRIPT_CHARS = 16_000

        fun enqueueAllPending(context: Context, channelId: String) {
            val request = OneTimeWorkRequestBuilder<AudioTranscriptionIndexWorker>()
                .setInputData(workDataOf(KEY_CHANNEL_ID to channelId)).build()
            WorkManager.getInstance(context).enqueueUniqueWork(UNIQUE_WORK, ExistingWorkPolicy.APPEND_OR_REPLACE, request)
        }

        fun enqueue(context: Context, ids: List<Long>, channelId: String) {
            if (ids.isEmpty()) return
            val request = OneTimeWorkRequestBuilder<AudioTranscriptionIndexWorker>()
                .setInputData(workDataOf(KEY_CHANNEL_ID to channelId, KEY_ASSET_IDS to ids.distinct().toLongArray())).build()
            WorkManager.getInstance(context).enqueueUniqueWork(UNIQUE_WORK, ExistingWorkPolicy.APPEND_OR_REPLACE, request)
        }

        private fun enqueueContinue(context: Context, channelId: String, ids: List<Long>) {
            val request = OneTimeWorkRequestBuilder<AudioTranscriptionIndexWorker>()
                .setInputData(if (ids.isEmpty()) workDataOf(KEY_CHANNEL_ID to channelId)
                    else workDataOf(KEY_CHANNEL_ID to channelId, KEY_ASSET_IDS to ids.toLongArray())).build()
            WorkManager.getInstance(context).enqueueUniqueWork(UNIQUE_WORK, ExistingWorkPolicy.APPEND_OR_REPLACE, request)
        }
    }
}
