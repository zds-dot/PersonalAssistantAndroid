package com.example.personalassistant

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.util.Base64
import com.example.personalassistant.data.Asset
import com.example.personalassistant.data.AssetCategory
import com.example.personalassistant.data.AssetTextExtractor
import com.example.personalassistant.inference.ApiAttachmentPart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream

internal enum class ResourceReadKind { IMAGE, DOCUMENT, EITHER }

internal fun resourceReadKind(message: String): ResourceReadKind? {
    if (!Regex("识别|提取|读一下|读一读|读第|阅读|看一下|看看|总结|概括|翻译|转成英文|转英文|翻成英文|解读|分析").containsMatchIn(message)) return null
    if (Regex("图片|照片|截图|图里|图中|这张|那张|第[一二三四五六七八九十0-9]+张").containsMatchIn(message)) return ResourceReadKind.IMAGE
    if (Regex("文件|文档|PDF|Word|Excel|PPT|TXT|文章|表格|正文", RegexOption.IGNORE_CASE).containsMatchIn(message)) return ResourceReadKind.DOCUMENT
    return if (Regex("它|这个|那个|刚才|上面|这份|那份|第[一二三四五六七八九十0-9]+个").containsMatchIn(message))
        ResourceReadKind.EITHER else null
}

internal fun ResourceReadKind.accepts(asset: Asset): Boolean {
    val image = asset.category == AssetCategory.IMAGE.name
    val document = asset.category in setOf("TEXT", "WORD", "EXCEL", "PPT", "PDF")
    return !asset.inTrash && when (this) {
        ResourceReadKind.IMAGE -> image
        ResourceReadKind.DOCUMENT -> document
        ResourceReadKind.EITHER -> image || document
    }
}

internal fun resourceOrdinal(text: String): Int? = Regex("第([1-9]\\d?|[一二三四五六七八九十])[个张份项]")
    .find(text)?.groupValues?.get(1)?.let { token ->
        token.toIntOrNull() ?: ("一二三四五六七八九十".indexOf(token) + 1).takeIf { it > 0 }
    }

internal data class OpenedDocument(val text: String, val attachments: List<ApiAttachmentPart>)

internal suspend fun openDocumentForChat(context: Context, asset: Asset): OpenedDocument = withContext(Dispatchers.IO) {
    val uri = Uri.parse(asset.uri)
    require(uri.scheme == "content" || uri.scheme == "file") { "这个资源没有可读取的本地文件。" }
    if (asset.category != AssetCategory.PDF.name) {
        val actual = AssetTextExtractor.extract(context.contentResolver, uri, asset.displayName)
        require(actual.isNotBlank()) { "无法提取这个文件的正文。旧版二进制 Office 文件请先另存为新版格式。" }
        val excerpt = actual.take(12_000)
        return@withContext OpenedDocument(
            "已实际读取文件《${asset.displayName}》。以下为从文件提取的文本（长文仅提供开头部分）：\n<文档>\n$excerpt\n</文档>",
            emptyList()
        )
    }
    val descriptor = context.contentResolver.openFileDescriptor(uri, "r") ?: error("无法打开 PDF。")
    descriptor.use { handle ->
        PdfRenderer(handle).use { renderer ->
            require(renderer.pageCount > 0) { "PDF 没有可预览页面。" }
            val count = minOf(renderer.pageCount, 4)
            val pages = (0 until count).map { i ->
                ensureActive()
                renderer.openPage(i).use { page ->
                    val scale = 1500f / maxOf(page.width, page.height).coerceAtLeast(1)
                    val bitmap = Bitmap.createBitmap((page.width * scale).toInt().coerceAtLeast(1),
                        (page.height * scale).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
                    try {
                        bitmap.eraseColor(Color.WHITE)
                        page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        val bytes = ByteArrayOutputStream().use {
                            check(bitmap.compress(Bitmap.CompressFormat.JPEG, 86, it))
                            it.toByteArray()
                        }
                        ApiAttachmentPart(name = "page-${i + 1}.jpg", mimeType = "image/jpeg", kind = "image",
                            base64Data = Base64.encodeToString(bytes, Base64.NO_WRAP), caption = "PDF 第 ${i + 1} 页")
                    } finally { bitmap.recycle() }
                }
            }
            OpenedDocument("已打开《${asset.displayName}》，共 ${renderer.pageCount} 页，本轮提供前 $count 页。", pages)
        }
    }
}
