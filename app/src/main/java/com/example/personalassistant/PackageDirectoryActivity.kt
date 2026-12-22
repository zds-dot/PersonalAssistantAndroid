package com.example.personalassistant

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal const val PACKAGE_PROJECT_ID = "package_project_id"
internal const val PACKAGE_VIDEO_PLATFORM = "package_video_platform"
internal const val PACKAGE_VIDEO_FOLDER = "package_video_folder"
private const val LEGACY_PROJECT = "legacy"

internal fun packageCanvasPreferences(context: Context, projectId: String?) =
    context.getSharedPreferences(
        if (projectId == null || projectId == LEGACY_PROJECT) "package_canvas" else "package_canvas_$projectId",
        Context.MODE_PRIVATE,
    )

private val unassignedPackagePlatforms = setOf(null, "其他", "其他平台", "无来源链接")
internal const val PACKAGE_SELF_CREATED = "自建"

internal data class PackageProject(val id: String, val name: String, val folderId: String? = null, val platform: String? = null,
    val sourceUrl: String? = null, val replacedVersion: Boolean = false, val trashedAt: Long = 0L)
internal fun PackageProject.displayPlatform() = platform.takeUnless { it in unassignedPackagePlatforms }

internal data class PackageFolder(val id: String, val name: String, val parentId: String? = null)

internal fun packagePlatformForUrl(url: String): String? {
    val host = runCatching { Uri.parse(url).host?.lowercase().orEmpty() }.getOrDefault("")
    if (host.isBlank()) return null
    return when {
        host == "douyin.com" || host.endsWith(".douyin.com") || host == "iesdouyin.com" || host.endsWith(".iesdouyin.com") -> "抖音"
        host == "bilibili.com" || host.endsWith(".bilibili.com") || host == "b23.tv" -> "哔哩哔哩"
        host == "kuaishou.com" || host.endsWith(".kuaishou.com") || host == "gifshow.com" || host.endsWith(".gifshow.com") -> "快手"
        host == "zhihu.com" || host.endsWith(".zhihu.com") -> "知乎"
        host == "weibo.com" || host.endsWith(".weibo.com") -> "微博"
        host == "twitter.com" || host.endsWith(".twitter.com") || host == "x.com" || host.endsWith(".x.com") -> "X / Twitter"
        host == "youtube.com" || host.endsWith(".youtube.com") || host == "youtu.be" -> "YouTube"
        host == "onedrive.live.com" || host.endsWith(".onedrive.live.com") || host == "1drv.ms" -> "OneDrive"
        else -> host.removePrefix("www.").removePrefix("m.").removePrefix("mobile.")
    }
}

private val packageDirectoryLock = Any()

internal fun packageLinkKey(url: String): String? = runCatching {
    val uri = Uri.parse(url.trim()).normalizeScheme()
    val host = uri.host?.lowercase() ?: return@runCatching null
    val scheme = uri.scheme?.takeIf { it == "http" || it == "https" } ?: return@runCatching null
    val port = uri.port.takeUnless { it == -1 || (scheme == "http" && it == 80) || (scheme == "https" && it == 443) }
    uri.buildUpon().encodedAuthority(host + (port?.let { ":$it" } ?: ""))
        .encodedPath(uri.encodedPath.orEmpty().ifEmpty { "/" }).build().toString()
}.getOrNull()

internal data class PackageSearchHit(val project: PackageProject, val snippet: String)

internal class PackageDirectory(private val context: Context) {
    suspend fun searchContent(query: String, textOnly: Boolean): List<PackageSearchHit> = withContext(Dispatchers.IO) {
        read().flatMap { project ->
            val fields = mutableListOf(project.name)
            if (!textOnly) fields.addAll(listOfNotNull(project.platform, project.sourceUrl))
            val pages = runCatching {
                JSONArray(packageCanvasPreferences(context, project.id).getString("cards", "[]"))
            }.getOrElse { JSONArray() }
            for (pageIndex in 0 until pages.length()) {
                val page = pages.optJSONArray(pageIndex) ?: continue
                for (index in 0 until page.length()) {
                    val card = page.optJSONObject(index) ?: continue
                    val kind = card.optString("kind")
                    if (kind == "text" || !textOnly && kind == "link") fields.add(card.optString("value"))
                    listOf("searchableText", "visualDescription", "imageDescription", "visionLabels").forEach { key ->
                        if (!textOnly || kind == "text") fields.add(card.optString(key))
                    }
                }
            }
            fields.add(packageCanvasPreferences(context, project.id).getString("capture_text_index", "").orEmpty())
            if (!textOnly) {
                val indexed = runCatching {
                    JSONArray(packageCanvasPreferences(context, project.id).getString("capture_media_index", "[]"))
                }.getOrElse { JSONArray() }
                for (index in 0 until indexed.length()) fields.add(indexed.optString(index))
            }
            fields.distinct().flatMap { field ->
                literalSearchExcerpts(field, query).map { PackageSearchHit(project, it) }
            }
        }
    }

    private val preferences = context.getSharedPreferences("package_directory", Context.MODE_PRIVATE)
    private val legacy = packageCanvasPreferences(context, LEGACY_PROJECT)

