package com.example.personalassistant.data

import androidx.room.Entity
import androidx.room.ColumnInfo
import androidx.room.Index
import androidx.room.PrimaryKey

enum class AssetCategory { IMAGE, VIDEO, AUDIO, TEXT, WORD, EXCEL, PPT, PDF, OTHER }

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

/** Shared content-index status for the library UI: OCR/visual description for images, extracted text for documents. */
fun Asset.isContentIndexed(): Boolean = when (category) {
    AssetCategory.IMAGE.name ->
        (visualDescription.isNotBlank() && visualIndexedAt != null && visualIndexedAt >= modifiedAt) ||
            (imageDescription.isNotBlank() && lastIndexedAt != null && lastIndexedAt >= modifiedAt)
    AssetCategory.TEXT.name, AssetCategory.WORD.name, AssetCategory.EXCEL.name, AssetCategory.PPT.name, AssetCategory.PDF.name ->
        searchableText.isNotBlank() && lastIndexedAt != null && lastIndexedAt >= modifiedAt
    else -> false
}

fun categoryFor(mime: String?, name: String): AssetCategory {
    val m = mime.orEmpty().lowercase()
    val ext = name.substringAfterLast('.', "").lowercase()
    return when {
        m.startsWith("image/") -> AssetCategory.IMAGE
        m.startsWith("video/") -> AssetCategory.VIDEO
        m.startsWith("audio/") -> AssetCategory.AUDIO
        ext == "pdf" || m == "application/pdf" -> AssetCategory.PDF
        ext in setOf("doc", "docx", "odt") || m == "application/msword" || m.contains("wordprocessingml") -> AssetCategory.WORD
        ext in setOf("xls", "xlsx", "ods") || m == "application/vnd.ms-excel" || m.contains("spreadsheetml") -> AssetCategory.EXCEL
        ext in setOf("ppt", "pptx", "odp") || m == "application/vnd.ms-powerpoint" || m.contains("presentationml") -> AssetCategory.PPT
        m.startsWith("text/") || ext in setOf("txt", "md", "rtf", "csv", "json", "xml") -> AssetCategory.TEXT
        else -> AssetCategory.OTHER
    }
}
