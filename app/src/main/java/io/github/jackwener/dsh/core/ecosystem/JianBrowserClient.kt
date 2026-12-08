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
        val snapshot: String = "", val targets: List<String> = emptyList())
    private val controls = ConcurrentHashMap<String, Control>()
    private val binderWorker = ThreadPoolExecutor(1, 1, 15, TimeUnit.SECONDS, SynchronousQueue()).apply {
        allowCoreThreadTimeOut(true)
    }

    internal suspend fun controlSnapshot(
        owner: String, maxChars: Int, existing: Boolean, url: String? = null, choose: suspend (List<String>) -> Int?,
    ): JSONObject {
        require(!existing || url.isNullOrBlank()) { "公开链接和已有标签选择只能使用一种" }
        if (!existing) {
            if (!url.isNullOrBlank()) return openBackground(owner, url, maxChars)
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
        if (!supports("browser.consent.in_agent", "browser.control.renewable")) throw BrowserFailure("jian_browser_update_required",
            "请更新配套简浏览器以使用任务授权续期。")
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
            "No eligible existing tabs. To read a public page, open a new background tab instead.")
        if (reply.getString("status") != "OK") throw controlLost()
        val offer = reply.getString("offer")?.takeIf { it.length == 36 } ?: throw controlLost()
        val origins = reply.getStringArray("origins")?.toList()?.takeIf {
            it.size in 1..16 && it.all { origin -> origin.isNotBlank() && origin.length <= 256 }
        } ?: throw controlLost()
        val selected = withTimeoutOrNull(50_000L) { choose(origins) }?.takeIf { it in origins.indices }
            ?: throw BrowserFailure("jian_browser_consent_denied", "No existing tab was authorized.")
        beforeGrant()
        return remoteCall { it.grantExistingTab(offer, selected) }?.takeIf { it.getString("status") == "OK" }
            ?.getString("grant")?.takeIf { it.length == 36 } ?: throw controlLost()
    }

    internal suspend fun openBackground(owner: String, url: String, maxChars: Int): JSONObject {
        access.requireEnabled()
        if (url.isBlank() && capabilitySupport("browser.background.blank") == false) throw BrowserFailure("jian_browser_update_required",
            "当前简浏览器尚不支持默认新建空白任务页，请更新配套版本。可以直接提供公开 HTTPS 链接新建后台页。")
        if (!supports("browser.background.open")) throw BrowserFailure("jian_browser_background_unavailable",
            "Jian Browser background tabs could not be reached or verified. Check Multi-app connectivity. For a public URL you may use SugarDot's built-in browser.")
        if (!supports("browser.background.shared", "browser.control.renewable")) throw BrowserFailure("jian_browser_update_required",
            "请更新配套简浏览器以沿用网站登录和任务授权。")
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
        val control = Control(token, SystemClock.elapsedRealtime() + TASK_IDLE_MS)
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
        val control = current(owner)
        if (remoteCall { it.scroll(control.token, delta).getString("status") } != "OK") throw controlLost()
        return awaitSnapshot(owner, control, 2500)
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

    private data class SnapshotReply(val status: String, val body: String = "", val id: String = "", val targets: List<Bundle> = emptyList(), val nextAction: String? = null)

    private suspend fun awaitSnapshot(owner: String, control: Control, maxChars: Int): JSONObject {
        val end = SystemClock.elapsedRealtime() + 20_000L
        while (true) {
            val page = snapshot(owner, control, maxChars)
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
            SnapshotReply(status, text, reply.getString("snapshot").orEmpty(), items, reply.getString("nextAction"))
        } ?: run {
            controls.remove(owner, control)
            throw controlLost()
        }
        val (status, body, id, targets) = data
        if (status in setOf("LOADING", "BUSY")) return JSONObject().put("status", "loading")
        if (status != "OK") {
            controls.remove(owner, control)
            throw controlLost()
        }
        if (id.length !in 1..256) throw controlLost()
        val ids = targets.map { it.getString("id").orEmpty() }
        val deadline = if (data.nextAction == "jian_browser_open") control.deadline else SystemClock.elapsedRealtime() + TASK_IDLE_MS
        if (ids.any { it.length !in 1..256 } || !controls.replace(owner, control,
                control.copy(deadline = deadline, snapshot = id, targets = ids))) throw controlLost()
        val elements = JSONArray()
        targets.forEachIndexed { index, target ->
            elements.put(JSONObject().put("id", index + 1).put("role", target.getString("kind"))
                .put("name", target.getString("label").orEmpty().take(140)))
        }
        return pageResult(body, maxChars).put("snapshotId", id).put("elements", elements).apply {
            if (data.nextAction == "jian_browser_open") {
                put("status", "blank")
                put("nextAction", "Call jian_browser_open with the user's public HTTPS URL to load a page in the background. The empty task tab is ready.")
            }
        }
    }

    private fun backgroundLoadFailed(status: String) = BrowserFailure("jian_browser_background_load_failed",
        "Jian Browser did not return a readable background page ($status). Use SugarDot's built-in browser for public pages if suitable.")

    private fun current(owner: String): Control = controls[owner]?.takeIf { SystemClock.elapsedRealtime() < it.deadline } ?: throw controlLost()

    private suspend fun supports(vararg capabilities: String): Boolean = capabilitySupport(*capabilities) == true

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

    private fun controlLost() = BrowserFailure("jian_browser_unavailable", "Jian Browser could not confirm the selected page or action. Check the browser before retrying.")

    private fun readBody(reply: Bundle): String {
        @Suppress("DEPRECATION")
        val fd = reply.getParcelable<ParcelFileDescriptor>("body")
        if (reply.getString("status") != "OK" || reply.getString("mimeType") != "text/plain; charset=utf-8" || fd == null) {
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
        try { capabilitySupport("browser.background.open", "browser.consent.in_agent") }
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
        const val VERSION = 2
        const val MAX_BYTES = 262_144
        const val TASK_IDLE_MS = 5 * 60_000L
    }
}
