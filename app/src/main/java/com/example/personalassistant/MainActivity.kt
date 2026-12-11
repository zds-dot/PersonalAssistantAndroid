package com.example.personalassistant

import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import com.example.personalassistant.data.splitOfficeMigration
import androidx.compose.material.icons.filled.TableChart
import androidx.compose.material.icons.filled.Delete
import com.example.personalassistant.data.sourceFolderMigration
import com.example.personalassistant.data.imageLabelsMigration
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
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
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PictureAsPdf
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
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import android.media.MediaPlayer
import android.widget.VideoView
import android.widget.MediaController
import android.view.ViewGroup
import org.json.JSONArray
import org.json.JSONObject

private data class ChatMessage(val text: String, val fromUser: Boolean, val assets: List<Asset> = emptyList())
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
        )
    }
    val isUser = item.optBoolean("user")
    val text = item.optString("text")
    // This was a transient configuration prompt from the API-first build. It becomes stale after
    // switching providers, so remove it during restore rather than showing incorrect instructions.
    val normalizedText = if (!isUser && text.startsWith("云端 API 优先模式已开启")) "" else text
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
                    .put("imageDescription", asset.imageDescription))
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

private fun likelyResourceRequest(text: String): Boolean = Regex("找|搜索|搜一下|有没有|哪个文件|文件名|照片|图片|截图|视频|录音|音频|文档|word|pdf|excel|ppt|资源库|之前保存|我存|文件夹|文件", RegexOption.IGNORE_CASE).containsMatchIn(text)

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
        val db = Room.databaseBuilder(applicationContext, AssistantDatabase::class.java, "assistant-assets.db").addMigrations(migration, trashMigration, trashTimestampMigration, splitOfficeMigration, sourceFolderMigration, imageLabelsMigration, imageDescriptionMigration).build()
        repository = AssetRepository(applicationContext, db.assetDao())
        handleSharedLink(intent)
        val cleanup = PeriodicWorkRequestBuilder<TrashCleanupWorker>(1, TimeUnit.DAYS).build()
        WorkManager.getInstance(applicationContext).enqueueUniquePeriodicWork("asset-trash-cleanup", ExistingPeriodicWorkPolicy.KEEP, cleanup)
        // Cancel any local image-inference work that may have been persisted by an older APK.
        ImageIndexScheduler.restart(applicationContext)
        setContent { MaterialTheme(colorScheme = lightColorScheme(primary = androidx.compose.ui.graphics.Color(0xFF535FD2), background = androidx.compose.ui.graphics.Color(0xFFF7F7FB))) { AssistantScreen(repository, categories) } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleSharedLink(intent)
    }

    private fun handleSharedLink(incoming: Intent?) {
        if (incoming?.action != Intent.ACTION_SEND) return
        val text = incoming.getStringExtra(Intent.EXTRA_TEXT)?.trim().orEmpty()
        val link = Regex("https?://\\S+", RegexOption.IGNORE_CASE).find(text)?.value?.trimEnd('.', ',', ')', '，', '。') ?: return
        lifecycleScope.launch { repository.saveCapturedLink(link) }
    }

    override fun onStart() {
        super.onStart()
        val observer = object : ContentObserver(mediaHandler) {
            override fun onChange(selfChange: Boolean, uri: Uri?) {
                mediaHandler.removeCallbacks(mediaRescan)
                mediaHandler.postDelayed(mediaRescan, 900)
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
private fun AssistantScreen(repository: AssetRepository, categories: List<AssetCategory?>) {
    val context = LocalContext.current
    var selected by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf<AssetCategory?>(null) }
    var page by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf("chat") }
    var openedFolder by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf<String?>(null) }
    var fileQuery by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf("") }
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
    val apiClient = remember { com.example.personalassistant.inference.CompatibleApiClient(context) }
    var apiProvider by remember { mutableStateOf(apiClient.provider()) }
    var apiBaseUrl by remember { mutableStateOf(apiClient.baseUrl()) }
    var apiModel by remember { mutableStateOf(apiClient.model()) }
    var apiKeyInput by remember { mutableStateOf("") }
    var apiStatus by remember { mutableStateOf("") }
    var apiBusy by remember { mutableStateOf(false) }
    val modelParameterPrefs = remember { context.getSharedPreferences("model_parameters", android.content.Context.MODE_PRIVATE) }
    // One-time migration for the previously over-restrictive sampler values. Keep subsequent
    // user adjustments untouched across launches and app upgrades.
    if (!modelParameterPrefs.getBoolean("balanced_preset_v1_applied", false)) {
        modelParameterPrefs.edit()
            .putFloat("temperature", 0.35f)
            .putFloat("top_p", 0.90f)
            .putInt("top_k", 40)
            .putFloat("min_p", 0.05f)
            .putFloat("typical_p", 1.0f)
            .putFloat("repeat_penalty", 1.08f)
            .putFloat("frequency_penalty", 0f)
            .putFloat("presence_penalty", 0f)
            .putInt("penalty_last_n", 64)
            .putInt("seed", 0)
            .putInt("max_tokens", 384)
            .putBoolean("balanced_preset_v1_applied", true)
            .commit()
    }
    var temperature by androidx.compose.runtime.saveable.rememberSaveable { mutableFloatStateOf(modelParameterPrefs.getFloat("temperature", 0.3f)) }
    var topP by androidx.compose.runtime.saveable.rememberSaveable { mutableFloatStateOf(modelParameterPrefs.getFloat("top_p", 0.95f)) }
    var responseBudget by androidx.compose.runtime.saveable.rememberSaveable { mutableIntStateOf(modelParameterPrefs.getInt("max_tokens", 384)) }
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
    var deepReasoning by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    var useLocalResourceSearch by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(modelParameterPrefs.getBoolean("use_resource_search", true)) }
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
    LaunchedEffect(temperature, topP, responseBudget, useLocalResourceSearch) {
        modelParameterPrefs.edit()
            .putFloat("temperature", temperature).putFloat("top_p", topP)
            .putInt("max_tokens", responseBudget).putBoolean("use_resource_search", useLocalResourceSearch).apply()
    }
    LaunchedEffect(Unit) { apiClient.setEnabled(true); ImageIndexScheduler.pause(context) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val uri = result.data?.data
        if (uri != null) scope.launch {
            val flags = result.data?.flags ?: Intent.FLAG_GRANT_READ_URI_PERMISSION
            val ok = repository.importDocument(uri, flags)
            status = if (ok) "文件已加入资源库" else "该文件已在资源库中"
            if (ok) ImageIndexScheduler.enqueue(context)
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
    fun sendMessage() {
        val message = query.trim()
        if (message.isBlank() || sending) return
        val previousConversation = chatMessages.toList()
        val recalledConversation = retrieveChatMemory(previousConversation, message)
        chatMessages.add(ChatMessage(message, fromUser = true))
        query = ""
        sending = true
        activeSendJob = scope.launch {
            try {
                // Resource lookup is a chat tool: invoke it when the request is about local files,
                // and carry the previous result set forward for follow-up questions.
                val previousAssets = if (useLocalResourceSearch) chatMessages.dropLast(1).lastOrNull { !it.fromUser && it.assets.isNotEmpty() }?.assets.orEmpty() else emptyList()
                val found = if (!useLocalResourceSearch) emptyList() else when {
                    likelyResourceRequest(message) -> repository.searchByMetadata(message)
                    previousAssets.isNotEmpty() && Regex("它|那个|这些|这几个|上面|刚才|哪个|里面|文件夹|详细", RegexOption.IGNORE_CASE).containsMatchIn(message) -> previousAssets
                    else -> emptyList()
                }
                val evidence = found.take(8).mapIndexed { index, asset ->
                    "${index + 1}. 文件名：${asset.userLabel ?: asset.displayName}；类型：${categoryLabel(asset.category)}；来源文件夹：${asset.sourceFolder ?: "未知"}；大小：${asset.sizeBytes} 字节；备注：${asset.note.ifBlank { "无" }}；图片解析：${asset.imageDescription.ifBlank { "无" }}"
                }.joinToString("\n")
                val apiHistory = previousConversation.takeLast(12).joinToString("\n") { item ->
                    val role = if (item.fromUser) "用户" else "助手"
                    "$role：${item.text.take(1600)}"
                }.takeLast(12_000)
                val depth = if (deepReasoning) "深入分析：先核对需求与资料，综合多条信息后给结论，指出不确定处。" else "常规回答：直接给出简洁结论和必要依据。"
                val prompt = buildString {
                    append(depth).append('\n')
                    if (apiHistory.isNotBlank()) append("当前会话最近聊天记录（仅本会话）：\n").append(apiHistory).append("\n")
                    if (recalledConversation.isNotBlank()) append("更早的相关聊天记忆：\n").append(recalledConversation).append("\n")
                    if (!useLocalResourceSearch) append("本轮已关闭本地资源库自动调用：不要搜索、引用或暗示已检查本机文件；如用户要找文件，说明可重新开启此开关或手动进入资源库。\n")
                    if (evidence.isNotBlank()) append("本地资源库搜索结果（仅文本元数据与已生成的图片描述，不含文件本体）：\n").append(evidence).append("\n请结合上下文回答；若用户在找文件，明确列出匹配文件，不要声称已读取其正文或看过未解析的媒体。\n")
                    append("当前用户消息：").append(message)
                }
                if (!apiClient.hasKey()) {
                    chatMessages.add(ChatMessage("${apiClient.provider().displayName} API 还没有配置密钥。点右上角设置，填写你自己的密钥后即可使用；本应用不会改用本地模型。", fromUser = false, assets = found))
                    return@launch
                }
                val replyIndex = chatMessages.size
                chatMessages.add(ChatMessage("正在请求 ${apiClient.provider().displayName} API…", fromUser = false, assets = found))
                val answer = apiClient.complete(prompt, responseBudget, temperature, topP, deepReasoning)
                chatMessages[replyIndex] = ChatMessage(answer, fromUser = false, assets = found)
            } catch (e: kotlinx.coroutines.CancellationException) {
                val pendingIndex = chatMessages.indexOfLast { !it.fromUser && it.text.startsWith("正在请求 ") && it.text.endsWith(" API…") }
                if (pendingIndex >= 0) chatMessages[pendingIndex] = ChatMessage("已停止本轮请求", fromUser = false)
                throw e
            } catch (e: Exception) {
                chatMessages.add(ChatMessage("${apiClient.provider().displayName} API 请求失败：${e.message ?: "请求失败"}。本轮没有回退到本地模型。", fromUser = false))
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
    fun goBack() {
        selectedIds = emptySet()
        page = when (page) { "folder" -> "browse"; "browse" -> "library"; else -> "chat" }
    }
    androidx.activity.compose.BackHandler(enabled = page != "chat") { goBack() }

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

    Scaffold(containerColor = MaterialTheme.colorScheme.background, snackbarHost = { SnackbarHost(snackbarHostState) }) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).padding(horizontal = 18.dp)) {
            if (page == "chat") {
            Row(Modifier.fillMaxWidth().padding(top = 14.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { showChatDrawer = true }) { Icon(Icons.Default.Menu, "聊天记录与新对话") }
            Column(Modifier.weight(1f)) {
                Text("个人 AI 助手", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                Text(if (apiClient.hasKey()) "${apiClient.provider().displayName} API · 密钥已保存" else "${apiClient.provider().displayName} API · 需要配置密钥", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
            }
            IconButton(onClick = { page = "library" }) { Icon(Icons.Default.FolderOpen, "打开资源库") }
            IconButton(onClick = { showApiDialog = true }) { Icon(Icons.Default.Settings, "AI API 设置") }
            }
            Row(Modifier.fillMaxWidth().padding(bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("悬浮采集", modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                SingleChoiceSegmentedButtonRow {
                    SegmentedButton(selected = captureEnabled, onClick = {
                        if (!android.provider.Settings.canDrawOverlays(context)) {
                            context.startActivity(Intent(android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}")))
                        } else {
                            context.startService(Intent(context, com.example.personalassistant.capture.FloatingAssistantService::class.java))
                            captureEnabled = true
                        }
                    }, shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2)) { Text("ON") }
                    SegmentedButton(selected = !captureEnabled, onClick = {
                        context.stopService(Intent(context, com.example.personalassistant.capture.FloatingAssistantService::class.java))
                        captureEnabled = false
                    }, shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2)) { Text("OFF") }
                }
            }
            Row(Modifier.fillMaxWidth().padding(bottom = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                SingleChoiceSegmentedButtonRow(Modifier.weight(1f)) {
                    SegmentedButton(selected = !deepReasoning, onClick = { deepReasoning = false }, shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2)) { Text("常规") }
                    SegmentedButton(selected = deepReasoning, onClick = { deepReasoning = true }, shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2)) { Text("深入") }
                }
                IconButton(onClick = {
                    fileQuery = ""
                    searchHistory = true
                    searchCategory = null
                    page = "search"
                }) {
                    Icon(Icons.Default.Search, "搜索聊天记录", tint = Color(0xFFD32F2F), modifier = Modifier.size(28.dp))
                }
            }
            Row(Modifier.fillMaxWidth().padding(bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("自动查本地资源", modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                Switch(checked = useLocalResourceSearch, onCheckedChange = { useLocalResourceSearch = it })
            }
            Card(shape = RoundedCornerShape(22.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface), modifier = Modifier.fillMaxWidth().weight(1f)) {
                Column(Modifier.fillMaxSize().padding(horizontal = 10.dp, vertical = 8.dp)) {
                    if (chatMessages.isEmpty()) {
                        Column(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.Center) {
                            Text("你好，有什么可以帮你？", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                            Text("可按文件名或备注查找本地资源。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                        }
                    } else {
                        LazyColumn(state = chatListState, modifier = Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp), contentPadding = PaddingValues(vertical = 4.dp)) {
                            items(chatMessages) { message ->
                                Card(colors = CardDefaults.cardColors(containerColor = if (message.fromUser) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant), shape = RoundedCornerShape(12.dp)) {
                                    Column(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 5.dp)) {
                                        Text(message.text, style = MaterialTheme.typography.bodySmall)
                                        message.assets.forEach { asset -> TextButton(onClick = { showAssetPreview(asset, message.assets, "本轮匹配") }, contentPadding = PaddingValues(horizontal = 2.dp, vertical = 0.dp)) { Text("${asset.userLabel ?: asset.displayName} · ${categoryLabel(asset.category)}", maxLines = 1) } }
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
                placeholder = { Text("输入消息；长内容点下方展开", maxLines = 1) },
                shape = RoundedCornerShape(18.dp),
                textStyle = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp),
                minLines = 1,
                maxLines = 2,
            )
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { pickDocument() }) { Icon(Icons.Default.AttachFile, "导入文件") }
                IconButton(onClick = { startVoiceInput { query = (query + " " + it).trim() } }) { Icon(Icons.Default.Mic, "语音输入") }
                TextButton(onClick = { composerExpanded = true }, modifier = Modifier.weight(1f)) { Text("展开输入") }
                IconButton(onClick = { if (sending) stopResponse() else sendMessage() }) {
                    Icon(if (sending) Icons.Default.StopCircle else Icons.AutoMirrored.Filled.Send, if (sending) "停止生成" else "发送")
                }
            }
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
                                modifier = Modifier.clickable { pendingChatJump = index; page = "chat" }
                            )
                        }
                    }
                } else {
                    LazyColumn(modifier = Modifier.weight(1f), contentPadding = PaddingValues(vertical = 8.dp)) {
                        items(results, key = { it.id }) { file ->
                            ListItem(
                                headlineContent = { Text(file.userLabel ?: file.displayName, maxLines = 2) },
                                supportingContent = { Text(file.sourceFolder ?: categoryLabel(file.category), maxLines = 1) },
                                leadingContent = { Icon(categoryIcon(file.category), null) },
                                modifier = Modifier.clickable { showAssetPreview(file, results, "搜索结果") }
                            )
                        }
                    }
                }
            } else if (page == "library") {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { pickDocument() }) { Icon(Icons.Default.AttachFile, "导入文件") }
                    IconButton(onClick = { fileQuery = ""; searchHistory = false; searchCategory = null; page = "search" }) { Icon(Icons.Default.Search, "搜索资源库") }
                    IconButton(onClick = { page = "trash" }) { Icon(Icons.Default.Delete, "回收站") }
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
                        Card(onClick = { selected = category; page = "browse" }, modifier = Modifier.fillMaxWidth()) {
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
                        Card(onClick = { openedFolder = folder; page = "folder" }, modifier = Modifier.fillMaxWidth()) {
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
                            placeholder = { Text("在这里完整编辑你的消息…") },
                            shape = RoundedCornerShape(18.dp),
                            textStyle = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp),
                            minLines = 1,
                            maxLines = 40,
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { pickDocument() }) { Icon(Icons.Default.AttachFile, "导入文件") }
                    IconButton(onClick = { startVoiceInput { query = (query + " " + it).trim() } }) { Icon(Icons.Default.Mic, "语音输入") }
                    Text("${query.length} 字", modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    FilledTonalButton(onClick = {
                        if (sending) stopResponse()
                        else if (query.isNotBlank()) { composerExpanded = false; sendMessage() }
                    }, enabled = sending || query.isNotBlank()) {
                        Icon(if (sending) Icons.Default.StopCircle else Icons.AutoMirrored.Filled.Send, null)
                        Spacer(Modifier.width(6.dp))
                        Text(if (sending) "停止生成" else "发送")
                    }
                }
            }
        }
    }
    if (showApiDialog) Dialog(
        onDismissRequest = { if (!apiBusy) showApiDialog = false },
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        var apiProviderMenu by remember { mutableStateOf(false) }
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("AI API 设置", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                        Text("DeepSeek / Gemini · HTTPS", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    TextButton(enabled = !apiBusy, onClick = { showApiDialog = false }) { Text("关闭") }
                }
                HorizontalDivider()
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedButton(modifier = Modifier.weight(1f), enabled = !apiBusy, onClick = {
                        try {
                            require(apiBaseUrl.startsWith("https://", ignoreCase = true)) { "API 地址必须使用 HTTPS" }
                            require(apiModel.isNotBlank()) { "请填写模型名称" }
                            apiClient.setConfig(apiBaseUrl, apiModel)
                            apiClient.setEnabled(true)
                            if (apiKeyInput.isNotBlank()) apiClient.saveKey(apiKeyInput, apiProvider)
                            apiKeyInput = ""
                            apiStatus = "设置已保存；聊天只使用此 API，不会回退到本地模型"
                        } catch (e: Exception) { apiStatus = e.message ?: "保存失败" }
                    }) { Text("保存") }
                    FilledTonalButton(modifier = Modifier.weight(1f), enabled = !apiBusy, onClick = {
                        if (!apiClient.hasKey(apiProvider) && apiKeyInput.isBlank()) {
                            apiStatus = "还没有 ${apiProvider.displayName} API 密钥。请在下方填写自己的密钥；测试不会发送请求。"
                        } else {
                            apiBusy = true
                            apiStatus = "正在发送一条最小测试请求…"
                            scope.launch {
                                try {
                                    require(apiBaseUrl.startsWith("https://", ignoreCase = true)) { "API 地址必须使用 HTTPS" }
                                    require(apiModel.isNotBlank()) { "请填写模型名称" }
                                    apiClient.setConfig(apiBaseUrl, apiModel)
                                    apiClient.setEnabled(true)
                                    if (apiKeyInput.isNotBlank()) apiClient.saveKey(apiKeyInput, apiProvider)
                                    apiKeyInput = ""
                                    apiStatus = "连接成功：${apiClient.complete("只回复：连接成功", 16, temperature, topP, false).take(100)}"
                                } catch (e: Exception) { apiStatus = e.message ?: "连接测试失败" }
                                finally { apiBusy = false }
                            }
                        }
                    }) { Text(if (apiBusy) "测试中…" else "测试连接") }
                }
                if (apiStatus.isNotBlank()) Text(apiStatus, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp), color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodySmall)
                HorizontalDivider()
                Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(18.dp)) {
                    Text("聊天始终通过这里配置的云端 API 生成回答；本机模型不会加载或作为备用。对话历史与本地资源库命中的文字信息可随请求发送，原始文件和照片不会自动上传。", style = MaterialTheme.typography.bodyMedium)
                    ExposedDropdownMenuBox(
                        expanded = apiProviderMenu,
                        onExpandedChange = { apiProviderMenu = !apiProviderMenu },
                        modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                    ) {
                        OutlinedTextField(
                            value = apiProvider.displayName,
                            onValueChange = {},
                            readOnly = true,
                            label = { Text("API 服务") },
                            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = apiProviderMenu) },
                            modifier = Modifier.menuAnchor().fillMaxWidth(),
                        )
                        ExposedDropdownMenu(expanded = apiProviderMenu, onDismissRequest = { apiProviderMenu = false }) {
                            com.example.personalassistant.inference.ApiProvider.entries.forEach { option ->
                                DropdownMenuItem(
                                    text = { Text(option.displayName) },
                                    onClick = {
                                        apiProviderMenu = false
                                        apiClient.selectProvider(option)
                                        apiProvider = option
                                        apiBaseUrl = apiClient.baseUrl()
                                        apiModel = apiClient.model()
                                        apiKeyInput = ""
                                        apiStatus = "已切换到 ${option.displayName}；密钥分开加密保存，请填写该平台自己的密钥。"
                                    },
                                )
                            }
                        }
                    }
                    OutlinedTextField(apiBaseUrl, { apiBaseUrl = it }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp), singleLine = true, label = { Text("API 地址") }, supportingText = { Text("默认：${apiProvider.defaultBaseUrl}") })
                    OutlinedTextField(apiModel, { apiModel = it }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp), singleLine = true, label = { Text("模型名称") }, supportingText = { Text("默认：${apiProvider.defaultModel}") })
                    OutlinedTextField(
                        apiKeyInput, { apiKeyInput = it }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp), singleLine = true,
                        label = { Text(if (apiClient.hasKey(apiProvider)) "${apiProvider.displayName} API 密钥（已保存；留空保持原值）" else "${apiProvider.displayName} API 密钥") },
                        visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
                    )
                    HorizontalDivider(Modifier.padding(vertical = 12.dp))
                    Text("本轮回答上限：$responseBudget tokens", style = MaterialTheme.typography.bodySmall)
                    Slider(value = responseBudget.toFloat(), onValueChange = { responseBudget = ((it / 64f).toInt() * 64).coerceIn(64, 8192) }, valueRange = 64f..8192f, steps = 126)
                    Text("温度：${"%.2f".format(temperature)}", style = MaterialTheme.typography.bodySmall)
                    Slider(value = temperature, onValueChange = { temperature = it }, valueRange = 0f..2f)
                    Text("Top‑P：${"%.2f".format(topP)}", style = MaterialTheme.typography.bodySmall)
                    Slider(value = topP, onValueChange = { topP = it }, valueRange = 0f..1f)
                    Text(if (deepReasoning && apiProvider == com.example.personalassistant.inference.ApiProvider.DEEPSEEK) "深入模式会打开 DeepSeek 思考模式；服务端可能忽略温度和 Top‑P。Gemini 当前使用其原生 generateContent 接口。" else "请求会发送温度和 Top‑P；是否生效取决于所选 API 和模型。Gemini 使用原生 generateContent 接口。", modifier = Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text("不同平台的密钥使用 Android Keystore 分开加密保存。请填写你自己在对应平台创建的密钥；免费额度、模型和参数支持由平台决定。", modifier = Modifier.padding(top = 10.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text("填好密钥后点上方‘测试连接’。", modifier = Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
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
private fun AssetThumbnail(asset: Asset, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val bitmap by produceState<Bitmap?>(initialValue = null, asset.uri) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                val uri = Uri.parse(asset.uri)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) context.contentResolver.loadThumbnail(uri, Size(512, 512), CancellationSignal())
                else if (asset.category == AssetCategory.IMAGE.name) {
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
                    val sample = (maxOf(bounds.outWidth, bounds.outHeight) / 512).coerceAtLeast(1)
                    val options = BitmapFactory.Options().apply { inSampleSize = sample }
                    context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
                } else null
            }.getOrNull()
        }
    }
    Box(modifier.background(MaterialTheme.colorScheme.surfaceVariant), contentAlignment = Alignment.Center) {
        if (bitmap != null) androidx.compose.foundation.Image(bitmap!!.asImageBitmap(), contentDescription = asset.userLabel ?: asset.displayName, modifier = Modifier.fillMaxSize(), contentScale = androidx.compose.ui.layout.ContentScale.Crop)
        else Icon(categoryIcon(asset.category), null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(42.dp))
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
    val pager = rememberPagerState(initialPage = assets.indexOfFirst { it.id == initial.id }.coerceAtLeast(0)) { assets.size }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            VerticalPager(state = pager, modifier = Modifier.fillMaxSize(), key = { assets[it].id }) { index ->
                val asset = assets[index]
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    when (asset.category) {
                        AssetCategory.IMAGE.name -> ClearImagePreview(asset, Modifier.fillMaxSize())
                        AssetCategory.VIDEO.name -> VideoPreview(
                            asset.uri,
                            modifier = Modifier.fillMaxWidth(0.96f).aspectRatio(16f / 9f),
                            shouldPlay = pager.currentPage == index,
                        )
                        AssetCategory.AUDIO.name -> AudioPreview(asset.uri)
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
            Row(
                Modifier.fillMaxWidth().align(Alignment.TopCenter).statusBarsPadding()
                    .background(Color.Black.copy(alpha = .68f)).padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(onClick = onClose) { Text("返回", color = Color.White) }
                Text("$scopeLabel · ${pager.currentPage + 1} / ${assets.size}", color = Color.White, modifier = Modifier.weight(1f), maxLines = 1)
            }
            val current = assets.getOrNull(pager.currentPage)
            if (current != null) {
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
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            VerticalPager(state = pager, modifier = Modifier.fillMaxSize(), key = { photos[it].id }) { index ->
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    ClearImagePreview(photos[index], Modifier.fillMaxSize())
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
private fun ClearImagePreview(asset: Asset, modifier: Modifier) {
    val resolver = LocalContext.current.contentResolver
    val bitmap by produceState<Bitmap?>(null, asset.uri) {
        value = withContext(Dispatchers.IO) {
            val uri = Uri.parse(asset.uri)
            runCatching {
                val maxEdge = 4096
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    android.graphics.ImageDecoder.decodeBitmap(android.graphics.ImageDecoder.createSource(resolver, uri)) { decoder, info, _ ->
                        val size = info.size
                        val scale = minOf(1f, maxEdge.toFloat() / maxOf(size.width, size.height))
                        decoder.setTargetSize((size.width * scale).toInt().coerceAtLeast(1), (size.height * scale).toInt().coerceAtLeast(1))
                    }
                } else {
                    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
                    options.inJustDecodeBounds = false
                    options.inSampleSize = 1
                    while (maxOf(options.outWidth, options.outHeight) / options.inSampleSize > maxEdge) {
                        options.inSampleSize *= 2
                    }
                    resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
                }
            }.getOrNull()
        }
    }
    val loaded = bitmap
    if (loaded == null) {
        Text("正在读取图片，或原文件无法访问", color = Color.White)
    } else {
        androidx.compose.foundation.Image(
            bitmap = loaded.asImageBitmap(),
            contentDescription = asset.userLabel ?: asset.displayName,
            modifier = modifier,
            contentScale = androidx.compose.ui.layout.ContentScale.Fit
        )
    }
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
            setVideoURI(Uri.parse(uri))
            setOnPreparedListener { if (shouldPlay) start() }
            videoView = this
        }
    }, modifier = modifier)
    LaunchedEffect(shouldPlay) {
        videoView?.let { view -> if (shouldPlay) view.start() else view.pause() }
    }
    DisposableEffect(uri) { onDispose { videoView?.stopPlayback() } }
}

@Composable
private fun AudioPreview(uri: String) {
    val context = LocalContext.current
    var player by remember(uri) { mutableStateOf<MediaPlayer?>(null) }
    var prepared by remember(uri) { mutableStateOf(false) }
    var playing by remember(uri) { mutableStateOf(false) }
    var failed by remember(uri) { mutableStateOf(false) }
    DisposableEffect(uri) {
        val mediaPlayer = MediaPlayer()
        player = mediaPlayer
        mediaPlayer.setOnPreparedListener { prepared = true }
        mediaPlayer.setOnCompletionListener { playing = false; runCatching { mediaPlayer.seekTo(0) } }
        mediaPlayer.setOnErrorListener { _, _, _ -> failed = true; playing = false; true }
        try { mediaPlayer.setDataSource(context, Uri.parse(uri)); mediaPlayer.prepareAsync() } catch (_: Exception) { failed = true }
        onDispose { runCatching { mediaPlayer.release() }; player = null }
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Icon(Icons.Default.AudioFile, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(34.dp))
        Button(onClick = { if (playing) player?.pause() else player?.start(); playing = !playing }, enabled = prepared && !failed) { Text(if (playing) "暂停" else "播放") }
        if (!prepared && !failed) CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
        if (failed) Text("此音频无法在应用内播放", style = MaterialTheme.typography.bodySmall)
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



