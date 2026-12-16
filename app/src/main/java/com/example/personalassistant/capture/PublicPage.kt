package com.example.personalassistant.capture

import android.text.Html
import java.net.URL
import java.net.HttpURLConnection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

internal data class PublicPage(val text: String, val media: Map<String, String>, val appOnly: Boolean = false, val links: List<String> = emptyList())

internal fun mergePageText(primary: String, fallback: String): String {
    val lines = primary.lines().map { it.trim() }.toHashSet()
    val extra = fallback.lineSequence().map { it.trim() }.filter { it.isNotEmpty() && lines.add(it) }.joinToString("\n")
    return listOf(primary.trim(), extra).filter { it.isNotBlank() }.joinToString("\n\n")
}

internal suspend fun readPublicPage(url: String): PublicPage = withContext(Dispatchers.IO) {
    val connection = URL(url).openConnection() as HttpURLConnection
    connection.connectTimeout = 8000
    connection.readTimeout = 8000
    connection.instanceFollowRedirects = true
    connection.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 Chrome/131.0.0.0 Mobile Safari/537.36")
    connection.setRequestProperty("Accept", "text/html,application/xhtml+xml,video/*,audio/*,image/*;q=0.9,*/*;q=0.8")
    connection.setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.7")
    try {
        require(connection.responseCode in 200..299)
        val type = connection.contentType.orEmpty().substringBefore(';').lowercase()
        val direct = when {
            type.startsWith("image/") -> "图片"
            type.startsWith("audio/") -> "音频"
            type.startsWith("video/") -> "视频"
            type == "application/octet-stream" -> mediaCategory(connection.url.toString())
            else -> null
        }
        if (direct != null) return@withContext PublicPage("", mapOf(connection.url.toString() to direct))
        require(type == "text/html" || type == "application/xhtml+xml")
        val html = connection.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
            val buffer = CharArray(8192)
            buildString {
                while (length < 1_000_000) {
                    val count = reader.read(buffer)
                    if (count < 0) break
                    append(buffer, 0, count)
                }
            }
        }
        val media = linkedMapOf<String, String>()
        fun addMedia(raw: String, category: String) {
            if (raw.isBlank() || media.size >= 50) return
            val resolved = runCatching { URL(connection.url, Html.fromHtml(raw, 0).toString()) }.getOrNull()
            if (resolved != null && resolved.protocol in setOf("http", "https") && resolved.host.isNotBlank()) {
                media.putIfAbsent(resolved.toString(), category)
            }
        }
        val descriptions = linkedSetOf<String>()
        val attributes = Regex("""([\w:-]+)\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s>]+))""")
        Regex("""<(meta|img|audio|video|source|track|link)\b[^>]*>""", RegexOption.IGNORE_CASE).findAll(html).forEach { tag ->
            val values = attributes.findAll(tag.value).associate {
                it.groupValues[1].lowercase() to it.groupValues.drop(2).firstOrNull(String::isNotEmpty).orEmpty()
            }
            val kind = tag.groupValues[1].lowercase()
            val mime = values["type"].orEmpty()
            val property = values["property"].orEmpty()
            val category = when {
                kind == "img" || property.startsWith("og:image") || values["name"] == "twitter:image" -> "图片"
                kind == "video" || property in setOf("og:video", "og:video:url", "og:video:secure_url") || mime.startsWith("video/") -> "视频"
                kind == "audio" || property in setOf("og:audio", "og:audio:url", "og:audio:secure_url") || mime.startsWith("audio/") -> "音频"
                else -> null
            }
            val raw = when {
                kind == "meta" || kind == "link" -> values["content"] ?: values["href"].orEmpty()
                else -> values["src"] ?: values["data-src"] ?: values["poster"].orEmpty()
            }
            if (category != null) addMedia(raw, category)
            if (kind == "img" || kind == "source") {
                val srcsetCategory = if (kind == "img") "图片" else mimeCategory(mime)
                if (srcsetCategory != null) values["srcset"].orEmpty().split(',').map { it.trim().substringBefore(' ') }
                    .filter(String::isNotBlank).forEach { addMedia(it, srcsetCategory) }
            }
            if (property in setOf("og:title", "og:description") || values["name"] == "description") {
                raw.takeIf { it.isNotBlank() }?.let { descriptions.add(Html.fromHtml(it, 0).toString().trim()) }
            }
        }
        // A nested source inherits the media kind even when its type attribute is omitted.
        val playerTags = Regex("""(?is)<(video|audio)\b[^>]*>(.*?)</\1\s*>""")
        val sourceTags = Regex("""(?is)<source\b[^>]*>""")
        playerTags.findAll(html).forEach { player ->
            val category = if (player.groupValues[1].equals("video", true)) "视频" else "音频"
            sourceTags.findAll(player.groupValues[2]).forEach { source ->
                val urlAttribute = attributes.findAll(source.value)
                    .firstOrNull { it.groupValues[1].equals("src", true) }
                urlAttribute?.groupValues?.drop(2)?.firstOrNull(String::isNotEmpty)?.let { addMedia(it, category) }
            }
        }
        val jsonScripts = Regex("""(?is)<script\b([^>]*)>(.*?)</script\s*>""")
        jsonScripts.findAll(html).forEach { script ->
            val markup = script.groupValues[1]
            val settings = attributes.findAll(markup).associate {
                it.groupValues[1].lowercase() to it.groupValues.drop(2).firstOrNull(String::isNotEmpty).orEmpty()
            }
            val raw = script.groupValues[2].trim()
            val isStructured = settings["type"]?.lowercase() in setOf("application/ld+json", "application/json") ||
                settings["id"] in setOf("__NEXT_DATA__", "RENDER_DATA", "SIGI_STATE", "__UNIVERSAL_DATA_FOR_REHYDRATION__")
            if (isStructured || raw.startsWith("{") || raw.startsWith("[")) {
                val candidates = listOf(raw, runCatching { java.net.URLDecoder.decode(raw, "UTF-8") }.getOrNull()).filterNotNull().distinct()
                candidates.forEach { candidate ->
                    val data = runCatching { JSONTokener(candidate).nextValue() }.getOrNull()
                    readSchemaMedia(data, ::addMedia, descriptions)
                }
            }
        }
        val clean = html.replace(Regex("""(?is)<(script|style|noscript)\b[^>]*>.*?</\1\s*>"""), "")
            .replace(Regex("""(?i)</(?:p|div|li|section|article|h[1-6])>"""), "<br>")
        val body = Html.fromHtml(clean, Html.FROM_HTML_MODE_COMPACT).toString().trim()
        val host = connection.url.host.lowercase()
        val appOnly = (host == "douyin.com" || host.endsWith(".douyin.com") ||
            host == "iesdouyin.com" || host.endsWith(".iesdouyin.com")) &&
            Regex("请尝试在抖音.{0,8}内观看").containsMatchIn(body)
        val paragraphs = if (appOnly) descriptions.filterNot {
            "记录美好生活" in it || "请尝试" in it || "抱歉出错" in it
        } else descriptions + body
        val links = Regex("""<a\b[^>]*>""", RegexOption.IGNORE_CASE).findAll(html).mapNotNull { tag ->
            val href = attributes.findAll(tag.value).firstOrNull { it.groupValues[1].equals("href", true) }
                ?.groupValues?.drop(2)?.firstOrNull(String::isNotBlank)?.trim() ?: return@mapNotNull null
            if (href.startsWith("#")) return@mapNotNull null
            runCatching { URL(connection.url, Html.fromHtml(href, 0).toString()) }.getOrNull()
                ?.takeIf { it.protocol in setOf("http", "https") && it.host.isNotBlank() }?.toString()
        }.distinct().take(100).toList()
        PublicPage(paragraphs.filter(String::isNotBlank).joinToString("\n\n").take(60000), media, appOnly, links)
    } finally {
        connection.disconnect()
    }
}

