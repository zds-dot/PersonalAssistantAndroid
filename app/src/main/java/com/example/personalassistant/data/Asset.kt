package com.example.personalassistant.data

import androidx.room.Entity
import androidx.room.ColumnInfo
import androidx.room.Index
import androidx.room.PrimaryKey

enum class AssetCategory { IMAGE, VIDEO, AUDIO, TEXT, WORD, EXCEL, PPT, PDF, OTHER }
enum class ContentIndexStatus { FULL, PARTIAL, NONE }

@Entity(tableName = "assets", indices = [Index(value = ["uri"], unique = true), Index("category"), Index("modifiedAt")])
data class Asset(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val uri: String,
    val displayName: String,
    val mimeType: String,
    val category: String,
    val sizeBytes: Long,
    val modifiedAt: Long,
    val source: String = "device",
    val note: String = "",
    val lastIndexedAt: Long? = null,
    val userLabel: String? = null,
    @ColumnInfo(defaultValue = "0") val inTrash: Boolean = false,
    val trashedAt: Long? = null,
    val sourceFolder: String? = null,
    val visionLabels: String = "", // Legacy v7 field; retained for safe database migration.
    val imageDescription: String = "",
    @ColumnInfo(defaultValue = "") val searchableText: String = "",
    @ColumnInfo(defaultValue = "") val visualDescription: String = "",
    val visualIndexedAt: Long? = null
)

/** Images are complete only after both OCR and AI visual description have finished. */
fun Asset.contentIndexStatus(): ContentIndexStatus = when (category) {
    AssetCategory.IMAGE.name -> {
        val ocrDone = lastIndexedAt != null && lastIndexedAt >= modifiedAt
        val visualDone = visualIndexedAt != null && visualIndexedAt >= modifiedAt
        when {
            ocrDone && visualDone -> ContentIndexStatus.FULL
            ocrDone || visualDone -> ContentIndexStatus.PARTIAL
            else -> ContentIndexStatus.NONE
        }
    }
    AssetCategory.VIDEO.name ->
        if (visualIndexedAt != null && visualIndexedAt >= modifiedAt) ContentIndexStatus.FULL else ContentIndexStatus.NONE
    AssetCategory.TEXT.name, AssetCategory.WORD.name, AssetCategory.EXCEL.name, AssetCategory.PPT.name, AssetCategory.PDF.name ->
        if (searchableText.isNotBlank() && lastIndexedAt != null && lastIndexedAt >= modifiedAt) ContentIndexStatus.FULL else ContentIndexStatus.NONE
    AssetCategory.AUDIO.name ->
        if (searchableText.isNotBlank() && lastIndexedAt != null && lastIndexedAt >= modifiedAt) ContentIndexStatus.FULL else ContentIndexStatus.NONE
    else -> ContentIndexStatus.NONE
}

fun Asset.isContentIndexed(): Boolean = contentIndexStatus() == ContentIndexStatus.FULL
fun Asset.isPartiallyIndexed(): Boolean = contentIndexStatus() == ContentIndexStatus.PARTIAL

fun categoryFor(mime: String?, name: String): AssetCategory {
    val m = mime.orEmpty().lowercase()
    val ext = name.substringAfterLast('.', "").lowercase()
    return when {
        m.startsWith("image/") -> AssetCategory.IMAGE
        m.startsWith("video/") -> AssetCategory.VIDEO
        m.startsWith("audio/") -> AssetCategory.AUDIO
        ext == "pdf" || m == "application/pdf" -> AssetCategory.PDF
        ext in setOf("docx", "docm", "odt") || m.contains("wordprocessingml") || m.contains("opendocument.text") -> AssetCategory.WORD
        ext in setOf("xlsx", "xlsm", "ods") || m.contains("spreadsheetml") || m.contains("opendocument.spreadsheet") -> AssetCategory.EXCEL
        ext in setOf("pptx", "pptm", "odp") || m.contains("presentationml") || m.contains("opendocument.presentation") -> AssetCategory.PPT
        m.startsWith("text/") || ext in setOf(
            "txt", "md", "markdown", "rtf", "csv", "tsv", "json", "jsonl", "xml", "html", "htm", "epub",
            "log", "ini", "conf", "cfg", "yaml", "yml", "toml", "sql", "js", "jsx", "ts", "tsx", "css",
            "java", "kt", "kts", "py", "sh", "bash", "bat", "cmd", "ps1", "properties", "srt", "vtt",
            "ass", "sub", "tex", "org"
        ) -> AssetCategory.TEXT
        else -> AssetCategory.OTHER
    }
}
