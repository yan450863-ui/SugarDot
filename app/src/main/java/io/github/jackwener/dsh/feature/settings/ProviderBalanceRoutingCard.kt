package io.github.jackwener.dsh.feature.settings

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.BtnSize
import io.github.jackwener.dsh.core.designsystem.BtnVariant
import io.github.jackwener.dsh.core.designsystem.DButton
import io.github.jackwener.dsh.core.designsystem.DDialog
import io.github.jackwener.dsh.core.designsystem.DInput
import io.github.jackwener.dsh.core.designsystem.DMenu
import io.github.jackwener.dsh.core.designsystem.rememberFeedback
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.Fmt
import io.github.jackwener.dsh.core.designsystem.MenuItem
import io.github.jackwener.dsh.core.designsystem.Spinner
import io.github.jackwener.dsh.core.provider.BalanceFailure
import io.github.jackwener.dsh.core.provider.BalanceMethod
import io.github.jackwener.dsh.core.provider.BalanceQueryException
import io.github.jackwener.dsh.core.provider.BalanceRule
import io.github.jackwener.dsh.core.provider.BalanceSnapshot
import io.github.jackwener.dsh.core.provider.BalanceSource
import io.github.jackwener.dsh.core.provider.BalanceType
import io.github.jackwener.dsh.core.provider.ProviderBalanceRepository
import io.github.jackwener.dsh.core.provider.ProviderConfig
import io.github.jackwener.dsh.core.provider.activeCredential
import io.github.jackwener.dsh.core.provider.isNativeDeepSeek
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class RoutedProviderBalanceViewModel @Inject constructor(val balances: ProviderBalanceRepository) : ViewModel()

@Composable
fun RoutedProviderBalanceCard(provider: ProviderConfig, viewModel: RoutedProviderBalanceViewModel = hiltViewModel()) {
    if (provider.isNativeDeepSeek) {
        NativeDeepSeekBalanceCard(provider, showCard = false)
        return
    }
    val active = provider.activeCredential
    key(provider.id, provider.baseUrl, active?.id, active?.revision) {
        val colors = Dsh.colors
        val scope = rememberCoroutineScope()
        var rule by remember { mutableStateOf<BalanceRule?>(null) }
        var snapshot by remember { mutableStateOf<BalanceSnapshot?>(null) }
        var busy by remember { mutableStateOf(false) }
        var error by remember { mutableStateOf<Int?>(null) }
        var methodMenu by remember { mutableStateOf(false) }
        var editor by remember { mutableStateOf(false) }
        LaunchedEffect(Unit) {
            val (saved, cached) = viewModel.balances.state(provider)
            rule = saved
            snapshot = cached
        }
        Column(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val current = rule
            val separateKey = current?.method == BalanceMethod.Manual && current.separateKey
            val canQuery = current != null && (separateKey || active != null)
            if (current != null) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.routed_balance_method), Modifier.weight(1f), style = DshType.xs13, color = colors.labelSecondary)
                    if (busy) Spinner(14.dp)
                    Box {
                        DButton(stringResource(current.method.label()), { methodMenu = true },
                            variant = BtnVariant.Outline, size = BtnSize.Sm, enabled = !busy)
                        DMenu(methodMenu, { methodMenu = false }) {
                            BalanceMethod.entries.forEach { method ->
                                MenuItem(stringResource(method.label()), selected = method == current.method, onClick = {
                                    methodMenu = false
                                    if (method == BalanceMethod.Manual) {
                                        editor = true
                                    } else if (method != current.method) {
                                        busy = true
                                        error = null
                                        scope.launch {
                                            try {
                                                viewModel.balances.save(provider, current.copy(method = method), null)
                                                rule = viewModel.balances.state(provider).first
                                                snapshot = null
                                            } catch (cancel: CancellationException) {
                                                throw cancel
                                            } catch (_: Exception) {
                                                error = R.string.routed_balance_save_failed
                                            } finally {
                                                busy = false
                                            }
                                        }
                                    }
                                })
                            }
                        }
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val credentialLabel = if (separateKey) stringResource(R.string.routed_balance_separate_key)
                        else active?.name ?: stringResource(R.string.provider_balance_missing_key)
                    Text(credentialLabel, Modifier.weight(1f), style = DshType.xs13, color = colors.labelSecondary)
                    DButton(stringResource(
                        if (current.method == BalanceMethod.Automatic && snapshot == null) R.string.routed_balance_detect
                        else R.string.provider_balance_refresh
                    ), {
                        busy = true
                        error = null
                        scope.launch {
                            try {
                                snapshot = viewModel.balances.refresh(provider)
                            } catch (cancel: CancellationException) {
                                throw cancel
                            } catch (failure: BalanceQueryException) {
                                error = failure.reason.label()
                            } catch (_: Exception) {
                                error = R.string.provider_balance_query_failed
                            } finally {
                                busy = false
                            }
                        }
                    }, variant = BtnVariant.Outline, size = BtnSize.Sm, enabled = !busy && canQuery)
                }
            }
            snapshot?.let { BalanceSnapshotContent(it, updateFailed = error != null) }
            if (snapshot == null && canQuery && error == null && !busy) {
                Text(stringResource(R.string.routed_balance_not_loaded), style = DshType.xs13, color = colors.labelTertiary)
            }
            error?.let { Text(stringResource(it), style = DshType.xs13, color = colors.error) }
        }
        val feedback = rememberFeedback()
        val saved = stringResource(R.string.saved)
        if (editor && rule != null) {
            BalanceManualDialog(provider, rule!!, viewModel.balances, onDismiss = { editor = false }, onSaved = {
                rule = it
                snapshot = null
                error = null
                editor = false
                feedback.show(saved)
            })
        }
    }
}