    fun read(): List<PackageProject> {
        val stored = preferences.getString("projects", null)
        val projects = if (stored != null) {
            val array = JSONArray(stored)
            List(array.length()) { index ->
                val item = array.getJSONObject(index)
                PackageProject(item.getString("id"), item.getString("name"), item.optString("folderId").takeIf { it.isNotBlank() },
                    item.optString("platform").takeIf { it.isNotBlank() },
                    item.optString("sourceUrl").takeIf { it.isNotBlank() }, item.optBoolean("replacedVersion"), item.optLong("trashedAt"))
            }
        } else if (legacy.contains("cards")) listOf(PackageProject(LEGACY_PROJECT, "原有画布")) else emptyList()
        return projects
    }

    suspend fun classify(project: PackageProject): PackageProject = withContext(Dispatchers.IO) {
        if (project.platform !in unassignedPackagePlatforms) return@withContext project
        val source = project.sourceUrl ?: firstCanvasLink(project.id)
        project.copy(platform = source?.let(::packagePlatformForUrl) ?: "无来源链接")
    }

    private fun firstCanvasLink(id: String): String? = runCatching {
            val pages = JSONArray(packageCanvasPreferences(context, id).getString("cards", "[]"))
            (0 until pages.length()).asSequence().mapNotNull { pages.optJSONArray(it) }
                .flatMap { page -> (0 until page.length()).asSequence().mapNotNull { page.optJSONObject(it) } }
                .filter { it.optString("kind") == "link" }
                .map { it.optString("value") }.firstOrNull { packageLinkKey(it) != null }
    }.getOrNull()

    fun readFolders(): List<PackageFolder> {
        val array = JSONArray(preferences.getString("folders", "[]"))
        return List(array.length()) { index ->
            val item = array.getJSONObject(index)
            PackageFolder(item.getString("id"), item.getString("name"), item.optString("parentId").takeIf { it.isNotBlank() })
        }
    }

    fun readTrash(): List<PackageProject> {
        val array = JSONArray(preferences.getString("trash_projects", "[]"))
        return List(array.length()) { index ->
            val item = array.getJSONObject(index)
            PackageProject(item.getString("id"), item.getString("name"),
                item.optString("folderId").takeIf { it.isNotBlank() }, item.optString("platform").takeIf { it.isNotBlank() },
                    item.optString("sourceUrl").takeIf { it.isNotBlank() }, item.optBoolean("replacedVersion"), item.optLong("trashedAt"))
        }
    }

    fun saveCapture(project: PackageProject) = synchronized(packageDirectoryLock) {
        val active = read()
        val source = project.sourceUrl?.let(::packageLinkKey)
        val older = if (source == null) emptyList() else active.filter { item ->
            !item.replacedVersion && item.platform != PACKAGE_SELF_CREATED &&
                (item.sourceUrl ?: firstCanvasLink(item.id))?.let(::packageLinkKey) == source
        }
        val previous = older.lastOrNull()
        val updated = if (previous == null) project else project.copy(name = previous.name, folderId = previous.folderId)
        saveProjectLists(listOf(updated) + (active - older.toSet()), readTrash() + older.map { it.copy(replacedVersion = true, trashedAt = System.currentTimeMillis()) })
        updated.name
    }

    fun moveToTrash(ids: List<String>) = synchronized(packageDirectoryLock) {
        val active = read()
        val removed = active.filter { it.id in ids }
        saveProjectLists(active - removed.toSet(), readTrash().filterNot { it.id in ids } + removed.map { it.copy(trashedAt = System.currentTimeMillis()) })
    }

    fun restoreFromTrash(id: String) = synchronized(packageDirectoryLock) {
        val trash = readTrash()
        val restoring = trash.firstOrNull { it.id == id } ?: return@synchronized
        val active = read()
        val reservedNames = active.map { it.name }.toSet()
        val restored = if (restoring.replacedVersion || restoring.name in reservedNames) {
            val base = "${restoring.name}（恢复）"
            val name = generateSequence(1) { it + 1 }
                .map { if (it == 1) base else "$base $it" }.first { it !in reservedNames }
            restoring.copy(name = name)
        } else restoring
        saveProjectLists(active.filterNot { it.id == id } + restored.copy(trashedAt = 0L), trash.filterNot { it.id == id })
    }

    private fun saveProjectLists(active: List<PackageProject>, trash: List<PackageProject>) {
        preferences.edit().putString("projects", encodeProjects(active))
            .putString("trash_projects", encodeProjects(trash)).apply()
    }

    fun cleanupExpiredTrash() = synchronized(packageDirectoryLock) {
        val now = System.currentTimeMillis()
        val stored = readTrash()
        val trash = stored.map { if (it.trashedAt == 0L) it.copy(trashedAt = now) else it }
        val expired = trash.filter { it.trashedAt <= now - TRASH_RETENTION_MS }
        if (expired.isNotEmpty() || trash != stored) saveTrash(trash - expired.toSet())
        removeContents(expired)
    }

