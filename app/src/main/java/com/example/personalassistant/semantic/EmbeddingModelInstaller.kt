package com.example.personalassistant.semantic

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.zip.ZipInputStream

/**
 * Provisions the on-device embedding model from a zip the user picks through the system
 * file picker. Expected zip layout (either at root or inside one folder):
 *
 *   model.onnx        (Qwen3-Embedding-0.6B int8, ~613 MB)
 *   tokenizer.json    (~11 MB)
 *
 * Example: the files `onnx/model_quantized.onnx` and `tokenizer.json` from
 * https://huggingface.co/onnx-community/Qwen3-Embedding-0.6B-ONNX packed into one zip.
 */
object EmbeddingModelInstaller {
    private const val TAG = "AssistantEmbedding"

    /** True when a usable model is already stored in app-private storage. */
    fun isInstalled(context: Context): Boolean = OnnxEmbeddingEngine(context).isModelPresent()

    /**
     * Extracts model.onnx + tokenizer.json from [zipUri] into filesDir/embedding.
     * Returns the number of bytes written for model.onnx, or -1 on failure.
     */
    suspend fun installFromZip(context: Context, zipUri: Uri): Long = withContext(Dispatchers.IO) {
        val target = File(context.filesDir, "embedding")
        val tmpDir = File(context.cacheDir, "embedding_install_tmp")
        runCatching { tmpDir.deleteRecursively() }
        if (!tmpDir.mkdirs() && !tmpDir.exists()) return@withContext -1L
        var modelBytes = 0L
        var wroteModel = false
        var wroteTokenizer = false
        try {
            val resolver = context.contentResolver
            val input = resolver.openInputStream(zipUri) ?: return@withContext -1L
            ZipInputStream(input.buffered()).use { zis ->
                var entry = zis.nextEntry
                while (entry != null) {
                    if (!entry.isDirectory) {
                        val lower = entry.name.substringAfterLast('/').lowercase()
                        if (lower == "model.onnx" || lower == "model_quantized.onnx") {
                            val out = File(tmpDir, "model.onnx")
                            out.outputStream().use { os -> zis.copyTo(os) }
                            modelBytes = out.length()
                            wroteModel = true
                        } else if (lower == "tokenizer.json") {
                            val out = File(tmpDir, "tokenizer.json")
                            out.outputStream().use { os -> zis.copyTo(os) }
                            wroteTokenizer = true
                        }
                    }
                    zis.closeEntry()
                    entry = zis.nextEntry
                }
            }
            if (!wroteTokenizer) {
                // Fall back to the tokenizer.json bundled in the APK assets.
                runCatching {
                    context.assets.open("embedding/tokenizer.json").use { input ->
                        File(tmpDir, "tokenizer.json").outputStream().use { out -> input.copyTo(out) }
                    }
                    wroteTokenizer = true
                }
            }
            if (!wroteModel || !wroteTokenizer) {
                Log.w(TAG, "zip missing model.onnx/tokenizer.json (model=$wroteModel, tok=$wroteTokenizer)")
                return@withContext -1L
            }
            // Atomically move into place.
            if (target.exists()) runCatching { target.deleteRecursively() }
            if (!target.mkdirs() && !target.exists()) return@withContext -1L
            val okModel = File(tmpDir, "model.onnx").renameTo(File(target, "model.onnx"))
            val okTok = File(tmpDir, "tokenizer.json").renameTo(File(target, "tokenizer.json"))
            if (!okModel || !okTok) {
                Log.w(TAG, "failed to move model files into place")
                return@withContext -1L
            }
            modelBytes
        } catch (t: Throwable) {
            Log.e(TAG, "model install failed", t)
            -1L
        } finally {
            runCatching { tmpDir.deleteRecursively() }
        }
    }

    /** Removes the installed model; the semantic index becomes inactive until re-imported. */
    fun uninstall(context: Context) {
        runCatching { File(context.filesDir, "embedding").deleteRecursively() }
    }

    /** Display name of a picked document, for progress messages. */
    fun displayName(context: Context, uri: Uri): String {
        runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) return c.getString(0) ?: uri.lastPathSegment ?: "model.zip"
            }
        }
        return uri.lastPathSegment ?: "model.zip"
    }
}
