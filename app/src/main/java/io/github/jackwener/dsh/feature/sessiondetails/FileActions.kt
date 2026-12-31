package io.github.jackwener.dsh.feature.sessiondetails

import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.text.format.Formatter
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.BtnVariant
import io.github.jackwener.dsh.core.designsystem.DButton
import io.github.jackwener.dsh.core.designsystem.DDialog
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.MenuItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

internal enum class FileOpening(val label: Int) {
    Auto(R.string.file_auto), Card(R.string.file_card), External(R.string.file_other)
}

internal fun canPreviewFile(name: String, mime: String, text: Boolean): Boolean =
    !name.endsWith(".apk", true) && (text || documentKind(name, mime) != null ||
        (mime.startsWith("image/") && mime != "image/svg+xml"))

private fun Context.filePreferences() = getSharedPreferences("workspace_open_by_extension", Context.MODE_PRIVATE)

internal fun Context.fileOpening(name: String): FileOpening {
    val ext = name.substringAfterLast('.', "").lowercase()
    if (ext.isEmpty() || ext == "apk") return FileOpening.Auto
    val mode = filePreferences().getString(ext, null)
    return FileOpening.entries.find { it.name == mode } ?: FileOpening.Auto
}

@Composable
internal fun FileOpeningPicker(name: String, close: () -> Unit) {
    val context = LocalContext.current
    val ext = name.substringAfterLast('.', "").lowercase()
    DDialog(close, stringResource(R.string.file_open_default) + " · " + ext.uppercase(), buttons = {
        DButton(stringResource(R.string.cancel), close, variant = BtnVariant.Outline)
    }) {
        Column {
            FileOpening.entries.forEach { mode ->
                MenuItem(stringResource(mode.label), {
                    context.filePreferences().edit().putString(ext, mode.name).apply()
                    close()
                }, selected = context.fileOpening(name) == mode)
            }
        }
    }
}

internal fun Context.installPackageFile(name: String, uri: Uri) {
    if (packageManager.canRequestPackageInstalls()) {
        startActivity(workspaceFileIntent(this, name, "application/vnd.android.package-archive", uri, false))
    } else {
        startActivity(Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")))
    }
}

internal fun Context.openOtherApp(name: String, mime: String, uri: Uri) {
    val intent = workspaceFileIntent(this, name, mime, uri, share = false)
    val self = ComponentName(this, FilePreviewActivity::class.java)
    if (packageManager.queryIntentActivities(intent, android.content.pm.PackageManager.MATCH_DEFAULT_ONLY)
            .none { it.activityInfo.packageName != packageName }) throw ActivityNotFoundException(getString(R.string.file_no_app))
    startActivity(Intent.createChooser(intent, getString(R.string.file_other))
        .putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, arrayOf(self)))
}

@Composable
internal fun FileActionCard(name: String, size: Long?, file: File?, busy: Boolean, close: () -> Unit,
                            open: (() -> Unit)?, actions: @Composable () -> Unit) {
    val context = LocalContext.current
    val apk = name.endsWith(".apk", true)
    val info by produceState<String?>(null, file) {
        if (apk && file != null) value = withContext(Dispatchers.IO) {
            runCatching { context.packageManager.getPackageArchiveInfo(file.path, 0) }.getOrNull()?.let {
                listOfNotNull(it.packageName, it.versionName, "(${it.longVersionCode})").joinToString(" · ")
            }
        }
    }
    DDialog(close, stringResource(if (apk) R.string.file_apk else R.string.sd_file_actions), buttons = {
        DButton(stringResource(R.string.sd_close), close, variant = BtnVariant.Outline, enabled = !busy)
        if (open != null) DButton(stringResource(if (apk) R.string.upd_install else R.string.file_other), open, enabled = !busy)
    }) {
        Column {
            Text(name, style = DshType.s14m, color = Dsh.colors.labelPrimary, maxLines = 3, overflow = TextOverflow.MiddleEllipsis)
            Text(listOfNotNull(name.substringAfterLast('.', "").uppercase().ifEmpty { null },
                size?.let { Formatter.formatShortFileSize(context, it) }).joinToString(" · "), style = DshType.xs13)
            info?.let { Text(it, style = DshType.xs13) }
        }
        Column { actions() }
    }
}
