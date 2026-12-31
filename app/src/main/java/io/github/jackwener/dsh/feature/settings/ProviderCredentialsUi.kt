package io.github.jackwener.dsh.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.BtnSize
import io.github.jackwener.dsh.core.designsystem.BtnVariant
import io.github.jackwener.dsh.core.designsystem.DButton
import io.github.jackwener.dsh.core.designsystem.DDialog
import io.github.jackwener.dsh.core.designsystem.DMenu
import io.github.jackwener.dsh.core.designsystem.FeedbackState
import io.github.jackwener.dsh.core.designsystem.IconBtn
import io.github.jackwener.dsh.core.designsystem.MenuItem
import io.github.jackwener.dsh.core.designsystem.rememberFeedback
import io.github.jackwener.dsh.core.diagnostics.Redactor
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.HDivider
import io.github.jackwener.dsh.core.designsystem.SettingsCard
import io.github.jackwener.dsh.core.designsystem.SettingsGroupTitle
import io.github.jackwener.dsh.core.designsystem.Spinner
import io.github.jackwener.dsh.core.provider.ProviderConfig
import io.github.jackwener.dsh.core.provider.ProviderCredential
import io.github.jackwener.dsh.core.provider.VerifyOutcome
import io.github.jackwener.dsh.core.provider.activeCredential
import io.github.jackwener.dsh.core.provider.credentialEntries
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
fun ProviderCredentialsCard(
    vm: SettingsViewModel,
    provider: ProviderConfig,
    onChanged: () -> Unit = {},
    enabled: Boolean = true,
    showTitle: Boolean = true,
    onBusyChange: (Boolean) -> Unit = {},
) {
    val colors = Dsh.colors
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val feedback = rememberFeedback()
    val entries = provider.credentialEntries
    var busy by remember(provider.id) { mutableStateOf<String?>(null) }
    var error by remember(provider.id) { mutableStateOf<String?>(null) }
    val messages = remember(provider.id) { mutableStateMapOf<String, Pair<Boolean, String>>() }
    var adding by remember(provider.id) { mutableStateOf(false) }
    var editing by remember(provider.id) { mutableStateOf<ProviderCredential?>(null) }
    var deleting by remember(provider.id) { mutableStateOf<ProviderCredential?>(null) }
    val canEdit = enabled && busy == null
    var menu by remember(provider.id) { mutableStateOf<String?>(null) }

    fun perform(id: String, failureHost: FeedbackState? = null, action: suspend () -> Unit) {
        if (!enabled || busy != null) return
        busy = id
        onBusyChange(true)
        error = null
        scope.launch {
            try {
                action()
                onChanged()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                val detail = Redactor.redact(failure.message.orEmpty()).ifBlank { context.getString(R.string.provider_keys_failed) }
                if (adding || editing != null || deleting != null) error = detail
                else messages[id] = false to detail
                failureHost?.show(context.getString(R.string.provider_keys_failed), error = true)
            } finally {
                busy = null
                onBusyChange(false)
            }
        }
    }

    var testing by remember(provider.id) { mutableStateOf<ProviderCredential?>(null) }
    if (showTitle) SettingsGroupTitle(stringResource(R.string.provider_keys_title))
    SettingsCard {
        entries.forEachIndexed { index, credential ->
            if (index > 0) HDivider()
            val active = provider.activeCredential?.id == credential.id
            val label = credential.name.ifBlank { context.getString(R.string.provider_key_default_name) }
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(label, style = DshType.s14m, color = colors.labelPrimary)
                        if (active) Text(stringResource(R.string.provider_key_current), style = DshType.xxs12, color = serviceGreen)
                        Text(vm.maskCredential(provider, credential.id) ?: stringResource(R.string.provider_key_missing),
                            style = DshType.mono11, color = colors.labelSecondary)
                        if (credential.listed) Text(stringResource(R.string.provider_key_models, credential.models.size),
                            style = DshType.xxs12, color = colors.labelSecondary)
                    }
                    if (busy == credential.id) Spinner(14.dp)
                    ServiceToggle(label, credential.enabled, canEdit) { on ->
                        perform(credential.id) { vm.setCredentialEnabled(provider, credential.id, on) }
                    }
                    Box {
                        IconBtn(R.drawable.dsw_ellipsis_outline, { menu = credential.id }, size = 48.dp,
                            contentDescription = stringResource(R.string.more_actions) + " · " + label, enabled = canEdit)
                        DMenu(menu == credential.id, { menu = null }) {
                            if (!active) MenuItem(stringResource(R.string.provider_key_use), {
                                menu = null
                                perform(credential.id) { vm.selectCredential(provider, credential.id) }
                            }, enabled = canEdit && credential.enabled)
                            MenuItem(stringResource(R.string.provider_key_edit), {
                                menu = null; error = null; editing = credential
                            }, enabled = canEdit)
                            MenuItem(stringResource(R.string.provider_key_delete), {
                                menu = null; error = null; deleting = credential
                            }, danger = true, enabled = canEdit)
                        }
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    DButton(stringResource(R.string.ms_connect), {
                        testing = credential
                    }, Modifier.weight(1f), variant = BtnVariant.Outline, enabled = canEdit && credential.enabled)
                    DButton(stringResource(R.string.magpie_fetch_models), {
                        perform(credential.id, feedback) {
                            messages.remove(credential.id)
                            val models = vm.refreshCredentialModels(provider, credential.id).getOrThrow()
                            if (models.isEmpty()) {
                                val warning = context.getString(R.string.magpie_listing_failed)
                                messages[credential.id] = false to warning
                                feedback.show(warning, error = true)
                            }
                        }
                    }, Modifier.weight(1f), variant = BtnVariant.Outline, enabled = canEdit && credential.enabled)
                }
                messages[credential.id]?.let { (ok, message) ->
                    Text(message, style = DshType.xxs12, color = if (ok) serviceGreen else colors.error)
                }
            }
        }
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (entries.isNotEmpty() && provider.activeCredential == null) {
                Text(stringResource(R.string.provider_keys_select_required), style = DshType.xs13, color = colors.amber)
            }
            DButton(stringResource(R.string.provider_key_add), { error = null; adding = true },
                modifier = Modifier.fillMaxWidth(), variant = BtnVariant.Ghost, size = BtnSize.Sm, enabled = canEdit,
                icon = R.drawable.dsw_plus_outline)
        }
    }

    if (adding || editing != null) {
        val credential = editing
        var label by remember(provider.id, credential?.id, adding) { mutableStateOf(credential?.name.orEmpty()) }
        var value by remember(provider.id, credential?.id, adding) { mutableStateOf("") }
        DDialog({ if (busy == null) { adding = false; editing = null } },
            stringResource(if (credential == null) R.string.provider_key_add else R.string.provider_key_edit), buttons = {
                val dialogFeedback = rememberFeedback()
                DButton(stringResource(R.string.cancel), { adding = false; editing = null }, variant = BtnVariant.Outline, enabled = busy == null)
                DButton(stringResource(if (busy != null) R.string.system_preset_saving else R.string.save), {
                    perform(credential?.id ?: "new", dialogFeedback) {
                        if (credential == null) vm.addCredential(provider, label, value)
                        else vm.updateCredential(provider, credential.id, label, value.takeIf { it.isNotBlank() })
                        credential?.id?.let { messages.remove(it) }
                        value = ""
                        adding = false
                        editing = null
                        feedback.show(context.getString(R.string.saved))
                    }
                }, enabled = canEdit && label.isNotBlank() && (credential != null || value.isNotBlank()))
            }) {
            SettingsField(label, { label = it; error = null }, stringResource(R.string.provider_key_name),
                enabled = canEdit, placeholder = stringResource(R.string.provider_key_name_hint))
            SettingsField(value, { value = it; error = null }, stringResource(R.string.api_key_label),
                enabled = canEdit, secret = true, keyboardType = KeyboardType.Password,
                placeholder = if (credential != null) stringResource(R.string.prov_key_saved) else "sk-…")
            error?.let { Text(it, style = DshType.xs13, color = colors.error) }
        }
    }
    testing?.let { credential ->
        DDialog({ testing = null }, stringResource(R.string.ms_connect), buttons = {
            DButton(stringResource(R.string.cancel), { testing = null }, variant = BtnVariant.Ghost)
            DButton(stringResource(R.string.ms_probe), {
                testing = null
                perform(credential.id, feedback) {
                    messages.remove(credential.id)
                    val outcome = vm.testCredential(provider, credential.id)
                    val detail = describeOutcome(context, outcome, becameMain = false)
                    val passed = outcome is VerifyOutcome.Passed
                    messages[credential.id] = passed to Redactor.redact(detail)
                    if (!passed) feedback.show(context.getString(R.string.magpie_probe_failed), error = true)
                }
            }, enabled = canEdit)
        }) { Text(stringResource(R.string.ms_confirm_connect), style = DshType.s14) }
    }
    deleting?.let { credential ->
        DDialog({ if (busy == null) deleting = null }, stringResource(R.string.provider_key_delete), buttons = {
            val dialogFeedback = rememberFeedback()
            DButton(stringResource(R.string.cancel), { deleting = null }, variant = BtnVariant.Outline, enabled = busy == null)
            DButton(stringResource(R.string.delete), {
                perform(credential.id, dialogFeedback) {
                    vm.deleteCredential(provider, credential.id)
                    messages.remove(credential.id)
                    deleting = null
                }
            }, variant = BtnVariant.Danger, enabled = canEdit)
        }) {
            Text(stringResource(R.string.provider_key_delete_confirm,
                credential.name.ifBlank { context.getString(R.string.provider_key_default_name) }), style = DshType.s14)
            error?.let { Text(it, style = DshType.xs13, color = colors.error) }
        }
    }
}
