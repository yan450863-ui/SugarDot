package io.github.jackwener.dsh.feature.settings

import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.BtnSize
import io.github.jackwener.dsh.core.designsystem.BtnVariant
import io.github.jackwener.dsh.core.designsystem.DButton
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.Fmt
import io.github.jackwener.dsh.core.designsystem.SettingsCard
import io.github.jackwener.dsh.core.designsystem.Spinner
import io.github.jackwener.dsh.core.provider.ProviderBalance
import io.github.jackwener.dsh.core.provider.ProviderBalanceException
import io.github.jackwener.dsh.core.provider.ProviderBalanceProblem
import io.github.jackwener.dsh.core.provider.ProviderConfig
import io.github.jackwener.dsh.core.provider.ProviderCredentialsRepository
import io.github.jackwener.dsh.core.provider.activeCredential
import io.github.jackwener.dsh.core.provider.fetchDeepSeekBalance
import io.github.jackwener.dsh.core.provider.isNativeDeepSeek
import io.github.jackwener.dsh.core.provider.sameBalanceSelection
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

@HiltViewModel
class ProviderBalanceViewModel @Inject constructor(private val credentials: ProviderCredentialsRepository) : ViewModel() {
    suspend fun refresh(provider: ProviderConfig): ProviderBalance = withContext(Dispatchers.IO) {
        require(provider.isNativeDeepSeek)
        val active = credentials.activeProviderCredential(provider.id)
            ?.takeIf { sameBalanceSelection(provider, it.provider) }
            ?: throw ProviderBalanceException(ProviderBalanceProblem.Unavailable)
        val secret = active.key ?: throw ProviderBalanceException(ProviderBalanceProblem.MissingKey)
        val balance = fetchDeepSeekBalance(secret)
        val current = credentials.activeProviderCredential(provider.id)
        if (current == null || !sameBalanceSelection(provider, current.provider) || current.key != secret) {
            throw ProviderBalanceException(ProviderBalanceProblem.Unavailable)
        }
        balance
    }
}

@Composable
fun NativeDeepSeekBalanceCard(
    provider: ProviderConfig,
    viewModel: ProviderBalanceViewModel = hiltViewModel(),
    showCard: Boolean = true,
) {
    if (!provider.isNativeDeepSeek) return
    key(provider.id, provider.selectedCredentialId, provider.activeCredential) {
        DeepSeekPlatformBalanceCard(
            title = R.string.provider_balance_title,
            hasKey = provider.activeCredential != null,
            credentialName = provider.activeCredential?.name,
            showCard = showCard,
            refresh = { viewModel.refresh(provider) },
        )
    }
}

@Composable
internal fun DeepSeekPlatformBalanceCard(title: Int, hasKey: Boolean, credentialName: String? = null,
                                         showCard: Boolean = true, loadOnEntry: Boolean = true,
                                         refresh: suspend () -> ProviderBalance) {
    if (hasKey) {
        val colors = Dsh.colors
        val scope = rememberCoroutineScope()
        var balance by remember { mutableStateOf<ProviderBalance?>(null) }
        var updatedAt by remember { mutableStateOf<Long?>(null) }
        var busy by remember { mutableStateOf(false) }
        var problem by remember { mutableStateOf<ProviderBalanceProblem?>(null) }
        suspend fun loadBalance() {
            if (busy) return
            busy = true
            problem = null
            try {
                balance = refresh()
                updatedAt = System.currentTimeMillis()
            } catch (error: CancellationException) {
                throw error
            } catch (error: ProviderBalanceException) {
                problem = error.problem
            } finally {
                busy = false
            }
        }
        LaunchedEffect(loadOnEntry) { if (loadOnEntry) loadBalance() }
        val content: @Composable () -> Unit = {
            Column(Modifier.fillMaxWidth().padding(if (showCard) 16.dp else 0.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(title), Modifier.weight(1f), style = DshType.s14m, color = colors.labelPrimary)
                    if (busy) Spinner(14.dp)
                    DButton(stringResource(R.string.provider_balance_refresh), { scope.launch { loadBalance() } },
                        variant = BtnVariant.Outline, size = BtnSize.Sm, enabled = !busy)
                }
                credentialName?.takeIf { it.isNotBlank() }?.let { name ->
                    Text(name, style = DshType.xs13, color = colors.labelSecondary)
                }
                balance?.amounts?.forEach { amount ->
                    Text(stringResource(R.string.provider_balance_total, amount.currency, amount.total), style = DshType.s14m, color = colors.labelPrimary)
                    Text(stringResource(R.string.provider_balance_parts, amount.currency, amount.toppedUp, amount.granted),
                        style = DshType.xs13, color = colors.labelSecondary)
                }
                if (balance?.available == false) Text(stringResource(R.string.provider_balance_unavailable), style = DshType.xs13, color = colors.amber)
                updatedAt?.let { Text(stringResource(R.string.provider_balance_updated, Fmt.dateTime(it)), style = DshType.xxs12, color = colors.labelTertiary) }
                if (balance == null && problem == null && !busy) Text(stringResource(R.string.provider_balance_not_loaded),
                    style = DshType.xs13, color = colors.labelTertiary)
                problem?.let { issue ->
                    val message = when (issue) {
                        ProviderBalanceProblem.MissingKey -> R.string.provider_balance_missing_key
                        ProviderBalanceProblem.Unauthorized -> R.string.provider_balance_unauthorized
                        ProviderBalanceProblem.Unavailable -> R.string.provider_balance_query_failed
                        ProviderBalanceProblem.InvalidResponse -> R.string.provider_balance_invalid_response
                        ProviderBalanceProblem.Network -> R.string.provider_balance_network
                    }
                    Text(stringResource(message), style = DshType.xs13, color = colors.error)
                }
            }
        }
        if (showCard) SettingsCard { content() } else content()
    }
}
