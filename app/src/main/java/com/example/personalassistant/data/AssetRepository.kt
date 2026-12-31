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

data class MediaScanProgress(val scanned: Int = 0, val total: Int = 0, val stage: String = "准备扫描") {
    val percent: Float get() = if (total <= 0) 0f else (scanned * 1000 / total).coerceIn(0, 1000) / 10f
}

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
                val text = try { extractSearchableText(asset) }
                catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (_: Exception) { "" }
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
            dao.getMany(chunk).filter { it.source != "media-missing" && it.category in textCategories }.forEach assetLoop@{ asset ->
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                val text = try { extractSearchableText(asset) }
                catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (_: Exception) { "" }
                dao.updateTextIndex(asset.id, text, System.currentTimeMillis().coerceAtLeast(asset.modifiedAt))
                if (text.isNotBlank()) indexed++
            }
        }
        indexed
    }
    private suspend fun extractSearchableText(asset: Asset): String =
        if (asset.category == AssetCategory.PDF.name) PdfOcrExtractor.extract(context, Uri.parse(asset.uri))
        else AssetTextExtractor.extract(context.contentResolver, Uri.parse(asset.uri), asset.displayName)
    /** Writes edited plain text back to the asset's original TXT file, keeping its charset/BOM, then refreshes metadata. */
    suspend fun saveTextAsset(asset: Asset, text: String): Asset = withContext(Dispatchers.IO) {
        val uri = Uri.parse(asset.uri)
        val original = runCatching { context.contentResolver.openInputStream(uri)?.use { it.readBytes() } }.getOrNull()
        val (charset, bom) = textWriteEncoding(original)
        // Keep the file's original line-ending style (CRLF for Windows-style novels, LF otherwise).
        val usesCrlf = original != null && runCatching {
            String(original, bom.size, original.size - bom.size, charset).contains("\r\n")
        }.getOrDefault(false)
        val normalizedText = if (usesCrlf) text.replace("\r\n", "\n").replace("\n", "\r\n") else text
        val body = normalizedText.toByteArray(charset)
        val bytes = if (bom.isEmpty()) body else bom + body
        val written = runCatching {
            context.contentResolver.openOutputStream(uri, "wt")?.use { it.write(bytes) } != null
        }.getOrDefault(false)
        if (!written) {
            // FileProvider URIs created by the shared-storage scan map back to the real file under external storage.
            val file = uri.path?.removePrefix("/shared/")?.let { java.io.File(android.os.Environment.getExternalStorageDirectory(), it) }
            if (uri.authority == context.packageName + ".sharedfiles" && file != null) file.writeBytes(bytes)
            else throw IOException("无法写入该 TXT 文件，请检查存储权限")
        }
        val now = System.currentTimeMillis()
        dao.updateFileMetadata(asset.id, bytes.size.toLong(), now)
        asset.copy(sizeBytes = bytes.size.toLong(), modifiedAt = now)
    }
    private fun textWriteEncoding(original: ByteArray?): Pair<java.nio.charset.Charset, ByteArray> {
        val b = original ?: return Charsets.UTF_8 to ByteArray(0)
        if (b.size >= 3 && b[0] == 0xEF.toByte() && b[1] == 0xBB.toByte() && b[2] == 0xBF.toByte()) return Charsets.UTF_8 to byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())
        if (b.size >= 2 && b[0] == 0xFF.toByte() && b[1] == 0xFE.toByte()) return Charsets.UTF_16LE to byteArrayOf(0xFF.toByte(), 0xFE.toByte())
        if (b.size >= 2 && b[0] == 0xFE.toByte() && b[1] == 0xFF.toByte()) return Charsets.UTF_16BE to byteArrayOf(0xFE.toByte(), 0xFF.toByte())
        val sampleSize = minOf(b.size, 8192)
        val evenZeros = (0 until sampleSize).count { it % 2 == 0 && b[it] == 0.toByte() }
        val oddZeros = (0 until sampleSize).count { it % 2 != 0 && b[it] == 0.toByte() }
        if (oddZeros > 4 && oddZeros > evenZeros * 4) return Charsets.UTF_16LE to ByteArray(0)
        if (evenZeros > 4 && evenZeros > oddZeros * 4) return Charsets.UTF_16BE to ByteArray(0)
        val sample = b.copyOf(sampleSize)
        val strict = Charsets.UTF_8.newDecoder().onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
        // decode(in, out, endOfInput) reports malformed input through CoderResult instead of throwing.
        val result = runCatching { strict.decode(java.nio.ByteBuffer.wrap(sample), java.nio.CharBuffer.allocate(sampleSize + 4), false) }.getOrNull()
        return (if (result != null && !result.isError) Charsets.UTF_8 else java.nio.charset.Charset.forName("GB18030")) to ByteArray(0)
    }
    suspend fun saveCapturedLink(rawUrl: String): Boolean = withContext(Dispatchers.IO) {
        val uri = runCatching { Uri.parse(rawUrl.trim()) }.getOrNull() ?: return@withContext false
        if (uri.scheme !in setOf("http", "https") || uri.host.isNullOrBlank()) return@withContext false
        val title = uri.lastPathSegment?.takeIf { it.isNotBlank() } ?: uri.host.orEmpty()
        dao.insert(Asset(uri = uri.toString(), displayName = title, mimeType = "text/uri-list", category = AssetCategory.OTHER.name,
            sizeBytes = 0L, modifiedAt = System.currentTimeMillis(), source = "capture-link", note = "悬浮窗收藏 · ${uri.host}")) != -1L
    }
    fun observe(category: AssetCategory?): Flow<List<Asset>> = if (category == null) dao.observeAll() else dao.observeCategory(category.name)
    suspend fun searchByName(query: String, category: AssetCategory?): List<Asset> = withContext(Dispatchers.IO) {
        val term = query.trim().take(120)
        if (term.isBlank()) emptyList() else dao.searchByNameTerm(term, category?.name)
    }
    fun observeTrash(): Flow<List<Asset>> = dao.observeTrash()
    fun observeTrashCount(): Flow<Int> = dao.observeTrashCount()
    suspend fun mediaTrashIntentSender(ids: List<Long>, trash: Boolean): IntentSender? = withContext(Dispatchers.IO) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return@withContext null
        val mediaUris = dao.getMany(ids).mapNotNull { asset -> Uri.parse(asset.uri).takeIf { it.authority == MediaStore.AUTHORITY } }
        if (mediaUris.isEmpty()) null else MediaStore.createTrashRequest(context.contentResolver, mediaUris, trash).intentSender
    }
    suspend fun moveToTrash(ids: List<Long>) = dao.moveToTrash(ids, System.currentTimeMillis())
    suspend fun restoreFromTrash(ids: List<Long>) {
        val allowed = dao.getMany(ids).filter {
            it.source != "media-missing" && (it.source != "album-trash" || Uri.parse(it.uri).authority == MediaStore.AUTHORITY)
        }
        require(allowed.size == ids.size) { "小米相册回收站里的原图请在相册恢复；永久删除的原文件无法恢复。" }
        dao.restoreFromTrash(allowed.map(Asset::id))
    }
    suspend fun cleanupExpiredTrash(now: Long = System.currentTimeMillis()): Int = withContext(Dispatchers.IO) {
        val cutoff = now - com.example.personalassistant.TRASH_RETENTION_MS
        val expired = dao.getExpiredTrash(cutoff).filterNot {
            it.category == AssetCategory.IMAGE.name || it.category == AssetCategory.VIDEO.name
        }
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

    data class SearchPage(val assets: List<Asset>, val evidence: Map<Long, String>)

    suspend fun searchGlobalText(
        query: String, category: String?, expansions: List<String> = emptyList(), limit: Int? = null
    ): SearchPage = withContext(Dispatchers.IO) {
        val literal = dao.searchByMetadataTerm(query.trim(), category, limit ?: -1)
        val plan = KnowledgeSearch.parse(query, expansions)
            ?: return@withContext SearchPage(literal, emptyMap())
        val scores = mutableMapOf<Long, KnowledgeSearch.Hit>()
        var total = 0
        var after = Long.MIN_VALUE
        while (true) {
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            val rows = dao.searchPage(after, category)
            if (rows.isEmpty()) break
            total += rows.size
            for (row in rows) {
                plan.match(row.visualDescription, row.ocr, row.metadata, row.body)?.let { scores[row.id] = it }
            }
            after = rows.last().id
        }
        after = Long.MIN_VALUE
        while (true) {
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            val chunks = dao.searchChunkPage(after, category)
            if (chunks.isEmpty()) break
            for (chunk in chunks) {
                val hit = plan.match("", "", "", chunk.text) ?: continue
                if (hit.score > (scores[chunk.assetId]?.score ?: 0)) scores[chunk.assetId] = hit
            }
            after = chunks.last().cursorId
        }
        val exact = literal.mapTo(hashSetOf()) { it.id }
        val ids = plan.rank(scores, total).filterNot { it in exact }.take(limit ?: 100)
        val assets = if (ids.isEmpty()) emptyMap() else dao.matchedAssets(ids).associateBy { it.id }
        val ordered = literal + ids.mapNotNull(assets::get)
        SearchPage(ordered, scores.filterKeys { it in assets || it in exact }.mapValues { (_, hit) ->
            "${hit.source} · ${hit.excerpt}"
        })
    }

    suspend fun retrieveResources(query: String, category: String?, expansions: List<String>): SearchPage {
        val page = searchGlobalText(query, category, expansions, limit = 10)
        if (page.assets.size >= 10) return page.copy(assets = page.assets.take(10))
        val assets = page.assets.toMutableList()
        for (phrase in (listOf(query) + expansions).distinct()) {
            for (asset in searchByMetadata(phrase, category)) {
                if (assets.none { it.id == asset.id }) assets.add(asset)
                if (assets.size == 10) return page.copy(assets = assets)
            }
        }
        return page.copy(assets = assets)
    }

    suspend fun searchByMetadata(query: String, categoryOverride: String? = null, inferCategory: Boolean = true): List<Asset> = withContext(Dispatchers.IO) {
        val cleaned = query.trim().lowercase().filter { it.isLetterOrDigit() || it in "._-" }
        if (cleaned.isBlank()) return@withContext emptyList()
        val videoIntent = listOf("视频", "录像", "短片").any(cleaned::contains)
        val imageIntent = !videoIntent && listOf("图片", "照片", "婚纱", "新娘", "截图", "相册", "自拍", "风景").any(cleaned::contains)
        val category = categoryOverride ?: if (inferCategory && imageIntent) AssetCategory.IMAGE.name else null
        val subject = query.trim().replaceFirst(Regex("^(?:帮我|请)?(?:在本地|本地|在资源库)?(?:搜一下|搜索|搜|找一下|查找|找)(?:一张|一幅|一下|一条|一个|张)?\\s*"), "").trim().trim('。', '？', '?', '！', '!').ifBlank { query.trim() }
        val core = subject.lowercase().filter { it.isLetterOrDigit() || it in "._-" }
        val stopWords = setOf("图片", "照片", "视频", "音频", "这个", "那个", "一些", "什么", "帮我", "找一", "找下", "一下", "里面", "之前", "记得", "好像", "内容", "文章", "资料")
        val terms = if (core.any { it.code in 0x3400..0x9FFF }) {
            (if (core.length == 1) listOf(core) else core.windowed(2, 1).distinct())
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
        val excerpts = semanticDao.matchingIndexText(subject, category).associate { it.assetId to it.text }
        dao.searchByMetadataTerm(query.trim(), category).forEach { matches[it.id] = it }
        if (subject != query.trim()) dao.searchByMetadataTerm(subject, category).forEach { matches[it.id] = it }
        visionTerms.forEach { term -> dao.searchByMetadataTerm(term, category).forEach { matches[it.id] = it } }
        matches.values.map { original ->
            val excerpt = excerpts[original.id]
            val asset = if (excerpt == null || original.searchableText.contains(excerpt)) original
                else original.copy(searchableText = excerpt + "\n" + original.searchableText)
            val labels = listOf(asset.displayName, asset.userLabel.orEmpty(), asset.note, asset.sourceFolder.orEmpty(), asset.visionLabels, asset.imageDescription, asset.visualDescription, asset.searchableText)
            val metadata = labels.joinToString(" ").lowercase()
            val exactSubject = labels.any { it.contains(subject, ignoreCase = true) }
            val originalHits = terms.count { metadata.contains(it) }
            val visualHits = visionTerms.drop(terms.size).count { asset.imageDescription.contains(it, ignoreCase = true) || asset.visualDescription.contains(it, ignoreCase = true) }
            val bodyHits = terms.count { asset.searchableText.contains(it, ignoreCase = true) }
            asset to (originalHits * 4 + bodyHits * 4 + visualHits * 2 + if (exactSubject) 32 else 0)
        }.filter { (_, score) -> score >= 4 }
            .sortedWith(compareByDescending<Pair<Asset, Int>> { it.second }.thenByDescending { it.first.modifiedAt })
            .take(10).map { it.first }
    }

    suspend fun updateDetails(id: Long, name: String, note: String) {
        val current = dao.get(id)
        dao.updateDetailsWithLabel(id, name.trim().takeIf { it.isNotBlank() && it != current?.displayName }, note.trim())
    }

    class RenameNeedsConsent(val intentSender: IntentSender) : Exception("需要系统确认才能重命名此媒体文件")

    private val albums by lazy { context.getSharedPreferences("created-albums", Context.MODE_PRIVATE) }

    suspend fun emptyAlbumPaths(): Set<String> = withContext(Dispatchers.IO) {
        val paths = albums.getStringSet("paths", emptySet()).orEmpty().toSet()
        if (Build.VERSION.SDK_INT < 30 || !android.os.Environment.isExternalStorageManager()) paths
        else {
            val root = android.os.Environment.getExternalStorageDirectory()
            paths.filterTo(mutableSetOf()) { java.io.File(root, it).isDirectory }
        }
    }

    suspend fun createAlbum(name: String, existing: Set<String>): String = withContext(Dispatchers.IO) {
        require(name.isNotBlank() && !name.startsWith('.') && !name.endsWith('.') &&
            name.toByteArray().size <= 240 && !unsafeName.containsMatchIn(name)) { "请使用有效的相册名，不能包含路径符或特殊符号" }
        val path = "Pictures/$name"
        val saved = emptyAlbumPaths()
        require((existing + saved).none { it.trimEnd('/').equals(path, ignoreCase = true) }) { "相册已存在，请换个名称" }
        if (Build.VERSION.SDK_INT < 30 || android.os.Environment.isExternalStorageManager()) {
            val root = android.os.Environment.getExternalStorageDirectory().canonicalFile
            val folder = java.io.File(root, path)
            require(folder.canonicalFile == folder.absoluteFile && !folder.exists()) { "该位置已存在同名文件或相册" }
            check(folder.mkdirs()) { "无法创建相册，请检查存储权限" }
        }
        // With scoped storage MediaStore creates the folder when the first image arrives.
        check(albums.edit().putStringSet("paths", saved + path).commit()) { "相册信息保存失败" }
        path
    }

    suspend fun renameAlbum(path: String, requested: String): String = withContext(Dispatchers.IO) {
        val name = requested.trim()
        require(name.isNotEmpty() && !name.startsWith('.') && !name.endsWith('.') &&
            name.toByteArray().size <= 240 && !unsafeName.containsMatchIn(name)) { "请输入有效的相册名称" }
        val src = path.trimEnd('/')
        require(src.contains('/') && src.split('/').none { it.isBlank() || it.startsWith('.') } &&
            !src.startsWith("Android/", true) && !src.contains('\\')) { "系统目录或受保护目录不能改名" }
        val dest = src.substringBeforeLast('/') + "/" + name
        if (dest == src) return@withContext src
        val saved = albums.getStringSet("paths", emptySet()).orEmpty().toSet()
        val root = android.os.Environment.getExternalStorageDirectory().canonicalFile
        val old = java.io.File(root, src)
        val target = java.io.File(root, dest)
        val allowed = Build.VERSION.SDK_INT < 30 || android.os.Environment.isExternalStorageManager()
        val virtual = !allowed && src in saved && dao.activeAlbumCount(src) == 0
        check(allowed || virtual) { "请先在系统设置中为本应用开启所有文件访问权限" }
        require(saved.none { it.equals(dest, true) } && !target.exists() && dao.activeAlbumCount(dest) == 0) {
            "同一目录已有同名文件或相册"
        }
        val updated = saved.mapTo(mutableSetOf()) {
            if (it == src || it.startsWith("$src/")) dest + it.removePrefix(src) else it
        }
        if (!virtual) {
            require(old.canonicalFile == old.absoluteFile && target.canonicalFile == target.absoluteFile &&
                old.isDirectory && old.parentFile == target.parentFile) { "相册路径无效，请重新扫描" }
            check(old.renameTo(target)) { "系统未允许修改此文件夹，请检查文件权限" }
        }
        try {
            check(albums.edit().putStringSet("paths", updated).commit()) { "相册信息保存失败" }
            dao.renameAlbumPaths(src, dest, Uri.fromFile(old).toString() + "/", Uri.fromFile(target).toString() + "/",
                "content://"+context.packageName+".sharedfiles/shared/"+Uri.encode(src, "/")+"/",
                "content://"+context.packageName+".sharedfiles/shared/"+Uri.encode(dest, "/")+"/")
        } catch (e: Exception) {
            if (!virtual && !target.renameTo(old)) error("目录已改名，索引更新失败，请重新扫描")
            albums.edit().putStringSet("paths", saved).commit()
            throw e
        }
        dest
    }

    private val unsafeName = Regex("""[\\/:*?"<>|\p{Cc}]""")

    suspend fun renameAsset(asset: Asset, requestedName: String, consentGranted: Boolean = false) = withContext(Dispatchers.IO) {
        val newName = requestedName.trim()
        require(newName.isNotBlank() && !newName.startsWith('.') && !newName.endsWith('.') &&
            newName.toByteArray().size <= 255 && !unsafeName.containsMatchIn(newName)) { "请检查文件名，不能包含路径符、特殊符号或以点开头" }
        if (newName == asset.displayName) return@withContext
        val uri = Uri.parse(asset.uri)
        if (asset.inTrash) {
            dao.updateDetailsWithLabel(asset.id, newName.takeUnless { it == asset.displayName }, asset.note)
            return@withContext
        }
        val renamed = when {
            uri.authority == context.packageName + ".sharedfiles" || uri.scheme == "file" -> {
                val root = android.os.Environment.getExternalStorageDirectory().canonicalFile
                val file = if (uri.scheme == "file") java.io.File(checkNotNull(uri.path))
                else java.io.File(root, checkNotNull(uri.path).removePrefix("/shared/"))
                require(file.isFile && file.canonicalFile == file.absoluteFile &&
                    file.toPath().startsWith(root.toPath()) && file.name == asset.displayName) { "文件位置已变化，请重新扫描" }
                val target = java.io.File(file.parentFile, newName)
                require(!target.exists()) { "已存在同名文件" }
                val newUri = if (uri.scheme == "file") Uri.fromFile(target)
                    else androidx.core.content.FileProvider.getUriForFile(context, context.packageName + ".sharedfiles", target)
                java.nio.file.Files.move(file.toPath(), target.toPath())
                newUri
            }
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

    suspend fun gallerySnapshot(indexed: List<Asset>): List<Asset> = withContext(Dispatchers.IO) {
        check(Build.VERSION.SDK_INT >= 30) { "相册整理需要 Android 11 或更新版本" }
        val collection = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val known = indexed.associateBy { Uri.parse(it.uri).lastPathSegment }
        val columns = arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.MIME_TYPE, MediaStore.MediaColumns.RELATIVE_PATH)
        context.contentResolver.query(collection, columns, null, null, null)?.use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    val mediaId = cursor.getLong(0)
                    val name = cursor.getString(1) ?: continue
                    val mime = cursor.getString(2) ?: continue
                    val folder = cursor.getString(3)?.trimEnd('/') ?: continue
                    val uri = ContentUris.withAppendedId(collection, mediaId).toString()
                    val existing = known[mediaId.toString()]
                    add(existing?.copy(uri = uri, displayName = name, mimeType = mime, sourceFolder = folder)
                        ?: Asset(id = -mediaId, uri = uri, displayName = name, mimeType = mime,
                            category = AssetCategory.IMAGE.name, sizeBytes = 0, modifiedAt = 0, sourceFolder = folder))
                }
            }
        }.orEmpty()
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
        val sourcePath = context.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.RELATIVE_PATH),
            null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0)?.trimEnd('/') else null
        }
        if (sourcePath == null || sourcePath != file.sourceFolder?.trimEnd('/')) {
            throw IOException("文件夹位置已变化，请刷新资源库后重试")
        }
        val values = ContentValues().apply { put(MediaStore.MediaColumns.RELATIVE_PATH, destination.trimEnd('/') + "/") }
        if (context.contentResolver.update(uri, values, null, null) != 1) throw IOException("系统未能移动文件")
        dao.updateSourceFolder(file.id, destination)
    }

    suspend fun scanSharedDocuments(onProgress: suspend (MediaScanProgress) -> Unit = {}): Int = withContext(Dispatchers.IO) {
        val root = android.os.Environment.getExternalStorageDirectory().canonicalFile
        fun sharedFiles(): Sequence<java.io.File> = root.walkTopDown().onEnter { directory ->
            val relative = directory.relativeTo(root).invariantSeparatorsPath
            relative != "Android" && !directory.name.startsWith(".") && runCatching {
                directory.canonicalFile == directory.absoluteFile
            }.getOrDefault(false)
        }.filter { file ->
            if (!file.isFile || file.name.startsWith(".") || file.canonicalFile != file.absoluteFile) return@filter false
            val ext = file.extension.lowercase()
            val mime = android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
            categoryFor(mime, file.name) !in listOf(AssetCategory.IMAGE, AssetCategory.VIDEO, AssetCategory.AUDIO)
        }
        onProgress(MediaScanProgress(0, 0, "正在盘点共享存储文件"))
        val total = sharedFiles().count()
        onProgress(MediaScanProgress(0, total, "正在扫描文本、PDF、Office 和其他文件"))
        var added = 0
        var scanned = 0
        for (file in sharedFiles()) {
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            val ext = file.extension.lowercase()
            val mime = android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
            val category = categoryFor(mime, file.name)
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
            scanned++
            if (scanned % 50 == 0 || scanned == total) onProgress(MediaScanProgress(scanned, total, "正在扫描文本、PDF、Office 和其他文件"))
        }
        if (total == 0) onProgress(MediaScanProgress(0, 0, "共享存储中没有可扫描的文档或其他文件"))
        added
    }

    suspend fun scanAuthorizedMedia(onProgress: suspend (MediaScanProgress) -> Unit = {}): Int = withContext(Dispatchers.IO) {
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
        val collectionNames = mapOf(AssetCategory.IMAGE.name to "图片", AssetCategory.VIDEO.name to "视频", AssetCategory.AUDIO.name to "音频")
        val total = collections.sumOf { (collection, _, _) ->
            runCatching {
                resolver.query(collection, arrayOf(MediaStore.MediaColumns._ID), null, null, null)?.use { it.count } ?: 0
            }.getOrDefault(0)
        }
        onProgress(MediaScanProgress(0, total, "开始读取媒体列表"))
        var scanned = 0
        collections.forEach { (collection, mime, scanInfo) ->
            val (category, fullAccess) = scanInfo
            onProgress(MediaScanProgress(scanned, total, "正在扫描${collectionNames[category] ?: "媒体"}"))
            val folderColumn = if (Build.VERSION.SDK_INT >= 29) MediaStore.MediaColumns.RELATIVE_PATH else "_data"
            val projection = arrayOf(folderColumn, MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.MIME_TYPE, MediaStore.MediaColumns.SIZE, MediaStore.MediaColumns.DATE_MODIFIED) +
                if (Build.VERSION.SDK_INT >= 30) arrayOf(MediaStore.MediaColumns.IS_TRASHED) else emptyArray()
            try {
                val cursor = (if (Build.VERSION.SDK_INT >= 30) resolver.query(collection, projection,
                    android.os.Bundle().apply { putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_INCLUDE) }, null)
                    else resolver.query(collection, projection, null, null, null)) ?: return@forEach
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
                    val isTrash = Build.VERSION.SDK_INT >= 30 && cursor.getInt(6) != 0
                    val existing = dao.getByUri(asset.uri)
                    val moved = if (existing == null) dao.findMovedMediaCandidates(asset.category, asset.displayName, asset.sizeBytes)
                        .filter { it.uri !in seenUris }.singleOrNull() else null
                    val previous = existing ?: moved
                    val state = syncMediaTrashState(asset, previous, isTrash)
                    if (previous == null) dao.insert(state) else {
                        val unchanged = previous.sizeBytes == asset.sizeBytes &&
                            (previous.modifiedAt == asset.modifiedAt || isTrash || previous.inTrash)
                        dao.upsert(state.copy(
                            id = previous.id, note = previous.note, userLabel = previous.userLabel,
                            lastIndexedAt = if (unchanged) previous.lastIndexedAt?.coerceAtLeast(asset.modifiedAt) else null,
                            visionLabels = if (unchanged) previous.visionLabels else "",
                            imageDescription = if (unchanged) previous.imageDescription else "",
                            visualDescription = if (unchanged) previous.visualDescription else "",
                            visualIndexedAt = if (unchanged) previous.visualIndexedAt?.coerceAtLeast(asset.modifiedAt) else null,
                            searchableText = if (unchanged) previous.searchableText else ""
                        ))
                    }
                    scanned++
                    if (scanned % 25 == 0 || scanned == total) {
                        onProgress(MediaScanProgress(scanned, total, "正在扫描${collectionNames[category] ?: "媒体"}"))
                    }
                }
                }
                if (fullAccess) fullyScanned += category
            } catch (_: SecurityException) { /* Partial Android media permissions must not trigger stale-entry cleanup. */ }
            catch (_: Exception) { /* A failed provider query is not proof that its media disappeared. */ }
        }
        // Reconcile only fully readable MediaStore categories. This removes stale app-library rows,
        // never the underlying photos/videos/audio, and leaves SAF-imported or partially visible media alone.
        if (fullyScanned.isNotEmpty()) {
            onProgress(MediaScanProgress(scanned, total, "正在核对已移走或删除的记录"))
            val stale = dao.getDeviceMediaAssets().filter { it.category in fullyScanned && it.uri !in seenUris }
            val visual = setOf(AssetCategory.IMAGE.name, AssetCategory.VIDEO.name)
            val retained = stale.filter { it.category in visual } + dao.getExternalTrashRows().filter {
                it.source == "album-trash" && Uri.parse(it.uri).authority == MediaStore.AUTHORITY &&
                    it.category in fullyScanned && it.uri !in seenUris
            }
            retained.map(Asset::id).chunked(500).forEach { dao.markMediaUnavailable(it, System.currentTimeMillis()) }
            val other = stale.filterNot { it.category in visual }
            other.forEach { semanticDao.deleteChunksFor(it.id) }
            other.map(Asset::id).chunked(500).forEach { dao.deleteAssets(it) }
        }
        onProgress(MediaScanProgress(scanned, total, "正在扫描小米相册回收站"))
        syncVisibleGalleryTrash()
        onProgress(MediaScanProgress(scanned, total, "正在同步果仁相册回收站清单"))
        importPipSnapshot()
        enqueueTrashIndexes()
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
            MediaStore.MediaColumns.SIZE, MediaStore.MediaColumns.DATE_MODIFIED) +
            if (Build.VERSION.SDK_INT >= 30) arrayOf(MediaStore.MediaColumns.IS_TRASHED) else emptyArray()
        val row = try { resolverQuery(uri, projection) } catch (_: Exception) { return@withContext false }
        if (row == null) {
            val old = dao.getByUri(uri.toString()) ?: return@withContext true
            if (old.category == AssetCategory.IMAGE.name || old.category == AssetCategory.VIDEO.name) {
                dao.markMediaUnavailable(listOf(old.id), System.currentTimeMillis())
            } else if (dao.deleteDeviceMediaUri(uri.toString()) > 0) {
                semanticDao.deleteChunksFor(old.id)
            }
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
        val unchanged = previous != null && previous.sizeBytes == size &&
            (previous.modifiedAt == modified || row.trashed || previous.inTrash)
        val updated = syncMediaTrashState(Asset(uri = uri.toString(), displayName = name, mimeType = mime, category = category,
            sizeBytes = size, modifiedAt = modified, sourceFolder = folder, id = previous?.id ?: 0,
            source = previous?.source ?: "device", note = previous?.note.orEmpty(), userLabel = previous?.userLabel,
            inTrash = previous?.inTrash ?: false, trashedAt = previous?.trashedAt,
            visionLabels = if (unchanged) previous?.visionLabels.orEmpty() else "",
            imageDescription = if (unchanged) previous?.imageDescription.orEmpty() else "",
            searchableText = if (unchanged) previous?.searchableText.orEmpty() else "",
            lastIndexedAt = if (unchanged) previous?.lastIndexedAt?.coerceAtLeast(modified) else null,
            visualDescription = if (unchanged) previous?.visualDescription.orEmpty() else "",
            visualIndexedAt = if (unchanged) previous?.visualIndexedAt?.coerceAtLeast(modified) else null), previous, row.trashed)
        dao.upsert(updated)
        if (updated.source == "album-trash" && existing?.source != "album-trash") enqueueTrashIndexes()
        else if (updated.category in setOf("IMAGE","VIDEO") && updated.visualIndexedAt?.let { it >= updated.modifiedAt } != true)
            VisionRun.wake(context)
        true
    }

    private suspend fun enqueueTrashIndexes() {
        val prefs = context.getSharedPreferences("index_scope", 0)
        val mode = prefs.getString("auto", null) ?: return
        if (mode in setOf("ocr", "both") && dao.pendingTrashOcrIds().isNotEmpty()) ImageOcrWorker.enqueueAllPending(context)
        if (mode != "ocr") VisionRun.wake(context)
    }

    private data class MediaStoreRow(val name: String, val mime: String, val size: Long, val modified: Long,
                                     val folder: String?, val trashed: Boolean)

    private fun syncMediaTrashState(asset: Asset, previous: Asset?, trashed: Boolean): Asset {
        if (!trashed) return asset.copy(source = "device", inTrash = false, trashedAt = null)
        val readable = runCatching {
            context.contentResolver.openFileDescriptor(Uri.parse(asset.uri), "r")?.use { true } ?: false
        }.getOrDefault(false)
        return asset.copy(source = if (readable) "album-trash" else "media-missing", inTrash = true,
            trashedAt = previous?.trashedAt ?: System.currentTimeMillis())
    }

    // ADB can enumerate the gallery's private external folder. Only import metadata,
    // never open a private path or send a restore/delete request to another gallery.
    suspend fun galleryTrashScanSummary(): String {
        val xiaomi = dao.countSharedGalleryTrash()
        val count = context.getSharedPreferences("gallery_trash_scan", 0).getInt("pipCount", -1)
        val pip = if (count >= 0) "果仁清单 $count 项（通过电脑刷新）" else "果仁清单待通过电脑同步"
        return "小米回收站已收录 $xiaomi 项 · $pip"
    }

    private suspend fun importPipSnapshot() {
        val snapshot = java.io.File(context.noBackupFilesDir, "pip-bin.json")
        if (!snapshot.isFile) return
        val rows = org.json.JSONArray(snapshot.readText())
        val known = dao.getExternalTrashRows().groupBy { it.displayName.trimStart('.') to it.sizeBytes }
        val used = mutableSetOf<Long>()
        for (i in 0 until rows.length()) {
            val item = rows.getJSONArray(i)
            val path = item.getString(0)
            val name = path.substringAfterLast('/')
            val size = item.getLong(1)
            val candidates = known[name.trimStart('.') to size].orEmpty()
            val uri = "pipbin://snapshot/" + Uri.encode(path)
            val old = candidates.firstOrNull { it.uri == uri }
                ?: candidates.firstOrNull { it.id !in used && it.source == "album-trash" }
                ?: candidates.singleOrNull()?.takeIf { it.id !in used }
            if (old != null) used.add(old.id)
            val folder = "果仁回收站 · " + path.substringBeforeLast('/', "").removePrefix("storage/emulated/0/")
            if (old != null) {
                if (old.sourceFolder != folder) dao.updateTrashFolder(old.id, folder)
                continue
            }
            val mime = android.webkit.MimeTypeMap.getSingleton()
                .getMimeTypeFromExtension(name.substringAfterLast('.').lowercase()) ?: "application/octet-stream"
            dao.upsert(Asset(uri = uri, displayName = name, mimeType = mime, category = categoryFor(mime, name).name,
                sizeBytes = size, modifiedAt = item.getLong(2) * 1000L, sourceFolder = folder,
                source = "media-missing", inTrash = true, trashedAt = snapshot.lastModified()))
        }
        context.getSharedPreferences("gallery_trash_scan", 0).edit()
            .putInt("pipCount", rows.length()).apply()
        snapshot.delete()
    }

    private suspend fun syncVisibleGalleryTrash() {
        if (Build.VERSION.SDK_INT >= 30 && !android.os.Environment.isExternalStorageManager()) return
        val folder = java.io.File(android.os.Environment.getExternalStorageDirectory(), "DCIM/.globalTrash")
        val files = folder.listFiles() ?: return
        val previous = dao.getExternalTrashRows()
        val byUri = previous.associateBy(Asset::uri)
        val missing = previous.filter { it.source == "media-missing" }.groupBy { it.displayName to it.sizeBytes }
        val seen = mutableSetOf<String>()
        val claimed = mutableSetOf<Long>()
        for (file in files) {
            if (!file.isFile || !file.canRead() || file.length() <= 0L) continue
            val name = file.name.removePrefix(".")
            val mime = android.webkit.MimeTypeMap.getSingleton()
                .getMimeTypeFromExtension(file.extension.lowercase()) ?: continue
            val category = categoryFor(mime, name)
            if (category != AssetCategory.IMAGE && category != AssetCategory.VIDEO) continue
            val uri = Uri.fromFile(file).toString()
            seen += uri
            val old = byUri[uri] ?: missing[name to file.length()]?.singleOrNull()?.takeIf { claimed.add(it.id) }
            if (old?.uri == uri && old.source == "album-trash") continue
            val record = old ?: Asset(uri = uri, displayName = name, mimeType = mime, category = category.name,
                sizeBytes = file.length(), modifiedAt = file.lastModified(), sourceFolder = "DCIM/.globalTrash")
            dao.upsert(record.copy(uri = uri, source = "album-trash", inTrash = true,
                trashedAt = record.trashedAt ?: System.currentTimeMillis()))
        }
        val gone = previous.filter { it.source == "album-trash" && Uri.parse(it.uri).scheme == "file" && it.uri !in seen }
        gone.map(Asset::id).chunked(500).forEach { dao.markMediaUnavailable(it, System.currentTimeMillis()) }
    }

    private fun resolverQuery(uri: Uri, projection: Array<String>): MediaStoreRow? {
        val cursor = (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val args = android.os.Bundle().apply {
                putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_INCLUDE)
            }
            context.contentResolver.query(uri, projection, args, null)
        } else context.contentResolver.query(uri, projection, null, null, null))
            ?: throw IOException("媒体库暂时无法读取该文件记录")
        cursor.use {
            if (!it.moveToFirst()) return null
            val name = it.getString(1) ?: "未命名文件"
            val mime = it.getString(2) ?: "application/octet-stream"
            val size = it.getLong(3).coerceAtLeast(0)
            val modified = it.getLong(4) * 1000
            val location = it.getString(0)
            val folder = if (Build.VERSION.SDK_INT >= 29) location?.trimEnd('/') else location?.substringBeforeLast('/', "")
            return MediaStoreRow(name, mime, size, modified, folder, it.columnCount > 5 && it.getInt(5) != 0)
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
