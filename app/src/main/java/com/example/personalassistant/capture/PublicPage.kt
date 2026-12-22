package com.example.personalassistant.capture

import android.text.Html
import java.net.URL
import java.net.HttpURLConnection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

internal data class PublicPage(
    val text: String,
    val media: Map<String, String>,
    val appOnly: Boolean = false,
    val links: List<String> = emptyList(),
    val source: String? = null,
    val playbackVideos: List<String> = emptyList(),
)

internal fun isDouyinPage(value: String): Boolean {
    val host = android.net.Uri.parse(value).host.orEmpty().lowercase()
    return host == "douyin.com" || host.endsWith(".douyin.com") ||
        host == "iesdouyin.com" || host.endsWith(".iesdouyin.com")
}

internal fun isPlayableCaptureUrl(value: String): Boolean {
    val uri = android.net.Uri.parse(value)
    if (uri.scheme !in setOf("http", "https") || uri.host.isNullOrBlank()) return false
    val path = uri.path.orEmpty().lowercase()
    return !path.endsWith(".mpd") &&
        path.split('/').none { it in setOf("playwm", "download", "downloadwm") } &&
        uri.getQueryParameter("watermark")?.lowercase() !in setOf("1", "true")
}

private fun readPlaybackUrls(node: Any?, add: (String) -> Unit, depth: Int = 0) {
    if (depth >= 24) return
    fun readAddress(address: Any?) {
        when (address) {
            is String -> add(address)
            is JSONArray -> repeat(minOf(address.length(), 12)) { index ->
                (address.opt(index) as? String)?.let(add)
            }
            is JSONObject -> {
                for (key in listOf("urlList", "url_list", "url", "src")) {
                    val value = address.opt(key)
                    if (value is String) add(value)
                    if (value is JSONArray) repeat(minOf(value.length(), 12)) {
                        (value.opt(it) as? String)?.let(add)
                    }
                }
            }
        }
    }
    when (node) {
        is JSONObject -> {
            for (key in listOf("playAddr", "play_addr", "playUrl", "play_url")) readAddress(node.opt(key))
            val keys = node.keys()
            while (keys.hasNext()) readPlaybackUrls(node.opt(keys.next()), add, depth + 1)
        }
        is JSONArray -> repeat(minOf(node.length(), 100)) { readPlaybackUrls(node.opt(it), add, depth + 1) }
    }
}

internal fun mergePageText(primary: String, fallback: String): String {
    val lines = primary.lines().map { it.trim() }.toHashSet()
    val extra = fallback.lineSequence().map { it.trim() }.filter { it.isNotEmpty() && lines.add(it) }.joinToString("\n")
    return listOf(primary.trim(), extra).filter { it.isNotBlank() }.joinToString("\n\n")
}