    fun deleteFromTrash(id: String) = synchronized(packageDirectoryLock) {
        val item = readTrash().firstOrNull { it.id == id } ?: return@synchronized
        removeContents(listOf(item))
        saveTrash(readTrash().filterNot { it.id == id })
    }

    fun reparentTrashProjects(folderId: String, parentId: String?) {
        saveTrash(readTrash().map { if (it.folderId == folderId) it.copy(folderId = parentId) else it })
    }

    private fun saveTrash(items: List<PackageProject>) {
        preferences.edit().putString("trash_projects", encodeProjects(items)).apply()
    }

    private fun encodeProjects(items: List<PackageProject>): String = JSONArray().apply {
        items.forEach { item ->
            put(JSONObject().put("id", item.id).put("name", item.name)
                .put("folderId", item.folderId.orEmpty()).put("platform", item.platform.orEmpty())
                .put("sourceUrl", item.sourceUrl.orEmpty()).put("replacedVersion", item.replacedVersion).put("trashedAt", item.trashedAt))
        }
    }.toString()

    fun removeContents(projects: List<PackageProject>) {
        projects.forEach {
            packageCanvasPreferences(context, it.id).edit().clear().apply()
            if (it.id != LEGACY_PROJECT) context.filesDir.resolve("capture-packages").resolve(it.id).deleteRecursively()
        }
    }

    fun save(projects: List<PackageProject>) = synchronized(packageDirectoryLock) {
        preferences.edit().putString("projects", encodeProjects(projects)).apply()
    }

    fun saveFolders(folders: List<PackageFolder>) {
        val array = JSONArray()
        folders.forEach { folder ->
            array.put(JSONObject().put("id", folder.id).put("name", folder.name).put("parentId", folder.parentId.orEmpty()))
        }
        preferences.edit().putString("folders", array.toString()).apply()
    }
}

class PackageDirectoryActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        applyVisualSystemBars(window, isRedThemeEnabled(this))
        val directory = PackageDirectory(this)
        setContent { AppVisualTheme(isRedThemeEnabled(this@PackageDirectoryActivity)) { DirectoryScreen(directory, ::finish) } }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun DirectoryScreen(directory: PackageDirectory, back: () -> Unit) {
    val context = LocalContext.current
    var projects by remember { mutableStateOf(directory.read()) }
    var folders by remember { mutableStateOf(directory.readFolders()) }
    var trashProjects by remember { mutableStateOf(directory.readTrash()) }
    var currentFolderId by rememberSaveable { mutableStateOf<String?>(null) }
    var currentPlatform by rememberSaveable { mutableStateOf<String?>(null) }
    androidx.compose.runtime.DisposableEffect(context, directory) {
        val owner = context as ComponentActivity
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                projects = directory.read()
                folders = directory.readFolders()
                trashProjects = directory.readTrash()
            }
        }
        owner.lifecycle.addObserver(observer)
        val prefs = context.getSharedPreferences("package_directory", Context.MODE_PRIVATE)
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == "projects" || key == "trash_projects") {
                projects = directory.read()
                trashProjects = directory.readTrash()
            }
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose {
            prefs.unregisterOnSharedPreferenceChangeListener(listener)
            owner.lifecycle.removeObserver(observer)
        }
    }
    var selectedIds by rememberSaveable { mutableStateOf(emptyList<String>()) }
    var selecting by rememberSaveable { mutableStateOf(false) }
    var pendingDelete by rememberSaveable { mutableStateOf(emptyList<String>()) }
    var editing by rememberSaveable { mutableStateOf<String?>(null) }
    var editingFolder by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingFolderDelete by rememberSaveable { mutableStateOf<String?>(null) }
    var moving by rememberSaveable { mutableStateOf(false) }
    var classifying by rememberSaveable { mutableStateOf(false) }
    var name by rememberSaveable { mutableStateOf("") }
    var thumbnailView by rememberSaveable { mutableStateOf(true) }
    val platforms = (projects.mapNotNull { it.displayPlatform() }.filterNot { it == PACKAGE_SELF_CREATED }.distinct().sorted()
        + listOf(PACKAGE_SELF_CREATED))
    val pendingClassificationCount = projects.count { it.platform in unassignedPackagePlatforms && it.platform != "无来源链接" }
    val classifiedCount = projects.size - pendingClassificationCount
    val classificationPercent = if (projects.isEmpty()) 100 else classifiedCount * 100 / projects.size
    val scope = rememberCoroutineScope()
    val visibleFolders = if (currentPlatform == null) folders.filter { it.parentId == currentFolderId } else emptyList()
    val visibleProjects = if (currentPlatform != null) projects.filter { it.displayPlatform() == currentPlatform }
        else projects.filter { it.folderId == currentFolderId }
    val currentFolder = folders.firstOrNull { it.id == currentFolderId }
    val grid = rememberLazyGridState()
    val list = rememberLazyListState()
    val feedback = LocalHapticFeedback.current
    val dragSelection = Modifier.pointerInput(currentFolderId, thumbnailView, visibleFolders, visibleProjects) {
        fun hit(x: Float, y: Float): Int? {
            val index = if (thumbnailView) {
                grid.layoutInfo.visibleItemsInfo.firstOrNull {
                    x >= it.offset.x && x < it.offset.x + it.size.width &&
                        y >= it.offset.y && y < it.offset.y + it.size.height
                }?.index
            } else {
                list.layoutInfo.visibleItemsInfo.firstOrNull {
                    y >= it.offset && y < it.offset + it.size
                }?.index
            }
            return index?.minus(visibleFolders.size)?.takeIf { it in visibleProjects.indices }
        }
        var anchor = -1
        var last = -1
        var removing = false
        val selection = linkedSetOf<String>()
        fun extend(end: Int) {
            if (anchor < 0 || last == end) return
            val start = if (last < 0) anchor else last
            for (index in minOf(start, end)..maxOf(start, end)) {
                val id = visibleProjects[index].id
                if (removing) selection.remove(id) else selection.add(id)
            }
            last = end
            selectedIds = selection.toList()
        }
        detectDragGesturesAfterLongPress(
            onDragStart = { point ->
                anchor = hit(point.x, point.y) ?: -1
                if (anchor >= 0) {
                    selection.clear()
                    selection.addAll(selectedIds)
                    removing = visibleProjects[anchor].id in selection
                    last = -1
                    selecting = true
                    extend(anchor)
                    feedback.performHapticFeedback(HapticFeedbackType.LongPress)
                }
            },
            onDrag = { change, _ ->
                hit(change.position.x, change.position.y)?.let { extend(it) }
            }
        )
    }

    fun open(project: PackageProject) {
        context.startActivity(Intent(context, PackageCanvasActivity::class.java)
            .putExtra(PACKAGE_PROJECT_ID, project.id)
            .putExtra(PACKAGE_VIDEO_PLATFORM, currentPlatform)
            .putExtra(PACKAGE_VIDEO_FOLDER, currentFolderId))
    }

    fun clearSelection() {
        selecting = false
        selectedIds = emptyList()
    }

    fun toggle(id: String) {
        selectedIds = if (id in selectedIds) selectedIds - id else selectedIds + id
    }

    BackHandler(selecting || currentFolderId != null || currentPlatform != null) {
        if (selecting) clearSelection()
        else if (currentPlatform != null) currentPlatform = null
        else currentFolderId = currentFolder?.parentId
    }
    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 16.dp)) {
            Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = {
                    if (selecting) clearSelection()
                    else if (currentPlatform != null) currentPlatform = null
                    else if (currentFolderId != null) currentFolderId = currentFolder?.parentId
                    else back()
                }) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, if (selecting) "退出多选" else if (currentFolderId != null) "返回上级文件夹" else "返回资源库")
                }
        Text(if (selecting) "已选 ${selectedIds.size} 项" else currentPlatform ?: currentFolder?.name ?: "打包库",
                    Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                if (selecting) {
                    TextButton(onClick = {
                        selectedIds = if (selectedIds.size == visibleProjects.size) emptyList() else visibleProjects.map { it.id }
                    }) { Text(if (selectedIds.size == visibleProjects.size) "取消全选" else "全选") }
                    TextButton(enabled = selectedIds.isNotEmpty(), onClick = { moving = true }) { Text("移动") }
                    TextButton(enabled = selectedIds.isNotEmpty(), onClick = { pendingDelete = selectedIds }) {
                        Text("删除")
                    }
                } else {
                    TextButton(enabled = !classifying && pendingClassificationCount > 0, onClick = {
                        scope.launch {
                            classifying = true
                            val todo = projects.filter { it.platform in unassignedPackagePlatforms && it.platform != "无来源链接" }
                            todo.forEach { project ->
                                val result = directory.classify(project)
                                projects = projects.map { if (it.id == project.id) it.copy(platform = result.platform) else it }
                                directory.save(projects)
                            }
                            classifying = false
                        }
                    }) { Text(if (classifying) "分类中 $classificationPercent%" else "全部分类 $classificationPercent%") }
                    TextButton(onClick = { name = ""; editingFolder = "" }) { Text("新建文件夹") }
                    TextButton(onClick = { name = ""; editing = "" }) { Text("新建项目") }
                }
            }
                if (visibleProjects.isEmpty() && visibleFolders.isEmpty() && platforms.isEmpty()) {
                Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                    Text(if (currentFolderId == null) "还没有内容，可新建文件夹或打包项目" else "这个文件夹还是空的",
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            } else if (thumbnailView) {
                LazyVerticalGrid(
                    state = grid,
                    columns = GridCells.Adaptive(minSize = 160.dp),
                    modifier = Modifier.fillMaxWidth().weight(1f).then(dragSelection),
                    contentPadding = PaddingValues(vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (currentFolderId == null && currentPlatform == null && platforms.isNotEmpty()) {
                        gridItems(platforms, key = { "platform-$it" }) { platform ->
                            PlatformCategoryTile(platform, projects.count { it.displayPlatform() == platform },
                                onOpen = { currentPlatform = platform })
                        }
                        item(span = { GridItemSpan(maxLineSpan) }, key = "platform-divider") {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                androidx.compose.material3.HorizontalDivider(Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.error)
                            }
                        }
                    }
                    gridItems(visibleFolders, key = { "folder-${it.id}" }) { folder ->
                        PackageFolderTile(folder, folders.count { it.parentId == folder.id } + projects.count { it.folderId == folder.id },
                            onOpen = { currentFolderId = folder.id },
                            onRename = { name = folder.name; editingFolder = folder.id },
                            onDelete = { pendingFolderDelete = folder.id })
                    }
                    gridItems(visibleProjects, key = { "project-${it.id}" }) { project ->
                        ProjectTile(project, directory, selecting, project.id in selectedIds,
                            onOpen = { if (selecting) toggle(project.id) else open(project) },
                            onRename = { name = project.name; editing = project.id },
                            onDelete = { pendingDelete = listOf(project.id) },
                            onCheck = { toggle(project.id) })
                    }
                }
            } else {
                LazyColumn(
                    state = list,
                    modifier = Modifier.fillMaxWidth().weight(1f).then(dragSelection),
                    contentPadding = PaddingValues(vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (currentFolderId == null && currentPlatform == null && platforms.isNotEmpty()) {
                        items(platforms, key = { "platform-$it" }) { platform ->
                            PlatformCategoryRow(platform, projects.count { it.displayPlatform() == platform },
                                onOpen = { currentPlatform = platform })
                        }
                        item(key = "platform-divider") {
                            androidx.compose.material3.HorizontalDivider(Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.error)
                        }
                    }
                    items(visibleFolders, key = { "folder-${it.id}" }) { folder ->
                        PackageFolderRow(folder, folders.count { it.parentId == folder.id } + projects.count { it.folderId == folder.id },
                            onOpen = { currentFolderId = folder.id },
                            onRename = { name = folder.name; editingFolder = folder.id },
                            onDelete = { pendingFolderDelete = folder.id })
                    }
                    items(visibleProjects, key = { "project-${it.id}" }) { project ->
                        ProjectRow(project, selecting, project.id in selectedIds,
                            onOpen = { if (selecting) toggle(project.id) else open(project) },
                            onRename = { name = project.name; editing = project.id },
                            onDelete = { pendingDelete = listOf(project.id) },
                            onCheck = { toggle(project.id) })
                    }
                }
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { thumbnailView = !thumbnailView }) {
                    Text(if (thumbnailView) "切换列表" else "切换缩略图")
                }
                Spacer(Modifier.weight(1f))
                var showTrash by rememberSaveable { mutableStateOf(false) }
                TextButton(onClick = { trashProjects = directory.readTrash(); showTrash = true }) {
                    Text("回收站 ${trashProjects.size}")
                }
                if (showTrash) AlertDialog(
                    onDismissRequest = { showTrash = false },
                    title = { Text("打包库回收站") },
                    text = {
                        if (trashProjects.isEmpty()) Text("回收站是空的")
                        else LazyColumn(Modifier.heightIn(max = 360.dp)) {
                            items(trashProjects, key = { "trash-${it.id}" }) { item ->
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                    Text(item.name, Modifier.weight(1f), maxLines = 1)
                                    TextButton(onClick = {
                                        directory.restoreFromTrash(item.id)
                                        projects = directory.read()
                                        trashProjects = directory.readTrash()
                                    }) { Text("恢复") }
                                    TextButton(onClick = {
                                        directory.deleteFromTrash(item.id)
                                        trashProjects = directory.readTrash()
                                    }) { Text("彻底删除", color = MaterialTheme.colorScheme.error) }
                                }
                            }
                        }
                    },
                    confirmButton = { TextButton(onClick = { showTrash = false }) { Text("关闭") } },
                )
            }
        }
    }

    editing?.let { id ->
        val creating = id.isEmpty()
        AlertDialog(
            onDismissRequest = { editing = null },
            title = { Text(if (creating) "新建打包项目" else "重命名项目") },
            text = { OutlinedTextField(name, { name = it.take(64) }, singleLine = true, label = { Text("项目名称") }) },
            confirmButton = {
                TextButton(enabled = name.isNotBlank(), onClick = {
                    val project = PackageProject(if (creating) UUID.randomUUID().toString() else id, name.trim(),
                        if (creating) currentFolderId else projects.firstOrNull { it.id == id }?.folderId,
                        if (creating) PACKAGE_SELF_CREATED else projects.firstOrNull { it.id == id }?.platform)
                    projects = if (creating) projects + project else projects.map { if (it.id == id) it.copy(name = project.name) else it }
                    directory.save(projects)
                    editing = null
                    if (creating) open(project)
                }) { Text(if (creating) "创建" else "保存") }
            },
            dismissButton = { TextButton(onClick = { editing = null }) { Text("取消") } },
        )
    }

    editingFolder?.let { id ->
        val creating = id.isEmpty()
        AlertDialog(
            onDismissRequest = { editingFolder = null },
            title = { Text(if (creating) "新建分类文件夹" else "重命名文件夹") },
            text = { OutlinedTextField(name, { name = it.take(64) }, singleLine = true, label = { Text("文件夹名称") }) },
            confirmButton = {
                TextButton(enabled = name.isNotBlank(), onClick = {
                    val folder = PackageFolder(if (creating) UUID.randomUUID().toString() else id,
                        name.trim(), if (creating) currentFolderId else folders.firstOrNull { it.id == id }?.parentId)
                    folders = if (creating) folders + folder else folders.map { if (it.id == id) folder else it }
                    directory.saveFolders(folders)
                    editingFolder = null
                }) { Text(if (creating) "创建" else "保存") }
            },
            dismissButton = { TextButton(onClick = { editingFolder = null }) { Text("取消") } },
        )
    }

    if (moving) {
        AlertDialog(
            onDismissRequest = { moving = false },
            title = { Text("移动到文件夹") },
            text = {
                Column {
                    TextButton(onClick = {
                        projects = projects.map { if (it.id in selectedIds) it.copy(folderId = null) else it }
                        directory.save(projects); clearSelection(); moving = false
                    }) { Text("打包库根目录") }
                    folders.forEach { folder ->
                        TextButton(onClick = {
                            projects = projects.map { if (it.id in selectedIds) it.copy(folderId = folder.id) else it }
                            directory.save(projects); clearSelection(); moving = false
                        }) { Text("📁 ${folder.name}") }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { moving = false }) { Text("取消") } },
        )
    }

    pendingFolderDelete?.let { id ->
        val folder = folders.firstOrNull { it.id == id }
        if (folder != null) AlertDialog(
            onDismissRequest = { pendingFolderDelete = null },
            title = { Text("删除文件夹「${folder.name}」？") },
            text = { Text("里面的项目和子文件夹会移到上一级，内容不会删除。") },
            confirmButton = {
                TextButton(onClick = {
                    projects = projects.map { if (it.folderId == id) it.copy(folderId = folder.parentId) else it }
                    folders = folders.filterNot { it.id == id }.map { if (it.parentId == id) it.copy(parentId = folder.parentId) else it }
                    directory.reparentTrashProjects(id, folder.parentId)
                    trashProjects = directory.readTrash()
                    directory.save(projects); directory.saveFolders(folders)
                    if (currentFolderId == id) currentFolderId = folder.parentId
                    pendingFolderDelete = null
                }) { Text("删除文件夹") }
            },
            dismissButton = { TextButton(onClick = { pendingFolderDelete = null }) { Text("取消") } },
        )
    }

    if (pendingDelete.isNotEmpty()) {
        val removing = projects.filter { it.id in pendingDelete }
        AlertDialog(
            onDismissRequest = { pendingDelete = emptyList() },
            title = { Text(if (removing.size == 1) "删除「${removing.first().name}」？" else "删除 ${removing.size} 个项目？") },
            text = { Text("所选项目会移入回收站。画布、链接、平台分类、手动文件夹位置和采集媒体都会保留，可从回收站恢复。") },
            confirmButton = {
                TextButton(onClick = {
                    directory.moveToTrash(pendingDelete)
                    projects = directory.read()
                    trashProjects = directory.readTrash()
                    pendingDelete = emptyList()
                    clearSelection()
                }) { Text("删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { pendingDelete = emptyList() }) { Text("取消") } },
        )
    }
}

@Composable
private fun packageFolderColors() = CardDefaults.cardColors(
    containerColor = if (isWarmVisualTheme()) Color(0xFFFFF3D1) else Color(0xFF204453),
    contentColor = MaterialTheme.colorScheme.onSurface,
)

@Composable
private fun packageFolderBorder() = androidx.compose.foundation.BorderStroke(
    2.dp, if (isWarmVisualTheme()) Color(0xFFF4AB27) else Color(0xFF4DDDC9),
)

@Composable
private fun PackageFolderIcon() {
    val warm = isWarmVisualTheme()
    Surface(
        color = if (warm) Color(0xFFFFCF56) else Color(0xFF21515B),
        shape = MaterialTheme.shapes.small,
    ) {
        Icon(
            Icons.Default.FolderOpen,
            contentDescription = "文件夹",
            modifier = Modifier.padding(7.dp),
            tint = if (warm) Color(0xFF252525) else Color(0xFF8AF8E8),
        )
    }
}

@Composable
private fun PlatformCategoryRow(platform: String, itemCount: Int, onOpen: () -> Unit) {
    Card(Modifier.fillMaxWidth().clickable(onClick = onOpen), colors = packageFolderColors(), border = packageFolderBorder(), elevation = cyberGlassElevation()) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            PackageFolderIcon()
            Text(platform, Modifier.weight(1f).padding(horizontal = 12.dp), style = MaterialTheme.typography.titleSmall)
            Text("$itemCount 项", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun PlatformCategoryTile(platform: String, itemCount: Int, onOpen: () -> Unit) {
    Card(Modifier.fillMaxWidth().clickable(onClick = onOpen), colors = packageFolderColors(), border = packageFolderBorder(), elevation = cyberGlassElevation()) {
        Column(Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                PackageFolderIcon()
                Text("平台 · $platform", Modifier.padding(start = 8.dp), style = MaterialTheme.typography.titleSmall)
            }
            Spacer(Modifier.height(12.dp))
            Surface(Modifier.fillMaxWidth().height(56.dp), color = MaterialTheme.colorScheme.surfaceVariant,
                shape = MaterialTheme.shapes.small) {
                Box(contentAlignment = Alignment.Center) { Text("$itemCount 项") }
            }
        }
    }
}

@Composable
private fun PackageFolderRow(folder: PackageFolder, itemCount: Int, onOpen: () -> Unit, onRename: () -> Unit, onDelete: () -> Unit) {
    var menuOpen by remember { mutableStateOf(false) }
    Card(Modifier.fillMaxWidth(), colors = packageFolderColors(), border = packageFolderBorder(), elevation = cyberGlassElevation()) {
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp).heightIn(min = 64.dp),
            verticalAlignment = Alignment.CenterVertically) {
            PackageFolderIcon()
            Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                Text(folder.name, style = MaterialTheme.typography.titleSmall)
                Text("文件夹 · $itemCount 项", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            TextButton(onClick = onOpen) { Text("打开") }
            FolderMenu(menuOpen, { menuOpen = it }, onRename, onDelete)
        }
    }
}

@Composable
private fun PackageFolderTile(folder: PackageFolder, itemCount: Int, onOpen: () -> Unit, onRename: () -> Unit, onDelete: () -> Unit) {
    var menuOpen by remember { mutableStateOf(false) }
    Card(Modifier.fillMaxWidth(), colors = packageFolderColors(), border = packageFolderBorder(), elevation = cyberGlassElevation()) {
        Column(Modifier.fillMaxWidth().padding(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                PackageFolderIcon()
                Text(folder.name, Modifier.weight(1f).padding(horizontal = 8.dp),
                    style = MaterialTheme.typography.titleSmall, maxLines = 1)
                FolderMenu(menuOpen, { menuOpen = it }, onRename, onDelete)
            }
            Spacer(Modifier.height(8.dp))
            Surface(Modifier.fillMaxWidth().height(76.dp), color = MaterialTheme.colorScheme.surfaceVariant,
                shape = MaterialTheme.shapes.small) {
                Box(contentAlignment = Alignment.Center) { Text("文件夹 · $itemCount 项", color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
            TextButton(onClick = onOpen, modifier = Modifier.align(Alignment.End)) { Text("打开") }
        }
    }
}

@Composable
private fun FolderMenu(expanded: Boolean, onExpanded: (Boolean) -> Unit, onRename: () -> Unit, onDelete: () -> Unit) {
    Box {
        TextButton(onClick = { onExpanded(true) }) { Text("更多") }
        DropdownMenu(expanded = expanded, onDismissRequest = { onExpanded(false) }) {
            DropdownMenuItem(text = { Text("重命名") }, onClick = { onExpanded(false); onRename() })
            DropdownMenuItem(text = { Text("删除文件夹") }, onClick = { onExpanded(false); onDelete() })
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ProjectRow(
    project: PackageProject, selecting: Boolean, checked: Boolean,
    onOpen: () -> Unit, onRename: () -> Unit,
    onDelete: () -> Unit, onCheck: () -> Unit,
) {
    var menuOpen by remember { mutableStateOf(false) }
    Card(Modifier.fillMaxWidth(), colors = cyberGlassColors(), border = cyberNeonBorder(), elevation = cyberGlassElevation()) {
        Row(Modifier.fillMaxWidth().clickable(onClick = onOpen)
            .padding(start = 16.dp, end = 8.dp).heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
            if (selecting) Checkbox(checked, onCheckedChange = { onCheck() }) else Icon(Icons.Default.FolderOpen, null)
            Text(project.name, Modifier.weight(1f).padding(horizontal = 12.dp))
            if (!selecting) ProjectMenu(menuOpen, { menuOpen = it }, onRename, onDelete)
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ProjectTile(
    project: PackageProject, directory: PackageDirectory, selecting: Boolean, checked: Boolean,
    onOpen: () -> Unit, onRename: () -> Unit,
    onDelete: () -> Unit, onCheck: () -> Unit,
) {
    val context = LocalContext.current
    val items = remember(project.id) {
        runCatching {
            val pages = JSONArray(packageCanvasPreferences(context, project.id).getString("cards", "[]"))
            buildList {
                for (p in 0 until pages.length()) {
                    val page = pages.optJSONArray(p) ?: continue
                    for (i in 0 until page.length()) {
                        val element = page.optJSONObject(i) ?: continue
                add(element.optString("kind", "资料") to element.optString("value", ""))
                    }
                }
            }
        }.getOrDefault(emptyList())
    }
    var menuOpen by remember { mutableStateOf(false) }
    Card(Modifier.fillMaxWidth(), colors = cyberGlassColors(), border = cyberNeonBorder(), elevation = cyberGlassElevation()) {
        Column(Modifier.clickable(onClick = onOpen).padding(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(project.name, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, maxLines = 1)
                if (selecting) Checkbox(checked, onCheckedChange = { onCheck() })
                else ProjectMenu(menuOpen, { menuOpen = it }, onRename, onDelete)
            }
            Spacer(Modifier.height(8.dp))
            val videoPreviews = items.filter { it.first == "video" }.take(2)
            val imagePreviews = items.filter { it.first == "image" }.take(2)
            val textPreviews = items.filter { it.first == "text" }.take(3)
            val musicPreviews = items.filter { it.first == "music" }.take(2)
            val linkPreviews = items.filter { it.first == "link" }.take(2)
            Column(Modifier.fillMaxWidth().height(220.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                // Four fixed layers: 60% video/image, 20% text, 10% audio, 10% link.
                Row(Modifier.fillMaxWidth().weight(6f), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                    PreviewLayer("视频", videoPreviews, Modifier.weight(1f).fillMaxHeight(), maxColumns = 2)
                    PreviewLayer("图片", imagePreviews, Modifier.weight(1f).fillMaxHeight(), maxColumns = 2)
                }
                PreviewLayer("文字", textPreviews, Modifier.fillMaxWidth().weight(2f), maxColumns = 3)
                PreviewLayer("音频", musicPreviews, Modifier.fillMaxWidth().weight(1f), maxColumns = 2)
                PreviewLayer("链接", linkPreviews, Modifier.fillMaxWidth().weight(1f), maxColumns = 2)
            }
            Spacer(Modifier.height(7.dp))
            Text("${items.size} 项", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun PreviewLayer(
    label: String,
    entries: List<Pair<String, String>>,
    modifier: Modifier,
    maxColumns: Int,
) {
    if (entries.isEmpty()) {
        PreviewCell(label, modifier)
        return
    }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(3.dp)) {
        entries.chunked(maxColumns).forEach { rowEntries ->
            Row(Modifier.fillMaxWidth().weight(1f), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                rowEntries.forEach { entry ->
                    PreviewCell(label, Modifier.weight(1f).fillMaxHeight(), entry.first, entry.second)
                }
            }
        }
    }
}

@Composable
private fun PreviewCell(label: String, modifier: Modifier = Modifier, kind: String = "", sourceValue: String = "") {
    val context = LocalContext.current
    val bitmap by produceState<Bitmap?>(null, kind, sourceValue) {
        if (kind == "image" || kind == "video") sourceValue.takeIf { it.isNotBlank() }?.let { source ->
            this.value = withContext(Dispatchers.IO) {
                runCatching {
                    val uri = Uri.parse(source)
                    if (kind == "video") MediaMetadataRetriever().run {
                        try { setDataSource(context, uri); getFrameAtTime(0) } finally { release() }
                    } else {
                        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                        context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
                        val options = BitmapFactory.Options().apply { inSampleSize = 8 }
                        context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
                    }
                }.getOrNull()
            }
        }
    }
    Surface(
        modifier = modifier,
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = .72f),
        shape = MaterialTheme.shapes.small,
        border = androidx.compose.foundation.BorderStroke(
            .7.dp,
            androidx.compose.ui.graphics.Brush.linearGradient(
                if (isWarmVisualTheme()) listOf(Color(0xFFFFB528), Color(0x77FFAF24), Color(0xCCFFE078))
                else listOf(Color(0x9936E7FF), Color(0x667F65FF), Color(0xAAFF43D0)),
            ),
        ),
    ) {
        Box(Modifier.fillMaxSize()) {
            if (bitmap != null) {
                androidx.compose.foundation.Image(bitmap!!.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                Text(
                    label,
                    Modifier.align(Alignment.TopStart).padding(3.dp)
                        .background(MaterialTheme.colorScheme.surface.copy(alpha = .9f), MaterialTheme.shapes.extraSmall)
                        .padding(horizontal = 4.dp, vertical = 1.dp),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                )
            } else if (kind == "text" && sourceValue.isNotBlank()) {
                Column(Modifier.fillMaxSize().padding(horizontal = 6.dp, vertical = 4.dp)) {
                    Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary, maxLines = 1)
                    Text(
                        sourceValue.replace(Regex("\\s+"), " ").trim(),
                        Modifier.weight(1f),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 3,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    )
                }
            } else if (kind == "link" && sourceValue.isNotBlank()) {
                val host = Uri.parse(sourceValue).host?.removePrefix("www.") ?: sourceValue
                val warm = isWarmVisualTheme()
                Box(
                    Modifier.fillMaxSize()
                        .then(if (warm) Modifier.background(Color(0xFFFFF4D4)) else Modifier.border(1.dp, Color(0xAA87DCE9), MaterialTheme.shapes.extraSmall))
                        .padding(horizontal = 8.dp),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    Text(host, style = MaterialTheme.typography.labelMedium,
                        color = if (warm) Color(0xFF252525) else Color(0xFFDDF8FF),
                        textDecoration = androidx.compose.ui.text.style.TextDecoration.Underline, maxLines = 1,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                }
            } else {
                Text(label, Modifier.align(Alignment.Center), style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun ProjectMenu(expanded: Boolean, onExpanded: (Boolean) -> Unit, onRename: () -> Unit, onDelete: () -> Unit) {
    Box {
        TextButton(onClick = { onExpanded(true) }) { Text("更多") }
        DropdownMenu(expanded = expanded, onDismissRequest = { onExpanded(false) }) {
            DropdownMenuItem(text = { Text("重命名") }, onClick = { onExpanded(false); onRename() })
            DropdownMenuItem(text = { Text("删除") }, onClick = { onExpanded(false); onDelete() })
        }
    }
}

