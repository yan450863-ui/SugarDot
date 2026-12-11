package io.github.jackwener.dsh.feature.conversation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import android.widget.Toast
import dagger.hilt.android.EntryPointAccessors
import io.github.jackwener.dsh.core.ecosystem.JianPersonalModuleEntryPoint
import io.github.jackwener.dsh.core.ecosystem.jianModuleLinkId
import kotlinx.coroutines.launch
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
    val scope = rememberCoroutineScope()
    val opener = remember(context, openInCapsule, scope) {
        object : UriHandler {
            override fun openUri(uri: String) {
                val module = jianModuleLinkId(uri)
                if (module != null) {
                    scope.launch {
                        val client = EntryPointAccessors.fromApplication(context.applicationContext,
                            JianPersonalModuleEntryPoint::class.java).jianPersonalModules()
                        if (!client.open(module)) Toast.makeText(context,
                            "无法打开，请检查联通或从简应用的模块运行台打开", Toast.LENGTH_SHORT).show()
                    }
                    return
                }
                replyLinkUrl(uri)?.let {
                    if (openInCapsule != null) openInCapsule(it)
                    else context.startActivity(ReplyLinkBrowserActivity.intent(context, it))
                }
            }
        }
    }
    CompositionLocalProvider(LocalUriHandler provides opener, content = content)
}
