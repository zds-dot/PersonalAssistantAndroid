package com.example.personalassistant.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

data class IndexProgress(val total: Int = 0, val complete: Int = 0, val partial: Int = 0, val unsupported: Int = 0) {
    val percent: Int get() = if (total == 0) 100 else (complete * 100 / total).coerceIn(0, 100)
}

@Dao
interface AssetDao {
    @Query("SELECT COUNT(*) FROM assets WHERE inTrash = 0 AND (sourceFolder = :path OR instr(sourceFolder, :path || '/') = 1)")
    suspend fun activeAlbumCount(path: String): Int

    @Query("""
        UPDATE assets SET
          uri = CASE
            WHEN instr(uri, :oldFile) = 1 THEN :newFile || substr(uri,length(:oldFile)+1)
            WHEN instr(uri, :oldShared) = 1 THEN :newShared || substr(uri,length(:oldShared)+1)
            ELSE uri END,
          sourceFolder = :dest || substr(sourceFolder,length(:src)+1)
        WHERE inTrash = 0 AND (sourceFolder = :src OR instr(sourceFolder, :src || '/') = 1)
    """)
    suspend fun renameAlbumPaths(src: String, dest: String, oldFile: String, newFile: String,
                                oldShared: String, newShared: String)

    @Query("""SELECT c.id AS cursorId, c.assetId, c.text FROM asset_chunks c JOIN assets a ON a.id=c.assetId
        WHERE c.id > :after AND (:category IS NULL OR a.category = :category OR
        (:category = 'TEXTLIKE' AND a.category IN ('TEXT','WORD','EXCEL','PPT','PDF'))) ORDER BY c.id LIMIT 128""")
    suspend fun searchChunkPage(after: Long, category: String?): List<SearchChunkRow>

    @Query("""SELECT id, visualDescription, imageDescription AS ocr, searchableText AS body,
        displayName || char(10) || COALESCE(userLabel,'') || char(10) || note ||
        char(10) || COALESCE(sourceFolder,'') || char(10) || visionLabels AS metadata
        FROM assets WHERE id > :after AND (:category IS NULL OR category = :category OR
        (:category = 'TEXTLIKE' AND category IN ('TEXT','WORD','EXCEL','PPT','PDF'))) ORDER BY id LIMIT 128""")
    suspend fun searchPage(after: Long, category: String?): List<SearchRecord>

    @Query("SELECT * FROM assets WHERE id IN (:ids)")
    suspend fun matchedAssets(ids: List<Long>): List<Asset>

