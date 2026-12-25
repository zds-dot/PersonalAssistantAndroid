package com.example.personalassistant

import android.content.Intent
import android.graphics.Color
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.net.Uri
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.os.Bundle
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewConfiguration
import android.view.inputmethod.InputMethodManager
import android.widget.*
import androidx.activity.addCallback
import androidx.activity.ComponentActivity
import androidx.activity.ComponentDialog
import androidx.compose.ui.platform.ComposeView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult
import androidx.lifecycle.lifecycleScope
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.min

class PackageCanvasActivity : ComponentActivity() {
    private data class Element(val kind: String, var value: String, var area: RectF)

    private val cards = mutableListOf<MutableList<Element>>()
    private var cardIndex = 0
    private var selected: Element? = null
    private lateinit var surface: FrameLayout
    private lateinit var canvas: FrameLayout
    private lateinit var delete: TextView
    private lateinit var pageIndicator: TextView
    private var canvasWidth = 0
    private var canvasHeight = 0
    private var zoom = 1f
    private var panX = 0f
    private var panY = 0f
    private var pendingKind = ""
    private var musicPlayer: MediaPlayer? = null
    private var activeMusic: Element? = null
    private var resumeMusic: Element? = null
    private val textReader = registerForActivityResult(StartActivityForResult()) { result ->
        if (result.resultCode == RESULT_OK) {
            val page = result.data?.getIntExtra(PackageTextReaderActivity.EXTRA_PAGE, -1) ?: -1
            val item = result.data?.getIntExtra(PackageTextReaderActivity.EXTRA_ITEM, -1) ?: -1
            val path = result.data?.getStringExtra(PackageTextReaderActivity.EXTRA_RESULT_FILE)
            val resultFile = path?.let(::File)?.let { runCatching { it.canonicalFile }.getOrNull() }
            if (resultFile?.parentFile == cacheDir.canonicalFile) lifecycleScope.launch {
                val text = withContext(Dispatchers.IO) {
                    runCatching { resultFile.readText(Charsets.UTF_8) }.getOrNull().also { resultFile.delete() }
                }
                if (text != null) cards.getOrNull(page)?.getOrNull(item)?.let { element ->
                    element.value = text
                    save()
                    render()
                }
            }
        }
    }
    private data class MusicControls(val toggle: TextView, val seek: SeekBar)
    private val audioControls = java.util.IdentityHashMap<Element, MusicControls>()
    private val musicPositions = java.util.IdentityHashMap<Element, Int>()
    private var musicReady = false
    private var musicPlaying = false
    private val musicProgress = object : Runnable {
        override fun run() {
            updateMusicControls()
            if (musicPlaying) canvas.postDelayed(this, 250)
        }
    }
    private var pendingX = .1f
    private var pendingY = .14f
    private var activeProjectId: String? = null
    private val preferences get() = packageCanvasPreferences(this, activeProjectId)

