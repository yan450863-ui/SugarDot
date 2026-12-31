package io.github.jackwener.dsh.feature.settings

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.*
import io.github.jackwener.dsh.core.provider.*

internal fun ModelLimits.withRuntimeWindow(window: Long?) = copy(contextWindow = window, maxTokens = null, compactionPercent = null)

internal val contextPresets = listOf(272_000L to "272K", 512_000L to "512K", 1_000_000L to "1M")

@Composable
internal fun WindowInput(value: String, invalid: Boolean, hint: String, change: (String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    var manual by remember { mutableStateOf(false) }
    val chosen = contextPresets.find { !manual && value == it.first.toString() }
    val label = stringResource(R.string.provider_unified_context) + " (Token)"
    Text(label, style = DshType.xs13m, color = serviceMuted)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        DInput(value, { manual = true; change(it) }, Modifier.weight(1f).semantics { contentDescription = label }, placeholder = hint,
            keyboardType = KeyboardType.Number, isError = invalid, minHeight = 48.dp)
        Box {
            Row(Modifier.heightIn(min = 48.dp)
                .pressable({ expanded = true }, Radius.md).padding(horizontal = 13.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(chosen?.second ?: stringResource(if (value.isBlank()) R.string.svc_preset else R.string.svc_manual),
                    style = DshType.s14m, color = serviceBlue)
                Chevron(open = expanded)
            }
            DMenu(expanded, { expanded = false }) {
                contextPresets.forEach { entry ->
                    MenuItem(entry.second, { manual = false; change(entry.first.toString()); expanded = false }, selected = chosen == entry)
                }
            }
        }
    }
    if (invalid) Text(stringResource(R.string.svc_range), color = Dsh.colors.error, style = DshType.xxs12)
}

internal data class ModelChanges(val context: Long?, val images: Boolean?, val enabled: Boolean?)

@Composable
internal fun WindowBatch(ids: List<String>, filtered: Boolean, close: () -> Unit, apply: (ModelChanges) -> Unit) {
    var value by remember { mutableStateOf("") }
    var images by remember { mutableIntStateOf(0) }
    var state by remember { mutableIntStateOf(0) }
    val parsed = parseTokenInput(value)
    val invalid = parsed.isFailure || parsed.getOrNull()?.let { it !in ThirdParty.MIN_CONTEXT_WINDOW..ThirdParty.MAX_CONTEXT_WINDOW } == true
    val keep = stringResource(R.string.svc_keep)
    ServiceSheet(stringResource(R.string.svc_quick), close, done = false) {
        Column(Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            val scope = stringResource(if (filtered) R.string.svc_filtered else R.string.svc_all)
            Text("$scope · " + ids.size, style = DshType.xs13, color = serviceMuted)
            WindowInput(value, invalid, keep) { value = it }
            Text(stringResource(R.string.prov_images), style = DshType.xs13m, color = serviceMuted)
            Segmented(listOf(keep, stringResource(R.string.on), stringResource(R.string.off)), images, { images = it }, compact = true)
            Text(stringResource(R.string.svc_state), style = DshType.xs13m, color = serviceMuted)
            Segmented(listOf(keep, stringResource(R.string.ms_enabled), stringResource(R.string.ms_disabled)), state, { state = it }, compact = true)
            if (!invalid && parsed.getOrNull() != null) Text(stringResource(R.string.svc_apply, ids.size),
                style = DshType.xxs12, color = serviceMuted)
            DButton(stringResource(R.string.magpie_apply_models), {
                apply(ModelChanges(parsed.getOrNull(), (images == 1).takeIf { images != 0 }, (state == 1).takeIf { state != 0 }))
            }, Modifier.fillMaxWidth(), enabled = ids.isNotEmpty() && !invalid && (parsed.getOrNull() != null || images != 0 || state != 0))
        }
    }
}
