package io.github.jackwener.dsh.core.ecosystem

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject
import javax.inject.Singleton

internal enum class LinkState(val label: String) {
    Disabled("本机已关闭"), Missing("未安装"), SignatureMismatch("签名不一致"),
    Stopped("未启动"), PeerDisabled("对端已关闭"), Unsupported("协议不兼容"),
    Unreachable("暂时无法连接"), Denied("联通权限不可用"),
    AuthorizeDownload("下载待授权"), DownloadReady("后台下载已就绪"),
    BrowserReady("后台标签已就绪"), LocalReady("已开启"),
}

internal data class LinkCheck(val app: ConnectedApp, val state: LinkState, val confirmationRequired: Boolean? = null)

internal class LinkDialogRequest(val sessionId: String, val checks: List<LinkCheck>) {
    val accepted = CompletableDeferred<Boolean>()
}

@Singleton
class MultiAppDiagnostics @Inject constructor(
    private val access: MultiAppAccess,
    private val browser: JianBrowserClient,
    private val downloads: JianDownloadClient,
) {
    private val requests = MutableSharedFlow<LinkDialogRequest>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    internal val dialogs = requests.asSharedFlow()

    internal suspend fun showInConversation(sessionId: String, results: List<LinkCheck>): Boolean {
        if (requests.subscriptionCount.value == 0) return false
        val request = LinkDialogRequest(sessionId, results)
        requests.tryEmit(request)
        return try { withTimeoutOrNull(500L) { request.accepted.await() } == true }
        finally { request.accepted.cancel() }
    }

    internal suspend fun check(): List<LinkCheck> {
        val enabled = access.enabled.value
        return access.apps().mapIndexed { index, app ->
            when {
                app.version == null -> LinkCheck(app, LinkState.Missing)
                !app.trusted -> LinkCheck(app, LinkState.SignatureMismatch)
                !enabled -> LinkCheck(app, LinkState.Disabled)
                index == 0 -> LinkCheck(app, LinkState.LocalReady)
                app.stopped -> LinkCheck(app, LinkState.Stopped)
                else -> when (val status = access.probe(app.packageName)) {
                    PeerStatus.Unsupported -> LinkCheck(app, LinkState.Unsupported)
                    PeerStatus.Unreachable -> LinkCheck(app, LinkState.Unreachable)
                    PeerStatus.PermissionDenied -> LinkCheck(app, LinkState.Denied)
                    is PeerStatus.Available -> when {
                        !status.reply.getBoolean("enabled") -> LinkCheck(app, LinkState.PeerDisabled)
                        app.packageName == "cn.jianapp.offline" -> {
                            val reply = status.reply
                            when {
                                !downloads.supportsBackgroundDownload() -> LinkCheck(app, LinkState.Unsupported)
                                reply.getString("code") != "OK" -> LinkCheck(app, LinkState.Unreachable)
                                !reply.getBoolean("publicAttachmentAuthorized") ||
                                    reply.getLong("publicAttachmentExpiresAt") <= System.currentTimeMillis() ->
                                    LinkCheck(app, LinkState.AuthorizeDownload)
                                else -> LinkCheck(app, LinkState.DownloadReady,
                                    reply.getBoolean("publicAttachmentConfirmationRequired", true))
                            }
                        }
                        else -> LinkCheck(app, when (browser.checkConnection()) {
                            true -> LinkState.BrowserReady
                            false -> LinkState.Unsupported
                            null -> LinkState.Unreachable
                        })
                    }
                }
            }
        }
    }
}
