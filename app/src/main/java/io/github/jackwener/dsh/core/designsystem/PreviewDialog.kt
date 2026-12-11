package io.github.jackwener.dsh.core.designsystem

import android.view.WindowManager
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider

@Composable
internal fun PreviewDialog(
    onClose: () -> Unit,
    framed: Boolean = false,
    dimBehind: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = Dsh.colors
    val panelWidth = (LocalConfiguration.current.screenWidthDp.dp - 28.dp).coerceIn(1.dp, 420.dp)
    Dialog(onClose, DialogProperties(usePlatformDefaultWidth = false, dismissOnBackPress = true, dismissOnClickOutside = true)) {
        if (!dimBehind) {
            val window = (LocalView.current.parent as? DialogWindowProvider)?.window
            SideEffect { window?.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND) }
        }
        Column(Modifier.width(panelWidth).heightIn(max = 560.dp).fillMaxHeight(0.9f)
            .elevated(Radius.panel, colors.borderL4, 12.dp).clip(Radius.panel).background(colors.bgLayer2)
            .then(if (framed) Modifier.border(1.dp, colors.borderL4, Radius.panel).padding(1.dp) else Modifier), content = content)
    }
}
