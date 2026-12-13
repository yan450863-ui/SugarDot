package io.github.jackwener.dsh.core.designsystem

import androidx.compose.foundation.background
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import kotlinx.coroutines.delay

internal val LocalSearchPanel = compositionLocalOf<String?> { null }
internal val LocalSearchTarget = compositionLocalOf<String?> { null }

@Composable
internal fun Modifier.settingSearchTarget(title: String): Modifier {
    if (LocalSearchTarget.current != title) return this
    var marked by rememberSaveable(title) { mutableStateOf(true) }
    if (!marked) return this
    val requester = remember { BringIntoViewRequester() }
    LaunchedEffect(title) {
        // Let navigation and the keyboard settle before revealing a deep row.
        delay(350)
        requester.bringIntoView()
        delay(2200)
        marked = false
    }
    return bringIntoViewRequester(requester).background(Dsh.colors.info.copy(alpha = .15f), Radius.md)
}
