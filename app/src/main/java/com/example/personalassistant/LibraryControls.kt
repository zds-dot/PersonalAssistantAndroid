package com.example.personalassistant

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal val markedGreen = Color(0xFF50EC83)

@Composable
internal fun LibraryPalette(enabled: Boolean, paintBackground: Boolean = true, content: @Composable () -> Unit) {
    if (!enabled) { content(); return }
    val dark = !isWarmVisualTheme()
    val paper = if (dark) Color.Black else Color.White
    val ink = if (dark) Color.White else Color.Black
    val colors = MaterialTheme.colorScheme.copy(
        background = paper, onBackground = ink, surface = paper, onSurface = ink,
        surfaceVariant = paper, onSurfaceVariant = ink, primary = ink, onPrimary = paper,
        secondary = ink, onSecondary = paper, primaryContainer = markedGreen,
        onPrimaryContainer = Color.Black, secondaryContainer = markedGreen,
        onSecondaryContainer = Color.Black, outline = ink, surfaceTint = Color.Transparent, surfaceContainer = paper, surfaceContainerLow = paper,
        surfaceContainerLowest = paper, surfaceContainerHigh = paper, surfaceContainerHighest = paper,
        outlineVariant = ink.copy(alpha = .32f), error = ink, onError = paper, tertiary = ink, onTertiary = paper
    )
    MaterialTheme(colorScheme = colors) {
        CompositionLocalProvider(LocalContentColor provides ink) {
            if (paintBackground) Box(Modifier.fillMaxSize().background(paper)) { content() } else content()
        }
    }
}

internal fun Modifier.librarySelection(active: Boolean) =
    semantics { selected = active }.then(if (active) Modifier.border(3.dp, markedGreen) else Modifier)

@Composable
internal fun SelectionMark(modifier: Modifier) {
    Box(modifier.size(26.dp).background(markedGreen, CircleShape).border(1.dp, Color.Black, CircleShape),
        contentAlignment = Alignment.Center) {
        Text("✓", color = Color.Black, fontSize = 17.sp, lineHeight = 19.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
internal fun AlbumNameDialog(moving: Boolean, onClose: () -> Unit, original: String? = null, onCreate: suspend (String) -> Unit) {
    var name by remember(original) { mutableStateOf(original?.substringAfterLast('/').orEmpty()) }
    var error by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    AlertDialog(
        onDismissRequest = { if (!saving) onClose() },
        title = { Text(if (original == null) "新建相册" else "重命名相册") },
        text = {
            OutlinedTextField(name, { name = it; error = null }, label = { Text("相册名称") },
                enabled = !saving, singleLine = true, isError = error != null,
                supportingText = { Text(error ?: (original?.let { "当前位置  $it" } ?: "保存位置  Pictures/")) })
        },
        confirmButton = {
            TextButton(enabled = !saving && name.isNotBlank() && name.trim() != original?.substringAfterLast('/'), onClick = {
                saving = true
                scope.launch {
                    try { onCreate(name.trim()) }
                    catch (e: kotlinx.coroutines.CancellationException) { throw e }
                    catch (e: Exception) { error = e.message ?: "创建失败，请检查存储权限" }
                    finally { saving = false }
                }
            }) { Text(if (original != null) "保存" else if (moving) "新建并移入" else "新建") }
        },
        dismissButton = { TextButton(enabled = !saving, onClick = onClose) { Text("取消") } }
    )
}

@Composable
internal fun SelectionBar(count: Int, onAll: () -> Unit, onCancel: () -> Unit,
    actions: @Composable RowScope.() -> Unit) {
    Row(Modifier.fillMaxWidth().background(markedGreen).padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        MaterialTheme(colorScheme = MaterialTheme.colorScheme.copy(primary = Color.Black, onSurface = Color.Black)) {
            CompositionLocalProvider(LocalContentColor provides Color.Black) {
                Text("已选 $count", fontWeight = FontWeight.Bold)
                TextButton(onClick = onAll) { Text("全选") }
                Spacer(Modifier.weight(1f))
                actions()
                TextButton(onClick = onCancel) { Text("取消") }
            }
        }
    }
}