internal suspend fun readPublicPage(url: String): PublicPage = withContext(Dispatchers.IO) {
    if (isDouyinPage(url)) {
        val share = try {
            readDouyinShare(url)
        } catch (_: java.net.SocketTimeoutException) {
            runCatching { readDouyinShare(url) }.getOrNull()
        } catch (_: Exception) { null }
        if (share != null) return@withContext share
    }
    // X's rendered post page is a JavaScript shell and commonly blocks unauthenticated WebViews.
    // Its public embed/syndication response can provide a single public post without scraping a timeline.
    val xPostId = xPostId(url)
    if (xPostId != null) readXPost(xPostId)?.let { return@withContext it }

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
        val playback = linkedSetOf<String>()
        val douyin = isDouyinPage(connection.url.toString())
        fun addPublicPlayerSource(raw: String) {
            if (!douyin || raw.isBlank() || playback.size >= 20) return
            val candidate = runCatching { URL(connection.url, Html.fromHtml(raw, 0).toString()).toString() }.getOrNull()
            if (candidate != null && isPlayableCaptureUrl(candidate)) playback.add(candidate)
        }
        fun addMedia(raw: String, category: String) {
            if (raw.isBlank() || media.size >= 50) return
            val resolved = runCatching { URL(connection.url, Html.fromHtml(raw, 0).toString()) }.getOrNull()
            if (resolved != null && resolved.protocol in setOf("http", "https") && resolved.host.isNotBlank()) {
                media.putIfAbsent(resolved.toString(), category)
            }
        }
        val descriptions = linkedSetOf<String>()
        // Zhihu often server-renders the answer/article even when js-initialData has no
        // entities (for example, /en/answer/{id}). Prefer the actual rich-text node.
        var zhihuBody = ""
        val zhihuUrl = connection.url
        val zhihuHost = zhihuUrl.host.lowercase()
        if (zhihuHost == "zhihu.com" || zhihuHost.endsWith(".zhihu.com")) {
            zhihuBody = extractZhihuRenderedBody(html)
        }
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
            if (kind == "video") addPublicPlayerSource(values["src"].orEmpty())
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
                urlAttribute?.groupValues?.drop(2)?.firstOrNull(String::isNotEmpty)?.let {
                    addMedia(it, category)
                    if (category == "视频") addPublicPlayerSource(it)
                }
            }
        }
        val jsonScripts = Regex("""(?is)<script\b([^>]*)>(.*?)</script\s*>""")
        jsonScripts.findAll(html).forEach { script ->
            val markup = script.groupValues[1]
            val settings = attributes.findAll(markup).associate {
                it.groupValues[1].lowercase() to it.groupValues.drop(2).firstOrNull(String::isNotEmpty).orEmpty()
            }
            val raw = script.groupValues[2].trim()
            if ((zhihuHost == "zhihu.com" || zhihuHost.endsWith(".zhihu.com")) &&
                settings["id"] == "js-initialData" && zhihuBody.isBlank()) {
                zhihuBody = readZhihuBody(zhihuUrl.path, raw)
            }
            val isStructured = settings["type"]?.lowercase() in setOf("application/ld+json", "application/json") ||
                settings["id"] in setOf("__NEXT_DATA__", "RENDER_DATA", "SIGI_STATE", "__UNIVERSAL_DATA_FOR_REHYDRATION__")
            if (isStructured || raw.startsWith("{") || raw.startsWith("[")) {
                val candidates = listOf(raw, runCatching { java.net.URLDecoder.decode(raw, "UTF-8") }.getOrNull()).filterNotNull().distinct()
                candidates.forEach { candidate ->
                    val data = runCatching { JSONTokener(candidate).nextValue() }.getOrNull()
                    readSchemaMedia(data, ::addMedia, descriptions)
                    if (douyin) readPlaybackUrls(data, ::addPublicPlayerSource)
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
        } else if (zhihuBody.isNotBlank()) listOf(zhihuBody) + descriptions
        else descriptions + body
        val links = Regex("""<a\b[^>]*>""", RegexOption.IGNORE_CASE).findAll(html).mapNotNull { tag ->
            val href = attributes.findAll(tag.value).firstOrNull { it.groupValues[1].equals("href", true) }
                ?.groupValues?.drop(2)?.firstOrNull(String::isNotBlank)?.trim() ?: return@mapNotNull null
            if (href.startsWith("#")) return@mapNotNull null
            runCatching { URL(connection.url, Html.fromHtml(href, 0).toString()) }.getOrNull()
                ?.takeIf { it.protocol in setOf("http", "https") && it.host.isNotBlank() }?.toString()
        }.distinct().take(100).toList()
        PublicPage(paragraphs.filter(String::isNotBlank).joinToString("\n\n").take(60000), media, appOnly, links,
            source = "zhihu-body".takeIf { zhihuBody.isNotBlank() }, playbackVideos = playback.toList())
    } finally {
        connection.disconnect()
    }
}

/** Extracts Zhihu's server-rendered rich text without depending on its changing React state shape. */
private fun extractZhihuRenderedBody(html: String): String {
    val tags = Regex("""(?is)<([a-z][a-z0-9:-]*)\b[^>]*>""")
    val classAttribute = Regex("""(?is)\bclass\s*=\s*(?:"([^"]*)"|'([^']*)')""")
    val candidates = mutableListOf<String>()
    for (opening in tags.findAll(html)) {
        val tagName = opening.groupValues[1].lowercase()
        if (tagName !in setOf("div", "article", "section")) continue
        val className = classAttribute.find(opening.value)?.let {
            it.groupValues[1].ifBlank { it.groupValues[2] }
        }.orEmpty()
        val normalized = className.lowercase()
        val isRichText = "post-richtext" in normalized ||
            ("richtext" in normalized && "ztext" in normalized)
        if (!isRichText) continue

        val token = Regex("""(?is)</?${Regex.escape(tagName)}\b[^>]*>""")
        var depth = 0
        var end = -1
        for (match in token.findAll(html, opening.range.first)) {
            val isClose = match.value.startsWith("</")
            val isVoid = match.value.endsWith("/>")
            if (isClose) {
                depth--
                if (depth == 0) { end = match.range.last + 1; break }
            } else if (!isVoid) {
                depth++
            }
        }
        if (end <= opening.range.first) continue
        val fragment = html.substring(opening.range.first, end)
            .replace(Regex("""(?is)<(script|style|noscript)\b[^>]*>.*?</\1\s*>"""), " ")
        val text = Html.fromHtml(fragment, Html.FROM_HTML_MODE_COMPACT).toString()
            .replace('\u00a0', ' ').lineSequence().map(String::trim)
            .filter(String::isNotEmpty).joinToString("\n").trim()
        if (text.isNotBlank()) candidates.add(text)
    }
    return candidates.maxByOrNull(String::length).orEmpty()
}

