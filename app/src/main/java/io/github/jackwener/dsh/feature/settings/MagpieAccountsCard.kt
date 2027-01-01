package io.github.jackwener.dsh.feature.settings

import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.BtnVariant
import io.github.jackwener.dsh.core.designsystem.DButton
import io.github.jackwener.dsh.core.designsystem.DDialog
import io.github.jackwener.dsh.core.designsystem.DIcon
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.IconBtn
import io.github.jackwener.dsh.core.designsystem.SettingsRow
import io.github.jackwener.dsh.core.designsystem.copyText
import io.github.jackwener.dsh.core.designsystem.rememberFeedback
import io.github.jackwener.dsh.core.diagnostics.Redactor
import io.github.jackwener.dsh.core.magpie.MagpieGateway
import io.github.jackwener.dsh.core.magpie.MagpieHttpException
import io.github.jackwener.dsh.core.provider.VerifyErrors
import io.github.jackwener.dsh.core.provider.VerifyFailure
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONObject
import javax.inject.Inject

internal const val CHATGPT_ACCOUNTS_ROUTE = "chatgpt-accounts"

internal data class MagpieAccount(val agent: String, val user: String, val plan: String, val active: Boolean, val lapsed: Boolean)
internal data class AccountSignIn(val id: String, val url: String, val code: String)
internal data class MagpieAccountsState(
    val accounts: List<MagpieAccount> = emptyList(),
    val busy: Boolean = false,
    val signIn: AccountSignIn? = null,
    val error: Int? = null,
    val failure: VerifyFailure? = null,
    val errorAgent: String? = null,
    val result: Int? = null,
    val image: android.graphics.Bitmap? = null,
    val catalogVersion: Int = 0,
)

@HiltViewModel
internal class MagpieAccountsViewModel @Inject constructor(private val gateway: MagpieGateway) : ViewModel() {
    private val mutable = MutableStateFlow(MagpieAccountsState())
    val state = mutable.asStateFlow()
    private var pollJob: Job? = null
    private var operation: Job? = null

    fun refresh() {
        if (operation?.isActive == true || mutable.value.busy || mutable.value.signIn != null) return
        mutable.value = mutable.value.copy(busy = true)
        operation = viewModelScope.launch {
            try {
                adopt(gateway.accounts())
                gateway.settings()
                catalogChanged()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                mutable.value = mutable.value.copy(error = R.string.magpie_failed)
            } finally {
                mutable.value = mutable.value.copy(busy = false)
            }
        }
    }

