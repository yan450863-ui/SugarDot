package io.github.jackwener.dsh.core.designsystem

import android.content.Context
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.CreateDocument
import androidx.activity.result.contract.ActivityResultContracts.OpenDocument
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.data.themeFaces
import io.github.jackwener.dsh.feature.sessiondetails.workspaceFileIntent
import kotlinx.coroutines.*
import java.io.File

private const val ZIP = "application/zip"

private fun Context.skinShareIntent(draft: SkinDraft, name: String, filename: String): Intent {
    val folder = File(cacheDir, "skin-share").apply { mkdirs() }
    val expire = System.currentTimeMillis() - 86_400_000L
    folder.listFiles()?.filter { it.lastModified() < expire }?.forEach { it.delete() }
    val file = File.createTempFile("skin-", ".zip", folder)
    try {
        writeSkinPackage(draft, name, file.outputStream())
        val uri = FileProvider.getUriForFile(this, "${packageName}.files", file, filename)
        return workspaceFileIntent(this, filename, ZIP, uri, share = true)
    } catch (e: Exception) {
        file.delete()
        throw e
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SkinPackageActions(
    draft: SkinDraft, name: String, busy: Boolean, setBusy: (Boolean) -> Unit,
    imported: suspend (SkinDraft) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val feedback = rememberFeedback()
    val filename = "SugarDot-" + name.replace(Regex("""[\\/:*?"<>|]"""), "_") + ".zip"
    fun runAction(error: Int, action: suspend () -> Unit) {
        setBusy(true)
        scope.launch {
            try {
                action()
            } catch (e: CancellationException) { throw e } catch (_: Exception) {
                feedback.show(context.getString(error), error = true)
            } finally { setBusy(false) }
        }
    }
    val open = rememberLauncherForActivityResult(OpenDocument()) { uri ->
        if (uri != null) runAction(R.string.skin_package_invalid) {
            val next = withContext(Dispatchers.IO) {
                require(uri.scheme == "content")
                readSkinPackage(requireNotNull(context.contentResolver.openInputStream(uri)))
            }
            imported(next)
            feedback.show(context.getString(R.string.skin_package_preview))
        }
    }
    val save = rememberLauncherForActivityResult(CreateDocument(ZIP)) { uri ->
        if (uri != null) runAction(R.string.skin_package_failed) {
            withContext(Dispatchers.IO) {
                require(uri.scheme == "content")
                context.writeSkinPackage(draft, name, requireNotNull(context.contentResolver.openOutputStream(uri, "wt")))
            }
            feedback.show(context.getString(R.string.saved))
        }
    }
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
        DButton(stringResource(R.string.sd_import), { open.launch(arrayOf(ZIP, "application/x-zip-compressed", "application/octet-stream")) },
            variant = BtnVariant.Ghost, enabled = !busy, icon = R.drawable.dsw_download_outline)
        DButton(stringResource(R.string.file_export), { save.launch(filename) },
            variant = BtnVariant.Ghost, enabled = !busy, icon = R.drawable.dsw_upload_outline)
        DButton(stringResource(R.string.share), {
            runAction(R.string.skin_package_failed) {
                val intent = withContext(Dispatchers.IO) { context.skinShareIntent(draft, name, filename) }
                context.startActivity(Intent.createChooser(intent, null))
            }
        }, variant = BtnVariant.Ghost, enabled = !busy, icon = R.drawable.dsw_share_outline)
    }
    if (draft.skin.face !in themeFaces) {
        Text(stringResource(R.string.skin_package_font), style = DshType.xs13, color = Dsh.colors.labelSecondary)
    }
}
