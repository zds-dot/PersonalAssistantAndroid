package com.example.personalassistant.capture

import com.example.personalassistant.isRedThemeEnabled

import android.app.Service
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import android.content.Intent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.IntentFilter
import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.graphics.PixelFormat
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.webkit.CookieManager
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.CheckBox
import android.widget.ImageView
import android.graphics.Color
import android.graphics.Typeface
import android.text.TextUtils
import android.os.Handler
import android.os.Looper

class FloatingAssistantService : Service() {
    private lateinit var windowManager: WindowManager
    private var bubble: TextView? = null
    private var panel: LinearLayout? = null
    private var expanded = false
    private val scope = MainScope()
    private var lookup: Job? = null
    private val derivedFiles = mutableSetOf<java.io.File>()
    private var bubbleParams: WindowManager.LayoutParams? = null
    private val uiHandler = Handler(Looper.getMainLooper())
    private var pendingSharedLink: String? = null
    private var pendingAutoParse = false
    private var parseLinkAction: (() -> Unit)? = null
    private val updatePage = Runnable {
        currentPageLink.takeIf { it.isNotBlank() && linkField?.text.isNullOrBlank() }?.let { linkField?.setText(it) }
        refreshResults?.invoke()
    }

    private var navigationRegistered = false
    private val systemNavigation = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (expanded && intent.action == Intent.ACTION_CLOSE_SYSTEM_DIALOGS) collapse()
        }
    }

    override fun onCreate() {
        super.onCreate()
        if (!Settings.canDrawOverlays(this)) { stopSelf(); return }
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        androidx.core.content.ContextCompat.registerReceiver(
            this, systemNavigation, IntentFilter(Intent.ACTION_CLOSE_SYSTEM_DIALOGS),
            androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        navigationRegistered = true
        showBubble()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_OPEN_SHARED_LINK) {
            val link = intent.getStringExtra(EXTRA_SHARED_LINK)?.trim().orEmpty()
            if (webLink(link) != null) {
                pendingSharedLink = link
                pendingAutoParse = true
                val field = linkField
                if (expanded && field != null) {
                    field.setText(link)
                    field.setSelection(link.length)
                    pendingSharedLink = null
                    field.post {
                        if (pendingAutoParse) {
                            pendingAutoParse = false
                            parseLinkAction?.invoke()
                        }
                    }
                } else if (!expanded) {
                    showPanel()
                }
            }
        }
        return START_STICKY
    }

    private fun params(width: Int, height: Int) = WindowManager.LayoutParams(
        width, height,
        if (Build.VERSION.SDK_INT >= 26) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY else WindowManager.LayoutParams.TYPE_PHONE,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
        PixelFormat.TRANSLUCENT
    ).apply { gravity = Gravity.TOP or Gravity.END; x = 18; y = 220 }

    private fun showBubble() {
        val view = TextView(this).apply {
            gravity = Gravity.CENTER
            contentDescription = "悬浮采集助手，点击采集当前页面，长按关闭"
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(if (redThemeEnabled()) 0xffFFC453.toInt() else 0xff283750.toInt())
                setStroke(dp(2), accentColor())
            }
            elevation = 12f
            setOnLongClickListener { stopSelf(); true }
        }
        bubble = view
        val layout = params(dp(22), dp(22)).apply { flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN }
        bubbleParams = layout
        var downX = 0f
        var downY = 0f
        var originX = 0
        var originY = 0
        var moved = false
        view.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX; downY = event.rawY
                    originX = layout.x; originY = layout.y; moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - downX).toInt()
                    val dy = (event.rawY - downY).toInt()
                    if (kotlin.math.abs(dx) + kotlin.math.abs(dy) > 8) moved = true
                    layout.x = (originX - dx).coerceAtLeast(0)
                    layout.y = (originY + dy).coerceAtLeast(0)
                    runCatching { windowManager.updateViewLayout(view, layout) }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) { if (expanded) collapse() else showPanel() }
                    true
                }
                else -> true
            }
        }
        windowManager.addView(view, layout)
    }

    private fun showPanel() {
        if (expanded) return
        expanded = true

        val sourceApp = PageCaptureAccessibilityService.foregroundApp?.invoke()
        var dismissEditor: (() -> Unit)? = null
        val root = object : LinearLayout(this) {
            override fun dispatchKeyEvent(event: KeyEvent): Boolean {
                if (event.keyCode == KeyEvent.KEYCODE_BACK) {
                    if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) {
                        dismissEditor?.invoke() ?: collapse()
                    }
                    return true
                }
                return super.dispatchKeyEvent(event)
            }

            override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
                super.onWindowFocusChanged(hasWindowFocus)
                if (!hasWindowFocus) {
                    postDelayed({
                        if (panel === this && !hasWindowFocus()) collapse()
                    }, 200)
                }
            }
        }.apply {
            orientation = LinearLayout.VERTICAL
            isFocusableInTouchMode = true
            setPadding(dp(16), dp(12), dp(16), dp(12))
            background = GradientDrawable().apply {
                setColor(if (redThemeEnabled()) 0xffFFF4D4.toInt() else Color.rgb(32, 42, 64))
                cornerRadius = 0f
            }
        }
        val browserHost = android.widget.FrameLayout(this)
        val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        top.addView(label("←", 26f, panelInk(), true).apply { contentDescription = "返回并收起采集面板"; setOnClickListener { collapse() } }, LinearLayout.LayoutParams(dp(48), dp(52)))
        top.addView(label("页面感知与提取", 20f, panelInk(), true), LinearLayout.LayoutParams(0, dp(52), 1f))
        root.addView(top)
        root.addView(browserHost, LinearLayout.LayoutParams(0, 0))

        val urlRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(10, 2, 10, 2); background = rounded(0xff141d32.toInt(), 12) }
        val link = EditText(this).apply { hint = "粘贴或解析链接（可选）"; textSize = 15f; setSingleLine(true); setTextColor(panelInk()); setHintTextColor(if (redThemeEnabled()) 0xff555555.toInt() else 0xffd6e2f7.toInt()); setBackgroundColor(Color.TRANSPARENT) }
        linkField = link
        pendingSharedLink?.let { sharedLink ->
            link.setText(sharedLink)
            link.setSelection(sharedLink.length)
            pendingSharedLink = null
        }
        urlRow.addView(label("🔗", 18f, panelInk()), LinearLayout.LayoutParams(36, 48))
        urlRow.addView(link, LinearLayout.LayoutParams(0, dp(52), 1f))
        var publicPage: PublicPage? = null
        var linkReadFailed = false
        var sourceInputLink: String? = null
        var derivedAudioFailed = 0
        var selectedText = true
        var exportText = ""
        val customNames = mutableMapOf<String, String>()
        val textKey = "body"
        var shareCaption = ""
        var readingBody = false
        val feedback = label("", 14f, 0xffc0cee2.toInt()).apply { visibility = View.GONE }
        fun showFeedback(message: String) {
            feedback.text = message
            feedback.visibility = if (message.isBlank()) View.GONE else View.VISIBLE
        }
        val confirmLink: () -> Unit = {
            val value = Regex("https?://[^\\s<>，。]+", RegexOption.IGNORE_CASE)
                .find(link.text.toString())?.value?.trimEnd(')', ',', '.')?.let(::webLink)
            if (value == null) {
                android.widget.Toast.makeText(this, "请粘贴带链接的分享文字", android.widget.Toast.LENGTH_SHORT).show()
            } else {
                lookup?.cancel()
                showFeedback("正在读取链接…")
                publicPage = null
                linkReadFailed = false
                derivedAudioFailed = 0
                if (sourceInputLink != value) {
                    dismissEditor?.invoke()
                    customNames.clear()
                }
                sourceInputLink = value
                shareCaption = link.text.toString().replace(value, "").trim()
                readingBody = true
                selectedText = true
                link.setText(value)
                refreshResults?.invoke()
                lookup = scope.launch {
                    val initial = try {
                        readPublicPage(value)
                    } catch (error: CancellationException) {
                        throw error
                    } catch (_: Exception) {
                        null
                    }
                    publicPage = if (isDouyinPage(value)) initial?.copy(media = initial.media.filterValues { it != "视频" }) else initial
                    refreshResults?.invoke()
                    if (initial?.source !in setOf("x-syndication", "douyin-share") && (initial == null || initial.text.isNotBlank() || initial.appOnly || initial.media.isEmpty() || initial.media.keys.singleOrNull() != value)) {
                        showFeedback("正在读取网页播放器…")
                        val rendered = try {
                            inspectRenderedPage(browserHost, value) { current, total ->
                                showFeedback("网页播放器读取中 $current/$total")
                            }
                        } catch (error: CancellationException) {
                            throw error
                        } catch (_: Exception) {
                            null
                        }
                        if (rendered != null) {
                            publicPage = PublicPage(
                                if (initial?.source == "zhihu-body") initial.text
                                else mergePageText(rendered.text, initial?.text.orEmpty()),
                                initial?.media.orEmpty() + rendered.media,
                                rendered.appOnly || initial?.appOnly == true,
                                (initial?.links.orEmpty() + rendered.links).distinct(),
                                initial?.source ?: rendered.source,
                                (rendered.playbackVideos + initial?.playbackVideos.orEmpty()).distinct(),
                            )
                        }
                        linkReadFailed = initial == null && rendered == null
                        refreshResults?.invoke()
                    }
                    if (isDouyinPage(value)) publicPage = publicPage?.let { result ->
                        val playback = result.playbackVideos.firstOrNull(::isPlayableCaptureUrl)
                        result.copy(media = result.media.filterValues { it != "视频" } +
                            (playback?.let { mapOf(it to "视频") } ?: emptyMap()))
                    }
                    val page = publicPage
                    readingBody = false
                    refreshResults?.invoke()
                    val videos = page?.media.orEmpty().filterValues { it == "视频" }.keys
                    if (page != null && videos.isNotEmpty()) {
                        val found = page.media.toMutableMap()
                        val slots = Semaphore(2)
                        var completed = 0
                        showFeedback("正在分离视频音轨（0/${videos.size}）…")
                        coroutineScope {
                            for (url in videos) launch {
                                slots.withPermit {
                                    try {
                                        val file = deriveCapturedAudio(applicationContext, url)
                                        derivedFiles.add(file)
                                        found[Uri.fromFile(file).toString()] = "音频"
                                        publicPage = page.copy(media = found.toMap())
                                        refreshResults?.invoke()
                                    } catch (cancelled: CancellationException) {
                                        throw cancelled
                                    } catch (_: Exception) {
                                        derivedAudioFailed++
                                    }
                                    completed++
                                    showFeedback("正在分离视频音轨（$completed/${videos.size}）…")
                                }
                            }
                        }
                    }
                    refreshResults?.invoke()
                    showFeedback(when {
                        linkReadFailed -> "读取链接失败"
                        isDouyinPage(value) && page?.media?.containsValue("视频") != true -> "未获得抖音播放器的视频源"
                        page?.text.isNullOrBlank() -> "网页未提供可读正文，请检查采集结果"
                        derivedAudioFailed > 0 -> "解析完成，$derivedAudioFailed 个视频未能分离音轨"
                        else -> "解析完成"
                    })
                }
            }
        }
        parseLinkAction = confirmLink
        urlRow.addView(action("确认", confirmLink).apply {
            setSingleLine(true)
            setPadding(dp(4), 0, dp(4), 0)
        }, LinearLayout.LayoutParams(dp(80), dp(44)))
        val urlParams = LinearLayout.LayoutParams(-1, dp(56)).apply { topMargin = dp(12) }
        root.addView(urlRow, urlParams)
        // Keep the editor outside the list: results can refresh while audio is being extracted.
        val renameRow = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            background = rounded(0xff141d32.toInt(), 12)
            visibility = View.GONE
        }
        val filename = EditText(this).apply {
            setSingleLine(true)
            textSize = 16f
            setTextColor(panelInk())
            setSelectAllOnFocus(true)
            imeOptions = EditorInfo.IME_ACTION_DONE
            contentDescription = "文件名"
        }
        val suffix = label("", 14f, panelInk())
        val keyboard = getSystemService(InputMethodManager::class.java)
        val selected = linkedMapOf<String, CheckBox>()
        var textBox: CheckBox? = null
        var editingKey = ""
        var editingExtension = ""
        fun finishRename(): Boolean {
            if (dismissEditor == null) return true
            val stem = captureStem(filename.text.toString(), editingExtension)
            if (stem.isEmpty()) {
                filename.error = "请输入文件名"
                return false
            }
            customNames[editingKey] = stem
            val current = if (editingKey == textKey) textBox else selected[editingKey]
            current?.text = "$stem.$editingExtension"
            dismissEditor?.invoke()
            return true
        }
        fun dismissRename() {
            dismissEditor = null
            filename.error = null
            keyboard.hideSoftInputFromWindow(filename.windowToken, 0)
            renameRow.visibility = View.GONE
            urlRow.visibility = View.VISIBLE
            root.requestFocus()
        }
        renameRow.addView(filename, LinearLayout.LayoutParams(0, -1, 1f))
        renameRow.addView(suffix)
        renameRow.addView(action("取消") { dismissRename() }, LinearLayout.LayoutParams(dp(60), dp(44)))
        renameRow.addView(action("完成") { finishRename() }, LinearLayout.LayoutParams(dp(60), dp(44)))
        root.addView(renameRow, LinearLayout.LayoutParams(-1, dp(56)).apply { topMargin = dp(12) })
        filename.setOnEditorActionListener { _, id, _ ->
            if (id == EditorInfo.IME_ACTION_DONE) { finishRename(); true } else false
        }
        root.addView(feedback)

        root.addView(label("可提取内容  ·  多选", 17f, panelInk(), true).apply { setPadding(4, 16, 4, 8) })
        val scroll = ScrollView(this)
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(list)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))

        val bottom = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        val all = CheckBox(this).apply { setText("全选"); setTextColor(panelInk()) }
        fun addNameButton(row: LinearLayout, box: CheckBox, key: String, extension: String, defaultName: String) {
            val original = box.text
            customNames[key]?.let { box.text = "$it.$extension" }
            val button = action("改名") {
                if (!finishRename()) return@action
                editingKey = key
                editingExtension = extension
                dismissEditor = ::dismissRename
                urlRow.visibility = View.GONE
                renameRow.visibility = View.VISIBLE
                suffix.text = ".$extension"
                filename.setText(customNames[key] ?: defaultName)
                filename.requestFocus()
                filename.selectAll()
                filename.post { if (filename.hasFocus()) keyboard.showSoftInput(filename, 0) }
            }.apply {
                contentDescription = "改名：$original"
                setPadding(0, 0, 0, 0)
            }
            row.addView(button, LinearLayout.LayoutParams(dp(56), dp(40)))
        }
        var updatingSelection = false
        fun syncSelection() {
            updatingSelection = true
            all.isEnabled = selected.isNotEmpty() || textBox != null
            all.isChecked = all.isEnabled && selected.values.all { it.isChecked } && (textBox?.isChecked != false)
            updatingSelection = false
        }
        all.setOnCheckedChangeListener { _, checked ->
            if (!updatingSelection) {
                updatingSelection = true
                selected.values.forEach { it.isChecked = checked }
                textBox?.isChecked = checked
                updatingSelection = false
            }
        }
        refreshResults = {
            val previouslySelected = selected.mapValues { it.value.isChecked }
            selected.clear()
            list.removeAllViews()
            val sourceLink = sourceInputLink ?: Regex("https?://[^\\s<>\"“”]+", RegexOption.IGNORE_CASE)
                .find(link.text.toString())?.value?.trimEnd('.', ',', ')', '，', '。', '）', '】', '！', '；')?.let(::webLink)
            val links = listOfNotNull(sourceLink)
            val candidates = (publicPage?.media?.keys.orEmpty() + links).distinct()
            val body = if (publicPage == null && !readingBody && !linkReadFailed) currentPageText else mergePageText(publicPage?.text.orEmpty(), shareCaption)
            exportText = body
            val textContent = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            textBox = if (body.isBlank()) null else CheckBox(this).apply {
                text = "保存正文为 TXT"
                setTextColor(panelInk())
                isChecked = selectedText
                setOnCheckedChangeListener { _, checked ->
                    selectedText = checked
                    if (!updatingSelection) syncSelection()
                }
                val row = LinearLayout(this@FloatingAssistantService).apply { gravity = Gravity.CENTER_VERTICAL }
                row.addView(this, LinearLayout.LayoutParams(0, -2, 1f))
                addNameButton(row, this, textKey, "txt", "正文")
                textContent.addView(row)
            }
            textContent.addView(label(body.ifBlank { "未发现可读文字" }, 14f, panelInk()))
            list.addView(contentCard("正文文字", "${body.length} 字", textContent))
            listOf("视频", "图片", "音频", "链接").forEach { category ->
                val matches = candidates.filter {
                    val itemCategory = if (it == sourceLink) "链接" else publicPage?.media?.get(it) ?: mediaCategory(it)
                    itemCategory == category
                }
                val items = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
                matches.forEach { url ->
                    val row = LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        setPadding(0, dp(4), 0, dp(4))
                    }
                    if (category == "图片" && Uri.parse(url).scheme in setOf("http", "https")) {
                        val preview = ImageView(this).apply {
                            scaleType = ImageView.ScaleType.CENTER_CROP
                            setBackgroundColor(0xff18233a.toInt())
                            tag = url
                        }
                        row.addView(preview, LinearLayout.LayoutParams(dp(92), dp(72)).apply { rightMargin = dp(8) })
                        loadCaptureThumbnail(url, sourceInputLink, preview)
                    }
                    val box = CheckBox(this).apply {
                        text = if (Uri.parse(url).scheme == "file") {
                            "视频音轨 · " + Uri.parse(url).path.orEmpty().substringAfterLast('.').uppercase()
                        } else if (category == "视频" && isDouyinPage(sourceInputLink.orEmpty()) && url in publicPage?.playbackVideos.orEmpty()) {
                            "视频播放源 · " + captureDisplayLabel(url, category)
                        } else captureDisplayLabel(url, category)
                        setTextColor(panelInk())
                        maxLines = 2
                        ellipsize = TextUtils.TruncateAt.END
                        isChecked = previouslySelected[url] ?: true
                    }
                    selected[url] = box
                    box.setOnCheckedChangeListener { _, _ -> if (!updatingSelection) syncSelection() }
                    row.addView(box, LinearLayout.LayoutParams(0, -2, 1f))
                    if (category != "链接") {
                        val extension = captureFormat(category).extension
                        addNameButton(row, box, url, extension, captureDownloadName(Uri.parse(url)))
                    }
                    items.addView(row)
                }
                if (matches.isEmpty()) {
                    val message = when {
                        category == "视频" && linkReadFailed -> "未能打开链接，无法检查视频"
                        category == "视频" && publicPage?.appOnly == true -> "来源网页提示在抖音内观看，未提供可下载的视频"
                        category == "视频" && publicPage != null -> "已读取网页，未发现公开的视频地址"
                        else -> "未发现可访问的${category}"
                    }
                    items.addView(label(message, 14f, 0xffc0cee2.toInt()))
                }
                list.addView(contentCard(category, "${matches.size} 项", items))
            }
            syncSelection()
        }
        refreshResults?.invoke()
        bottom.addView(all, LinearLayout.LayoutParams(0, dp(54), 1f))
        fun selectedItems(): List<CaptureMedia> = selected.filterValues { it.isChecked }.keys.map { url ->
            val category = if (url == sourceInputLink) "链接" else publicPage?.media?.get(url) ?: mediaCategory(url)
            val name = customNames[url] ?: captureDownloadName(Uri.parse(url))
            CaptureMedia(url, category, name, sourceInputLink,
                originalPlayback = category == "视频" && isDouyinPage(sourceInputLink.orEmpty()) && url in publicPage?.playbackVideos.orEmpty())
        }
        var exporting = false
        bottom.addView(action("存入打包库") {
            if (!finishRename()) return@action
            if (exporting) return@action
            if (readingBody) { showFeedback("网页正文读取中，完成后再存入"); return@action }
            val body = exportText.takeIf { textBox?.isChecked == true }.orEmpty()
            val media = selectedItems()
            val textName = customNames[textKey] ?: "正文"
            if (body.isBlank() && media.isEmpty()) {
                showFeedback("请勾选要保存的内容")
                return@action
            }
            exporting = true

            showFeedback("正在下载并整理打包项目…")
            scope.launch {
                try {
                    val result = saveCapturePackage(applicationContext, body, media, textName)
                    val counts = result.counts
                    showFeedback("已存入打包库：正文 ${counts["text"]} · 视频 ${counts["video"]} · 图片 ${counts["image"]} · 音频 ${counts["music"]} · 链接 ${counts["link"]} · 媒体索引 ${result.indexedMedia}")
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    val detail = failure.message.orEmpty().take(160)
                    showFeedback(if (detail.isBlank()) "打包失败，未创建不完整的项目" else "打包失败，未创建不完整的项目：$detail")
                } finally {
                    exporting = false
                }
            }
        }, LinearLayout.LayoutParams(-2, dp(54)))
        bottom.addView(action("批量下载") {
            if (!finishRename()) return@action
            val (links, downloads) = selectedItems().partition { it.category == "链接" }
            val linksToSave = links.map { it.url }
            val textName = customNames[textKey] ?: "正文-${System.currentTimeMillis()}"
            val body = (listOfNotNull(exportText.takeIf { textBox?.isChecked == true }) + linksToSave).joinToString("\n")
            if (body.isNotBlank()) scope.launch {
                showFeedback("正在保存正文…")
                try {
                    saveCapturedText(applicationContext, body, textName)
                    showFeedback("正文 TXT 已保存")
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    showFeedback("正文 TXT 保存失败")
                }
            }

            if (downloads.isNotEmpty()) scope.launch {
                showFeedback("正在转换并保存媒体…")
                var saved = 0
                var error: String? = null
                for (item in downloads) {
                    try {
                        downloadCapturedMedia(applicationContext, item)
                        saved++
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failure: Exception) {
                        error = failure.message
                    }
                }
                showFeedback("已保存 $saved / ${downloads.size} 项媒体" + (error?.let { "：$it" } ?: ""))
            }
        }, LinearLayout.LayoutParams(-2, dp(54)))
        root.addView(bottom)
        panel = root
        val fullScreen = params(-1, -1).apply {
            flags = 0
            if (Build.VERSION.SDK_INT >= 30) {
                setFitInsetsTypes(android.view.WindowInsets.Type.systemBars() or android.view.WindowInsets.Type.displayCutout())
                setFitInsetsSides(android.view.WindowInsets.Side.all())
                setFitInsetsIgnoringVisibility(true)
            }
            if (Build.VERSION.SDK_INT >= 28) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_NEVER
            }
            gravity = Gravity.TOP or Gravity.START
            x = 0
            y = 0
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or
                WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN
        }
        PageCaptureAccessibilityService.captureAction?.invoke()
        try {
            windowManager.addView(root, fullScreen)
        } catch (_: RuntimeException) {
            collapse()
            return
        }
        if (pendingAutoParse && link.text.isNotBlank()) {
            pendingAutoParse = false
            link.post { parseLinkAction?.invoke() }
        }
        val floatingView = bubble
        val floatingLayout = bubbleParams
        if (floatingView != null && floatingLayout != null) {
            windowManager.removeViewImmediate(floatingView)
            windowManager.addView(floatingView, floatingLayout)
        }
        PageCaptureAccessibilityService.onAppWindowChanged = { app ->
            if (panel === root && app != sourceApp && app != packageName) collapse()
        }
        root.requestFocus()
        onPageUpdated = { uiHandler.post(updatePage) }
        val clipboard = getSystemService(android.content.ClipboardManager::class.java)
        link.setOnFocusChangeListener { _, focused ->
            if (focused && link.text.isBlank()) {
                val copied = clipboard.primaryClip?.getItemAt(0)?.text?.toString().orEmpty()
                if (copied.startsWith("https://") || copied.startsWith("http://")) {
                    link.hint = "长按粘贴已复制的链接"
                }
            }
        }
        uiHandler.post(updatePage)
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density + 0.5f).toInt()

    private fun label(value: String, size: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        text = value; textSize = size; setTextColor(color); if (bold) setTypeface(typeface, Typeface.BOLD)
        gravity = Gravity.CENTER_VERTICAL
    }

    private fun rounded(color: Int, radius: Int) = GradientDrawable().apply {
        setColor(if (redThemeEnabled()) 0xffFFC453.toInt() else color)
        cornerRadius = radius.toFloat()
        setStroke(1, if (redThemeEnabled()) 0xffffdc48.toInt() else 0xff287b91.toInt())
    }

    private fun redThemeEnabled() = isRedThemeEnabled(this)
    private fun panelInk() = if (redThemeEnabled()) 0xff252525.toInt() else Color.WHITE

    private fun accentColor() = if (redThemeEnabled()) 0xffffdc48.toInt() else 0xff36e7ff.toInt()

    private fun action(title: String, onClick: () -> Unit) = Button(this).apply {
        text = title; textSize = 14f; setTextColor(panelInk()); background = rounded(0xff354965.toInt(), 12); setOnClickListener { onClick() }
    }

    private fun contentCard(title: String, detail: String, body: View?) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; setPadding(10, 5, 10, 8); background = rounded(0xff0d1324.toInt(), 12)
        val row = LinearLayout(this@FloatingAssistantService).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        row.addView(label(title, 16f, panelInk(), true), LinearLayout.LayoutParams(0, dp(52), 1f))
        val info = label(detail, 12f, 0xffc0cee2.toInt()).apply {
            gravity = Gravity.CENTER_VERTICAL or Gravity.END
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        row.addView(info, LinearLayout.LayoutParams(118, 48))
        addView(row)
        if (body != null) addView(body, LinearLayout.LayoutParams(-1, -2).apply { leftMargin = 48; rightMargin = 6; bottomMargin = 8 })
    }.also { it.layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = 10 } }

    private var linkField: EditText? = null
    private var pageText: TextView? = null
    private var refreshResults: (() -> Unit)? = null

    private fun webLink(value: String): String? {
        val uri = Uri.parse(value)
        return value.takeIf { uri.scheme?.lowercase() in setOf("http", "https") && !uri.host.isNullOrBlank() }
    }

    private fun captureDownloadName(uri: Uri): String {
        val name = uri.lastPathSegment.orEmpty()
        val extension = name.substringAfterLast('.', "").lowercase()
        val declared = uri.getQueryParameter("mime_type")
        val suffix = when {
            extension in setOf("mp4", "webm", "mov", "m4v", "jpg", "jpeg", "png", "webp", "gif", "avif",
                "mp3", "m4a", "wav", "aac", "flac", "ogg") -> ".$extension"
            declared == "video_mp4" -> ".mp4"
            else -> ""
        }
        if (name.isNotBlank() && name.endsWith(suffix) && suffix.isNotEmpty() &&
            name.length <= 80 && name.all { it.isLetterOrDigit() || it in "._-" }) {
            name.removeSuffix(suffix).trim('.').takeIf { it.isNotEmpty() }?.let { return it }
        }
        return "采集-${java.util.UUID.randomUUID().toString().take(12)}"
    }

    private fun captureDisplayLabel(rawUrl: String, category: String): String {
        val uri = Uri.parse(rawUrl)
        val host = uri.host.orEmpty().removePrefix("www.")
        val name = uri.lastPathSegment.orEmpty().substringBefore('?').takeIf {
            it.length in 1..48 && it.any(Char::isLetterOrDigit)
        }
        return listOfNotNull(category, name ?: host.takeIf(String::isNotBlank)).joinToString(" · ")
    }

    private fun loadCaptureThumbnail(url: String, referer: String?, view: ImageView) {
        scope.launch {
            val bitmap = runCatching {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    val connection = java.net.URL(url).openConnection() as java.net.HttpURLConnection
                    connection.connectTimeout = 8_000
                    connection.readTimeout = 8_000
                    connection.instanceFollowRedirects = true
                    connection.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 Chrome/131.0.0.0 Mobile Safari/537.36")
                    connection.setRequestProperty("Accept", "image/avif,image/webp,image/apng,image/*,*/*;q=0.8")
                    referer?.let { connection.setRequestProperty("Referer", it) }
                    runCatching { CookieManager.getInstance().getCookie(url) }.getOrNull()
                        ?.takeIf(String::isNotBlank)?.let { connection.setRequestProperty("Cookie", it) }
                    try {
                        if (connection.responseCode !in 200..299) return@withContext null
                        val bytes = connection.inputStream.use { it.readBytes() }
                        if (bytes.isEmpty() || bytes.size > 12 * 1024 * 1024) return@withContext null
                        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@withContext null
                        val sample = maxOf(1, minOf(bounds.outWidth / 320, bounds.outHeight / 240))
                        val options = BitmapFactory.Options().apply { inSampleSize = sample }
                        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
                    } finally {
                        connection.disconnect()
                    }
                }
            }.getOrNull()
            if (view.tag == url && bitmap != null) view.setImageBitmap(bitmap)
        }
    }

    private fun mediaCategory(url: String): String {
        val uri = Uri.parse(url)
        val path = uri.path.orEmpty().lowercase()
        val query = uri.encodedQuery.orEmpty().lowercase()
        val host = uri.host.orEmpty().lowercase().removePrefix("www.")
        return when {
            host in setOf("x.com", "twitter.com", "mobile.twitter.com") && Regex("/status/\\d+").containsMatchIn(path) -> "链接"
            path.substringAfterLast('.', "") in setOf("mp4", "webm", "mov", "m4v", "m3u8", "mpd") ||
                "mime_type=video_mp4" in query || "/video/" in path -> "视频"
            path.substringAfterLast('.', "") in setOf("jpg", "jpeg", "png", "webp", "gif", "avif") ||
                "/image/" in path || "/images/" in path || "/img/" in path -> "图片"
            path.substringAfterLast('.', "") in setOf("mp3", "m4a", "wav", "aac", "flac", "ogg") ||
                "/audio/" in path -> "音频"
            else -> "链接"
        }
    }

    private fun saveLink(value: String) {
        val uri = runCatching { Uri.parse(value.trim()) }.getOrNull()
        if (uri == null || uri.scheme !in setOf("http", "https") || uri.host.isNullOrBlank()) {
            pageText?.text = "请输入有效的 http 或 https 链接。当前页面文字可先复制后回到助手保存。"
            return
        }
        val share = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"; putExtra(Intent.EXTRA_TEXT, uri.toString())
            setClass(this@FloatingAssistantService, Class.forName("com.example.personalassistant.MainActivity"))
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        startActivity(share)
        collapse()
    }

    private fun startSpeech() {
        val intent = Intent("android.speech.action.RECOGNIZE_SPEECH").apply {
            putExtra("android.speech.extra.LANGUAGE_MODEL", "free_form")
            putExtra("android.speech.extra.PROMPT", "说出你的采集指令")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { startActivity(intent) }
    }

    private fun collapse() {
        PageCaptureAccessibilityService.onAppWindowChanged = null
        lookup?.cancel()
        panel?.let { runCatching { windowManager.removeView(it) } }; panel = null
        refreshResults = null; parseLinkAction = null; onPageUpdated = null; pageText = null; linkField = null; expanded = false
        if (bubble == null) showBubble()
    }

    override fun onDestroy() {
        PageCaptureAccessibilityService.onAppWindowChanged = null
        if (navigationRegistered) unregisterReceiver(systemNavigation)
        scope.cancel()
        derivedFiles.forEach { it.delete() }
        derivedFiles.clear()
        uiHandler.removeCallbacksAndMessages(null)
        onPageUpdated = null
        bubble?.let { runCatching { windowManager.removeView(it) } }
        panel?.let { runCatching { windowManager.removeView(it) } }
        super.onDestroy()
    }
    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ACTION_OPEN_SHARED_LINK = "com.example.personalassistant.capture.OPEN_SHARED_LINK"
        const val EXTRA_SHARED_LINK = "shared_link"
        @Volatile var currentPageText: String = ""
        @Volatile var currentPageLink: String = ""
        @Volatile var onPageUpdated: (() -> Unit)? = null
    }
}





















