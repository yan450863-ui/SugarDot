package io.github.jackwener.dsh.feature.settings

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.*
import io.github.jackwener.dsh.core.provider.*

@Composable
internal fun MagpieModelDialog(model: String, initial: ModelLimits, vision: Boolean,
                               defaultWindow: Long = defaultContextWindow(model),
                               onClose: () -> Unit, onApply: (ModelLimits) -> Unit) {
    var context by remember(model) { mutableStateOf(initial.contextWindow?.toString().orEmpty()) }
    var images by remember(model) { mutableStateOf(initial.images) }
    var protocol by remember(model) { mutableStateOf(initial.requestProtocol) }
    var choosing by remember { mutableStateOf(false) }
    val parsed = parseTokenInput(context)
    val window = parsed.getOrNull()
    val invalid = parsed.isFailure || window?.let { it !in ThirdParty.MIN_CONTEXT_WINDOW..ThirdParty.MAX_CONTEXT_WINDOW } == true
    ServiceSheet(model, onClose, done = false) {
        Column(Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Box {
                SettingsRow(stringResource(R.string.magpie_model_protocol), protocol?.label ?: stringResource(R.string.svc_follow_vendor),
                    divider = false, onClick = { choosing = true }, trailing = { Chevron(open = choosing) })
                DMenu(choosing, { choosing = false }) {
                    for (option in listOf(null) + ModelRequestProtocol.entries) {
                        MenuItem(option?.label ?: stringResource(R.string.svc_follow_vendor),
                            { protocol = option; choosing = false }, selected = protocol == option)
                    }
                }
            }
            WindowInput(context, invalid, if (isGptFamilyModel(model)) defaultWindow.toString() else initial.detectedContextWindow?.toString() ?: defaultWindow.toString()) { context = it }
            if (!invalid && window != initial.contextWindow) Text(stringResource(R.string.svc_apply, 1),
                style = DshType.xxs12, color = serviceMuted)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                val label = stringResource(R.string.prov_images)
                Text(label, Modifier.weight(1f), style = DshType.s14m, color = serviceInk)
                ServiceToggle(label, images ?: vision, true) { images = it }
            }
            DButton(stringResource(R.string.magpie_apply_models), {
                val updated = if (window == initial.contextWindow) initial else initial.withRuntimeWindow(window)
                onApply(updated.copy(images = images, requestProtocol = protocol))
            }, Modifier.fillMaxWidth(), enabled = !invalid)
        }
    }
}
