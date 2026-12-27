package com.example.personalassistant.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.media.MediaMetadataRetriever
import androidx.room.Room
import com.example.personalassistant.inference.VisionBatch
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.WorkerParameters
import com.example.personalassistant.inference.CompatibleApiClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream

/** Creates searchable visual captions through the API channel active in the chat screen. */
class VisionImageIndexWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val database = Room.databaseBuilder(applicationContext, AssistantDatabase::class.java, "assistant-assets.db")
            .enableMultiInstanceInvalidation()
            .addMigrations(splitOfficeMigration, sourceFolderMigration, imageLabelsMigration, imageDescriptionMigration, searchableTextMigration, assetChunksMigration, visualDescriptionMigration)
            .build()
        val app = applicationContext
        val prefs = VisionRun.prefs(app)
        val token = inputData.getString(VisionRun.TOKEN)
        if (token == null || token != prefs.getString(VisionRun.TOKEN, null)) {
            database.close()
            return@withContext Result.success()
        }
        fun running() = !isStopped && token == prefs.getString(VisionRun.TOKEN, null)
        fun save(change: android.content.SharedPreferences.Editor.() -> Unit) = synchronized(VisionRun) {
            if (running()) check(prefs.edit().apply(change).commit())
        }
        var lastUpdate = 0L
        fun notifyCount() {
            val time = android.os.SystemClock.elapsedRealtime()
            if (time - lastUpdate < 1200 || !running()) return
            lastUpdate = time
            runCatching { app.getSystemService(android.app.NotificationManager::class.java)
                .notify(VisionRun.NOTICE, VisionRun.notification(app, VisionRun.state(app))) }
        }
        try {
            val api = CompatibleApiClient(app)
            val channelId = prefs.getString("channel", null) ?: return@withContext Result.success()
            val isCodex = channelId == CodexPhotos.ID
            val channel = if (isCodex) CodexPhotos.channel else api.channels().firstOrNull { it.id == channelId } ?: error("原索引渠道不可用，请恢复渠道或停止")
            val dao = database.assetDao()
            val cloud = !isCodex && prefs.getBoolean("cloud", false)
            if (isCodex && !CodexPhotos.connected(app)) {
                save { putString("phase", "等待电脑 Codex 连接 · 自动重试") }
                return@withContext Result.retry()
            }
            if (cloud) check(channel.model == prefs.getString("model", "") && channel.baseUrl == prefs.getString("base", "")) { "请恢复原渠道配置" }
            val pending = if (cloud) VisionBatch(api, channel, token) else null
            val known = prefs.getString("ids", null)
            val ids = known?.split(',')?.mapNotNull(String::toLongOrNull) ?: dao.pendingVisionIds()
            if (!prefs.getBoolean("auto", false) && !prefs.getBoolean("prepared", false)) {
                if (!isCodex) ids.chunked(MAX_SELECTED_IMAGES).forEach { dao.resetImageVisualIndexes(it) }
                save { putBoolean("prepared", true) }
            }
            val base = prefs.getInt("baseCount", (prefs.getInt("done", 0) + prefs.getInt("failed", 0) - prefs.getInt("offset", 0)).coerceAtLeast(0))
            var waiting = if (cloud) prefs.all.filterKeys { it.startsWith("ticket:") }.values.sumOf {
                org.json.JSONObject(it as String).getJSONObject("versions").length()
            } else 0
            fun android.content.SharedPreferences.Editor.track(cursor: Int) {
                putInt("processed", base + cursor - waiting).putInt("pending", waiting)
            }
            var offset = prefs.getInt("offset", 0)
            save {
                if (known == null) putString("ids", ids.joinToString(","))
                putInt("baseCount", base).putInt("total", base + ids.size)
                track(offset)
            }
            var ok = prefs.getInt("done", 0)
            var failed = prefs.getInt("failed", 0)
            var sent = prefs.getInt("sent", 0)
            if (offset < ids.size) {
                save { putBoolean("active", true).putString("phase", if (cloud) "正在提交" else "后台识别中") }
                val info = VisionRun.notification(app, VisionRun.state(app))
                try {
                    setForeground(if (android.os.Build.VERSION.SDK_INT >= 29)
                        androidx.work.ForegroundInfo(VisionRun.NOTICE, info, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
                    else androidx.work.ForegroundInfo(VisionRun.NOTICE, info))
                } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (_: Exception) { /* Background launch restrictions: bounded WorkManager slices still run. */ }
            }
            val deadline = android.os.SystemClock.elapsedRealtime() + 210_000
            fun checkpoint() {
                save { track(offset); putInt("offset", offset).putInt("done", ok).putInt("failed", failed).putInt("sent", sent) }
                notifyCount()
            }
            fun keepGoing() { if (!running()) throw kotlinx.coroutines.CancellationException("索引已停止") }
            while (offset < ids.size && android.os.SystemClock.elapsedRealtime() < deadline) {
                keepGoing()
                if (VisionRun.chatBusy.value) kotlinx.coroutines.delay(650)
                val chunk = if (cloud) 5 else 1
                val next = ids.subList(offset, minOf(offset + chunk, ids.size))
                val media = if (isCodex && known != null && !prefs.getBoolean("auto", false))
                    dao.matchedAssets(next).filter { it.category in setOf("IMAGE", "VIDEO") && it.source != "media-missing" }
                else dao.getPendingVisualIndexesForIds(next, chunk)
                val packed = mutableListOf<Pair<Asset, List<ByteArray>>>()
                for (asset in media) {
                    keepGoing()
                    val frames = try {
                        val uri = Uri.parse(asset.uri)
                        if (asset.category == "VIDEO") loadIndexVideoFrames(app, uri) else listOf(loadIndexJpeg(app, uri))
                    } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                    catch (_: Exception) { failed++; continue }
                    packed.add(asset to frames)
                }
                keepGoing()
                if (pending != null && packed.isNotEmpty()) {
                    // Keep inline requests comfortably below the provider payload limit.
                    val ticket = pending.submit(packed)
                    if (!running()) {
                        pending.cancel(ticket)
                        keepGoing()
                    }
                    sent += packed.size
                    waiting += ticket.getJSONObject("versions").length()
                    save { track(offset + next.size); putString("ticket:" + ticket.getString("name"), ticket.toString())
                        .putInt("offset", offset + next.size).putInt("sent", sent).putInt("failed", failed) }
                } else if (packed.isNotEmpty()) {
                    val (asset, frames) = packed.single()
                    val answer = try {
                        if (isCodex) CodexPhotos.caption(app, frames)
                        else if (asset.category == "VIDEO") api.describeVideoFramesWithChannel(frames, channelId)
                        else api.describeImageWithChannel(frames.single(), channelId)
                    } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                    catch (e: Exception) {
                        if (e is java.io.IOException || e.message.orEmpty().contains(Regex("HTTP (401|403|429|5[0-9]{2})"))) throw e
                        if (runAttemptCount < 2) throw e
                        null
                    }
                    keepGoing()
                    if (answer.isNullOrBlank()) failed++ else {
                        ok += dao.saveVisionVersion(asset.id, asset.modifiedAt, answer.take(1200), System.currentTimeMillis())
                    }
                }
                offset += next.size
                checkpoint()
                kotlinx.coroutines.delay(if (VisionRun.chatBusy.value) 1100 else 110)
            }
            if (pending != null) {
                for ((key, receipt) in prefs.all.filterKeys { it.startsWith("ticket:") }.entries.take(16)) {
                    keepGoing()
                    val ticket = org.json.JSONObject(receipt as String)
                    val answers = pending.results(ticket) ?: continue
                    val refs = ticket.getJSONObject("versions")
                    for (id in refs.keys()) {
                        keepGoing()
                        val answer = answers[id]
                        if (answer.isNullOrBlank()) failed++
                        else ok += dao.saveVisionVersion(id.toLong(), refs.getLong(id), answer.take(1200), System.currentTimeMillis())
                    }
                    waiting -= refs.length()
                    save { track(offset); remove(key).putInt("done", ok).putInt("failed", failed) }
                    pending.cleanup(ticket)
                    notifyCount()
                    if (android.os.SystemClock.elapsedRealtime() >= deadline) break
                }
            }
            keepGoing()
            val queued = prefs.all.keys.any { it.startsWith("ticket:") }
            val auto = prefs.getBoolean("auto", false)
            val more = offset < ids.size
            val again = !more && !queued && auto && failed == 0 && dao.countPendingVisualIndexes() > 0
            if (more || queued || again) {
                if (!more) save {
                    putString("phase", if (queued) "云端处理中" else "检查新增文件")
                    if (again) { putInt("baseCount", base + ids.size); remove("ids"); putInt("offset", 0) }
                }
                if (running()) VisionRun.schedule(app, token, ExistingWorkPolicy.APPEND_OR_REPLACE, if (more || again) 0 else 35)
            } else save {
                putInt("baseCount", base + ids.size).putBoolean("active", false).remove("ids").putInt("offset", 0)
                putString("phase", if (auto) "自动索引已开启" else "本批已处理")
            }
            Result.success()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            if (prefs.getString("channel", "") == CodexPhotos.ID && e.message?.startsWith("Codex") == true) {
                save { putBoolean("active", false).putBoolean("auto", false).putString("phase", e.message.orEmpty().take(70)) }
                return@withContext Result.success()
            }
            if (e.message?.startsWith("云端批处理 HTTP 400") == true && prefs.getInt("sent", 0) == 0) {
                save {
                    putBoolean("active", false).putBoolean("auto", false)
                    putString("phase", "${e.message} · 已暂停，可关闭云端批处理后重启索引")
                }
                return@withContext Result.success()
            }
            save { putString("phase", (e.message ?: "请求暂时失败").take(65) + " · 将自动重试") }
            Result.retry()
        } finally { database.close() }
    }

    companion object {
        const val UNIQUE_WORK = VisionRun.WORK
        const val MAX_SELECTED_IMAGES = 100
        fun enqueue(context: Context, assetIds: List<Long>, channelId: String, cloud: Boolean = false) {
            if (assetIds.isNotEmpty()) VisionRun.start(context, channelId, cloud, assetIds)
        }
        fun enqueueAllPending(context: Context, channelId: String, cloud: Boolean = false) {
            VisionRun.start(context, channelId, cloud)
        }
        fun cancel(context: Context) = VisionRun.stop(context)
    }
}

private const val MAX_EDGE = 1152
private const val JPEG_QUALITY = 78

internal fun loadIndexJpeg(context: Context, uri: Uri): ByteArray {
    val resolver = context.contentResolver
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

internal fun loadIndexVideoFrames(context: Context, uri: Uri): List<ByteArray> {
    val retriever = MediaMetadataRetriever()
    try {
        retriever.setDataSource(context, uri)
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