private fun readZhihuBody(path: String, raw: String): String {
    val segments = path.trim('/').split('/')
    val (collection, id) = when {
        segments.size == 4 && segments[0] == "question" && segments[2] == "answer" -> "answers" to segments[3]
        segments.size == 2 && segments[0] == "p" -> "articles" to segments[1]
        else -> return ""
    }
    val content = runCatching { JSONObject(raw) }.getOrNull()
        ?.optJSONObject("initialState")?.optJSONObject("entities")
        ?.optJSONObject(collection)?.optJSONObject(id)?.optString("content").orEmpty()
    return Html.fromHtml(content, Html.FROM_HTML_MODE_COMPACT).toString().trim()
}

private fun xPostId(rawUrl: String): String? {
    val uri = runCatching { java.net.URI(rawUrl) }.getOrNull() ?: return null
    val host = uri.host?.lowercase()?.removePrefix("www.") ?: return null
    if (host !in setOf("x.com", "twitter.com", "mobile.twitter.com")) return null
    return Regex("/(?:[^/]+/)?status/(\\d+)", RegexOption.IGNORE_CASE)
        .find(uri.path.orEmpty())?.groupValues?.getOrNull(1)
}

private fun readXPost(postId: String): PublicPage? {
    val endpoint = URL("https://cdn.syndication.twimg.com/tweet-result?id=$postId&lang=en&token=${syndicationToken(postId)}")
    val connection = endpoint.openConnection() as HttpURLConnection
    connection.connectTimeout = 8000
    connection.readTimeout = 10000
    connection.instanceFollowRedirects = true
    connection.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 Chrome/131.0.0.0 Mobile Safari/537.36")
    connection.setRequestProperty("Accept", "application/json")
    try {
        if (connection.responseCode !in 200..299) return null
        val raw = connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText().take(1_000_000) }
        val response = runCatching { JSONObject(JSONTokener(raw)) }.getOrNull() ?: return null
        val post = if (response.optString("__typename") == "TweetWithVisibilityResults") response.optJSONObject("tweet") ?: response else response
        if (post.optString("__typename") == "TweetTombstone") return null
        val legacy = post.optJSONObject("legacy")
        val postText = post.optString("text").ifBlank { legacy?.optString("full_text").orEmpty() }
        if (postText.isBlank()) return null
        val user = post.optJSONObject("user") ?: legacy?.optJSONObject("user")
        val authorName = user?.optString("name").orEmpty()
        val handle = user?.optString("screen_name").orEmpty()
        val media = linkedMapOf<String, String>()
        val playback = linkedSetOf<String>()
        val douyin = isDouyinPage(connection.url.toString())
        fun addPublicPlayerSource(raw: String) {
            if (!douyin || raw.isBlank() || playback.size >= 20) return
            val candidate = runCatching { URL(connection.url, Html.fromHtml(raw, 0).toString()).toString() }.getOrNull()
            if (candidate != null && isPlayableCaptureUrl(candidate)) playback.add(candidate)
        }
        val altText = mutableListOf<String>()
        fun addMedia(raw: String?, category: String) {
            if (raw.isNullOrBlank() || media.size >= 50) return
            val uri = runCatching { android.net.Uri.parse(raw) }.getOrNull() ?: return
            val host = uri.host?.lowercase().orEmpty()
            if (uri.scheme == "https" && (host == "twimg.com" || host.endsWith(".twimg.com"))) {
                media.putIfAbsent(uri.toString(), category)
            }
        }
        fun readMediaArray(items: org.json.JSONArray?) {
            if (items == null) return
            for (index in 0 until minOf(items.length(), 50)) {
                val item = items.optJSONObject(index) ?: continue
                val type = item.optString("type")
                val videoInfo = item.optJSONObject("video_info") ?: item.optJSONObject("videoInfo")
                val photoUrl = item.optString("media_url_https").ifBlank { item.optString("url") }
                if (photoUrl.isNotBlank() && type != "video" && type != "animated_gif" && videoInfo == null) addMedia(photoUrl, "图片")
                item.optString("alt_text").ifBlank { item.optString("ext_alt_text") }
                    .takeIf { it.isNotBlank() }?.let(altText::add)
                if (type == "video" || videoInfo != null) {
                    val variants = videoInfo?.optJSONArray("variants") ?: JSONArray()
                    val bestMp4 = (0 until variants.length()).mapNotNull { variants.optJSONObject(it) }
                        .filter { it.optString("content_type").ifBlank { it.optString("type") }.contains("mp4", ignoreCase = true) }
                        .maxByOrNull { it.optInt("bitrate", 0) }
                    addMedia(bestMp4?.optString("url").orEmpty().ifBlank { bestMp4?.optString("src") }, "视频")
                }
                val audioInfo = item.optJSONObject("audio_info") ?: item.optJSONObject("audioInfo")
                if (type == "audio" || audioInfo != null) {
                    val variants = audioInfo?.optJSONArray("variants") ?: JSONArray()
                    val audio = (0 until variants.length()).mapNotNull { variants.optJSONObject(it) }
                        .maxByOrNull { it.optInt("bitrate", 0) }
                    addMedia(audio?.optString("url").orEmpty().ifBlank { audio?.optString("src") }, "音频")
                }
            }
        }
        readMediaArray(post.optJSONArray("photos"))
        readMediaArray(post.optJSONArray("mediaDetails"))
        readMediaArray(legacy?.optJSONObject("extended_entities")?.optJSONArray("media"))
        val video = post.optJSONObject("video")
        val videoInfo = video?.optJSONObject("video_info") ?: video?.optJSONObject("videoInfo") ?: video
        if (videoInfo != null) {
            val variants = videoInfo.optJSONArray("variants") ?: JSONArray()
            val bestMp4 = (0 until variants.length()).mapNotNull { variants.optJSONObject(it) }
                .filter { it.optString("content_type").ifBlank { it.optString("type") }.contains("mp4", ignoreCase = true) }
                .maxByOrNull { it.optInt("bitrate", 0) }
            addMedia(bestMp4?.optString("url").orEmpty().ifBlank { bestMp4?.optString("src") }, "视频")
        }
        val audio = post.optJSONObject("audio")
        if (audio != null) {
            val variants = audio.optJSONArray("variants") ?: JSONArray()
            val bestAudio = (0 until variants.length()).mapNotNull { variants.optJSONObject(it) }
                .maxByOrNull { it.optInt("bitrate", 0) }
            addMedia(bestAudio?.optString("url").orEmpty().ifBlank { bestAudio?.optString("src") }, "音频")
        }
        val body = buildString {
            if (authorName.isNotBlank() || handle.isNotBlank()) {
                append(authorName)
                if (handle.isNotBlank()) append(" (@").append(handle).append(')')
                appendLine()
            }
            append(postText)
            altText.distinct().forEach { appendLine().append("图片说明：").append(it) }
        }
        return PublicPage(body.take(60000), media, links = emptyList(), source = "x-syndication")
    } catch (_: Exception) {
        return null
    } finally {
        connection.disconnect()
    }
}

/** Mirrors the token used by the public syndication clients (react-tweet and yt-dlp). */
private fun syndicationToken(id: String): String {
    val value = (id.toDouble() / 1.0e15) * Math.PI
    val whole = value.toLong()
    var fraction = value - whole
    val digits = "0123456789abcdefghijklmnopqrstuvwxyz"
    val fractional = StringBuilder()
    var place = 36.0
    var accumulated = 0.0
    for (index in 0 until 16) {
        fraction *= 36.0
        val digit = fraction.toInt().coerceIn(0, 35)
        fractional.append(digits[digit])
        accumulated += digit / place
        if (whole + accumulated == value) break
        fraction -= digit
        place *= 36.0
    }
    return (whole.toString(36) + fractional).replace("0", "").replace(".", "")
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



