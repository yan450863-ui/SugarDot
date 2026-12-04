package io.github.jackwener.dsh.feature.settings

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.provider.Settings
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.jackwener.dsh.core.engine.EngineRuntimeEnv
import io.github.jackwener.dsh.core.data.BusySend
import io.github.jackwener.dsh.core.data.Effort
import io.github.jackwener.dsh.core.data.SecretStore
import io.github.jackwener.dsh.core.data.ThemeMode
import io.github.jackwener.dsh.core.data.WorkDetails
import io.github.jackwener.dsh.core.model.PermissionPreset
import io.github.jackwener.dsh.core.data.Settings as DshSettings
import io.github.jackwener.dsh.core.data.SettingsRepository
import io.github.jackwener.dsh.core.engine.EngineManager
import io.github.jackwener.dsh.core.engine.EngineState
import io.github.jackwener.dsh.core.model.ToolGroup
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.diagnostics.DiagnosticsInput
import io.github.jackwener.dsh.core.diagnostics.DiagnosticsReport
import io.github.jackwener.dsh.core.diagnostics.ProviderFacts
import io.github.jackwener.dsh.core.provider.HeaderRow
import io.github.jackwener.dsh.core.provider.ProviderConfig
import io.github.jackwener.dsh.core.provider.ProviderCredentialsRepository
import io.github.jackwener.dsh.core.provider.activeCredential
import io.github.jackwener.dsh.core.provider.isNativeDeepSeek
import io.github.jackwener.dsh.core.provider.nativeDeepSeekProvider
import io.github.jackwener.dsh.core.provider.readCredential
import io.github.jackwener.dsh.core.provider.readProviderKey
import io.github.jackwener.dsh.core.provider.appRequestHeaders
import io.github.jackwener.dsh.core.provider.appUserAgent
import io.github.jackwener.dsh.core.provider.headerRowsOf
import io.github.jackwener.dsh.core.provider.planHeaders
import io.github.jackwener.dsh.core.provider.resolveHeaderRows
import io.github.jackwener.dsh.core.provider.VerifyFailure
import io.github.jackwener.dsh.core.provider.VerifyOutcome
import io.github.jackwener.dsh.core.provider.API_CHAT
import io.github.jackwener.dsh.core.provider.probeModel
import io.github.jackwener.dsh.core.provider.verifyCandidates
import io.github.jackwener.dsh.core.platform.ShizukuShell
import io.github.jackwener.dsh.service.FloatingBallService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import javax.inject.Inject
import kotlinx.serialization.json.*

data class DoctorCheck(val title: String, val ok: Boolean?, val detail: String, val fix: Intent? = null)

