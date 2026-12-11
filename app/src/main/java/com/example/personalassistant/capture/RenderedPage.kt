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

internal suspend fun inspectRenderedPage(host: FrameLayout, address: String): PublicPage {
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
            if (requestedMedia.size < 50 && request.method == "GET") {
                val url = request.url
                val category = when (url.path.orEmpty().substringAfterLast('.').lowercase()) {
                    "mp4", "webm", "mov", "m4v" -> "视频"
                    "mp3", "m4a", "wav", "aac", "flac", "ogg" -> "音频"
                    else -> null
                }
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
        var appOnly = false
        repeat(8) {
            delay(1100)
            val result = withTimeoutOrNull(1000) { evaluate(browser) }
            if (result != null) {
                val body = result.optString("body").trim()
                appOnly = Regex("请尝试在抖音.{0,8}内观看").containsMatchIn(body)
                if (body.isNotBlank() && !appOnly) text = body.take(12000)
                val entries = result.optJSONArray("media") ?: JSONArray()
                for (index in 0 until minOf(entries.length(), 60)) {
                    val entry = entries.optJSONArray(index) ?: continue
                    val url = entry.optString(0)
                    val category = entry.optString(1)
                    if (Uri.parse(url).scheme in setOf("http", "https") && category in setOf("视频", "图片", "音频")) {
                        media.putIfAbsent(url, category)
                    }
                }
            }
            media.putAll(requestedMedia)
            if (media.containsValue("视频") && text.isNotBlank()) return PublicPage(text, media.toMap(), appOnly)
        }
        return PublicPage(text, media, appOnly)
    } finally {
        browser.stopLoading()
        host.removeView(browser)
        browser.destroy()
    }
}

private suspend fun evaluate(browser: WebView): JSONObject? = suspendCancellableCoroutine { continuation ->
    browser.evaluateJavascript(
        """
        (() => {
          const media = [];
          for (const [selector, category] of [['video, video source','视频'],['audio, audio source','音频'],['img','图片']]) {
            for (const element of Array.from(document.querySelectorAll(selector)).slice(0, 20)) {
              const url = element.currentSrc || element.src;
              if (url) media.push([url, category]);
              if (element.tagName === 'VIDEO') {
                element.muted = true;
                if (element.paused) element.play().catch(() => {});
              }
            }
          }
          return JSON.stringify({media, body: (document.body?.innerText || '').slice(0,12000)});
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

