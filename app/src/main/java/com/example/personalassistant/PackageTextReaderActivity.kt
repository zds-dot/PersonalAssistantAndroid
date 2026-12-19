package com.example.personalassistant

import android.net.Uri
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.lifecycle.lifecycleScope
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.example.personalassistant.data.Asset
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Hosts the ordinary TXT reader for a text element stored inside a package canvas. */
class PackageTextReaderActivity : ComponentActivity() {
    private var sourceFile: File? = null
    private var finishingWithText = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val path = intent.getStringExtra(EXTRA_FILE)
        val candidate = path?.let(::File)?.canonicalFile
        val cacheRoot = cacheDir.canonicalFile
        if (candidate == null || candidate.parentFile != cacheRoot || !candidate.isFile) {
            finish()
            return
        }
        sourceFile = candidate
        val originalAsset = Asset(
            id = intent.getLongExtra(EXTRA_ASSET_ID, 0L),
            uri = Uri.fromFile(candidate).toString(),
            displayName = intent.getStringExtra(EXTRA_TITLE) ?: "打包文本",
            mimeType = "text/plain",
            category = "TEXT",
            sizeBytes = candidate.length(),
            modifiedAt = candidate.lastModified(),
            source = "package",
        )
        setContent {
            androidx.compose.material3.MaterialTheme {
                var asset by remember { mutableStateOf(originalAsset) }
                var editing by remember { mutableStateOf(false) }
                if (editing) {
                    TxtEditorScreen(
                        asset = asset,
                        repository = null,
                        onClose = { editing = false },
                        onSaved = { updated -> asset = updated; editing = false },
                        onSaveText = { text -> candidate.writeText(text, Charsets.UTF_8) },
                    )
                } else {
                    TextAssetReaderDialog(asset, onClose = ::finishWithText, onEdit = { editing = true })
                }
            }
        }
    }

    private fun finishWithText() {
        if (finishingWithText) return
        finishingWithText = true
        lifecycleScope.launch {
            val text = withContext(Dispatchers.IO) { sourceFile?.takeIf { it.isFile }?.readText(Charsets.UTF_8) }
            if (text != null) setResult(RESULT_OK, Intent().apply {
                putExtra(EXTRA_RESULT_TEXT, text)
                putExtra(EXTRA_PAGE, intent.getIntExtra(EXTRA_PAGE, -1))
                putExtra(EXTRA_ITEM, intent.getIntExtra(EXTRA_ITEM, -1))
            })
            finish()
        }
    }

    override fun onDestroy() {
        sourceFile?.delete()
        sourceFile = null
        super.onDestroy()
    }

    companion object {
        const val EXTRA_FILE = "package_text_reader_file"
        const val EXTRA_TITLE = "package_text_reader_title"
        const val EXTRA_ASSET_ID = "package_text_reader_asset_id"
        const val EXTRA_PAGE = "package_text_reader_page"
        const val EXTRA_ITEM = "package_text_reader_item"
        const val EXTRA_RESULT_TEXT = "package_text_reader_result_text"
    }
}
