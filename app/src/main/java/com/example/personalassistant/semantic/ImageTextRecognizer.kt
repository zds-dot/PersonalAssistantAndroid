package com.example.personalassistant.semantic

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Log
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext

/**
 * On-device OCR of image text, backed by ML Kit's bundled Chinese+Latin recognizer.
 * The model ships inside the APK (bundled), so recognition is fully offline: no network,
 * no image upload. Used to turn screenshots into searchable text for semantic retrieval.
 */
class ImageTextRecognizer {
    private val recognizer = TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())

    /** Reads the text out of one image URI. Returns a cleaned, de-duplicated block of text (may be blank). */
    suspend fun recognize(context: Context, uriString: String): String = withContext(Dispatchers.IO) {
        try {
            val uri = Uri.parse(uriString)
            val bitmap = decodeDownscaled(context, uri, MAX_DIMENSION) ?: return@withContext ""
            try {
                val image = InputImage.fromBitmap(bitmap, 0)
                val result = recognizer.process(image).await()
                cleanText(result.text)
            } finally {
                bitmap.recycle()
            }
        } catch (t: Throwable) {
            Log.w(TAG, "OCR failed for $uriString: ${t.message}")
            ""
        }
    }

    /** Recognizes an already-rendered page (used for scanned PDFs). */
    suspend fun recognizeBitmap(bitmap: Bitmap): String = withContext(Dispatchers.IO) {
        try {
            cleanText(recognizer.process(InputImage.fromBitmap(bitmap, 0)).await().text)
        } catch (t: Throwable) {
            Log.w(TAG, "OCR bitmap failed: ${t.message}")
            ""
        }
    }

    /** Finds labeled account marks in the two supported corners, in normalized coordinates. */
    suspend fun cornerAccountMarks(bitmap: Bitmap): List<android.graphics.RectF> = withContext(Dispatchers.IO) {
        val width = bitmap.width.toFloat()
        val height = bitmap.height.toFloat()
        val account = Regex("@\\s*[\\p{L}\\p{N}_·.-]{2,}|(?:抖音号|快手号|小红书号|用户ID|作者ID|账号|UID|抖音|快手|小红书|TikTok)", RegexOption.IGNORE_CASE)
        recognizer.process(InputImage.fromBitmap(bitmap, 0)).await().textBlocks
            .flatMap { it.lines }.mapNotNull { line ->
                val bounds = line.boundingBox ?: return@mapNotNull null
                val topLeft = bounds.left < width * .20f && bounds.right < width * .56f && bounds.bottom < height * .25f
                val bottomRight = bounds.right > width * .80f && bounds.left > width * .44f && bounds.top > height * .75f
                if ((!topLeft && !bottomRight) || !account.containsMatchIn(line.text)) return@mapNotNull null
                android.graphics.RectF(bounds.left / width, bounds.top / height, bounds.right / width, bounds.bottom / height)
            }
    }

    fun close() { recognizer.close() }

    /** Decode with a sample size that keeps the long edge <= maxDimension, to bound memory on 7000+ images. */
    private fun decodeDownscaled(context: Context, uri: Uri, maxDimension: Int): Bitmap? {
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
