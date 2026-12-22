package com.example.personalassistant.capture

import android.net.Uri
import android.graphics.Color
import android.widget.FrameLayout
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.suspendCancellableCoroutine
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resume

internal suspend fun inspectRenderedPage(
    host: FrameLayout,
    address: String,
    onProgress: (Int, Int) -> Unit = { _, _ -> },
): PublicPage {
    val requestedMedia = ConcurrentHashMap<String, String>()
    val browser = WebView(host.context)
    browser.settings.apply {
        javaScriptEnabled = true
        domStorageEnabled = true
        allowFileAccess = false
        allowContentAccess = false
        mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW
        mediaPlaybackRequiresUserGesture = false
    }
    browser.webViewClient = object : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
            request.url.scheme !in setOf("http", "https")

        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): android.webkit.WebResourceResponse? {
            if (requestedMedia.size < 80 && request.method == "GET") {
                val url = request.url
                val category = renderedMediaCategory(url.toString())
                if (category != null && url.scheme in setOf("http", "https")) {
                    requestedMedia.putIfAbsent(url.toString(), category)
                }
            }
            return null
        }
    }
    browser.alpha = 0f
    browser.importantForAccessibility = android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
    browser.setBackgroundColor(Color.TRANSPARENT)
    val density = host.resources.displayMetrics.density
    browser.isFocusable = false
    host.addView(browser, FrameLayout.LayoutParams((360 * density).toInt(), (640 * density).toInt()))
    try {
        browser.loadUrl(address)
        var text = ""
        val media = linkedMapOf<String, String>()
        val links = linkedSetOf<String>()
        val playback = linkedSetOf<String>()
        var appOnly = false
        var blobPlayerSeen = false
        var checkedShare = false
        repeat(6) { attempt ->
            onProgress(attempt + 1, 6)
            delay(650)
            val result = withTimeoutOrNull(700) { evaluate(browser) }
            if (result != null) {
                if (!checkedShare && isDouyinPage(address) && isDouyinPage(browser.url.orEmpty())) {
                    val item = result.optJSONObject("shareItem")
                    if (item != null) {
                        checkedShare = true
                        val source = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                            runCatching { resolveShareItem(item) }.getOrNull()
                        }
                        if (source != null) {
                            playback.addAll(source.playbackVideos)
                            media.putAll(source.media)
                        }
                    }
                }
                blobPlayerSeen = blobPlayerSeen || result.optBoolean("blobPlayer")
                result.optJSONArray("links")?.let { array ->
                    for (i in 0 until array.length()) if (links.size < 100) links.add(array.optString(i))
                }
                val body = result.optString("body").trim()
                appOnly = Regex("请尝试在抖音.{0,8}内观看").containsMatchIn(body)
                if (body.length >= text.length && !appOnly) text = body
                val entries = result.optJSONArray("media") ?: JSONArray()
                for (index in 0 until minOf(entries.length(), 60)) {
                    val entry = entries.optJSONArray(index) ?: continue
                    val url = entry.optString(0)
                    val category = entry.optString(1).ifBlank { renderedMediaCategory(url).orEmpty() }
                    if (Uri.parse(url).scheme in setOf("http", "https") && category in setOf("视频", "图片", "音频")) {
                        media.putIfAbsent(url, category)
                        if (category == "视频" && entry.optBoolean(2) && isPlayableCaptureUrl(url)) playback.add(url)
                    }
                }
            }
            media.putAll(requestedMedia)
            // Captions may arrive after the player. Keep sampling until the final pass.
        }
        if (blobPlayerSeen && playback.isEmpty()) {
            val playlists = media.keys.filter { Uri.parse(it).path.orEmpty().endsWith(".m3u8", ignoreCase = true) }
            // A single manifest can be attributed to the page player without guessing among unrelated streams.
            playlists.singleOrNull()?.takeIf(::isPlayableCaptureUrl)?.let(playback::add)
        }
        return PublicPage(text, media, appOnly, links.toList(), playbackVideos = playback.toList())
    } finally {
        browser.stopLoading()
        host.removeView(browser)
        browser.destroy()
    }
}

