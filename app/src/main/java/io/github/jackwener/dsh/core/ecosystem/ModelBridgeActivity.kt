package io.github.jackwener.dsh.core.ecosystem

import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import dagger.hilt.android.AndroidEntryPoint
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.data.SettingsRepository
import io.github.jackwener.dsh.core.engine.EngineManager
import io.github.jackwener.dsh.core.session.SessionModels
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

@AndroidEntryPoint
class ModelBridgeActivity : ComponentActivity() {
    @Inject lateinit var engine: EngineManager
    @Inject lateinit var settings: SettingsRepository
    @Inject lateinit var access: MultiAppAccess
    private var requestId: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        if (Build.VERSION.SDK_INT >= 31) window.setHideOverlayWindows(true)
        requestId = runCatching { intent.getStringExtra("requestId") }.getOrNull()?.takeIf { id ->
            runCatching { UUID.fromString(id).toString() == id }.getOrDefault(false)
        }
        if (!trustedCaller()) return finishResult("PERMISSION")
        if (!access.enabled.value) return finishResult("CONNECTIVITY_DISABLED")
        if (savedInstanceState != null) return finishResult("BUSY")
        val text = runCatching {
            if (intent.action != ACTION || intent.data != null || intent.clipData != null ||
                intent.extras?.keySet() != setOf("protocolVersion", "requestId", "text") ||
                intent.getIntExtra("protocolVersion", 0) != 2 || requestId == null
            ) null else intent.getStringExtra("text")
        }.getOrNull()
        if (text.isNullOrBlank() || text.toByteArray(Charsets.UTF_8).size > MAX_INPUT_BYTES) return finishResult("BAD_ARGS")
        if (access.modelSharing.value) { complete(text); return }

        val content = ScrollView(this).apply {
            val margin = (24 * resources.displayMetrics.density).toInt()
            setPadding(margin, margin / 2, margin, margin / 2)
            addView(TextView(this@ModelBridgeActivity).apply { this.text = text; textSize = 16f })
        }
        android.app.AlertDialog.Builder(this)
            .setTitle(R.string.ecosystem_model_consent)
            .setView(content)
            .setNegativeButton(android.R.string.cancel) { _, _ -> finishResult("DENIED") }
            .setPositiveButton(R.string.ecosystem_model_submit) { _, _ -> complete(text) }
            .setOnCancelListener { finishResult("DENIED") }
            .show()
    }

    private fun complete(text: String) {
        if (!access.enabled.value) return finishResult("CONNECTIVITY_DISABLED")
        val waiting = android.app.AlertDialog.Builder(this)
            .setMessage(R.string.ecosystem_model_waiting)
            .setNegativeButton(android.R.string.cancel) { _, _ -> finishResult("DENIED") }
            .setOnCancelListener { finishResult("DENIED") }
            .show()
        lifecycleScope.launch {
            if (!execution.tryLock()) {
                waiting.dismiss()
                finishResult("BUSY")
                return@launch
            }
            try {
                val reply = withTimeout(90_000L) {
                    val st = settings.settings.first()
                    val model = SessionModels.default(st)
                    val route = engine.sessionRoute(model)
                    val peer = engine.sdk(route)
                    val callId = "jian-model-${UUID.randomUUID()}"
                    try {
                        peer.request("android/temporary/reply", buildJsonObject {
                            put("id", callId); put("provider", route.provider); put("model", route.model)
                            put("instruction", ""); put("maxOutputTokens", 2048)
                            if (route.effort.isNotEmpty()) put("reasoningEffort", route.effort)
                            putJsonArray("messages") { addJsonObject { put("role", "user"); put("text", text) } }
                        }).jsonObject
                    } finally {
                        if (!currentCoroutineContext().isActive) withContext(NonCancellable) {
                            withTimeoutOrNull(2_000L) {
                                runCatching { peer.request("android/temporary/cancel", buildJsonObject { put("id", callId) }) }
                            }
                        }
                    }
                }
                val answer = reply["text"]?.jsonPrimitive?.contentOrNull
                if (answer.isNullOrBlank() || answer.toByteArray(Charsets.UTF_8).size > 65_536) {
                    finishResult("INTERNAL")
                } else {
                    val result = Intent().putExtra("text", answer)
                    reply["inputTokens"]?.jsonPrimitive?.longOrNull?.let { result.putExtra("inputTokens", it) }
                    reply["outputTokens"]?.jsonPrimitive?.longOrNull?.let { result.putExtra("outputTokens", it) }
                    finishResult("OK", result)
                }
            } catch (_: TimeoutCancellationException) {
                finishResult("TIMEOUT")
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                finishResult("MODEL_UNAVAILABLE")
            } finally {
                waiting.dismiss()
                execution.unlock()
            }
        }
    }

    private fun trustedCaller(): Boolean = callingActivity?.packageName == JIAN_APP && callingPackage == JIAN_APP &&
        packageManager.checkSignatures(packageName, JIAN_APP) == PackageManager.SIGNATURE_MATCH

    private fun finishResult(status: String, result: Intent = Intent()) {
        if (isFinishing) return
        val verified = if (trustedCaller()) status else "PERMISSION"
        val response = if (verified == "OK") result else Intent()
        setResult(if (verified == "OK") RESULT_OK else RESULT_CANCELED,
            response.putExtra("requestId", requestId).putExtra("status", verified))
        finish()
    }

    private companion object {
        const val ACTION = "cn.jian.ecosystem.MODEL_COMPLETE"
        const val JIAN_APP = "cn.jianapp.offline"
        const val MAX_INPUT_BYTES = 8192
        val execution = Mutex()
    }
}
