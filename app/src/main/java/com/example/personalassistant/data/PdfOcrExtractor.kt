package com.example.personalassistant.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import com.example.personalassistant.semantic.ImageTextRecognizer
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Offline OCR fallback for scanned/image-only PDFs. Every page is visited in order. */
internal object PdfOcrExtractor {
    private const val MAX_EDGE = 1500
    private const val MAX_CHARS = 16_000

    suspend fun extract(context: Context, uri: Uri): String {
        val descriptor = context.contentResolver.openFileDescriptor(uri, "r")
            ?: throw IllegalStateException("无法打开 PDF 文件")
        val recognizer = ImageTextRecognizer()
        try {
            return descriptor.use { pfd ->
                PdfRenderer(pfd).use { renderer ->
                    val result = StringBuilder()
                    for (pageIndex in 0 until renderer.pageCount) {
                        currentCoroutineContext().ensureActive()
                        renderer.openPage(pageIndex).use { page ->
                            val ratio = minOf(1f, MAX_EDGE.toFloat() / maxOf(page.width, page.height).coerceAtLeast(1))
                            val width = (page.width * ratio).toInt().coerceAtLeast(1)
                            val height = (page.height * ratio).toInt().coerceAtLeast(1)
                            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                            try {
                                page.render(bitmap, null, Matrix(), PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                                val text = recognizer.recognizeBitmap(bitmap)
                                if (text.isNotBlank()) {
                                    if (result.isNotEmpty()) result.append('\n')
                                    result.append(text)
                                }
                            } finally {
                                bitmap.recycle()
                            }
                        }
                        if (result.length >= MAX_CHARS) break
                    }
                    result.toString().take(MAX_CHARS)
                }
            }
        } finally {
            recognizer.close()
        }
    }
}
