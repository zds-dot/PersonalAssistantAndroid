package com.example.personalassistant.semantic

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Transcribes assistant images through the selected API channel. */
class ImageTextRecognizer(context: Context) {
    private val api = com.example.personalassistant.inference.CompatibleApiClient(context.applicationContext)

    /** Reads the text out of one image URI. Returns a cleaned, de-duplicated block of text (may be blank). */
    suspend fun recognize(context: Context, uriString: String): String = withContext(Dispatchers.IO) {
        try {
            val uri = Uri.parse(uriString)
            val bitmap = decodeDownscaled(context, uri, MAX_DIMENSION) ?: return@withContext ""
            try {
                recognizeBitmap(bitmap)
            } finally {
                bitmap.recycle()
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            ""
        }
    }

    /** Recognizes an already-rendered page (used for scanned PDFs). */
    suspend fun recognizeBitmap(bitmap: Bitmap): String = withContext(Dispatchers.IO) {
        try {
            cleanText(api.transcribeImage(bitmap))
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            ""
        }
    }

    /** Decode with a sample size that keeps the long edge <= maxDimension, to bound memory on 7000+ images. */
    internal fun decodeDownscaled(context: Context, uri: Uri, maxDimension: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        val w = bounds.outWidth; val h = bounds.outHeight
        if (w <= 0 || h <= 0) return null
        var sample = 1
        while (maxOf(w, h) / sample > maxDimension) sample *= 2
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        return context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
    }

    /** Drop noise: trim lines, remove very short fragments, collapse repeats, cap length for embedding. */
    private fun cleanText(raw: String): String {
        val lines = raw.lineSequence()
            .map { it.trim() }
            .filter { it.length >= 2 }
            .toList()
        val seen = HashSet<String>()
        val kept = StringBuilder()
        for (line in lines) {
            val key = line.lowercase()
            if (seen.add(key)) {
                if (kept.isNotEmpty()) kept.append('\n')
                kept.append(line)
            }
            if (kept.length >= MAX_CHARS) break
        }
        return kept.toString().take(MAX_CHARS)
    }

    companion object {
        const val TAG = "AssistantImageOcr"
        const val MAX_DIMENSION = 2048
        const val MAX_CHARS = 2000
    }
}
