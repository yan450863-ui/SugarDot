package io.github.jackwener.dsh.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.DInput
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.Fmt
import io.github.jackwener.dsh.core.provider.EffectiveLimits
import io.github.jackwener.dsh.core.provider.ThirdParty
import io.github.jackwener.dsh.core.provider.parseCompactionPercent

@Composable
fun ProviderContextEditor(
    compactionText: String,
    onCompactionChange: (String) -> Unit,
    effective: EffectiveLimits,
    inheritedPercent: Int = ThirdParty.DEFAULT_COMPACTION_PERCENT,
    perModel: Boolean = false,
) {
    val colors = Dsh.colors
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(stringResource(R.string.provider_context_compact_at), style = DshType.xs13m, color = colors.labelSecondary)
        DInput(compactionText, onCompactionChange,
            placeholder = stringResource(R.string.provider_context_percent_inherited, inheritedPercent),
            keyboardType = KeyboardType.Number)
        if (parseCompactionPercent(compactionText).isFailure) {
            Text(stringResource(R.string.provider_context_percent_invalid), style = DshType.xxs12, color = colors.error)
        }
        Text(stringResource(if (perModel) R.string.provider_context_model_hint else R.string.provider_context_provider_hint),
            style = DshType.xxs12, color = colors.labelTertiary)
        Text(stringResource(R.string.provider_context_effective,
            Fmt.tokens(effective.contextWindow), stringResource(limitSourceLabel(effective.contextSource)),
            Fmt.tokens(effective.maxTokens.toLong()), stringResource(limitSourceLabel(effective.maxTokensSource)), Fmt.tokens(effective.maxInputTokens)),
            style = DshType.xxs12, color = colors.labelSecondary)
        Text(stringResource(R.string.provider_context_threshold,
            Fmt.tokens(effective.compactionThresholdTokens), effective.compactionPercent),
            style = DshType.xxs12, color = colors.labelTertiary)
    }
}

@Composable
fun NativeDeepSeekContextEditor(compactionText: String, onCompactionChange: (String) -> Unit) {
    val colors = Dsh.colors
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(stringResource(R.string.provider_context_native_window), style = DshType.xs13, color = colors.labelSecondary)
        Text(stringResource(R.string.provider_context_compact_at), style = DshType.xs13m, color = colors.labelSecondary)
        DInput(compactionText, onCompactionChange,
            placeholder = stringResource(R.string.provider_context_percent_inherited, ThirdParty.DEFAULT_COMPACTION_PERCENT),
            keyboardType = KeyboardType.Number)
        if (parseCompactionPercent(compactionText).isFailure) {
            Text(stringResource(R.string.provider_context_percent_invalid), style = DshType.xxs12, color = colors.error)
        }
        Text(stringResource(R.string.provider_context_native_hint), style = DshType.xxs12, color = colors.labelTertiary)
    }
}