@HiltViewModel
class SettingsViewModel @Inject constructor(
    @ApplicationContext val context: Context,
    private val repo: SettingsRepository,
    private val secrets: SecretStore,
    private val credentials: ProviderCredentialsRepository,
    private val engine: EngineManager,
    /** Engine restarts go through the store, so the runs they kill end as stopped (not spinning forever). */
    private val sessions: io.github.jackwener.dsh.core.session.SessionStore,
    val shizuku: ShizukuShell,
    private val localAdb: io.github.jackwener.dsh.core.platform.adb.LocalAdb,
    val account: io.github.jackwener.dsh.core.account.AccountRepository,
    private val sessionDao: io.github.jackwener.dsh.core.data.SessionDao,
    private val agentScreen: io.github.jackwener.dsh.core.capability.AgentScreen,
    val updater: io.github.jackwener.dsh.core.update.AppUpdater,
    val workspaces: io.github.jackwener.dsh.core.workspace.WorkspaceRepository,
    private val triggerHub: dagger.Lazy<io.github.jackwener.dsh.core.trigger.TriggerHub>,
    val multiApp: io.github.jackwener.dsh.core.ecosystem.MultiAppAccess,
    private val jianBrowser: io.github.jackwener.dsh.core.ecosystem.JianBrowserClient,
    private val jianDownload: io.github.jackwener.dsh.core.ecosystem.JianDownloadClient,
    private val magpie: io.github.jackwener.dsh.core.magpie.MagpieGateway,
) : ViewModel() {
    val settings: StateFlow<DshSettings> = repo.settings.stateIn(viewModelScope, SharingStarted.Eagerly, DshSettings())
    val engineState: StateFlow<EngineState> = engine.state
    internal val nativeDeepSeekAvailable = engine.nativeDeepSeekAvailable
    val doctor = MutableStateFlow<List<DoctorCheck>>(emptyList())
    val keyStatus = MutableStateFlow<String?>(null)
    val peerChecks = MutableStateFlow<Map<String, String>>(emptyMap())
    val checkingPeers = MutableStateFlow(false)
    fun checkPeers(): kotlinx.coroutines.Job = viewModelScope.launch {
        if (checkingPeers.value) return@launch
        checkingPeers.value = true
        val initialEnabled = multiApp.enabled.value
        try {
            val results = linkedMapOf<String, String>()
            for (app in multiApp.apps()) {
                results[app.packageName] = when {
                    !multiApp.enabled.value -> "已关闭 · 开启多应用联通后再检查"
                    app.version == null -> "未安装 · 请安装配套应用"
                    !app.trusted -> "签名不一致 · 请安装统一签名的版本"
                    app.packageName == context.packageName -> "已就绪 · 本机联通入口已开启"
                    else -> try {
                        val peerStatus = multiApp.peerStatus(app.packageName)
                        val peerEnabled = peerStatus?.getBoolean("enabled")
                        if (peerEnabled == false) {
                            results[app.packageName] = "已关闭 · 请在${app.name}的多应用联通中开启"
                            continue
                        }
                        if (app.name == "简应用") {
                            results[app.packageName] = jianDownload.availabilityProblem()
                                ?: when {
                                    peerStatus == null -> "连接失败 · 当前配套版本未提供开关状态，请更新简应用后检查"
                                    peerStatus.getString("code") != "OK" -> "连接失败 · 简应用授权状态暂时不可读，请打开简应用检查"
                                    !peerStatus.getBoolean("publicAttachmentAuthorized") -> "待授权 · 请在管理授权中开启公开附件下载"
                                    else -> "已就绪 · 公开附件下载" +
                                        (if (peerStatus.getBoolean("publicAttachmentConfirmationRequired", true)) "，每次动作确认" else "，完全访问") +
                                        "，到期 " + java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT, java.text.DateFormat.SHORT)
                                            .format(java.util.Date(peerStatus.getLong("publicAttachmentExpiresAt")))
                                }
                            continue
                        }
                        if (peerStatus == null) "连接失败 · 请更新简浏览器以检查多应用联通状态"
                        else if (jianBrowser.checkConnection()) "已就绪 · 后台新建标签接口可用"
                        else "连接失败 · 请检查简浏览器中的多应用联通开关和配套版本"
                    } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                    catch (_: Exception) { "连接失败 · 请检查对端联通开关、签名和配套版本" }
                }
            }
            peerChecks.value = results
        } finally {
            checkingPeers.value = false
            if (multiApp.enabled.value != initialEnabled) checkPeers()
        }
    }

    val authorizationMessage = MutableStateFlow<String?>(null)
    fun authorizeDownloads() = viewModelScope.launch {
        authorizationMessage.value = "等待简应用授权…"
        try {
            authorizationMessage.value = if (jianDownload.authorizeBackground()) "下载授权已完成，在有效期内复用。" else "授权未完成，请在简应用中允许下载能力。"
        } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (failure: Exception) { authorizationMessage.value = "授权失败，请检查多应用联通开关和简应用版本。" }
    }

    fun checkCurrentModel() {
        val choice = settings.value.choice
        if (choice.provider == null && account.signedIn && !hasKey) {
            if (modelCheck.value?.busy == true) return
            modelCheck.value = ModelCheck("", choice.model, busy = true)
            viewModelScope.launch {
                try {
                    val route = engine.sessionRoute(io.github.jackwener.dsh.core.session.SessionModels.default(settings.value))
                    val peer = engine.sdk(route)
                    val id = "connection-check-${java.util.UUID.randomUUID()}"
                    val reply = try {
                        kotlinx.coroutines.withTimeout(30_000L) {
                            peer.request("android/temporary/reply", buildJsonObject {
                                put("id", id); put("provider", route.provider); put("model", route.model)
                                put("instruction", ""); put("maxOutputTokens", 32)
                                putJsonArray("messages") { addJsonObject { put("role", "user"); put("text", "连接检查，请简短回复连接已就绪。") } }
                            }).jsonObject
                        }
                    } finally {
                        kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                            kotlinx.coroutines.withTimeoutOrNull(2_000L) {
                                runCatching { peer.request("android/temporary/cancel", buildJsonObject { put("id", id) }) }
                            }
                        }
                    }
                    val ok = !reply["text"]?.jsonPrimitive?.contentOrNull.isNullOrBlank()
                    modelCheck.value = ModelCheck("", choice.model, busy = false, ok = ok,
                        message = if (ok) "账号线路已完成生成检查。工具能力可在实际任务中核对。" else "账号线路未返回正文，请核对登录状态后重试。")
                } catch (timeout: kotlinx.coroutines.TimeoutCancellationException) {
                    modelCheck.value = ModelCheck("", choice.model, busy = false, message = "账号模型检查超时，请检查设备网络和登录状态后重试。")
                } catch (cancelled: kotlinx.coroutines.CancellationException) { modelCheck.value = null; throw cancelled }
                catch (failure: Exception) {
                    modelCheck.value = ModelCheck("", choice.model, busy = false,
                        message = io.github.jackwener.dsh.core.diagnostics.Redactor.redact(failure.message.orEmpty()).take(300) + "\n请核对账号登录状态、设备网络和本机引擎。")
                }
            }
            return
        }
        val provider = choice.provider ?: deepSeekProvider
        checkModel(provider, choice.model, select = false)
    }

    val hasKey get() = secrets.readProviderKey(deepSeekProvider) != null
    val hasKeyFlow = MutableStateFlow(secrets.read() != null)
    fun clearKey() = viewModelScope.launch {
        deepSeekProvider.activeCredential?.let { credentials.delete(deepSeekProvider, it.id) }
        hasKeyFlow.value = false
        sessions.restartEngine()
    }
    val maskedKey get() = secrets.readProviderKey(deepSeekProvider)?.let { it.take(5) + "…" + it.takeLast(4) }

    init {
        viewModelScope.launch { repo.settings.collect { state ->
            hasKeyFlow.value = secrets.readProviderKey(nativeDeepSeekProvider(state.deepSeekProvider, secrets.read() != null)) != null
        } }
    }

    fun setGroup(g: ToolGroup, on: Boolean) = viewModelScope.launch { repo.setGroupEnabled(g, on) }
    /** [provider] "" = DeepSeek. */
    fun setModel(provider: String, m: String) = viewModelScope.launch { repo.setModel(provider, m) }
    fun followLastModel() = viewModelScope.launch { repo.followLastModel() }

    // ── third-party providers ──
    // Saving changes the engine's patch layer / key environment: the engine picks it up on its next
    // idle restart (EngineManager.profileFingerprint), so nothing running is interrupted here.
    /**
     * Saves [p]; a non-blank [key] replaces the stored key (Keystore-encrypted, never in settings).
     * [headerRows] (the editor's 额外请求头) replace [p]'s headers: secret-looking values go to
     * SecretStore like the key (planHeaders); null keeps [p.headers] as they are.
     */
    suspend fun saveProvider(p: ProviderConfig, key: String?, headerRows: List<HeaderRow>? = null) {
        credentials.save(p, key, headerRows)
        if (p.isNativeDeepSeek) hasKeyFlow.value = secrets.readProviderKey(nativeDeepSeekProvider(repo.current().deepSeekProvider, secrets.read() != null)) != null
    }
    fun deleteProvider(p: ProviderConfig) = viewModelScope.launch {
        credentials.deleteProvider(p)
    }
    /** Headers of the app's own requests to a provider (listing, connection test): the editor's rows or [p]'s stored ones. */
    private fun requestHeaders(existing: ProviderConfig?, rows: List<HeaderRow>?, sessionHeader: String?): Map<String, String> =
        appRequestHeaders(resolveHeaderRows(rows ?: headerRowsOf(existing), existing) { secrets.read(it) }, sessionHeader, appUserAgent(io.github.jackwener.dsh.BuildConfig.VERSION_NAME))
    fun setProviderEnabled(p: ProviderConfig, on: Boolean) = viewModelScope.launch { credentials.enableProvider(p, on) }
    /** `GET {baseUrl}/models` with [key] (or the stored key of [existing]); also the connection test. */
    suspend fun fetchModels(baseUrl: String, key: String?, existing: ProviderConfig?, headerRows: List<HeaderRow>? = null, sessionHeader: String? = existing?.sessionHeader): Result<io.github.jackwener.dsh.core.provider.FetchedModels<io.github.jackwener.dsh.core.provider.RemoteModel>> = withContext(Dispatchers.IO) {
        val k = keyFor(existing, key)
        if (existing != null && key.isNullOrBlank() && existing.selectedCredentialId != null && existing.activeCredential == null) {
            return@withContext Result.failure(IllegalStateException("请先选择已启用的密钥"))
        }
        val headers = requestHeaders(existing, headerRows, sessionHeader)
        val result = io.github.jackwener.dsh.core.provider.fetchModelsResolving(baseUrl, k) { u, kk -> io.github.jackwener.dsh.core.provider.fetchModels(u, kk, headers) }
        val selected = existing?.activeCredential
        if (existing != null && selected != null && key.isNullOrBlank() &&
            baseUrl.trim().trimEnd('/') == existing.baseUrl.trim().trimEnd('/') &&
            (headerRows == null || headerRows == headerRowsOf(existing)) && sessionHeader == existing.sessionHeader) {
            result.getOrNull()?.let { credentials.recordModels(existing, selected.id, k, it.models) }
        }
        result
    }
    private fun keyFor(existing: ProviderConfig?, typed: String?): String? =
        typed?.trim()?.takeIf { it.isNotEmpty() } ?: existing?.let(secrets::readProviderKey)

    val deepSeekProvider: ProviderConfig get() = nativeDeepSeekProvider(settings.value.deepSeekProvider, secrets.read() != null)
    fun setDeepSeekAuth(auth: String) = viewModelScope.launch { repo.setDeepSeekAuth(auth) }
    fun maskCredential(provider: ProviderConfig, id: String): String? = secrets.readCredential(provider, id)?.let {
        if (it.length <= 8) "••••" else it.take(3) + "…" + it.takeLast(4)
    }
    suspend fun addCredential(provider: ProviderConfig, name: String, key: String): String = credentials.add(provider, name, key)
    suspend fun updateCredential(provider: ProviderConfig, id: String, name: String, key: String? = null) = credentials.update(provider, id, name, key)
    suspend fun deleteCredential(provider: ProviderConfig, id: String) = credentials.delete(provider, id)
    suspend fun setCredentialEnabled(provider: ProviderConfig, id: String, enabled: Boolean) = credentials.enable(provider, id, enabled)
    suspend fun selectCredential(provider: ProviderConfig, id: String) = credentials.select(provider, id)
    suspend fun refreshCredentialModels(provider: ProviderConfig, id: String): Result<List<io.github.jackwener.dsh.core.provider.RemoteModel>> = withContext(Dispatchers.IO) {
        val key = secrets.readCredential(provider, id) ?: return@withContext Result.failure(IllegalStateException("密钥已不存在"))
        val result = io.github.jackwener.dsh.core.provider.fetchModelsResolving(provider.baseUrl, key) { url, value ->
            io.github.jackwener.dsh.core.provider.fetchModels(url, value, requestHeaders(provider, null, provider.sessionHeader))
        }
        result.getOrNull()?.let { credentials.recordModels(provider, id, key, it.models) }
        result.map { it.models }
    }
    suspend fun testCredential(provider: ProviderConfig, id: String): VerifyOutcome = withContext(Dispatchers.IO) {
        val key = secrets.readCredential(provider, id) ?: return@withContext VerifyOutcome.Stopped(VerifyFailure.KeyInvalid("密钥已不存在"), emptyList())
        val selected = provider.credentials.firstOrNull { it.id == id }
        val candidates = selected?.models?.takeIf { it.isNotEmpty() } ?: provider.models
        val outcome = verifyCandidates(candidates, onTesting = {}) { model ->
            probeModel(provider.baseUrl, key, model, requestHeaders(provider, null, provider.sessionHeader), provider.api)
        }
        outcome.failed.forEach { (model, _) -> credentials.recordVerified(provider, id, key, model, false) }
        if (outcome is VerifyOutcome.Passed) credentials.recordVerified(provider, id, key, outcome.model, true)
        outcome
    }

    /** 测试: real chat requests with a tool on protocol [api], [candidates] in order (ModelVerify.kt). [onTesting] runs on an IO thread. */
    suspend fun verifyModels(baseUrl: String, key: String?, existing: ProviderConfig?, candidates: List<String>, onTesting: (String) -> Unit,
        headerRows: List<HeaderRow>? = null, sessionHeader: String? = existing?.sessionHeader, api: String = existing?.api ?: API_CHAT): VerifyOutcome =
        withContext(Dispatchers.IO) {
            val k = keyFor(existing, key)
            if (existing != null && key.isNullOrBlank() && existing.selectedCredentialId != null && existing.activeCredential == null) {
                return@withContext VerifyOutcome.Stopped(VerifyFailure.KeyInvalid("请先选择已启用的密钥"), emptyList())
            }
            // A fresh session id per probe: each test call stands alone (appRequestHeaders).
            verifyCandidates(candidates, onTesting = onTesting) { probeModel(baseUrl, k, it, requestHeaders(existing, headerRows, sessionHeader), api) }
        }

    /** Saves the editor's provider and, when [main] is set (a model that passed 测试), makes that model the main model. */
    suspend fun saveEdited(p: ProviderConfig, key: String?, main: String?, headerRows: List<HeaderRow>? = null) {
        saveProvider(p, key, headerRows)
        if (main != null) repo.setModel(if (p.isNativeDeepSeek) "" else p.id, main, selectFixed = false)
    }

    /** A single-model test from the provider list (重新测试) or the default-model picker; null when idle. */
    data class ModelCheck(val provider: String, val model: String, val busy: Boolean, val ok: Boolean = false, val message: String? = null)
    val modelCheck = MutableStateFlow<ModelCheck?>(null)

    /**
     * Tests [model] of [p] the way the editor's 测试 does and records the result. [select]: the user picked
     * it as the main model; a verified model switches at once, an untested one only after it
     * passes (or when the provider is unreachable right now: switched, flagged as untested).
     */
    fun checkModel(p: ProviderConfig, model: String, select: Boolean) = viewModelScope.launch {
        if (modelCheck.value?.busy == true) return@launch
        if (select && model in p.verified) { modelCheck.value = null; repo.setModel(p.id, model); return@launch }
        modelCheck.value = ModelCheck(p.id, model, busy = true)
        val credentialKey = keyFor(p, null)
        val f = if (p.selectedCredentialId != null && p.activeCredential == null) VerifyFailure.KeyInvalid("请先选择已启用的密钥")
            else try {
                withContext(Dispatchers.IO) {
                    if (p.preset == io.github.jackwener.dsh.core.magpie.MAGPIE_PRESET) magpie.checkSelectedModel(model)
                    else probeModel(p.baseUrl, credentialKey, model, requestHeaders(p, null, p.sessionHeader), p.api)
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) { modelCheck.value = null; throw cancelled }
            catch (failure: Exception) { VerifyFailure.Server(0, "模型检查未完成（${failure.javaClass.simpleName}）· " +
                io.github.jackwener.dsh.core.diagnostics.Redactor.redact(failure.message.orEmpty()).take(200)) }
        try {
            p.activeCredential?.let { credentials.recordVerified(p, it.id, credentialKey, model, f == null) }
                ?: if (p.isNativeDeepSeek) repo.updateDeepSeekProvider { current -> (current ?: p).copy(verified = if (f == null) (p.verified + model).distinct() else p.verified - model) }
                else repo.updateProvider(p.id) { cur -> cur.copy(verified = if (f == null) (cur.verified + model).distinct() else cur.verified - model) }
        } catch (cancelled: kotlinx.coroutines.CancellationException) { modelCheck.value = null; throw cancelled }
        catch (_: Exception) { /* The probe result is still shown if its verification flag could not be saved. */ }
        modelCheck.value = when {
            f == null -> {
                if (select) repo.setModel(p.id, model)
                ModelCheck(p.id, model, busy = false, ok = true, message = context.getString(R.string.prov_test_ok, model))
            }
            select && f is VerifyFailure.Network -> {
                repo.setModel(p.id, model)
                ModelCheck(p.id, model, busy = false, message = context.getString(R.string.model_pick_offline, model, describeFailure(context, f)))
            }
            select -> ModelCheck(p.id, model, busy = false, message = context.getString(R.string.model_pick_failed, model, describeFailure(context, f)))
            else -> ModelCheck(p.id, model, busy = false, message = io.github.jackwener.dsh.core.diagnostics.Redactor.redact(describeFailure(context, f)) + "\n" + when (f) {
                is VerifyFailure.KeyInvalid -> "请在模型服务中检查已选密钥、启用状态和权限。"
                is VerifyFailure.ModelNotAvailable, is VerifyFailure.ModelNotFound -> "请核对模型完整 ID，并确认上游账号已开通该模型。"
                is VerifyFailure.ToolsUnsupported, is VerifyFailure.NoToolCall -> "连接已有回复，但工具调用未通过，可切换支持工具的模型或核对 API 协议。"
                is VerifyFailure.Quota -> "请检查上游余额、配额或限流，恢复后再试。"
                is VerifyFailure.Network -> "请检查地址、端口、设备网络和代理，恢复后手动重试。"
                is VerifyFailure.Server -> "请检查 API 协议与基础地址是否匹配，并核对上游服务状态。"
            })
        }
    }

    fun setEffort(e: Effort) = viewModelScope.launch { repo.setEffort(e) }
    /** 推理强度 of a third-party model as the default for new conversations (#46/#53; [level] null = the model's default). */
    fun setReasoningChoice(provider: String, model: String, level: String?) = viewModelScope.launch { repo.setReasoningChoice(provider, model, level) }
    fun setTheme(t: ThemeMode) = viewModelScope.launch { repo.setTheme(t) }
    fun setWorkDetails(w: WorkDetails) = viewModelScope.launch { repo.setWorkDetails(w) }
    fun setBusySend(b: BusySend) = viewModelScope.launch { repo.setBusySend(b) }
    fun setDefaultPreset(p: PermissionPreset) = viewModelScope.launch { repo.setDefaultPreset(p) }
    fun setAllowExternalApps(on: Boolean) = viewModelScope.launch { repo.setAllowExternalApps(on) }
    fun setAutoUpdateCheck(on: Boolean) = viewModelScope.launch { repo.setAutoUpdateCheck(on) }
    fun setPatchUpdateReminder(on: Boolean) = viewModelScope.launch { repo.setPatchUpdateReminder(on) }
    fun setAutoTitle(on: Boolean) = viewModelScope.launch { repo.setAutoTitle(on) }
    fun setTitleModel(provider: String?, model: String?) = viewModelScope.launch { repo.setTitleModel(provider, model) }
    fun setTitleEffort(effort: String?) = viewModelScope.launch { repo.setTitleEffort(effort) }
    fun setCompactionModel(provider: String?, model: String?) = viewModelScope.launch { repo.setCompactionModel(provider, model) }
    fun setEngineKeepAlive(on: Boolean) = viewModelScope.launch { engine.setKeepAlive(on) }
    fun syncAutoStartRules() = viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) { triggerHub.get().sync() }
    fun setAgentScreen(on: Boolean) { viewModelScope.launch { repo.setAgentScreen(on) } }
    /** Only the degraded (untrusted) agent screen works on this phone (#60); the setting says what that means. */
    val agentScreenDegraded: Boolean get() = agentScreen.degradedReason != null
    fun restartEngine() = viewModelScope.launch { sessions.restartEngine() }
    val engineLog: String? get() = io.github.jackwener.dsh.core.engine.EngineDiagnostics.logTail(context, 4000)
    val lastEngineExit: String? get() = ReliabilityDoctor.lastExitText(context)
    /** Bumped on resume so permission rows re-check their status. */
    val permissionTick = MutableStateFlow(0)
    fun setBall(on: Boolean) = viewModelScope.launch { repo.setFloatingBall(on); FloatingBallService.setEnabled(context, on) }
    fun setBallStatus(on: Boolean) = viewModelScope.launch { repo.setBallStatus(on) }
    suspend fun setLimits(daily: Long, session: Long) { repo.setLimits(daily, session) }
    fun setEngineNodeOptions(raw: String) = viewModelScope.launch { repo.setEngineNodeOptions(EngineRuntimeEnv.parseExtraNodeOptions(raw).joinToString(" ")) }
    /** The bundled engine's version (`engine-version.txt`, e.g. `0.2.1-rc.5-a3222e7ad23`), shown in 关于 (#79). */
    val engineVersion: String? by lazy { runCatching { context.assets.open("engine-version.txt").bufferedReader().use { it.readText().trim() } }.getOrNull() }
    fun setEngineJitless(on: Boolean) = viewModelScope.launch { repo.setEngineJitless(on) }
    fun toggleNotificationApp(pkg: String) = viewModelScope.launch {
        val cur = settings.value.notificationBlocked
        repo.setNotificationBlocked(if (pkg in cur) cur - pkg else cur + pkg)
    }

    // ── 复制诊断信息 ──
    /** The report shown in the diagnostics sheet; null = closed. Built on request, never sent anywhere by the app. */
    val diagnostics = MutableStateFlow<String?>(null)
    fun openDiagnostics() = viewModelScope.launch { diagnostics.value = buildDiagnostics() }
    fun closeDiagnostics() { diagnostics.value = null }

    /** Collects the facts for [DiagnosticsReport]: versions, device, access states, routes (hosts only), recent run ends, engine errors. */
    suspend fun buildDiagnostics(): String {
        val st = settings.value
        val shell = shizuku.access.refresh()
        val screenWhy = runCatching { agentScreen.unavailableReason() }.getOrElse { it.message }
        return withContext(Dispatchers.IO) {
            fun granted(id: String) = runCatching { PermissionCatalog.byId(id)?.check?.invoke(context) == true }.getOrDefault(false)
            val choice = st.choice
            val roles = mutableListOf<Pair<String, String>>()
            roles += "main model" to (choice.provider?.let { p -> "${p.id} / ${choice.model}" + if (choice.model in p.verified) " (passed test)" else " (not tested)" }
                ?.let { it + ", effort ${st.reasoningEffort ?: "default"}" }
                ?: "DeepSeek / ${choice.model}, effort ${st.effort.id}")
            if (st.provider.isNotEmpty() && choice.isDeepSeek) roles += "saved selection" to "${st.provider} / ${st.model} (unavailable, DeepSeek used instead)"
            val runs = runCatching { sessionDao.recentRunEnds(DiagnosticsReport.RUNS) }.getOrDefault(emptyList())
                .mapNotNull { DiagnosticsReport.outcomeOf(it.type, it.time, it.json) }
            DiagnosticsReport.build(DiagnosticsInput(
                appVersion = io.github.jackwener.dsh.BuildConfig.VERSION_NAME,
                versionCode = io.github.jackwener.dsh.BuildConfig.VERSION_CODE.toLong(),
                buildType = io.github.jackwener.dsh.BuildConfig.BUILD_TYPE,
                engineVersion = engineVersion,
                device = "${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}",
                androidRelease = android.os.Build.VERSION.RELEASE,
                sdk = android.os.Build.VERSION.SDK_INT,
                abis = android.os.Build.SUPPORTED_ABIS.toList(),
                shizuku = shizuku.access.describe(shell) + "\nlocal ADB (wireless debugging): " + localAdb.describe(),
                accessibility = granted("accessibility"),
                overlay = granted("overlay"),
                batteryExempt = granted("battery"),
                notifications = granted("notifications"),
                agentScreenUnavailable = screenWhy,
                agentScreenSetting = st.agentScreen,
                agentScreenError = agentScreen.lastCreateError,
                agentScreenDegraded = agentScreen.degradedReason,
                deepseekCredential = when { hasKey -> "api key"; account.signedIn -> "account"; else -> "none" },
                roles = roles,
                providers = st.providers.map { ProviderFacts(it.id, it.preset, it.enabled, it.baseUrl, it.models, it.verified, it.interfaceType) },
                runs = runs,
                engineState = when (val e = engine.state.value) { is EngineState.Failed -> "failed: " + e.message; else -> e.javaClass.simpleName.lowercase() },
                engineErrors = DiagnosticsReport.errorLines(io.github.jackwener.dsh.core.engine.EngineDiagnostics.logTail(context, 20_000)),
                lastEngineExit = io.github.jackwener.dsh.core.engine.EngineDiagnostics.exitRecords(context).firstOrNull()?.summary,
                generatedAt = System.currentTimeMillis(),
            ))
        }
    }

    /** Validates against DeepSeek's /models before saving. Returns null on success, else the error. */
    suspend fun saveKey(key: String): String? {
        keyStatus.value = "checking"
        val err = validateKey(key.trim())
        keyStatus.value = err
        if (err == null) { credentials.save(deepSeekProvider, key.trim(), null); hasKeyFlow.value = true; sessions.restartEngine() }
        return err
    }

    /** (label, package) of user apps for the notification whitelist; null while loading. */
    val installedApps = MutableStateFlow<List<Pair<String, String>>?>(null)
    fun loadInstalledApps() = viewModelScope.launch {
        if (installedApps.value != null) return@launch
        installedApps.value = withContext(Dispatchers.IO) {
            context.packageManager.getInstalledApplications(0)
                .filter { (it.flags and ApplicationInfo.FLAG_SYSTEM) == 0 || it.packageName.contains("messaging") || it.packageName.contains("mms") }
                .map { context.packageManager.getApplicationLabel(it).toString() to it.packageName }
                .sortedBy { it.first.lowercase() }
        }
    }

    fun runDoctor() = viewModelScope.launch {
        val zh = context.resources.configuration.locales[0].language == "zh"
        val checks = mutableListOf<DoctorCheck>()
        PermissionCatalog.forGroups(settings.value.enabledGroups).filter { it.available(context) }.forEach {
            checks += DoctorCheck(it.title(zh), it.check(context), it.why(zh), it.intent(context))
        }
        val shell = shizuku.access.refresh()
        checks += DoctorCheck("Shizuku", if (shell == io.github.jackwener.dsh.core.platform.ShellState.NotInstalled) null else shell.ready,
            listOfNotNull(shellStateLabel(context, shell), shellStateHint(context, shell)).joinToString(" · "), shellFixIntent(shizuku.access, shell))
        val adb = localAdb.state.value
        if (adb.pairedOn) checks += DoctorCheck(context.getString(R.string.adb_card_title), adb.ready, localAdbStateLabel(context, adb), null)
        agentScreen.lastCreateError?.let { checks += DoctorCheck(context.getString(R.string.agent_screen_doctor), false, context.getString(R.string.agent_screen_create_failed, it)) }
            ?: agentScreen.degradedReason?.let { checks += DoctorCheck(context.getString(R.string.agent_screen_doctor), true, context.getString(R.string.agent_screen_degraded)) }
        val signedIn = account.signedIn
        val third = settings.value.choice.provider
        checks += DoctorCheck(if (zh) "模型凭据" else "Model credential", hasKey || signedIn || third != null, when {
            third != null -> third.name + " / " + settings.value.choice.model
            hasKey -> "API Key " + (maskedKey ?: "")
            signedIn -> if (zh) "DeepSeek 账号" else "DeepSeek account"
            else -> if (zh) "未登录，也未设置 API Key" else "Not signed in, no API key"
        })
        val engineDetail = when (val s = engine.state.value) {
            EngineState.Ready -> (if (zh) "运行中，启动用时 " else "Running, started in ") + "${engine.startupMillis} ms"
            is EngineState.Failed -> s.message
            else -> if (zh) "空闲（按需启动）" else "Idle (starts on demand)"
        }
        checks += DoctorCheck(if (zh) "Agent 引擎" else "Agent engine", engine.state.value !is EngineState.Failed, engineDetail)
        checks += DoctorCheck(if (zh) "存储空间" else "Storage", (context.filesDir.usableSpace > 500_000_000L),
            "${context.filesDir.usableSpace / 1_000_000} MB free")
        checks += withContext(Dispatchers.IO) { ReliabilityDoctor.checks(context, zh) }
        doctor.value = checks
    }

    private suspend fun validateKey(key: String): String? = withContext(Dispatchers.IO) {
        if (key.length < 20) return@withContext "too short"
        runCatching {
            val c = URL("https://api.deepseek.com/models").openConnection() as HttpURLConnection
            c.setRequestProperty("Authorization", "Bearer $key"); c.connectTimeout = 10_000; c.readTimeout = 10_000
            val code = c.responseCode
            c.disconnect()
            if (code == 200) null else "HTTP $code"
        }.getOrElse { it.message ?: "network error" }
    }

    /** DSH holds the assistant role (默认数字助理). */
    fun isDefaultAssistant(): Boolean = runCatching {
        context.getSystemService(android.app.role.RoleManager::class.java).isRoleHeld(android.app.role.RoleManager.ROLE_ASSISTANT)
    }.getOrDefault(false)

    /** Open the system default-apps page, or the main Settings app if unavailable. */
    fun openAssistantSettings(from: Context) {
        listOf(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS, Settings.ACTION_SETTINGS).firstOrNull { action ->
            runCatching { from.startActivity(Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess
        }
    }
}
