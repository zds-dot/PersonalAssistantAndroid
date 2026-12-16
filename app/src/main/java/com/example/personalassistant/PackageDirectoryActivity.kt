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
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal const val PACKAGE_PROJECT_ID = "package_project_id"
private const val LEGACY_PROJECT = "legacy"

internal fun packageCanvasPreferences(context: Context, projectId: String?) =
    context.getSharedPreferences(
        if (projectId == null || projectId == LEGACY_PROJECT) "package_canvas" else "package_canvas_$projectId",
        Context.MODE_PRIVATE,
    )

internal data class PackageProject(val id: String, val name: String)

internal class PackageDirectory(private val context: Context) {
    private val preferences = context.getSharedPreferences("package_directory", Context.MODE_PRIVATE)
    private val legacy = packageCanvasPreferences(context, LEGACY_PROJECT)

    fun read(): List<PackageProject> {
        val stored = preferences.getString("projects", null)
        if (stored != null) {
            val array = JSONArray(stored)
            return List(array.length()) { index ->
                val item = array.getJSONObject(index)
                PackageProject(item.getString("id"), item.getString("name"))
            }
        }
        return if (legacy.contains("cards")) listOf(PackageProject(LEGACY_PROJECT, "原有画布")) else emptyList()
    }

    fun removeContents(projects: List<PackageProject>) {
        projects.forEach {
            packageCanvasPreferences(context, it.id).edit().clear().apply()
            if (it.id != LEGACY_PROJECT) context.filesDir.resolve("capture-packages").resolve(it.id).deleteRecursively()
        }
    }

    fun save(projects: List<PackageProject>) {
        val array = JSONArray()
        projects.forEach { project ->
            array.put(JSONObject().put("id", project.id).put("name", project.name))
        }
        preferences.edit().putString("projects", array.toString()).apply()
    }
}

class PackageDirectoryActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val directory = PackageDirectory(this)
        setContent { MaterialTheme { DirectoryScreen(directory, ::finish) } }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun DirectoryScreen(directory: PackageDirectory, back: () -> Unit) {
    val context = LocalContext.current
    var projects by remember { mutableStateOf(directory.read()) }
    androidx.compose.runtime.DisposableEffect(context, directory) {
        val owner = context as ComponentActivity
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) projects = directory.read()
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    var selectedIds by rememberSaveable { mutableStateOf(emptyList<String>()) }
    var selecting by rememberSaveable { mutableStateOf(false) }
    var pendingDelete by rememberSaveable { mutableStateOf(emptyList<String>()) }
    var editing by rememberSaveable { mutableStateOf<String?>(null) }
    var name by rememberSaveable { mutableStateOf("") }
    var thumbnailView by rememberSaveable { mutableStateOf(true) }

    fun open(project: PackageProject) {
        context.startActivity(Intent(context, PackageCanvasActivity::class.java)
            .putExtra(PACKAGE_PROJECT_ID, project.id))
    }

    fun clearSelection() {
        selecting = false
        selectedIds = emptyList()
    }

    fun toggle(id: String) {
        selectedIds = if (id in selectedIds) selectedIds - id else selectedIds + id
    }

    BackHandler(selecting) { clearSelection() }
    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 16.dp)) {
            Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { if (selecting) clearSelection() else back() }) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, if (selecting) "退出多选" else "返回资源库")
                }
                Text(if (selecting) "已选 ${selectedIds.size} 项" else "打包库",
                    Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                if (selecting) {
                    TextButton(onClick = {
                        selectedIds = if (selectedIds.size == projects.size) emptyList() else projects.map { it.id }
                    }) { Text(if (selectedIds.size == projects.size) "取消全选" else "全选") }
                    TextButton(enabled = selectedIds.isNotEmpty(), onClick = { pendingDelete = selectedIds }) {
                        Text("删除")
                    }
                } else {
                    TextButton(enabled = projects.isNotEmpty(), onClick = { selecting = true }) { Text("多选") }
                    TextButton(onClick = { name = ""; editing = "" }) { Text("新建项目") }
                }
            }
            if (projects.isEmpty()) {
                Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                    Text("还没有打包项目", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            } else if (thumbnailView) {
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(minSize = 160.dp),
                    modifier = Modifier.fillMaxWidth().weight(1f),
                    contentPadding = PaddingValues(vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    gridItems(projects, key = { it.id }) { project ->
                        ProjectTile(project, directory, selecting, project.id in selectedIds,
                            onOpen = { if (selecting) toggle(project.id) else open(project) },
                            onLongClick = { selecting = true; if (project.id !in selectedIds) toggle(project.id) },
                            onRename = { name = project.name; editing = project.id },
                            onDelete = { pendingDelete = listOf(project.id) },
                            onCheck = { toggle(project.id) })
                    }
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxWidth().weight(1f),
                    contentPadding = PaddingValues(vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(projects, key = { it.id }) { project ->
                        ProjectRow(project, selecting, project.id in selectedIds,
                            onOpen = { if (selecting) toggle(project.id) else open(project) },
                            onLongClick = { selecting = true; if (project.id !in selectedIds) toggle(project.id) },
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
                    val project = PackageProject(if (creating) UUID.randomUUID().toString() else id, name.trim())
                    projects = if (creating) projects + project else projects.map { if (it.id == id) project else it }
                    directory.save(projects)
                    editing = null
                    if (creating) open(project)
                }) { Text(if (creating) "创建" else "保存") }
            },
            dismissButton = { TextButton(onClick = { editing = null }) { Text("取消") } },
        )
    }

    if (pendingDelete.isNotEmpty()) {
        val removing = projects.filter { it.id in pendingDelete }
        AlertDialog(
            onDismissRequest = { pendingDelete = emptyList() },
            title = { Text(if (removing.size == 1) "删除「${removing.first().name}」？" else "删除 ${removing.size} 个项目？") },
            text = { Text("将删除所选项目的画布和文字。设备上的原始媒体文件会保留。") },
            confirmButton = {
                TextButton(onClick = {
                    projects = projects.filterNot { it.id in pendingDelete }
                    directory.save(projects)
                    directory.removeContents(removing)
                    pendingDelete = emptyList()
                    clearSelection()
                }) { Text("删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { pendingDelete = emptyList() }) { Text("取消") } },
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ProjectRow(
    project: PackageProject, selecting: Boolean, checked: Boolean,
    onOpen: () -> Unit, onLongClick: () -> Unit, onRename: () -> Unit,
    onDelete: () -> Unit, onCheck: () -> Unit,
) {
    var menuOpen by remember { mutableStateOf(false) }
    Card(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().combinedClickable(onClick = onOpen, onLongClick = onLongClick)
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
    onOpen: () -> Unit, onLongClick: () -> Unit, onRename: () -> Unit,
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
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.combinedClickable(onClick = onOpen, onLongClick = onLongClick).padding(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(project.name, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, maxLines = 1)
                if (selecting) Checkbox(checked, onCheckedChange = { onCheck() })
                else ProjectMenu(menuOpen, { menuOpen = it }, onRename, onDelete)
            }
            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                val previews = items.take(3)
                if (previews.isEmpty()) {
                    PreviewCell("空项目", Modifier.weight(1f))
                } else previews.forEach { (kind, value) ->
                    PreviewCell(when (kind) { "image" -> "图片"; "video" -> "视频"; "music" -> "音频"; "link" -> "链接"; else -> "文字" }, Modifier.weight(1f), kind, value)
                }
            }
            Spacer(Modifier.height(7.dp))
            Text("${items.size} 项", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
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
    Surface(modifier.height(76.dp), color = MaterialTheme.colorScheme.surfaceVariant, shape = MaterialTheme.shapes.small) {
        Box(contentAlignment = Alignment.Center) {
            if (bitmap != null) androidx.compose.foundation.Image(bitmap!!.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            else Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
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

