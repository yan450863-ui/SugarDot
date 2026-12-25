package io.github.jackwener.dsh.core.ecosystem

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import androidx.activity.result.ActivityResult
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.jackwener.dsh.core.browser.BROWSER_DOWNLOAD_MAX_BYTES
import io.github.jackwener.dsh.core.browser.BrowserAttachmentOffer
import io.github.jackwener.dsh.core.browser.BrowserFailure
import java.io.OutputStream
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

internal enum class JianPublicDownloadConsent { Unknown, NeedsGrant, PerTransfer, Automatic }

@Suppress("DEPRECATION")
internal fun publicAttachmentConsent(state: android.os.Bundle, now: Long = System.currentTimeMillis()): JianPublicDownloadConsent {
    if (state.getString("code") != "OK" || !state.getBoolean("enabled")) return JianPublicDownloadConsent.Unknown
    val granted = state.get("publicAttachmentAuthorized") as? Boolean ?: return JianPublicDownloadConsent.Unknown
    val expiry = state.get("publicAttachmentExpiresAt") as? Long ?: return JianPublicDownloadConsent.Unknown
    if (!granted || expiry <= now) return JianPublicDownloadConsent.NeedsGrant
    // Only an explicit false from a current grant permits automatic handling.
    return if (state.get("publicAttachmentConfirmationRequired") == false) JianPublicDownloadConsent.Automatic
        else JianPublicDownloadConsent.PerTransfer
}

