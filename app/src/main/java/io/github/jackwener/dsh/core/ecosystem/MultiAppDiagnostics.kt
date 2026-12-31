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
    Stopped("未连接 · 服务未响应"),
    Dormant("上次已连接 · 当前未响应"), PeerDisabled("对端已关闭联通"), Unsupported("联通接口不兼容，请检查配套版本"),
    Unreachable("暂时无法连接"), Denied("联通权限不可用"),
    ProviderUnavailable("暂时无法启动联通服务"),
    GrantUnavailable("已连接，暂时无法读取下载授权"),
    AuthorizeDownload("已连接，下载待授权"), DownloadReady("已连接，后台下载已就绪"),
    BrowserReady("已连接 · 后台标签按需打开"), LocalReady("已开启"),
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
        return access.apps().mapIndexed { index, app ->
            when {
                app.version == null -> LinkCheck(app, LinkState.Missing)
                !app.trusted -> LinkCheck(app, LinkState.SignatureMismatch)
                !access.enabled.value -> LinkCheck(app, LinkState.Disabled)
                index == 0 -> LinkCheck(app, LinkState.LocalReady)
                else -> when (val status = access.probe(app.packageName)) {
                    PeerStatus.Unsupported -> LinkCheck(app, LinkState.Unsupported)
                    PeerStatus.ProviderUnavailable -> LinkCheck(app, LinkState.ProviderUnavailable)
                    PeerStatus.Unreachable -> LinkCheck(app, LinkState.Unreachable)
                    PeerStatus.PermissionDenied -> LinkCheck(app, LinkState.Denied)
                    is PeerStatus.Available -> when {
                        !status.reply.getBoolean("enabled") -> LinkCheck(app, LinkState.PeerDisabled)
                        app.packageName == "cn.jianapp.offline" -> when {
                            !downloads.supportsBackgroundDownload() -> LinkCheck(app, LinkState.Unsupported)
                            else -> when (val consent = publicAttachmentConsent(status.reply)) {
                                JianPublicDownloadConsent.Unknown -> LinkCheck(app, LinkState.GrantUnavailable)
                                JianPublicDownloadConsent.NeedsGrant -> LinkCheck(app, LinkState.AuthorizeDownload)
                                else -> LinkCheck(app, LinkState.DownloadReady, consent == JianPublicDownloadConsent.PerTransfer)
                            }
                        }
                        else -> LinkCheck(app, when (browser.checkConnection()) {
                            true -> LinkState.BrowserReady
                            false -> LinkState.Unsupported
                            null -> LinkState.Unreachable
                        })
                    }
                }
            }.let { result ->
                // Keep a verified association through sleep, never through an explicit refusal.
                if (result.state == LinkState.ProviderUnavailable || result.state == LinkState.Unreachable) {
                    when {
                        access.previouslyVerified(app) -> LinkCheck(app, LinkState.Dormant)
                        app.stopped -> LinkCheck(app, LinkState.Stopped)
                        else -> result
                    }
                } else result
            }.also { result ->
                when (result.state) {
                    LinkState.DownloadReady, LinkState.AuthorizeDownload, LinkState.GrantUnavailable,
                    LinkState.BrowserReady -> access.recordLink(app, true)
                    LinkState.Stopped, LinkState.Dormant, LinkState.LocalReady -> Unit
                    else -> access.recordLink(app, false)
                }
            }
        }
    }
}