private fun mimeCategory(mime: String): String? = when {
    mime.startsWith("video/") -> "视频"
    mime.startsWith("audio/") -> "音频"
    mime.startsWith("image/") -> "图片"
    else -> null
}

private fun mediaCategory(value: String): String? {
    val uri = android.net.Uri.parse(value)
    val path = uri.path.orEmpty().lowercase()
    val query = uri.encodedQuery.orEmpty().lowercase()
    val ext = path.substringAfterLast('.', "")
    return when {
        ext in setOf("mp4", "webm", "mov", "m4v") || "mime_type=video_mp4" in query || "/video/" in path -> "视频"
        ext in setOf("mp3", "m4a", "wav", "aac", "flac", "ogg") || "/audio/" in path -> "音频"
        ext in setOf("jpg", "jpeg", "png", "webp", "gif", "avif") || "/image/" in path || "/img/" in path -> "图片"
        else -> null
    }
}

private fun readSchemaMedia(
    node: Any?,
    add: (String, String) -> Unit,
    descriptions: MutableSet<String>,
    depth: Int = 0,
) {
    if (depth >= 25) return
    when (node) {
        is JSONArray -> for (index in 0 until minOf(node.length(), 150)) {
            readSchemaMedia(node.opt(index), add, descriptions, depth + 1)
        }
        is JSONObject -> {
            val type = node.optString("@type").substringAfterLast('/')
            val category = when (type) {
                "ImageObject" -> "图片"
                "VideoObject" -> "视频"
                "AudioObject", "MusicRecording" -> "音频"
                else -> null
            }
            if (category != null) add(node.optString("contentUrl"), category)
            val inherited = category ?: when {
                "video" in type.lowercase() -> "视频"
                "audio" in type.lowercase() -> "音频"
                "image" in type.lowercase() || "picture" in type.lowercase() -> "图片"
                else -> null
            }
            val urlKeys = setOf("contenturl", "url", "src", "playaddr", "downloadaddr", "originurl", "play_url", "playurl", "download_url")
            val iterator = node.keys()
            while (iterator.hasNext()) {
                val key = iterator.next()
                val value = node.opt(key)
                if (key.lowercase() in urlKeys && inherited != null) {
                    when (value) {
                        is String -> add(value, inherited)
                        is JSONObject -> readSchemaMedia(value, add, descriptions, depth + 1)
                        is JSONArray -> for (index in 0 until minOf(value.length(), 30)) {
                            (value.opt(index) as? String)?.let { add(it, inherited) }
                        }
                    }
                }
            }
            listOf("image", "thumbnailUrl").forEach { field ->
                when (val value = node.opt(field)) {
                    is String -> add(value, "图片")
                    is JSONArray -> for (index in 0 until minOf(value.length(), 50)) {
                        (value.opt(index) as? String)?.let { add(it, "图片") }
                    }
                }
            }
            if (descriptions.size < 30 && (node.has("aweme_id") || node.has("awemeId") || node.has("video"))) {
                (node.opt("desc") as? String)?.trim()?.takeIf { it.isNotBlank() }?.let { descriptions.add(it) }
            }
            if (descriptions.size < 30 && (category != null || type in setOf("Article", "NewsArticle", "BlogPosting", "WebPage"))) {
                listOf("headline", "name", "description", "articleBody").forEach { field ->
                    node.optString(field).trim().takeIf { it.isNotEmpty() }?.let { descriptions.add(it.take(6000)) }
                }
            }
            val keys = node.keys()
            while (keys.hasNext()) readSchemaMedia(node.opt(keys.next()), add, descriptions, depth + 1)
        }
    }
}



