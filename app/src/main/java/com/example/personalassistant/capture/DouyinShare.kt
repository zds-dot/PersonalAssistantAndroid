package com.example.personalassistant.capture

import java.net.HttpURLConnection
import java.net.URL
import org.json.JSONObject
import org.json.JSONTokener

private const val mobileAgent = "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 Chrome/131.0.0.0 Mobile Safari/537.36"

private fun URL.openPublic(): HttpURLConnection = (openConnection() as HttpURLConnection).apply {
    connectTimeout = 3500
    readTimeout = 4500
    instanceFollowRedirects = true
    setRequestProperty("User-Agent", mobileAgent)
}

private fun videoId(url: URL): String? =
    Regex("""^/(?:share/)?video/(\d{15,22})(?:/|$)""").find(url.path)?.groupValues?.get(1)
        ?: Regex("""(?:^|&)modal_id=(\d{15,22})(?:&|$)""").find(url.query.orEmpty())?.groupValues?.get(1)

internal fun shareVideoItem(html: String, id: String): JSONObject? {
    val marker = Regex("""window\._ROUTER_DATA\s*=\s*""").find(html) ?: return null
    val data = JSONTokener(html.substring(marker.range.last + 1)).nextValue() as? JSONObject ?: return null
    val loader = data.optJSONObject("loaderData") ?: return null
    for (key in loader.keys()) {
        val items = loader.optJSONObject(key)?.optJSONObject("videoInfoRes")?.optJSONArray("item_list") ?: continue
        for (i in 0 until items.length()) {
            val item = items.optJSONObject(i) ?: continue
            if (item.optString("aweme_id") == id && (item.optJSONArray("images")?.length() ?: 0) == 0) return item
        }
    }
    return null
}

// Only publish a direct playback source after checking the CDN response, not just a redirect.
private fun probePlayback(url: String): String? {
    val request = URL(url).openPublic()
    request.setRequestProperty("Range", "bytes=0-31")
    request.setRequestProperty("Referer", "https://www.douyin.com/")
    try {
        if (request.responseCode !in listOf(200, 206)) return null
        val target = request.url
        // The fixed public player rotates CDN domains. Check the media itself instead of guessing the host.
        if (target.protocol != "https" || target.userInfo != null ||
            request.contentType.orEmpty().substringBefore(';') !in setOf("video/mp4", "application/octet-stream") ||
            !isPlayableCaptureUrl(target.toString())) return null
        val header = ByteArray(12)
        request.inputStream.use { java.io.DataInputStream(it).readFully(header) }
        return target.toString().takeIf { String(header, 4, 4, Charsets.US_ASCII) == "ftyp" }
    } finally {
        request.disconnect()
    }
}

internal fun readDouyinShare(input: String): PublicPage? {
    val url = URL(input)
    val id = videoId(url) ?: run {
        if (url.host != "v.douyin.com") return null
        val short = url.openPublic()
        try {
            short.responseCode
            if (!isDouyinPage(short.url.toString())) return null
            videoId(short.url) ?: return null
        } finally { short.disconnect() }
    }
    val pageUrl = "https://www.iesdouyin.com/share/video/$id/"
    val page = URL(pageUrl).openPublic()
    val item = try {
        if (page.responseCode != 200 || !isDouyinPage(page.url.toString())) return null
        val html = page.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
            val buf = CharArray(8192)
            buildString {
                while (length < 2_000_000) {
                    val n = reader.read(buf)
                    if (n < 0) break
                    append(buf, 0, n)
                }
            }
        }
        shareVideoItem(html, id) ?: return null
    } finally { page.disconnect() }
    return resolveShareItem(item)
}

internal fun resolveShareItem(item: JSONObject): PublicPage? {
    val video = item.optJSONObject("video") ?: return null
    val address = video.optJSONObject("play_addr") ?: return null
    val vid = address.optString("uri").takeIf { it.matches(Regex("[A-Za-z0-9_-]{8,96}")) } ?: return null
    val listed = Regex("""[?&]ratio=(\d{3,4}p)\b""").find(address.optJSONArray("url_list")?.optString(0).orEmpty())?.groupValues?.get(1)
    val ratios = listOfNotNull(listed, "1080p", "720p").distinct().sortedByDescending { it.dropLast(1).toInt() }
    for (ratio in ratios) {
        val playback = runCatching {
            probePlayback("https://aweme.snssdk.com/aweme/v1/play/?video_id=$vid&ratio=$ratio&line=0")
        }.getOrNull() ?: continue
        val media = linkedMapOf(playback to "视频")
        for (key in listOf("origin_cover", "cover", "dynamic_cover")) {
            val urls = video.optJSONObject(key)?.optJSONArray("url_list") ?: continue
            val cover = (0 until urls.length()).map { urls.optString(it) }.firstOrNull {
                it.startsWith("https://") && android.net.Uri.parse(it).host?.endsWith(".douyinpic.com") == true
            } ?: continue
            media[cover] = "图片"
            break
        }
        return PublicPage(item.optString("desc"), media, source = "douyin-share",
            playbackVideos = listOf(playback))
    }
    return null
}
