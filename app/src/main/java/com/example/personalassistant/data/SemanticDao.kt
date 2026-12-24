package com.example.personalassistant.data

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query

/** One semantic chunk of a resource: text excerpt (or image path/name) plus its embedding. */
@Entity(tableName = "asset_chunks", indices = [Index("assetId")])
data class AssetChunk(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val assetId: Long,
    val chunkIndex: Int,
    val text: String,
    val vector: ByteArray,
    val dim: Int,
    val createdAt: Long
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is AssetChunk) return false
        return id == other.id && assetId == other.assetId && chunkIndex == other.chunkIndex && dim == other.dim &&
            text == other.text && vector.contentEquals(other.vector)
    }

    override fun hashCode(): Int {
        var r = id.hashCode()
        r = 31 * r + assetId.hashCode()
        r = 31 * r + chunkIndex
        r = 31 * r + text.hashCode()
        r = 31 * r + vector.contentHashCode()
        r = 31 * r + dim
        return r
    }
}

data class IndexTextMatch(val assetId: Long, val text: String)

@Dao
interface SemanticDao {
    @Query("SELECT c.assetId, c.text FROM asset_chunks c JOIN assets a ON a.id = c.assetId WHERE (:category IS NULL OR (:category = 'TEXTLIKE' AND a.category IN ('TEXT','WORD','EXCEL','PPT','PDF')) OR a.category = :category) AND instr(lower(c.text), lower(:query)) > 0 ORDER BY c.chunkIndex")
    suspend fun matchingIndexText(query: String, category: String?): List<IndexTextMatch>
    @Query("SELECT * FROM asset_chunks WHERE assetId = :assetId ORDER BY chunkIndex")
    suspend fun chunksFor(assetId: Long): List<AssetChunk>

    @Query("DELETE FROM asset_chunks WHERE assetId = :assetId")
    suspend fun deleteChunksFor(assetId: Long)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertChunks(chunks: List<AssetChunk>)

    @Query("SELECT * FROM asset_chunks ORDER BY assetId, chunkIndex")
    suspend fun allChunks(): List<AssetChunk>

    @Query("SELECT asset_chunks.* FROM asset_chunks INNER JOIN assets ON assets.id = asset_chunks.assetId WHERE (:category IS NULL OR (:category = 'TEXTLIKE' AND assets.category IN ('TEXT','WORD','EXCEL','PPT','PDF')) OR assets.category = :category) ORDER BY asset_chunks.assetId, asset_chunks.chunkIndex")
    suspend fun chunksForSearch(category: String?): List<AssetChunk>

    @Query("SELECT COUNT(*) FROM asset_chunks")
    suspend fun chunkCount(): Int

    @Query("SELECT COUNT(DISTINCT assetId) FROM asset_chunks")
    suspend fun indexedAssetCount(): Int

    /** Text-bearing assets (searchableText filled by the text indexer). */
    @Query("SELECT * FROM assets WHERE category IN ('TEXT','WORD','EXCEL','PPT','PDF') AND length(searchableText) > 0 ORDER BY modifiedAt DESC")
    suspend fun assetsWithEmbeddableText(): List<Asset>

    /** Images that carry a description/note/label worth embedding. */
    @Query("SELECT * FROM assets WHERE category = 'IMAGE' AND (length(imageDescription) > 0 OR length(visualDescription) > 0 OR length(note) > 0 OR length(COALESCE(userLabel,'')) > 0) ORDER BY modifiedAt ASC")
    suspend fun imagesWithDescription(): List<Asset>

    @Query("SELECT * FROM assets WHERE id IN (:ids)")
    suspend fun assetsByIds(ids: List<Long>): List<Asset>

    @Query("SELECT COUNT(*) FROM assets WHERE inTrash = 0 AND category = 'IMAGE' AND length(imageDescription) > 0")
    suspend fun countImagesOcrDone(): Int

    @Query("SELECT COUNT(*) FROM assets WHERE inTrash = 0 AND category = 'IMAGE' AND (lastIndexedAt IS NULL OR lastIndexedAt < modifiedAt) AND length(note) = 0 AND length(COALESCE(userLabel,'')) = 0")
    suspend fun countImagesNeedingOcr(): Int
}
