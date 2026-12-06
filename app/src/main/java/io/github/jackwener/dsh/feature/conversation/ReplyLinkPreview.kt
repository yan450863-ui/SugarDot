package io.github.jackwener.dsh.feature.conversation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import io.github.jackwener.dsh.feature.browser.ReplyLinkBrowserActivity
import io.github.jackwener.dsh.feature.browser.replyLinkUrl

internal val LocalReplyLinkOpener = staticCompositionLocalOf<((String) -> Unit)?> { null }

@Composable
internal fun ReplyLinkPreview(content: @Composable () -> Unit) {
    val context = LocalContext.current
    val openInCapsule = LocalReplyLinkOpener.current
    val opener = remember(context, openInCapsule) {
        object : UriHandler {
            override fun openUri(uri: String) {
                replyLinkUrl(uri)?.let {
                    if (openInCapsule != null) openInCapsule(it)
                    else context.startActivity(ReplyLinkBrowserActivity.intent(context, it))
                }
            }
        }
    }
    CompositionLocalProvider(LocalUriHandler provides opener, content = content)
}
