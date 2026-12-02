package io.github.jackwener.dsh.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.BtnVariant
import io.github.jackwener.dsh.core.designsystem.Chevron
import io.github.jackwener.dsh.core.designsystem.DButton
import io.github.jackwener.dsh.core.designsystem.DDialog
import io.github.jackwener.dsh.core.designsystem.DMenu
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.MenuItem
import io.github.jackwener.dsh.core.designsystem.Segmented
import io.github.jackwener.dsh.core.designsystem.SettingsRow
import io.github.jackwener.dsh.core.provider.ModelLimits
import io.github.jackwener.dsh.core.provider.ModelRequestProtocol
import io.github.jackwener.dsh.core.provider.ThirdParty
import io.github.jackwener.dsh.core.provider.parseCompactionPercent
import io.github.jackwener.dsh.core.provider.parseTokenInput

@Composable
internal fun MagpieModelDialog(model: String, initial: ModelLimits, configuredProtocols: Set<ModelRequestProtocol>,
                               onClose: () -> Unit, onApply: (ModelLimits) -> Unit) {
    var context by remember(model) { mutableStateOf(initial.contextWindow?.toString().orEmpty()) }
    var output by remember(model) { mutableStateOf(initial.maxTokens?.toString().orEmpty()) }
    var compact by remember(model) { mutableStateOf(initial.compactionPercent?.toString().orEmpty()) }
    var images by remember(model) { mutableStateOf(initial.images) }
    var protocol by remember(model) { mutableStateOf(initial.requestProtocol) }
    var protocolMenu by remember(model) { mutableStateOf(false) }
    val autoLabel = stringResource(R.string.magpie_auto)
    val missingEndpoint = stringResource(R.string.magpie_model_protocol_missing_endpoint)

    val contextInput = parseTokenInput(context)
    val outputInput = parseTokenInput(output)
    val compactInput = parseCompactionPercent(compact)
    val overrideContext = contextInput.getOrNull()
    val rawOutput = outputInput.getOrNull()
    val newLimit = initial.copy(
        contextWindow = overrideContext,
        maxTokens = rawOutput?.takeIf { it <= Int.MAX_VALUE }?.toInt(),
        compactionPercent = compactInput.getOrNull(),
        images = images,
        requestProtocol = protocol,
    )
    val effective = ThirdParty.resolve(newLimit, null, null)
    val badContext = contextInput.isFailure ||
        overrideContext?.let { it !in ThirdParty.MIN_CONTEXT_WINDOW..ThirdParty.MAX_CONTEXT_WINDOW } == true
    val badOutput = outputInput.isFailure ||
        rawOutput?.let { it !in ThirdParty.MIN_MAX_TOKENS.toLong()..(ThirdParty.MAX_CONTEXT_WINDOW / 2) } == true

    DDialog(onDismiss = onClose, title = model, buttons = {
        DButton(stringResource(R.string.cancel), onClose, variant = BtnVariant.Ghost)
        DButton(stringResource(R.string.magpie_apply_models), { onApply(newLimit) },
            enabled = !badContext && !badOutput && compactInput.isSuccess)
    }) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(Modifier.fillMaxWidth()) {
                    val unavailable = protocol != null && protocol !in configuredProtocols
                    SettingsRow(stringResource(R.string.magpie_model_protocol),
                        description = if (unavailable) "${protocol?.label} · $missingEndpoint" else protocol?.label ?: autoLabel,
                        onClick = { protocolMenu = true }, divider = false,
                        trailing = { Chevron(open = protocolMenu) })
                    DMenu(protocolMenu, { protocolMenu = false }) {
                        MenuItem(autoLabel, { protocol = null; protocolMenu = false }, selected = protocol == null)
                        ModelRequestProtocol.entries.forEach { option ->
                            val configured = option in configuredProtocols
                            MenuItem(option.label, { protocol = option; protocolMenu = false },
                                description = missingEndpoint.takeUnless { configured }, selected = protocol == option, enabled = configured)
                        }
                    }
                }
                SettingsField(context, { context = it }, stringResource(R.string.prov_context_window),
                    keyboardType = KeyboardType.Number, isError = badContext, placeholder = effective.contextWindow.toString())
                SettingsField(output, { output = it }, stringResource(R.string.prov_max_output),
                    keyboardType = KeyboardType.Number, isError = badOutput, placeholder = effective.maxTokens.toString())
                Text(stringResource(if (badContext || badOutput) R.string.magpie_model_limits_invalid else R.string.magpie_model_limits_auto),
                    style = DshType.xxs12, color = if (badContext || badOutput) Dsh.colors.error else Dsh.colors.labelSecondary)
                ProviderContextEditor(compact, { compact = it }, effective, perModel = true)
                Text(stringResource(R.string.prov_images), style = DshType.xs13m, color = Dsh.colors.labelSecondary)
                Segmented(listOf(stringResource(R.string.magpie_auto), stringResource(R.string.on), stringResource(R.string.off)),
                    when (images) { null -> 0; true -> 1; false -> 2 },
                    { index -> images = when (index) { 1 -> true; 2 -> false; else -> null } }, compact = true)
            }
    }
}
