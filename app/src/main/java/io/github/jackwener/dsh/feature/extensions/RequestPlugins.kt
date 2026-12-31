package io.github.jackwener.dsh.feature.extensions

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.magpie.MagpieGateway
import java.io.File
import java.util.zip.ZipFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject

// Dispatch only. The gateway validates the ZIP before review and again before installing.
internal fun isRequestArchive(file: File): Boolean = runCatching {
    ZipFile(file).use { zip ->
        val manifest = zip.getEntry("package.json") ?: zip.entries().asSequence().firstOrNull {
            it.name.endsWith("/package.json") && it.name.count { ch -> ch == '/' } == 1 && !it.name.startsWith("__MACOSX/")
        } ?: return false
        if (manifest.size !in 1L..262144L) return false
        val pkg = JSONObject(zip.getInputStream(manifest).bufferedReader().use { it.readText() })
        pkg.has("magpie") && pkg.optJSONObject("dsh")?.has("bundle") != true
    }
}.getOrDefault(false)

internal data class RequestPlugin(val name: String, val version: String, val enabled: Boolean, val capabilities: String, val options: String) {
    constructor(json: JSONObject) : this(json.getString("name"), json.getString("version"), json.optBoolean("enabled"),
        listOfNotNull("Hooks".takeIf { json.optBoolean("hooks") }, "Middleware".takeIf { json.optBoolean("middleware") }).joinToString(" + "),
        (json.optJSONObject("options") ?: JSONObject()).toString(2))
}

internal class RequestPlugins(private val context: Context, private val scope: CoroutineScope, private val error: MutableStateFlow<String?>) {
    private val gateway by lazy { MagpieGateway.from(context) }
    private val lock = Mutex()
    val entries = MutableStateFlow<List<RequestPlugin>>(emptyList())
    var selected by mutableStateOf<RequestPlugin?>(null)
        private set
    private var archive by mutableStateOf<ByteArray?>(null)
    val importing get() = archive != null
    var busy by mutableStateOf(false)
        private set
    var actionError by mutableStateOf<String?>(null)
        private set

    fun select(plugin: RequestPlugin?) {
        actionError = null
        archive = null
        selected = plugin
    }

    fun refresh() = submit { read(gateway.localPlugins()) }

    fun inspect(file: File) = submit {
        if (file.length() > (8L shl 20)) {
            error.value = context.getString(R.string.mp_large)
            return@submit
        }
        val bytes = withContext(Dispatchers.IO) { file.readBytes() }
        val result = gateway.inspectLocalPlugin(bytes)
        if (result.has("plugin")) {
            val plugin = RequestPlugin(result.getJSONObject("plugin"))
            if (!read(gateway.localPlugins())) return@submit
            archive = bytes
            selected = plugin
        } else {
            val code = result.optString("error")
            error.value = context.getString(R.string.mp_unsupported) + " ($code)"
        }
    }

    fun apply(action: String, options: JSONObject? = null) {
        val plugin = selected ?: return
        val zip = archive
        submit {
            val result = if (zip != null) gateway.installLocalPlugin(zip)
                else gateway.manageLocalPlugin(plugin.name, action, options)
            if (!read(result)) {
                actionError = error.value
                return@submit
            }
            val updated = entries.value.firstOrNull { it.name == plugin.name }
            select(updated?.takeIf { action == "install" || (action == "configure" && !it.enabled) })
        }
    }

    private fun read(result: JSONObject): Boolean {
        if (result.has("error")) {
            error.value = context.getString(R.string.magpie_plugin_failed) + " (" + result.optString("error") + ")"
            return false
        }
        val list = result.getJSONArray("plugins")
        entries.value = List(list.length()) { RequestPlugin(list.getJSONObject(it)) }
        return true
    }

    private fun submit(block: suspend () -> Unit) = scope.launch {
        lock.withLock {
            busy = true
            try { block() }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) {
                error.value = context.getString(R.string.magpie_plugin_failed)
                if (selected != null) actionError = error.value
            } finally { busy = false }
        }
    }
}
