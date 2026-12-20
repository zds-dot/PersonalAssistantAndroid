package com.example.personalassistant.data

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Base64
import android.util.Log
import com.example.personalassistant.semantic.OnnxEmbeddingEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.sqrt

/**
 * Semantic (vector) index for resources: text and images.
 *
 * - Text files: split into ~400-char overlapping chunks; each chunk embedded by Qwen3-Embedding.
 * - Images: embedded from whatever text describes them. The build is API-only (no local OCR / VLM),
 *   so images only become semantically searchable when they carry `imageDescription`, `note` or a
 *   meaningful file name. The raw local path (DCIM/Camera/...) is stripped from the indexed text.
 *
 * Retrieval: embed the query, cosine-similarity against stored vectors, return the best chunks.
 */
class SemanticSearchEngine(
    private val context: Context,
    private val dao: SemanticDao,
    private val engine: OnnxEmbeddingEngine
) {
    private val tag = "AssistantSemantic"

    /** Splits text into overlapping chunks of ~[maxChars] chars. */
    fun splitChunks(text: String, maxChars: Int = 400, overlap: Int = 60): List<String> {
        val t = text.trim()
        if (t.isEmpty()) return emptyList()
        if (t.length <= maxChars) return listOf(t)
        val chunks = ArrayList<String>()
        var start = 0
        while (start < t.length) {
            var end = (start + maxChars).coerceAtMost(t.length)
            if (end < t.length) {
                // Prefer breaking at sentence punctuation near the boundary.
                val window = t.substring(start, end)
                val cut = listOf(window.lastIndexOf('。'), window.lastIndexOf('！'), window.lastIndexOf('？'),
                    window.lastIndexOf('.'), window.lastIndexOf('\n'), window.lastIndexOf('；'), window.lastIndexOf(';'))
                    .max().takeIf { it > maxChars / 2 } ?: -1
                if (cut > 0) end = start + cut + 1
            }
            val chunk = t.substring(start, end).trim()
            if (chunk.isNotEmpty()) chunks.add(chunk)
            if (end >= t.length) break
            start = (end - overlap).coerceAtLeast(start + 1)
        }
        return chunks
    }

    /** Text that represents an asset in the vector index (may be empty). */
    fun embeddingTextFor(asset: Asset): String {
        return when (asset.category) {
            AssetCategory.IMAGE.name -> {
                // No local OCR/VLM in this APK: only textual knowledge about the image is indexable.
                val label = buildString {
                    if (asset.userLabel?.isNotBlank() == true) append(asset.userLabel).append('\n')
                    if (asset.note.isNotBlank()) append(asset.note).append('\n')
                    if (asset.imageDescription.isNotBlank()) append(asset.imageDescription).append('\n')
                    if (asset.visualDescription.isNotBlank()) append(asset.visualDescription)
                }.trim()
                if (label.isNotEmpty()) return label
                // Fall back to a cleaned file name (strip the long media hashes).
                val name = asset.displayName.substringBeforeLast('.')
                    .replace(Regex("(?i)(IMG|Screenshot|VID|Camera|WeChat|mmexport)[_\\-]?\\d+.*"), "")
                    .replace(Regex("[_\\-]+\\d{6,}.*"), "")
                    .trim()
                name.takeIf { it.length >= 2 && it.any { ch -> ch.code in 0x4E00..0x9FFF } }.orEmpty()
            }
            AssetCategory.TEXT.name, AssetCategory.WORD.name, AssetCategory.EXCEL.name, AssetCategory.PPT.name, AssetCategory.PDF.name -> asset.searchableText
            else -> ""
        }
    }

    /** Re-index one asset if its embedding input changed. Returns true when vectors were written. */
    suspend fun indexAsset(asset: Asset): Boolean = withContext(Dispatchers.IO) {
        if (asset.inTrash) return@withContext false
        val text = embeddingTextFor(asset)
        val existing = dao.chunksFor(asset.id)
        if (text.isBlank()) {
            if (existing.isNotEmpty()) dao.deleteChunksFor(asset.id)
            return@withContext false
        }
        val chunks = splitChunks(text)
        if (chunks.isEmpty()) return@withContext false
        if (existing.map { it.text } == chunks) return@withContext false // unchanged
        val vectors = ArrayList<AssetChunk>(chunks.size)
        for ((i, chunk) in chunks.withIndex()) {
            currentCoroutineContext().ensureActive()
            val vec = engine.embed(chunk, query = false) ?: return@withContext false
            vectors.add(AssetChunk(assetId = asset.id, chunkIndex = i, text = chunk, vector = f32ToBytes(vec), dim = vec.size, createdAt = System.currentTimeMillis()))
        }
        dao.deleteChunksFor(asset.id)
        dao.insertChunks(vectors)
        true
    }

    /** Index all pending assets (text + images with descriptions). Returns number of assets indexed. */
    suspend fun indexPending(limit: Int = 500): Int = withContext(Dispatchers.IO) {
        if (!engine.isModelPresent()) return@withContext 0
        var indexed = 0
        // Load the complete, lightweight candidate list. Limiting this SQL query to the newest
        // images can permanently starve older OCR results once the library grows past that limit.
        val assets = (dao.assetsWithEmbeddableText() + dao.imagesWithDescription()).distinctBy { it.id }
        val already = dao.allChunks().groupBy { it.assetId }.mapValues { (_, chunks) ->
            chunks.sortedBy { it.chunkIndex }.map { it.text }
        }
        for (asset in assets) {
            currentCoroutineContext().ensureActive()
            if (indexed >= limit) break
            val text = embeddingTextFor(asset)
            if (text.isBlank()) continue
            val stored = already[asset.id]
            if (stored != null && stored == splitChunks(text)) continue // unchanged text -> skip
            if (indexAsset(asset)) indexed++
        }
        indexed
    }

    /** Removes chunks of assets that were trashed / deleted or no longer have indexable text. */
    suspend fun pruneStale(): Int = withContext(Dispatchers.IO) {
        val chunks = dao.allChunks()
        val byAsset = chunks.groupBy { it.assetId }
        var removed = 0
        for ((assetId, list) in byAsset) {
            val asset = dao.assetsByIds(listOf(assetId)).firstOrNull()
            // Keep vectors while an asset is in the recycle bin so restore can make it searchable again.
            if (asset == null) { dao.deleteChunksFor(assetId); removed++ }
        }
        removed
    }

    /** Semantic search: returns top matching assets with the best-matching chunk excerpt. */
    suspend fun search(query: String, limit: Int = 5, category: String? = null): List<SemanticHit> =
        searchMany(listOf(query), limit, category)

    /** Search original and expanded phrasings in one pass over the stored vectors. */
    suspend fun searchMany(queries: List<String>, limit: Int = 5, category: String? = null): List<SemanticHit> = withContext(Dispatchers.IO) {
        if (queries.none { it.isNotBlank() } || !engine.isModelPresent()) return@withContext emptyList()
        val queryVectors = mutableListOf<Pair<FloatArray, Float>>()
        for (query in queries.filter { it.isNotBlank() }.distinct()) {
            val vector = engine.embed(query, query = true) ?: continue
            val norm = sqrt(vector.fold(0.0) { acc, value -> acc + value * value }).toFloat().takeIf { it > 1e-6f } ?: 1f
            queryVectors += vector to norm
        }
        if (queryVectors.isEmpty()) return@withContext emptyList()
        val bestPerAsset = HashMap<Long, Pair<AssetChunk, Float>>()
        for (chunk in dao.chunksForSearch(category)) {
            val vector = bytesToF32(chunk.vector)
            var best = Float.NEGATIVE_INFINITY
            for ((qvec, qNorm) in queryVectors) {
                if (vector.size != qvec.size) continue
                var dot = 0.0
                var norm = 0.0
                for (i in vector.indices) { dot += vector[i] * qvec[i]; norm += vector[i] * vector[i] }
                val cosine = (dot / (qNorm * (sqrt(norm).toFloat().takeIf { it > 1e-6f } ?: 1f))).toFloat()
                if (cosine > best) best = cosine
            }
            if (!best.isFinite()) continue
            val current = bestPerAsset[chunk.assetId]
            if (current == null || best > current.second) bestPerAsset[chunk.assetId] = chunk to best
        }
        val ranked = bestPerAsset.entries.sortedByDescending { it.value.second }.take(limit)
        val assets = dao.assetsByIds(ranked.map { it.key }).associateBy { it.id }
        ranked.mapNotNull { (assetId, pair) ->
            val asset = assets[assetId] ?: return@mapNotNull null
            if (asset.inTrash) return@mapNotNull null
            SemanticHit(asset, pair.first.text, pair.second)
        }
    }

    /** Number of assets that already have vectors. */
    suspend fun indexedCount(): Int = dao.indexedAssetCount()

    /** Number of candidate assets that could be embedded (text-bearing files + described images). */
    suspend fun candidateCount(): Int = dao.assetsWithEmbeddableText().size + dao.imagesWithDescription().size

    private fun f32ToBytes(v: FloatArray): ByteArray {
        val bb = ByteBuffer.allocate(v.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        bb.asFloatBuffer().put(v)
        return bb.array()
    }

    private fun bytesToF32(b: ByteArray): FloatArray {
        val fb = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
        val out = FloatArray(fb.remaining())
        fb.get(out)
        return out
    }

    companion object {
        private const val TAG = "AssistantSemantic"
    }
}

/** A semantic search hit: the asset and the chunk that matched best. */
data class SemanticHit(val asset: Asset, val chunkText: String, val score: Float)
