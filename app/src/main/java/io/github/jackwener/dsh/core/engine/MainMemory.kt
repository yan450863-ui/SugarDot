package io.github.jackwener.dsh.core.engine

import android.content.Context
import android.os.Bundle
import android.util.AtomicFile
import android.util.Log
import java.io.Closeable
import java.io.File
import java.util.UUID
import kotlin.concurrent.thread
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

    fun start(context: Context, environment: Bundle): Closeable? {
        if (!available(context)) return null
        val data = File(context.noBackupFilesDir, "main-memory").apply { mkdirs() }
        val bridge = File(dir(context), "main-memory-endpoint.json")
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
