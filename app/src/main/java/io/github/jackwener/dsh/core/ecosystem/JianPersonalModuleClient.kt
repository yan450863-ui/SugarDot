package io.github.jackwener.dsh.core.ecosystem

import android.app.PendingIntent
import android.app.ActivityOptions
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.Build
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import io.github.jackwener.dsh.core.platform.AppVisibility
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

private val moduleId = Regex("""user\.[a-z][a-z0-9_]{0,42}""")
internal const val JIAN_MODULE_LINK = "sugardot-module://open/"
internal fun jianModuleId(value: String): Boolean = value.matches(moduleId)
internal fun jianModuleLinkId(value: String): String? =
    value.takeIf { it.startsWith(JIAN_MODULE_LINK) }?.removePrefix(JIAN_MODULE_LINK)?.takeIf(::jianModuleId)

internal class JianModuleFailure(val code: String, message: String) : Exception(message)

@EntryPoint
@InstallIn(SingletonComponent::class)
internal interface JianPersonalModuleEntryPoint {
    fun jianPersonalModules(): JianPersonalModuleClient
}

@Singleton
class JianPersonalModuleClient @Inject constructor(
    @ApplicationContext private val context: Context,
    private val access: MultiAppAccess,
) {
    private val worker = ThreadPoolExecutor(0, 2, 15, TimeUnit.SECONDS, SynchronousQueue(), { action ->
        Thread(action, "jian-personal-module").apply { isDaemon = true }
    })

    internal suspend fun request(method: String, arg: String? = null, expected: Int? = null): Bundle {
        if (!access.enabled.value) throw JianModuleFailure("multi_app_disabled", "Enable Multi-app linking in both SugarDot and Jian App.")
        val pm = context.packageManager
        if (pm.checkSignatures(context.packageName, "cn.jianapp.offline") != PackageManager.SIGNATURE_MATCH)
            throw JianModuleFailure("jian_unavailable", "Install Jian App with the same signing certificate as SugarDot.")
        val info = pm.resolveContentProvider("cn.jianapp.offline.webmodules", 0)
        if (info?.packageName != "cn.jianapp.offline" || info.name != "cn.jianapp.PersonalModuleProvider" ||
            info.readPermission != "cn.jianapp.permission.USE_CAPABILITIES")
            throw JianModuleFailure("jian_update_required", "This Jian App version does not support web modules. Update Jian App to the matching version before trying again; nothing was installed.")
        val response = withTimeoutOrNull(8_000) {
            suspendCancellableCoroutine<Bundle?> { waiter ->
                try {
                    worker.execute {
                        if (waiter.isActive) {
                            val outcome = runCatching {
                                context.contentResolver.call(
                                    Uri.parse("content://cn.jianapp.offline.webmodules"),
                                    method, arg, expected?.let { Bundle().apply { putInt("expectedVersion", it) } },
                                )
                            }
                            if (waiter.isActive) waiter.resumeWith(outcome)
                        }
                    }
                } catch (_: RejectedExecutionException) {
                    waiter.resumeWith(Result.failure(JianModuleFailure("jian_busy", "Jian App is still handling another request.")))
                }
            }
        } ?: throw JianModuleFailure("result_unknown", "Jian App did not return a result. Read the module by ID and check its version before retrying.")
        if (response.getInt("schemaVersion") != 2)
            throw JianModuleFailure("jian_protocol_mismatch", "Update both apps to the web module protocol. Do not retry with a legacy module format.")
        return response
    }

    internal suspend fun open(id: String): Boolean {
        if (!jianModuleId(id) || !AppVisibility.isForeground) return false
        return try {
            val reply = request("open", id)
            @Suppress("DEPRECATION")
            val launch = reply.getParcelable<PendingIntent>("launch")
            if (reply.getString("code") != "ok" || launch?.creatorPackage != "cn.jianapp.offline" ||
                !access.enabled.value || !AppVisibility.isForeground) return false
            if (Build.VERSION.SDK_INT >= 34) {
                val options = ActivityOptions.makeBasic()
                    .setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
                    .toBundle()
                launch.send(context, 0, null, null, null, null, options)
            } else launch.send()
            true
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) { false }
    }
}