    @Query("SELECT COUNT(*) FROM assets WHERE inTrash = 1 AND source = 'album-trash' AND uri LIKE 'file:%/.globalTrash/%'")
    suspend fun countSharedGalleryTrash(): Int
    @Query("UPDATE assets SET sourceFolder = :folder WHERE id = :id AND inTrash = 1")
    suspend fun updateTrashFolder(id: Long, folder: String)
    @Query("SELECT COALESCE(SUM(CASE WHEN category IN ('IMAGE','VIDEO','AUDIO','TEXT','WORD','EXCEL','PPT','PDF') AND lower(displayName) NOT LIKE '%.doc' AND lower(displayName) NOT LIKE '%.xls' AND lower(displayName) NOT LIKE '%.ppt' THEN 1 ELSE 0 END),0) AS total, COALESCE(SUM(CASE WHEN ((category IN ('IMAGE','VIDEO') AND (:mode IN ('api','codex') OR (lastIndexedAt IS NOT NULL AND lastIndexedAt >= modifiedAt)) AND (:mode = 'ocr' OR (visualIndexedAt IS NOT NULL AND visualIndexedAt >= modifiedAt AND length(visualDescription) > 0))) OR (category IN ('AUDIO','TEXT','WORD','EXCEL','PPT','PDF') AND lastIndexedAt IS NOT NULL AND lastIndexedAt >= modifiedAt AND length(searchableText) > 0)) AND lower(displayName) NOT LIKE '%.doc' AND lower(displayName) NOT LIKE '%.xls' AND lower(displayName) NOT LIKE '%.ppt' THEN 1 ELSE 0 END),0) AS complete, COALESCE(SUM(CASE WHEN :mode = 'both' AND category IN ('IMAGE','VIDEO') AND ((lastIndexedAt IS NOT NULL AND lastIndexedAt >= modifiedAt) != (visualIndexedAt IS NOT NULL AND visualIndexedAt >= modifiedAt)) THEN 1 ELSE 0 END),0) AS partial, COALESCE(SUM(CASE WHEN category = 'OTHER' OR lower(displayName) LIKE '%.doc' OR lower(displayName) LIKE '%.xls' OR lower(displayName) LIKE '%.ppt' THEN 1 ELSE 0 END),0) AS unsupported FROM assets WHERE source != 'media-missing' AND (:mode IN ('both','codex') OR (:mode = 'ocr' AND category IN ('IMAGE','VIDEO')) OR (:mode = 'api' AND category IN ('IMAGE','VIDEO')))") fun observeIndexProgress(mode: String): Flow<IndexProgress>
    // Library rows need only a short text preview. Returning the full extracted body for thousands
    // of files can overflow Android's CursorWindow and crash collection of these flows.
    @Query("SELECT id, uri, displayName, mimeType, category, sizeBytes, modifiedAt, source, note, lastIndexedAt, userLabel, inTrash, trashedAt, sourceFolder, substr(visionLabels, 1, 512) AS visionLabels, substr(imageDescription, 1, 512) AS imageDescription, substr(searchableText, 1, 512) AS searchableText, substr(visualDescription, 1, 512) AS visualDescription, visualIndexedAt FROM assets WHERE inTrash = 0 ORDER BY modifiedAt DESC") fun observeAll(): Flow<List<Asset>>
    @Query("SELECT id, uri, displayName, mimeType, category, sizeBytes, modifiedAt, source, note, lastIndexedAt, userLabel, inTrash, trashedAt, sourceFolder, substr(visionLabels, 1, 512) AS visionLabels, substr(imageDescription, 1, 512) AS imageDescription, substr(searchableText, 1, 512) AS searchableText, substr(visualDescription, 1, 512) AS visualDescription, visualIndexedAt FROM assets WHERE inTrash = 0 AND category = :category ORDER BY modifiedAt DESC") fun observeCategory(category: String): Flow<List<Asset>>
    @Query("SELECT id, uri, displayName, mimeType, category, sizeBytes, modifiedAt, source, note, lastIndexedAt, userLabel, inTrash, trashedAt, sourceFolder, substr(visionLabels, 1, 512) AS visionLabels, substr(imageDescription, 1, 512) AS imageDescription, substr(searchableText, 1, 512) AS searchableText, substr(visualDescription, 1, 512) AS visualDescription, visualIndexedAt FROM assets WHERE inTrash = 1 ORDER BY modifiedAt DESC") fun observeTrash(): Flow<List<Asset>>
    @Query("SELECT * FROM assets WHERE (:category IS NULL OR (:category = 'TEXTLIKE' AND category IN ('TEXT','WORD','EXCEL','PPT','PDF')) OR category = :category) AND (displayName LIKE '%' || :term || '%' OR COALESCE(userLabel, '') LIKE '%' || :term || '%' OR note LIKE '%' || :term || '%' OR sourceFolder LIKE '%' || :term || '%' OR category LIKE '%' || :term || '%' OR visionLabels LIKE '%' || :term || '%' OR EXISTS (SELECT 1 FROM asset_chunks WHERE assetId = assets.id AND instr(lower(text), lower(:term)) > 0) OR imageDescription LIKE '%' || :term || '%' OR visualDescription LIKE '%' || :term || '%' OR searchableText LIKE '%' || :term || '%') ORDER BY modifiedAt DESC LIMIT :limit") suspend fun searchByMetadataTerm(term: String, category: String?, limit: Int = -1): List<Asset>
    @Query("SELECT id, uri, displayName, mimeType, category, sizeBytes, modifiedAt, source, note, lastIndexedAt, userLabel, inTrash, trashedAt, sourceFolder, '' AS visionLabels, '' AS imageDescription, '' AS searchableText, '' AS visualDescription, visualIndexedAt FROM assets WHERE (:category IS NULL OR category = :category) AND (displayName LIKE '%' || :term || '%' OR COALESCE(userLabel, '') LIKE '%' || :term || '%') ORDER BY displayName COLLATE NOCASE ASC LIMIT 100") suspend fun searchByNameTerm(term: String, category: String?): List<Asset>
    @Query("SELECT * FROM assets WHERE source != 'media-missing' AND category IN ('TEXT', 'WORD', 'EXCEL', 'PPT', 'PDF') AND (lastIndexedAt IS NULL OR lastIndexedAt < modifiedAt) ORDER BY modifiedAt ASC LIMIT :limit") suspend fun getPendingTextIndexes(limit: Int): List<Asset>
    @Query("SELECT * FROM assets WHERE id IN (:ids) AND source != 'media-missing' AND category IN ('TEXT','WORD','EXCEL','PPT','PDF') AND (lastIndexedAt IS NULL OR lastIndexedAt < modifiedAt) ORDER BY displayName COLLATE NOCASE ASC LIMIT :limit") suspend fun getPendingTextIndexesForIds(ids: List<Long>, limit: Int): List<Asset>
    @Query("UPDATE assets SET searchableText = :text, lastIndexedAt = :indexedAt WHERE id = :id") suspend fun updateTextIndex(id: Long, text: String, indexedAt: Long)
    @Query("UPDATE assets SET searchableText = '', lastIndexedAt = NULL WHERE id IN (:ids) AND source != 'media-missing' AND category IN ('TEXT','WORD','EXCEL','PPT','PDF')") suspend fun resetTextIndexes(ids: List<Long>)
    @Query("SELECT * FROM assets WHERE source != 'media-missing' AND category IN ('IMAGE','VIDEO') AND (lastIndexedAt IS NULL OR lastIndexedAt < modifiedAt) ORDER BY modifiedAt ASC LIMIT :limit") suspend fun getPendingImageIndexes(limit: Int): List<Asset>
    @Query("UPDATE assets SET imageDescription = '', lastIndexedAt = NULL WHERE category = 'IMAGE' AND imageDescription LIKE '视觉投影文件未加载%'") suspend fun resetUnindexedVisionFailures()
    @Query("UPDATE assets SET imageDescription = :description, lastIndexedAt = :indexedAt WHERE id = :id") suspend fun updateImageIndex(id: Long, description: String, indexedAt: Long)
    @Query("UPDATE assets SET lastIndexedAt = NULL WHERE id IN (:ids) AND source != 'media-missing' AND category IN ('IMAGE','VIDEO')") suspend fun resetImageOcrIndexes(ids: List<Long>)
    @Query("UPDATE assets SET visualIndexedAt = NULL WHERE id IN (:ids) AND source != 'media-missing' AND category IN ('IMAGE','VIDEO')") suspend fun resetImageVisualIndexes(ids: List<Long>)
    @Query("SELECT id FROM assets WHERE source != 'media-missing' AND category IN ('IMAGE','VIDEO') AND (visualIndexedAt IS NULL OR visualIndexedAt < modifiedAt) ORDER BY id")
    suspend fun pendingVisionIds(): List<Long>

