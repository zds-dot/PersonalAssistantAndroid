package com.example.personalassistant.capture

import android.content.ContentValues
import android.content.Context
import android.graphics.BitmapFactory
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import java.nio.ByteBuffer
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.webkit.CookieManager
import com.example.personalassistant.PackageDirectory
import com.example.personalassistant.PackageProject
import com.example.personalassistant.packageCanvasPreferences
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

internal data class CaptureMedia(val url: String, val category: String, val name: String, val referer: String? = null)

private fun sourcePlatform(url: String): String? {
    val host = runCatching { Uri.parse(url).host?.lowercase().orEmpty() }.getOrDefault("")
    if (host.isBlank()) return null
    return when {
        host.contains("douyin.com") || host.contains("iesdouyin.com") -> "抖音"
        host == "bilibili.com" || host.endsWith(".bilibili.com") || host == "b23.tv" -> "哔哩哔哩"
        host == "zhihu.com" || host.endsWith(".zhihu.com") -> "知乎"
        host == "weibo.com" || host.endsWith(".weibo.com") -> "微博"
        host == "twitter.com" || host.endsWith(".twitter.com") || host == "x.com" || host.endsWith(".x.com") -> "X / Twitter"
        host == "youtube.com" || host.endsWith(".youtube.com") || host == "youtu.be" -> "YouTube"
        host == "onedrive.live.com" || host.endsWith(".onedrive.live.com") || host == "1drv.ms" -> "OneDrive"
        else -> "其他平台"
    }
}

internal suspend fun saveCapturedText(context: Context, text: String) = withContext(Dispatchers.IO) {
    val name = "正文-${System.currentTimeMillis()}.txt"
    if (Build.VERSION.SDK_INT >= 29) {
        val resolver = context.contentResolver
        val uri = checkNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, "text/plain")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/个人AI助手")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }))
        try {
            checkNotNull(resolver.openOutputStream(uri)).bufferedWriter(Charsets.UTF_8).use { it.write(text) }
            check(resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null) == 1)
        } catch (failure: Exception) {
            resolver.delete(uri, null, null)
            throw failure
        }
    } else {
        val folder = checkNotNull(context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS))
        File(folder, name).writeText(text)
    }
}

internal data class PackageExportResult(val name: String, val counts: Map<String, Int>)

