package com.example.personalassistant.data

import android.content.ContentResolver
import android.net.Uri
import java.io.ByteArrayOutputStream
import java.util.zip.ZipInputStream

/** Extracts searchable text locally; it never sends source files to an API or uses an ML model. */
internal object AssetTextExtractor {
    private const val MAX_SOURCE_BYTES = 20 * 1024 * 1024
    private const val MAX_INDEX_CHARS = 16_000

    fun extract(resolver: ContentResolver, uri: Uri, displayName: String): String {
        val extension = displayName.substringAfterLast('.', "").lowercase()
        val plainTextExtensions = setOf(
            "markdown", "rtf", "jsonl", "htm", "conf", "jsx", "tsx", "kts", "bash", "cmd", "sub", "txt", "md", "markdown", "csv", "tsv", "json", "jsonl", "xml", "html", "htm", "rtf",
            "log", "ini", "conf", "cfg", "yaml", "yml", "toml", "sql", "js", "jsx", "ts", "tsx",
            "css", "java", "kt", "kts", "py", "sh", "bash", "bat", "cmd", "ps1", "properties",
            "srt", "vtt", "ass", "sub", "tex", "org"
        )
        if (extension !in plainTextExtensions && extension !in setOf("docx", "docm", "xlsx", "xlsm", "pptx", "pptm", "odt", "ods", "odp", "epub")) return ""
        val bytes = resolver.openInputStream(uri)?.use { input ->
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(16 * 1024)
            var total = 0
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                total += count
                if (total > MAX_SOURCE_BYTES) return ""
                output.write(buffer, 0, count)
            }
            output.toByteArray()
        } ?: return ""

        val text = if (extension in setOf("docx", "docm", "xlsx", "xlsm", "pptx", "pptm", "odt", "ods", "odp", "epub")) {
            unzipXml(bytes, extension)
        } else {
            bytes.toString(Charsets.UTF_8).let { raw ->
                when (extension) {
                    "html", "htm" -> raw.replace(Regex("(?is)<(script|style)[^>]*>.*?</\\1>"), " ").replace(Regex("(?s)<[^>]*>"), " ")
                    "xml" -> raw.replace(Regex("(?s)<[^>]*>"), " ")
                    "rtf" -> raw.replace(Regex("\\\\'[0-9a-fA-F]{2}|\\\\[a-zA-Z]+-?\\d* ?|[{}]"), " ")
                    else -> raw
                }
            }
        }
        return decodeEntities(text).replace(Regex("\\s+"), " ").trim().take(MAX_INDEX_CHARS)
    }

    private fun unzipXml(bytes: ByteArray, extension: String): String {
        val output = StringBuilder()
        ZipInputStream(bytes.inputStream()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                val name = entry.name
                val relevant = when (extension) {
                    "docx", "docm" -> name == "word/document.xml" || name.startsWith("word/header") || name.startsWith("word/footer")
                    "pptx", "pptm" -> name.matches(Regex("ppt/slides/slide\\d+\\.xml"))
                    "epub" -> name.endsWith(".xhtml", true) || name.endsWith(".html", true) || name.endsWith(".htm", true)
                    "odt", "ods", "odp" -> name == "content.xml"
                    else -> name == "xl/sharedStrings.xml" || name.matches(Regex("xl/worksheets/sheet\\d+\\.xml"))
                }
                if (relevant) {
                    val part = ByteArrayOutputStream()
                    val buffer = ByteArray(8 * 1024)
                    var total = 0
                    while (true) {
                        val count = zip.read(buffer)
                        if (count < 0) break
                        total += count
                        if (total > 512 * 1024) break
                        part.write(buffer, 0, count)
                    }
                    val xml = part.toString(Charsets.UTF_8.name())
                    output.append(' ').append(xml.replace(Regex("(?s)<[^>]*>"), " "))
                    if (output.length >= MAX_INDEX_CHARS * 2) break
                }
                zip.closeEntry()
            }
        }
        return output.toString()
    }

    private fun decodeEntities(value: String): String = Regex("&(#x[0-9a-fA-F]+|#\\d+|amp|lt|gt|quot|apos);?").replace(value) { match ->
        when (val entity = match.groupValues[1]) {
            "amp" -> "&"
            "lt" -> "<"
            "gt" -> ">"
            "quot" -> "\""
            "apos" -> "'"
            else -> runCatching {
                val code = if (entity.startsWith("#x")) entity.drop(2).toInt(16) else entity.drop(1).toInt()
                String(Character.toChars(code))
            }.getOrDefault(" ")
        }
    }
}
