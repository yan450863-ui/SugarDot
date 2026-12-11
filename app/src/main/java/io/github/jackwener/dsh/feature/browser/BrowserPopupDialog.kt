package io.github.jackwener.dsh.feature.browser

import android.content.MutableContextWrapper
import android.view.View
import android.view.ViewGroup
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.browser.BrowserPopup
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.HDivider
import io.github.jackwener.dsh.core.designsystem.IconBtn
import io.github.jackwener.dsh.core.designsystem.Radius
import java.net.URI

@Composable
internal fun BrowserPopupDialog(popup: BrowserPopup, onClose: () -> Unit) {
    val page by popup.page.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val colors = Dsh.colors
    val origin = runCatching { URI(page.url) }.getOrNull()?.takeIf { it.host != null }?.let {
        "${it.scheme}://${it.rawAuthority}"
    }
    val interactive = origin != null && !page.loading && !page.failed
    val panelWidth = (LocalConfiguration.current.screenWidthDp.dp - 32.dp).coerceIn(1.dp, 560.dp)
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = true)) {
            Column(Modifier.width(panelWidth).heightIn(max = 700.dp).fillMaxHeight(.88f).clip(Radius.panel).background(colors.bgBase)) {
                Row(Modifier.fillMaxWidth().padding(start = 14.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.browser_popup_title), style = DshType.s14m, color = colors.labelPrimary)
                        Text(origin ?: stringResource(R.string.browser_popup_waiting), style = DshType.xs13,
                            color = colors.labelSecondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                    IconBtn(R.drawable.dsw_close_outline, onClose,
                        contentDescription = stringResource(R.string.browser_close), iconSize = 18.dp)
                }
                HDivider()
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    key(popup) {
                        AndroidView(factory = {
                            popup.web.also { web ->
                                (web.parent as? ViewGroup)?.removeView(web)
                                (web.context as? MutableContextWrapper)?.baseContext = context
                            }
                        }, modifier = Modifier.fillMaxSize(), update = {
                            it.visibility = if (interactive) View.VISIBLE else View.INVISIBLE
                        }, onRelease = { web ->
                            (web.parent as? ViewGroup)?.removeView(web)
                            (web.context as? MutableContextWrapper)?.baseContext = context.applicationContext
                        })
                    }
                    if (!interactive) Text(stringResource(if (page.failed) R.string.browser_popup_failed else R.string.browser_frame_loading),
                        Modifier.align(Alignment.Center).padding(20.dp), style = DshType.s14,
                        color = if (page.failed) colors.error else colors.labelSecondary)
                }
            }
    }
}
