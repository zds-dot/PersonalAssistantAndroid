package com.example.personalassistant

import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.example.personalassistant.data.CodexPhotos
import com.example.personalassistant.data.VisionProgress
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
internal fun ComputerLinkDialog(
    context: Context, job: VisionProgress, onClose: () -> Unit, onStart: () -> Unit, onStop: () -> Unit
) {
    var paired by remember { mutableStateOf(CodexPhotos.paired(context)) }
    var status by remember { mutableStateOf(if (paired) "正在连接…" else "等待配对") }
    var code by remember { mutableStateOf("") }
    var address by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var retry by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    val running = job.active || job.auto
    LaunchedEffect(paired, retry) {
        while (paired) {
            status = CodexPhotos.connectionLabel(context)
            delay(12000)
        }
    }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("电脑 Codex") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(status, color = MaterialTheme.colorScheme.primary)
                if (!paired) {
                    Text("电脑和平板连同一 Wi-Fi。在电脑打开「Codex 配对」查看配对码，首次输入后自动重连。")
                    OutlinedTextField(code, { code = it.take(40) }, singleLine = true,
                        visualTransformation = PasswordVisualTransformation(), label = { Text("24 位配对码") })
                    OutlinedTextField(address, { address = it.take(15) }, singleLine = true,
                        label = { Text("电脑 IP · 留空自动发现") })
                    Button(enabled = !busy && code.isNotBlank(), onClick = {
                        busy = true
                        status = "正在验证电脑…"
                        scope.launch {
                            try {
                                val host = CodexPhotos.pair(context, code, address)
                                status = "已连接 · $host"
                                code = ""
                                paired = true
                            } catch (e: CancellationException) { throw e }
                            catch (e: Exception) { status = e.message ?: "配对失败，请检查网络和配对码" }
                            finally { busy = false }
                        }
                    }) { Text("配对并连接") }
                } else {
                    Text("在平板选择图片发起索引，或在放大镜搜索结果点「Codex 复核」。电脑需开机联网，图片将交给 Codex 处理并消耗额度。")
                    if (job.model == "Codex") {
                        Text("已处理 ${job.processed} / ${job.total} · 成功 ${job.done} · 失败 ${job.failed}")
                        Text(job.phase, style = MaterialTheme.typography.bodySmall)
                        if (running) TextButton(onClick = onStop) { Text("停止画面索引") }
                    }
                    Row {
                        TextButton(onClick = { status = "正在连接…"; retry++ }) { Text("重新连接") }
                        TextButton(enabled = !running, onClick = {
                            CodexPhotos.forget(context)
                            paired = false
                            status = "等待配对"
                        }) { Text("解除配对") }
                    }
                }
            }
        },
        confirmButton = {
            if (paired && !running) TextButton(onClick = onStart) { Text("选择索引方式") }
        },
        dismissButton = { TextButton(onClick = onClose) { Text("关闭") } }
    )
}
