package com.example.personalassistant.data

import android.content.ContentResolver
import android.content.ContentValues
import android.content.ContentUris
import android.content.Context
import android.content.IntentSender
import android.app.RecoverableSecurityException
import kotlinx.coroutines.ensureActive
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.provider.DocumentsContract
import android.net.Uri
import android.os.Build
import android.Manifest
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext

class AssetRepository(private val context: Context, private val dao: AssetDao, val semanticDao: SemanticDao) {
    val assetDao: AssetDao get() = dao
    /** Indexes only pending text files, in small batches; unchanged files are never read again. */
    suspend fun indexPendingTextAssets(batchSize: Int = 32): Int = withContext(Dispatchers.IO) {
        var indexed = 0
        while (true) {
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            val batch = dao.getPendingTextIndexes(batchSize)
            if (batch.isEmpty()) break
            batch.forEach { asset ->
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                val text = runCatching { AssetTextExtractor.extract(context.contentResolver, Uri.parse(asset.uri), asset.displayName) }.getOrDefault("")
                dao.updateTextIndex(asset.id, text, System.currentTimeMillis().coerceAtLeast(asset.modifiedAt))
                indexed++
            }
        }
        indexed
    }
    /** Explicitly (re)extract text for the selected text-bearing assets and mark them indexed. */
    suspend fun indexTextAssets(ids: List<Long>): Int = withContext(Dispatchers.IO) {
        val textCategories = setOf(AssetCategory.TEXT.name, AssetCategory.WORD.name, AssetCategory.EXCEL.name, AssetCategory.PPT.name, AssetCategory.PDF.name)
        var indexed = 0
        ids.distinct().chunked(200).forEach { chunk ->
            dao.getMany(chunk).filter { !it.inTrash && it.category in textCategories }.forEach { asset ->
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                val text = runCatching { AssetTextExtractor.extract(context.contentResolver, Uri.parse(asset.uri), asset.displayName) }.getOrDefault("")
                dao.updateTextIndex(asset.id, text, System.currentTimeMillis().coerceAtLeast(asset.modifiedAt))
                if (text.isNotBlank()) indexed++
            }
        }
        indexed
    }
    suspend fun saveCapturedLink(rawUrl: String): Boolean = withContext(Dispatchers.IO) {
        val uri = runCatching { Uri.parse(rawUrl.trim()) }.getOrNull() ?: return@withContext false
        if (uri.scheme !in setOf("http", "https") || uri.host.isNullOrBlank()) return@withContext false
        val title = uri.lastPathSegment?.takeIf { it.isNotBlank() } ?: uri.host.orEmpty()
        dao.insert(Asset(uri = uri.toString(), displayName = title, mimeType = "text/uri-list", category = AssetCategory.OTHER.name,
            sizeBytes = 0L, modifiedAt = System.currentTimeMillis(), source = "capture-link", note = "悬浮窗收藏 · ${uri.host}")) != -1L
    }
    fun observe(category: AssetCategory?): Flow<List<Asset>> = if (category == null) dao.observeAll() else dao.observeCategory(category.name)
    fun observeTrash(): Flow<List<Asset>> = dao.observeTrash()
    fun observeTrashCount(): Flow<Int> = dao.observeTrashCount()
    suspend fun mediaTrashIntentSender(ids: List<Long>, trash: Boolean): IntentSender? = withContext(Dispatchers.IO) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return@withContext null
        val mediaUris = dao.getMany(ids).mapNotNull { asset -> Uri.parse(asset.uri).takeIf { it.authority == MediaStore.AUTHORITY } }
        if (mediaUris.isEmpty()) null else MediaStore.createTrashRequest(context.contentResolver, mediaUris, trash).intentSender
    }
    suspend fun moveToTrash(ids: List<Long>) = dao.moveToTrash(ids, System.currentTimeMillis())
    suspend fun restoreFromTrash(ids: List<Long>) = dao.restoreFromTrash(ids)
    suspend fun cleanupExpiredTrash(now: Long = System.currentTimeMillis()): Int = withContext(Dispatchers.IO) {
        val cutoff = now - 30L * 24 * 60 * 60 * 1000
        val expired = dao.getExpiredTrash(cutoff)
        val removed = mutableListOf<Long>()
        expired.forEach { asset ->
            val uri = Uri.parse(asset.uri)
            val deleted = when {
                uri.authority == MediaStore.AUTHORITY && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R -> true // MediaStore expires trashed media after about 30 days.
                DocumentsContract.isDocumentUri(context, uri) -> runCatching { DocumentsContract.deleteDocument(context.contentResolver, uri) }.getOrDefault(false)
                else -> false
            }
            if (deleted) removed.add(asset.id)
        }
        if (removed.isNotEmpty()) dao.deleteAssets(removed)
        removed.size
    }
    suspend fun updateCategory(ids: List<Long>, category: AssetCategory) = dao.updateCategory(ids, category.name)

    suspend fun searchByMetadata(query: String): List<Asset> = withContext(Dispatchers.IO) {
        val cleaned = query.trim().lowercase().filter { it.isLetterOrDigit() || it in "._-" }
        if (cleaned.isBlank()) return@withContext emptyList()
        val videoIntent = listOf("视频", "录像", "短片").any(cleaned::contains)
        val imageIntent = !videoIntent && listOf("图片", "照片", "婚纱", "新娘", "截图", "相册", "自拍", "风景").any(cleaned::contains)
        val category = if (imageIntent) AssetCategory.IMAGE.name else null
        val stopWords = setOf("这个", "那个", "一些", "什么", "帮我", "找一", "找下", "一下", "里面", "之前", "记得", "好像", "内容", "文章", "资料")
        val terms = if (cleaned.any { it.code in 0x3400..0x9FFF }) {
            (if (cleaned.length == 1) listOf(cleaned) else cleaned.windowed(2, 1).distinct())
                .filterNot { it in stopWords }.take(20)
        } else Regex("[\\p{L}\\p{N}._-]{2,}").findAll(cleaned).map { it.value }.distinct().take(12).toList().ifEmpty { listOf(cleaned) }
        val visionTerms = buildList {
            addAll(terms)
            when {
                "婚纱" in cleaned || "新娘" in cleaned -> addAll(listOf("婚礼", "新娘", "礼服", "白色婚纱", "婚纱照"))
                "礼服" in cleaned -> addAll(listOf("裙子", "连衣裙", "婚纱", "正装"))
                "婚礼" in cleaned -> addAll(listOf("婚纱", "新娘", "新郎", "礼服"))
            }
        }.distinct()
        val matches = linkedMapOf<Long, Asset>()
        if (cleaned.length >= 2) dao.searchByMetadataTerm(cleaned.take(40), category).forEach { matches[it.id] = it }
        visionTerms.forEach { term -> dao.searchByMetadataTerm(term, category).forEach { matches[it.id] = it } }
        matches.values.map { asset ->
            val metadata = "${asset.displayName} ${asset.userLabel.orEmpty()} ${asset.note} ${asset.category} ${asset.imageDescription} ${asset.visualDescription} ${asset.searchableText}".lowercase()
            val originalHits = terms.count { metadata.contains(it) }
            val visualHits = visionTerms.drop(terms.size).count { asset.imageDescription.contains(it, ignoreCase = true) || asset.visualDescription.contains(it, ignoreCase = true) }
            val bodyHits = terms.count { asset.searchableText.contains(it, ignoreCase = true) }
            asset to (originalHits * 2 + bodyHits * 4 + visualHits * 2 + if (asset.searchableText.contains(cleaned, ignoreCase = true)) 8 else 0)
        }.filter { (_, score) -> score >= 4 }
            .sortedWith(compareByDescending<Pair<Asset, Int>> { it.second }.thenByDescending { it.first.modifiedAt })
            .take(3).map { it.first }
    }

    suspend fun updateDetails(id: Long, name: String, note: String) {
        val current = dao.get(id)
        dao.updateDetailsWithLabel(id, name.trim().takeIf { it.isNotBlank() && it != current?.displayName }, note.trim())
    }

    class RenameNeedsConsent(val intentSender: IntentSender) : Exception("需要系统确认才能重命名此媒体文件")

    suspend fun renameAsset(asset: Asset, requestedName: String, consentGranted: Boolean = false) = withContext(Dispatchers.IO) {
        val newName = requestedName.trim()
        require(newName.isNotBlank()) { "文件名不能为空" }
        val uri = Uri.parse(asset.uri)
        val renamed = when {
            DocumentsContract.isDocumentUri(context, uri) -> DocumentsContract.renameDocument(context.contentResolver, uri, newName)
            uri.authority == MediaStore.AUTHORITY && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && !consentGranted -> {
                val request = MediaStore.createWriteRequest(context.contentResolver, listOf(uri))
                throw RenameNeedsConsent(request.intentSender)
            }
            else -> {
                try {
                    val changed = context.contentResolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.DISPLAY_NAME, newName) }, null, null)
                    if (changed > 0) uri else null
                } catch (e: RecoverableSecurityException) {
                    throw RenameNeedsConsent(e.userAction.actionIntent.intentSender)
                }
            }
        } ?: throw IOException("此文件提供方不支持重命名")
        dao.updateRenamedAsset(asset.id, renamed.toString(), newName)
    }

    fun requestMediaMove(files: List<Asset>): android.app.PendingIntent {
        require(Build.VERSION.SDK_INT >= 30)
        require(files.isNotEmpty() && files.all { Uri.parse(it.uri).authority == MediaStore.AUTHORITY && it.sourceFolder != null })
        return MediaStore.createWriteRequest(context.contentResolver, files.map { Uri.parse(it.uri) })
    }

    suspend fun moveMediaFile(file: Asset, destination: String) = withContext(Dispatchers.IO) {
        check(Build.VERSION.SDK_INT >= 30)
        val uri = Uri.parse(file.uri)
        require(uri.authority == MediaStore.AUTHORITY)
        val values = ContentValues().apply { put(MediaStore.MediaColumns.RELATIVE_PATH, destination.trimEnd('/') + "/") }
        if (context.contentResolver.update(uri, values, null, null) != 1) throw IOException("系统未能移动文件")
        dao.updateSourceFolder(file.id, destination)
    }

    suspend fun scanSharedDocuments(): Int = withContext(Dispatchers.IO) {
        val root = android.os.Environment.getExternalStorageDirectory().canonicalFile
        var added = 0
        for (file in root.walkTopDown().onEnter { directory ->
            val relative = directory.relativeTo(root).invariantSeparatorsPath
            relative != "Android" && !directory.name.startsWith(".") && runCatching {
                directory.canonicalFile == directory.absoluteFile
            }.getOrDefault(false)
        }) {
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            if (!file.isFile || file.name.startsWith(".") || file.canonicalFile != file.absoluteFile) continue
            val ext = file.extension.lowercase()
            val mime = android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
            val category = categoryFor(mime, file.name)
            if (category in listOf(AssetCategory.IMAGE, AssetCategory.VIDEO, AssetCategory.AUDIO)) continue
            val uri = androidx.core.content.FileProvider.getUriForFile(context, context.packageName + ".sharedfiles", file).toString()
            val previous = dao.getByUri(uri)
            val asset = Asset(
                uri = uri, displayName = file.name, mimeType = mime, category = category.name,
                sizeBytes = file.length(), modifiedAt = file.lastModified(), source = "shared",
                sourceFolder = file.parentFile?.relativeTo(root)?.invariantSeparatorsPath
            )
            if (previous == null) {
                if (dao.insert(asset) != -1L) added++
            } else if (previous.sizeBytes != asset.sizeBytes || previous.modifiedAt != asset.modifiedAt) {
                dao.upsert(previous.copy(sizeBytes = asset.sizeBytes, modifiedAt = asset.modifiedAt))
            }
        }
        added
    }

    suspend fun scanAuthorizedMedia(): Int = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        val has = { permission: String -> ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED }
        val partialVisual = Build.VERSION.SDK_INT >= 34 && has("android.permission.READ_MEDIA_VISUAL_USER_SELECTED")
        val canReadAll = Build.VERSION.SDK_INT < 33 && has(Manifest.permission.READ_EXTERNAL_STORAGE)
        val fullyScanned = mutableSetOf<String>()
        val seenUris = mutableSetOf<String>()
        val collections = buildList {
            if (canReadAll || has(Manifest.permission.READ_MEDIA_IMAGES) || partialVisual) add(Triple(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, "image/*", AssetCategory.IMAGE.name to (canReadAll || has(Manifest.permission.READ_MEDIA_IMAGES))))
            if (canReadAll || has(Manifest.permission.READ_MEDIA_VIDEO) || partialVisual) add(Triple(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, "video/*", AssetCategory.VIDEO.name to (canReadAll || has(Manifest.permission.READ_MEDIA_VIDEO))))
            if (canReadAll || (Build.VERSION.SDK_INT >= 33 && has(Manifest.permission.READ_MEDIA_AUDIO))) add(Triple(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, "audio/*", AssetCategory.AUDIO.name to (canReadAll || has(Manifest.permission.READ_MEDIA_AUDIO))))
        }
        var scanned = 0
        collections.forEach { (collection, mime, scanInfo) ->
            val (category, fullAccess) = scanInfo
            val folderColumn = if (Build.VERSION.SDK_INT >= 29) MediaStore.MediaColumns.RELATIVE_PATH else "_data"
            val projection = arrayOf(folderColumn, MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.MIME_TYPE, MediaStore.MediaColumns.SIZE, MediaStore.MediaColumns.DATE_MODIFIED)
            try {
                val cursor = resolver.query(collection, projection, null, null, "${MediaStore.MediaColumns.DATE_MODIFIED} DESC") ?: return@forEach
                cursor.use {
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
                val nameCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
                val mimeCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.MIME_TYPE)
                val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE)
                val dateCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_MODIFIED)
                while (cursor.moveToNext()) {
                    val id = cursor.getLong(idCol)
                    val uri = ContentUris.withAppendedId(collection, id)
                    seenUris += uri.toString()
                    val name = cursor.getString(nameCol) ?: "未命名文件"
                    val location = cursor.getString(cursor.getColumnIndexOrThrow(folderColumn))
                    val folder = if (Build.VERSION.SDK_INT >= 29) location?.trimEnd('/') else location?.substringBeforeLast('/', "")
                    val asset = Asset(uri = uri.toString(), displayName = name, mimeType = cursor.getString(mimeCol) ?: mime,
                        category = categoryFor(cursor.getString(mimeCol) ?: mime, name).name,
                        sizeBytes = cursor.getLong(sizeCol), modifiedAt = cursor.getLong(dateCol) * 1000,
                        sourceFolder = folder)
                    val existing = dao.getByUri(asset.uri)
                    val moved = if (existing == null) dao.findMovedMediaCandidates(asset.category, asset.displayName, asset.sizeBytes)
                        .filter { it.uri !in seenUris }.singleOrNull() else null
                    val previous = existing ?: moved
                    if (previous == null) dao.insert(asset) else {
                        val unchanged = previous.modifiedAt == asset.modifiedAt
                        dao.upsert(asset.copy(
                            id = previous.id, note = previous.note, userLabel = previous.userLabel,
                            lastIndexedAt = if (unchanged) previous.lastIndexedAt else null,
                            visionLabels = if (unchanged) previous.visionLabels else "",
                            imageDescription = if (unchanged) previous.imageDescription else "",
                            visualDescription = if (unchanged) previous.visualDescription else "",
                            visualIndexedAt = if (unchanged) previous.visualIndexedAt else null,
                            source = previous.source, inTrash = previous.inTrash, trashedAt = previous.trashedAt
                        ))
                    }
                    scanned++
                }
                }
                if (fullAccess) fullyScanned += category
            } catch (_: SecurityException) { /* Partial Android media permissions must not trigger stale-entry cleanup. */ }
            catch (_: Exception) { /* A failed provider query is not proof that its media disappeared. */ }
        }
        // Reconcile only fully readable MediaStore categories. This removes stale app-library rows,
        // never the underlying photos/videos/audio, and leaves SAF-imported or partially visible media alone.
        if (fullyScanned.isNotEmpty()) {
            val stale = dao.getDeviceMediaAssets().filter { it.category in fullyScanned && it.uri !in seenUris }
            stale.forEach { semanticDao.deleteChunksFor(it.id) }
            stale.map { it.id }.chunked(500).forEach { dao.deleteAssets(it) }
        }
        scanned
    }

    /** Fast path for MediaStore row notifications; avoids a full library scan for one changed file. */
    suspend fun syncChangedMedia(uri: Uri): Boolean = withContext(Dispatchers.IO) {
        if (uri.authority != MediaStore.AUTHORITY || uri.lastPathSegment?.toLongOrNull() == null) return@withContext false
        val path = uri.path.orEmpty()
        val category = when {
            "/images/" in path -> AssetCategory.IMAGE.name
            "/video/" in path || "/videos/" in path -> AssetCategory.VIDEO.name
            "/audio/" in path -> AssetCategory.AUDIO.name
            else -> return@withContext false
        }
        val folderColumn = if (Build.VERSION.SDK_INT >= 29) MediaStore.MediaColumns.RELATIVE_PATH else "_data"
        val projection = arrayOf(folderColumn, MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.MIME_TYPE,
            MediaStore.MediaColumns.SIZE, MediaStore.MediaColumns.DATE_MODIFIED)
        val row = try { resolverQuery(uri, projection) } catch (_: Exception) { return@withContext false }
        if (row == null) {
            val old = dao.getByUri(uri.toString()) ?: return@withContext true
            semanticDao.deleteChunksFor(old.id)
            dao.deleteDeviceMediaUri(uri.toString())
            return@withContext true
        }
        val name = row.name
        val mime = row.mime
        val size = row.size
        val modified = row.modified
        val folder = row.folder
        val existing = dao.getByUri(uri.toString())
        val movedCandidate = if (existing == null) dao.findMovedMediaCandidates(category, name, size).singleOrNull() else null
        val previous = existing ?: movedCandidate
        val unchanged = previous != null && previous.sizeBytes == size && previous.modifiedAt == modified
        val updated = Asset(uri = uri.toString(), displayName = name, mimeType = mime, category = category,
            sizeBytes = size, modifiedAt = modified, sourceFolder = folder, id = previous?.id ?: 0,
            source = previous?.source ?: "device", note = previous?.note.orEmpty(), userLabel = previous?.userLabel,
            inTrash = previous?.inTrash ?: false, trashedAt = previous?.trashedAt,
            visionLabels = if (unchanged) previous?.visionLabels.orEmpty() else "",
            imageDescription = if (unchanged) previous?.imageDescription.orEmpty() else "",
            searchableText = if (unchanged) previous?.searchableText.orEmpty() else "",
            lastIndexedAt = if (unchanged) previous?.lastIndexedAt else null,
            visualDescription = if (unchanged) previous?.visualDescription.orEmpty() else "",
            visualIndexedAt = if (unchanged) previous?.visualIndexedAt else null)
        dao.upsert(updated)
        true
    }

    private data class MediaStoreRow(val name: String, val mime: String, val size: Long, val modified: Long, val folder: String?)

    private fun resolverQuery(uri: Uri, projection: Array<String>): MediaStoreRow? {
        val cursor = context.contentResolver.query(uri, projection, null, null, null)
            ?: throw IOException("媒体库暂时无法读取该文件记录")
        cursor.use {
            if (!it.moveToFirst()) return null
            val name = it.getString(1) ?: "未命名文件"
            val mime = it.getString(2) ?: "application/octet-stream"
            val size = it.getLong(3).coerceAtLeast(0)
            val modified = it.getLong(4) * 1000
            val location = it.getString(0)
            val folder = if (Build.VERSION.SDK_INT >= 29) location?.trimEnd('/') else location?.substringBeforeLast('/', "")
            return MediaStoreRow(name, mime, size, modified, folder)
        }
    }

    private fun documentFolder(uri: Uri): String? {
        if (uri.authority != "com.android.externalstorage.documents") return null
        val id = runCatching { DocumentsContract.getDocumentId(uri) }.getOrNull() ?: return null
        val volume = id.substringBefore(':')
        val path = id.substringAfter(':', "")
        val parent = path.substringBeforeLast('/', "")
        return if (volume == "primary") parent else listOf(volume, parent).filter { it.isNotEmpty() }.joinToString("/")
    }

    suspend fun importDocument(uri: Uri, grantedFlags: Int): Boolean = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        val (name, size, mime) = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst()) Triple(c.getString(0) ?: "导入文件", c.getLong(1).coerceAtLeast(0), resolver.getType(uri) ?: "application/octet-stream")
            else Triple("导入文件", 0L, resolver.getType(uri) ?: "application/octet-stream")
        } ?: Triple("导入文件", 0L, resolver.getType(uri) ?: "application/octet-stream")
        try { resolver.takePersistableUriPermission(uri, grantedFlags and (android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION)) } catch (_: SecurityException) { }
        dao.insert(Asset(uri = uri.toString(), displayName = name, mimeType = mime, category = categoryFor(mime, name).name, sizeBytes = size, modifiedAt = System.currentTimeMillis(), source = "import", sourceFolder = documentFolder(uri))) != -1L
    }
}
