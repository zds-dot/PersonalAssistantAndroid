package cn.zds.pocketledger

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.coroutines.suspendCoroutine
import kotlin.math.abs

private fun readingOrder(text: Text): String {
    data class Span(val text: String, val left: Int, val center: Float, val height: Int)
    val lines = text.textBlocks.flatMap { it.lines }
    val spans = lines.mapNotNull { line ->
        line.boundingBox?.let { Span(line.text, it.left, it.exactCenterY(), it.height()) }
    }
    if (spans.size != lines.size || spans.isEmpty()) return text.text
    val rows = mutableListOf<MutableList<Span>>()
    for (span in spans.sortedBy(Span::center)) {
        val row = rows.lastOrNull()
        val anchor = row?.first()
        if (row != null && anchor != null && abs(span.center - anchor.center) <= minOf(span.height, anchor.height) / 2f)
            row.add(span)
        else rows.add(mutableListOf(span))
    }
    return rows.joinToString("\n") { row -> row.sortedBy(Span::left).joinToString(" ", transform = Span::text) }
}

internal suspend fun readLocalScreen(bitmap: Bitmap): String = suspendCoroutine { continuation ->
    val recognizer = TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
    try {
        recognizer.process(InputImage.fromBitmap(bitmap, 0)).addOnCompleteListener { result ->
            recognizer.close()
            if (result.isSuccessful) continuation.resume(readingOrder(result.result))
            else continuation.resumeWithException(result.exception ?: IllegalStateException("没有读到截图文字"))
        }
    } catch (e: Exception) {
        recognizer.close()
        continuation.resumeWithException(e)
    }
}

internal object LocalLedgerModel {
    private val lock = Mutex()
    private fun model(context: Context) = File(context.filesDir, "ledger-model.gguf")
    fun isInstalled(context: Context) = model(context).isFile
    fun supported() = "arm64-v8a" in Build.SUPPORTED_ABIS

    suspend fun install(context: Context, uri: Uri) = lock.withLock {
        withContext(Dispatchers.IO) {
            check(supported()) { "当前设备不支持本地整理引擎。" }
            val target = model(context)
            val temp = File.createTempFile("ledger-model-", ".part", context.filesDir)
            try {
                val input = context.contentResolver.openInputStream(uri) ?: error("无法打开模型文件。")
                input.use { stream ->
                    val header = ByteArray(4)
                    require(java.io.DataInputStream(stream).let { it.readFully(header); header.decodeToString() == "GGUF" }) {
                        "请选择 Qwen2.5 Instruct 的 GGUF 模型文件。"
                    }
                    temp.outputStream().use { output ->
                        output.write(header)
                        val buffer = ByteArray(128 * 1024)
                        var size = 4L
                        while (true) {
                            val count = stream.read(buffer)
                            if (count == -1) break
                            size += count
                            require(size <= 1_200_000_000L) { "模型文件超过 1.2 GB。" }
                            output.write(buffer, 0, count)
                        }
                    }
                }
                Files.move(temp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            } finally {
                temp.delete()
            }
        }
    }

    suspend fun complete(context: Context, instruction: String): String = lock.withLock {
        withContext(Dispatchers.Default) {
            if (!supported()) throw CaptureReview("当前设备不支持本地模型，已保留可核对的原文。")
            if (!isInstalled(context)) throw CaptureReview("请在青账设置导入本地模型，再重试整理。")
            System.loadLibrary("ledger_local")
            val safeInput = instruction.replace("<|", "〈|").replace("|>", "|〉")
            val prompt = "<|im_start|>system\n你是中文记账助手。只按规定格式输出账单字段。<|im_end|>\n" +
                "<|im_start|>user\n$safeInput<|im_end|>\n<|im_start|>assistant\n"
            val response = infer(
                model(context).absolutePath.encodeToByteArray(), prompt.encodeToByteArray(),
                Runtime.getRuntime().availableProcessors().coerceIn(2, 4),
            ).decodeToString()
            response.ifBlank { throw CaptureReview("本地模型未返回可用结果，原文已保留。") }
        }
    }

    private external fun infer(path: ByteArray, prompt: ByteArray, threads: Int): ByteArray
}