@Singleton
class JianDownloadClient @Inject constructor(
    @ApplicationContext private val context: Context,
    private val activityResults: EcosystemActivityResults,
    private val access: MultiAppAccess,
) {
    private val providerWorker = java.util.concurrent.ThreadPoolExecutor(0, 2, 15, java.util.concurrent.TimeUnit.SECONDS,
        java.util.concurrent.SynchronousQueue(), java.util.concurrent.ThreadFactory { runnable -> Thread(runnable, "jian-provider").apply { isDaemon = true } })
    private fun trustedHost() = context.packageManager.checkSignatures(context.packageName, PACKAGE) == PackageManager.SIGNATURE_MATCH

    internal fun supportsBackgroundDownload(): Boolean {
        if (!trustedHost() || context.checkSelfPermission(USE_CAPABILITIES) != PackageManager.PERMISSION_GRANTED) return false
        val provider = context.packageManager.resolveContentProvider(DOWNLOADS_AUTHORITY, 0)
        val tasks = context.packageManager.resolveContentProvider(TASKS_AUTHORITY, 0)
        return tasks?.packageName == PACKAGE && tasks.name == "$COMPONENT_PREFIX.AutomationTaskProvider" && tasks.exported &&
            provider?.packageName == PACKAGE && provider.exported && provider.name == "$COMPONENT_PREFIX.PublicDownloadProvider" &&
            provider.readPermission == USE_CAPABILITIES
    }

    internal suspend fun enqueueBackground(id: String, url: String, name: String): JSONObject {
        access.requireEnabled()
        val arguments = JSONObject().put("input", url).put("parameters", JSONObject().put("fileName", name))
        return providerCall(DOWNLOADS_AUTHORITY, "downloads.enqueueConfirmed", request("tools.call", id).put("arguments", arguments))
    }

    // Existing tasks remain readable with a valid host grant after the local switch is turned off.
    internal suspend fun backgroundStatus(taskId: String): JSONObject {
        if (!isUuid(taskId)) throw failure("invalid_task", "原任务编号无效，未发起下载。")
        return providerCall(TASKS_AUTHORITY, "tasks.get", request("tasks.get").put("taskId", taskId))
    }

    internal suspend fun authorizeBackground() {
        availabilityProblem()?.let { throw failure("jian_download_unavailable", it) }
        val reply = try { exchange(request("tools.authorize")) { it() } }
        catch (_: ActivityNotFoundException) { throw failure("jian_gateway_missing", "找不到简应用授权入口，请检查配套版本。") }
        if (reply.optString("code") != "OK") throw hostFailure("jian_download_denied", reply, "简应用未授予下载权限。")
        if (reply.optLong("expiresAt") <= System.currentTimeMillis())
            throw failure("jian_grant_expired", "下载授权已失效或未返回有效期，请在简应用中核对。")
    }

    internal suspend fun publicDownloadConsent(): JianPublicDownloadConsent {
        access.requireEnabled()
        val state = access.peerStatus(PACKAGE) ?: return JianPublicDownloadConsent.Unknown
        return publicAttachmentConsent(state)
    }

    internal fun availabilityProblem(): String? = when {
        !access.enabled.value -> "多应用联通已关闭，请在设置中开启。"
        !trustedHost() -> "简应用未安装，或签名与 SugarDot 不一致。请安装同一维护版本。"
        !supportsBackgroundDownload() -> "简应用缺少后台下载入口或签名权限，请检查配套版本。"
        else -> null
    }

    private suspend fun providerCall(authority: String, method: String, body: JSONObject): JSONObject = withContext(Dispatchers.IO) {
        if (!trustedHost()) throw failure("jian_app_unavailable", "请安装与糖点同一维护版本的简应用，再检查联通。")
        val provider = context.packageManager.resolveContentProvider(authority, 0)
        val component = if (authority == TASKS_AUTHORITY) "AutomationTaskProvider" else "PublicDownloadProvider"
        if (provider?.packageName != PACKAGE || provider.name != "$COMPONENT_PREFIX.$component" || !provider.exported) throw missingProvider()
        val reply = kotlinx.coroutines.withTimeout(8_000L) {
            kotlinx.coroutines.suspendCancellableCoroutine<android.os.Bundle?> { continuation ->
                try {
                    providerWorker.execute {
                        if (continuation.isActive) try {
                            val result = context.contentResolver.call(Uri.parse("content://$authority"), method, body.toString(), null)
                            if (continuation.isActive) continuation.resumeWith(Result.success(result))
                        } catch (failure: Exception) {
                            val issue = when (failure) {
                                is IllegalArgumentException -> missingProvider()
                                is SecurityException -> this@JianDownloadClient.failure("jian_permission_denied", "简应用拒绝访问，请核对签名权限和公开附件授权。")
                                else -> failure
                            }
                            if (continuation.isActive) continuation.resumeWith(Result.failure(issue))
                        }
                    }
                } catch (_: java.util.concurrent.RejectedExecutionException) {
                    continuation.resumeWith(Result.failure(failure("jian_connection_busy", "简应用连接仍未返回，请稍后核对原任务。")))
                }
            }
        }
        if (reply == null) throw missingProvider()
        decode(reply.getString(RESPONSE), body)
    }

    private fun missingProvider() =
        failure("jian_download_provider_unavailable", "简应用下载服务未响应，系统可能限制了后台启动。请手动打开简应用后核对原任务。")

    internal suspend fun moduleCall(
        capability: String?,
        arguments: JSONObject,
        confirm: suspend (suspend () -> ActivityResult) -> ActivityResult,
    ): JSONObject {
        if (!trustedHost()) throw failure("jian_app_unavailable", "Jian App is absent or uses a different signing certificate.")
        try {
            val list = exchange(request("tools.list", capability = null), confirm)
            val code = list.optString("code")
            if (code != "OK") throw hostFailure("jian_catalog_failed", list, "Jian App could not provide its tool catalog.")
            val tools = list.optJSONArray("tools")
                ?: throw failure("jian_catalog_invalid", "Jian App returned a tool catalog in an unsupported format.")
            if (capability == null) return JSONObject().put("source", "jian_app").put("tools", tools)
            val entry = (0 until tools.length()).asSequence().mapNotNull { tools.optJSONObject(it)?.optJSONObject("x-jian") }
                .firstOrNull { it.optString("capabilityId") == capability && it.optBoolean("available") &&
                    it.optString("inputMode") == "NONE" && it.optString("completion") == "INTERACTIVE_HANDOFF" }
            if (entry == null) throw failure("jian_module_unavailable", "The requested Jian App screen is not available for this call.")
            val submit = request("tools.call", capability = capability).put("arguments", arguments)
            val reply = exchange(submit, confirm)
            if (reply.optString("code") != "AUTHORIZATION_REQUIRED") return reply
            val authorization = exchange(request("tools.authorize", capability = capability), confirm)
            return if (authorization.optString("code") == "OK") exchange(submit, confirm) else authorization
        } catch (_: ActivityNotFoundException) {
            throw failure("jian_app_unavailable", "Jian App's tool gateway is unavailable.")
        }
    }

    internal suspend fun download(
        offer: BrowserAttachmentOffer,
        output: OutputStream,
        confirm: suspend (suspend () -> ActivityResult) -> ActivityResult,
    ): Long? {
        if (!trustedHost()) return null
        val provider = context.packageManager.resolveContentProvider(TASKS_AUTHORITY, 0)
        if (provider?.packageName != PACKAGE || provider.name != "$COMPONENT_PREFIX.AutomationTaskProvider") return null
        val arguments = JSONObject().put("input", offer.url.toString())
            .put("parameters", JSONObject().put("fileName", offer.name))
        val submit = request("tools.call", offer.id).put("arguments", arguments)
        val initial = try {
            exchange(submit, confirm)
        } catch (_: ActivityNotFoundException) {
            return null
        }
        val accepted = if (initial.optString("code") == "AUTHORIZATION_REQUIRED") {
            val auth = exchange(request("tools.authorize"), confirm)
            when (auth.optString("code")) {
                "MODULE_NOT_INSTALLED", "CAPABILITY_UNAVAILABLE" -> return null
                "OK" -> exchange(submit, confirm)
                else -> throw failure("jian_download_denied", "Jian App did not authorize the download.")
            }
        } else initial
        val task = when (accepted.optString("code")) {
            "MODULE_NOT_INSTALLED", "CAPABILITY_UNAVAILABLE" -> return null
            "DENIED", "AUTHORIZATION_REQUIRED" -> throw failure("jian_download_denied", "Jian App did not authorize the download.")
            "OK" -> accepted.optJSONObject("task") ?: throw unknown()
            else -> throw unknown()
        }
        val id = task.optString("taskId").takeIf(::isUuid) ?: throw unknown()
        if (task.optString("capabilityId") != CAPABILITY) throw unknown()
        val final = withTimeoutOrNull(65_000L) {
            var state = task
            while (state.optString("state") in setOf("ACCEPTED", "RUNNING", "PAUSED")) {
                delay(1_000)
                val query = request("tasks.get").put("taskId", id)
                val reply = try {
                    context.contentResolver.call(Uri.parse("content://$TASKS_AUTHORITY"), "tasks.get", query.toString(), null)
                } catch (_: SecurityException) {
                    throw unknown()
                }
                val envelope = decode(reply?.getString(RESPONSE), query)
                state = envelope.optJSONObject("task")?.takeIf { envelope.optString("code") == "OK" } ?: throw unknown()
                if (state.optString("taskId") != id || state.optString("capabilityId") != CAPABILITY) throw unknown()
            }
            state
        } ?: throw unknown()
        when (final.optString("state")) {
            "COMPLETED" -> Unit
            "FAILED", "CANCELLED" -> throw failure("jian_download_failed", "The Jian App download ended without a file.")
            else -> throw unknown()
        }
        return copyOutput(id, final, output)
    }

    internal suspend fun copyOutput(id: String, final: JSONObject, output: OutputStream): Long {
        if (!trustedHost() || !isUuid(id)) throw unknown()
        val uri = Uri.Builder().scheme("content").authority("$PACKAGE.automation.outputs")
            .appendPath(CAPABILITY).appendPath(id).build()
        if (final.optString("capabilityId") != CAPABILITY || final.optJSONObject("result")?.optString("uri") != uri.toString()) {
            throw unknown()
        }
        val current = currentCoroutineContext()
        var copied = 0L
        context.contentResolver.openInputStream(uri)?.use { input ->
            val buffer = ByteArray(32 * 1024)
            while (true) {
                current.ensureActive()
                val count = input.read(buffer)
                if (count < 0) break
                copied += count
                if (copied > BROWSER_DOWNLOAD_MAX_BYTES) throw failure("download_too_large", "The attachment exceeds 100 MiB.")
                output.write(buffer, 0, count)
            }
        } ?: throw unknown()
        return copied
    }

    private suspend fun exchange(
        request: JSONObject,
        confirm: suspend (suspend () -> ActivityResult) -> ActivityResult,
    ): JSONObject {
        access.requireEnabled()
        val intent = Intent("cn.jianapp.automation.REQUEST").setClassName(PACKAGE, "$COMPONENT_PREFIX.AutomationGatewayActivity")
            .putExtra("cn.jianapp.automation.REQUEST_JSON", request.toString())
        val result = try {
            confirm { activityResults.request(intent) }
        } catch (_: EcosystemActivityUnavailable) {
            if (request.optString("method") == "tools.authorize") throw failure("jian_grant_pending", "未收到授权结果，请回到手机完成已有授权请求。")
            throw unknown()
        } catch (_: SecurityException) {
            if (request.optString("method") == "tools.authorize") throw failure("jian_grant_denied", "系统拒绝打开简应用授权页，请检查应用权限。")
            throw unknown()
        }
        if (result.resultCode != Activity.RESULT_OK) throw failure("jian_download_denied", "已取消简应用请求。")
        return decode(result.data?.getStringExtra(RESPONSE), request)
    }

    private fun request(method: String, id: String = UUID.randomUUID().toString(), capability: String? = CAPABILITY) = JSONObject()
        .put("version", 1).put("method", method).put("capabilityId", capability).put("requestId", id)

    private fun decode(raw: String?, request: JSONObject): JSONObject {
        if (raw.isNullOrBlank() || raw.length > 262_144) throw unknown()
        val reply = runCatching { JSONObject(raw) }.getOrElse { throw unknown() }
        if (reply.optInt("version") != 1 || reply.optString("requestId") != request.getString("requestId")) throw unknown()
        return reply
    }

    private fun isUuid(value: String): Boolean = runCatching { UUID.fromString(value).toString() == value }.getOrDefault(false)
    private fun failure(code: String, message: String) = BrowserFailure(code, message)
    private fun hostFailure(code: String, reply: JSONObject, message: String): BrowserFailure {
        val hostCode = reply.optString("code").takeIf { it.matches(Regex("[A-Z_]{1,64}")) } ?: "UNKNOWN"
        val detail = reply.optString("message").trim().take(240)
        return failure(code, "${detail.ifBlank { message }} ($hostCode)")
    }
    private fun unknown() = failure("result_unknown", "简应用未返回匹配的回执，请先在简应用中核对原请求。")

    private companion object {
        const val PACKAGE = "cn.jianapp.offline"
        const val TASKS_AUTHORITY = "$PACKAGE.automation.tasks"
        const val DOWNLOADS_AUTHORITY = "$PACKAGE.automation.downloads"
        const val USE_CAPABILITIES = "cn.jianapp.permission.USE_CAPABILITIES"
        const val COMPONENT_PREFIX = "cn.jianapp.ecosystem"
        const val CAPABILITY = "download.public.attachment"
        const val RESPONSE = "cn.jianapp.automation.RESPONSE_JSON"
    }
}
