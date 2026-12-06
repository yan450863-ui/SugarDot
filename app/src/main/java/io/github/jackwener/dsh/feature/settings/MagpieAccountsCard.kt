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
import io.github.jackwener.dsh.core.designsystem.SettingsCard
import io.github.jackwener.dsh.core.designsystem.SettingsRow
import io.github.jackwener.dsh.core.designsystem.copyText
import io.github.jackwener.dsh.core.magpie.MagpieGateway
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONObject
import javax.inject.Inject

internal data class MagpieAccount(val agent: String, val user: String, val plan: String, val active: Boolean, val lapsed: Boolean)
internal data class AccountSignIn(val id: String, val url: String, val code: String)
internal data class MagpieAccountsState(
    val accounts: List<MagpieAccount> = emptyList(),
    val busy: Boolean = false,
    val signIn: AccountSignIn? = null,
    val error: Int? = null,
    val result: Int? = null,
    val image: android.graphics.Bitmap? = null,
)

@HiltViewModel
internal class MagpieAccountsViewModel @Inject constructor(private val gateway: MagpieGateway) : ViewModel() {
    private val mutable = MutableStateFlow(MagpieAccountsState())
    val state = mutable.asStateFlow()
    private var pollJob: Job? = null
    private var operation: Job? = null

    fun refresh() {
        if (operation?.isActive == true) return
        operation = viewModelScope.launch {
            try {
                adopt(gateway.accounts())
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                mutable.value = mutable.value.copy(error = R.string.magpie_failed)
            }
        }
    }

    fun signIn(agent: String, site: String = "", user: String = "") {
        if (mutable.value.busy || mutable.value.signIn != null) return
        mutable.value = mutable.value.copy(busy = true, error = null, result = null)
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
        mutable.value = mutable.value.copy(busy = true, error = null, result = null)
        operation = viewModelScope.launch {
            try {
                val result = gateway.changeAccount(account.agent, account.user, action)
                if (result.has("error")) {
                    mutable.value = mutable.value.copy(error = R.string.magpie_failed)
                } else {
                    adopt(result)
                    gateway.settings()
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
        mutable.value = mutable.value.copy(busy = true, error = null, result = null, image = null)
        operation = viewModelScope.launch {
            try {
                val snapshot = gateway.settings()
                if (image) {
                    val bitmap = gateway.previewImage(
                        "A small blue sugar crystal mascot on a pale lavender background. No text.",
                        "${account.agent}/gpt-image-2",
                    )
                    mutable.value = mutable.value.copy(image = bitmap, result = R.string.chatgpt_image_ok)
                } else {
                    val entries = snapshot.optJSONArray("entries")
                    val model = (0 until (entries?.length() ?: 0)).mapNotNull { entries?.optJSONObject(it) }
                        .firstOrNull { it.optString("owner") == account.agent }?.optString("id")
                    if (model.isNullOrBlank() || gateway.checkSelectedModel(model) != null) {
                        mutable.value = mutable.value.copy(error = R.string.chatgpt_test_failed)
                    } else {
                        mutable.value = mutable.value.copy(result = R.string.chatgpt_chat_ok)
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                mutable.value = mutable.value.copy(error = R.string.chatgpt_test_failed)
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
                    mutable.value = mutable.value.copy(signIn = null)
                    try {
                        adopt(gateway.accounts())
                        gateway.settings()
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        mutable.value = mutable.value.copy(error = R.string.magpie_failed)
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
        mutable.value = mutable.value.copy(accounts = accounts, error = null)
    }
}

private fun openAIAccountUrl(raw: String): Boolean {
    val uri = Uri.parse(raw)
    return uri.scheme == "https" && uri.host == "auth.openai.com" && uri.userInfo == null
}

@Composable
internal fun MagpieAccountsCard(onChanged: () -> Unit, vm: MagpieAccountsViewModel = hiltViewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val uri = LocalUriHandler.current
    var methods by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<MagpieAccount?>(null) }
    var removing by remember { mutableStateOf<MagpieAccount?>(null) }
    LifecycleResumeEffect(vm) { vm.refresh(); onPauseOrDispose {} }
    LaunchedEffect(state.accounts) { onChanged() }
    fun openBrowser(url: String) {
        if (openAIAccountUrl(url)) runCatching { uri.openUri(url) }
    }
    val signIn = state.signIn
    LaunchedEffect(signIn?.id) { signIn?.let { openBrowser(it.url) } }
    val enabled = !state.busy && signIn == null
    SettingsCard {
        SettingsRow("ChatGPT", if (state.busy) stringResource(R.string.chatgpt_working) else null,
            divider = false, onClick = if (enabled) ({ methods = true }) else null,
            trailing = {
                IconBtn(R.drawable.dsw_plus_outline, { methods = true }, enabled = enabled,
                    contentDescription = stringResource(R.string.magpie_plugin_sign_in))
            })
        state.accounts.forEach { account ->
            val label = if (account.agent == "codex") "Codex" else "ChatGPT"
            SettingsRow(account.user,
                listOfNotNull(label, account.plan.takeIf(String::isNotBlank),
                    if (account.lapsed) stringResource(R.string.chatgpt_expired) else null).joinToString(" · "),
                onClick = if (enabled) ({ selected = account }) else null,
                trailing = { if (account.active) DIcon(R.drawable.dsw_check_outline, tint = Dsh.colors.labelSecondary) })
        }
        if (signIn != null) {
            SettingsRow(stringResource(R.string.magpie_plugin_sign_in_waiting), signIn.code.ifBlank { null },
                onClick = { openBrowser(signIn.url) }, trailing = {
                    if (signIn.code.isNotBlank()) IconBtn(R.drawable.dsw_copy_outline,
                        { copyText(context, signIn.code) }, contentDescription = stringResource(R.string.chatgpt_copy_code))
                })
            DButton(stringResource(R.string.magpie_plugin_sign_in_cancel), vm::cancel, variant = BtnVariant.Ghost)
        }
        state.error?.let { Text(stringResource(it), Modifier.padding(12.dp), style = DshType.xs13, color = Dsh.colors.error) }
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
                if (account.active && !account.lapsed) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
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