private fun renderedMediaCategory(value: String): String? {
    val uri = Uri.parse(value)
    val path = uri.path.orEmpty().lowercase()
    val query = uri.encodedQuery.orEmpty().lowercase()
    val extension = path.substringAfterLast('.', "")
    return when {
        extension in setOf("mp4", "webm", "mov", "m4v", "m3u8", "mpd") ||
            "mime_type=video" in query || "/video/" in path -> "视频"
        extension in setOf("mp3", "m4a", "wav", "aac", "flac", "ogg") ||
            "mime_type=audio" in query || "/audio/" in path -> "音频"
        extension in setOf("jpg", "jpeg", "png", "webp", "gif", "avif") ||
            "/image/" in path || "/images/" in path || "/img/" in path -> "图片"
        else -> null
    }
}

private suspend fun evaluate(browser: WebView): JSONObject? = suspendCancellableCoroutine { continuation ->
    browser.evaluateJavascript(
        """
        (() => {
          const media = [];
          let shareItem = null;
          if (/(^|\.)(iesdouyin|douyin)\.com$/i.test(location.hostname)) {
            const id = location.pathname.match(/\/video\/([0-9]{15,22})/)?.[1];
            for (const route of Object.values(window._ROUTER_DATA?.loaderData || {})) {
              const item = route?.videoInfoRes?.item_list?.find(v => id && String(v.aweme_id) === id);
              if (item?.video?.play_addr?.uri && !item.images?.length) {
                shareItem = {video:{play_addr:item.video.play_addr,cover:item.video.cover},desc:item.desc};
                break;
              }
            }
          }
          let blobPlayer = false;
          for (const [selector, category] of [['video, video source','视频'],['audio, audio source','音频'],['img, picture source','图片']]) {
            for (const element of Array.from(document.querySelectorAll(selector)).slice(0, 20)) {
              const url = element.currentSrc || element.src || element.getAttribute('data-src') || element.getAttribute('data-original');
              if (url && !url.startsWith('data:') && !url.startsWith('blob:')) media.push([url, category, element.tagName === 'VIDEO' && !!element.currentSrc && element.videoWidth > 0]);
              const srcset = element.srcset || element.getAttribute('srcset') || '';
              for (const part of srcset.split(',')) { const candidate = part.trim().split(/\\s+/)[0]; if (candidate && !candidate.startsWith('data:')) media.push([candidate, category]); }
              if (element.tagName === 'VIDEO') {
                if ((element.currentSrc || element.src || "").startsWith("blob:") && element.videoWidth > 0) blobPlayer = true;
                element.muted = true;
                if (element.paused) element.play().catch(() => {});
              }
            }
          }
          for (const node of document.querySelectorAll('meta[property^="og:"][content], meta[name="twitter:image"][content]')) {
            const property = (node.getAttribute('property') || node.getAttribute('name') || '').toLowerCase();
            if (!/^(og:(video|audio|image)(:url|:secure_url)?|twitter:image)$/.test(property)) continue;
            const category = property.includes('video') ? '视频' : property.includes('audio') ? '音频' : '图片';
            const url = node.getAttribute('content'); if (url) media.push([url, category]);
          }
          for (const entry of performance.getEntriesByType('resource').slice(-160)) {
            const url = entry.name || ''; if (/^https?:/i.test(url)) media.push([url, '']);
          }
          const pageLinks = Array.from(document.links).filter(a => a.getAttribute('href') && !a.getAttribute('href').startsWith('#') && /^https?:$/.test(a.protocol)).map(a => a.href);
          const isZhihu = location.hostname === 'zhihu.com' || location.hostname.endsWith('.zhihu.com');
          const zhihuBody = isZhihu
            ? Array.from(document.querySelectorAll('.Post-RichText, .RichContent-inner .RichText, .RichText.ztext, .story .content'))
                .map(node => node.innerText?.trim()).find(Boolean)
            : '';
          const article = document.querySelector('article, [role="article"], main');
          const visible = zhihuBody || article?.innerText?.trim() || document.body?.innerText || '';
          const captions = Array.from(document.querySelectorAll('meta[name="description"],meta[property="og:description"],meta[name="twitter:description"]')).map(m => m.content).filter(t => t && !visible.includes(t));
          return JSON.stringify({media, shareItem, blobPlayer, links: [...new Set(pageLinks)].slice(0,100), body: [...new Set([visible,...captions])].join('\n').slice(0,60000)});
        })()
        """.trimIndent()
    ) { encoded ->
        if (continuation.isActive) {
            continuation.resume(runCatching {
                JSONObject(JSONTokener(encoded).nextValue() as String)
            }.getOrNull())
        }
    }
}


