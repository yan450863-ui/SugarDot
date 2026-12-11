package io.github.jackwener.dsh.localmodel

import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

enum class LoadPhase(val label: String) {
    START("启动引擎"), MODEL("读取模型"), CACHE("分配缓存"), GRAPH("准备计算"), CHECK("核对窗口");

    companion object {
        fun fromLog(line: String): LoadPhase? = when {
            line.contains("compute buffer") || line.contains("graph nodes") -> GRAPH
            line.contains("llama_kv_cache") || line.contains("llama_memory") -> CACHE
            line.contains("llama_model_loader") || line.contains("load_tensors") -> MODEL
            else -> null
        }
    }
}

class EngineLoader(client: OkHttpClient) {
    private val controlClient = client.newBuilder()
        .connectTimeout(2, TimeUnit.SECONDS)
        .readTimeout(2, TimeUnit.SECONDS)
        .callTimeout(4, TimeUnit.SECONDS)
        .build()

    suspend fun awaitReady(
        origin: String,
        apiKey: String,
        isAlive: () -> Boolean,
        contextFromProps: (String) -> Int,
        checkingContext: () -> Unit,
        timeoutMillis: Long = ModelSpec.LOAD_TIMEOUT_MILLIS,
    ) {
        val completed = withTimeoutOrNull(timeoutMillis) {
            while (true) {
                check(isAlive()) { "本地引擎已退出" }
                val healthCode = try {
                    get("$origin/health", apiKey).first
                } catch (_: IOException) {
                    503
                }
                if (healthCode == 200) break
                check(healthCode == 503) { "引擎状态检查失败（HTTP $healthCode）" }
                delay(300)
            }
            checkingContext()
            check(isAlive()) { "本地引擎已退出" }
            val (code, body) = get("$origin/props", apiKey)
            check(code == 200) { "窗口检查失败（HTTP $code）" }
            val actualContext = contextFromProps(body)
            require(actualContext == ModelSpec.CONTEXT) { "实际窗口未达到 262K（$actualContext）" }
            check(isAlive()) { "本地引擎已退出" }
            true
        }
        check(completed == true) { "模型加载超时" }
    }

    // Keep the cancellation hook installed until the complete body has been read.
    private suspend fun get(url: String, apiKey: String): Pair<Int, String> = suspendCancellableCoroutine { continuation ->
        val call = controlClient.newCall(Request.Builder().url(url).header("Authorization", "Bearer $apiKey").build())
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, exception: IOException) {
                continuation.resumeWithException(exception)
            }

            override fun onResponse(call: Call, response: Response) {
                val result = try {
                    response.use { it.code to it.body?.string().orEmpty() }
                } catch (exception: IOException) {
                    continuation.resumeWithException(exception)
                    return
                }
                continuation.resume(result)
            }
        })
    }
}
