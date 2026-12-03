package io.github.jackwener.dsh.feature.browser

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DrawerState
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.core.browser.BrowserController
import io.github.jackwener.dsh.core.designsystem.Dsh
import kotlinx.coroutines.launch

@Composable
internal fun AiBrowserDrawer(controller: BrowserController, ownerId: String?, state: DrawerState,
                             content: @Composable () -> Unit) {
    val colors = Dsh.colors
    val direction = LocalLayoutDirection.current
    val drawerDirection = if (direction == LayoutDirection.Ltr) LayoutDirection.Rtl else LayoutDirection.Ltr
    val browserState = key(ownerId) { rememberSaveableStateHolder() }
    CompositionLocalProvider(LocalLayoutDirection provides drawerDirection) {
        ModalNavigationDrawer(
            drawerState = state,
            scrimColor = colors.scrim,
            // The left drawer owns swipes on the chat. Open this drawer with the globe or the AI request.
            gesturesEnabled = ownerId != null && state.isOpen,
            drawerContent = {
                ModalDrawerSheet(Modifier.widthIn(max = 326.dp).fillMaxWidth(.91f),
                    drawerShape = RoundedCornerShape(topEnd = 20.dp, bottomEnd = 20.dp),
                    drawerContainerColor = colors.sidebar, drawerTonalElevation = 0.dp, windowInsets = WindowInsets(0)) {
                    if (ownerId != null && (state.isOpen || state.targetValue == DrawerValue.Open)) {
                        CompositionLocalProvider(LocalLayoutDirection provides direction) {
                            browserState.SaveableStateProvider(ownerId) {
                                val scope = rememberCoroutineScope()
                                val focus = LocalFocusManager.current
                                val keyboard = LocalSoftwareKeyboardController.current
                                DisposableEffect(Unit) { onDispose { keyboard?.hide() } }
                                BrowserScreen(controller, ownerId, scope, {
                                    focus.clearFocus()
                                    keyboard?.hide()
                                    scope.launch { state.close() }
                                }, Modifier.fillMaxWidth().fillMaxHeight().statusBarsPadding().navigationBarsPadding().imePadding(),
                                    expanded = false, toggleSize = null, containerColor = colors.sidebar)
                            }
                        }
                    }
                }
            },
        ) {
            CompositionLocalProvider(LocalLayoutDirection provides direction, content = content)
        }
    }
}
