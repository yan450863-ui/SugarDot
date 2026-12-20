package io.github.jackwener.dsh.core.session

import android.content.Context
import io.github.jackwener.dsh.core.data.FunctionPlan
import io.github.jackwener.dsh.core.data.SettingsRepository
import io.github.jackwener.dsh.core.engine.EngineManager
import io.github.jackwener.dsh.core.mainchat.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*

internal class MemoryReviewer(private val context: Context, private val engine: EngineManager,
                              private val settings: SettingsRepository, private val scope: CoroutineScope,
                              private val project: (String) -> String?) {
    private val mutex = Mutex()
    private data class BatchKey(val session: String, val project: String?, val model: SessionModel)
    private val jobs = mutableMapOf<BatchKey, Job>()
    private val candidates = mutableMapOf<BatchKey, MutableList<String>>()
    private val status get() = ChatRecords.reviewStatus
    private val prefs = context.getSharedPreferences("dream-memory", 0)
    private val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, name ->
        if (name in listOf("recall", "write", "review")) synchronized(jobs) {
            jobs.values.forEach { it.cancel() }; jobs.clear(); candidates.clear(); status.value = ""
        }
    }
    init { prefs.registerOnSharedPreferenceChangeListener(listener) }

    fun completed(id: String, text: String, model: SessionModel, valid: suspend () -> Boolean) {
        if (!ChatRecords.writable(context)) return
        val input = memoryCandidate(text) ?: return
        val projectId = project(id)
        val jobKey = BatchKey(id, projectId, model)
        scope.launch {
            if (project(id) != projectId || !valid()) return@launch
            val fact = localMemory(input)
            val saved = if (fact == null) 0 else try {
                ChatRecords.capture(context, id, listOf(fact), projectId = projectId)
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { status.value = "本机保存失败，请检查记忆容量。"; return@launch }
            if (!ChatRecords.reviewEnabled(context)) return@launch
            val candidate = if (fact == null) memoryReviewCandidate(input) else null
            if (candidate == null && (saved == 0 || fact?.layer != MemoryLayer.Temporary ||
                    ChatRecords.pendingDream(context, projectId).size < 3)) return@launch
            synchronized(jobs) {
                val queue = candidates.getOrPut(jobKey) { mutableListOf() }
                if (candidate != null && candidate !in queue) queue.add(candidate)
                if (queue.size > 4) queue.removeAt(0)
                if (jobs[jobKey]?.isActive == true) return@synchronized
                jobs[jobKey] = scope.launch worker@{
                    val current = currentCoroutineContext()[Job]
                    try {
                        while (isActive) {
                            delay(12000)
                            if (project(id) != projectId || !valid() || !ChatRecords.reviewEnabled(context)) return@worker
                            val batch = synchronized(jobs) { candidates.remove(jobKey).orEmpty().toList() }
                            if (batch.isNotEmpty()) review(id, model, batch, projectId, valid)
                            if (valid() && ChatRecords.pendingDream(context, projectId).size >= 3) {
                                review(id, model, emptyList(), projectId, valid)
                            }
                            // A turn may complete while the model is responding. Retire atomically
                            // only when no new batch has been queued for this worker.
                            synchronized(jobs) {
                                if (jobs[jobKey] !== current) return@worker
                                if (jobKey !in candidates) { jobs.remove(jobKey); return@worker }
                            }
                        }
                    } finally {
                        synchronized(jobs) { if (jobs[jobKey] === current) { jobs.remove(jobKey); candidates.remove(jobKey) } }
                    }
                }
            }
        }
    }

    suspend fun review(id: String, current: SessionModel, batch: List<String> = emptyList(), projectId: String? = project(id),
                       valid: (suspend () -> Boolean)? = null) = mutex.withLock {
        if (project(id) != projectId || valid?.invoke() == false) return@withLock
        if (!ChatRecords.reviewEnabled(context)) return@withLock
        try {
            val scratch = if (batch.isEmpty()) ChatRecords.pendingDream(context, projectId) else emptyList()
            if (valid != null && batch.isEmpty() && scratch.size < 3) return@withLock
            val inputs = if (batch.isEmpty()) scratch.map { it.draft.text } else batch
            if (inputs.isEmpty()) { status.value = "暂无需要模型整理的临时记忆"; return@withLock }
            status.value = "正在整理…"
            val st = settings.current()
            val target = if ("memory" in st.functionPlans) requireNotNull(st.decodedPlans["memory"]?.targets()?.singleOrNull()) else null
            val model = if (target == null || target.first == FunctionPlan.FOLLOW) current else SessionModel(target.first, target.second)
            check(SessionModels.available(model, st))
            val route = engine.sessionRoute(model)
            val peer = engine.sdk(route)
            if (!ChatRecords.reviewEnabled(context)) return@withLock
            val result = withTimeoutOrNull(26000) {
                peer.request("android/memory/review", buildJsonObject {
                    put("provider", route.provider); put("model", route.model); put("dream", scratch.isNotEmpty())
                    putJsonArray("inputs") { inputs.forEach { add(it) } }
                })
            } ?: error("timeout")
            if (project(id) != projectId || valid?.invoke() == false || !ChatRecords.reviewEnabled(context)) {
                status.value = ""
                return@withLock
            }
            val items = result.jsonObject.getValue("items").jsonArray.map { it.jsonObject }
            val count = if (scratch.isEmpty()) ChatRecords.capture(context, id, items.mapNotNull { item ->
                val quote = item.getValue("quote").jsonPrimitive.content
                val source = inputs.getOrNull(item.getValue("index").jsonPrimitive.int) ?: return@mapNotNull null
                if (quote !in source) return@mapNotNull null
                val category = item.getValue("category").jsonPrimitive.content
                MemoryFact(quote, category, if (category == "偏好") MemoryLayer.Surface else MemoryLayer.Temporary)
            }, model = true, projectId = projectId) else ChatRecords.applyDream(context, id, scratch, items.associate {
                it.getValue("index").jsonPrimitive.int to it.getValue("quote").jsonPrimitive.content
            })
            status.value = "模型整理完成 · 更新 $count 条"
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { status.value = "模型整理失败，原记忆已保留。请检查记忆模型和网络。" }
    }
}
