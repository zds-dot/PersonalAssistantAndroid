package cn.zds.pocketledger

import android.graphics.Bitmap
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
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