    private var pendingCopy: Pair<String, String>? = null
    private val exportItem = registerForActivityResult(StartActivityForResult()) { result ->
        val item = pendingCopy
        pendingCopy = null
        val target = result.data?.data
        if (result.resultCode == RESULT_OK && target != null && item != null) {
            lifecycleScope.launch {
                try {
                    withContext(Dispatchers.IO) {
                        val (kind, value) = item
                        val input = when (kind) {
                            "text", "link" -> value.byteInputStream(Charsets.UTF_8)
                            else -> {
                                val source = Uri.parse(value)
                                require(source != target) { "请选择其他保存位置" }
                                checkNotNull(contentResolver.openInputStream(source)) { "原文件已移动或无法访问" }
                            }
                        }
                        input.use { from ->
                            checkNotNull(contentResolver.openOutputStream(target, "wt")) { "无法写入所选位置" }
                                .use { to -> from.copyTo(to, 64 * 1024) }
                        }
                    }
                    Toast.makeText(this@PackageCanvasActivity, "已保存到所选位置", Toast.LENGTH_SHORT).show()
                } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (e: Exception) {
                    Toast.makeText(this@PackageCanvasActivity, "保存失败：" + e.message.orEmpty().take(70), Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun saveItem(element: Element) {
        val value = element.value
        val uri = Uri.parse(value)
        val textOnly = element.kind == "text" || element.kind == "link"
        val name = if (textOnly) (if (element.kind == "link") "链接.txt" else "正文.txt")
            else runCatching { contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME),
                null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null } }.getOrNull()
                ?: uri.lastPathSegment ?: "媒体"
        val mime = if (textOnly) "text/plain" else runCatching { contentResolver.getType(uri) }.getOrNull()
            ?: android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase())
            ?: "application/octet-stream"
        pendingCopy = element.kind to value
        exportItem.launch(Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
            .setType(mime).putExtra(Intent.EXTRA_TITLE, name.substringAfterLast('/')))
    }

    private fun itemActions(frame: View) {
        val element = frame.tag as? Element ?: return
        PopupMenu(this, frame).apply {
            menu.add("保存到本机").setOnMenuItemClickListener { saveItem(element); true }
            if (element.kind == "text") menu.add("小说阅读模式").setOnMenuItemClickListener {
                showNovelReader(element)
                true
            }
        }.show()
    }

    private val pick = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null && runCatching {
            contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }.isSuccess) add(pendingKind, uri.toString(), pendingX, pendingY)
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        applyVisualSystemBars(window, isRedThemeEnabled(this))
        state?.getString("exportKind")?.let { kind ->
            state.getString("exportSource")?.let { pendingCopy = kind to it }
        }
        activeProjectId = state?.getString(PACKAGE_PROJECT_ID) ?: intent.getStringExtra(PACKAGE_PROJECT_ID)
        pendingKind = state?.getString("kind").orEmpty()
        pendingX = state?.getFloat("x", .1f) ?: .1f
        pendingY = state?.getFloat("y", .14f) ?: .14f
        restore()
        onBackPressedDispatcher.addCallback(this) { backOneLevel() }
        val root = FrameLayout(this)
        surface = GestureSurface()
        canvas = FrameLayout(this).apply {
            background = cyberCanvasBackground()
            pivotX = 0f
            pivotY = 0f
            isFocusableInTouchMode = true
            setOnClickListener { clearSelection() }
        }
        surface.addView(canvas, FrameLayout.LayoutParams(-1, -1))
        root.addView(surface, FrameLayout.LayoutParams(-1, -1))
        val toolbar = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        val back = tool("‹").apply {
            contentDescription = "返回"
            setOnClickListener { backOneLevel() }
        }
        toolbar.addView(back)
        toolbar.addView(View(this), LinearLayout.LayoutParams(0, dp(1), 1f))
        delete = tool("删除").apply {
            visibility = View.GONE
            setOnClickListener {
                if (selected === activeMusic) stopMusic()
                if (selected === resumeMusic) resumeMusic = null
                musicPositions.remove(selected)
                cards[cardIndex].remove(selected)
                selected = null
                hideKeyboard()
                render()
                save()
            }
        }
        toolbar.addView(delete)
        toolbar.addView(tool("添加页").apply {
            setOnClickListener {
                cards.add(cardIndex + 1, mutableListOf())
                flip(1)
            }
        })
        toolbar.addView(tool("删除此页").apply {
            setOnClickListener { confirmDeletePage() }
        })
        val addButton = tool("添加").apply { setOnClickListener { showAdd(this, .08f, .12f) } }
        toolbar.addView(addButton)
        root.addView(toolbar, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))
        val warm = redThemeEnabled()
        pageIndicator = TextView(this).apply {
            textSize = 11f
            setTextColor(if (warm) 0xff252525.toInt() else 0xffeaf8ff.toInt())
            setPadding(dp(7), dp(3), dp(7), dp(3))
            background = GradientDrawable().apply {
                cornerRadius = dp(6).toFloat()
                setColor(if (warm) 0xfffffaf0.toInt() else 0xff22344b.toInt())
                setStroke(dp(1), if (warm) 0xffe3cc93.toInt() else 0xff59758d.toInt())
            }
        }
        root.addView(pageIndicator, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.LEFT).apply {
            leftMargin = dp(8)
            bottomMargin = dp(7)
        })
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val safe = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            view.setPadding(safe.left, safe.top, safe.right, safe.bottom)
            insets
        }
        setContentView(root)
        surface.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            if (canvasWidth == 0 && surface.width > 0 && surface.height > 0 &&
                !ViewCompat.getRootWindowInsets(root).let { it?.isVisible(WindowInsetsCompat.Type.ime()) == true }) {
                canvasWidth = surface.width
                canvasHeight = surface.height
                canvas.layoutParams = FrameLayout.LayoutParams(canvasWidth, canvasHeight)
                render()
                save()
            }
        }
        canvas.setOnLongClickListener {
            showAdd(canvas, pendingX, pendingY)
            true
        }
    }

    private fun tool(title: String) = TextView(this).apply {
        text = title
        textSize = 17f
        gravity = Gravity.CENTER
        setTextColor(if (redThemeEnabled()) 0xff252525.toInt() else 0xffeaf3ff.toInt())
        minWidth = dp(48)
        minHeight = dp(48)
        setPadding(dp(10), 0, dp(10), 0)
        background = border(if (redThemeEnabled()) 0xeefdf8f1.toInt() else 0xff344461.toInt(), accentColor(), 1)
    }

    /** Open packaged text in the exact same reader used for ordinary TXT assets. */
    private fun showNovelReader(element: Element) {
        val projectId = activeProjectId.orEmpty()
        val file = File(cacheDir, "package-reader-${java.util.UUID.randomUUID()}.txt")
        val itemIndex = cards.getOrNull(cardIndex)?.indexOf(element) ?: -1
        if (itemIndex < 0) return
        lifecycleScope.launch {
            runCatching {
                withContext(Dispatchers.IO) { file.writeText(element.value, Charsets.UTF_8) }
                textReader.launch(Intent(this@PackageCanvasActivity, PackageTextReaderActivity::class.java).apply {
                    putExtra(PackageTextReaderActivity.EXTRA_FILE, file.absolutePath)
                    putExtra(PackageTextReaderActivity.EXTRA_TITLE, "打包文本")
                    putExtra(PackageTextReaderActivity.EXTRA_ASSET_ID, ("$projectId:$cardIndex").hashCode().toLong())
                    putExtra(PackageTextReaderActivity.EXTRA_PAGE, cardIndex)
                    putExtra(PackageTextReaderActivity.EXTRA_ITEM, itemIndex)
                })
            }.onFailure {
                file.delete()
                Toast.makeText(this@PackageCanvasActivity, "无法打开小说阅读器：${it.message ?: "读取文本失败"}", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun showAdd(anchor: View, x: Float, y: Float) {
        PopupMenu(this, anchor).apply {
            listOf("文本框", "图片", "视频", "音乐").forEach(menu::add)
            setOnMenuItemClickListener {
                val kind = when (it.title.toString()) {
                    "图片" -> "image"
                    "视频" -> "video"
                    "音乐" -> "music"
                    else -> "text"
                }
                when (kind) {
                    "text" -> add(kind, "", x, y)
                    "music" -> pickMedia(kind, "audio/*", x, y)
                    "image" -> pickMedia(kind, "image/*", x, y)
                    else -> pickMedia(kind, "video/*", x, y)
                }
                true
            }
        }.show()
    }

    private fun pickMedia(kind: String, mime: String, x: Float, y: Float) {
        pendingKind = kind
        pendingX = x
        pendingY = y
        pick.launch(arrayOf(mime))
    }

    private fun add(kind: String, value: String, x: Float, y: Float) {
        val elements = cards[cardIndex]
        val element = Element(kind, value, RectF(0f, 0f, .1f, .1f))
        elements.add(element)
        arrangePage(elements)
        selected = element
        render(openEditor = kind == "text")
        if (kind == "music") playMusic(element)
        save()
    }

    /** Places every item in the same four fixed content bands, including older saved pages. */
    private fun arrangePage(elements: List<Element>) {
        fun place(kind: String, left: Float, top: Float, right: Float, bottom: Float, maxColumns: Int) {
            val matching = elements.filter { it.kind == kind }
            if (matching.isEmpty()) return
            val columns = min(maxColumns, matching.size)
            val rows = ceil(matching.size / columns.toFloat()).toInt()
            val gapX = .012f
            val gapY = .008f
            val cellWidth = (right - left - gapX * (columns + 1)) / columns
            val cellHeight = (bottom - top - gapY * (rows + 1)) / rows
            matching.forEachIndexed { index, element ->
                val row = index / columns
                val column = index % columns
                val x = left + gapX + column * (cellWidth + gapX)
                val y = top + gapY + row * (cellHeight + gapY)
                element.area = RectF(x, y, x + cellWidth, y + cellHeight)
            }
        }

        // Top 60% of the usable canvas: videos stay left and images stay right.
        // The small top inset keeps media clear of the overlaid toolbar.
        place("video", .02f, .08f, .49f, .62f, maxColumns = 2)
        place("image", .51f, .08f, .98f, .62f, maxColumns = 2)
        // The remaining fixed bands are text (20%), audio (10%), and links (10%).
        place("text", .02f, .63f, .98f, .80f, maxColumns = 2)
        place("music", .02f, .81f, .98f, .89f, maxColumns = 2)
        place("link", .02f, .90f, .98f, .99f, maxColumns = 2)
    }

    private fun render(openEditor: Boolean = false) {
        pageIndicator.text = "${cardIndex + 1} / ${cards.size}"
        pageIndicator.contentDescription = "第 ${cardIndex + 1} 页，共 ${cards.size} 页"
        canvas.removeAllViews()
        audioControls.clear()
        delete.visibility = if (selected != null) View.VISIBLE else View.GONE
        for (element in cards[cardIndex]) {
            val frame = FrameLayout(this)
            val editor = when (element.kind) {
                "text" -> EditText(this).apply {
                    setText(element.value)
                    setTextColor(if (redThemeEnabled()) 0xFF252525.toInt() else 0xffeaf3ff.toInt())
                    setTextSize(17f)
                    setPadding(0, 0, 0, 0)
                    includeFontPadding = false
                    gravity = Gravity.TOP or Gravity.START
                    background = null
                    isLongClickable = false
                    inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE
                    var fittingText = false
                    val fitTextAfterPause = Runnable {
                        if (isAttachedToWindow && !fittingText) {
                            fittingText = true
                            fitText(this)
                            fittingText = false
                        }
                    }
                    addTextChangedListener(object : android.text.TextWatcher {
                        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                            // Don't copy the whole (possibly novel-sized) text on every keystroke.
                            removeCallbacks(fitTextAfterPause)
                            postDelayed(fitTextAfterPause, 140L)
                        }
                        override fun afterTextChanged(s: android.text.Editable?) = Unit
                    })
                    addOnLayoutChangeListener { _, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
                        if ((right - left != oldRight - oldLeft || bottom - top != oldBottom - oldTop) && !fittingText) {
                            removeCallbacks(fitTextAfterPause)
                            post(fitTextAfterPause)
                        }
                    }
                    setOnFocusChangeListener { _, focus -> if (focus) select(element) }
                }
                "image" -> ImageView(this).apply {
                    scaleType = ImageView.ScaleType.FIT_XY
                    setImageURI(Uri.parse(element.value))
                    setOnClickListener { select(element) }
                }
                "link" -> TextView(this).apply {
                    text = element.value
                    setTextColor(if (redThemeEnabled()) 0xff252525.toInt() else 0xffd8faff.toInt())
                    if (redThemeEnabled()) setBackgroundColor(0xfffff4d4.toInt())
                    else background = GradientDrawable().apply {
                        cornerRadius = dp(8).toFloat()
                        setStroke(dp(1), 0xaa87dce9.toInt())
                        setColor(0x18253a52)
                    }
                    setPadding(dp(8), dp(3), dp(8), dp(3))
                    gravity = Gravity.CENTER_VERTICAL
                    maxLines = 3
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    paintFlags = paintFlags or android.graphics.Paint.UNDERLINE_TEXT_FLAG
                    setOnClickListener {
                        val uri = Uri.parse(element.value)
                        if (uri.scheme?.lowercase() in setOf("http", "https") && !uri.host.isNullOrBlank()) {
                            runCatching { startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, uri)) }
                                .onFailure { android.widget.Toast.makeText(context, "无法打开链接", android.widget.Toast.LENGTH_SHORT).show() }
                        }
                    }
                    setOnLongClickListener { select(element); true }
                }
                "music" -> musicControl(element)
                else -> video(element)
            }
            frame.addView(editor, FrameLayout.LayoutParams(-1, -1))
            frame.background = if (element.kind == "link" && !redThemeEnabled() && element !== selected) null
                else border(Color.TRANSPARENT, if (element === selected) secondaryAccentColor() else accentColor(), if (element === selected) 2 else 1)
            frame.tag = element
            canvas.addView(frame, layout(element.area))
            if (element === selected) addHandles(frame, element)
            if (openEditor && element === selected && editor is EditText) {
                editor.requestFocus()
                editor.post { getSystemService(InputMethodManager::class.java).showSoftInput(editor, InputMethodManager.SHOW_IMPLICIT) }
            }
        }
    }

    private fun musicControl(element: Element): View = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(4), 0, dp(4), 0)
        val titleRow = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
        val uri = Uri.parse(element.value)
        val fileName = runCatching {
            contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { if (it.moveToFirst()) it.getString(0) else null }
        }.getOrNull() ?: "音乐"
        val name = TextView(context).apply {
            text = fileName
            textSize = 12f
            includeFontPadding = false
            setTextColor(if (redThemeEnabled()) 0xFF252525.toInt() else 0xffeaf3ff.toInt())
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        titleRow.addView(name, LinearLayout.LayoutParams(0, -2, 1f))
        val toggle = tool("播放").apply {
            textSize = 12f
            includeFontPadding = false
            minWidth = dp(36)
            setPadding(dp(4), 0, dp(4), 0)
            minHeight = 0
            setOnClickListener {
                select(element)
                if (activeMusic === element && musicPlaying) pauseMusic()
                else playMusic(element)
            }
        }
        titleRow.addView(toggle, LinearLayout.LayoutParams(-2, -1))
        addView(titleRow, LinearLayout.LayoutParams(-1, 0, 1f))
        val seek = SeekBar(context).apply {
            contentDescription = "音乐播放进度"
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (fromUser && activeMusic === element && musicReady) {
                        musicPositions[element] = progress
                        musicPlayer?.seekTo(progress)
                    }
                }
                override fun onStartTrackingTouch(bar: SeekBar?) = Unit
                override fun onStopTrackingTouch(bar: SeekBar?) = Unit
            })
        }
        addView(seek, LinearLayout.LayoutParams(-1, dp(18)))
        audioControls[element] = MusicControls(toggle, seek)
        updateMusicControls()
    }

    private fun updateMusicControls() {
        audioControls.forEach { (element, controls) ->
            val active = activeMusic === element
            controls.toggle.text = if (active && musicPlaying) "暂停" else "播放"
            controls.seek.isEnabled = active && musicReady
            if (active && musicReady) {
                musicPlayer?.let { player ->
                    controls.seek.max = player.duration.coerceAtLeast(1)
                    if (!controls.seek.isPressed) controls.seek.progress = player.currentPosition
                }
            } else {
                controls.seek.progress = 0
            }
        }
    }

    private fun playMusic(element: Element) {
        if (activeMusic === element) {
            musicPlaying = true
            if (musicReady) musicPlayer?.start()
            trackMusic()
            return
        }
        stopMusic()
        val player = MediaPlayer()
        musicPlayer = player
        activeMusic = element
        musicPlaying = true
        updateMusicControls()
        val prepared = runCatching {
            player.setAudioAttributes(AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                .build())
            player.setDataSource(this, Uri.parse(element.value))
            player.isLooping = true
            player.setOnPreparedListener {
                if (musicPlayer === it) {
                    musicReady = true
                    musicPositions[element]?.takeIf { position -> position > 0 }?.let(it::seekTo)
                    if (musicPlaying) it.start()
                    trackMusic()
                }
            }
            player.setOnErrorListener { failed, _, _ ->
                if (musicPlayer === failed) musicFailed()
                true
            }
            player.prepareAsync()
        }
        if (prepared.isFailure) musicFailed()
    }

    private fun trackMusic() {
        canvas.removeCallbacks(musicProgress)
        musicProgress.run()
    }

    private fun pauseMusic() {
        if (musicReady) musicPlayer?.pause()
        musicPlaying = false
        trackMusic()
    }

    private fun musicFailed() {
        stopMusic(rememberPosition = false)
        Toast.makeText(this, "无法播放该音乐文件", Toast.LENGTH_SHORT).show()
    }

    private fun stopMusic(rememberPosition: Boolean = true) {
        canvas.removeCallbacks(musicProgress)
        val player = musicPlayer
        val element = activeMusic
        if (rememberPosition && musicReady && player != null && element != null) {
            runCatching { player.currentPosition }.getOrNull()?.let { musicPositions[element] = it }
        }
        musicPlayer = null
        activeMusic = null
        musicReady = false
        musicPlaying = false
        player?.release()
        updateMusicControls()
    }

    private var videoViewerOpening = false

    private fun openVideoViewer(element: Element, direction: Int = 0) {
        if (videoViewerOpening) return
        val localVideos = cards.flatten().filter { it.kind == "video" }
        val localIndex = localVideos.indexOfFirst { it === element }
        if (localIndex < 0) return
        val localUris = localVideos.map { it.value }
        val projectId = activeProjectId
        videoViewerOpening = true
        lifecycleScope.launch {
            try {
                val (videos, current) = withContext(Dispatchers.IO) {
                    val scoped = pageScopeProjects()
                    val items = mutableListOf<String>()
                    var origin = -1
                    for (entry in scoped) {
                        if (entry.id == projectId) {
                            origin = items.size + localIndex
                            items.addAll(localUris)
                        } else {
                            items.addAll(savedPackageVideos(entry.id))
                        }
                    }
                    if (origin < 0) localUris to localIndex else items.toList() to origin
                }
                if (isFinishing || isDestroyed) return@launch
                val start = Math.floorMod(current + direction, videos.size)
                stopMusic()
                val dialog = ComponentDialog(this@PackageCanvasActivity, android.R.style.Theme_Material_NoActionBar)
                dialog.setContentView(ComposeView(this@PackageCanvasActivity).apply {
                    setContent {
                        AppVisualTheme(isRedThemeEnabled(this@PackageCanvasActivity)) {
                            PackageVideoViewer(videos, start, dialog::dismiss) { locked ->
                                dialog.setCancelable(!locked)
                            }
                        }
                    }
                })
                dialog.show()
                dialog.window?.setLayout(-1, -1)
            } finally {
                videoViewerOpening = false
            }
        }
    }

    private fun pageScopeProjects(): List<PackageProject> {
        val projects = PackageDirectory(this).read()
        val originId = intent.getStringExtra(PACKAGE_PROJECT_ID)
        val origin = projects.firstOrNull { it.id == originId } ?: return emptyList()
        val platform = intent.getStringExtra(PACKAGE_VIDEO_PLATFORM)
        val folder = intent.getStringExtra(PACKAGE_VIDEO_FOLDER)
        val effectiveFolder = folder ?: if (platform == null) origin.folderId else null
        val effectivePlatform = platform ?: if (effectiveFolder == null) origin.displayPlatform() else null
        return projects.filter {
            when {
                effectivePlatform != null -> it.displayPlatform() == effectivePlatform
                effectiveFolder != null -> it.folderId == effectiveFolder
                else -> it.folderId == null && it.displayPlatform() == null
            }
        }
    }

    private fun savedPackageVideos(id: String): List<String> {
        val pages = runCatching {
            JSONArray(packageCanvasPreferences(this, id).getString("cards", "[]"))
        }.getOrElse { JSONArray() }
        return buildList {
            for (pageIndex in 0 until pages.length()) {
                val page = pages.optJSONArray(pageIndex) ?: continue
                for (index in 0 until page.length()) {
                    val item = page.optJSONObject(index) ?: continue
                    if (item.optString("kind") == "video") item.optString("value").takeIf { it.isNotBlank() }?.let(::add)
                }
            }
        }
    }

    private fun video(element: Element): View = FrameLayout(this).apply {
        val player = object : VideoView(this@PackageCanvasActivity) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                setMeasuredDimension(View.MeasureSpec.getSize(widthMeasureSpec), View.MeasureSpec.getSize(heightMeasureSpec))
            }
        }
        player.setVideoURI(Uri.parse(element.value))
        player.setOnPreparedListener { it.isLooping = true }
        addView(player, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))
        val touchLayer = View(context).apply {
            contentDescription = "打开视频播放器"
            setOnClickListener { openVideoViewer(element) }
        }
        val gestures = android.view.GestureDetector(context, object : android.view.GestureDetector.SimpleOnGestureListener() {
            override fun onDown(event: MotionEvent): Boolean = true
            override fun onSingleTapUp(event: MotionEvent): Boolean = touchLayer.performClick()
            override fun onFling(first: MotionEvent?, last: MotionEvent, velocityX: Float, velocityY: Float): Boolean {
                if (first == null) return false
                val dy = last.y - first.y
                if (abs(dy) < dp(28) || abs(dy) <= abs(last.x - first.x)) return false
                flip(if (dy < 0) 1 else -1)
                return true
            }
        })
        touchLayer.setOnTouchListener { _, event -> gestures.onTouchEvent(event); true }
        addView(touchLayer, FrameLayout.LayoutParams(-1, -1))
    }

    private fun fitText(editor: EditText) {
        val width = editor.width - editor.totalPaddingLeft - editor.totalPaddingRight
        val height = editor.height - editor.totalPaddingTop - editor.totalPaddingBottom
        if (width <= 0 || height <= 0) return
        val paint = android.text.TextPaint(editor.paint)
        val text = editor.text
        var low = 1f
        if (text.isNullOrEmpty()) {
            editor.textScaleX = 1f
            editor.setLineSpacing(0f, 1f)
            editor.textSize = 17f
            return
        }
        editor.gravity = Gravity.CENTER_VERTICAL or Gravity.START
        editor.textScaleX = 1f
        paint.textScaleX = 1f
        var high = height.toFloat() * 2f
        repeat(12) {
            val size = (low + high) / 2
            paint.textSize = size
            val layout = android.text.StaticLayout.Builder.obtain(text, 0, text.length, paint, width)
                .setIncludePad(false).build()
            if (layout.height <= height && (0 until layout.lineCount).all { layout.getLineWidth(it) <= width }) low = size else high = size
        }
        paint.textSize = low
        val fitted = android.text.StaticLayout.Builder.obtain(text, 0, text.length, paint, width)
            .setIncludePad(false).build()
        val extra = if (fitted.lineCount > 1)
            ((height - fitted.height).coerceAtLeast(0) / (fitted.lineCount - 1)).toFloat().coerceAtMost(low * .35f)
            else 0f
        editor.setLineSpacing(extra, 1f)
        editor.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, low)
    }

    private fun select(element: Element) {
        if (selected === element) return
        selected = element
        delete.visibility = View.VISIBLE
        for (index in 0 until canvas.childCount) {
            val frame = canvas.getChildAt(index) as FrameLayout
            while (frame.childCount > 1) frame.removeViewAt(frame.childCount - 1)
            val active = frame.tag === element
            frame.background = if ((frame.tag as? Element)?.kind == "link" && !redThemeEnabled() && !active) null
            else border(Color.TRANSPARENT, if (active) secondaryAccentColor() else accentColor(), if (active) 2 else 1)
            if (active) addHandles(frame, element)
        }
    }

    private fun backOneLevel() {
        if (selected != null) clearSelection() else finish()
    }

    private fun clearSelection() {
        if (selected == null) return
        selected = null
        canvas.requestFocus()
        hideKeyboard()
        save()
        render()
    }

    private fun addHandles(frame: FrameLayout, element: Element) {
        val handleSize = dp(if (element.kind == "music") 12 else 20)
        val minimumHeight = if (element.kind == "music") .045f else .06f
        for (corner in 0..3) {
            val left = corner % 2 == 0
            val top = corner < 2
            val handle = View(this).apply { background = border(accentColor(), if (redThemeEnabled()) 0xffffe1aa.toInt() else 0xffeaf3ff.toInt(), 1) }
            val gravity = (if (left) Gravity.LEFT else Gravity.RIGHT) or (if (top) Gravity.TOP else Gravity.BOTTOM)
            frame.addView(handle, FrameLayout.LayoutParams(handleSize, handleSize, gravity))
            var x = 0f
            var y = 0f
            var start = RectF()
            handle.setOnTouchListener { _, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> { x = event.rawX; y = event.rawY; start = RectF(element.area) }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = (event.rawX - x) / (canvasWidth * zoom)
                        val dy = (event.rawY - y) / (canvasHeight * zoom)
                        val next = RectF(start)
                        if (left) next.left = (start.left + dx).coerceIn(0f, (start.right - .06f).coerceAtLeast(0f))
                        else next.right = (start.right + dx).coerceIn((start.left + .06f).coerceAtMost(1f), 1f)
                        if (top) next.top = (start.top + dy).coerceIn(0f, (start.bottom - minimumHeight).coerceAtLeast(0f))
                        else next.bottom = (start.bottom + dy).coerceIn((start.top + minimumHeight).coerceAtMost(1f), 1f)
                        move(element, frame, next)
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> save()
                }
                true
            }
        }
    }

    private fun layout(rect: RectF) = FrameLayout.LayoutParams(
        (rect.right * canvasWidth).toInt() - (rect.left * canvasWidth).toInt(),
        (rect.bottom * canvasHeight).toInt() - (rect.top * canvasHeight).toInt()
    ).apply {
        leftMargin = (rect.left * canvasWidth).toInt()
        topMargin = (rect.top * canvasHeight).toInt()
    }

    private fun move(element: Element, frame: FrameLayout, next: RectF) {
        if (cards[cardIndex].none { it !== element && RectF.intersects(it.area, next) }) {
            element.area = next
            frame.layoutParams = layout(next)
        }
    }

    private inner class GestureSurface : FrameLayout(this@PackageCanvasActivity) {
        private val slop = ViewConfiguration.get(context).scaledTouchSlop
        private var downX = 0f
        private var downY = 0f
        private var lastX = 0f
        private var lastY = 0f
        private var multi = false
        private var readerLongPress = false
        private var mediaSeekGesture = false
        private var dragged = false
        private var drag: FrameLayout? = null
        private var target: FrameLayout? = null
        private var original = RectF()
        private val longPress = Runnable {
            val frame = target
            if (frame != null) {
                val element = frame.tag as Element
                select(element)
                if (element.kind == "text") {
                    readerLongPress = true
                    itemActions(frame)
                } else {
                    original = RectF(element.area)
                    drag = frame
                }
            }
        }
        private val scale = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                val next = (zoom * detector.scaleFactor).coerceIn(1f, 4f)
                panX = detector.focusX - (detector.focusX - panX) * next / zoom
                panY = detector.focusY - (detector.focusY - panY) * next / zoom
                zoom = next
                transform()
                return true
            }
        }).apply { isQuickScaleEnabled = false }

        override fun dispatchTouchEvent(event: MotionEvent): Boolean {
            if (event.pointerCount > 1) {
                multi = true
                removeCallbacks(longPress)
                drag = null
            }
            scale.onTouchEvent(event)
            return super.dispatchTouchEvent(event)
        }

        override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.x; downY = event.y
                    lastX = downX; lastY = downY
                    multi = false
                    dragged = false
                    readerLongPress = false
                    mediaSeekGesture = false
                    drag = null
                    val x = (downX - panX) / zoom / canvasWidth
                    val y = (downY - panY) / zoom / canvasHeight
                    pendingX = x; pendingY = y
                    target = (0 until canvas.childCount).map { canvas.getChildAt(it) as FrameLayout }
                        .firstOrNull { (it.tag as Element).area.contains(x, y) }
                    val frame = target
                    val element = frame?.tag as? Element
                    if (element != null) {
                        val localX = (x - element.area.left) * canvasWidth
                        val localY = (y - element.area.top) * canvasHeight
                        val handleSize = dp(if (element.kind == "music") 12 else 20)
                        val nearSide = localX < handleSize || localX > frame.width - handleSize
                        val nearVerticalEdge = localY < handleSize || localY > frame.height - handleSize
                        val onHandle = element === selected && nearSide && nearVerticalEdge
                        val onMediaSeek = when (element.kind) {
                            "music" -> localY > frame.height - dp(18)
                            "video" -> localY > frame.height - dp(28)
                            else -> false
                        }
                        mediaSeekGesture = onMediaSeek && element.kind == "music" && localX > handleSize && localX < frame.width - handleSize
                        if (!onHandle && !onMediaSeek) {
                            postDelayed(longPress, ViewConfiguration.getLongPressTimeout().toLong())
                        }
                    }
                }
                MotionEvent.ACTION_MOVE -> {
                    if (multi || drag != null || readerLongPress) return true
                    val dx = abs(event.x - downX)
                    val dy = abs(event.y - downY)
                    if (dx > slop || dy > slop) {
                        removeCallbacks(longPress)
                        if (zoom > 1f) return true
                        if (dy > dx && dy > dp(28)) {
                            val editor = target?.getChildAt(0) as? EditText
                            val scrollDirection = if (event.y < downY) 1 else -1
                            if (editor?.canScrollVertically(scrollDirection) != true && !mediaSeekGesture) return true
                        }
                    }
                }
                MotionEvent.ACTION_POINTER_DOWN -> return true
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    removeCallbacks(longPress)
                    if (drag != null || multi || readerLongPress) return true
                }
            }
            return false
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_POINTER_UP -> {
                    val remaining = if (event.actionIndex == 0) 1 else 0
                    lastX = event.getX(remaining); lastY = event.getY(remaining)
                }
                MotionEvent.ACTION_MOVE -> if (event.pointerCount == 1) {
                    val frame = drag
                    if (frame != null) {
                        val element = frame.tag as Element
                        if (!dragged && abs(event.x - downX) < slop && abs(event.y - downY) < slop) return true
                        dragged = true
                        val left = (original.left + (event.x - downX) / (canvasWidth * zoom)).coerceIn(0f, 1f - original.width())
                        val top = (original.top + (event.y - downY) / (canvasHeight * zoom)).coerceIn(0f, 1f - original.height())
                        move(element, frame, RectF(left, top, left + original.width(), top + original.height()))
                    } else if (zoom > 1f) {
                        panX += event.x - lastX; panY += event.y - lastY
                        transform()
                    }
                    lastX = event.x; lastY = event.y
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    removeCallbacks(longPress)
                    val held = drag
                    if (held != null) {
                        if (dragged) save()
                        else if (!multi && event.actionMasked == MotionEvent.ACTION_UP) itemActions(held)
                    }
                    else if (event.actionMasked == MotionEvent.ACTION_UP && !multi && zoom == 1f) {
                        val dy = event.y - downY
                        if (abs(dy) > dp(72) && abs(dy) > abs(event.x - downX)) flip(if (dy < 0) 1 else -1)
                    }
                    drag = null
                }
            }
            return true
        }
    }

    private fun transform() {
        panX = panX.coerceIn(min(0f, surface.width - canvasWidth * zoom), 0f)
        panY = panY.coerceIn(min(0f, surface.height - canvasHeight * zoom), 0f)
        canvas.scaleX = zoom; canvas.scaleY = zoom
        canvas.translationX = panX; canvas.translationY = panY
    }

    private fun confirmDeletePage() {
        val page = cards[cardIndex]
        val number = cardIndex + 1
        val lastPage = cards.size == 1
        android.app.AlertDialog.Builder(this)
            .setTitle(if (lastPage) "清空第 $number 页？" else "删除第 $number 页？")
            .setMessage(if (lastPage) "这是项目的最后一页。确认后会清空内容，保留一张空白页。"
                else "本页的内容会从项目中移除。")
            .setNegativeButton("取消", null)
            .setPositiveButton(if (lastPage) "清空" else "删除") { _, _ ->
                if (cards.getOrNull(cardIndex) !== page) return@setPositiveButton
                hideKeyboard()
                stopMusic(rememberPosition = false)
                resumeMusic = null
                page.forEach { musicPositions.remove(it) }
                selected = null
                if (lastPage) page.clear() else cards.removeAt(cardIndex)
                cardIndex = cardIndex.coerceAtMost(cards.lastIndex)
                canvas.animate().cancel()
                zoom = 1f
                panX = 0f
                panY = 0f
                render()
                save()
            }
            .show()
    }

    private fun flip(direction: Int) {
        if (canvasWidth == 0) return
        val next = cardIndex + direction
        val projects = if (next in cards.indices) emptyList() else pageScopeProjects()
        val current = projects.indexOfFirst { it.id == activeProjectId }
        val destination = if (current >= 0 && projects.size > 1) {
            projects[Math.floorMod(current + direction, projects.size)].id
        } else null
        if (destination == null && cards.size == 1 && next !in cards.indices) return

        save()
        selected = null
        hideKeyboard()
        stopMusic()
        resumeMusic = null
        canvas.animate().cancel()
        zoom = 1f
        panX = 0f
        panY = 0f
        if (destination != null) {
            musicPositions.clear()
            activeProjectId = destination
            cards.clear()
            restore()
            cardIndex = if (direction > 0) 0 else cards.lastIndex
        } else {
            cardIndex = Math.floorMod(next, cards.size)
        }
        render()
        save()
        canvas.translationY = direction * dp(32).toFloat()
        canvas.animate().translationY(0f).setDuration(160).start()
    }

    private fun save() {
        // Snapshot the visible text once when committing instead of allocating a new String on each keypress.
        captureVisibleText()
        val data = JSONArray()
        cards.forEach { items ->
            val card = JSONArray()
            items.forEach {
                card.put(JSONObject().put("kind", it.kind).put("value", it.value)
                    .put("l", it.area.left).put("t", it.area.top).put("r", it.area.right).put("b", it.area.bottom))
            }
            data.put(card)
        }
        preferences.edit().putString("cards", data.toString()).putInt("page", cardIndex).putBoolean("compact_music", true).apply()
    }

    private fun captureVisibleText() {
        cards.getOrNull(cardIndex)?.forEachIndexed { index, element ->
            if (element.kind == "text") {
                val frame = canvas.getChildAt(index) as? FrameLayout
                val editor = frame?.getChildAt(0) as? EditText
                if (editor != null) element.value = editor.text.toString()
            }
        }
    }

    private fun restore() {
        val data = runCatching { JSONArray(preferences.getString("cards", "[]")) }.getOrElse { JSONArray() }
        val compactExistingMusic = !preferences.getBoolean("compact_music", false)
        for (index in 0 until data.length()) {
            val card = data.getJSONArray(index)
            cards.add(MutableList(card.length()) {
                val item = card.getJSONObject(it)
                val savedKind = item.getString("kind")
                val kind = if (savedKind in setOf("background_music", "fixed_music")) "music" else savedKind
                val area = RectF(item.getDouble("l").toFloat(), item.getDouble("t").toFloat(),
                    item.getDouble("r").toFloat(), item.getDouble("b").toFloat())
                if (kind == "music" && compactExistingMusic) {
                    area.right = min(area.right, area.left + .28f)
                    area.bottom = min(area.bottom, area.top + .052f)
                }
                Element(kind, item.getString("value"), area)
            })
        }
        cards.forEach(::arrangePage)
        if (cards.isEmpty()) cards.add(mutableListOf())
        cardIndex = preferences.getInt("page", 0).coerceIn(cards.indices)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString(PACKAGE_PROJECT_ID, activeProjectId)
        outState.putString("kind", pendingKind)
        outState.putFloat("x", pendingX)
        outState.putFloat("y", pendingY)
        pendingCopy?.let { (kind, value) ->
            outState.putString("exportKind", kind)
            outState.putString("exportSource", value)
        }
        super.onSaveInstanceState(outState)
    }



    override fun onResume() {
        super.onResume()
        val resume = resumeMusic
        resumeMusic = null
        if (resume != null && cards[cardIndex].any { it === resume }) playMusic(resume)


    }

    override fun onPause() {
        resumeMusic = activeMusic.takeIf { musicPlaying }
        stopMusic()
        save()
        super.onPause()
    }

    private fun hideKeyboard() {
        getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(canvas.windowToken, 0)
    }

    private fun border(fill: Int, edge: Int, width: Int) = LayerDrawable(arrayOf(
        GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, if (redThemeEnabled())
            intArrayOf(0xffFFB528.toInt(), 0xffffb515.toInt(), 0xffffdf68.toInt())
        else intArrayOf(0xff36e7ff.toInt(), 0xff8a66ff.toInt(), 0xffff43d0.toInt())).apply {
            cornerRadius = dp(11).toFloat()
        },
        GradientDrawable().apply {
            setColor(fill)
            cornerRadius = dp(10).toFloat()
            if (width > 0) setStroke(dp(width), edge)
        },
    )).apply {
        val inset = dp(width.coerceAtLeast(1))
        setLayerInset(1, inset, inset, inset, inset)
    }

    private fun cyberCanvasBackground() = LayerDrawable(arrayOf(
        GradientDrawable(GradientDrawable.Orientation.TL_BR, if (redThemeEnabled())
            intArrayOf(0xeefdf8f1.toInt(), 0xeef9eee5.toInt(), 0xeefcf5ec.toInt())
        else intArrayOf(0xff283750.toInt(), 0xff303d59.toInt(), 0xff393552.toInt())).apply {
            cornerRadius = dp(12).toFloat()
        },
        GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, if (redThemeEnabled())
            intArrayOf(0xffFFB528.toInt(), 0xffffb515.toInt(), 0xffffdf68.toInt())
        else intArrayOf(0xff36e7ff.toInt(), 0xff9565ff.toInt(), 0xffff43d0.toInt())).apply {
            cornerRadius = dp(12).toFloat()
        },
    )).apply {
        val inset = dp(2)
        setLayerInset(0, inset, inset, inset, inset)
    }

    private fun redThemeEnabled() = isRedThemeEnabled(this)
    private fun accentColor() = if (redThemeEnabled()) 0xff252525.toInt() else 0xff36e7ff.toInt()
    private fun secondaryAccentColor() = if (redThemeEnabled()) 0xffFFD456.toInt() else 0xffff43d0.toInt()

    private fun dp(value: Int) = (value * resources.displayMetrics.density + .5f).toInt()
}






