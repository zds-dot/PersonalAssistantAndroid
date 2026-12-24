package cn.zds.pocketledger

import android.content.Context
import android.graphics.BitmapFactory
import androidx.room.withTransaction
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import java.time.LocalDate

internal data class CaptureOutcome(val message: String, val completed: Boolean = false)

internal object CaptureProcessor {
    private val running = MutableStateFlow<Set<String>>(emptySet())
    val active = running.asStateFlow()

    internal fun photo(context: Context, id: String) = File(context.filesDir, "ledger-capture-$id.jpg")

    suspend fun enqueueCapture(context: Context, text: String, screenshot: ByteArray): String = withContext(Dispatchers.IO + NonCancellable) {
        require(screenshot.isNotEmpty())
        val id = UUID.randomUUID().toString()
        val file = photo(context, id)
        try {
            file.writeBytes(screenshot)
            LedgerDb.open(context).captures().add(PendingCapture(id, System.currentTimeMillis(), text, "截图和 OCR 原文已保存，等待 AI 整理。"))
            id
        } catch (failure: Exception) {
            file.delete()
            throw failure
        }
    }

    suspend fun process(
        context: Context, id: String, correctedText: String? = null,
        progress: (Int, String) -> Unit = { _, _ -> },
    ): CaptureOutcome {
        while (true) {
            val previous = running.value
            if (id in previous) return CaptureOutcome("这张截图正在识别。")
            if (running.compareAndSet(previous, previous + id)) break
        }
        val dao = LedgerDb.open(context).captures()
        var source = ""
        var hasScreenshot = false
        try {
            val capture = dao.find(id) ?: return CaptureOutcome("这条记录已处理。", true)
            source = correctedText?.trim()?.takeIf { it.isNotEmpty() } ?: capture.text
            if (source != capture.text) dao.update(id, source, "原文已更正，等待 AI 整理。")
            val image = withContext(Dispatchers.IO) {
                photo(context, id).takeIf(File::isFile)?.readBytes()
            }
            hasScreenshot = image != null
            if (source.isBlank() && image == null) throw CaptureReview("没有找到原截图或 OCR 文字，请重新截屏。")
            if (source.isBlank() && image != null) {
                progress(25, "识别整页文字")
                val bitmap = withContext(Dispatchers.Default) { BitmapFactory.decodeByteArray(image, 0, image.size) }
                    ?: throw CaptureReview("原截图无法打开，请重新截屏。")
                try {
                    source = readLocalScreen(bitmap).trim()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // The visual model can still read the screenshot.
                } finally {
                    bitmap.recycle()
                }
                if (source.isNotBlank()) dao.update(id, source, "整页文字已保存，等待整理。")
            }
            val recognition = context.ledgerRecognition()
            val stage = if (image == null) "AI 整理原文" else "AI 对照整屏截图和 OCR"
            progress(65, listOfNotNull(stage, recognition.activeModelName()).joinToString(" · "))
            val book = CategoryBook(context)
            val draft = organizeCapture(source, book, image) { prompt ->
                if (image == null) recognition.readText(prompt)
                else recognition.readReceiptImage(prompt, image) ?: recognition.readText(prompt)
            }
            val message = if (draft.missing.isEmpty()) "五项已提取，请核对后入账"
                else "已提取 ${5 - draft.missing.size} 项，请补全${draft.missing.joinToString("、")}"
            dao.setDraft(id, source, message, draft.encode())
            return CaptureOutcome("$message · 见待整理流水", true)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val reason = if (e is CaptureReview) e.message.orEmpty() else if (hasScreenshot)
                "整屏分析未完成。请检查助手的图片模型和网络。截图和原文已保留。"
            else "AI 整理未完成。请检查助手的 API 配置和网络。原文已保留。"
            val previous = dao.find(id)
            if (previous != null && previous.draft == null) {
                val fallback = extractReceiptDraft("", source, LocalDate.now(), emptyList(), emptyList())
                dao.setDraft(id, source, reason, fallback.copy(warning = "").encode())
            } else dao.update(id, source, reason)
            return CaptureOutcome(reason)
        } finally {
            running.update { it - id }
        }
    }

    private suspend fun complete(context: Context, id: String, entries: List<Entry>): Int {
        val db = LedgerDb.open(context)
        val count = db.withTransaction {
            if (db.captures().find(id) == null) return@withTransaction 0
            val inserted = db.entries().insertNew(entries).count { it != -1L }
            if (inserted > 0 || entries.isEmpty()) db.captures().remove(id)
            else db.captures().update(id, db.captures().find(id)?.text.orEmpty(), "已存在相同流水，请核对后丢弃重复截图。")
            inserted
        }
        if (entries.isEmpty() || (count > 0 && entries.none { it.captureId == id })) {
            withContext(Dispatchers.IO) { photo(context, id).delete() }
        }
        return count
    }

    suspend fun confirm(context: Context, id: String, entry: Entry?): Int {
        while (true) {
            val previous = running.value
            if (id in previous) return -1
            if (running.compareAndSet(previous, previous + id)) break
        }
        try {
            val rows = if (entry == null) emptyList() else listOf(entry.copy(
                captureId = id.takeIf { photo(context, id).isFile }
            ))
            return complete(context, id, rows)
        } finally {
            running.update { it - id }
        }
    }

    suspend fun discard(context: Context, id: String) {
        confirm(context, id, null)
    }
}

internal class CaptureReview(message: String) : IllegalStateException(message)
