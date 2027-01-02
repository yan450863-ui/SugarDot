package io.github.jackwener.dsh.feature.sessiondetails

import android.content.ClipData
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.BtnVariant
import io.github.jackwener.dsh.core.designsystem.DButton
import io.github.jackwener.dsh.core.designsystem.DDialog
import io.github.jackwener.dsh.core.designsystem.MenuItem

internal fun previewBrowserMime(name: String, mime: String): String? = when (previewFormat(name, mime)) {
    PreviewFormat.Html -> "text/html"
    PreviewFormat.Svg -> "image/svg+xml"
    else -> null
}

internal data class PreviewBrowser(val label: String, val intent: Intent)

internal fun previewBrowsers(context: Context, uri: Uri, name: String, mime: String): List<PreviewBrowser> {
    val manager = context.packageManager
    val browserPackages = manager.queryIntentActivities(
        Intent(Intent.ACTION_VIEW, Uri.parse("https://preview.invalid/")).addCategory(Intent.CATEGORY_BROWSABLE),
        PackageManager.MATCH_DEFAULT_ONLY or PackageManager.GET_RESOLVED_FILTER,
    ).filter { it.filter?.countDataAuthorities() == 0 }.mapTo(hashSetOf()) { it.activityInfo.packageName }
    val open = Intent(Intent.ACTION_VIEW).apply {
        setDataAndType(uri, mime)
        clipData = ClipData.newRawUri(name, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    return manager.queryIntentActivities(open, PackageManager.MATCH_DEFAULT_ONLY or PackageManager.GET_RESOLVED_FILTER)
        .filter { it.activityInfo.packageName != context.packageName &&
            (it.activityInfo.packageName in browserPackages ||
                mime == "text/html" && it.filter?.hasCategory(Intent.CATEGORY_BROWSABLE) == true && it.filter?.hasDataType("text/html") == true) }
        .distinctBy { it.activityInfo.packageName }
        .map { info ->
            val activity = info.activityInfo
            PreviewBrowser(activity.applicationInfo.loadLabel(manager).toString(),
                Intent(open).setComponent(ComponentName(activity.packageName, activity.name)))
        }.sortedBy { it.label.lowercase() }
}

@Composable
internal fun PreviewBrowserPicker(options: List<PreviewBrowser>, onDismiss: () -> Unit, onSelect: (Intent) -> Unit) {
    DDialog(onDismiss, stringResource(R.string.file_preview_choose_browser), buttons = {
        DButton(stringResource(R.string.cancel), onDismiss, variant = BtnVariant.Outline)
    }) {
        options.forEach { option ->
            MenuItem(option.label, { onSelect(option.intent) }, R.drawable.dsw_globe_outline)
        }
    }
}