@StringRes
private fun BalanceMethod.label() = when (this) {
    BalanceMethod.Automatic -> R.string.routed_balance_auto
    BalanceMethod.Magpie -> R.string.routed_balance_magpie
    BalanceMethod.Manual -> R.string.routed_balance_manual
}

@StringRes
private fun BalanceFailure.label() = when (this) {
    BalanceFailure.MissingKey -> R.string.provider_balance_missing_key
    BalanceFailure.SeparateKeyRequired -> R.string.routed_balance_separate_required
    BalanceFailure.NotRecognized -> R.string.routed_balance_not_recognized
    BalanceFailure.Unauthorized -> R.string.provider_balance_unauthorized
    BalanceFailure.RateLimited -> R.string.routed_balance_rate_limit
    BalanceFailure.Network -> R.string.provider_balance_network
    BalanceFailure.InvalidResponse -> R.string.provider_balance_invalid_response
    BalanceFailure.InvalidRule -> R.string.routed_balance_invalid_rule
    BalanceFailure.Unavailable -> R.string.provider_balance_query_failed
}

@Composable
private fun BalanceSnapshotContent(snapshot: BalanceSnapshot, updateFailed: Boolean) {
    val result = snapshot.result
    val colors = Dsh.colors
    val source = when (result.source) {
        BalanceSource.NewApi -> "New API"
        BalanceSource.Sub2Api -> "Sub2API"
        BalanceSource.Magpie -> "Magpie"
        BalanceSource.Manual -> stringResource(R.string.routed_balance_manual)
    }
    Text(stringResource(R.string.routed_balance_source, source), style = DshType.xs13, color = colors.labelSecondary)
    result.planName?.let { Text(it, style = DshType.xs13, color = colors.labelSecondary) }
    result.readings.forEach { reading ->
        val type = stringResource(when (reading.type) {
            BalanceType.Wallet -> R.string.routed_balance_wallet
            BalanceType.Key -> R.string.routed_balance_key
            BalanceType.AccountQuota -> R.string.routed_balance_account
            BalanceType.Subscription -> R.string.routed_balance_subscription
            BalanceType.Manual -> R.string.routed_balance_custom_value
        })
        val label = reading.period?.let {
            val period = when (it) {
                "5h" -> stringResource(R.string.routed_balance_period_5h)
                "1d", "day" -> stringResource(R.string.routed_balance_period_day)
                "7d", "week" -> stringResource(R.string.routed_balance_period_week)
                "30d", "month" -> stringResource(R.string.routed_balance_period_month)
                else -> it
            }
            stringResource(R.string.routed_balance_period_value, type, period)
        } ?: type
        val unit = reading.unit.ifBlank {
            if (result.source == BalanceSource.NewApi) stringResource(R.string.routed_balance_raw_unit) else ""
        }
        Text(stringResource(R.string.routed_balance_amount, label, listOf(reading.amount, unit).filter(String::isNotEmpty).joinToString(" ")),
            style = DshType.s14m, color = colors.labelPrimary)
    }
    if (result.unlimited) {
        val status = if (result.source == BalanceSource.NewApi && result.readings.isEmpty()) R.string.routed_balance_unlimited_private
            else R.string.routed_balance_unlimited
        Text(stringResource(status), style = DshType.xs13, color = colors.labelSecondary)
    }
    if (!result.unlimited && result.readings.isEmpty()) {
        Text(stringResource(R.string.routed_balance_not_disclosed), style = DshType.xs13, color = colors.labelSecondary)
    }
    val stale = updateFailed || System.currentTimeMillis() - snapshot.checkedAt > 300_000L
    Text(stringResource(
        if (stale) R.string.routed_balance_stale else R.string.provider_balance_updated,
        Fmt.dateTime(snapshot.checkedAt),
    ), style = DshType.xxs12, color = colors.labelTertiary)
}