    @Query("SELECT COUNT(*) FROM assets WHERE source != 'media-missing' AND category IN ('IMAGE','VIDEO') AND visualIndexedAt IS NOT NULL AND visualIndexedAt >= modifiedAt")
    fun countRecognizedMedia(): Flow<Int>

    @Query("UPDATE assets SET visualDescription = :caption, visualIndexedAt = :now WHERE id = :id AND modifiedAt = :version AND source != 'media-missing'")
    suspend fun saveVisionVersion(id: Long, version: Long, caption: String, now: Long): Int

    @Query("SELECT * FROM assets WHERE source != 'media-missing' AND category IN ('IMAGE','VIDEO') AND (visualIndexedAt IS NULL OR visualIndexedAt < modifiedAt) ORDER BY displayName COLLATE NOCASE ASC, modifiedAt ASC LIMIT :limit") suspend fun getPendingVisualIndexes(limit: Int): List<Asset>
    @Query("SELECT * FROM assets WHERE inTrash = 0 AND category = 'IMAGE' AND visualIndexedAt IS NOT NULL AND visualIndexedAt >= modifiedAt ORDER BY displayName COLLATE NOCASE ASC LIMIT :limit OFFSET :offset") suspend fun getVisualIndexedImages(limit: Int, offset: Int): List<Asset>
    @Query("SELECT * FROM assets WHERE inTrash = 0 AND category = 'IMAGE' AND (:term = '' OR displayName LIKE '%' || :term || '%' OR COALESCE(userLabel, '') LIKE '%' || :term || '%' OR note LIKE '%' || :term || '%' OR sourceFolder LIKE '%' || :term || '%') AND (:folderTerm = '' OR COALESCE(sourceFolder, '') LIKE '%' || :folderTerm || '%') ORDER BY displayName COLLATE NOCASE ASC LIMIT :limit OFFSET :offset") suspend fun getImagesForPilotPicker(term: String, folderTerm: String, limit: Int, offset: Int): List<Asset>
    @Query("SELECT * FROM assets WHERE id IN (:ids) AND source != 'media-missing' AND category IN ('IMAGE','VIDEO') AND (lastIndexedAt IS NULL OR lastIndexedAt < modifiedAt) ORDER BY displayName COLLATE NOCASE ASC, modifiedAt ASC LIMIT :limit") suspend fun imagesNeedingOcrByIds(ids: List<Long>, limit: Int): List<Asset>
    @Query("SELECT COUNT(*) FROM assets WHERE id IN (:ids) AND source != 'media-missing' AND category IN ('IMAGE','VIDEO') AND (lastIndexedAt IS NULL OR lastIndexedAt < modifiedAt)") suspend fun countImagesNeedingOcrByIds(ids: List<Long>): Int
    @Query("SELECT * FROM assets WHERE id IN (:ids) AND source != 'media-missing' AND category IN ('IMAGE','VIDEO') AND (visualIndexedAt IS NULL OR visualIndexedAt < modifiedAt) ORDER BY displayName COLLATE NOCASE ASC, modifiedAt ASC LIMIT :limit") suspend fun getPendingVisualIndexesForIds(ids: List<Long>, limit: Int): List<Asset>
    @Query("SELECT COUNT(*) FROM assets WHERE id IN (:ids) AND source != 'media-missing' AND category IN ('IMAGE','VIDEO') AND (visualIndexedAt IS NULL OR visualIndexedAt < modifiedAt)") suspend fun countPendingVisualIndexesForIds(ids: List<Long>): Int
    @Query("UPDATE assets SET sizeBytes = :sizeBytes, modifiedAt = :modifiedAt WHERE id = :id") suspend fun updateFileMetadata(id: Long, sizeBytes: Long, modifiedAt: Long)
    @Query("SELECT COUNT(*) FROM assets WHERE source != 'media-missing' AND category IN ('IMAGE','VIDEO') AND (visualIndexedAt IS NULL OR visualIndexedAt < modifiedAt)") suspend fun countPendingVisualIndexes(): Int
    @Query("SELECT COUNT(*) FROM assets WHERE inTrash = 0 AND category = 'IMAGE' AND visualIndexedAt IS NOT NULL AND visualIndexedAt >= modifiedAt") suspend fun countVisualIndexed(): Int
    @Query("UPDATE assets SET visualDescription = :description, visualIndexedAt = :indexedAt WHERE id = :id") suspend fun updateVisualIndex(id: Long, description: String, indexedAt: Long)
    @Query("SELECT * FROM assets WHERE source != 'media-missing' AND category = 'IMAGE' AND (lastIndexedAt IS NULL OR lastIndexedAt < modifiedAt) AND length(note) = 0 AND length(COALESCE(userLabel,'')) = 0 ORDER BY modifiedAt DESC LIMIT :limit") suspend fun imagesNeedingOcr(limit: Int): List<Asset>
    @Query("SELECT COUNT(*) FROM assets WHERE source != 'media-missing' AND category = 'IMAGE' AND (lastIndexedAt IS NULL OR lastIndexedAt < modifiedAt) AND length(note) = 0 AND length(COALESCE(userLabel,'')) = 0") suspend fun countImagesNeedingOcr(): Int
    @Query("SELECT COUNT(*) FROM assets WHERE source != 'media-missing' AND category IN ('IMAGE','VIDEO') AND (lastIndexedAt IS NULL OR lastIndexedAt < modifiedAt)") suspend fun countPendingImageIndexes(): Int
    @Query("SELECT * FROM assets WHERE source != 'media-missing' AND category = 'AUDIO' AND (lastIndexedAt IS NULL OR lastIndexedAt < modifiedAt) ORDER BY displayName COLLATE NOCASE ASC, modifiedAt ASC LIMIT :limit") suspend fun getPendingAudioIndexes(limit: Int): List<Asset>
    @Query("SELECT * FROM assets WHERE id IN (:ids) AND source != 'media-missing' AND category = 'AUDIO' AND (lastIndexedAt IS NULL OR lastIndexedAt < modifiedAt) ORDER BY displayName COLLATE NOCASE ASC, modifiedAt ASC LIMIT :limit") suspend fun getPendingAudioIndexesForIds(ids: List<Long>, limit: Int): List<Asset>
    @Query("SELECT COUNT(*) FROM assets WHERE source != 'media-missing' AND category = 'AUDIO' AND (lastIndexedAt IS NULL OR lastIndexedAt < modifiedAt)") suspend fun countPendingAudioIndexes(): Int
    @Query("SELECT COUNT(*) FROM assets WHERE id IN (:ids) AND source != 'media-missing' AND category = 'AUDIO' AND (lastIndexedAt IS NULL OR lastIndexedAt < modifiedAt)") suspend fun countPendingAudioIndexesForIds(ids: List<Long>): Int
    @Query("UPDATE assets SET searchableText = '', lastIndexedAt = NULL WHERE id IN (:ids) AND source != 'media-missing' AND category = 'AUDIO'") suspend fun resetAudioIndexes(ids: List<Long>)
    @Query("SELECT * FROM assets WHERE id = :id") suspend fun get(id: Long): Asset?
    @Query("SELECT * FROM assets WHERE id IN (:ids)") suspend fun getMany(ids: List<Long>): List<Asset>
    @Query("SELECT * FROM assets WHERE inTrash = 1 AND trashedAt IS NOT NULL AND trashedAt <= :cutoff ORDER BY trashedAt") suspend fun getExpiredTrash(cutoff: Long): List<Asset>
    @Query("SELECT * FROM assets WHERE uri = :uri LIMIT 1") suspend fun getByUri(uri: String): Asset?
    @Query("SELECT * FROM assets WHERE source = 'device' AND category IN ('IMAGE','VIDEO','AUDIO') AND inTrash = 0 AND uri LIKE 'content://media/%'") suspend fun getDeviceMediaAssets(): List<Asset>
    @Query("SELECT * FROM assets WHERE source IN ('device','album-trash','media-missing') AND category = :category AND displayName = :name AND sizeBytes = :size") suspend fun findMovedMediaCandidates(category: String, name: String, size: Long): List<Asset>
    @Query("DELETE FROM assets WHERE uri = :uri AND source = 'device' AND inTrash = 0") suspend fun deleteDeviceMediaUri(uri: String): Int
    @Query("UPDATE assets SET source = 'media-missing', inTrash = 1, trashedAt = COALESCE(trashedAt, :now) WHERE id IN (:ids)") suspend fun markMediaUnavailable(ids: List<Long>, now: Long)
    @Query("SELECT * FROM assets WHERE source IN ('album-trash','media-missing')") suspend fun getExternalTrashRows(): List<Asset>
    @Query("SELECT id FROM assets WHERE source = 'album-trash' AND category IN ('IMAGE','VIDEO') AND lastIndexedAt IS NULL LIMIT 100") suspend fun pendingTrashOcrIds(): List<Long>
    @Query("SELECT id FROM assets WHERE source = 'album-trash' AND category IN ('IMAGE','VIDEO') AND visualIndexedAt IS NULL LIMIT 100") suspend fun pendingTrashVisualIds(): List<Long>
    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun insert(asset: Asset): Long
    @Query("UPDATE assets SET sourceFolder = :folder WHERE id = :id") suspend fun updateSourceFolder(id: Long, folder: String)
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun upsert(asset: Asset)
    @Query("UPDATE assets SET displayName = :name, note = :note WHERE id = :id") suspend fun updateDetails(id: Long, name: String, note: String)
    @Query("UPDATE assets SET userLabel = :name, note = :note WHERE id = :id") suspend fun updateDetailsWithLabel(id: Long, name: String?, note: String)
    @Query("UPDATE assets SET uri = :uri, displayName = :name, userLabel = NULL WHERE id = :id") suspend fun updateRenamedAsset(id: Long, uri: String, name: String)
    @Query("UPDATE assets SET inTrash = 1, trashedAt = :trashedAt WHERE id IN (:ids)") suspend fun moveToTrash(ids: List<Long>, trashedAt: Long)
    @Query("UPDATE assets SET inTrash = 0, trashedAt = NULL WHERE id IN (:ids)") suspend fun restoreFromTrash(ids: List<Long>)
    @Query("DELETE FROM assets WHERE id IN (:ids)") suspend fun deleteAssets(ids: List<Long>)
    @Query("UPDATE assets SET category = :category WHERE id IN (:ids)") suspend fun updateCategory(ids: List<Long>, category: String)
    @Query("SELECT COUNT(*) FROM assets WHERE inTrash = 1") fun observeTrashCount(): Flow<Int>
    @Query("SELECT COUNT(*) FROM assets") suspend fun count(): Int
}
