package com.example.personalassistant

import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import com.example.personalassistant.data.splitOfficeMigration
import androidx.compose.material.icons.filled.TableChart
import androidx.compose.material.icons.filled.Delete
import com.example.personalassistant.data.sourceFolderMigration
import com.example.personalassistant.data.imageLabelsMigration
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.withFrameNanos
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.material.icons.filled.Settings
import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.database.ContentObserver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.os.CancellationSignal
import android.util.Size
import android.os.Build
import android.os.Bundle
import android.speech.RecognizerIntent
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.FolderSpecial
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.Screenshot
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.TravelExplore
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Send
import androidx.compose.material.icons.filled.StopCircle
import androidx.compose.material.icons.filled.Slideshow
import androidx.compose.material.icons.filled.VideoFile
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.compose.ui.viewinterop.AndroidView
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.room.Room
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import com.example.personalassistant.data.*
import com.example.personalassistant.semantic.EmbeddingModelInstaller
import com.example.personalassistant.semantic.OnnxEmbeddingEngine
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.Job
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.currentCoroutineContext
import java.text.DateFormat
import java.util.Date
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import android.media.MediaPlayer
import android.media.PlaybackParams
import android.widget.VideoView
import android.widget.MediaController
import android.view.ViewGroup
import android.view.Surface
import android.view.TextureView
import android.graphics.SurfaceTexture
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.exp
import kotlin.math.sqrt

private data class ChatMessage(val text: String, val fromUser: Boolean, val assets: List<Asset> = emptyList())
private class ImageZoomState {
    var scale by mutableFloatStateOf(1f)
    var offset by mutableStateOf(Offset.Zero)
}
private enum class PlaybackMode(val label: String) {
    SINGLE_REPEAT("单曲循环"), SEQUENTIAL("顺序播放"), SHUFFLE("随机播放"),
}
private data class ChatSession(
    val id: String,
    val title: String,
    val updatedAt: Long,
    val messages: List<ChatMessage>,
)

private fun decodeChatMessage(item: JSONObject): ChatMessage {
    val encodedAssets = item.optJSONArray("assets") ?: JSONArray()
    val assets = (0 until encodedAssets.length()).mapNotNull { index ->
        val value = encodedAssets.optJSONObject(index) ?: return@mapNotNull null
        val uri = value.optString("uri").takeIf { it.isNotBlank() } ?: return@mapNotNull null
        val name = value.optString("displayName").ifBlank { "未命名文件" }
        Asset(
            id = value.optLong("id"), uri = uri, displayName = name,
            mimeType = value.optString("mimeType", "application/octet-stream"),
            category = value.optString("category", AssetCategory.OTHER.name),
            sizeBytes = value.optLong("sizeBytes"), modifiedAt = value.optLong("modifiedAt"),
            source = value.optString("source", "device"), note = value.optString("note"),
            lastIndexedAt = if (value.isNull("lastIndexedAt")) null else value.optLong("lastIndexedAt"),
            userLabel = if (value.isNull("userLabel")) null else value.optString("userLabel"),
            inTrash = value.optBoolean("inTrash"),
            trashedAt = if (value.isNull("trashedAt")) null else value.optLong("trashedAt"),
            sourceFolder = if (value.isNull("sourceFolder")) null else value.optString("sourceFolder"),
            visionLabels = value.optString("visionLabels"),
            imageDescription = value.optString("imageDescription"),
            visualDescription = value.optString("visualDescription"),
            visualIndexedAt = if (value.isNull("visualIndexedAt")) null else value.optLong("visualIndexedAt"),
        )
    }
    val isUser = item.optBoolean("user")
    val text = item.optString("text")
    // This was a transient configuration prompt from the API-first build. It becomes stale after
    // switching providers, so remove it during restore rather than showing incorrect instructions.
    val staleSetupNotice = !isUser && (
        text.startsWith("云端 API 优先模式已开启") ||
            text.contains("DeepSeek API 还没有配置密钥") ||
            text.contains("当前未接入 DeepSeek API") ||
            text.contains("目前未接入 DeepSeek API")
        )
    val normalizedText = if (staleSetupNotice) "" else text
    return ChatMessage(normalizedText, isUser, assets)
}

private fun restoreChat(context: android.content.Context): List<ChatMessage> = runCatching {
    val json = JSONArray(context.getSharedPreferences("assistant_chat", android.content.Context.MODE_PRIVATE).getString("messages", "[]"))
    (0 until json.length()).mapNotNull { index ->
        val item = json.optJSONObject(index) ?: return@mapNotNull null
        decodeChatMessage(item)
        }.filter { it.text.isNotBlank() }
}.getOrDefault(emptyList())

private fun encodeChat(messages: List<ChatMessage>): String = JSONArray().apply {
    messages.forEach { message ->
        put(JSONObject().put("text", message.text).put("user", message.fromUser).put("assets", JSONArray().apply {
            message.assets.forEach { asset ->
                put(JSONObject()
                    .put("id", asset.id).put("uri", asset.uri).put("displayName", asset.displayName)
                    .put("mimeType", asset.mimeType).put("category", asset.category).put("sizeBytes", asset.sizeBytes)
                    .put("modifiedAt", asset.modifiedAt).put("source", asset.source).put("note", asset.note)
                    .put("lastIndexedAt", asset.lastIndexedAt).put("userLabel", asset.userLabel)
                    .put("inTrash", asset.inTrash).put("trashedAt", asset.trashedAt)
                    .put("sourceFolder", asset.sourceFolder)
                    .put("visionLabels", asset.visionLabels)
                    .put("imageDescription", asset.imageDescription)
                    .put("visualDescription", asset.visualDescription)
                    .put("visualIndexedAt", asset.visualIndexedAt))
            }
        }))
    }
}.toString()

private fun sessionTitle(messages: List<ChatMessage>): String = messages.firstOrNull { it.fromUser }
    ?.text?.replace(Regex("\\s+"), " ")?.trim()?.takeIf { it.isNotBlank() }
    ?.let { if (it.length > 28) it.take(28) + "…" else it } ?: "新对话"

private fun restoreChatSessions(context: android.content.Context): List<ChatSession> {
    val preferences = context.getSharedPreferences("assistant_chat", android.content.Context.MODE_PRIVATE)
    val stored = preferences.getString("sessions", null)
    if (!stored.isNullOrBlank()) {
        val restored = runCatching {
            val json = JSONArray(stored)
            (0 until json.length()).mapNotNull sessionLoop@ { index ->
                val item = json.optJSONObject(index) ?: return@sessionLoop null
                val messagesJson = item.optJSONArray("messages") ?: JSONArray()
                val messages = (0 until messagesJson.length()).mapNotNull messageLoop@ { messageIndex ->
                    val message = messagesJson.optJSONObject(messageIndex) ?: return@messageLoop null
                    decodeChatMessage(message)
                }.filter { it.text.isNotBlank() }
                ChatSession(
                    id = item.optString("id").takeIf { it.isNotBlank() } ?: "chat-$index",
                    title = item.optString("title").ifBlank { sessionTitle(messages) },
                    updatedAt = item.optLong("updatedAt", 0L),
                    messages = messages,
                )
            }
        }.getOrNull()
        if (!restored.isNullOrEmpty()) return restored
    }
    // One-time migration: preserve the existing single chat as the first session.
    val legacyMessages = restoreChat(context)
    return listOf(ChatSession("legacy-${System.currentTimeMillis()}", sessionTitle(legacyMessages), System.currentTimeMillis(), legacyMessages))
}

private fun encodeChatSessions(sessions: List<ChatSession>): String = JSONArray().apply {
    sessions.forEach { session ->
        put(JSONObject()
            .put("id", session.id)
            .put("title", session.title)
            .put("updatedAt", session.updatedAt)
            .put("messages", JSONArray(encodeChat(session.messages))))
    }
}.toString()

private fun persistChatSessions(context: android.content.Context, sessions: List<ChatSession>, activeId: String) {
    context.getSharedPreferences("assistant_chat", android.content.Context.MODE_PRIVATE).edit()
        .putString("sessions", encodeChatSessions(sessions))
        .putString("active_session_id", activeId)
        .remove("messages")
        .apply()
}

private fun chatContext(messages: List<ChatMessage>): String = messages.takeLast(24).mapNotNull { message ->
    message.text.takeIf { it.isNotBlank() }?.let { "${if (message.fromUser) "用户" else "助手"}：$it" }
}.joinToString("\n").takeLast(5_500)

private fun likelyResourceRequest(text: String): Boolean = Regex("找|搜索|搜一下|有没有|哪个文件|文件名|照片|图片|截图|视频|录音|音频|文档|word|pdf|excel|ppt|资源库|之前保存|我存|文件夹|文件|记得|印象|情节|片段|以前|曾经|那篇|某篇|提到|写过|看过", RegexOption.IGNORE_CASE).containsMatchIn(text)

private fun assetEvidenceSnippet(asset: com.example.personalassistant.data.Asset, query: String): String {
    val body = asset.searchableText.ifBlank { asset.visualDescription.ifBlank { asset.imageDescription } }
    if (body.isBlank()) return ""
    val terms = Regex("[\\u3400-\\u9fff]{2,}|[\\p{L}\\p{N}]{3,}").findAll(query).map { it.value }.toList()
    val hit = terms.firstNotNullOfOrNull { term -> body.indexOf(term, ignoreCase = true).takeIf { it >= 0 } } ?: 0
    val start = (hit - 90).coerceAtLeast(0)
    return (if (start > 0) "…" else "") + body.substring(start, (start + 360).coerceAtMost(body.length)) + if (start + 360 < body.length) "…" else ""
}

private fun historySearchTerms(text: String): Set<String> {
    val latin = Regex("[a-z0-9]{2,}", RegexOption.IGNORE_CASE).findAll(text).map { it.value.lowercase() }
    val cjk = Regex("[\\u3400-\\u9fff]+").findAll(text)
        .flatMap { match -> if (match.value.length < 2) sequenceOf(match.value) else match.value.windowed(2, 1).asSequence() }
    return (latin + cjk).filter { it.isNotBlank() }.toSet()
}

private fun searchChatHistory(messages: List<ChatMessage>, query: String, limit: Int = 30): List<Int> {
    val terms = historySearchTerms(query)
    if (terms.isEmpty()) return emptyList()
    return messages.indices.mapNotNull { index ->
        val text = messages[index].text.lowercase()
        val score = terms.count { term -> text.contains(term) }
        if (score == 0) null else index to (score * 100 + index)
    }.sortedByDescending { it.second }.take(limit).map { it.first }
}

private fun retrieveChatMemory(messages: List<ChatMessage>, query: String): String {
    val indices = searchChatHistory(messages, query, 5).sorted()
    return indices.joinToString("\n") { index ->
        val message = messages[index]
        "${if (message.fromUser) "用户" else "助手"}：${message.text.take(700)}"
    }.takeLast(3_000)
}

class MainActivity : ComponentActivity() {
    private lateinit var repository: AssetRepository
    private var mediaObserver: ContentObserver? = null
    private val mediaHandler = Handler(Looper.getMainLooper())
    private val mediaRescan = Runnable { lifecycleScope.launch {
        runCatching { repository.scanAuthorizedMedia() }
        ImageIndexScheduler.enqueue(applicationContext)
    } }
    private val categories = listOf(null, AssetCategory.IMAGE, AssetCategory.VIDEO, AssetCategory.AUDIO, AssetCategory.TEXT, AssetCategory.WORD, AssetCategory.PDF, AssetCategory.EXCEL, AssetCategory.PPT, AssetCategory.OTHER)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val apiModePreferences = getSharedPreferences("compatible_api", android.content.Context.MODE_PRIVATE)
        apiModePreferences.edit().putBoolean("enabled", true).putBoolean("cloud_primary_mode_selected_v1", true).commit()
        com.example.personalassistant.inference.CompatibleApiClient(applicationContext).migrateLegacyDefaults()
        val migration = object : Migration(1, 2) {
            override fun migrate(database: SupportSQLiteDatabase) { database.execSQL("ALTER TABLE assets ADD COLUMN userLabel TEXT") }
        }
        val trashMigration = object : Migration(2, 3) {
            override fun migrate(database: SupportSQLiteDatabase) { database.execSQL("ALTER TABLE assets ADD COLUMN inTrash INTEGER NOT NULL DEFAULT 0") }
        }
        val trashTimestampMigration = object : Migration(3, 4) {
            override fun migrate(database: SupportSQLiteDatabase) { database.execSQL("ALTER TABLE assets ADD COLUMN trashedAt INTEGER") }
        }
        val db = Room.databaseBuilder(applicationContext, AssistantDatabase::class.java, "assistant-assets.db").addMigrations(migration, trashMigration, trashTimestampMigration, splitOfficeMigration, sourceFolderMigration, imageLabelsMigration, imageDescriptionMigration, searchableTextMigration, assetChunksMigration, visualDescriptionMigration).build()
        repository = AssetRepository(applicationContext, db.assetDao(), db.semanticDao())
        lifecycleScope.launch { runCatching { repository.indexPendingTextAssets() } }
        handleSharedLink(intent)
        val cleanup = PeriodicWorkRequestBuilder<TrashCleanupWorker>(1, TimeUnit.DAYS).build()
        WorkManager.getInstance(applicationContext).enqueueUniquePeriodicWork("asset-trash-cleanup", ExistingPeriodicWorkPolicy.KEEP, cleanup)
        // Cancel any local image-inference work that may have been persisted by an older APK.
        ImageIndexScheduler.restart(applicationContext)
        // If the offline embedding model is installed, keep image OCR running automatically in the
        // background so screenshots become semantically searchable without any user action.
        if (com.example.personalassistant.semantic.EmbeddingModelInstaller.isInstalled(applicationContext)) {
            lifecycleScope.launch {
                runCatching {
                    if (repository.semanticDao.countImagesNeedingOcr() > 0) ImageOcrWorker.enqueue(applicationContext)
                }
            }
        }
        setContent { MaterialTheme(colorScheme = lightColorScheme(primary = androidx.compose.ui.graphics.Color(0xFF535FD2), background = androidx.compose.ui.graphics.Color(0xFFF7F7FB))) { AssistantScreen(repository, categories) } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleSharedLink(intent)
    }

    private fun handleSharedLink(incoming: Intent?) {
        if (incoming?.action != Intent.ACTION_SEND) return
        val text = buildList {
            incoming.getStringExtra(Intent.EXTRA_TEXT)?.let(::add)
            incoming.getStringExtra(Intent.EXTRA_HTML_TEXT)?.let(::add)
            incoming.dataString?.let(::add)
            incoming.clipData?.let { clip ->
                for (index in 0 until clip.itemCount) add(runCatching { clip.getItemAt(index).coerceToText(this@MainActivity)?.toString() }.getOrNull().orEmpty())
            }
        }.joinToString("\n")
        val link = Regex("https?://[^\\s<>\\\"“”]+", RegexOption.IGNORE_CASE)
            .find(text)?.value?.trimEnd('.', ',', ')', '，', '。', '）', '】', '！', '；') ?: return
        val parsed = runCatching { Uri.parse(link) }.getOrNull() ?: return
        if (parsed.host.isNullOrBlank()) return
        lifecycleScope.launch { repository.saveCapturedLink(link) }
        val captureIntent = Intent(this, com.example.personalassistant.capture.FloatingAssistantService::class.java)
            .setAction(com.example.personalassistant.capture.FloatingAssistantService.ACTION_OPEN_SHARED_LINK)
            .putExtra(com.example.personalassistant.capture.FloatingAssistantService.EXTRA_SHARED_LINK, link)
        runCatching { startService(captureIntent) }
    }

