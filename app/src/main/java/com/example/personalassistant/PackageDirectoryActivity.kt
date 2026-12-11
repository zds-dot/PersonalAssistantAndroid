package com.example.personalassistant

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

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
                Text("还没有打包项目", Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            LazyColumn(
                modifier = Modifier.fillMaxWidth().weight(1f),
                contentPadding = PaddingValues(vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(projects, key = { it.id }) { project ->
                    var menuOpen by remember { mutableStateOf(false) }
                    Card(Modifier.fillMaxWidth()) {
                        Row(
                            Modifier.fillMaxWidth().combinedClickable(
                                onClick = { if (selecting) toggle(project.id) else open(project) },
                                onLongClick = {
                                    selecting = true
                                    if (project.id !in selectedIds) toggle(project.id)
                                },
                            ).padding(start = 16.dp, end = 8.dp).heightIn(min = 56.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (selecting) Checkbox(project.id in selectedIds, onCheckedChange = { toggle(project.id) })
                            else Icon(Icons.Default.FolderOpen, null)
                            Text(project.name, Modifier.weight(1f).padding(horizontal = 12.dp))
                            if (!selecting) {
                                Box {
                                    TextButton(onClick = { menuOpen = true }) { Text("更多") }
                                    DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                                        DropdownMenuItem(text = { Text("重命名") }, onClick = {
                                            menuOpen = false
                                            name = project.name
                                            editing = project.id
                                        })
                                        DropdownMenuItem(text = { Text("删除") }, onClick = {
                                            menuOpen = false
                                            pendingDelete = listOf(project.id)
                                        })
                                    }
                                }
                            }
                        }
                    }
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

