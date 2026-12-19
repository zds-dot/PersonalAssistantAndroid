package com.example.personalassistant

import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import com.example.personalassistant.data.Asset
import java.io.File

/** Hosts the ordinary TXT reader for a text element stored inside a package canvas. */
class PackageTextReaderActivity : ComponentActivity() {
    private var sourceFile: File? = null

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
        val asset = Asset(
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
                TextAssetReaderDialog(asset, onClose = ::finish, onEdit = {})
            }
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
    }
}
