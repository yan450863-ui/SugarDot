package io.github.jackwener.dsh.localmodel

import android.content.Context
import android.content.Intent
import android.app.ActivityManager
import android.net.Uri
import android.os.PowerManager
import android.util.Log
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.InetAddress
import java.net.Proxy
import java.net.ServerSocket
import java.util.UUID
import java.util.concurrent.TimeUnit

class ModelRuntime(private val context: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val files = ModelFiles(context)
    private val mutableState = MutableStateFlow(LocalState())
    val state = mutableState.asStateFlow()
    private val downloadClient = OkHttpClient.Builder().connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS).build()
    private val client = downloadClient.newBuilder().proxy(Proxy.NO_PROXY)
        .readTimeout(0, TimeUnit.SECONDS).build()
    private val loader = EngineLoader(client)
    private var job: Job? = null
    @Volatile private var activeCall: Call? = null
    @Volatile private var process: Process? = null
    private var port = 0
    private var apiKey = ""
    @Volatile private var nativeTail = ArrayDeque<String>()
    @Volatile private var lastExitCode: Int? = null
    private var processWatcher: Job? = null

    fun initialize() {
        scope.launch {
            try {
                val backendName = context.getSharedPreferences("local-ui", 0).getString("backend", null)
                val backend = InferenceBackend.entries.firstOrNull { it.name == backendName } ?: InferenceBackend.CPU
                mutableState.update { it.copy(backend = backend) }
                val previousLog = withContext(Dispatchers.IO) {
                    File(context.filesDir, "native-last.log").takeIf { it.isFile }?.readLines().orEmpty().takeLast(80)
                }
                nativeTail.addAll(previousLog)
                val (ready, messages) = withContext(Dispatchers.IO) { files.ready() to files.readHistory() }
                mutableState.update { it.copy(modelReady = ready, messages = messages, historyReady = true) }
            } catch (_: Exception) {
                mutableState.update { it.copy(modelReady = files.ready(), historyReady = true, error = "对话记录读取失败") }
            }
        }
    }

    fun draft(text: String) { mutableState.update { it.copy(draft = text) } }
    fun selectBackend(backend: InferenceBackend) {
        if (state.value.busy || state.value.loaded || !state.value.historyReady) return
        context.getSharedPreferences("local-ui", 0).edit().putString("backend", backend.name).apply()
        mutableState.update { it.copy(backend = backend, error = null) }
    }
    fun dismissError() { mutableState.update { it.copy(error = null) } }
    fun removeAttachment() { if (!state.value.busy) mutableState.update { it.copy(attachment = null) } }

    private fun operation(work: Work, block: suspend () -> Unit) {
        if (state.value.busy || !state.value.historyReady) return
        mutableState.update { it.copy(work = work, bytes = 0, error = null) }
        try {
            ContextCompat.startForegroundService(context, Intent(context, LocalService::class.java))
        } catch (exception: Exception) {
            mutableState.update { it.copy(work = Work.NONE, error = "无法启动后台运行，请重新打开应用") }
            return
        }
        job = scope.launch {
            val power = context.getSystemService(PowerManager::class.java)
            val wakeLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "SugarDot:LocalModel")
            try {
                wakeLock.acquire(2 * 60 * 60 * 1000L)
                block()
            } catch (_: CancellationException) {
                // User cancellation keeps a partial download or generated answer available.
            } catch (exception: Exception) {
                currentCoroutineContext().ensureActive()
                mutableState.update { it.copy(error = exception.message ?: "操作失败，请重试") }
            } finally {
                activeCall = null
                if (wakeLock.isHeld) wakeLock.release()
                mutableState.update { it.copy(work = Work.NONE, modelReady = files.ready()) }
            }
        }
    }

    fun download() = operation(Work.DOWNLOAD) {
        withContext(Dispatchers.IO) {
            files.download(downloadClient, { activeCall = it }, ::progress)
        }
    }

    fun importModel(uri: Uri) = operation(Work.IMPORT) {
        withContext(Dispatchers.IO) { files.import(uri, ::progress) }
    }

    private fun progress(work: Work, bytes: Long) {
        mutableState.update { it.copy(work = work, bytes = bytes) }
    }

    fun attach(uri: Uri) = operation(Work.ATTACH) {
        val attachment = withContext(Dispatchers.IO) { files.attachment(uri) }
        mutableState.update { it.copy(attachment = attachment) }
    }

    fun load() = operation(Work.LOAD) {
        require(files.ready()) { "请先下载或导入模型" }
        if (process != null) return@operation
        val started = android.os.SystemClock.elapsedRealtime()
        mutableState.update { it.copy(loadPhase = LoadPhase.START, loadSeconds = 0) }
        val ticker = scope.launch {
            while (true) {
                mutableState.update { it.copy(loadSeconds = ((android.os.SystemClock.elapsedRealtime() - started) / 1000).toInt()) }
                delay(1000)
            }
        }
        try {
            val completed = withTimeoutOrNull(ModelSpec.LOAD_TIMEOUT_MILLIS) {
                val nativeDirectory = File(context.applicationInfo.nativeLibraryDir)
                val launcher = File(nativeDirectory, "liblocal-launcher.so")
                val server = File(nativeDirectory, "liblocal-server.so")
                require(launcher.canExecute() && server.canExecute()) { "此安装包需要 ARM64 手机" }
                apiKey = UUID.randomUUID().toString() + UUID.randomUUID().toString()
                val keyFile = File(context.filesDir, "server.key").apply { writeText(apiKey) }
                port = withContext(Dispatchers.IO) {
                    ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { it.localPort }
                }
                val arguments = listOf(
                    launcher.path, server.path, "--model", files.model.path, "--alias", "Qwen3.5-4B",
                    "--host", "127.0.0.1", "--port", port.toString(), "--api-key-file", keyFile.path,
                    "--ctx-size", ModelSpec.CONTEXT.toString(), "--parallel", "1", "--fit", "off",
                    "--threads", Runtime.getRuntime().availableProcessors().coerceIn(1, 4).toString(),
                    "--threads-batch", Runtime.getRuntime().availableProcessors().coerceIn(1, 8).toString(),
                    "--batch-size", "512", "--ubatch-size", "128", "--device", state.value.backend.device,
                    "--gpu-layers", state.value.backend.gpuLayers,
                    "--cache-type-k", "q8_0", "--cache-type-v", "q8_0", "--flash-attn", "on",
                    "--cache-ram", "0", "--ctx-checkpoints", "1", "--no-context-shift",
                    "--no-warmup", "--jinja", "--reasoning", "off", "--no-webui",
                )
                nativeTail = ArrayDeque()
                lastExitCode = null
                val child = withContext(NonCancellable + Dispatchers.IO) {
                    ProcessBuilder(arguments).directory(nativeDirectory).redirectErrorStream(true).apply {
                        environment()["LD_LIBRARY_PATH"] = nativeDirectory.path
                        environment()["HOME"] = context.filesDir.path
                        environment()["TMPDIR"] = context.cacheDir.path
                    }.start().also { process = it }
                }
                watch(child)
                loader.awaitReady(
                    origin = "http://127.0.0.1:$port",
                    apiKey = apiKey,
                    isAlive = { child.isAlive },
                    contextFromProps = { body ->
                        JSONObject(body).optJSONObject("default_generation_settings")?.optInt("n_ctx", 0) ?: 0
                    },
                    checkingContext = { mutableState.update { it.copy(loadPhase = LoadPhase.CHECK) } },
                )
                true
            }
            check(completed == true) { "模型加载超时（10 分钟）" }
            currentCoroutineContext().ensureActive()
            mutableState.update { it.copy(loaded = true) }
        } catch (exception: CancellationException) {
            throw exception
        } catch (exception: Exception) {
            killProcess()
            withContext(NonCancellable) { processWatcher?.join() }
            error("${exception.message ?: "模型加载失败"}\n${diagnostics()}")
        } finally {
            ticker.cancel()
            if (!state.value.loaded) {
                killProcess()
                withContext(NonCancellable) { processWatcher?.join() }
            }
        }
    }

    private fun watch(child: Process) {
        val tail = nativeTail
        processWatcher = scope.launch(Dispatchers.IO) {
            val exit = monitorEngineProcess(child) { line ->
                synchronized(tail) {
                    tail.addLast(line.take(1000))
                    if (tail.size > 80) tail.removeFirst()
                }
                LoadPhase.fromLog(line)?.let { phase ->
                    mutableState.update { current ->
                        if (process === child && current.work == Work.LOAD && phase.ordinal > current.loadPhase.ordinal) {
                            current.copy(loadPhase = phase)
                        } else current
                    }
                }
            }
            if (nativeTail === tail) {
                lastExitCode = exit.code
                synchronized(tail) {
                    exit.outputError?.let { tail.addLast("输出流已关闭（$it）") }
                    tail.addLast("引擎退出码 ${exit.code}")
                }
                val log = synchronized(tail) { tail.joinToString("\n") }
                try {
                    File(context.filesDir, "native-last.log").writeText(log)
                } catch (exception: java.io.IOException) {
                    Log.w("SugarDotLocal", "Could not save engine output", exception)
                }
            }
            withContext(Dispatchers.Main) {
                if (process === child) {
                    process = null
                    if (state.value.loaded) {
                        activeCall?.cancel()
                        mutableState.update { it.copy(loaded = false, error = nativeError()) }
                    }
                }
            }
        }
    }

    private fun nativeError(): String {
        return "本地引擎退出\n${diagnostics()}"
    }

    fun diagnostics(): String {
        val memory = ActivityManager.MemoryInfo()
        context.getSystemService(ActivityManager::class.java).getMemoryInfo(memory)
        val available = String.format(java.util.Locale.ROOT, "%.1f", memory.availMem / (1024.0 * 1024 * 1024))
        val child = process
        val exit = if (child?.isAlive == true) "运行中" else lastExitCode?.let { "退出码 $it" } ?: "已停止"
        val output = nativeTail
        val tail = synchronized(output) { output.takeLast(30).joinToString("\n") }
        return "${state.value.status}\n262,144 token · ${state.value.backend.label} · $exit\n系统可用 $available GiB\n${tail.takeLast(6000)}"
    }

    fun stop() {
        job?.cancel()
        activeCall?.cancel()
        if (state.value.work == Work.LOAD) killProcess()
    }

    fun unload() {
        stop()
        killProcess()
        mutableState.update { it.copy(loaded = false) }
    }

    private fun killProcess() {
        val child = process
        process = null
        child?.destroyForcibly()
    }

    fun newConversation() = operation(Work.PREPARE) {
        withContext(NonCancellable) {
            withContext(Dispatchers.IO) { files.saveHistory(emptyList()) }
            mutableState.update { it.copy(messages = emptyList(), promptTokens = null, tokensPerSecond = null, attachment = null) }
        }
    }

    fun send() = operation(Work.PREPARE) {
        require(state.value.loaded) { "请先加载模型" }
        val snapshot = state.value
        require(snapshot.draft.isNotBlank() || snapshot.attachment != null) { "请输入消息" }
        val user = ChatMessage(UUID.randomUUID().toString(), "user", snapshot.draft.trim(), snapshot.attachment)
        val history = snapshot.messages.filter { it.text.isNotEmpty() || it.attachment != null } + user
        val messages = JSONArray().put(JSONObject().put("role", "system").put("content", "你是小点，使用中文清楚地回答用户。"))
        history.forEach { messages.put(JSONObject().put("role", it.role).put("content", it.content())) }
        val requestBody = JSONObject().put("messages", messages).put("reasoning_effort", "none")
            .put("model", "Qwen3.5-4B")
            .put("chat_template_kwargs", JSONObject().put("enable_thinking", false))
        val tokens = withContext(Dispatchers.IO) {
            val prompt = postJson("/apply-template", requestBody).getString("prompt")
            postJson("/tokenize", JSONObject().put("content", prompt).put("add_special", true))
                .getJSONArray("tokens").length()
        }
        mutableState.update { it.copy(promptTokens = tokens) }
        requestBody.put("max_tokens", ModelSpec.outputBudget(tokens))
            .put("stream", true).put("stream_options", JSONObject().put("include_usage", true))
            .put("temperature", 0.7).put("top_p", 0.8).put("top_k", 20)
        val answer = ChatMessage(UUID.randomUUID().toString(), "assistant", "")
        currentCoroutineContext().ensureActive()
        withContext(NonCancellable) {
            withContext(Dispatchers.IO) { files.saveHistory(history) }
            mutableState.update {
                it.copy(messages = history + answer, draft = "", attachment = null, work = Work.GENERATE, tokensPerSecond = null)
            }
        }
        val output = StringBuilder()
        try {
            withContext(Dispatchers.IO) { stream(requestBody, answer.id, output) }
        } finally {
            mutableState.update { current ->
                current.copy(messages = current.messages.map { if (it.id == answer.id) it.copy(text = output.toString()) else it }
                    .filter { it.text.isNotEmpty() || it.attachment != null })
            }
            withContext(NonCancellable + Dispatchers.IO) { files.saveHistory(state.value.messages) }
        }
    }

    private suspend fun stream(body: JSONObject, answerId: String, output: StringBuilder) {
        val call = client.newCall(request("/v1/chat/completions").post(jsonBody(body)).build())
        activeCall = call
        try {
            currentCoroutineContext().ensureActive()
            call.execute().use { response ->
                checkResponse(response.code, response.isSuccessful, response.body?.let { if (!response.isSuccessful) it.string() else null })
                val source = response.body?.source() ?: error("回复为空")
                var lastReport = 0L
                var finished = false
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val line = source.readUtf8Line() ?: break
                    if (!line.startsWith("data:")) continue
                    val data = line.removePrefix("data:").trim()
                    if (data == "[DONE]") { finished = true; break }
                    if (data.isEmpty()) continue
                    val event = JSONObject(data)
                    event.optJSONObject("error")?.let { error(it.optString("message", "生成失败")) }
                    val choice = event.optJSONArray("choices")?.optJSONObject(0)
                    choice?.optJSONObject("delta")?.let { delta ->
                        if (!delta.isNull("content")) output.append(delta.optString("content"))
                    }
                    event.optJSONObject("timings")?.optDouble("predicted_per_second")?.takeIf { it.isFinite() }?.let { speed ->
                        mutableState.update { it.copy(tokensPerSecond = speed) }
                    }
                    val now = android.os.SystemClock.elapsedRealtime()
                    if (now - lastReport >= 80) {
                        val text = output.toString()
                        mutableState.update { current ->
                            current.copy(messages = current.messages.map { if (it.id == answerId) it.copy(text = text) else it })
                        }
                        lastReport = now
                    }
                }
                require(finished) { "生成连接中断，已保留收到的内容" }
            }
        } finally { activeCall = null }
    }

    private fun request(path: String) = Request.Builder().url("http://127.0.0.1:$port$path")
        .header("Authorization", "Bearer $apiKey")

    private fun jsonBody(body: JSONObject) = body.toString().toRequestBody("application/json; charset=utf-8".toMediaType())

    private suspend fun postJson(path: String, body: JSONObject): JSONObject = executeJson(request(path).post(jsonBody(body)).build())

    private suspend fun executeJson(request: Request): JSONObject {
        val call = client.newCall(request)
        activeCall = call
        return try {
            currentCoroutineContext().ensureActive()
            call.execute().use { response ->
                val text = response.body?.string().orEmpty()
                checkResponse(response.code, response.isSuccessful, text)
                JSONObject(text)
            }
        } finally { activeCall = null }
    }

    private fun checkResponse(code: Int, successful: Boolean, body: String?) {
        if (!successful) {
            val message = runCatching { JSONObject(body.orEmpty()).optJSONObject("error")?.optString("message") }.getOrNull()
            error(message?.takeIf { it.isNotBlank() } ?: "本地请求失败（HTTP $code）")
        }
    }
}
