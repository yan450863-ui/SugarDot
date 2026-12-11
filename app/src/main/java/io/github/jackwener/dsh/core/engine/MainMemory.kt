package io.github.jackwener.dsh.core.engine

import android.content.Context
import android.os.Bundle
import android.util.AtomicFile
import android.util.Log
import io.github.jackwener.dsh.core.session.MainConversation
import java.io.Closeable
import java.io.File
import java.net.Proxy
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

internal object MainMemory {
    private fun dir(context: Context) = File(context.filesDir, "dsh-home/android")
    private fun disabled(context: Context) = AtomicFile(File(dir(context), "main-memory-off"))

    fun available(context: Context) = binary(context).isFile
    fun enabled(context: Context) = !disabled(context).baseFile.exists()

    fun setEnabled(context: Context, enabled: Boolean) {
        dir(context).mkdirs()
        val marker = disabled(context)
        if (enabled) marker.delete() else {
            val stream = marker.startWrite()
            marker.finishWrite(stream)
        }
    }

    private fun binary(context: Context) = File(context.applicationInfo.nativeLibraryDir, "libsugardot_memory.so")
    private fun bridge(context: Context) = File(dir(context), "main-memory-endpoint.json")
    private val client by lazy {
        OkHttpClient.Builder().proxy(Proxy.NO_PROXY).followRedirects(false)
            .retryOnConnectionFailure(false).callTimeout(2, TimeUnit.SECONDS).build()
    }

    data class Note(val id: String, val text: String, val locked: Boolean)
    data class Notes(val revision: Long, val entries: List<Note>)

    suspend fun notes(context: Context, revision: Long? = null, operation: JSONObject? = null): Notes =
        withContext(Dispatchers.IO) {
            val lease = JSONObject(String(AtomicFile(bridge(context)).readFully(), Charsets.UTF_8))
            val port = lease.getInt("port").also { require(it in 1..65535) }
            val token = lease.getString("token").also { require(it.length in 32..200) }
            val request = Request.Builder()
                .url("http://127.0.0.1:$port/v1/surface?scope_id=${MainConversation.ID}")
                .header("Authorization", "Bearer $token")
                .apply {
                    if (operation == null) return@apply
                    val payload = JSONObject().put("expected_revision", requireNotNull(revision))
                        .put("reason", "Edited in SugarDot settings")
                        .put("operations", JSONArray().put(operation))
                    patch(payload.toString().toRequestBody("application/json".toMediaType()))
                }.build()
            client.newCall(request).execute().use { response ->
                check(response.isSuccessful) { "Surface memory request failed" }
                val surface = JSONObject(requireNotNull(response.body).string()).getJSONObject("surface")
                val entries = surface.getJSONArray("entries")
                Notes(surface.getLong("revision"), List(entries.length()) { index ->
                    val item = entries.getJSONObject(index)
                    Note(item.getString("entry_id"), item.getString("text"), item.optBoolean("locked"))
                })
            }
        }

    fun start(context: Context, environment: Bundle): Closeable? {
        if (!available(context)) return null
        val data = File(context.noBackupFilesDir, "main-memory").apply { mkdirs() }
        val bridge = bridge(context)
        val endpoint = AtomicFile(bridge)
        bridge.parentFile?.mkdirs()
        endpoint.delete()
        val token = File(data, "lease-${UUID.randomUUID()}")
        val process = ProcessBuilder(binary(context).path, "--app-child", "--port", "0",
            "--data-dir", data.path, "--token-file", token.path)
            .directory(data).redirectError(File("/dev/null")).start()
        environment.putString("DSH_MAIN_MEMORY_ENDPOINT", bridge.path)
        val gate = Any()
        var closed = false
        thread(name = "main-memory-ready", isDaemon = true) {
            try {
                val line = process.inputStream.bufferedReader().use { it.readLine() }
                val port = line?.let { Regex("SugarDot Memory http://127\\.0\\.0\\.1:(\\d+)/").matchEntire(it) }
                    ?.groupValues?.get(1)?.toIntOrNull() ?: error("Memory did not report its port")
                val value = token.readText().trim()
                require(port in 1..65535 && value.length in 32..200)
                synchronized(gate) {
                    if (!closed) {
                        val output = endpoint.startWrite()
                        try {
                            output.write(JSONObject().put("port", port).put("token", value).toString().toByteArray())
                            endpoint.finishWrite(output)
                        } catch (error: Exception) {
                            endpoint.failWrite(output)
                            throw error
                        }
                    }
                }
            } catch (_: Exception) {
                Log.w("MainMemory", "Local main conversation memory did not start")
            } finally { token.delete() }
        }
        return Closeable {
            synchronized(gate) { closed = true; endpoint.delete() }
            runCatching { process.outputStream.close() }
            process.destroy()
            token.delete()
        }
    }
}
