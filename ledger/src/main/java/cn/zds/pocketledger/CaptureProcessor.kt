package cn.zds.pocketledger

import android.content.Context
import android.graphics.BitmapFactory
import androidx.room.withTransaction
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import java.io.File
import java.time.LocalDate
import java.util.UUID

internal data class CaptureOutcome(val message: String, val completed: Boolean = false)

internal object CaptureProcessor {
    private val running = MutableStateFlow<Set<String>>(emptySet())
    val active = running.asStateFlow()

    private fun photo(context: Context, id: String) = File(context.filesDir, "ledger-capture-$id.jpg")

    suspend fun enqueueText(context: Context, text: String): String {
        val id = UUID.randomUUID().toString()
        LedgerDb.open(context).captures().add(PendingCapture(id, System.currentTimeMillis(), text, "原文已入库，等待本地整理。"))
        return id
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
        try {
            val capture = dao.find(id) ?: return CaptureOutcome("这条记录已处理。", true)
            source = correctedText?.trim()?.takeIf { it.isNotEmpty() } ?: capture.text
            if (source != capture.text) dao.update(id, source, "原文已更正，等待本地整理。")
            if (source.isBlank()) {
                progress(25, "识别整页文字")
                val bitmap = withContext(Dispatchers.IO) { BitmapFactory.decodeFile(photo(context, id).path) }
                    ?: throw CaptureReview("没有找到原截图，请重新截屏。")
                source = try {
                    readLocalScreen(bitmap).trim()
                } finally {
                    bitmap.recycle()
                }
                check(source.isNotBlank()) { "没有读到文字，请检查支付详情是否允许截屏。" }
                dao.update(id, source, "整页文字已保存，等待整理。")
            }
            progress(65, "本地模型整理时间、平台、商品和收支")
            val entry = organizeCapture(source, CategoryBook(context)) { prompt ->
                LocalLedgerModel.complete(context, prompt)
            }
            progress(85, "写入流水")
            val count = complete(context, id, listOf(entry))
            return CaptureOutcome(if (count > 0) "已入账 ${money(entry.cents)}" else "这笔已经入账", true)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val reason = if (e is CaptureReview) e.message.orEmpty() else if (source.isBlank())
                "整页识别未完成，请重试。" else "本地整理未完成，原文已保留。"
            dao.update(id, source, reason)
            return CaptureOutcome(reason)
        } catch (_: LinkageError) {
            val reason = "本地模型引擎无法启动，原文已保留。"
            dao.update(id, source, reason)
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
            db.captures().remove(id)
            inserted
        }
        withContext(Dispatchers.IO) { photo(context, id).delete() }
        return count
    }

    suspend fun discard(context: Context, id: String) {
        if (id !in running.value) complete(context, id, emptyList())
    }
}

internal class CaptureReview(message: String) : IllegalStateException(message)
