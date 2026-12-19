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
                              private val settings: SettingsRepository, private val scope: CoroutineScope) {
    private val mutex = Mutex()
    private val jobs = mutableMapOf<String, Job>()
    private val candidates = mutableMapOf<String, MutableList<String>>()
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
        scope.launch {
            if (!valid()) return@launch
            val fact = localMemory(input)
            if (fact != null) try {
                ChatRecords.capture(context, id, listOf(fact))
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { status.value = "本机保存失败，请检查记忆容量。" }
            if (!ChatRecords.reviewEnabled(context)) return@launch
            val scratch = ChatRecords.pendingDream(context)
            val dream = scratch.size >= 3
            if (!dream && (fact != null || !Regex("我|以后|默认|项目|决定|计划|偏好|习惯|目标|进度|\\b(I|my)\\b", RegexOption.IGNORE_CASE).containsMatchIn(input))) return@launch
            synchronized(jobs) {
                if (fact == null) {
                    val queue = candidates.getOrPut(id) { mutableListOf() }
                    if (input !in queue) queue.add(input)
                    if (queue.size > 4) queue.removeAt(0)
                }
                if (jobs[id]?.isActive == true) return@synchronized
                jobs[id] = scope.launch worker@{
                    try {
                        delay(12000)
                        if (!valid() || !ChatRecords.reviewEnabled(context)) return@worker
                        val batch = synchronized(jobs) { candidates.remove(id).orEmpty().toList() }
                        if (batch.isNotEmpty()) review(id, model, batch)
                        if (valid() && ChatRecords.pendingDream(context).size >= 3) review(id, model, emptyList())
                    } finally {
                        val current = currentCoroutineContext()[Job]
                        synchronized(jobs) { if (jobs[id] === current) { jobs.remove(id); candidates.remove(id) } }
                    }
                }
            }
        }
    }

    suspend fun review(id: String, current: SessionModel, batch: List<String> = emptyList()) = mutex.withLock {
        if (!ChatRecords.reviewEnabled(context)) return@withLock
        status.value = "正在整理…"
        try {
            val scratch = if (batch.isEmpty()) ChatRecords.pendingDream(context) else emptyList()
            val inputs = if (batch.isEmpty()) scratch.map { it.draft.text } else batch
            if (inputs.isEmpty()) { status.value = "暂无需要模型整理的临时记忆"; return@withLock }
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
            val items = result.jsonObject.getValue("items").jsonArray.map { it.jsonObject }
            val count = if (scratch.isEmpty()) ChatRecords.capture(context, id, items.mapNotNull { item ->
                val quote = item.getValue("quote").jsonPrimitive.content
                if (inputs.none { quote in it }) return@mapNotNull null
                val category = item.getValue("category").jsonPrimitive.content
                MemoryFact(quote, category, if (category == "偏好") MemoryLayer.Surface else MemoryLayer.Temporary)
            }, model = true) else ChatRecords.applyDream(context, id, scratch, items.associate {
                it.getValue("index").jsonPrimitive.int to it.getValue("quote").jsonPrimitive.content
            })
            status.value = "模型整理完成 · 更新 $count 条"
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { status.value = "模型整理失败，原记忆已保留。请检查记忆模型和网络。" }
    }
}
