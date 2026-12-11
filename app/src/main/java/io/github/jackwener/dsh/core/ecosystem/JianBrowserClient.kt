package io.github.jackwener.dsh.core.ecosystem

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import cn.jian.ecosystem.browser.IBrowserBridge
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.jackwener.dsh.core.browser.BrowserFailure
import io.github.jackwener.dsh.core.browser.browserActionResult
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import org.json.JSONArray

@Singleton
class JianBrowserClient @Inject constructor(
    @ApplicationContext private val context: Context,
    private val access: MultiAppAccess,
) {
    private data class Control(val token: String, val deadline: Long, val existing: Boolean = false,
        val snapshot: String = "", val targets: List<String> = emptyList(), val requestedUrl: String? = null,
        val targetState: String? = null, val documentId: String? = null)
    private val controls = ConcurrentHashMap<String, Control>()
    private val binderWorker = ThreadPoolExecutor(1, 1, 15, TimeUnit.SECONDS, SynchronousQueue()).apply {
        allowCoreThreadTimeOut(true)
    }

    internal suspend fun automationOpen(owner: String, url: String?, existing: Boolean,
                                        choose: suspend (List<String>) -> Int?): JSONObject {
        requireAutomation()
        controlSnapshot(owner, 2500, existing, url, choose)
        return automationRead(owner, JSONObject())
    }

    internal suspend fun automationRead(owner: String, options: JSONObject): JSONObject {
        requireAgentConsent()
        val deadline = SystemClock.elapsedRealtime() + 20_000L
        do {
            val control = current(owner)
            val bundle = Bundle().apply { putString("json", options.toString()) }
            val page = remoteCall { service ->
                val reply = service.readAutomation(control.token, bundle)
                if (reply.getString("status") != "OK") return@remoteCall null
                JSONObject(readBody(reply, "application/json; charset=utf-8"))
            } ?: throw bridgeUnavailable()
            if (!page.optBoolean("ok", page.optString("status") == "loading")) {
                val code = page.optString("code", "jian_browser_invalid_snapshot")
                if (code in setOf("not_authorized", "user_took_over")) controls.remove(owner, control)
                throw BrowserFailure(code, page.optString("error", "Jian Browser did not return a usable snapshot. Read the current page before another action."))
            }
            if (page.optString("status") == "loading") {
                controls.replace(owner, control, control.copy(snapshot = "", targets = emptyList()))
                delay(150)
                continue
            }
            val snapshot = page.optString("snapshotId")
            val document = page.optString("documentId")
            val items = page.optJSONArray("elements") ?: throw BrowserFailure("jian_browser_invalid_snapshot", "The element list is missing.")
            if (snapshot.length != 36 || document.length !in 1..256 || items.length() > 200) throw controlLost()
            val ids = (0 until items.length()).map { items.optJSONObject(it)?.optInt("id")?.takeIf { id -> id > 0 }?.toString() ?: throw controlLost() }
            if (!controls.replace(owner, control, control.copy(snapshot = snapshot, targets = ids, documentId = document,
                    targetState = page.optString("targetState"), deadline = SystemClock.elapsedRealtime() + TASK_IDLE_MS))) throw controlLost()
            return page.put("source", "jian_browser").put("sessionId", control.token)
        } while (SystemClock.elapsedRealtime() < deadline)
        throw BrowserFailure("browser_wait_timeout", "Jian Browser is still loading. Keep this task tab and read it again.")
    }

    internal suspend fun automationAction(owner: String, snapshot: String?, id: Int?, action: String, value: String?, submit: Boolean,
                                          confirm: suspend (String, String, String) -> Boolean): JSONObject {
        requireAgentConsent()
        val control = current(owner)
        val reference = snapshot ?: control.snapshot
        if (reference != control.snapshot || reference.isBlank() || id != null && id.toString() !in control.targets)
            throw BrowserFailure("stale_snapshot", "Read the current Jian Browser page and use its returned element ID and snapshotId.")
        val command = JSONObject().put("action", action).put("submit", submit)
        value?.let { command.put("value", it) }
        val prepared = remoteCall { it.prepareAction(control.token, reference, id?.toString().orEmpty(), Bundle().apply { putString("json", command.toString()) }) }
            ?: throw bridgeUnavailable()
        val prepareStatus = prepared.getString("status")
        if (prepareStatus != "OK") throw BrowserFailure(when (prepareStatus) {
            "STALE" -> "stale_snapshot"; "MANUAL" -> "manual_browser_required"; "UNSUPPORTED" -> "unsupported_action"; else -> "jian_browser_action_rejected"
        }, "Jian Browser did not prepare the action ($prepareStatus). Read the page; do not repeat this action blindly.")
        val grant = prepared.getString("actionGrant")?.takeIf { it.length == 36 } ?: throw controlLost()
        var finished = false
        val receipt: JSONObject
        try {
            val details = remoteCall { it.describeAction(grant) }?.takeIf { it.getString("status") == "OK" } ?: throw controlLost()
            val origin = details.getString("origin")?.takeIf { it.length in 1..256 } ?: throw controlLost()
            val label = details.getString("label")?.takeIf { it.length in 1..180 } ?: action
            val approved = withTimeoutOrNull(50_000L) { confirm(origin, label, action) } == true
            receipt = remoteCall { service ->
                val reply = service.finishAction(grant, approved)
                if (reply.getString("status") != "OK") return@remoteCall null
                JSONObject(readBody(reply, "application/json; charset=utf-8"))
            } ?: JSONObject().put("ok", true).put("dispatched", approved).put("verified", false)
                .put("status", "dispatched").put("effect", "dispatch_unconfirmed")
            finished = true
            if (!approved) throw BrowserFailure("user_declined", "The action was not approved in SugarDot.")
            if (!receipt.optBoolean("ok")) throw BrowserFailure(receipt.optString("code", "jian_browser_action_rejected"),
                receipt.optString("error", "The action was rejected. Read the current page before continuing."))
        } finally {
            controls.computeIfPresent(owner) { _, live -> if (live.token == control.token) live.copy(snapshot = "", targets = emptyList()) else live }
            if (!finished) withContext(NonCancellable) { remoteCall(allowDisabled = true) { it.finishAction(grant, false) } }
        }
        val page = try { automationRead(owner, JSONObject()) } catch (failure: BrowserFailure) {
            if (failure.code !in setOf("browser_wait_timeout", "jian_browser_background_unavailable")) throw failure
            JSONObject().put("status", "navigation_pending").put("source", "jian_browser").put("sessionId", control.token)
                .put("nextAction", "Read the same task tab with browser_read before another action.")
        }
        if (receipt.has("directAttachment")) page.put("downloadUrl", receipt.optString("directAttachment"))
            .put("nextAction", "Use browser_download(url) for this attachment, then check the returned downloadId with jian_download_status.")
        return browserActionResult(page, receipt, action)
    }

    internal suspend fun automationWait(owner: String, text: String?, elementId: Int?, state: String, timeoutMs: Long): JSONObject {
        val control = current(owner)
        val condition = JSONObject().put("state", state)
        text?.let { condition.put("text", it) }
        elementId?.let { condition.put("elementId", it).put("documentId", control.documentId) }
        val deadline = SystemClock.elapsedRealtime() + timeoutMs.coerceIn(100, 20_000)
        do {
            val page = automationRead(owner, JSONObject().put("condition", condition))
            if (page.optBoolean("conditionMet")) return page
            delay(100)
        } while (SystemClock.elapsedRealtime() < deadline)
        throw BrowserFailure("browser_wait_timeout", "The requested Jian Browser condition did not appear before the timeout.")
    }

    private suspend fun requireAutomation() {
        when (capabilitySupport("browser.automation.v1")) {
            true -> Unit
            false -> throw BrowserFailure("jian_browser_update_required", "Update the paired Jian Browser to use the unified automation tools.")
            null -> throw bridgeUnavailable()
        }
    }

    internal suspend fun controlSnapshot(
        owner: String, maxChars: Int, existing: Boolean, url: String? = null, choose: suspend (List<String>) -> Int?,
    ): JSONObject {
        require(!existing || url.isNullOrBlank()) { "公开链接和已有标签选择只能使用一种" }
        if (!existing) {
            if (!url.isNullOrBlank()) {
                controls[owner]?.takeIf { jianCanReuseReadUrl(url, it.requestedUrl, it.deadline, SystemClock.elapsedRealtime()) }
                    ?.let { return awaitSnapshot(owner, it, maxChars) }
                return openBackground(owner, url, maxChars)
            }
            val current = controls[owner]?.takeIf { SystemClock.elapsedRealtime() < it.deadline }
                ?: return openBackground(owner, "", maxChars)
            return awaitSnapshot(owner, current, maxChars)
        }
        controls[owner]?.takeIf { it.existing && SystemClock.elapsedRealtime() < it.deadline }?.let {
            return awaitSnapshot(owner, it, maxChars)
        }
        val token = selectExisting(true, choose) { revoke(owner) }
        val control = Control(token, SystemClock.elapsedRealtime() + TASK_IDLE_MS, existing = true)
        controls[owner] = control
        return awaitSnapshot(owner, control, maxChars)
    }

    private suspend fun requireAgentConsent() {
        requireRunningPeer()
        when (capabilitySupport("browser.consent.in_agent", "browser.control.renewable")) {
            true -> Unit
            false -> throw BrowserFailure("jian_browser_update_required", "请更新配套简浏览器以使用任务授权续期。")
            null -> throw bridgeUnavailable()
        }
    }

    private suspend fun selectExisting(
        control: Boolean, choose: suspend (List<String>) -> Int?, beforeGrant: suspend () -> Unit = {},
    ): String {
        requireAgentConsent()
        val reply = withTimeoutOrNull(3_000L) {
            var offer = remoteCall { it.offerExistingTabs(control) }
            while (offer?.getString("status") == "STARTING") {
                delay(150)
                offer = remoteCall { it.offerExistingTabs(control) }
            }
            offer
        } ?: throw controlLost()
        if (reply.getString("status") == "NO_TABS") throw BrowserFailure("jian_browser_no_tabs",
            "No eligible existing tabs. In Jian Browser, keep the intended normal HTTPS tab loaded, select another normal tab, then retry. For a public URL, open a separate background tab.")
        if (reply.getString("status") != "OK") throw controlLost()
        val offer = reply.getString("offer")?.takeIf { it.length == 36 } ?: throw controlLost()
        val origins = reply.getStringArray("origins")?.toList()?.takeIf {
            it.size in 1..16 && it.all { origin -> origin.isNotBlank() && origin.length <= 256 }
        } ?: throw controlLost()
        val handoff = reply.getBooleanArray("handoffRequired")?.takeIf { it.size == origins.size }
        val choices = if (handoff == null) origins else origins.mapIndexed { index, origin ->
            if (handoff[index]) "$origin（切到简浏览器主页后在后台控制）" else origin
        }
        val selected = withTimeoutOrNull(50_000L) { choose(choices) }?.takeIf { it in origins.indices }
            ?: throw BrowserFailure("jian_browser_consent_denied", "No existing tab was authorized.")
        beforeGrant()
        return remoteCall { it.grantExistingTab(offer, selected) }?.takeIf { it.getString("status") == "OK" }
            ?.getString("grant")?.takeIf { it.length == 36 } ?: throw controlLost()
    }

    internal suspend fun openBackground(owner: String, url: String, maxChars: Int): JSONObject {
        requireRunningPeer()
        if (url.isBlank() && capabilitySupport("browser.background.blank") == false) throw BrowserFailure("jian_browser_update_required",
            "当前简浏览器尚不支持默认新建空白任务页，请更新配套版本。可以直接提供公开 HTTPS 链接新建后台页。")
        when (capabilitySupport("browser.background.open", "browser.background.shared", "browser.control.renewable")) {
            true -> Unit
            false -> throw BrowserFailure("jian_browser_update_required", "请更新配套简浏览器以沿用网站登录和任务授权。")
            null -> throw bridgeUnavailable()
        }
        try { revoke(owner) } catch (cancelled: CancellationException) { throw cancelled } catch (_: BrowserFailure) { /* Expired read-only session. */ }
        val reply = withTimeoutOrNull(6_000L) {
            var response = remoteCall { it.openBackground(url) }
            while (response?.getString("status") == "STARTING") {
                delay(200)
                response = remoteCall { it.openBackground(url) }
            }
            response
        }
        val status = reply?.getString("status") ?: "UNKNOWN"
        val token = reply?.getString("session")?.takeIf { it.length in 1..256 }
        if (status != "LOADING" || token == null) throw BrowserFailure("jian_browser_background_failed",
            "Jian Browser could not open a background tab ($status). Check the result before retrying.")
        val control = Control(token, SystemClock.elapsedRealtime() + TASK_IDLE_MS, requestedUrl = url.takeIf { it.isNotBlank() })
        controls[owner] = control
        var opened = false
        try {
            return awaitSnapshot(owner, control, maxChars).also { opened = true }
        } finally {
            if (!opened) withContext(NonCancellable) {
                controls.remove(owner, control)
                remoteCall(allowDisabled = true) { it.revoke(token) }
            }
        }
    }

    internal suspend fun scroll(owner: String, delta: Int): JSONObject {
        var control = current(owner)
        if (jianLayoutUnavailable(control.targetState)) {
            // Read the same page once to allow recovery, but never send scroll to a known unusable viewport.
            val page = awaitSnapshot(owner, control, 2500)
            val state = page.optString("targetState")
            if (jianLayoutUnavailable(state)) return JianScrollReport(state, false).addTo(page, delta, dispatched = false)
            control = current(owner)
        }
        val reply = remoteCall { it.scroll(control.token, delta) }
        val status = reply?.getString("status")
        val after = control.copy(snapshot = "", targets = emptyList(),
            deadline = if (status == "OK") SystemClock.elapsedRealtime() + TASK_IDLE_MS else control.deadline)
        if (status != "OK") {
            if (jianSnapshotDropsControl(status)) {
                controls.remove(owner, control)
                throw controlLost()
            }
            controls.replace(owner, control, after)
            throw BrowserFailure("jian_browser_scroll_unconfirmed",
                "Jian Browser did not confirm the scroll. Keep the current tab and read it with jian_browser_snapshot before another action. Do not automatically repeat a scroll after a timeout.")
        }
        if (!controls.replace(owner, control, after)) throw controlLost()
        return JianScrollReport.from(reply!!, delta).addTo(awaitSnapshot(owner, after, 2500), delta)
    }

    internal suspend fun click(owner: String, snapshot: String, index: Int, confirm: suspend (String, String) -> Boolean): JSONObject {
        requireAgentConsent()
        val control = current(owner)
        val target = control.targets.getOrNull(index - 1)?.takeIf { control.snapshot == snapshot } ?: throw controlLost()
        val action = remoteCall { it.prepareClick(control.token, snapshot, target) }
            ?.takeIf { it.getString("status") == "OK" }?.getString("actionGrant")
            ?.takeIf { it.length in 1..256 } ?: throw controlLost()
        var finished = false
        var clicked = false
        try {
            val details = remoteCall { it.describeClick(action) }?.takeIf { it.getString("status") == "OK" }
                ?: throw controlLost()
            val site = details.getString("origin")?.takeIf { it.isNotBlank() && it.length <= 256 } ?: throw controlLost()
            val label = details.getString("label")?.takeIf { it.isNotBlank() && it.length <= 140 } ?: throw controlLost()
            val approved = withTimeoutOrNull(50_000L) { confirm(site, label) } == true
            val status = remoteCall { it.finishClick(action, approved).getString("status") }
            finished = true
            if (!approved) throw BrowserFailure("jian_browser_action_rejected", "The click was not approved inside SugarDot.")
            if (status != "OK") throw controlLost()
            clicked = true
        } finally {
            controls.replace(owner, control, control.copy(snapshot = "", targets = emptyList(),
                deadline = if (clicked) SystemClock.elapsedRealtime() + TASK_IDLE_MS else control.deadline))
            if (!finished) withContext(NonCancellable) {
                remoteCall(allowDisabled = true) { it.finishClick(action, false) }
            }
        }
        return JSONObject().put("source", "jian_browser").put("status", "dispatched")
    }

    internal suspend fun revoke(owner: String) {
        val control = controls.remove(owner) ?: return
        if (remoteCall(allowDisabled = true) { it.revoke(control.token).getString("status") } != "OK") throw controlLost()
    }

    private data class SnapshotReply(val status: String, val body: String = "", val id: String = "", val targets: List<Bundle> = emptyList(),
        val nextAction: String? = null, val targetState: String? = null,
        val metrics: JianPageMetrics = JianPageMetrics(null, null, null, null, null, null))

    private suspend fun awaitSnapshot(owner: String, control: Control, maxChars: Int): JSONObject {
        val end = SystemClock.elapsedRealtime() + 20_000L
        while (true) {
            val live = current(owner).takeIf { it.token == control.token } ?: throw controlLost()
            val page = snapshot(owner, live, maxChars)
            if (page.optString("status") != "loading") return page
            if (SystemClock.elapsedRealtime() >= end) throw backgroundLoadFailed("TIMEOUT")
            delay(250)
        }
    }

    private suspend fun snapshot(owner: String, control: Control, maxChars: Int): JSONObject {
        val data = remoteCall { service ->
            val reply = service.getSnapshot(control.token)
            val status = reply.getString("status").orEmpty()
            if (status != "OK") return@remoteCall SnapshotReply(status)
            val text = readBody(reply)
            @Suppress("DEPRECATION")
            val items = reply.getParcelableArrayList<Bundle>("targets").orEmpty().take(24)
            SnapshotReply(status, text, reply.getString("snapshot").orEmpty(), items,
                reply.getString("nextAction"), reply.getString("targetState"), JianPageMetrics.from(reply))
        } ?: run {
            controls.replace(owner, control, control.copy(snapshot = "", targets = emptyList()))
            throw bridgeUnavailable()
        }
        val (status, body, id) = data
        if (status in setOf("LOADING", "BUSY")) return JSONObject().put("status", "loading")
        if (status != "OK") {
            if (!jianSnapshotDropsControl(status)) {
                controls.replace(owner, control, control.copy(snapshot = "", targets = emptyList()))
                throw bridgeUnavailable()
            }
            controls.remove(owner, control)
            throw controlLost()
        }
        if (id.length !in 1..256) throw controlLost()
        val targetState = jianSnapshotTargetState(if (data.metrics.unavailable) "viewport_unavailable" else data.targetState,
            data.targets.isNotEmpty())
        val targets = if (jianLayoutUnavailable(targetState)) emptyList() else data.targets
        val ids = targets.map { it.getString("id").orEmpty() }
        val deadline = if (data.nextAction == "jian_browser_open") control.deadline else SystemClock.elapsedRealtime() + TASK_IDLE_MS
        if (ids.any { it.length !in 1..256 } || !controls.replace(owner, control,
                control.copy(deadline = deadline, snapshot = id, targets = ids, targetState = targetState))) throw controlLost()
        val elements = JSONArray()
        targets.forEachIndexed { index, target ->
            val label = target.getString("label").orEmpty().take(140)
            elements.put(JSONObject().put("id", index + 1).put("role", target.getString("kind"))
                .put("label", label).put("name", label))
        }
        return pageResult(body, maxChars).put("snapshotId", id).put("elements", elements).apply {
            if (data.nextAction == "jian_browser_open") {
                put("status", "blank")
                put("nextAction", "Call jian_browser_open with the user's public HTTPS URL to load a page in the background. The empty task tab is ready.")
            } else {
                jianAddSnapshotDiagnostics(this, targetState, data.metrics)
            }
        }
    }

    private fun backgroundLoadFailed(status: String) = BrowserFailure("jian_browser_background_load_failed",
        "Jian Browser did not return a readable background page ($status). Use SugarDot's built-in browser for public pages if suitable.")

    private fun current(owner: String): Control = controls[owner]?.takeIf { SystemClock.elapsedRealtime() < it.deadline } ?: throw controlLost()


    // Null means the bridge could not be reached. False requires an explicit incompatible reply.
    private suspend fun capabilitySupport(vararg capabilities: String): Boolean? {
        access.requireEnabled()
        if (context.packageManager.checkSignatures(context.packageName, PACKAGE) != PackageManager.SIGNATURE_MATCH ||
            context.checkSelfPermission(PERMISSION) != PackageManager.PERMISSION_GRANTED) return null
        return remoteCall { bridge ->
            val reply = bridge.getCapabilities()
            reply.getInt("protocolVersion") >= VERSION && reply.getInt("minPeerProtocol", Int.MAX_VALUE) <= VERSION &&
                reply.getStringArray("capabilities").orEmpty().toSet().containsAll(capabilities.asList()) &&
                reply.getInt("maxBytes") in 1..MAX_BYTES
        }
    }

    private fun bridgeUnavailable() = BrowserFailure("jian_browser_background_unavailable",
        "简浏览器暂未回应。若在多应用联通显示「未启动」，点「打开简浏览器」后返回；若已启动，请在原对话重试读取，不必先重新选标签。")

    private fun requireRunningPeer() {
        access.requireEnabled()
        val peer = access.apps().firstOrNull { it.packageName == PACKAGE }
        if (peer?.trusted == true && peer.stopped) throw BrowserFailure("jian_browser_stopped",
            "简浏览器尚未启动。打开 SugarDot → 设置 → 多应用联通，点「打开简浏览器」，返回此对话再试。")
    }

    private fun controlLost() = BrowserFailure("jian_browser_unavailable", "Jian Browser could not confirm the selected page or action. Check the browser before retrying.")

    private fun readBody(reply: Bundle, mimeType: String = "text/plain; charset=utf-8"): String {
        @Suppress("DEPRECATION")
        val fd = reply.getParcelable<ParcelFileDescriptor>("body")
        if (reply.getString("status") != "OK" || reply.getString("mimeType") != mimeType || fd == null) {
            fd?.close()
            throw IOException("Jian Browser rejected or invalidated the page request")
        }
        return ParcelFileDescriptor.AutoCloseInputStream(fd).use { input ->
            val body = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                if (body.size() + count > MAX_BYTES) throw IOException("Jian Browser returned an oversized page")
                body.write(buffer, 0, count)
            }
            body.toByteArray().toString(Charsets.UTF_8)
        }
    }

    private fun pageResult(page: String, maxChars: Int): JSONObject {
        val limit = maxChars.coerceIn(1, 40_000)
        val end = if (limit < page.length && Character.isLowSurrogate(page[limit])) limit - 1 else limit
        return JSONObject().put("source", "jian_browser").put("text", page.take(end)).put("truncated", page.length > end)
    }

    internal suspend fun checkConnection(): Boolean? = if (access.enabled.value) {
        try { capabilitySupport("browser.background.open", "browser.background.shared", "browser.consent.in_agent", "browser.control.renewable") }
        catch (_: BrowserFailure) { null }
    } else null

    private suspend fun <T> remoteCall(allowDisabled: Boolean = false, block: (IBrowserBridge) -> T): T? = withContext(Dispatchers.Main.immediate) {
        if (!allowDisabled) access.requireEnabled()
        val bind = CompletableDeferred<IBrowserBridge?>()
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, service: IBinder) {
                bind.complete(IBrowserBridge.Stub.asInterface(service))
            }
            override fun onNullBinding(name: ComponentName) { bind.complete(null) }
            override fun onServiceDisconnected(name: ComponentName) { bind.complete(null) }
            override fun onBindingDied(name: ComponentName) { bind.complete(null) }
        }
        val intent = Intent("cn.jian.ecosystem.BROWSER_BRIDGE").setClassName(PACKAGE, "$COMPONENT_PREFIX.BrowserBridgeService")
        try {
            if (!context.bindService(intent, connection, Context.BIND_AUTO_CREATE)) return@withContext null
        } catch (_: SecurityException) {
            return@withContext null
        }
        try {
            withTimeoutOrNull(1_500L) {
                val bridge = bind.await() ?: return@withTimeoutOrNull null
                suspendCancellableCoroutine { continuation ->
                    binderWorker.execute {
                        if (continuation.isActive) {
                            try {
                                continuation.resume(block(bridge))
                            } catch (failure: Exception) {
                                continuation.resumeWithException(failure)
                            }
                        }
                    }
                }
            }
        } catch (failure: CancellationException) {
            throw failure
        } catch (_: RejectedExecutionException) {
            null
        } catch (_: android.os.RemoteException) {
            null
        } catch (_: IOException) {
            null
        } catch (_: RuntimeException) {
            null
        } finally {
            context.unbindService(connection)
        }
    }

    private companion object {
        const val PACKAGE = "cn.jianbrowser.smartcookielab"
        const val PERMISSION = "$PACKAGE.permission.BROWSER_BRIDGE"
        const val COMPONENT_PREFIX = "com.cookiejarapps.android.smartcookieweb.ecosystem"
        const val CAPABILITY = "browser.read"
        const val VERSION = 3
        const val MAX_BYTES = 262_144
        const val TASK_IDLE_MS = 5 * 60_000L
    }
}