    fun signIn(agent: String, site: String = "", user: String = "") {
        if (mutable.value.busy || mutable.value.signIn != null) return
        mutable.value = mutable.value.copy(busy = true, error = null, failure = null, errorAgent = null, result = null)
        operation = viewModelScope.launch {
            try {
                val start = gateway.startAccountSignIn(agent, site, user)
                val id = start.optString("id")
                val url = start.optString("url")
                if (start.optString("state") != "waiting" || id.isBlank() || !openAIAccountUrl(url)) {
                    mutable.value = mutable.value.copy(error = R.string.magpie_plugin_sign_in_start_failed)
                    if (id.isNotBlank()) runCatching { gateway.cancelAccountSignIn(id) }
                    return@launch
                }
                mutable.value = mutable.value.copy(signIn = AccountSignIn(id, url, start.optString("code")))
                pollJob = viewModelScope.launch { poll(id) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                mutable.value = mutable.value.copy(error = R.string.magpie_plugin_sign_in_start_failed)
            } finally {
                mutable.value = mutable.value.copy(busy = false)
            }
        }
    }

    fun cancel() {
        val signIn = mutable.value.signIn ?: return
        pollJob?.cancel()
        mutable.value = mutable.value.copy(signIn = null)
        operation = viewModelScope.launch { runCatching { gateway.cancelAccountSignIn(signIn.id) } }
    }

    fun change(account: MagpieAccount, action: String) {
        if (mutable.value.busy || mutable.value.signIn != null) return
        mutable.value = mutable.value.copy(busy = true, error = null, failure = null, errorAgent = null, result = null)
        operation = viewModelScope.launch {
            try {
                val result = gateway.changeAccount(account.agent, account.user, action)
                if (result.has("error")) {
                    mutable.value = mutable.value.copy(error = R.string.magpie_failed)
                } else {
                    adopt(result)
                    if (action == "use") syncModels(account.agent) else {
                        gateway.settings()
                        catalogChanged()
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                mutable.value = mutable.value.copy(error = R.string.magpie_failed)
            } finally {
                mutable.value = mutable.value.copy(busy = false)
            }
        }
    }

    fun test(account: MagpieAccount, image: Boolean) {
        if (mutable.value.busy || mutable.value.signIn != null) return
        mutable.value = mutable.value.copy(busy = true, error = null, failure = null, errorAgent = account.agent, result = null, image = null)
        operation = viewModelScope.launch {
            try {
                if (image) {
                    val bitmap = gateway.previewImage(
                        "A small blue sugar crystal mascot on a pale lavender background. No text.",
                        "${account.agent}/gpt-image-2",
                    )
                    mutable.value = mutable.value.copy(image = bitmap, result = R.string.chatgpt_image_ok)
                } else {
                    val snapshot = syncModels(account.agent) ?: return@launch
                    val entries = snapshot.optJSONArray("entries")
                    val model = (0 until (entries?.length() ?: 0)).mapNotNull { entries?.optJSONObject(it) }
                        .firstOrNull { it.optString("owner") == account.agent }?.optString("id")
                    if (model.isNullOrBlank()) {
                        mutable.value = mutable.value.copy(error = R.string.chatgpt_models_empty)
                    } else {
                        val failure = gateway.checkSelectedModel(model)
                        mutable.value = mutable.value.copy(failure = failure,
                            result = if (failure == null) R.string.chatgpt_chat_ok else null)
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                mutable.value = mutable.value.copy(failure = if (failure is MagpieHttpException)
                    VerifyErrors.classify(failure.status, failure.message.orEmpty()) else VerifyErrors.ofThrowable(failure))
            } finally {
                mutable.value = mutable.value.copy(busy = false)
            }
        }
    }

    private suspend fun poll(id: String) {
        var failures = 0
        repeat(600) {
            delay(1_500)
            val status = try {
                gateway.accountSignInStatus(id).also { failures = 0 }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (++failures < 5) return@repeat
                mutable.value = mutable.value.copy(signIn = null, error = R.string.magpie_plugin_sign_in_failed)
                runCatching { gateway.cancelAccountSignIn(id) }
                return
            }
            when (status.optString("state")) {
                "done" -> {
                    mutable.value = mutable.value.copy(signIn = null, busy = true)
                    try {
                        adopt(gateway.accounts())
                        syncModels(status.getString("agent"))
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        mutable.value = mutable.value.copy(error = R.string.magpie_failed)
                    } finally {
                        mutable.value = mutable.value.copy(busy = false)
                    }
                    return
                }
                "failed", "canceled" -> {
                    mutable.value = mutable.value.copy(signIn = null, error = R.string.magpie_plugin_sign_in_failed)
                    return
                }
            }
        }
        mutable.value = mutable.value.copy(signIn = null, error = R.string.magpie_plugin_sign_in_timeout)
        runCatching { gateway.cancelAccountSignIn(id) }
    }

    private fun adopt(result: JSONObject) {
        val rows = result.getJSONArray("accounts")
        val accounts = (0 until rows.length()).map { rows.getJSONObject(it) }.map {
            MagpieAccount(it.getString("agent"), it.getString("user"), it.optString("plan"),
                it.optBoolean("active"), it.optString("lapsed").isNotBlank())
        }
        mutable.value = mutable.value.copy(accounts = accounts, error = null, failure = null, errorAgent = null)
    }

    private fun catalogChanged() {
        mutable.value = mutable.value.copy(catalogVersion = mutable.value.catalogVersion + 1)
    }

    private suspend fun syncModels(agent: String): JSONObject? {
        val snapshot = try {
            gateway.refreshAccountModels(agent)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            mutable.value = mutable.value.copy(error = R.string.chatgpt_models_failed, errorAgent = agent)
            return null
        }
        catalogChanged()
        val error = accountModelsError(snapshot, agent)
        if (error != null) mutable.value = mutable.value.copy(error = error, errorAgent = agent)
        return snapshot.takeIf { error == null }
    }
}

internal fun accountModelsError(snapshot: JSONObject, agent: String): Int? = when (
    snapshot.optJSONObject("accountModelErrors")?.optString(agent).orEmpty()
) {
    "" -> null
    "auth" -> R.string.chatgpt_models_auth
    "denied" -> R.string.chatgpt_models_denied
    "quota" -> R.string.chatgpt_models_quota
    "network", "timeout" -> R.string.chatgpt_models_network
    "empty" -> R.string.chatgpt_models_empty
    else -> R.string.chatgpt_models_failed
}

private fun openAIAccountUrl(raw: String): Boolean {
    val uri = Uri.parse(raw)
    return uri.scheme == "https" && uri.host == "auth.openai.com" && uri.userInfo == null
}

private class ChatService(snapshot: org.json.JSONObject?) {
    private val providers = snapshot?.rows("providers").orEmpty().filter { it.optBoolean("account") }
    val ids = providers.map { it.getString("id") }
    val enabled = providers.any { !it.optBoolean("off") }
    private val listed = snapshot?.rows("entries").orEmpty().filter { it.optString("owner") in ids }
    private fun models(field: String) = providers.flatMap { item ->
        item.strings(field).ifEmpty {
            if (item.has(field) && !item.isNull(field)) emptyList()
            else listed.filter { it.optString("owner") == item.optString("id") }.map { it.optString("model") }
        }
    }.distinct()
    val active = models("enabledModels")
    val all = (models("models") + active).distinct()
}

@Composable
internal fun ChatGptAccountsScreen(onBack: () -> Unit, services: MagpieSettingsViewModel = hiltViewModel(),
                                   vm: MagpieAccountsViewModel = hiltViewModel()) {
    val gateway by services.state.collectAsStateWithLifecycle()
    val state by vm.state.collectAsStateWithLifecycle()
    val chat = remember(gateway.snapshot) { ChatService(gateway.snapshot) }
    var signIn by remember { mutableStateOf(false) }
    SettingsPage(stringResource(R.string.ms_detail), onBack, serviceStyle = true) {
        ServiceIdentity("ChatGPT", "builtin:openai", chat.enabled, !gateway.working && !state.busy,
            signedIn = state.accounts.any { it.active && !it.lapsed }) {
            if (chat.ids.isEmpty()) signIn = true else services.setProvidersEnabled(chat.ids, it)
        }
        ServiceSection(stringResource(R.string.chatgpt_manage_accounts))
        MagpieAccountsCard(onChanged = services::refresh, requestSignIn = signIn, onSignInPrompt = { signIn = false }, vm = vm)
        if (chat.all.isNotEmpty()) {
            ServiceSection(stringResource(R.string.ms_manage), stringResource(R.string.svc_summary, chat.all.size, chat.active.size))
            ServiceCard {
                chat.all.forEach { model ->
                    SettingsRow(model, trailing = { if (model in chat.active) DIcon(R.drawable.dsw_check_outline, tint = serviceGreen) })
                }
            }
        }
    }
}

@Composable
internal fun MagpieAccountsCard(onChanged: () -> Unit, onDeepSeek: (() -> Unit)? = null,
                                filter: String = "", deepSeekSignedIn: Boolean = false, onAccounts: (() -> Unit)? = null,
                                deepSeek: io.github.jackwener.dsh.core.provider.ProviderConfig? = null, toggleDeepSeek: (Boolean) -> Unit = {},
                                snapshot: org.json.JSONObject? = null, working: Boolean = false, toggleChat: (List<String>, Boolean) -> Unit = { _, _ -> },
                                requestSignIn: Boolean = false, onSignInPrompt: () -> Unit = {}, vm: MagpieAccountsViewModel = hiltViewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val uri = LocalUriHandler.current
    val feedback = rememberFeedback()
    var methods by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<MagpieAccount?>(null) }
    var removing by remember { mutableStateOf<MagpieAccount?>(null) }
    LifecycleResumeEffect(vm) { vm.refresh(); onPauseOrDispose {} }
    LaunchedEffect(state.accounts, state.catalogVersion) { onChanged() }
    fun openBrowser(url: String) {
        if (openAIAccountUrl(url)) runCatching { uri.openUri(url) }
    }
    val signIn = state.signIn
    LaunchedEffect(signIn?.id) { signIn?.let { openBrowser(it.url) } }
    val enabled = !state.busy && signIn == null
    LaunchedEffect(requestSignIn) {
        if (requestSignIn) {
            if (enabled) methods = true
            onSignInPrompt()
        }
    }
    ServiceCard {
        val showChat = "ChatGPT".contains(filter, true)
        if (showChat && onAccounts == null) {
            SettingsRow(stringResource(R.string.chatgpt_add_account),
                if (state.busy) stringResource(R.string.chatgpt_working) else null,
                divider = false, leading = { DIcon(R.drawable.dsw_plus_outline, tint = serviceBlue) },
                onClick = if (enabled) ({ methods = true }) else null)
        } else if (showChat) {
            val chat = remember(snapshot) { ChatService(snapshot) }
            val signedIn = state.accounts.any { it.active && !it.lapsed }
            ServiceEntry("ChatGPT", "builtin:openai", stringResource(R.string.svc_summary, chat.all.size, chat.active.size),
                false, onAccounts?.takeIf { enabled && !working }, signedIn = signedIn, enabled = chat.enabled) {
                if (chat.ids.isEmpty()) methods = true else toggleChat(chat.ids, it)
            }
        }
        if (onAccounts == null) state.accounts.forEach { account ->
            val label = if (account.agent == "codex") "Codex" else "ChatGPT"
            SettingsRow(account.user,
                listOfNotNull(label, account.plan.takeIf(String::isNotBlank),
                    if (account.lapsed) stringResource(R.string.chatgpt_expired) else null).joinToString(" · "),
                onClick = if (enabled) ({ selected = account }) else null,
                trailing = { if (account.active) DIcon(R.drawable.dsw_check_outline, tint = Dsh.colors.labelSecondary) })
        }
        if (deepSeek != null && onDeepSeek != null && "DeepSeek".contains(filter, true)) {
            val count = io.github.jackwener.dsh.core.provider.DEEPSEEK_MODELS.size
            ServiceEntry("DeepSeek", "builtin:deepseek-color", stringResource(R.string.svc_summary, count, count),
                showChat, onDeepSeek, signedIn = deepSeekSignedIn, enabled = deepSeek.enabled, change = toggleDeepSeek)
        }
        if (signIn != null) {
            SettingsRow(stringResource(R.string.magpie_plugin_sign_in_waiting), signIn.code.ifBlank { null },
                onClick = { openBrowser(signIn.url) }, trailing = {
                    if (signIn.code.isNotBlank()) IconBtn(R.drawable.dsw_copy_outline,
                        {
                            try {
                                copyText(context, signIn.code)
                            } catch (_: RuntimeException) {
                                feedback.show(context.getString(R.string.turn_copy_failed), error = true)
                            }
                        }, contentDescription = stringResource(R.string.chatgpt_copy_code))
                })
            DButton(stringResource(R.string.magpie_plugin_sign_in_cancel), vm::cancel, variant = BtnVariant.Ghost)
        }
        val error = state.error?.let { stringResource(it) } ?: state.failure?.let {
            if (it is VerifyFailure.KeyInvalid) stringResource(R.string.chatgpt_auth_failed) else describeFailure(context, it)
        }
        error?.let {
            val agent = state.errorAgent?.let { if (it == "codex") "Codex" else "ChatGPT" }
            Text(listOfNotNull(agent, Redactor.redact(it).take(500)).joinToString(" · "),
                Modifier.padding(12.dp), style = DshType.xs13, color = Dsh.colors.error)
        }
        state.result?.let { Text(stringResource(it), Modifier.padding(12.dp), style = DshType.xs13, color = Dsh.colors.labelSecondary) }
        state.image?.let { Image(it.asImageBitmap(), stringResource(R.string.chatgpt_image_ok),
            Modifier.fillMaxWidth().heightIn(max = 320.dp).padding(12.dp)) }
    }
    if (methods) DDialog({ methods = false }, stringResource(R.string.magpie_plugin_sign_in_choose), buttons = {}) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            DButton("ChatGPT", { methods = false; vm.signIn("chatgpt-api") })
            DButton(stringResource(R.string.chatgpt_codex_device), { methods = false; vm.signIn("codex", "device") }, variant = BtnVariant.Outline)
            DButton(stringResource(R.string.chatgpt_codex_browser), { methods = false; vm.signIn("codex") }, variant = BtnVariant.Ghost)
        }
    }
    selected?.let { account ->
        DDialog({ selected = null }, account.user, buttons = {}) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!account.active) DButton(stringResource(R.string.chatgpt_use), {
                    selected = null; vm.change(account, "use")
                })
                if (account.active && !account.lapsed) {
                    DButton(stringResource(R.string.chatgpt_test_chat), { selected = null; vm.test(account, false) })
                    if (account.agent == "codex") DButton(stringResource(R.string.chatgpt_test_image), {
                        selected = null; vm.test(account, true)
                    }, variant = BtnVariant.Outline)
                }
                DButton(stringResource(R.string.magpie_plugin_sign_in), {
                    selected = null; vm.signIn(account.agent, user = account.user)
                }, variant = BtnVariant.Ghost)
                DButton(stringResource(R.string.chatgpt_remove), { selected = null; removing = account }, variant = BtnVariant.Danger)
            }
        }
    }
    removing?.let { account ->
        DDialog({ removing = null }, stringResource(R.string.chatgpt_remove), buttons = {
            DButton(stringResource(R.string.chatgpt_remove), { removing = null; vm.change(account, "remove") }, variant = BtnVariant.Danger)
        }) { Text(account.user, style = DshType.s14) }
    }
}