@Composable
private fun BalanceManualDialog(
    provider: ProviderConfig,
    rule: BalanceRule,
    repository: ProviderBalanceRepository,
    onDismiss: () -> Unit,
    onSaved: (BalanceRule) -> Unit,
) {
    val colors = Dsh.colors
    val scope = rememberCoroutineScope()
    var url by remember { mutableStateOf(rule.url) }
    var field by remember { mutableStateOf(rule.field) }
    var unit by remember { mutableStateOf(rule.unit) }
    var multiplier by remember { mutableStateOf(rule.multiplier) }
    var separateKey by remember { mutableStateOf(rule.separateKey) }
    var newKey by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<Int?>(null) }
    DDialog(onDismiss = { if (!busy) onDismiss() }, title = stringResource(R.string.routed_balance_manual), buttons = {
        val dialogFeedback = rememberFeedback()
        val failed = stringResource(R.string.routed_balance_save_failed)
        DButton(stringResource(R.string.cancel), onDismiss, variant = BtnVariant.Outline, enabled = !busy)
        DButton(stringResource(R.string.save), {
            val draft = BalanceRule(BalanceMethod.Manual, url, field, unit, multiplier.ifBlank { "1" }, separateKey)
            busy = true
            error = null
            scope.launch {
                try {
                    repository.save(provider, draft, newKey.takeIf { separateKey })
                    onSaved(repository.state(provider).first)
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (failure: BalanceQueryException) {
                    error = failure.reason.label()
                    dialogFeedback.show(failed, error = true)
                } catch (_: Exception) {
                    error = R.string.routed_balance_save_failed
                    dialogFeedback.show(failed, error = true)
                } finally {
                    busy = false
                }
            }
        }, enabled = !busy && url.isNotBlank() && field.isNotBlank())
    }) {
        SettingsField(url, { url = it }, stringResource(R.string.routed_balance_url), enabled = !busy,
            placeholder = "https://…/api/balance", keyboardType = KeyboardType.Uri)
        SettingsField(field, { field = it }, stringResource(R.string.routed_balance_field), enabled = !busy, placeholder = "data.balance")
        SettingsField(unit, { unit = it }, stringResource(R.string.routed_balance_unit), enabled = !busy, placeholder = "USD")
        SettingsField(multiplier, { multiplier = it }, stringResource(R.string.routed_balance_multiplier), enabled = !busy,
            placeholder = "1", keyboardType = KeyboardType.Decimal)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val label = stringResource(R.string.routed_balance_separate_key)
            Text(label, Modifier.weight(1f), style = DshType.xs13, color = colors.labelSecondary)
            ServiceToggle(label, separateKey, !busy) { separateKey = it }
        }
        if (separateKey) {
            DInput(newKey, { newKey = it }, enabled = !busy, placeholder = stringResource(R.string.routed_balance_key_input), secret = true,
                keyboardType = KeyboardType.Password)
        }
        error?.let { Text(stringResource(it), style = DshType.xs13, color = colors.error) }
    }
}