    override fun onStart() {
        super.onStart()
        val observer = object : ContentObserver(mediaHandler) {
            override fun onChange(selfChange: Boolean, uri: Uri?) {
                mediaHandler.removeCallbacks(mediaRescan)
                if (uri != null) {
                    lifecycleScope.launch {
                        val synced = runCatching { repository.syncChangedMedia(uri) }.getOrDefault(false)
                        if (synced) {
                            if (EmbeddingModelInstaller.isInstalled(applicationContext)) ImageOcrWorker.enqueue(applicationContext)
                            ImageIndexScheduler.enqueue(applicationContext)
                        } else mediaHandler.postDelayed(mediaRescan, 900)
                    }
                } else mediaHandler.postDelayed(mediaRescan, 900)
            }
        }
        mediaObserver = observer
        listOf(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, MediaStore.Video.Media.EXTERNAL_CONTENT_URI, MediaStore.Audio.Media.EXTERNAL_CONTENT_URI).forEach {
            contentResolver.registerContentObserver(it, true, observer)
        }
        val canReadImages = if (Build.VERSION.SDK_INT >= 33) {
            ContextCompat.checkSelfPermission(this, Manifest.permission.READ_MEDIA_IMAGES) == PackageManager.PERMISSION_GRANTED ||
                (Build.VERSION.SDK_INT >= 34 && ContextCompat.checkSelfPermission(this, "android.permission.READ_MEDIA_VISUAL_USER_SELECTED") == PackageManager.PERMISSION_GRANTED)
        } else ContextCompat.checkSelfPermission(this, Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
        if (canReadImages) {
            lifecycleScope.launch {
                runCatching { repository.scanAuthorizedMedia() }
                ImageIndexScheduler.enqueue(applicationContext)
            }
        }
    }

    override fun onStop() {
        mediaObserver?.let(contentResolver::unregisterContentObserver)
        mediaObserver = null
        mediaHandler.removeCallbacks(mediaRescan)
        super.onStop()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ChatIconHint(label: String, content: @Composable () -> Unit) {
    TooltipBox(
        positionProvider = TooltipDefaults.rememberPlainTooltipPositionProvider(),
        tooltip = { PlainTooltip { Text(label) } },
        state = rememberTooltipState(),
        content = content,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AssistantScreen(repository: AssetRepository, categories: List<AssetCategory?>) {
    val context = LocalContext.current
    var selected by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf<AssetCategory?>(null) }
    var page by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf("chat") }
    var pageBackStack by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(emptyList<String>()) }
    var returnToModelPicker by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    var openedFolder by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf<String?>(null) }
    var fileQuery by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf("") }
    var searchReturnPage by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf("library") }
    var searchCategory by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf<AssetCategory?>(null) }
    var searchScopeMenu by remember { mutableStateOf(false) }
    var searchHistory by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    val showTrash = page == "trash"
    var densityLevel by androidx.compose.runtime.saveable.rememberSaveable { mutableIntStateOf(2) }
    val compact = densityLevel <= 2
    var densityMenu by remember { mutableStateOf(false) }
    var listView by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    var captureEnabled by remember { mutableStateOf(false) }
    var gridColumns by remember { mutableIntStateOf(3) }
    var selectedIds by remember { mutableStateOf<Set<Long>>(emptySet()) }
    var descriptionAsset by remember { mutableStateOf<Asset?>(null) }
    var previewAsset by remember { mutableStateOf<Asset?>(null) }
    var previewCandidates by remember { mutableStateOf<List<Asset>>(emptyList()) }
    var previewScopeLabel by remember { mutableStateOf("本次结果") }
    var confirmBulkRemove by remember { mutableStateOf(false) }
    var showCategoryMenu by remember { mutableStateOf(false) }
    var pendingTrashIds by remember { mutableStateOf<List<Long>>(emptyList()) }
    var pendingTrashMode by remember { mutableStateOf(true) }
    var scanning by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("资源仅保存在本机") }
    var query by remember { mutableStateOf("") }
    var composerExpanded by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    var editAsset by remember { mutableStateOf<Asset?>(null) }
    var editName by remember { mutableStateOf("") }
    var editNote by remember { mutableStateOf("") }
    var voiceLauncherCallback by remember { mutableStateOf<((String) -> Unit)?>(null) }
    var showApiDialog by remember { mutableStateOf(false) }
    var showChannelEditor by remember { mutableStateOf(false) }
    var showModelPicker by remember { mutableStateOf(false) }
    var channelsVersion by remember { mutableStateOf(0) }
    val apiClient = remember { com.example.personalassistant.inference.CompatibleApiClient(context) }
    val connectionState by apiClient.connectionStatus.collectAsState()
    var apiStatus by remember { mutableStateOf("") }
    val modelParameterPrefs = remember { context.getSharedPreferences("model_parameters", android.content.Context.MODE_PRIVATE) }
    var responseBudget by androidx.compose.runtime.saveable.rememberSaveable { mutableIntStateOf(modelParameterPrefs.getInt("reply_chars", 0)) }
    var sessions by remember { mutableStateOf(restoreChatSessions(context)) }
    var activeSessionId by androidx.compose.runtime.saveable.rememberSaveable {
        mutableStateOf(context.getSharedPreferences("assistant_chat", android.content.Context.MODE_PRIVATE)
            .getString("active_session_id", null) ?: sessions.first().id)
    }
    val activeSession = sessions.firstOrNull { it.id == activeSessionId } ?: sessions.first()
    val chatMessages = remember(activeSession.id) {
        mutableStateListOf<ChatMessage>().apply { addAll(activeSession.messages) }
    }
    val chatListState = rememberLazyListState()
    var pendingChatJump by remember { mutableIntStateOf(-1) }
    var showChatDrawer by remember { mutableStateOf(false) }
    var pendingDeleteSession by remember { mutableStateOf<ChatSession?>(null) }
    var reasoningDepth by androidx.compose.runtime.saveable.rememberSaveable { mutableIntStateOf(modelParameterPrefs.getInt("api_depth", 0).coerceIn(0, 3)) }
    var useLocalResourceSearch by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(modelParameterPrefs.getBoolean("use_resource_search", true)) }
    var webSearchEnabled by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(modelParameterPrefs.getBoolean("web_search_enabled", false)) }
    LaunchedEffect(chatMessages.size, chatMessages.lastOrNull()?.text) {
        val updated = sessions.map { session ->
            if (session.id == activeSession.id) session.copy(
                title = sessionTitle(chatMessages),
                updatedAt = System.currentTimeMillis(),
                messages = chatMessages.toList(),
            ) else session
        }
        sessions = updated
        context.getSharedPreferences("assistant_chat", android.content.Context.MODE_PRIVATE).edit()
            .putString("sessions", encodeChatSessions(updated))
            .putString("active_session_id", activeSession.id)
            .remove("messages")
            .apply()
    }
    LaunchedEffect(activeSession.id) {
        if (chatMessages.isNotEmpty()) chatListState.scrollToItem(chatMessages.lastIndex)
    }
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    var sending by remember { mutableStateOf(false) }
    var activeSendJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    // --- On-device semantic search (Qwen3-Embedding-0.6B via ONNX Runtime) ---
    val embeddingEngine = remember { OnnxEmbeddingEngine(context.applicationContext) }
    val semanticSearch = remember { SemanticSearchEngine(context.applicationContext, repository.semanticDao, embeddingEngine) }
    var embeddingInstalled by remember { mutableStateOf(EmbeddingModelInstaller.isInstalled(context)) }
    var embeddingInstalling by remember { mutableStateOf(false) }
    var embeddingStatus by remember { mutableStateOf("") }
    var semanticIndexed by remember { mutableIntStateOf(0) }
    var semanticWorking by remember { mutableStateOf(false) }
    var semanticResults by remember { mutableStateOf<List<com.example.personalassistant.data.SemanticHit>>(emptyList()) }
    var semanticProgress by remember { mutableStateOf("") }
    var indexSection by androidx.compose.runtime.saveable.rememberSaveable { mutableIntStateOf(0) }
    var indexCategory by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(AssetCategory.IMAGE.name) }
    var ocrDone by remember { mutableIntStateOf(0) }
    var ocrPending by remember { mutableIntStateOf(0) }
    var ocrRunning by remember { mutableStateOf(false) }
    var visualIndexed by remember { mutableIntStateOf(0) }
    var visualPending by remember { mutableIntStateOf(0) }
    var visualRunning by remember { mutableStateOf(false) }
    var visualStatus by remember { mutableStateOf("") }
    var pilotPickerOpen by remember { mutableStateOf(false) }
    var visualIndexDialogOpen by remember { mutableStateOf(false) }
    var pilotQuery by remember { mutableStateOf("") }
    var pilotFolder by remember { mutableStateOf("A1鸡肋") }
    var pilotOffset by remember { mutableIntStateOf(0) }
    var pilotRows by remember { mutableStateOf<List<Asset>>(emptyList()) }
    var selectedPilotIds by remember { mutableStateOf<Set<Long>>(emptySet()) }
    var indexedVisualRows by remember { mutableStateOf<List<Asset>>(emptyList()) }
    var indexedVisualOffset by remember { mutableIntStateOf(0) }
    var embeddingPickerLauncher by remember { mutableStateOf<((android.net.Uri?) -> Unit)?>(null) }
    val embeddingPicker = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocument()) { uri ->
        embeddingPickerLauncher?.let { it(uri) }
    }
    LaunchedEffect(embeddingInstalled, page) {
        if (embeddingInstalled) {
            runCatching { semanticIndexed = semanticSearch.indexedCount() }
        }
        while (page == "semantic") {
            runCatching {
                ocrDone = repository.semanticDao.countImagesOcrDone()
                ocrPending = repository.semanticDao.countImagesNeedingOcr()
                semanticIndexed = semanticSearch.indexedCount()
                if (ocrPending == 0) ocrRunning = false
                visualPending = repository.assetDao.countPendingVisualIndexes()
                visualIndexed = repository.assetDao.countVisualIndexed()
                val work = withContext(Dispatchers.IO) {
                    runCatching { WorkManager.getInstance(context).getWorkInfosForUniqueWork(VisionImageIndexWorker.UNIQUE_WORK).get() }.getOrDefault(emptyList())
                }
                val currentWork = work.firstOrNull { it.state == androidx.work.WorkInfo.State.RUNNING || it.state == androidx.work.WorkInfo.State.ENQUEUED }
                    ?: work.lastOrNull()
                visualRunning = currentWork?.state == androidx.work.WorkInfo.State.RUNNING || currentWork?.state == androidx.work.WorkInfo.State.ENQUEUED
                if (!visualRunning && currentWork?.state == androidx.work.WorkInfo.State.FAILED) {
                    visualStatus = currentWork.outputData.getString(VisionImageIndexWorker.KEY_ERROR).orEmpty().ifBlank { "画面识别失败，可修复文件权限后重新选择试验图片。" }
                } else if (!visualRunning && currentWork?.state == androidx.work.WorkInfo.State.SUCCEEDED && visualStatus.startsWith("正在识别")) {
                    visualStatus = "本次试验图片识别完成；已建立 $visualIndexed 张图片的画面描述索引。"
                } else if (visualRunning) {
                    val progress = currentWork?.progress?.getInt(VisionImageIndexWorker.KEY_PROGRESS, 0) ?: 0
                    val total = currentWork?.progress?.getInt(VisionImageIndexWorker.KEY_TOTAL, 0) ?: 0
                    visualStatus = "正在用 InferWay Qwen 35B 识别试验图片（本批 $progress / $total）…"
                }
            }
            kotlinx.coroutines.delay(1500)
        }
    }
    LaunchedEffect(pilotPickerOpen, pilotQuery, pilotFolder, pilotOffset) {
        if (pilotPickerOpen) {
            if (pilotOffset == 0) kotlinx.coroutines.delay(250)
            val rows = withContext(Dispatchers.IO) { repository.assetDao.getImagesForPilotPicker(pilotQuery.trim(), pilotFolder.trim(), 80, pilotOffset) }
            pilotRows = if (pilotOffset == 0) rows else (pilotRows + rows).distinctBy { it.id }
        }
    }
    LaunchedEffect(visualIndexDialogOpen, indexedVisualOffset) {
        if (visualIndexDialogOpen) {
            val rows = withContext(Dispatchers.IO) { repository.assetDao.getVisualIndexedImages(50, indexedVisualOffset) }
            indexedVisualRows = if (indexedVisualOffset == 0) rows else (indexedVisualRows + rows).distinctBy { it.id }
        }
    }
    fun stopResponse() {
        apiClient.cancelActiveRequest()
        activeSendJob?.cancel()
    }
    fun showAssetPreview(asset: Asset, candidates: List<Asset>, scopeLabel: String) {
        previewCandidates = candidates.distinctBy { it.id }.ifEmpty { listOf(asset) }
        previewScopeLabel = scopeLabel
        previewAsset = asset
    }
    fun snapshotActiveSession(): List<ChatSession> = sessions.map { session ->
        if (session.id == activeSession.id) session.copy(
            title = sessionTitle(chatMessages),
            updatedAt = System.currentTimeMillis(),
            messages = chatMessages.toList(),
        ) else session
    }
    fun startNewChat() {
        if (sending) {
            scope.launch { snackbarHostState.showSnackbar("请先停止当前回答，再切换或新建聊天") }
            return
        }
        val saved = snapshotActiveSession()
        val fresh = ChatSession("chat-${System.currentTimeMillis()}-${(0..9999).random()}", "新对话", System.currentTimeMillis(), emptyList())
        val updated = listOf(fresh) + saved
        sessions = updated
        activeSessionId = fresh.id
        persistChatSessions(context, updated, fresh.id)
        showChatDrawer = false
        query = ""
    }
    fun selectChatSession(session: ChatSession) {
        if (sending) {
            scope.launch { snackbarHostState.showSnackbar("请先停止当前回答，再切换聊天") }
            return
        }
        val saved = snapshotActiveSession()
        sessions = saved
        activeSessionId = session.id
        persistChatSessions(context, saved, session.id)
        showChatDrawer = false
        query = ""
    }
    fun deleteChatSession(session: ChatSession) {
        if (sending) {
            scope.launch { snackbarHostState.showSnackbar("请先停止当前回答，再删除聊天") }
            return
        }
        val saved = snapshotActiveSession()
        val remaining = saved.filterNot { it.id == session.id }.toMutableList()
        val deletingActive = session.id == activeSession.id
        if (remaining.isEmpty()) {
            remaining += ChatSession("chat-${System.currentTimeMillis()}-${(0..9999).random()}", "新对话", System.currentTimeMillis(), emptyList())
        }
        val nextActive = if (deletingActive) remaining.first().id else activeSession.id
        sessions = remaining
        activeSessionId = nextActive
        persistChatSessions(context, remaining, nextActive)
        pendingDeleteSession = null
    }
    val activeAssets by repository.observe(selected).collectAsState(initial = emptyList())
    val indexAssets by remember(repository) { repository.observe(null) }.collectAsState(initial = emptyList())
    val trashAssets by repository.observeTrash().collectAsState(initial = emptyList())
    val trashCount by repository.observeTrashCount().collectAsState(initial = 0)
    var sort by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(BrowseSort.RECENT) }
    var sorting by remember { mutableStateOf(false) }
    val assets = if (showTrash) trashAssets else activeAssets
    val visibleFiles = remember(assets, page, openedFolder, sort) {
        val files = if (page == "folder") assets.filter { it.sourceFolder == openedFolder } else assets
        files.sortedWith(sort.comparator({ it.userLabel ?: it.displayName }, { it.sizeBytes }, { it.modifiedAt }))
    }
    val folders = remember(assets, sort) {
        assets.groupBy { it.sourceFolder }.entries.sortedWith(
            sort.comparator({ folderLabel(it.key).substringAfterLast('/') }, { it.value.sumOf(Asset::sizeBytes) }, { it.value.maxOf(Asset::modifiedAt) })
        )
    }
    LaunchedEffect(page, pendingChatJump, chatMessages.size) {
        if (page == "chat" && pendingChatJump >= 0 && chatMessages.isNotEmpty()) {
            chatListState.animateScrollToItem(pendingChatJump.coerceIn(0, chatMessages.lastIndex))
            pendingChatJump = -1
        }
    }
    LaunchedEffect(reasoningDepth, responseBudget, useLocalResourceSearch, webSearchEnabled) {
        modelParameterPrefs.edit()
            .putInt("api_depth", reasoningDepth)
            .putInt("reply_chars", responseBudget).putBoolean("use_resource_search", useLocalResourceSearch)
            .putBoolean("web_search_enabled", webSearchEnabled).apply()
    }
    LaunchedEffect(Unit) { apiClient.setEnabled(true); ImageIndexScheduler.pause(context) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val uri = result.data?.data
        if (uri != null) scope.launch {
            val flags = result.data?.flags ?: Intent.FLAG_GRANT_READ_URI_PERMISSION
            val ok = repository.importDocument(uri, flags)
            status = if (ok) "文件已加入资源库" else "该文件已在资源库中"
            if (ok) {
                ImageIndexScheduler.enqueue(context)
                runCatching { repository.indexPendingTextAssets() }
            }
        }
    }
    fun pickDocument() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*").addCategory(Intent.CATEGORY_OPENABLE)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        picker.launch(intent)
    }
    val voice = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val spoken = result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
        if (!spoken.isNullOrBlank()) voiceLauncherCallback?.invoke(spoken)
    }
    var pendingRename by remember { mutableStateOf<Pair<Asset, String>?>(null) }
    val renameConsent = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        val pending = pendingRename
        pendingRename = null
        if (result.resultCode == android.app.Activity.RESULT_OK && pending != null) scope.launch {
            try { repository.renameAsset(pending.first, pending.second, consentGranted = true); repository.updateDetails(pending.first.id, pending.second, pending.first.note); status = "文件已重命名" }
            catch (e: Exception) { status = e.message ?: "重命名失败" }
        } else status = "已取消重命名"
    }
    var pendingUndoMoves by remember { mutableStateOf<List<Pair<Asset, String>>>(emptyList()) }
    var chooseMove by remember { mutableStateOf(false) }
    var pendingMove by remember { mutableStateOf<List<Pair<Asset, String>>>(emptyList()) }
    var movesAreUndo by remember { mutableStateOf(false) }
    val moveConsent = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        val moves = pendingMove
        val undoing = movesAreUndo
        pendingMove = emptyList()
        if (result.resultCode == android.app.Activity.RESULT_OK && moves.isNotEmpty()) scope.launch {
            val completed = mutableListOf<Pair<Asset, String>>()
            for ((file, destination) in moves) {
                try {
                    repository.moveMediaFile(file, destination)
                    file.sourceFolder?.let { origin -> completed.add(file.copy(sourceFolder = destination) to origin) }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // Keep successful moves available for undo even if a provider rejects another file.
                }
            }
            selectedIds = emptySet()
            if (completed.isNotEmpty() && !undoing) {
                val undo = snackbarHostState.showSnackbar("已移动 ${completed.size}/${moves.size} 项", actionLabel = "撤销", withDismissAction = true)
                if (undo == SnackbarResult.ActionPerformed) pendingUndoMoves = completed
            } else snackbarHostState.showSnackbar("已${if (undoing) "恢复" else "移动"} ${completed.size}/${moves.size} 项")
        }
    }
    fun requestMove(moves: List<Pair<Asset, String>>, undoing: Boolean) {
        try {
            val consent = repository.requestMediaMove(moves.map { it.first })
            pendingMove = moves
            movesAreUndo = undoing
            moveConsent.launch(androidx.activity.result.IntentSenderRequest.Builder(consent.intentSender).build())
        } catch (_: Exception) {
            pendingMove = emptyList()
            scope.launch { snackbarHostState.showSnackbar("系统无法授权移动这些文件") }
        }
    }
    LaunchedEffect(pendingUndoMoves) {
        if (pendingUndoMoves.isNotEmpty()) {
            val moves = pendingUndoMoves
            pendingUndoMoves = emptyList()
            requestMove(moves, undoing = true)
        }
    }
    val trashConsent = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        val ids = pendingTrashIds
        val moveToTrash = pendingTrashMode
        pendingTrashIds = emptyList()
        if (result.resultCode == android.app.Activity.RESULT_OK && ids.isNotEmpty()) scope.launch {
            try {
                if (moveToTrash) repository.moveToTrash(ids) else repository.restoreFromTrash(ids)
                selectedIds = emptySet()
                status = if (moveToTrash) "已移入回收站，保留 30 天" else "已恢复到资源库"
            } catch (e: Exception) { status = e.message ?: "回收站操作失败" }
        } else status = "已取消此操作"
    }
    val audioPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            voiceLauncherCallback?.let { callback ->
                val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM).putExtra(RecognizerIntent.EXTRA_LANGUAGE, "zh-CN")
                try { voice.launch(intent) } catch (_: Exception) { status = "此设备未提供语音识别服务" }
            }
        } else status = "未授予麦克风权限"
    }
    fun startVoiceInput(onText: (String) -> Unit) {
        voiceLauncherCallback = onText
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "zh-CN")
            try { voice.launch(intent) } catch (_: Exception) { status = "此设备未提供语音识别服务" }
        } else audioPermission.launch(Manifest.permission.RECORD_AUDIO)
    }
    val perms = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        val allowed = result.values.any { it }
        if (allowed) scope.launch { scanning = true; try { status = "正在扫描已授权的媒体…"; val n = repository.scanAuthorizedMedia(); ImageIndexScheduler.enqueue(context); status = "扫描完成，已同步 $n 项" } catch (e: Exception) { status = e.message ?: "媒体扫描失败" } finally { scanning = false } }
        else status = "未授予媒体权限，可使用“导入文件”选择文件"
    }
    fun scanDocuments() {
        if (scanning) return
        scope.launch {
            scanning = true
            val message = try {
                val added = repository.scanSharedDocuments()
                ImageIndexScheduler.enqueue(context)
                repository.indexPendingTextAssets()
                "共享存储扫描完成，新增 $added 个文档或其他文件"
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                "共享存储扫描未完成"
            } finally {
                scanning = false
            }
            snackbarHostState.showSnackbar(message)
        }
    }
    val sharedAccess = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (Build.VERSION.SDK_INT >= 30 && android.os.Environment.isExternalStorageManager()) scanDocuments()
        else scope.launch { snackbarHostState.showSnackbar("未开启共享存储访问") }
    }
    fun requestSharedScan() {
        if (Build.VERSION.SDK_INT >= 30 && !android.os.Environment.isExternalStorageManager()) {
            try {
                sharedAccess.launch(Intent(android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:" + context.packageName)))
            } catch (_: Exception) {
                scope.launch { snackbarHostState.showSnackbar("无法打开存储授权设置") }
            }
        } else if (Build.VERSION.SDK_INT < 30 && ContextCompat.checkSelfPermission(context, Manifest.permission.READ_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
            perms.launch(arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE))
        } else scanDocuments()
    }

    fun scan() {
        val requested = if (Build.VERSION.SDK_INT >= 34) arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO, Manifest.permission.READ_MEDIA_AUDIO, "android.permission.READ_MEDIA_VISUAL_USER_SELECTED") else if (Build.VERSION.SDK_INT >= 33) arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO, Manifest.permission.READ_MEDIA_AUDIO) else arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
        val missing = requested.filter { ContextCompat.checkSelfPermission(context, it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isEmpty()) scope.launch { scanning = true; try { status = "正在扫描已授权的媒体…"; val n = repository.scanAuthorizedMedia(); ImageIndexScheduler.enqueue(context); status = "扫描完成，已同步 $n 项" } catch (e: Exception) { status = e.message ?: "媒体扫描失败" } finally { scanning = false } } else perms.launch(missing.toTypedArray())
    }
    var searchHistoryInChat by remember { mutableStateOf(false) }

    fun sendMessage() {
        val message = query.trim()
        if (message.isBlank() || sending) return
        val previousConversation = chatMessages.toList()

        chatMessages.add(ChatMessage(message, fromUser = true))
        query = ""
        sending = true
        activeSendJob = scope.launch {
            try {
                // Resource lookup is a chat tool: invoke it when the request is about local files,
                // and carry the previous result set forward for follow-up questions.
                val previousAssets = if (useLocalResourceSearch) chatMessages.dropLast(1).lastOrNull { !it.fromUser && it.assets.isNotEmpty() }?.assets.orEmpty() else emptyList()
                val keywordFound = if (!useLocalResourceSearch) emptyList() else when {
                    likelyResourceRequest(message) -> repository.searchByMetadata(message)
                    previousAssets.isNotEmpty() && Regex("它|那个|这些|这几个|上面|刚才|哪个|里面|文件夹|详细", RegexOption.IGNORE_CASE).containsMatchIn(message) -> previousAssets
                    else -> emptyList()
                }
                // Semantic (meaning-based) retrieval: catches matches that share no literal words
                // with the query, e.g. asking about "出轨" finds a passage about "养了小三".
                val semanticHits = if (useLocalResourceSearch && likelyResourceRequest(message) && embeddingInstalled) {
                    runCatching { semanticSearch.search(message, 5) }.getOrDefault(emptyList())
                } else emptyList()
                val semanticSnippets = semanticHits.associate { it.asset.id to it.chunkText }
                val found: List<Asset> = (keywordFound + semanticHits.map { it.asset }).distinctBy { it.id }
                val semanticIds = semanticHits.map { it.asset.id }.toSet()
                val evidence = found.take(8).mapIndexed { index, asset ->
                    val snippet = semanticSnippets[asset.id]?.takeIf { it.isNotBlank() } ?: assetEvidenceSnippet(asset, message)
                    "${index + 1}. 文件名：${asset.userLabel ?: asset.displayName}；类型：${categoryLabel(asset.category)}；来源文件夹：${asset.sourceFolder ?: "未知"}；备注：${asset.note.ifBlank { "无" }}；${if (asset.id in semanticIds) "语义匹配" else "关键词匹配"}；命中片段：${snippet.ifBlank { "无" }}"
                }.joinToString("\n")
                val history = previousConversation.filter { it.text.isNotBlank() &&
                    (it.fromUser || (!it.text.startsWith("正在请求 ") && !it.text.contains(" API 请求失败：") && !it.text.startsWith("已停止本轮请求")))
                }.map { (if (it.fromUser) "user" else "assistant") to it.text }
                val activeChannel = apiClient.activeChannel()
                val reasoningOptions = apiClient.reasoningOptions(activeChannel)
                val selectedReasoningOption = reasoningOptions.firstOrNull { it.depth == reasoningDepth }
                    ?: reasoningOptions.firstOrNull { it.depth > 0 }
                    ?: reasoningOptions.firstOrNull()
                val reasoningEffort = selectedReasoningOption?.effort
                val prompt = buildString {
                    if (evidence.isNotBlank()) appendLine("本地资料候选（只包含少量本地匹配片段；若与问题不相关请忽略）：\n$evidence")
                    append(message)
                }
                if (apiClient.activeChannel() == null) {
                    chatMessages.add(ChatMessage("还没有选择 API 渠道。点顶部的模型名称，进入管理渠道后添加 OpenAI 或 Anthropic 兼容接口后即可使用。", fromUser = false, assets = found))
                    return@launch
                }
                val replyIndex = chatMessages.size
                chatMessages.add(ChatMessage("正在请求 ${apiClient.activeLabel()} API…", fromUser = false, assets = found))
                val limit = responseBudget
                val reply = apiClient.complete(
                    if (limit > 0) prompt + "\n回复正文请控制在 ${limit} 字以内。" else prompt,
                    history = history,
                    reasoningEffort = reasoningEffort,
                    webSearchEnabled = webSearchEnabled,
                )
                val answer = if (limit > 0 && reply.codePointCount(0, reply.length) > limit)
                    reply.substring(0, reply.offsetByCodePoints(0, limit)) else reply
                chatMessages[replyIndex] = ChatMessage(answer, fromUser = false, assets = found)
            } catch (e: kotlinx.coroutines.CancellationException) {
                val pendingIndex = chatMessages.indexOfLast { !it.fromUser && it.text.startsWith("正在请求 ") && it.text.endsWith(" API…") }
                if (pendingIndex >= 0) chatMessages[pendingIndex] = ChatMessage("已停止本轮请求", fromUser = false)
                throw e
            } catch (e: Exception) {
                val failure = ChatMessage("${apiClient.activeLabel()} API 请求失败：${e.message ?: "请求失败"}", fromUser = false)
                val pending = chatMessages.indexOfLast { !it.fromUser && it.text.startsWith("正在请求 ") && it.text.endsWith(" API…") }
                if (pending >= 0) chatMessages[pending] = failure else chatMessages.add(failure)
            }
            finally { sending = false; activeSendJob = null }
        }
    }
    fun changeTrash(ids: List<Long>, moveToTrash: Boolean) {
        if (ids.isEmpty()) return
        scope.launch {
            try {
                val sender = repository.mediaTrashIntentSender(ids, moveToTrash)
                if (sender != null) {
                    pendingTrashIds = ids
                    pendingTrashMode = moveToTrash
                    trashConsent.launch(androidx.activity.result.IntentSenderRequest.Builder(sender).build())
                } else {
                    if (moveToTrash) repository.moveToTrash(ids) else repository.restoreFromTrash(ids)
                    selectedIds = emptySet()
                    status = if (moveToTrash) "已移入回收站，保留 30 天" else "已恢复到资源库"
                }
            } catch (e: Exception) { status = e.message ?: "回收站操作失败" }
        }
    }
    fun navigateTo(destination: String) {
        if (destination == page) return
        pageBackStack = pageBackStack + page
        page = destination
    }
    fun goBack() {
        selectedIds = emptySet()
        if (page == "semantic" && returnToModelPicker) {
            returnToModelPicker = false
            page = "chat"
            pageBackStack = pageBackStack.dropLast(1)
            showModelPicker = true
            return
        }
        if (pageBackStack.isNotEmpty()) {
            page = pageBackStack.last()
            pageBackStack = pageBackStack.dropLast(1)
            return
        }
        page = when (page) {
            "folder" -> "browse"
            "browse", "trash" -> "library"
            "search" -> searchReturnPage
            "library" -> "chat"
            else -> "chat"
        }
    }
    androidx.activity.compose.BackHandler(enabled = page != "chat" || selectedIds.isNotEmpty()) {
        if (selectedIds.isNotEmpty()) selectedIds = emptySet() else goBack()
    }

    if (showChatDrawer) {
        Dialog(
            onDismissRequest = { showChatDrawer = false },
            properties = DialogProperties(usePlatformDefaultWidth = false),
        ) {
            Row(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.36f))) {
                Surface(
                    modifier = Modifier.fillMaxHeight().fillMaxWidth(0.86f).widthIn(max = 380.dp),
                    color = MaterialTheme.colorScheme.surface,
                    shape = RoundedCornerShape(topEnd = 22.dp, bottomEnd = 22.dp),
                    tonalElevation = 8.dp,
                ) {
                    Column(Modifier.fillMaxSize().padding(horizontal = 14.dp, vertical = 12.dp)) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text("聊天记录", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                                Text("${sessions.size} 个独立对话", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            IconButton(onClick = { showChatDrawer = false }) { Text("×", style = MaterialTheme.typography.headlineSmall) }
                        }
                        Button(
                            onClick = ::startNewChat,
                            enabled = !sending,
                            modifier = Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 10.dp),
                        ) {
                            Icon(Icons.Default.Add, null)
                            Spacer(Modifier.width(8.dp))
                            Text("开启新对话")
                        }
                        HorizontalDivider()
                        if (sessions.isEmpty()) {
                            Text("还没有聊天记录", modifier = Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                        } else {
                            LazyColumn(
                                modifier = Modifier.fillMaxSize(),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                                contentPadding = PaddingValues(vertical = 10.dp),
                            ) {
                                items(sessions.sortedByDescending { it.updatedAt }, key = { it.id }) { session ->
                                    Card(
                                        modifier = Modifier.fillMaxWidth(),
                                        colors = CardDefaults.cardColors(
                                            containerColor = if (session.id == activeSession.id) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                                        ),
                                    ) {
                                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                            Column(
                                                Modifier.weight(1f).clickable(enabled = !sending) { selectChatSession(session) }.padding(horizontal = 12.dp, vertical = 11.dp),
                                            ) {
                                                Text(session.title, maxLines = 2, style = MaterialTheme.typography.bodyLarge, fontWeight = if (session.id == activeSession.id) FontWeight.SemiBold else FontWeight.Normal)
                                                Text(
                                                    if (session.messages.isEmpty()) "空白对话" else DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(session.updatedAt)),
                                                    maxLines = 1,
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                )
                                            }
                                            IconButton(enabled = !sending, onClick = { pendingDeleteSession = session }) {
                                                Icon(Icons.Default.Delete, "删除聊天")
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                Spacer(Modifier.weight(1f).fillMaxHeight().clickable { showChatDrawer = false })
            }
        }
    }
    pendingDeleteSession?.let { session ->
        AlertDialog(
            onDismissRequest = { pendingDeleteSession = null },
            title = { Text("删除聊天？") },
            text = { Text("将永久删除“${session.title}”及其中保存的聊天记录。此操作无法撤销。") },
            confirmButton = { TextButton(onClick = { deleteChatSession(session) }) { Text("删除", color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton(onClick = { pendingDeleteSession = null }) { Text("取消") } },
        )
    }
    descriptionAsset?.let { asset ->
        AlertDialog(
            onDismissRequest = { descriptionAsset = null },
            title = { Text("图片索引描述") },
            text = {
                Column(Modifier.heightIn(max = 380.dp).verticalScroll(rememberScrollState())) {
                    Text(asset.userLabel ?: asset.displayName, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(10.dp))
                    Text("画面描述", fontWeight = FontWeight.Medium)
                    Text(asset.visualDescription.ifBlank { "尚未建立画面描述索引。" })
                    if (asset.imageDescription.isNotBlank()) {
                        Spacer(Modifier.height(10.dp))
                        Text("图片文字（OCR）", fontWeight = FontWeight.Medium)
                        Text(asset.imageDescription)
                    }
                }
            },
            confirmButton = { TextButton(onClick = { descriptionAsset = null }) { Text("关闭") } },
        )
    }

    Scaffold(containerColor = MaterialTheme.colorScheme.background, snackbarHost = { SnackbarHost(snackbarHostState) }) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).padding(horizontal = 18.dp)) {
            if (page == "chat") {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                ChatIconHint("查看聊天记录或新建对话") {
                    IconButton(onClick = { showChatDrawer = true }) { Icon(Icons.Default.Menu, "聊天记录与新对话") }
                }
                TextButton(onClick = { showModelPicker = true }, modifier = Modifier.weight(1f)) {
                    Text("${apiClient.activeChannel()?.model ?: "选择模型"} ▾", maxLines = 1)
                }
                ChatIconHint("用底部输入框搜索聊天记录") {
                    IconToggleButton(checked = searchHistoryInChat, onCheckedChange = { searchHistoryInChat = it }) {
                        Icon(Icons.Default.Search, "搜索聊天记录", tint = if (searchHistoryInChat) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                ChatIconHint("打开资源库") {
                    IconButton(onClick = { navigateTo("library") }) { Icon(Icons.Default.FolderOpen, "打开资源库") }
                }
                ChatIconHint("开启或关闭悬浮采集") {
                    IconButton(onClick = {
                        val service = Intent(context, com.example.personalassistant.capture.FloatingAssistantService::class.java)
                        if (captureEnabled) {
                            context.stopService(service)
                            captureEnabled = false
                        } else if (!android.provider.Settings.canDrawOverlays(context)) {
                            context.startActivity(Intent(android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}")))
                        } else {
                            context.startService(service)
                            captureEnabled = true
                        }
                    }) { Icon(Icons.Default.Screenshot, if (captureEnabled) "关闭悬浮采集" else "开启悬浮采集", tint = if (captureEnabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant) }
                }
                ChatIconHint("控制 API 回答前是否自动查本地资料") {
                    IconButton(onClick = { useLocalResourceSearch = !useLocalResourceSearch }) {
                        Icon(Icons.Default.FolderSpecial, if (useLocalResourceSearch) "自动查本地已开启" else "开启自动查本地", tint = if (useLocalResourceSearch) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                val searchChannel = apiClient.activeChannel()
                if (apiClient.supportsDeepSeekWebTools(searchChannel)) {
                    ChatIconHint("长按查看说明：允许 DeepSeek 联网搜索网页；再次点击关闭") {
                        IconToggleButton(checked = webSearchEnabled, onCheckedChange = { webSearchEnabled = it }) {
                            Icon(Icons.Default.TravelExplore, if (webSearchEnabled) "联网搜索已开启" else "开启联网搜索", tint = if (webSearchEnabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
            Card(shape = RoundedCornerShape(22.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface), modifier = Modifier.fillMaxWidth().weight(1f)) {
                Column(Modifier.fillMaxSize().padding(horizontal = 10.dp, vertical = 8.dp)) {
                    if (searchHistoryInChat) {
                        val hits = searchChatHistory(chatMessages, query.trim())
                        if (query.isBlank() || hits.isEmpty()) {
                            Text(if (query.isBlank()) "在底部输入关键词搜索聊天记录" else "没有找到匹配的聊天记录")
                        } else {
                            LazyColumn(Modifier.weight(1f)) {
                                items(hits) { index ->
                                    val message = chatMessages[index]
                                    ListItem(
                                        headlineContent = { Text(if (message.fromUser) "你" else "助手") },
                                        supportingContent = { Text(message.text, maxLines = 4) },
                                        modifier = Modifier.clickable {
                                            searchHistoryInChat = false
                                            query = ""
                                            pendingChatJump = index
                                        },
                                    )
                                }
                            }
                        }
                    } else if (chatMessages.isEmpty()) {
                        Column(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.Center) {
                            Text("你好，有什么可以帮你？", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                            Text("可按文件名或备注查找本地资源。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                        }
                    } else {
                        LazyColumn(state = chatListState, modifier = Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp), contentPadding = PaddingValues(vertical = 4.dp)) {
                            items(chatMessages) { message ->
                                Card(
                                    colors = CardDefaults.cardColors(
                                        containerColor = if (message.fromUser) Color(0xFFB6E79A) else Color.White,
                                        contentColor = Color(0xFF171A17),
                                    ),
                                    border = androidx.compose.foundation.BorderStroke(1.dp, if (message.fromUser) Color(0xFFA5D68B) else Color(0xFFE4E7E4)),
                                    shape = RoundedCornerShape(12.dp),
                                ) {
                                    Column(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 5.dp)) {
                                        Text(message.text, style = MaterialTheme.typography.bodySmall)
                                        message.assets.forEach { asset ->
                                            SearchResultRow(asset) { showAssetPreview(asset, message.assets, "本轮匹配") }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                leadingIcon = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        ChatIconHint("导入文件") {
                            IconButton(onClick = { pickDocument() }) { Icon(Icons.Default.AttachFile, "导入文件") }
                        }
                        ChatIconHint("语音输入") {
                            IconButton(onClick = { startVoiceInput { query = (query + " " + it).trim() } }) { Icon(Icons.Default.Mic, "语音输入") }
                        }
                    }
                },
                trailingIcon = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        ChatIconHint("展开输入") {
                            IconButton(onClick = { composerExpanded = true }) { Icon(Icons.Default.Fullscreen, "展开输入") }
                        }
                        ChatIconHint(if (sending) "停止生成" else "发送") {
                            IconButton(enabled = !searchHistoryInChat || sending, onClick = { if (sending) stopResponse() else sendMessage() }) {
                                Icon(if (sending) Icons.Default.StopCircle else Icons.AutoMirrored.Filled.Send, if (sending) "停止生成" else "发送")
                            }
                        }
                    }
                },
                placeholder = {
                    Text(when {
                        searchHistoryInChat -> "搜索聊天记录"
                        else -> "输入消息，或描述要找的资料"
                    }, maxLines = 1)
                },
                shape = RoundedCornerShape(18.dp),
                textStyle = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp),
                minLines = 1,
                maxLines = 2,
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(imeAction = androidx.compose.ui.text.input.ImeAction.Send),
                keyboardActions = androidx.compose.foundation.text.KeyboardActions(onSend = { if (sending) stopResponse() else sendMessage() }),
            )
            } else {
            Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = ::goBack) { Text("‹", style = MaterialTheme.typography.headlineMedium, modifier = Modifier.semantics { contentDescription = "返回" }) }
                Column(Modifier.weight(1f)) {
                    Text(when (page) { "trash" -> "回收站"; "search" -> "搜索文件"; "browse" -> selected?.label() ?: "全部资源"; "folder" -> folderLabel(openedFolder); else -> "资源库" }, style = MaterialTheme.typography.titleLarge)
                    if (page != "library" && page != "search") Text(if (showTrash) "${trashCount} 项 · 保留 30 天" else "${visibleFiles.size} 项", style = MaterialTheme.typography.bodySmall)
                }
            }
            if (page == "browse" || page == "folder" || showTrash) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Box {
                    TextButton(onClick = { sorting = true }) { Text("排序 · ${sort.label}") }
                    DropdownMenu(expanded = sorting, onDismissRequest = { sorting = false }) {
                        BrowseSort.entries.forEach { option ->
                            DropdownMenuItem(text = { Text(option.label) }, onClick = { sort = option; sorting = false })
                        }
                    }
                }
            }
                    Box {
                        TextButton(onClick = { densityMenu = true }) { Text("大小：${densityNames[densityLevel]}") }
                        DropdownMenu(expanded = densityMenu, onDismissRequest = { densityMenu = false }) {
                            densityNames.forEachIndexed { index, name ->
                                DropdownMenuItem(text = { Text(name) }, onClick = {
                                    densityLevel = index
                                    gridColumns = 5 - index
                                    densityMenu = false
                                })
                            }
                        }
                    }
                }
            if (page == "search") {
                val searchAssets by remember(searchCategory) { repository.observe(searchCategory) }.collectAsState(initial = emptyList())
                val results = remember(searchAssets, fileQuery) {
                    val term = fileQuery.trim()
                    if (term.isEmpty()) emptyList() else searchAssets.filter {
                        it.displayName.contains(term, ignoreCase = true) || it.userLabel?.contains(term, ignoreCase = true) == true
                    }
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = fileQuery, onValueChange = { fileQuery = it },
                        modifier = Modifier.weight(1f), singleLine = true,
                        label = { Text(if (searchHistory) "搜索聊天关键词" else "文件名") }
                    )
                    Box {
                        TextButton(onClick = { searchScopeMenu = true }) {
                            Text(if (searchHistory) "聊天记录" else searchCategory?.label() ?: "全范围", maxLines = 1)
                        }
                        DropdownMenu(expanded = searchScopeMenu, onDismissRequest = { searchScopeMenu = false }) {
                            DropdownMenuItem(text = { Text("聊天记录") }, onClick = { searchHistory = true; searchScopeMenu = false })
                            DropdownMenuItem(text = { Text("资源库 · 全范围") }, onClick = { searchHistory = false; searchCategory = null; searchScopeMenu = false })
                            categories.filterNotNull().forEach { category ->
                                DropdownMenuItem(text = { Text("资源库 · ${category.label()}") }, onClick = {
                                    searchHistory = false
                                    searchCategory = category
                                    searchScopeMenu = false
                                })
                            }
                        }
                    }
                }
                val historyHits = remember(chatMessages, fileQuery, searchHistory) {
                    if (searchHistory) searchChatHistory(chatMessages, fileQuery) else emptyList()
                }
                if (fileQuery.isBlank()) {
                    Text(if (searchHistory) "输入关键词搜索本机保存的聊天记录" else "输入完整或部分文件名", modifier = Modifier.padding(vertical = 12.dp))
                } else if (if (searchHistory) historyHits.isEmpty() else results.isEmpty()) {
                    Text("没有找到匹配内容", modifier = Modifier.padding(vertical = 12.dp))
                } else if (searchHistory) {
                    LazyColumn(modifier = Modifier.weight(1f), contentPadding = PaddingValues(vertical = 8.dp)) {
                        items(historyHits) { index ->
                            val message = chatMessages[index]
                            ListItem(
                                headlineContent = { Text(if (message.fromUser) "你" else "助手", maxLines = 1) },
                                supportingContent = { Text(message.text, maxLines = 4) },
                                modifier = Modifier.clickable {
                                    pendingChatJump = index
                                    pageBackStack = emptyList()
                                    page = "chat"
                                }
                            )
                        }
                    }
                } else {
                    LazyColumn(modifier = Modifier.weight(1f), contentPadding = PaddingValues(vertical = 8.dp)) {
                        items(results, key = { it.id }) { file ->
                            SearchResultRow(file) { showAssetPreview(file, results, "搜索结果") }
                        }
                    }
                }
            } else if (page == "semantic") {
                // ---------- Semantic search page (on-device meaning-based retrieval) ----------
                Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = ::goBack) { Icon(Icons.Default.ArrowBack, "返回") }
                    Text("资源库索引", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                    if (semanticIndexed > 0) Text("已建索引 $semanticIndexed 条", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    AssetCategory.values().filter { it != AssetCategory.OTHER }.forEach { category ->
                        FilterChip(selected = indexCategory == category.name, onClick = { indexCategory = category.name }, label = { Text(category.label()) })
                    }
                }
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("选择索引", "已索引", "未索引").forEachIndexed { index, title ->
                        FilterChip(selected = indexSection == index, onClick = { indexSection = index }, label = { Text(title) })
                    }
                }
                val categoryIndexAssets = remember(indexAssets, indexCategory) { indexAssets.filter { it.category == indexCategory } }
                fun assetContentIndexed(asset: Asset): Boolean = when (asset.category) {
                    AssetCategory.IMAGE.name -> (asset.visualDescription.isNotBlank() && asset.visualIndexedAt != null && asset.visualIndexedAt >= asset.modifiedAt) || (asset.imageDescription.isNotBlank() && asset.lastIndexedAt != null && asset.lastIndexedAt >= asset.modifiedAt)
                    AssetCategory.TEXT.name, AssetCategory.WORD.name, AssetCategory.EXCEL.name, AssetCategory.PPT.name, AssetCategory.PDF.name -> asset.searchableText.isNotBlank() && asset.lastIndexedAt != null && asset.lastIndexedAt >= asset.modifiedAt
                    else -> false
                }
                if (indexSection == 0) {
                Card(Modifier.fillMaxWidth().padding(top = 4.dp)) {
                    Column(Modifier.padding(12.dp)) {
                        Text("${categoryLabel(indexCategory)} · ${categoryIndexAssets.size} 项", fontWeight = FontWeight.SemiBold)
                        when (indexCategory) {
                            AssetCategory.IMAGE.name -> Text("先按文件夹或名称筛选，再勾选要识别的图片；按文件名正序处理。描述保存在本机，可逐张查看。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            AssetCategory.VIDEO.name, AssetCategory.AUDIO.name -> Text("该类型的内容转写索引流程尚未接入；现有资源库浏览和文件名搜索照常保留。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            else -> Text("从当前类别选择要建立索引的内容；文本/文档索引由本机向量模型处理。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
                } else {
                    val indexedRows = remember(categoryIndexAssets, indexSection) {
                        categoryIndexAssets.filter { assetContentIndexed(it) == (indexSection == 1) }
                            .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.displayName })
                    }
                    Text("${categoryLabel(indexCategory)} · ${indexedRows.size} 项", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 4.dp))
                    if (indexCategory == AssetCategory.VIDEO.name || indexCategory == AssetCategory.AUDIO.name) {
                        Text("视频和音频内容识别流程尚未接入；这里不会把仅有文件名的条目误标为内容已索引。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (indexedRows.isEmpty()) {
                        Text(if (indexSection == 1) "该类别还没有已完成的内容索引。" else "该类别没有待建内容索引的项目。", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(vertical = 16.dp))
                    } else LazyColumn(Modifier.weight(1f).fillMaxWidth().padding(top = 6.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(indexedRows, key = { it.id }) { asset ->
                            SearchResultRow(asset) { showAssetPreview(asset, indexedRows, "${categoryLabel(indexCategory)}索引") }
                        }
                    }
                }
                if (indexSection == 0) {
                if (indexCategory == AssetCategory.IMAGE.name) {
                Card(Modifier.fillMaxWidth().padding(top = 8.dp)) {
                    Column(Modifier.padding(12.dp)) {
                        Text("图片画面索引 · 试验田", fontWeight = FontWeight.SemiBold)
                        Text(
                            "只处理你勾选的图片，按文件名正序；画面会发送给 InferWay Qwen 35B 生成描述，描述保存在本机供搜索。不会自动扫完整图库。已完成 $visualIndexed 张，待处理 $visualPending 张。",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 4.dp)
                        )
                        if (!apiClient.hasInferWayQwen35BChannel()) {
                            Text("请先在 API 渠道中配置 InferWay Qwen 35B 和密钥；图片识别不会改用其他模型。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 4.dp))
                        }
                        if (visualStatus.isNotBlank()) Text(visualStatus, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 6.dp))
                        Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                            Button(onClick = { pilotQuery = ""; pilotFolder = "A1鸡肋"; pilotOffset = 0; pilotRows = emptyList(); selectedPilotIds = emptySet(); pilotPickerOpen = true }, enabled = !visualRunning && apiClient.hasInferWayQwen35BChannel()) {
                                Text("选择图片索引范围")
                            }
                            Spacer(Modifier.width(8.dp))
                            OutlinedButton(onClick = { indexedVisualRows = emptyList(); indexedVisualOffset = 0; visualIndexDialogOpen = true }, enabled = visualIndexed > 0) {
                                Text("查看识别内容（$visualIndexed）")
                            }
                            if (visualRunning) TextButton(onClick = { VisionImageIndexWorker.cancel(context); visualStatus = "已暂停试验田识别" }) { Text("暂停") }
                        }
                    }
                }
                if (pilotPickerOpen) AlertDialog(
                    onDismissRequest = { pilotPickerOpen = false },
                    title = { Text("选择图片试验田") },
                    text = {
                        Column {
                            Text("图片只会在你点“开始识别”后发给 Qwen 35B。默认筛选 A1鸡肋 文件夹；可修改筛选。按文件名正序显示，最多选 100 张，后台每批处理 8 张。", style = MaterialTheme.typography.bodySmall)
                            OutlinedTextField(value = pilotFolder, onValueChange = { pilotFolder = it; pilotOffset = 0; pilotRows = emptyList(); selectedPilotIds = emptySet() }, singleLine = true, label = { Text("按文件夹筛选") }, modifier = Modifier.fillMaxWidth().padding(top = 6.dp))
                            OutlinedTextField(value = pilotQuery, onValueChange = { pilotQuery = it; pilotOffset = 0; pilotRows = emptyList() }, singleLine = true, label = { Text("按文件名筛选") }, modifier = Modifier.fillMaxWidth().padding(top = 6.dp))
                            TextButton(onClick = {
                                val visibleIds = pilotRows.map { it.id }.toSet()
                                selectedPilotIds = if (visibleIds.isNotEmpty() && visibleIds.all { it in selectedPilotIds }) selectedPilotIds - visibleIds else (selectedPilotIds + visibleIds).take(VisionImageIndexWorker.MAX_SELECTED_IMAGES).toSet()
                            }, enabled = pilotRows.isNotEmpty()) { Text("全选当前列表（${pilotRows.size}）") }
                            LazyColumn(Modifier.heightIn(max = 360.dp).fillMaxWidth()) {
                                items(pilotRows, key = { it.id }) { asset ->
                                    Row(Modifier.fillMaxWidth().clickable { selectedPilotIds = if (asset.id in selectedPilotIds) selectedPilotIds - asset.id else selectedPilotIds + asset.id }.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                                        Checkbox(checked = asset.id in selectedPilotIds, onCheckedChange = { checked ->
                                            selectedPilotIds = if (checked && selectedPilotIds.size < VisionImageIndexWorker.MAX_SELECTED_IMAGES) selectedPilotIds + asset.id
                                                else if (!checked) selectedPilotIds - asset.id else selectedPilotIds
                                        })
                                        Column(Modifier.weight(1f)) {
                                            Text(asset.userLabel ?: asset.displayName, maxLines = 1, fontWeight = FontWeight.Medium)
                                            Text("${formatSize(asset.sizeBytes)} · ${asset.sourceFolder ?: "来源位置未知"}", maxLines = 1, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        }
                                    }
                                }
                                item {
                                    TextButton(onClick = { pilotOffset += 80 }) { Text("加载更多图片") }
                                }
                            }
                        }
                    },
                    confirmButton = { TextButton(onClick = {
                        val ids = selectedPilotIds.toList()
                        if (ids.isNotEmpty()) {
                            VisionImageIndexWorker.enqueue(context, ids)
                            visualStatus = "正在识别你选定的 ${ids.size} 张试验图片…"
                            pilotPickerOpen = false
                        }
                    }, enabled = selectedPilotIds.isNotEmpty() && selectedPilotIds.size <= VisionImageIndexWorker.MAX_SELECTED_IMAGES) { Text("开始识别（${selectedPilotIds.size} 张）") } },
                    dismissButton = { TextButton(onClick = { pilotPickerOpen = false }) { Text("取消") } }
                )
                if (visualIndexDialogOpen) AlertDialog(
                    onDismissRequest = { visualIndexDialogOpen = false },
                    title = { Text("图片画面识别内容") },
                    text = {
                        Column {
                            Text("按文件名正序；这里展示模型实际写入本机索引的描述。", style = MaterialTheme.typography.bodySmall)
                            LazyColumn(Modifier.heightIn(max = 460.dp).fillMaxWidth()) {
                                items(indexedVisualRows, key = { it.id }) { asset ->
                                    Column(Modifier.fillMaxWidth().clickable { showAssetPreview(asset, listOf(asset), "图片画面索引") }.padding(vertical = 8.dp)) {
                                        Text(asset.userLabel ?: asset.displayName, fontWeight = FontWeight.SemiBold, maxLines = 1)
                                        Text(asset.visualDescription.ifBlank { "（没有画面描述）" }, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        if (asset.imageDescription.isNotBlank()) Text("图片文字（OCR）：${asset.imageDescription.take(500)}", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 3.dp))
                                    }
                                    HorizontalDivider()
                                }
                                item { TextButton(onClick = { indexedVisualOffset += 50 }) { Text("加载更多") } }
                            }
                        }
                    },
                    confirmButton = { TextButton(onClick = { visualIndexDialogOpen = false }) { Text("完成") } }
                )
                }
                if (indexCategory != AssetCategory.VIDEO.name && indexCategory != AssetCategory.AUDIO.name) {
                if (!embeddingInstalled) {
                    if (indexCategory == AssetCategory.IMAGE.name) Card(Modifier.fillMaxWidth().padding(top = 8.dp)) {
                        Column(Modifier.padding(14.dp)) {
                            Text("还没有安装本地向量模型", fontWeight = FontWeight.SemiBold)
                            Text("安装后，聊天时输入模糊印象（即使和原文没有一个字相同）也能按意思找到相关文本。模型完全在平板上运行，不联网。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
                            Spacer(Modifier.height(8.dp))
                            Button(onClick = {
                                embeddingPickerLauncher = { uri ->
                                    if (uri != null) scope.launch {
                                        embeddingInstalling = true
                                        embeddingStatus = "正在导入模型（约 620MB，可能需要几分钟）…"
                                        try {
                                            val bytes = EmbeddingModelInstaller.installFromZip(context, uri)
                                            if (bytes > 0) {
                                                embeddingInstalled = true
                                                embeddingStatus = "模型已安装（${bytes / 1024 / 1024} MB），正在后台建立语义索引…"
                                                SemanticIndexWorker.enqueue(context)
                                                semanticWorking = true
                                                semanticProgress = "正在建立语义索引…"
                                                val indexed = runCatching { semanticSearch.indexPending(50) }.getOrDefault(0)
                                                semanticIndexed = semanticSearch.indexedCount()
                                                semanticProgress = "已索引 $semanticIndexed 条资源（本次新增 $indexed 条）；后台会继续处理剩余文本。"
                                                semanticWorking = false
                                            } else {
                                                embeddingStatus = "导入失败：请选择包含 model.onnx（或 model_quantized.onnx）和 tokenizer.json 的 zip 压缩包。"
                                            }
                                        } finally { embeddingInstalling = false }
                                    }
                                }
                                embeddingPicker.launch(arrayOf("application/zip", "application/octet-stream", "*/*"))
                            }, enabled = !embeddingInstalling) { Text(if (embeddingInstalling) "正在导入…" else "选择模型压缩包 (zip)") }
                            if (embeddingStatus.isNotBlank()) Text(embeddingStatus, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 6.dp))
                        }
                    }
                } else {
                    if (semanticProgress.isNotBlank()) Text(semanticProgress, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
                    Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        OutlinedButton(onClick = {
                            if (semanticWorking) return@OutlinedButton
                            scope.launch {
                                semanticWorking = true
                                semanticProgress = "正在建立语义索引（文本分块 + 向量化）…"
                                try {
                                    val n = runCatching { semanticSearch.indexPending(400) }.getOrDefault(0)
                                    runCatching { semanticSearch.pruneStale() }
                                    semanticIndexed = semanticSearch.indexedCount()
                                    semanticProgress = "本次新索引 $n 条，当前共 $semanticIndexed 条资源可语义搜索"
                                } finally { semanticWorking = false }
                            }
                        }, enabled = !semanticWorking) { Text(if (semanticWorking) "处理中…" else "更新语义索引") }
                        Spacer(Modifier.width(8.dp))
                        OutlinedButton(onClick = { SemanticIndexWorker.enqueue(context) }, enabled = !semanticWorking) { Text("后台建索引") }
                        Spacer(Modifier.width(8.dp))
                        TextButton(onClick = ::goBack) { Text("返回") }
                    }
                    // ---- On-device image OCR: read text out of screenshots so images become searchable ----
                    if (indexCategory == AssetCategory.IMAGE.name) Card(Modifier.fillMaxWidth().padding(top = 8.dp)) {
                        Column(Modifier.padding(12.dp)) {
                            Text("图片也能按意思搜", fontWeight = FontWeight.SemiBold)
                            Text(
                                "让平板自己把截图里的文字读出来（离线、不上传）。已识别 $ocrDone 张，待处理 $ocrPending 张。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(top = 4.dp)
                            )
                            Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                                Button(onClick = {
                                    ImageOcrWorker.enqueue(context)
                                    ocrRunning = true
                                    semanticProgress = "已在后台开始识别图片文字，可离开页面；完成后会自动建语义索引。"
                                }, enabled = !ocrRunning) { Text(if (ocrRunning) "识别中…" else if (ocrPending > 0) "识别图片文字（$ocrPending 张）" else "重新识别图片") }
                                Spacer(Modifier.width(8.dp))
                                TextButton(onClick = { ImageOcrWorker.cancel(context); ocrRunning = false; semanticProgress = "已暂停图片识别" }) { Text("暂停") }
                            }
                        }
                    }
                    LazyColumn(Modifier.weight(1f).fillMaxWidth().padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(semanticResults) { hit ->
                            Card(Modifier.fillMaxWidth().clickable { showAssetPreview(hit.asset, semanticResults.map { it.asset }, "语义搜索结果") }) {
                                Column(Modifier.padding(12.dp)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Icon(categoryIcon(hit.asset.category), null, tint = MaterialTheme.colorScheme.primary)
                                        Spacer(Modifier.width(8.dp))
                                        Text(hit.asset.userLabel ?: hit.asset.displayName, fontWeight = FontWeight.Medium, maxLines = 1, modifier = Modifier.weight(1f))
                                        Text("%.0f%%".format(hit.score * 100), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                                    }
                                    Text(hit.chunkText, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 4, modifier = Modifier.padding(top = 6.dp))
                                }
                            }
                        }
                    }
                }
                }
                }
            } else if (page == "library") {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { pickDocument() }) { Icon(Icons.Default.AttachFile, "导入文件") }
                    IconButton(onClick = { fileQuery = ""; searchHistory = false; searchCategory = null; searchReturnPage = "library"; navigateTo("search") }) { Icon(Icons.Default.Search, "搜索资源库") }
                    IconButton(onClick = { navigateTo("trash") }) { Icon(Icons.Default.Delete, "回收站") }
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = { scan() }, enabled = !scanning) {
                        Text(if (scanning) "正在扫描…" else "扫描媒体")
                    }
                }
                TextButton(onClick = { requestSharedScan() }, enabled = !scanning) { Text("扫描共享存储文档") }
                LazyColumn(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(bottom = 12.dp)
                ) {
                    item {
                        Card(onClick = { context.startActivity(Intent(context, PackageDirectoryActivity::class.java)) }, modifier = Modifier.fillMaxWidth()) {
                            Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Default.FolderOpen, null)
                                Text("打包库", modifier = Modifier.weight(1f).padding(horizontal = 12.dp))
                                Text("›")
                            }
                        }
                    }
                    items(categories) { category ->
                        Card(onClick = { selected = category; navigateTo("browse") }, modifier = Modifier.fillMaxWidth()) {
                            Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                                Icon(category?.let { categoryIcon(it.name) } ?: Icons.Default.FolderOpen, null)
                                Text(category?.label() ?: "全部资源", modifier = Modifier.weight(1f).padding(horizontal = 12.dp))
                                Text("›")
                            }
                        }
                    }
                }
            } else {
            if (page == "browse" && folders.isNotEmpty()) {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(if (listView) 1 else 5 - densityLevel),
                    modifier = Modifier.weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(bottom = 12.dp)
                ) {
                    items(folders) { (folder, files) ->
                        Card(onClick = { openedFolder = folder; navigateTo("folder") }, modifier = Modifier.fillMaxWidth()) {
                            Column(Modifier.padding((4 + densityLevel * 2).dp), verticalArrangement = Arrangement.spacedBy(densityLevel.dp)) {
                                Icon(Icons.Default.FolderOpen, null, modifier = Modifier.size((14 + densityLevel * 3).dp))
                                Text(folderLabel(folder).substringAfterLast('/'), maxLines = if (compact) 1 else 2, style = if (compact) MaterialTheme.typography.bodySmall else MaterialTheme.typography.bodyMedium)
                                if (folder?.contains('/') == true) {
                                    Text(folder.substringBeforeLast('/'), style = MaterialTheme.typography.bodySmall, maxLines = 2)
                                }
                                Text("${files.size} 项", style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
                TextButton(onClick = { listView = !listView }) { Text(if (listView) "切换方格" else "切换列表") }
            } else {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { listView = !listView }) { Text(if (listView) "切换方格" else "切换列表") }
                if (!listView) Text("卡片大小", style = MaterialTheme.typography.labelMedium, modifier = Modifier.weight(1f))
                if (!listView) TextButton(onClick = { gridColumns = (gridColumns - 1).coerceAtLeast(1) }, enabled = gridColumns > 1) { Text("−") }
                if (!listView) Text("$gridColumns 列", style = MaterialTheme.typography.labelMedium)
                if (!listView) TextButton(onClick = { gridColumns = (gridColumns + 1).coerceAtMost(5) }, enabled = gridColumns < 5) { Text("+") }
            }
            val fileGridState = rememberLazyGridState()
            fun selectAlong(start: Offset, end: Offset, anchorRow: Int?, selecting: Boolean): Int? {
                val layout = fileGridState.layoutInfo
                val steps = (start.minus(end).getDistance() / 8f).toInt().coerceIn(1, 512)
                val found = mutableSetOf<Long>()
                var firstRow = anchorRow
                for (step in 0..steps) {
                    val point = start + (end - start) * (step.toFloat() / steps)
                    val item = layout.visibleItemsInfo.firstOrNull {
                        point.x >= it.offset.x && point.x < it.offset.x + it.size.width &&
                            point.y >= it.offset.y && point.y < it.offset.y + it.size.height
                    }
                    if (item != null && item.row >= 0) {
                        val origin = firstRow ?: item.row.also { firstRow = it }
                        if (item.row == origin) {
                            (item.key as? Long)?.let(found::add)
                        } else {
                            val columns = if (listView) 1 else gridColumns
                            val startIndex = item.row * columns
                            for (index in startIndex until minOf(startIndex + columns, visibleFiles.size)) {
                                found.add(visibleFiles[index].id)
                            }
                        }
                    }
                }
                if (found.isNotEmpty()) selectedIds = if (selecting) selectedIds + found else selectedIds - found
                return firstRow
            }
            if (visibleFiles.isEmpty()) {
                Column(Modifier.fillMaxWidth().weight(1f), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                    Icon(Icons.Default.Search, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(34.dp)); Spacer(Modifier.height(6.dp))
                    if (page != "library" && page != "search") Text(if (showTrash) "回收站是空的" else "资源库还是空的", fontWeight = FontWeight.SemiBold); Text(if (showTrash) "删除的项目会在这里保留 30 天" else "扫描手机媒体，或手动导入文件", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (!showTrash) { Spacer(Modifier.height(8.dp)); Button(onClick = { scan() }, enabled = !scanning) { Text(if (scanning) "正在扫描…" else "扫描已授权媒体") } }
                }
            } else LazyVerticalGrid(columns = GridCells.Fixed(if (listView) 1 else gridColumns), state = fileGridState,
                modifier = Modifier.weight(1f).pointerInput(fileGridState, visibleFiles, listView, gridColumns) {
                    var anchorRow: Int? = null
                    var selecting = true
                    detectDragGesturesAfterLongPress(
                        onDragStart = { point ->
                            val start = fileGridState.layoutInfo.visibleItemsInfo.firstOrNull {
                                point.x >= it.offset.x && point.x < it.offset.x + it.size.width &&
                                    point.y >= it.offset.y && point.y < it.offset.y + it.size.height
                            }
                            selecting = (start?.key as? Long) !in selectedIds
                            anchorRow = selectAlong(point, point, null, selecting)
                        },
                        onDrag = { change, _ ->
                            anchorRow = selectAlong(change.previousPosition, change.position, anchorRow, selecting)
                            change.consume()
                        }
                    )
                }, horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(bottom = 12.dp)) {
                items(visibleFiles, key = { it.id }) { asset ->
                    val isSelected = asset.id in selectedIds
                    AssetTile(asset, isSelected, showTrash, listView, densityLevel, onClick = {
                        if (selectedIds.isNotEmpty()) selectedIds = if (isSelected) selectedIds - asset.id else selectedIds + asset.id
                        else showAssetPreview(asset, visibleFiles, if (page == "folder") "当前文件夹" else "当前资源列表")
                    }, onLongClick = { selectedIds = if (isSelected) selectedIds - asset.id else selectedIds + asset.id })
                }
            }
            if (selectedIds.isNotEmpty()) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("已选 ${selectedIds.size} 项", style = MaterialTheme.typography.labelMedium, modifier = Modifier.weight(1f))
                val singleSelectedImage = if (selectedIds.size == 1) {
                    visibleFiles.firstOrNull { it.id == selectedIds.single() && it.category == AssetCategory.IMAGE.name }
                } else null
                if (singleSelectedImage != null && !showTrash) {
                    TextButton(onClick = { descriptionAsset = singleSelectedImage }) { Text("查看描述") }
                }
                if (showTrash) TextButton(onClick = { changeTrash(selectedIds.toList(), false) }) { Text("恢复") }
                else {
                    Box {
                        TextButton(onClick = { showCategoryMenu = true }) { Text("批量分类") }
                        DropdownMenu(expanded = showCategoryMenu, onDismissRequest = { showCategoryMenu = false }) {
                            categories.filterNotNull().forEach { category -> DropdownMenuItem(text = { Text(category.label()) }, onClick = { showCategoryMenu = false; scope.launch { repository.updateCategory(selectedIds.toList(), category); selectedIds = emptySet() } }) }
                        }
                    }
                    TextButton(onClick = { chooseMove = true }) { Text("移动") }
                    TextButton(onClick = { confirmBulkRemove = true }) { Text("删除") }
                }
                TextButton(onClick = { selectedIds = emptySet() }) { Text("取消") }
            }
            }
            }
            }
        }
    }
    if (composerExpanded) Dialog(
        onDismissRequest = { composerExpanded = false },
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.fillMaxSize().imePadding().statusBarsPadding().navigationBarsPadding().padding(horizontal = 16.dp, vertical = 10.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("编辑消息", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                        Text("可输入长文本；内容会保留到聊天框", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    TextButton(onClick = { composerExpanded = false }) { Text("收起") }
                }
                Spacer(Modifier.height(10.dp))
                val currentDensity = LocalDensity.current
                Box(Modifier.fillMaxWidth().weight(1f).padding(bottom = 8.dp)) {
                    CompositionLocalProvider(LocalDensity provides androidx.compose.ui.unit.Density(currentDensity.density, fontScale = 1f)) {
                        OutlinedTextField(
                            value = query,
                            onValueChange = { query = it },
                            modifier = Modifier.fillMaxSize(),
                            leadingIcon = {
                                Column {
                                    IconButton(onClick = { pickDocument() }) { Icon(Icons.Default.AttachFile, "导入文件") }
                                    IconButton(onClick = { startVoiceInput { query = (query + " " + it).trim() } }) { Icon(Icons.Default.Mic, "语音输入") }
                                }
                            },
                            trailingIcon = {
                                IconButton(enabled = sending || query.isNotBlank(), onClick = {
                                    if (sending) stopResponse()
                                    else if (query.isNotBlank()) { composerExpanded = false; sendMessage() }
                                }) {
                                    Icon(if (sending) Icons.Default.StopCircle else Icons.AutoMirrored.Filled.Send, if (sending) "停止生成" else "发送")
                                }
                            },
                            placeholder = { Text("在这里完整编辑你的消息…") },
                            shape = RoundedCornerShape(18.dp),
                            textStyle = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp),
                            minLines = 1,
                            maxLines = 40,
                            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(imeAction = androidx.compose.ui.text.input.ImeAction.Send),
                            keyboardActions = androidx.compose.foundation.text.KeyboardActions(onSend = { if (sending) stopResponse() else if (query.isNotBlank()) { composerExpanded = false; sendMessage() } }),
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("${query.length} 字", modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
    if (showApiDialog) Dialog(
        onDismissRequest = { showApiDialog = false },
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        MaterialTheme(colorScheme = androidx.compose.material3.darkColorScheme(
            primary = Color(0xFF9EB7FF), onPrimary = Color(0xFF17213A),
            background = Color(0xFF101522), onBackground = Color(0xFFE8EDF7),
            surface = Color(0xFF192235), onSurface = Color(0xFFE8EDF7),
            surfaceVariant = Color(0xFF263247), onSurfaceVariant = Color(0xFFB8C2D6),
            secondaryContainer = Color(0xFF37445F), onSecondaryContainer = Color(0xFFF0F3FA),
            error = Color(0xFFFFA6A6),
        )) {
            Surface(
                Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Brush.linearGradient(listOf(Color(0xFF0E1420), Color(0xFF202637)))),
                color = Color.Transparent, contentColor = Color(0xFFE8EDF7),
            ) {
                Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(horizontal = 22.dp)) {
                    Row(Modifier.fillMaxWidth().padding(top = 20.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("←", modifier = Modifier.clickable { showApiDialog = false }.padding(end = 18.dp), style = MaterialTheme.typography.headlineMedium)
                        Text("API 渠道", modifier = Modifier.weight(1f), style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                        TextButton(onClick = {
                            val channel = apiClient.activeChannel()
                            if (channel == null) apiStatus = "先添加并选择一个渠道。"
                            else scope.launch {
                                apiStatus = "正在测试 ${channel.name}…"
                                try { apiStatus = "连接成功：${apiClient.complete("只回复：连接成功", 1024).take(80)}" }
                                catch (e: Exception) { apiStatus = e.message ?: "测试连接失败" }
                            }
                        }) { Text("测试连接") }
                    }
                    Text("管理你添加的接口和模型", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Button(
                        onClick = { showChannelEditor = true },
                        modifier = Modifier.fillMaxWidth().padding(top = 16.dp).heightIn(min = 60.dp),
                        shape = RoundedCornerShape(30.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF9EB7FF), contentColor = Color(0xFF17213A)),
                    ) { Icon(Icons.Default.Add, null); Spacer(Modifier.width(8.dp)); Text("添加渠道", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold) }
                    if (apiStatus.isNotBlank()) Text(apiStatus, modifier = Modifier.fillMaxWidth().padding(top = 10.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                    key(channelsVersion) {
                        val active = apiClient.activeChannel()
                        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(top = 18.dp)) {
                            Text("已添加渠道", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                            if (apiClient.channels().isEmpty()) {
                                Surface(Modifier.fillMaxWidth().padding(top = 12.dp), shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surfaceVariant) {
                                    Text("这里还没有渠道。添加后即可在聊天中选择模型。", modifier = Modifier.padding(20.dp), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                            apiClient.channels().forEach { channel ->
                                Surface(
                                    modifier = Modifier.fillMaxWidth().padding(top = 12.dp).clickable {
                                        apiClient.selectChannel(channel.id)
                                        apiStatus = "当前使用：${channel.name} · ${channel.model}"
                                    },
                                    shape = RoundedCornerShape(24.dp),
                                    color = if (active?.id == channel.id) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                                    border = if (active?.id == channel.id) androidx.compose.foundation.BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary) else null,
                                ) {
                                    Row(Modifier.padding(horizontal = 18.dp, vertical = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                                        Column(Modifier.weight(1f)) {
                                            Text(channel.name, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                                            Text("${channel.protocol.label} · ${channel.model}", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        }
                                        if (active?.id == channel.id) Text("使用中", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge)
                                        IconButton(onClick = { apiClient.deleteChannel(channel.id); channelsVersion++; apiStatus = "渠道已删除。" }) { Icon(Icons.Default.Delete, "删除渠道") }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    if (showChannelEditor) Dialog(
        onDismissRequest = { showChannelEditor = false },
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        var channelName by remember { mutableStateOf("") }
        var channelProtocol by remember { mutableStateOf(com.example.personalassistant.inference.ApiProtocol.OPENAI) }
        var channelBaseUrl by remember { mutableStateOf("") }
        var channelKey by remember { mutableStateOf("") }
        var channelModel by remember { mutableStateOf("") }
        var modelOptions by remember { mutableStateOf<List<String>>(emptyList()) }
        var modelMenu by remember { mutableStateOf(false) }
        var channelBusy by remember { mutableStateOf(false) }
        var channelStatus by remember { mutableStateOf("") }
        var savedChannelId by remember { mutableStateOf<String?>(null) }
        var showManualModelDialog by remember { mutableStateOf(false) }
        var manualModelId by remember { mutableStateOf("") }
        MaterialTheme(colorScheme = androidx.compose.material3.darkColorScheme(
            primary = Color(0xFF9EB7FF), onPrimary = Color(0xFF17213A),
            background = Color(0xFF101522), onBackground = Color(0xFFE8EDF7),
            surface = Color(0xFF192235), onSurface = Color(0xFFE8EDF7),
            surfaceVariant = Color(0xFF263247), onSurfaceVariant = Color(0xFFB8C2D6),
            primaryContainer = Color(0xFF6578A5), onPrimaryContainer = Color(0xFFF0F3FA),
            error = Color(0xFFFFA6A6),
        )) {
        Surface(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Brush.linearGradient(listOf(Color(0xFF0E1420), Color(0xFF202637)))), color = Color.Transparent, contentColor = Color(0xFFE8EDF7)) {
            Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("←", modifier = Modifier.clickable { showChannelEditor = false }.padding(end = 18.dp), style = MaterialTheme.typography.headlineMedium)
                    Text("添加渠道", modifier = Modifier.weight(1f), style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                }
                Column(Modifier.weight(1f).fillMaxWidth().imePadding().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 16.dp)) {
                    Surface(
                        modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(28.dp),
                        color = Color(0x332C374A), border = androidx.compose.foundation.BorderStroke(1.dp, Color(0x365F6D82)),
                    ) {
                        Column(Modifier.padding(20.dp)) {
                            Text("基本信息", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
                            OutlinedTextField(channelName, { channelName = it }, modifier = Modifier.fillMaxWidth().padding(top = 14.dp), singleLine = true, label = { Text("名称") }, placeholder = { Text("例如：我的网关") }, shape = RoundedCornerShape(22.dp))
                            Text("兼容协议", modifier = Modifier.padding(top = 18.dp, bottom = 8.dp), style = MaterialTheme.typography.titleMedium)
                            Row(Modifier.fillMaxWidth().background(Color(0xFF252D3D), RoundedCornerShape(30.dp)).padding(4.dp)) {
                                listOf(com.example.personalassistant.inference.ApiProtocol.OPENAI, com.example.personalassistant.inference.ApiProtocol.ANTHROPIC).forEach { protocol ->
                                    Surface(
                                        modifier = Modifier.weight(1f).heightIn(min = 54.dp).clip(RoundedCornerShape(28.dp)).clickable {
                                            channelProtocol = protocol
                                            modelOptions = emptyList()
                                            channelModel = ""
                                        },
                                        shape = RoundedCornerShape(28.dp),
                                        color = if (channelProtocol == protocol) Color(0xFF5B6271) else Color.Transparent,
                                    ) {
                                        Box(contentAlignment = Alignment.Center) { Text(protocol.label, style = MaterialTheme.typography.titleMedium, fontWeight = if (channelProtocol == protocol) FontWeight.SemiBold else FontWeight.Normal) }
                                    }
                                }
                            }
                        }
                    }
                    Spacer(Modifier.height(16.dp))
                    Surface(
                        modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(28.dp),
                        color = Color(0x332C374A), border = androidx.compose.foundation.BorderStroke(1.dp, Color(0x365F6D82)),
                    ) {
                        Column(Modifier.padding(20.dp)) {
                            Text("连接", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
                            OutlinedTextField(channelBaseUrl, { channelBaseUrl = it }, modifier = Modifier.fillMaxWidth().padding(top = 14.dp), singleLine = true, label = { Text("Base URL") }, placeholder = { Text("https://api.example.com/v1") }, supportingText = { Text("请使用服务商提供的 HTTPS 地址") }, shape = RoundedCornerShape(22.dp))
                            OutlinedTextField(channelKey, { channelKey = it }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp), singleLine = true, label = { Text("API Key") }, placeholder = { Text("粘贴密钥") }, visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(), shape = RoundedCornerShape(22.dp))
                            Row(Modifier.fillMaxWidth().padding(top = 16.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text("模型", modifier = Modifier.weight(1f), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                                TextButton(enabled = !channelBusy, onClick = {
                                    channelBusy = true
                                    channelStatus = "正在获取模型列表…"
                                    scope.launch {
                                        try {
                                            modelOptions = apiClient.fetchModels(channelProtocol, channelBaseUrl, channelKey)
                                            channelStatus = if (modelOptions.isEmpty()) "接口已响应，但没有返回模型列表；可手动填写模型 ID。" else "已获取 ${modelOptions.size} 个模型"
                                            if (channelModel.isBlank()) channelModel = modelOptions.firstOrNull().orEmpty()
                                        } catch (e: Exception) { channelStatus = e.message ?: "获取模型失败" }
                                        finally { channelBusy = false }
                                    }
                                }) { Text(if (channelBusy) "获取中…" else "获取模型") }
                            }
                            Box {
                                OutlinedTextField(
                                    value = channelModel,
                                    onValueChange = { channelModel = it },
                                    modifier = Modifier.fillMaxWidth(), singleLine = true,
                                    label = { Text("模型名称") }, placeholder = { Text("选择模型或手动输入 ID") },
                                    trailingIcon = { if (modelOptions.isNotEmpty()) TextButton(onClick = { modelMenu = true }) { Text("选择") } },
                                    shape = RoundedCornerShape(22.dp),
                                )
                                DropdownMenu(expanded = modelMenu, onDismissRequest = { modelMenu = false }, modifier = Modifier.fillMaxWidth(0.9f).heightIn(max = 360.dp)) {
                                    modelOptions.forEach { model -> DropdownMenuItem(text = { Text(model) }, onClick = { channelModel = model; modelMenu = false }) }
                                }
                            }
                            TextButton(onClick = { manualModelId = ""; showManualModelDialog = true }) { Icon(Icons.Default.Add, null); Text("手动添加") }
                        }
                    }
                    if (channelStatus.isNotBlank()) Text(channelStatus, modifier = Modifier.padding(top = 6.dp), color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodySmall)
                    Text("保存后可在模型选择页切换渠道和模型。密钥会使用 Android Keystore 加密保存在本机。", modifier = Modifier.padding(top = 12.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Row(Modifier.fillMaxWidth().padding(top = 20.dp, bottom = 44.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedButton(
                        modifier = Modifier.weight(1f).heightIn(min = 58.dp), enabled = !channelBusy,
                        shape = RoundedCornerShape(30.dp),
                        onClick = {
                            try {
                                val saved = apiClient.saveChannel(channelName, channelProtocol, channelBaseUrl, channelModel, channelKey, savedChannelId)
                                savedChannelId = saved.id
                                channelsVersion++
                                apiClient.selectChannel(saved.id)
                                channelKey = ""
                                channelBusy = true
                                channelStatus = "正在测试连接…"
                                scope.launch {
                                    try {
                                        val response = apiClient.complete("只回复：连接成功", 1024)
                                        channelStatus = "连接成功：${response.take(80)}"
                                    } catch (e: Exception) { channelStatus = e.message ?: "测试连接失败；渠道已保存，可检查地址、密钥或模型。" }
                                    finally { channelBusy = false }
                                }
                            } catch (e: Exception) { channelStatus = e.message ?: "请补全渠道信息" }
                        },
                    ) { Text(if (channelBusy) "测试中…" else "测试连接", style = MaterialTheme.typography.titleMedium) }
                    Button(
                        modifier = Modifier.weight(1f).heightIn(min = 58.dp), enabled = !channelBusy,
                        shape = RoundedCornerShape(30.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF9EB7FF), contentColor = Color(0xFF17213A)),
                        onClick = {
                            try {
                                val saved = apiClient.saveChannel(channelName, channelProtocol, channelBaseUrl, channelModel, channelKey, savedChannelId)
                                savedChannelId = saved.id
                                channelsVersion++
                                channelStatus = "已保存并设为当前渠道。"
                                apiStatus = "当前使用：$channelName · $channelModel"
                                showChannelEditor = false
                            } catch (e: Exception) { channelStatus = e.message ?: "保存失败" }
                        },
                    ) { Text("保存", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold) }
                }
                }
            }
        }
        }
        if (showManualModelDialog) AlertDialog(
            onDismissRequest = { showManualModelDialog = false },
            title = { Text("手动添加模型") },
            text = { OutlinedTextField(manualModelId, { manualModelId = it }, singleLine = true, label = { Text("模型 ID") }) },
            confirmButton = { TextButton(onClick = {
                if (manualModelId.isNotBlank()) {
                    channelModel = manualModelId.trim()
                    modelOptions = (modelOptions + channelModel).distinct()
                }
                showManualModelDialog = false
            }) { Text("添加") } },
            dismissButton = { TextButton(onClick = { showManualModelDialog = false }) { Text("取消") } },
        )
    }
    if (showModelPicker) Dialog(
        onDismissRequest = { showModelPicker = false },
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        var selectedId by remember(channelsVersion) { mutableStateOf(apiClient.activeChannel()?.id ?: apiClient.channels().firstOrNull()?.id.orEmpty()) }
        var availableModels by remember { mutableStateOf<List<String>>(emptyList()) }
        var loadingModels by remember { mutableStateOf(false) }
        var pickerStatus by remember { mutableStateOf("") }
        val configuredChannels = apiClient.channels()
        val chosenChannel = configuredChannels.firstOrNull { it.id == selectedId }
        val reasoningOptions = apiClient.reasoningOptions(chosenChannel)
        LaunchedEffect(chosenChannel?.id) {
            val channel = chosenChannel ?: return@LaunchedEffect
            loadingModels = true
            pickerStatus = "正在从服务商读取模型能力…"
            try {
                availableModels = apiClient.fetchModelCatalog(channel).map { it.id }
                pickerStatus = if (availableModels.isEmpty()) "接口未提供模型能力清单；可刷新重试，未确认的调参会隐藏。" else "模型列表与能力已更新"
            } catch (e: Exception) {
                pickerStatus = "在线能力读取失败；未确认的调参会隐藏。${e.message.orEmpty()}"
            } finally {
                loadingModels = false
            }
        }
        MaterialTheme(colorScheme = androidx.compose.material3.darkColorScheme(
            primary = Color(0xFF9EB7FF), onPrimary = Color(0xFF17213A),
            background = Color(0xFF101522), onBackground = Color(0xFFE8EDF7),
            surface = Color(0xFF192235), onSurface = Color(0xFFE8EDF7),
            surfaceVariant = Color(0xFF263247), onSurfaceVariant = Color(0xFFB8C2D6),
            secondaryContainer = Color(0xFF37445F), onSecondaryContainer = Color(0xFFF0F3FA),
            primaryContainer = Color(0xFF6578A5), onPrimaryContainer = Color(0xFFF0F3FA),
            error = Color(0xFFFFA6A6),
        )) {
        Surface(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Brush.linearGradient(listOf(Color(0xFF0E1420), Color(0xFF202637)))), color = Color.Transparent, contentColor = Color(0xFFE8EDF7)) {
            Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("选择模型", modifier = Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                    TextButton(onClick = { showModelPicker = false }) { Text("完成") }
                }
                Column(Modifier.weight(1f).fillMaxWidth().imePadding().verticalScroll(rememberScrollState()).padding(horizontal = 18.dp, vertical = 8.dp).padding(bottom = 48.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = { showModelPicker = false; returnToModelPicker = true; navigateTo("semantic") }) {
                            Text("本地资料索引设置")
                        }
                    }
                    if (configuredChannels.isEmpty()) {
                        Text("还没有添加渠道。先添加一个兼容 OpenAI 或 Anthropic 的 API 渠道，再回来选择模型。", style = MaterialTheme.typography.bodyLarge)
                        Button(onClick = { showModelPicker = false; showApiDialog = true }) { Text("管理渠道") }
                    } else {
                        Text("API 渠道", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        configuredChannels.chunked(2).forEach { pair ->
                            Row(Modifier.fillMaxWidth().padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                pair.forEach { channel ->
                                    val selected = selectedId == channel.id
                                    Surface(
                                        modifier = Modifier.weight(1f).heightIn(min = 78.dp).clickable {
                                            selectedId = channel.id
                                            apiClient.selectChannel(channel.id)
                                            availableModels = emptyList()
                                            pickerStatus = ""
                                        },
                                        shape = RoundedCornerShape(22.dp),
                                        color = if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                                        border = if (selected) androidx.compose.foundation.BorderStroke(2.dp, MaterialTheme.colorScheme.primary) else null,
                                    ) {
                                        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.Center) {
                                            Text(channel.name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                                            Text(channel.protocol.label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        }
                                    }
                                }
                                if (pair.size == 1) Spacer(Modifier.weight(1f))
                            }
                        }
                        if (chosenChannel != null) {
                            Row(Modifier.fillMaxWidth().padding(top = 22.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text("模型", modifier = Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                TextButton(enabled = !loadingModels, onClick = {
                                    loadingModels = true
                                    pickerStatus = "正在读取模型…"
                                    scope.launch {
                                        try {
                                            availableModels = apiClient.fetchModels(chosenChannel)
                                            pickerStatus = if (availableModels.isEmpty()) "服务没有返回模型列表，可在渠道配置里手动添加。" else ""
                                        } catch (e: Exception) { pickerStatus = e.message ?: "获取模型失败" }
                                        finally { loadingModels = false }
                                    }
                                }) { Text(if (loadingModels) "获取中…" else "刷新模型") }
                            }
                            if (availableModels.isEmpty()) {
                                Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceVariant) {
                                    Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                                        Column(Modifier.weight(1f)) {
                                            Text(chosenChannel.model, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                                            Text("当前模型 · ${chosenChannel.protocol.label}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        }
                                        Text("✓", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleLarge)
                                    }
                                }
                            } else {
                                availableModels.chunked(2).forEach { pair ->
                                    Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                        pair.forEach { model ->
                                            val selected = model == chosenChannel.model
                                            Surface(
                                                modifier = Modifier.weight(1f).heightIn(min = 76.dp).clickable {
                                                    apiClient.updateChannelModel(chosenChannel.id, model)
                                                    apiClient.selectChannel(chosenChannel.id)
                                                    channelsVersion++
                                                    pickerStatus = "当前模型：$model"
                                                },
                                                shape = RoundedCornerShape(20.dp),
                                                color = if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                                                border = if (selected) androidx.compose.foundation.BorderStroke(2.dp, MaterialTheme.colorScheme.primary) else null,
                                            ) {
                                                Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                                    Text(model, modifier = Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal)
                                                    if (selected) Text("✓", color = MaterialTheme.colorScheme.primary)
                                                }
                                            }
                                        }
                                        if (pair.size == 1) Spacer(Modifier.weight(1f))
                                    }
                                }
                            }
                            if (pickerStatus.isNotBlank()) Text(pickerStatus, modifier = Modifier.padding(top = 8.dp), color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    if (reasoningOptions.isNotEmpty()) {
                        val selectedReasoningOption = reasoningOptions.firstOrNull { it.depth == reasoningDepth }
                            ?: reasoningOptions.firstOrNull { it.depth > 0 }
                            ?: reasoningOptions.firstOrNull()
                        Text("思考深度", modifier = Modifier.padding(top = 24.dp, bottom = 8.dp), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(28.dp)).padding(4.dp)) {
                            reasoningOptions.forEach { option ->
                                Surface(
                                    modifier = Modifier.weight(1f).heightIn(min = 46.dp).clip(RoundedCornerShape(24.dp)).clickable { reasoningDepth = option.depth },
                                    shape = RoundedCornerShape(24.dp),
                                    color = if (selectedReasoningOption?.depth == option.depth) MaterialTheme.colorScheme.primaryContainer else Color.Transparent,
                                ) { Box(contentAlignment = Alignment.Center) { Text(option.label, fontWeight = if (selectedReasoningOption?.depth == option.depth) FontWeight.SemiBold else FontWeight.Normal) } }
                            }
                        }
                    }
                    Text("回复长度", Modifier.padding(top = 18.dp, bottom = 8.dp), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    var customLength by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(responseBudget > 0) }
                    var digits by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(if (responseBudget > 0) responseBudget.toString() else "") }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Surface(Modifier.weight(1f).heightIn(min = 50.dp).clip(RoundedCornerShape(26.dp)).clickable {
                            customLength = !customLength
                            responseBudget = if (customLength) digits.toIntOrNull() ?: 0 else 0
                        }, color = if (!customLength) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant) {
                            Box(contentAlignment = Alignment.Center) { Text("默认", fontWeight = FontWeight.SemiBold) }
                        }
                        OutlinedTextField(value = if (customLength) digits else "", enabled = customLength,
                            onValueChange = { value ->
                                if (value.isEmpty() || (value.all { it in '0'..'9' } && (value.toIntOrNull() ?: 0) > 0)) {
                                    digits = value
                                    responseBudget = value.toIntOrNull() ?: 0
                                }
                            }, modifier = Modifier.weight(2.5f), singleLine = true, shape = RoundedCornerShape(24.dp),
                            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Number),
                            placeholder = { Text(if (customLength) "输入字数上限" else "跟随模型") }, trailingIcon = { Text("字") })
                    }
                    if (customLength && digits.isEmpty()) Text("未填写时使用默认长度", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    TextButton(onClick = { showModelPicker = false; showApiDialog = true }, modifier = Modifier.fillMaxWidth().padding(top = 14.dp)) { Text("管理渠道和模型　›") }
                }
            }
        }
        }
    }
    editAsset?.let { asset -> AlertDialog(onDismissRequest = { editAsset = null }, title = { Text("重命名与备注") }, text = { Column { OutlinedTextField(editName, { editName = it }, label = { Text("文件名") }); Spacer(Modifier.height(8.dp)); OutlinedTextField(editNote, { editNote = it }, label = { Text("备注") }) } }, confirmButton = { TextButton(onClick = { scope.launch {
        try { repository.renameAsset(asset, editName); repository.updateDetails(asset.id, editName, editNote); status = "文件名与备注已保存"; editAsset = null }
        catch (e: AssetRepository.RenameNeedsConsent) { pendingRename = asset to editName; editAsset = null; renameConsent.launch(androidx.activity.result.IntentSenderRequest.Builder(e.intentSender).build()) }
        catch (e: Exception) { status = e.message ?: "无法重命名文件" }
    } }) { Text("保存") } }, dismissButton = { TextButton(onClick = { editAsset = null }) { Text("取消") } }) }
    previewAsset?.let { asset ->
        AssetCollectionViewer(
            assets = previewCandidates.ifEmpty { listOf(asset) },
            initial = asset,
            scopeLabel = previewScopeLabel,
            onClose = { previewAsset = null; previewCandidates = emptyList() },
            onEdit = { selectedAsset ->
                editAsset = selectedAsset
                editName = selectedAsset.userLabel ?: selectedAsset.displayName
                editNote = selectedAsset.note
                previewAsset = null
                previewCandidates = emptyList()
            },
            onOpen = { selectedAsset ->
                try { context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse(selectedAsset.uri), selectedAsset.mimeType).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)) }
                catch (_: Exception) { status = "没有可打开此文件的应用" }
            },
        )
    }
    if (chooseMove) {
        val chosen = visibleFiles.filter { it.id in selectedIds }
        val category = chosen.map { it.category }.distinct().singleOrNull()
        val destinations = if (category != null && Build.VERSION.SDK_INT >= 30 && chosen.all {
                it.sourceFolder?.isNotEmpty() == true && Uri.parse(it.uri).authority == MediaStore.AUTHORITY
            }) {
            activeAssets.filter { it.category == category && Uri.parse(it.uri).authority == MediaStore.AUTHORITY }
                .mapNotNull { it.sourceFolder }.distinct().filter { target -> target.isNotEmpty() && chosen.none { it.sourceFolder == target } }.sorted()
        } else emptyList()
        AlertDialog(
            onDismissRequest = { chooseMove = false },
            title = { Text("移动到同类文件夹") },
            text = {
                if (destinations.isEmpty()) Text("没有可移动到的同类手机文件夹，或这些文件的来源不支持移动。")
                else Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                    destinations.forEach { target ->
                        TextButton(onClick = {
                            chooseMove = false
                            requestMove(chosen.map { it to target }, undoing = false)
                        }, modifier = Modifier.fillMaxWidth()) { Text(target) }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { chooseMove = false }) { Text("取消") } }
        )
    }
    if (confirmBulkRemove) AlertDialog(
        onDismissRequest = { confirmBulkRemove = false },
        title = { Text("批量移入回收站") },
        text = { Text("所选 ${selectedIds.size} 项会进入回收站并保留 30 天。支持的手机媒体会使用 Android 系统回收站；原文件到期后自动清理。") },
        confirmButton = { TextButton(onClick = { val ids = selectedIds.toList(); confirmBulkRemove = false; changeTrash(ids, true) }) { Text("移入回收站") } },
        dismissButton = { TextButton(onClick = { confirmBulkRemove = false }) { Text("取消") } }
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun AssetTile(asset: Asset, selected: Boolean, inTrash: Boolean, listView: Boolean, densityLevel: Int, onClick: () -> Unit, onLongClick: () -> Unit) {
    val compact = densityLevel <= 2
    if (listView) {
        Surface(
            color = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface,
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.fillMaxWidth().clickable(onClick = onClick).semantics { onLongClick(label = "选中文件") { onLongClick(); true } }
        ) {
            Row(Modifier.padding((3 + densityLevel * 2).dp), verticalAlignment = Alignment.CenterVertically) {
                AssetThumbnail(asset, Modifier.size((24 + densityLevel * 7).dp).clip(RoundedCornerShape(8.dp)))
                Column(Modifier.weight(1f).padding(horizontal = (4 + densityLevel * 2).dp)) {
                    Text(asset.userLabel ?: asset.displayName, maxLines = if (compact) 1 else 2)
                    if (densityLevel > 0) Text("${categoryLabel(asset.category)} · ${formatSize(asset.sizeBytes)}", style = MaterialTheme.typography.bodySmall)
                    if (inTrash) Text("剩余 ${trashDaysLeft(asset.trashedAt)} 天", style = MaterialTheme.typography.bodySmall)
                }
                if (selected) Text("已选")
            }
        }
        return
    }
    Card(shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth().clickable(onClick = onClick).semantics { onLongClick(label = "选中文件") { onLongClick(); true } }, colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Column {
            Box(Modifier.fillMaxWidth().aspectRatio(1.6f - densityLevel * 0.15f).clip(RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp)).background(MaterialTheme.colorScheme.surfaceVariant)) {
                AssetThumbnail(asset, Modifier.fillMaxSize())
                if (asset.category == AssetCategory.VIDEO.name) Icon(Icons.Default.PlayArrow, "播放视频", modifier = Modifier.align(Alignment.Center).size(42.dp).background(MaterialTheme.colorScheme.surface.copy(alpha = .86f), CircleShape).padding(8.dp), tint = MaterialTheme.colorScheme.primary)
                if (selected || inTrash) Checkbox(checked = selected, onCheckedChange = { onLongClick() }, modifier = Modifier.align(Alignment.TopEnd).padding(2.dp))
                if (asset.category == AssetCategory.AUDIO.name) Text("音频", modifier = Modifier.align(Alignment.BottomStart).padding(6.dp).background(MaterialTheme.colorScheme.surface.copy(alpha = .88f), RoundedCornerShape(6.dp)).padding(horizontal = 6.dp, vertical = 2.dp), style = MaterialTheme.typography.labelSmall)
            }
            Column(Modifier.fillMaxWidth().padding(horizontal = if (compact) 5.dp else 8.dp, vertical = (2 + densityLevel).dp)) {
                Text(asset.userLabel ?: asset.displayName, maxLines = if (compact) 1 else 2, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Medium)
                if (densityLevel > 0) Text("${categoryLabel(asset.category)} · ${formatSize(asset.sizeBytes)}", maxLines = 1, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (inTrash) Text("剩余 ${trashDaysLeft(asset.trashedAt)} 天", maxLines = 1, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
            }
        }
    }
}

@Composable
private fun SearchResultRow(asset: Asset, onClick: () -> Unit) {
    ListItem(
        headlineContent = { Text(asset.userLabel ?: asset.displayName, maxLines = 2) },
        supportingContent = { Text(asset.sourceFolder ?: categoryLabel(asset.category), maxLines = 1) },
        leadingContent = { AssetThumbnail(asset, Modifier.size(72.dp).clip(RoundedCornerShape(8.dp))) },
        modifier = Modifier.clickable(onClick = onClick),
    )
}

@Composable
private fun AssetThumbnail(asset: Asset, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val isImage = asset.category == AssetCategory.IMAGE.name
    val isVideo = asset.category == AssetCategory.VIDEO.name
    val isText = asset.category == AssetCategory.TEXT.name || asset.displayName.endsWith(".txt", ignoreCase = true)
    val bitmap by produceState<Bitmap?>(null, asset.uri, asset.modifiedAt, asset.category) {
        value = if (!isImage && !isVideo) null else withContext(Dispatchers.IO) {
            val uri = Uri.parse(asset.uri)
            val thumbnail = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                runCatching { context.contentResolver.loadThumbnail(uri, Size(384, 384), CancellationSignal()) }.getOrNull()
            } else null
            thumbnail ?: runCatching {
                if (isImage) {
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
                    val options = BitmapFactory.Options().apply {
                        inSampleSize = (maxOf(bounds.outWidth, bounds.outHeight) / 384).coerceAtLeast(1)
                    }
                    context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
                } else {
                    val retriever = android.media.MediaMetadataRetriever()
                    try {
                        retriever.setDataSource(context, uri)
                        if (Build.VERSION.SDK_INT >= 27) {
                            retriever.getScaledFrameAtTime(0, android.media.MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 384, 384)
                        } else retriever.getFrameAtTime(0)
                    } finally { retriever.release() }
                }
            }.getOrNull()
        }
    }
    val storedExcerpt = remember(asset.searchableText) { asset.searchableText.trimStart().take(220) }
    val excerpt by produceState("", asset.uri, asset.modifiedAt, isText, storedExcerpt) {
        value = storedExcerpt.ifBlank {
            if (!isText) "" else withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openInputStream(Uri.parse(asset.uri))?.bufferedReader()?.use { reader ->
                        val buffer = CharArray(220)
                        val count = reader.read(buffer)
                        if (count > 0) String(buffer, 0, count).trim() else ""
                    }.orEmpty()
                }.getOrDefault("")
            }
        }
    }
    Box(modifier.background(MaterialTheme.colorScheme.surfaceVariant), contentAlignment = Alignment.Center) {
        val preview = bitmap
        when {
            preview != null -> androidx.compose.foundation.Image(
                preview.asImageBitmap(), asset.userLabel ?: asset.displayName,
                modifier = Modifier.fillMaxSize(), contentScale = androidx.compose.ui.layout.ContentScale.Crop,
            )
            excerpt.isNotBlank() -> Text(
                excerpt, modifier = Modifier.fillMaxSize().padding(5.dp), fontSize = 8.sp, lineHeight = 10.sp,
                overflow = androidx.compose.ui.text.style.TextOverflow.Clip,
            )
            else -> Icon(categoryIcon(asset.category), null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(36.dp))
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun AssetCollectionViewer(
    assets: List<Asset>,
    initial: Asset,
    scopeLabel: String,
    onClose: () -> Unit,
    onEdit: (Asset) -> Unit,
    onOpen: (Asset) -> Unit,
) {
    if (initial.category == AssetCategory.TEXT.name || initial.displayName.endsWith(".txt", ignoreCase = true)) {
        TextAssetReaderDialog(initial, onClose)
        return
    }
    val pager = rememberPagerState(initialPage = assets.indexOfFirst { it.id == initial.id }.coerceAtLeast(0)) { assets.size }
    // The full-screen "view" page keeps an independent zoom for each image.
    val imageZoomStates = remember(assets.map { it.uri }) { mutableStateMapOf<String, ImageZoomState>() }
    val videoZoomStates = remember(assets.map { it.uri }) { mutableStateMapOf<String, ImageZoomState>() }
    var playbackMode by remember(assets.map { it.uri }) { mutableStateOf(PlaybackMode.SEQUENTIAL) }
    var autoPlayAudioUri by remember(assets.map { it.uri }) { mutableStateOf<String?>(null) }
    var clearVideoScreen by remember(assets.map { it.uri }) { mutableStateOf(false) }
    val playbackScope = rememberCoroutineScope()
    LaunchedEffect(pager.currentPage) { clearVideoScreen = false }
    val advancePlayback: (String, String) -> Unit = { category, currentUri ->
        val next = nextPlayableAsset(assets, category, currentUri, playbackMode)
        if (next != null) {
            if (category == AssetCategory.AUDIO.name) autoPlayAudioUri = next.uri
            val nextPage = assets.indexOfFirst { it.uri == next.uri }
            if (nextPage >= 0) playbackScope.launch { pager.animateScrollToPage(nextPage) }
        }
    }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            VerticalPager(state = pager, modifier = Modifier.fillMaxSize(), key = { assets[it].id }) { index ->
                val asset = assets[index]
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    when (asset.category) {
                        AssetCategory.IMAGE.name -> {
                            val zoomState = imageZoomStates.getOrPut(asset.uri) { ImageZoomState() }
                            ClearImagePreview(asset, Modifier.fillMaxSize(), zoomState)
                        }
                        AssetCategory.VIDEO.name -> FullScreenVideoPreview(
                            asset.uri,
                            modifier = Modifier.fillMaxSize(),
                            shouldPlay = pager.currentPage == index,
                            title = asset.userLabel ?: asset.displayName,
                            zoomState = videoZoomStates.getOrPut(asset.uri) { ImageZoomState() },
                            playbackMode = playbackMode,
                            onPlaybackModeChange = { playbackMode = it },
                            onPlaybackComplete = { advancePlayback(AssetCategory.VIDEO.name, asset.uri) },
                            clearScreen = clearVideoScreen,
                            onScreenTap = { clearVideoScreen = !clearVideoScreen },
                        )
                        AssetCategory.AUDIO.name -> AudioPreview(
                            asset.uri,
                            modifier = Modifier.fillMaxSize(),
                            fullScreen = true,
                            title = asset.userLabel ?: asset.displayName,
                            playbackMode = playbackMode,
                            onPlaybackModeChange = { playbackMode = it },
                            onPlaybackComplete = { advancePlayback(AssetCategory.AUDIO.name, asset.uri) },
                            autoPlay = autoPlayAudioUri == asset.uri,
                            onAutoPlayConsumed = { if (autoPlayAudioUri == asset.uri) autoPlayAudioUri = null },
                        )
                        else -> Column(
                            Modifier.fillMaxWidth().padding(32.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Icon(categoryIcon(asset.category), null, tint = Color.White, modifier = Modifier.size(72.dp))
                            Text(asset.userLabel ?: asset.displayName, color = Color.White, style = MaterialTheme.typography.titleMedium)
                            Text("${categoryLabel(asset.category)} · ${formatSize(asset.sizeBytes)}", color = Color.LightGray, style = MaterialTheme.typography.bodySmall)
                            Text("此格式的正文预览暂不可用，可点下方“打开”查看。", color = Color.LightGray, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
            val current = assets.getOrNull(pager.currentPage)
            if (current?.category != AssetCategory.VIDEO.name || !clearVideoScreen) {
                Row(
                    Modifier.fillMaxWidth().align(Alignment.TopCenter).statusBarsPadding()
                        .background(Color.Black.copy(alpha = .68f)).padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(onClick = onClose) { Text("返回", color = Color.White) }
                    Text("$scopeLabel · ${pager.currentPage + 1} / ${assets.size}", color = Color.White, modifier = Modifier.weight(1f), maxLines = 1)
                }
            }
            if (current != null && current.category != AssetCategory.VIDEO.name && current.category != AssetCategory.AUDIO.name) {
                Column(
                    Modifier.fillMaxWidth().align(Alignment.BottomCenter).navigationBarsPadding()
                        .background(Color.Black.copy(alpha = .72f)).padding(horizontal = 12.dp, vertical = 8.dp),
                ) {
                    Text(current.userLabel ?: current.displayName, color = Color.White, maxLines = 2, style = MaterialTheme.typography.titleSmall)
                    Text("${categoryLabel(current.category)} · ${formatSize(current.sizeBytes)}", color = Color.LightGray, style = MaterialTheme.typography.bodySmall)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        TextButton(onClick = { onEdit(current) }) { Text("改名/备注", color = Color.White) }
                        TextButton(onClick = { onOpen(current) }) { Text("打开", color = Color.White) }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PhotoViewer(photos: List<Asset>, initial: Asset, onClose: () -> Unit, onEdit: (Asset) -> Unit) {
    val pager = rememberPagerState(initialPage = photos.indexOfFirst { it.id == initial.id }.coerceAtLeast(0)) { photos.size }
    // Keep each photo's zoom independently while paging; a newly opened photo stays at 1x.
    val zoomStates = remember(photos.map { it.uri }) { mutableStateMapOf<String, ImageZoomState>() }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            VerticalPager(state = pager, modifier = Modifier.fillMaxSize(), key = { photos[it].id }) { index ->
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    val photo = photos[index]
                    val zoomState = zoomStates.getOrPut(photo.uri) { ImageZoomState() }
                    ClearImagePreview(photo, Modifier.fillMaxSize(), zoomState)
                }
            }
            Row(
                Modifier.fillMaxWidth().statusBarsPadding().background(Color.Black.copy(alpha = .65f)).padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                TextButton(onClick = onClose) { Text("返回", color = Color.White) }
                Text("${pager.currentPage + 1} / ${photos.size}", color = Color.White, modifier = Modifier.weight(1f))
                TextButton(onClick = { photos.getOrNull(pager.currentPage)?.let(onEdit) }) { Text("改名/备注", color = Color.White) }
            }
        }
    }
}

@Composable
private fun ClearImagePreview(asset: Asset, modifier: Modifier, zoomState: ImageZoomState? = null) {
    val resolver = LocalContext.current.contentResolver
    val loaded by produceState<Pair<Bitmap?, String?>>(null to null, asset.uri) {
        value = withContext(Dispatchers.IO) {
            val uri = Uri.parse(asset.uri)
            try {
                val maxEdge = 2560
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    val bitmap = android.graphics.ImageDecoder.decodeBitmap(android.graphics.ImageDecoder.createSource(resolver, uri)) { decoder, info, _ ->
                        val size = info.size
                        val scale = minOf(1f, maxEdge.toFloat() / maxOf(size.width, size.height))
                        decoder.setTargetSize((size.width * scale).toInt().coerceAtLeast(1), (size.height * scale).toInt().coerceAtLeast(1))
                    }
                    bitmap to null
                } else {
                    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    val input = resolver.openInputStream(uri) ?: throw java.io.FileNotFoundException("系统找不到原图")
                    input.use { BitmapFactory.decodeStream(it, null, options) }
                    options.inJustDecodeBounds = false
                    options.inSampleSize = 1
                    while (maxOf(options.outWidth, options.outHeight) / options.inSampleSize > maxEdge) {
                        options.inSampleSize *= 2
                    }
                    val image = resolver.openInputStream(uri) ?: throw java.io.FileNotFoundException("系统找不到原图")
                    (image.use { BitmapFactory.decodeStream(it, null, options) } ?: error("图片解码失败")) to null
                }
            } catch (_: SecurityException) { null to "系统读取授权已失效，请重新扫描并授权访问图片。" }
            catch (_: java.io.FileNotFoundException) { null to "原图已移动或删除，请重新扫描资源库。" }
            catch (_: OutOfMemoryError) { null to "图片尺寸过大，已降低预览负载；请稍后重试。" }
            catch (e: Exception) { null to (e.message?.takeIf { it.isNotBlank() } ?: "图片格式暂不支持或原文件不可读。") }
        }
    }
    val bitmap = loaded.first
    if (bitmap == null) {
        Text(loaded.second ?: "正在读取图片…", color = Color.White)
    } else {
        var viewportSize by remember(asset.uri) { mutableStateOf(androidx.compose.ui.unit.IntSize.Zero) }
        val imageModifier = if (zoomState == null) modifier else modifier
            .onSizeChanged { viewportSize = it }
            .graphicsLayer {
                scaleX = zoomState.scale
                scaleY = zoomState.scale
                translationX = zoomState.offset.x
                translationY = zoomState.offset.y
                transformOrigin = TransformOrigin.Center
            }
            .pointerInput(asset.uri, bitmap, viewportSize, zoomState) {
                val flingScope = CoroutineScope(currentCoroutineContext())
                var flingJob: Job? = null
                awaitEachGesture {
                    flingJob?.cancel()
                    awaitFirstDown(requireUnconsumed = false)
                    var pinchInProgress = false
                    var velocityTracker: VelocityTracker? = null
                    do {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        val pressed = event.changes.filter { it.pressed }
                        if (pressed.size >= 2) {
                            pinchInProgress = true
                            val first = pressed[0]
                            val second = pressed[1]
                            val centroid = Offset(
                                (first.position.x + second.position.x) / 2f,
                                (first.position.y + second.position.y) / 2f,
                            )
                            val previousFirst = first.previousPosition
                            val previousSecond = second.previousPosition
                            val distance = (first.position - second.position).getDistance()
                            val oldDistance = (previousFirst - previousSecond).getDistance()
                            if (oldDistance > 0f && distance > 0f) {
                                val factor = distance / oldDistance
                                val oldScale = zoomState.scale
                                val newScale = (oldScale * factor).coerceIn(1f, 6f)
                                val center = Offset(viewportSize.width / 2f, viewportSize.height / 2f)
                                val focal = centroid - center
                                var nextOffset = Offset(
                                    newScale / oldScale * zoomState.offset.x + (1f - newScale / oldScale) * focal.x,
                                    newScale / oldScale * zoomState.offset.y + (1f - newScale / oldScale) * focal.y,
                                )
                                if (newScale <= 1f) {
                                    nextOffset = Offset.Zero
                                } else {
                                    nextOffset = clampImageOffset(bitmap, viewportSize, newScale, nextOffset)
                                }
                                zoomState.scale = newScale
                                zoomState.offset = nextOffset
                            }
                            event.changes.forEach { it.consume() }
                        } else if (!pinchInProgress && pressed.size == 1 && zoomState.scale > 1f) {
                            // Once zoomed in, a one-finger drag pans around the image instead of paging.
                            val change = pressed.first()
                            val tracker = velocityTracker ?: VelocityTracker().also { velocityTracker = it }
                            tracker.addPosition(change.uptimeMillis, change.position)
                            val pan = (change.position - change.previousPosition) * 3.5f
                            zoomState.offset = clampImageOffset(
                                bitmap,
                                viewportSize,
                                zoomState.scale,
                                zoomState.offset + pan,
                            )
                            change.consume()
                        } else if (pinchInProgress) {
                            // Do not let the tail of a pinch accidentally turn into a page swipe.
                            event.changes.forEach { it.consume() }
                        }
                    } while (pressed.isNotEmpty())

                    val trackedVelocity = velocityTracker?.calculateVelocity()
                    if (trackedVelocity != null && zoomState.scale > 1f) {
                        flingJob = flingScope.launch {
                            var velocityX = trackedVelocity.x * 3.5f
                            var velocityY = trackedVelocity.y * 3.5f
                            var previousFrame = 0L
                            while (velocityX * velocityX + velocityY * velocityY > 2_500f) {
                                withFrameNanos { frameTime ->
                                    if (previousFrame != 0L) {
                                        val elapsed = ((frameTime - previousFrame) / 1_000_000_000f).coerceIn(0f, 0.05f)
                                        val current = zoomState.offset
                                        val attempted = current + Offset(velocityX * elapsed, velocityY * elapsed)
                                        val clamped = clampImageOffset(bitmap, viewportSize, zoomState.scale, attempted)
                                        zoomState.offset = clamped
                                        val decay = exp(-5.5f * elapsed)
                                        velocityX = if (kotlin.math.abs(clamped.x - attempted.x) > 0.5f) 0f else velocityX * decay
                                        velocityY = if (kotlin.math.abs(clamped.y - attempted.y) > 0.5f) 0f else velocityY * decay
                                    }
                                    previousFrame = frameTime
                                }
                            }
                        }
                    }
                }
            }
        androidx.compose.foundation.Image(
            bitmap = bitmap.asImageBitmap(),
            contentDescription = asset.userLabel ?: asset.displayName,
            modifier = imageModifier,
            contentScale = androidx.compose.ui.layout.ContentScale.Fit
        )
    }
}

private fun clampImageOffset(
    bitmap: Bitmap,
    viewport: androidx.compose.ui.unit.IntSize,
    scale: Float,
    offset: Offset,
): Offset {
    if (viewport.width <= 0 || viewport.height <= 0) return offset
    val fit = minOf(viewport.width / bitmap.width.toFloat(), viewport.height / bitmap.height.toFloat())
    val boundX = ((bitmap.width * fit * scale - viewport.width) / 2f).coerceAtLeast(0f)
    val boundY = ((bitmap.height * fit * scale - viewport.height) / 2f).coerceAtLeast(0f)
    return Offset(offset.x.coerceIn(-boundX, boundX), offset.y.coerceIn(-boundY, boundY))
}

@Composable
private fun AssetPreviewDialog(asset: Asset, onDismiss: () -> Unit, onEdit: () -> Unit, onOpen: () -> Unit) {
    val isImage = asset.category == AssetCategory.IMAGE.name
    val isVideo = asset.category == AssetCategory.VIDEO.name
    val isAudio = asset.category == AssetCategory.AUDIO.name
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(asset.userLabel ?: asset.displayName, maxLines = 2) },
        text = {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                when {
                    isVideo -> VideoPreview(asset.uri)
                    isAudio -> AudioPreview(asset.uri)
                    else -> Icon(categoryIcon(asset.category), null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.align(Alignment.CenterHorizontally).size(56.dp))
                }
                Text("${categoryLabel(asset.category)} · ${formatSize(asset.sizeBytes)}", style = MaterialTheme.typography.bodySmall)
                if (asset.note.isNotBlank()) Text(asset.note, style = MaterialTheme.typography.bodyMedium)
                if (!isImage && !isVideo && !isAudio) Text("使用设备中支持此格式的应用预览文件。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        confirmButton = { TextButton(onClick = onOpen) { Text(if (isImage || isVideo || isAudio) "全屏打开" else "打开预览") } },
        dismissButton = { Row { TextButton(onClick = onEdit) { Text("改名/备注") }; TextButton(onClick = onDismiss) { Text("关闭") } } }
    )
}

@Composable
private fun VideoPreview(uri: String, modifier: Modifier = Modifier.fillMaxWidth().height(220.dp), shouldPlay: Boolean = true) {
    val context = LocalContext.current
    var videoView by remember(uri) { mutableStateOf<VideoView?>(null) }
    AndroidView(factory = { viewContext ->
        VideoView(viewContext).apply {
            val controls = MediaController(viewContext).also { it.setAnchorView(this) }
            setMediaController(controls)
            setOnPreparedListener { if (shouldPlay) start() }
            setVideoURI(Uri.parse(uri))
            videoView = this
        }
    }, modifier = modifier)
    LaunchedEffect(shouldPlay) { videoView?.let { if (shouldPlay) it.start() else it.pause() } }
    DisposableEffect(uri) { onDispose { videoView?.stopPlayback() } }
}

@Composable
private fun FullScreenVideoPreview(
    uri: String,
    modifier: Modifier = Modifier.fillMaxSize(),
    shouldPlay: Boolean,
    title: String,
    zoomState: ImageZoomState,
    playbackMode: PlaybackMode,
    onPlaybackModeChange: (PlaybackMode) -> Unit,
    onPlaybackComplete: () -> Unit,
    clearScreen: Boolean,
    onScreenTap: () -> Unit,
) {
    val context = LocalContext.current
    var texture by remember(uri) { mutableStateOf<SurfaceTexture?>(null) }
    var player by remember(uri) { mutableStateOf<MediaPlayer?>(null) }
    var prepared by remember(uri) { mutableStateOf(false) }
    var playing by remember(uri) { mutableStateOf(false) }
    var failed by remember(uri) { mutableStateOf(false) }
    var durationMs by remember(uri) { mutableIntStateOf(0) }
    var positionMs by remember(uri) { mutableIntStateOf(0) }
    var scrubbing by remember(uri) { mutableStateOf(false) }
    var seekPosition by remember(uri) { mutableFloatStateOf(0f) }
    var speed by remember(uri) { mutableFloatStateOf(1f) }
    var showSpeedMenu by remember(uri) { mutableStateOf(false) }
    var showModeMenu by remember(uri) { mutableStateOf(false) }
    var frameWidthPercent by remember(uri) { mutableFloatStateOf(100f) }
    var frameHeightPercent by remember(uri) { mutableFloatStateOf(100f) }
    var viewportSize by remember(uri) { mutableStateOf(androidx.compose.ui.unit.IntSize.Zero) }
    val latestPlaybackMode by rememberUpdatedState(playbackMode)
    val latestOnPlaybackComplete by rememberUpdatedState(onPlaybackComplete)
    val outputSurface = remember(texture) { texture?.let(::Surface) }

    DisposableEffect(outputSurface) { onDispose { outputSurface?.release() } }
    DisposableEffect(uri) {
        val mediaPlayer = MediaPlayer()
        player = mediaPlayer
        mediaPlayer.setOnPreparedListener {
            durationMs = mediaPlayer.duration.coerceAtLeast(0)
            prepared = true
        }
        mediaPlayer.setOnCompletionListener {
            playing = false
            positionMs = durationMs
            runCatching { mediaPlayer.seekTo(0) }
            if (latestPlaybackMode != PlaybackMode.SINGLE_REPEAT) latestOnPlaybackComplete()
        }
        mediaPlayer.setOnErrorListener { _, _, _ -> failed = true; playing = false; true }
        try {
            mediaPlayer.setDataSource(context, Uri.parse(uri))
            mediaPlayer.prepareAsync()
        } catch (_: Exception) { failed = true }
        onDispose { runCatching { mediaPlayer.release() }; player = null }
    }
    LaunchedEffect(player, outputSurface) {
        if (player != null && outputSurface != null) runCatching { player?.setSurface(outputSurface) }
    }
    LaunchedEffect(shouldPlay, prepared, outputSurface) {
        val mediaPlayer = player
        if (prepared && outputSurface != null && mediaPlayer != null) {
            if (shouldPlay) { runCatching { mediaPlayer.start() }; playing = true }
            else { runCatching { mediaPlayer.pause() }; playing = false }
        }
    }
    LaunchedEffect(speed, playbackMode, prepared) {
        player?.let { mediaPlayer ->
            mediaPlayer.isLooping = playbackMode == PlaybackMode.SINGLE_REPEAT
            runCatching { mediaPlayer.playbackParams = mediaPlayer.playbackParams.setSpeed(speed) }
        }
    }
    LaunchedEffect(prepared, playing, scrubbing) {
        while (prepared && playing) {
            if (!scrubbing) positionMs = player?.currentPosition?.coerceAtLeast(0) ?: positionMs
            delay(200)
        }
    }

    Box(modifier.background(Color.Black)) {
        AndroidView(
            factory = { viewContext ->
                TextureView(viewContext).apply {
                    surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                        override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) { texture = surface }
                        override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) = Unit
                        override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
                            if (texture === surface) texture = null
                            return true
                        }
                        override fun onSurfaceTextureUpdated(surface: SurfaceTexture) = Unit
                    }
                    if (isAvailable) texture = surfaceTexture
                }
            },
            update = { view -> if (view.isAvailable && texture !== view.surfaceTexture) texture = view.surfaceTexture },
            modifier = Modifier.align(Alignment.Center)
                .fillMaxWidth(frameWidthPercent / 100f)
                .fillMaxHeight(frameHeightPercent / 100f)
                .onSizeChanged { viewportSize = it }
                .graphicsLayer {
                    scaleX = zoomState.scale
                    scaleY = zoomState.scale
                    translationX = zoomState.offset.x
                    translationY = zoomState.offset.y
                    transformOrigin = TransformOrigin.Center
                }
                .pointerInput(uri, zoomState, viewportSize, onScreenTap) {
                    val flingScope = CoroutineScope(currentCoroutineContext())
                    var flingJob: Job? = null
                    awaitEachGesture {
                        flingJob?.cancel()
                        val down = awaitFirstDown(requireUnconsumed = false)
                        var moved = false
                        var pinchInProgress = false
                        var velocityTracker: VelocityTracker? = null
                        do {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            val pressed = event.changes.filter { it.pressed }
                            if (pressed.size >= 2) {
                                pinchInProgress = true
                                moved = true
                                val first = pressed[0]
                                val second = pressed[1]
                                val centroid = Offset((first.position.x + second.position.x) / 2f, (first.position.y + second.position.y) / 2f)
                                val oldDistance = (first.previousPosition - second.previousPosition).getDistance()
                                val distance = (first.position - second.position).getDistance()
                                if (oldDistance > 0f && distance > 0f) {
                                    val oldScale = zoomState.scale
                                    val newScale = (oldScale * distance / oldDistance).coerceIn(1f, 6f)
                                    val ratio = newScale / oldScale
                                    val center = Offset(viewportSize.width / 2f, viewportSize.height / 2f)
                                    val focal = centroid - center
                                    val offset = if (newScale <= 1f) Offset.Zero else clampVideoOffset(
                                        viewportSize,
                                        newScale,
                                        Offset(ratio * zoomState.offset.x + (1f - ratio) * focal.x, ratio * zoomState.offset.y + (1f - ratio) * focal.y),
                                    )
                                    zoomState.scale = newScale
                                    zoomState.offset = offset
                                }
                                event.changes.forEach { it.consume() }
                            } else if (!pinchInProgress && pressed.size == 1 && zoomState.scale > 1f) {
                                val change = pressed.first()
                                val tracker = velocityTracker ?: VelocityTracker().also { velocityTracker = it }
                                tracker.addPosition(change.uptimeMillis, change.position)
                                val pan = (change.position - change.previousPosition) * 3.5f
                                if (pan.getDistance() > 0f) moved = true
                                zoomState.offset = clampVideoOffset(viewportSize, zoomState.scale, zoomState.offset + pan)
                                change.consume()
                            } else if (pinchInProgress) {
                                event.changes.forEach { it.consume() }
                            } else if (pressed.size == 1 && (pressed.first().position - down.position).getDistance() > viewConfiguration.touchSlop) {
                                moved = true
                            }
                            if (pressed.isEmpty() && !pinchInProgress && !moved) {
                                val up = event.changes.firstOrNull()?.position ?: down.position
                                if ((up - down.position).getDistance() <= viewConfiguration.touchSlop) onScreenTap()
                            }
                        } while (pressed.isNotEmpty())
                        val velocity = velocityTracker?.calculateVelocity()
                        if (velocity != null && zoomState.scale > 1f) {
                            flingJob = flingScope.launch {
                                var vx = velocity.x * 3.5f
                                var vy = velocity.y * 3.5f
                                var lastFrame = 0L
                                while (vx * vx + vy * vy > 2_500f) {
                                    withFrameNanos { frame ->
                                        if (lastFrame != 0L) {
                                            val dt = ((frame - lastFrame) / 1_000_000_000f).coerceIn(0f, 0.05f)
                                            val attempted = zoomState.offset + Offset(vx * dt, vy * dt)
                                            val clamped = clampVideoOffset(viewportSize, zoomState.scale, attempted)
                                            zoomState.offset = clamped
                                            val decay = exp(-5.5f * dt)
                                            vx = if (kotlin.math.abs(clamped.x - attempted.x) > 0.5f) 0f else vx * decay
                                            vy = if (kotlin.math.abs(clamped.y - attempted.y) > 0.5f) 0f else vy * decay
                                        }
                                        lastFrame = frame
                                    }
                                }
                            }
                        }
                    }
                },
        )
        if (!clearScreen) {
            Column(
                Modifier.align(Alignment.BottomCenter).fillMaxWidth().navigationBarsPadding().padding(bottom = 72.dp)
                    .background(Color.Black.copy(alpha = .88f)).padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(title, color = Color.White, maxLines = 1, style = MaterialTheme.typography.titleSmall)
                if (failed) Text("视频无法读取或解码", color = Color.White, style = MaterialTheme.typography.bodySmall)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("横 ${frameWidthPercent.toInt()}%", color = Color.White, modifier = Modifier.width(58.dp), style = MaterialTheme.typography.labelSmall)
                    Slider(value = frameWidthPercent, onValueChange = { frameWidthPercent = it }, valueRange = 0f..100f, modifier = Modifier.weight(1f))
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("纵 ${frameHeightPercent.toInt()}%", color = Color.White, modifier = Modifier.width(58.dp), style = MaterialTheme.typography.labelSmall)
                    Slider(value = frameHeightPercent, onValueChange = { frameHeightPercent = it }, valueRange = 0f..100f, modifier = Modifier.weight(1f))
                }
                Slider(
                    value = if (scrubbing) seekPosition else positionMs.toFloat(),
                    onValueChange = { seekPosition = it; scrubbing = true },
                    onValueChangeFinished = {
                        runCatching { player?.seekTo(seekPosition.toInt()) }
                        positionMs = seekPosition.toInt()
                        scrubbing = false
                    },
                    valueRange = 0f..durationMs.coerceAtLeast(1).toFloat(),
                    enabled = prepared && !failed,
                )
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(formatMediaTime(if (scrubbing) seekPosition.toInt() else positionMs), color = Color.White, style = MaterialTheme.typography.labelSmall)
                    Text("/ ${formatMediaTime(durationMs)}", color = Color.LightGray, style = MaterialTheme.typography.labelSmall)
                    Spacer(Modifier.weight(1f))
                    Button(onClick = {
                        val mediaPlayer = player ?: return@Button
                        if (playing) runCatching { mediaPlayer.pause() } else runCatching { mediaPlayer.start() }
                        playing = !playing
                    }, enabled = prepared && !failed && outputSurface != null) { Text(if (playing) "暂停" else "播放") }
                    Box {
                        TextButton(onClick = { showSpeedMenu = true }) { Text("${speed}×", color = Color.White) }
                        DropdownMenu(expanded = showSpeedMenu, onDismissRequest = { showSpeedMenu = false }) {
                            listOf(.5f, .75f, 1f, 1.25f, 1.5f, 2f).forEach { option ->
                                DropdownMenuItem(text = { Text("${option}×") }, onClick = { speed = option; showSpeedMenu = false })
                            }
                        }
                    }
                    Box {
                        TextButton(onClick = { showModeMenu = true }) { Text(playbackMode.label, color = Color.White) }
                        DropdownMenu(expanded = showModeMenu, onDismissRequest = { showModeMenu = false }) {
                            PlaybackMode.entries.forEach { mode ->
                                DropdownMenuItem(text = { Text(mode.label) }, onClick = { onPlaybackModeChange(mode); showModeMenu = false })
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AudioPreview(
    uri: String,
    modifier: Modifier = Modifier,
    fullScreen: Boolean = false,
    title: String = "",
    playbackMode: PlaybackMode = PlaybackMode.SEQUENTIAL,
    onPlaybackModeChange: (PlaybackMode) -> Unit = {},
    onPlaybackComplete: () -> Unit = {},
    autoPlay: Boolean = false,
    onAutoPlayConsumed: () -> Unit = {},
) {
    val context = LocalContext.current
    var player by remember(uri) { mutableStateOf<MediaPlayer?>(null) }
    var prepared by remember(uri) { mutableStateOf(false) }
    var playing by remember(uri) { mutableStateOf(false) }
    var failed by remember(uri) { mutableStateOf(false) }
    var durationMs by remember(uri) { mutableIntStateOf(0) }
    var positionMs by remember(uri) { mutableIntStateOf(0) }
    var scrubbing by remember(uri) { mutableStateOf(false) }
    var seekPosition by remember(uri) { mutableFloatStateOf(0f) }
    var speed by remember(uri) { mutableFloatStateOf(1f) }
    var showSpeedMenu by remember(uri) { mutableStateOf(false) }
    var showModeMenu by remember(uri) { mutableStateOf(false) }
    val latestPlaybackMode by rememberUpdatedState(playbackMode)
    val latestOnPlaybackComplete by rememberUpdatedState(onPlaybackComplete)
    DisposableEffect(uri) {
        val mediaPlayer = MediaPlayer()
        player = mediaPlayer
        mediaPlayer.setOnPreparedListener { prepared = true; durationMs = mediaPlayer.duration.coerceAtLeast(0) }
        mediaPlayer.setOnCompletionListener {
            playing = false
            runCatching { mediaPlayer.seekTo(0) }
            if (latestPlaybackMode != PlaybackMode.SINGLE_REPEAT) latestOnPlaybackComplete()
        }
        mediaPlayer.setOnErrorListener { _, _, _ -> failed = true; playing = false; true }
        try { mediaPlayer.setDataSource(context, Uri.parse(uri)); mediaPlayer.prepareAsync() } catch (_: Exception) { failed = true }
        onDispose { runCatching { mediaPlayer.release() }; player = null }
    }
    LaunchedEffect(prepared, playing, scrubbing) {
        while (prepared && playing) {
            if (!scrubbing) positionMs = player?.currentPosition?.coerceAtLeast(0) ?: positionMs
            delay(200)
        }
    }
    LaunchedEffect(speed, playbackMode, prepared) {
        player?.let { mediaPlayer ->
            mediaPlayer.isLooping = playbackMode == PlaybackMode.SINGLE_REPEAT
            runCatching { mediaPlayer.playbackParams = mediaPlayer.playbackParams.setSpeed(speed) }
        }
    }
    LaunchedEffect(prepared, autoPlay) {
        if (prepared && autoPlay) {
            runCatching { player?.start() }
            playing = true
            onAutoPlayConsumed()
        }
    }
    @Composable
    fun controls(contentColor: Color, controlModifier: Modifier) {
        Column(controlModifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (title.isNotBlank()) Text(title, color = contentColor, maxLines = 1, style = MaterialTheme.typography.titleSmall)
            if (failed) Text("此音频无法在应用内播放", color = contentColor, style = MaterialTheme.typography.bodySmall)
            Slider(
                value = if (scrubbing) seekPosition else positionMs.toFloat(),
                onValueChange = { seekPosition = it; scrubbing = true },
                onValueChangeFinished = {
                    player?.seekTo(seekPosition.toInt())
                    positionMs = seekPosition.toInt()
                    scrubbing = false
                },
                valueRange = 0f..durationMs.coerceAtLeast(1).toFloat(),
                enabled = prepared && !failed,
            )
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(formatMediaTime(if (scrubbing) seekPosition.toInt() else positionMs), color = contentColor, style = MaterialTheme.typography.labelSmall)
                Text("/ ${formatMediaTime(durationMs)}", color = contentColor, style = MaterialTheme.typography.labelSmall)
                Spacer(Modifier.weight(1f))
                Button(onClick = {
                    if (playing) player?.pause() else player?.start()
                    playing = !playing
                }, enabled = prepared && !failed) { Text(if (playing) "暂停" else "播放") }
                Box {
                    TextButton(onClick = { showSpeedMenu = true }) { Text("${speed}×", color = contentColor) }
                    DropdownMenu(expanded = showSpeedMenu, onDismissRequest = { showSpeedMenu = false }) {
                        listOf(.5f, .75f, 1f, 1.25f, 1.5f, 2f).forEach { option ->
                            DropdownMenuItem(text = { Text("${option}×") }, onClick = { speed = option; showSpeedMenu = false })
                        }
                    }
                }
                Box {
                    TextButton(onClick = { showModeMenu = true }) { Text(playbackMode.label, color = contentColor) }
                    DropdownMenu(expanded = showModeMenu, onDismissRequest = { showModeMenu = false }) {
                        PlaybackMode.entries.forEach { mode ->
                            DropdownMenuItem(text = { Text(mode.label) }, onClick = { onPlaybackModeChange(mode); showModeMenu = false })
                        }
                    }
                }
            }
        }
    }
    if (fullScreen) {
        Box(modifier.fillMaxSize().background(Color.Black)) {
            Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(Icons.Default.AudioFile, null, tint = Color.White, modifier = Modifier.size(76.dp))
                if (title.isNotBlank()) Text(title, color = Color.White, maxLines = 2, style = MaterialTheme.typography.titleMedium)
                if (!prepared && !failed) CircularProgressIndicator(modifier = Modifier.padding(12.dp).size(22.dp), color = Color.White, strokeWidth = 2.dp)
            }
            controls(
                Color.White,
                Modifier.align(Alignment.BottomCenter).fillMaxWidth().navigationBarsPadding().padding(bottom = 72.dp)
                    .background(Color.Black.copy(alpha = .82f)).padding(horizontal = 16.dp, vertical = 10.dp),
            )
        }
    } else {
        Column(modifier.fillMaxWidth().padding(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Default.AudioFile, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(28.dp))
                if (!prepared && !failed) CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
            }
            controls(MaterialTheme.colorScheme.onSurface, Modifier.fillMaxWidth())
        }
    }
}

private fun formatMediaTime(milliseconds: Int): String {
    val seconds = (milliseconds.coerceAtLeast(0) / 1000)
    return "%d:%02d".format(seconds / 60, seconds % 60)
}

private fun clampVideoOffset(size: androidx.compose.ui.unit.IntSize, scale: Float, offset: Offset): Offset {
    val maxX = size.width.coerceAtLeast(0) * (scale - 1f).coerceAtLeast(0f) / 2f
    val maxY = size.height.coerceAtLeast(0) * (scale - 1f).coerceAtLeast(0f) / 2f
    return Offset(offset.x.coerceIn(-maxX, maxX), offset.y.coerceIn(-maxY, maxY))
}

private fun nextPlayableAsset(assets: List<Asset>, category: String, currentUri: String, mode: PlaybackMode): Asset? {
    if (mode == PlaybackMode.SINGLE_REPEAT) return null
    val queue = assets.filter { it.category == category }
    val currentIndex = queue.indexOfFirst { it.uri == currentUri }
    if (queue.isEmpty() || currentIndex < 0) return null
    return when (mode) {
        PlaybackMode.SINGLE_REPEAT -> null
        PlaybackMode.SEQUENTIAL -> queue.getOrNull(currentIndex + 1)
        PlaybackMode.SHUFFLE -> {
            if (queue.size == 1) queue.first()
            else queue.filterIndexed { index, _ -> index != currentIndex }.random()
        }
    }
}

private fun AssetCategory.label() = when (this) { AssetCategory.IMAGE -> "图片"; AssetCategory.VIDEO -> "视频"; AssetCategory.AUDIO -> "音频"; AssetCategory.TEXT -> "文本 / TXT"; AssetCategory.WORD -> "Word · DOC / DOCX"; AssetCategory.EXCEL -> "Excel"; AssetCategory.PPT -> "PPT"; AssetCategory.PDF -> "PDF"; AssetCategory.OTHER -> "其他" }
private fun categoryLabel(value: String) = runCatching { AssetCategory.valueOf(value).label() }.getOrDefault("其他")
private fun categoryIcon(value: String): ImageVector = when (runCatching { AssetCategory.valueOf(value) }.getOrDefault(AssetCategory.OTHER)) { AssetCategory.IMAGE -> Icons.Default.Image; AssetCategory.VIDEO -> Icons.Default.VideoFile; AssetCategory.AUDIO -> Icons.Default.AudioFile; AssetCategory.PDF -> Icons.Default.PictureAsPdf; AssetCategory.WORD -> Icons.Default.Description; AssetCategory.EXCEL -> Icons.Default.TableChart; AssetCategory.PPT -> Icons.Default.Slideshow; AssetCategory.TEXT -> Icons.Default.Description; AssetCategory.OTHER -> Icons.Default.AttachFile }
private fun formatSize(bytes: Long): String = when { bytes < 1024 -> "$bytes B"; bytes < 1024 * 1024 -> "${bytes / 1024} KB"; else -> "${bytes / (1024 * 1024)} MB" }
private fun trashDaysLeft(trashedAt: Long?): Long {
    if (trashedAt == null) return 30
    val remaining = 30L * 24 * 60 * 60 * 1000 - (System.currentTimeMillis() - trashedAt)
    return if (remaining <= 0) 0 else (remaining + 24 * 60 * 60 * 1000 - 1) / (24 * 60 * 60 * 1000)
}

private fun folderLabel(path: String?): String = when (path) { null -> "来源文件夹未知"; "" -> "存储根目录"; else -> path }

private enum class BrowseSort(val label: String) {
    RECENT("时间从新到旧"), OLDEST("时间从旧到新"),
    NAME_ASC("名称正序"), NAME_DESC("名称倒序"),
    SIZE_ASC("大小从小到大"), SIZE_DESC("大小从大到小");

    fun <T> comparator(name: (T) -> String, size: (T) -> Long, date: (T) -> Long): Comparator<T> {
        val byName = compareBy<T, String>(String.CASE_INSENSITIVE_ORDER, name)
        val order = when (this) {
            RECENT -> compareByDescending(date)
            OLDEST -> compareBy(date)
            NAME_ASC -> byName
            NAME_DESC -> byName.reversed()
            SIZE_ASC -> compareBy(size)
            SIZE_DESC -> compareByDescending(size)
        }
        return order.then(byName)
    }
}
private val densityNames = listOf("最小", "小", "中", "大", "最大")