internal suspend fun saveCapturePackage(
    context: Context,
    text: String,
    media: List<CaptureMedia>,

): PackageExportResult {
    val id = UUID.randomUUID().toString()
    val name = "页面采集 · " + java.text.DateFormat.getDateTimeInstance().format(java.util.Date())
    val folder = context.filesDir.resolve("capture-packages").resolve(id)
    val elements = mutableListOf<Pair<String, String>>()

    try {
        withContext(Dispatchers.IO) {
            media.forEachIndexed { index, item ->
                if (item.category == "链接") return@forEachIndexed
                check(folder.isDirectory || folder.mkdirs())
                val kind = when (item.category) {
                    "音频" -> "music"
                    "图片" -> "image"
                    "视频" -> "video"
                    else -> error("不支持的媒体类别")
                }
                val file = File(folder, "${index + 1}-${item.name}")
                val source = Uri.parse(item.url)
                try {
                    if (source.scheme == "file") {
                        File(checkNotNull(source.path)).copyTo(file)
                    } else downloadCapture(item.url, file, item.referer)
                    check(file.isFile && file.length() > 0L) { "下载结果为空" }
                    if (kind == "image") {
                        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                        BitmapFactory.decodeFile(file.absolutePath, bounds)
                        check(bounds.outWidth > 0 && bounds.outHeight > 0) { "返回内容不是可识别的图片文件（可能只是网页链接或需要登录的页面）" }
                    }
                } catch (failure: Exception) {
                    throw IllegalStateException("${item.category}「${item.name}」保存失败：${failure.message ?: "读取媒体失败"}", failure)
                }
                elements.add(kind to Uri.fromFile(file).toString())
            }
        }
        val groups = linkedMapOf(
            "text" to listOfNotNull(text.takeIf { it.isNotBlank() }),
            "video" to elements.filter { it.first == "video" }.map { it.second },
            "image" to elements.filter { it.first == "image" }.map { it.second },
            "music" to elements.filter { it.first == "music" }.map { it.second },
            "link" to media.filter { it.category == "链接" }.map { it.url }.distinct()
        )
        val counts = groups.mapValues { it.value.size }
        val page = JSONArray()
        val cards = JSONArray().put(page)
        val items = groups.flatMap { (kind, values) -> values.map { kind to it } }
        check(items.isNotEmpty())
        fun place(item: Pair<String, String>, x: Double, y: Double, w: Double, h: Double) {
            page.put(JSONObject().put("kind", item.first).put("value", item.second)
                .put("l", x).put("t", y).put("r", x + w).put("b", y + h))
        }
        if (items.size == 5 && counts.values.all { it == 1 }) {
            place(items[0], .055, .13, .41, .34)
            place(items[1], .51, .14, .435, .31)
            place(items[2], .055, .525, .41, .385)
            place(items[3], .535, .565, .38, .085)
            place(items[4], .51, .735, .435, .145)
        } else {
            val columns = kotlin.math.ceil(kotlin.math.sqrt(items.size.toDouble())).toInt()
            val rows = (items.size + columns - 1) / columns
            val cellW = .94 / columns
            val cellH = .83 / rows
            items.forEachIndexed { index, item ->
                val row = index / columns
                val rowSize = minOf(columns, items.size - row * columns)
                val x = .03 + (index % columns + (columns - rowSize) / 2.0) * cellW
                val h = minOf(cellH * .88, when (item.first) {
                    "music" -> .09
                    "link" -> .15
                    else -> .76
                })
                place(item, x + .045 * cellW, .115 + row * cellH + (cellH - h) / 2, cellW * .91, h)
            }
        }
        check(packageCanvasPreferences(context, id).edit().putString("cards", cards.toString())
            .putBoolean("compact_music", true).commit())
        val directory = PackageDirectory(context)
        val platform = media.firstOrNull { it.category == "链接" }?.url?.let(::sourcePlatform)
        directory.save(directory.read() + PackageProject(id, name, platform = platform))
        return PackageExportResult(name, counts)
    } catch (failure: Exception) {
        withContext(kotlinx.coroutines.NonCancellable + Dispatchers.IO) {
            folder.deleteRecursively()
            packageCanvasPreferences(context, id).edit().clear().apply()
        }
        throw failure
    }
}

private suspend fun downloadCapture(url: String, file: File, referer: String? = null) {
    val connection = URL(url).openConnection() as HttpURLConnection
    connection.connectTimeout = 10000
    connection.readTimeout = 20000
    connection.instanceFollowRedirects = true
    connection.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 Chrome/131.0.0.0 Mobile Safari/537.36")
    connection.setRequestProperty("Accept", "*/*")
    referer?.takeIf { it.startsWith("https://") || it.startsWith("http://") }
        ?.let { connection.setRequestProperty("Referer", it) }
    // WebView may have authenticated the page even when the direct URL is not public.
    // Reuse only that host's existing cookies for the media request; never log or persist them.
    runCatching { CookieManager.getInstance().getCookie(url) }
        .getOrNull()?.takeIf(String::isNotBlank)?.let { connection.setRequestProperty("Cookie", it) }
    if (connection.url.host.endsWith("twimg.com")) connection.setRequestProperty("Referer", "https://twitter.com/")
    if (connection.url.host.endsWith("douyinvod.com") || connection.url.host.endsWith("365yg.com")) {
        connection.setRequestProperty("Referer", "https://www.douyin.com/")
    }
    try {
        val responseCode = connection.responseCode
        check(responseCode in 200..299) { "服务器返回 HTTP $responseCode" }
        val type = connection.contentType.orEmpty().substringBefore(';')
        check(!type.startsWith("text/") && type != "application/json") { "链接返回的是网页或 JSON，不是媒体文件" }
        connection.inputStream.use { input ->
            file.outputStream().use { output ->
                val buffer = ByteArray(32768)
                var total = 0L
                while (true) {
                    kotlin.coroutines.coroutineContext.ensureActive()
                    val count = input.read(buffer)
                    if (count < 0) break
                    total += count
                    check(total <= 100L * 1024 * 1024) { "单个文件超过 100 MB" }
                    output.write(buffer, 0, count)
                }
                check(total > 0)
            }
        }
    } finally {
        connection.disconnect()
    }
}

