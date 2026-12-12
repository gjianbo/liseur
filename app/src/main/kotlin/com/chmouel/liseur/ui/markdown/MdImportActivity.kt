package com.chmouel.liseur.ui.markdown

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import com.chmouel.liseur.R
import com.chmouel.liseur.container
import com.chmouel.liseur.data.markdown.MdImporter
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import android.provider.OpenableColumns

/**
 * Translucent entry point that imports a Markdown book zip handed to us from
 * outside (file manager "open with", or adb for verification). Keeps the
 * import logic in [MdImporter] — this activity only bridges an external Uri.
 */
class MdImportActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(null)
        val uri: Uri? = intent.data
        if (uri == null) {
            Toast.makeText(this, getString(R.string.md_import_no_zip), Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        lifecycleScope.launch {
            importMarkdown(this@MdImportActivity, uri)
            finish()
        }
    }

    companion object {
        fun intent(context: Context, uri: Uri): Intent =
            Intent(Intent.ACTION_VIEW, uri, context, MdImportActivity::class.java)
    }
}


internal suspend fun importPickedMarkdown(context: Context, uri: Uri): Boolean {
    val name = withContext(Dispatchers.IO) {
        runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { if (it.moveToFirst()) it.getString(0) else null }
        }.getOrNull() ?: uri.lastPathSegment.orEmpty()
    }
    if (!name.endsWith(".zip", ignoreCase = true)) return false
    importMarkdown(context, uri)
    return true
}

private suspend fun importMarkdown(context: Context, uri: Uri) {
    val message = when (val result = context.container.mdImporter.importDocument(uri)) {
        is MdImporter.Result.Ok -> context.getString(R.string.md_import_done, result.chapters)
        is MdImporter.Result.Fail -> context.getString(R.string.md_import_failed, result.reason)
    }
    Toast.makeText(context, message, Toast.LENGTH_LONG).show()
}
