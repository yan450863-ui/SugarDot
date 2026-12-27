package io.github.jackwener.dsh.feature.conversation

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import io.github.jackwener.dsh.core.designsystem.IconBtn
import io.github.jackwener.dsh.core.remote.RemoteKind
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.DMenu
import io.github.jackwener.dsh.core.designsystem.DIcon
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.MenuItem
import io.github.jackwener.dsh.core.designsystem.MenuSectionTitle
import io.github.jackwener.dsh.core.designsystem.Radius
import io.github.jackwener.dsh.core.designsystem.pressable
import io.github.jackwener.dsh.core.remote.RemoteState
import io.github.jackwener.dsh.feature.settings.RemoteStateDot
import io.github.jackwener.dsh.feature.settings.remoteStateText
import io.github.jackwener.dsh.feature.settings.remoteIcon
import io.github.jackwener.dsh.feature.settings.remoteSummary

/** Top bar of a remote conversation (#51): 远程 · host and its link; tap for disconnect / host settings. */
@Composable
fun RemoteBadge(remote: RemoteView, onDisconnect: (String) -> Unit, onConnect: (String) -> Unit, onDesktop: (() -> Unit)?, onHostSettings: () -> Unit) {
    val c = Dsh.colors
    var open by remember { mutableStateOf(false) }
    Box {
        if (onDesktop != null && remote.host?.displayKind == RemoteKind.DshNext) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(48.dp).pressable(onDesktop, CircleShape), contentAlignment = Alignment.Center) {
                    Box(Modifier.size(38.dp).background(ChatPalette.title, CircleShape), contentAlignment = Alignment.Center) {
                        DIcon(R.drawable.sugar_desktop, size = 21.dp, tint = c.labelPrimary,
                            contentDescription = stringResource(R.string.desktop_chats))
                        Box(Modifier.align(Alignment.TopEnd).padding(3.dp)) { RemoteStateDot(remote.state) }
                    }
                }
                IconBtn(R.drawable.dsw_ellipsis_outline, { open = true }, size = 42.dp, iconSize = 19.dp,
                    contentDescription = stringResource(R.string.remote_workspace))
            }
        } else Row(Modifier.widthIn(max = 150.dp).heightIn(min = 32.dp).pressable({ open = true }, Radius.sm).padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            RemoteStateDot(remote.state)
            remote.host?.let { DIcon(it.remoteIcon, size = 15.dp, tint = c.labelSecondary) }
            Text(remote.host?.displayName ?: "?", style = DshType.xxs12m, color = c.labelSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        DMenu(open, { open = false }) {
            MenuSectionTitle(remote.host?.let { it.displayName + " · " + it.remoteSummary(remote.state) } ?: remoteStateText(remote.state))
            if (remote.host != null) RemoteConnectionAction(remote.state, { open = false; onConnect(remote.hostId) },
                { open = false; onDisconnect(remote.hostId) })
            MenuItem(stringResource(R.string.remote_host_settings), { open = false; onHostSettings() }, R.drawable.dsw_settings_outline)
        }
    }
}

@Composable
internal fun RemoteConnectionAction(state: RemoteState, connect: () -> Unit, disconnect: () -> Unit) {
    when (state) {
        RemoteState.Connecting -> MenuItem(stringResource(R.string.remote_cancel_connect), disconnect, R.drawable.dsw_close_outline)
        is RemoteState.Connected -> MenuItem(stringResource(R.string.remote_disconnect), disconnect, R.drawable.dsw_logout_outline,
            stringResource(R.string.remote_disconnect_desc))
        else -> MenuItem(stringResource(R.string.remote_reconnect), connect, R.drawable.dsw_refresh_outline)
    }
}
