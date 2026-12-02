package io.github.jackwener.dsh.feature.conversation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import io.github.jackwener.dsh.feature.browser.ReplyLinkBrowserActivity
import io.github.jackwener.dsh.feature.browser.replyLinkUrl

@Composable
internal fun ReplyLinkPreview(content: @Composable () -> Unit) {
    val context = LocalContext.current
    val opener = remember(context) {
        object : UriHandler {
            override fun openUri(uri: String) {
                replyLinkUrl(uri)?.let { context.startActivity(ReplyLinkBrowserActivity.intent(context, it)) }
            }
        }
    }
    CompositionLocalProvider(LocalUriHandler provides opener, content = content)
}
