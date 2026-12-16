package com.example.personalassistant.semantic

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OnnxValue
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.FloatBuffer
import java.nio.LongBuffer
import kotlin.math.sqrt

/**
 * On-device text embeddings backed by Qwen3-Embedding-0.6B (ONNX, int8 quantized).
 *
 * Model files live in app-private storage:
 *   filesDir/embedding/model.onnx              (613 MB, int8, exported with KV-cache inputs)
 *   filesDir/embedding/tokenizer.json          (11 MB)
 * They are provisioned from a zip the user imports (see EmbeddingModelInstaller).
 *
 * The HF export (`onnx-community/Qwen3-Embedding-0.6B-ONNX`, model_quantized.onnx) declares
 * position_ids plus 28 past_key_values inputs even for a single pass; we feed empty
 * (seq=0) caches so the graph runs as a plain encoder and take the last token's hidden state.
 */
class OnnxEmbeddingEngine(private val context: Context) {

    private val env: OrtEnvironment = OrtEnvironment.getEnvironment()
    @Volatile private var session: OrtSession? = null
    @Volatile private var tokenizer: QwenBpeTokenizer? = null
    private val lock = Mutex()
    private val initLock = Mutex()

    /** Directory holding model.onnx and tokenizer.json. */
    val modelDir: File get() = File(context.filesDir, "embedding")
    val modelFile: File get() = File(modelDir, "model.onnx")
    val tokenizerFile: File get() = File(modelDir, "tokenizer.json")

    fun isModelPresent(): Boolean = modelFile.isFile && tokenizerFile.isFile && modelFile.length() > 100_000_000L

    /** Lazily loads the ONNX session and tokenizer. Returns false if files are missing. */
    suspend fun ensureLoaded(): Boolean = initLock.withLock {
        if (session != null && tokenizer != null) return true
        if (!isModelPresent()) return false
        withContext(Dispatchers.IO) {
            try {
                val opts = OrtSession.SessionOptions().apply {
                    setIntraOpNumThreads(4)
                    setInterOpNumThreads(1)
                    setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
                }
                val s = env.createSession(modelFile.absolutePath, opts)
                val tok = QwenBpeTokenizer.parse(tokenizerFile.readText(Charsets.UTF_8))
                session = s
                tokenizer = tok
                Log.i(TAG, "embedding model loaded, inputs=${s.inputNames} outputs=${s.outputNames}")
                true
            } catch (t: Throwable) {
                Log.e(TAG, "failed to load embedding model", t)
                false
            }
        }
    }

    /**
     * Embeds a single text. `query=true` prepends the Qwen3 retrieval instruction
     * (recommended by the model card, 1-5% gain); documents are embedded as-is.
     * Returns an L2-normalized FloatArray, or null when the model is unavailable.
     */
    suspend fun embed(text: String, query: Boolean = false): FloatArray? {
        if (!ensureLoaded()) return null
        val tok = tokenizer ?: return null
        val s = session ?: return null
        return lock.withLock {
            withContext(Dispatchers.Default) {
                val tensors = ArrayList<OnnxTensor>(64)
                try {
                    val input = if (query) {
                        "Instruct: Given a web search query, retrieve relevant passages that answer the query\nQuery: $text"
                    } else text
                    // Qwen3 embeddings expect a trailing <|endoftext|> (151643) after the text.
                    val fullIds = tok.encode(input) + intArrayOf(tok.specialId("<|endoftext|>") ?: 151643)
                    val ids = if (fullIds.size > MAX_TOKENS) fullIds.copyOf(MAX_TOKENS) else fullIds
                    val n = ids.size
                    if (n == 0) return@withContext null
                    val idsArr = LongArray(n) { ids[it].toLong() }
                    val maskArr = LongArray(n) { 1L }
                    val posArr = LongArray(n) { it.toLong() }
                    val shape = longArrayOf(1, n.toLong())

                    val inputs = HashMap<String, OnnxTensor>(64)
                    val idsTensor = OnnxTensor.createTensor(env, LongBuffer.wrap(idsArr), shape)
                    tensors.add(idsTensor); inputs["input_ids"] = idsTensor
                    val maskTensor = OnnxTensor.createTensor(env, LongBuffer.wrap(maskArr), shape)
                    tensors.add(maskTensor); inputs["attention_mask"] = maskTensor

                    // The exported graph requires position_ids and (empty) past_key_values.N inputs.
                    // We only add the optional tensors the session actually declares, so the same
                    // code also works with an export that omits them.
                    val declared = s.inputNames
                    if ("position_ids" in declared) {
                        val posTensor = OnnxTensor.createTensor(env, LongBuffer.wrap(posArr), shape)
                        tensors.add(posTensor); inputs["position_ids"] = posTensor
                    }
                    if ("token_type_ids" in declared) {
                        val typeTensor = OnnxTensor.createTensor(env, LongBuffer.wrap(LongArray(n)), shape)
                        tensors.add(typeTensor); inputs["token_type_ids"] = typeTensor
                    }
                    for (name in declared) {
                        if (name.startsWith("past_key_values.")) {
                            val emptyShape = longArrayOf(1, KV_HEADS.toLong(), 0, HEAD_DIM.toLong())
                            val empty = OnnxTensor.createTensor(env, FloatBuffer.allocate(0), emptyShape)
                            tensors.add(empty); inputs[name] = empty
                        }
                    }

                    val result = s.run(inputs)
                    var vec: FloatArray? = null
                    try {
                        val outVal: OnnxValue = result.get(0)
                        if (outVal is OnnxTensor) {
                            val outShape = outVal.info.shape
                            val raw = outVal.floatBuffer
                            val total = raw.remaining()
                            val data = FloatArray(total)
                            raw.get(data)
                            val dim = outShape.last().toInt()
                            // Last-token pooling: the final token is the last position of the sequence.
                            vec = FloatArray(dim)
                            System.arraycopy(data, total - dim, vec, 0, dim)
                        }
                    } finally {
                        result.close()
                    }
                    if (vec != null) l2Normalize(vec)
                    vec
                } catch (t: Throwable) {
                    Log.e(TAG, "embedding failed", t)
                    null
                } finally {
                    tensors.forEach { runCatching { it.close() } }
                }
            }
        }
    }

    private fun l2Normalize(v: FloatArray) {
        var sum = 0.0
        for (f in v) sum += f.toDouble() * f.toDouble()
        val norm = sqrt(sum).toFloat()
        if (norm > 1e-8f) for (i in v.indices) v[i] = v[i] / norm
    }

    fun close() {
        runCatching { session?.close() }
        session = null
    }

    companion object {
        private const val TAG = "AssistantEmbedding"
        const val MAX_TOKENS = 512
        private const val KV_HEADS = 8
        private const val HEAD_DIM = 128
    }
}