internal suspend fun deriveCapturedAudio(context: Context, url: String): File = withContext(Dispatchers.IO) {
    val source = File.createTempFile("capture-source-", ".media", context.cacheDir)
    val audio = File.createTempFile("capture-audio-", ".pending", context.cacheDir)
    try {
        downloadCapture(url, source)
        val extension = extractAudioTrack(source, audio)
        val result = File(audio.parentFile, "${audio.nameWithoutExtension}.$extension")
        try {
            check(audio.renameTo(result))
            coroutineContext.ensureActive()
            result
        } catch (failure: Exception) {
            result.delete()
            throw failure
        }
    } finally {
        source.delete()
        audio.delete()
    }
}

internal suspend fun downloadDerivedAudio(context: Context, audio: File) = withContext(Dispatchers.IO) {
    val name = "视频音轨-${UUID.randomUUID().toString().take(8)}.${audio.extension}"
    if (Build.VERSION.SDK_INT >= 29) {
        val resolver = context.contentResolver
        val uri = checkNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, if (audio.extension == "mp3") "audio/mpeg" else "audio/mp4")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/个人AI助手")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }))
        try {
            checkNotNull(resolver.openOutputStream(uri)).use { out -> audio.inputStream().use { it.copyTo(out) } }
            check(resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null) == 1)
        } catch (failure: Exception) {
            resolver.delete(uri, null, null)
            throw failure
        }
    } else {
        audio.copyTo(File(checkNotNull(context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)), name))
    }
}

private suspend fun extractAudioTrack(source: File, audio: File): String {
    val extractor = MediaExtractor()
    return try {
        extractor.setDataSource(source.absolutePath)
        val track = (0 until extractor.trackCount).firstOrNull {
            extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
        } ?: error("没有可提取的音轨")
        val format = extractor.getTrackFormat(track)
        when (format.getString(MediaFormat.KEY_MIME)) {
            "audio/mpeg" -> {
                extractor.selectTrack(track)
                val sample = ByteBuffer.allocate(1024 * 1024)
                audio.outputStream().use { out ->
                    while (true) {
                        kotlin.coroutines.coroutineContext.ensureActive()
                        sample.clear()
                        val count = extractor.readSampleData(sample, 0)
                        if (count <= 0) break
                        out.write(sample.array(), 0, count)
                        if (!extractor.advance()) break
                    }
                }
                check(audio.length() > 0)
                "mp3"
            }
            "audio/mp4a-latm" -> {
                extractor.selectTrack(track)
                val muxer = MediaMuxer(audio.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
                try {
                    val target = muxer.addTrack(format)
                    muxer.start()
                    val buffer = ByteBuffer.allocate(1024 * 1024)
                    val info = MediaCodec.BufferInfo()
                    var samples = 0
                    while (true) {
                        kotlin.coroutines.coroutineContext.ensureActive()
                        buffer.clear()
                        val count = extractor.readSampleData(buffer, 0)
                        if (count < 0) break
                        info.set(0, count, extractor.sampleTime.coerceAtLeast(0), 0)
                        muxer.writeSampleData(target, buffer, info)
                        samples++
                        if (!extractor.advance()) break
                    }
                    check(samples > 0)
                    muxer.stop()
                } finally {
                    muxer.release()
                }
                "m4a"
            }
            else -> error("该音频编码暂不支持导出")
        }
    } finally {
        extractor.release()
    }
}




