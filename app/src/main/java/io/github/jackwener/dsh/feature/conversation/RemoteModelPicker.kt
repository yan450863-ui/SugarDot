package io.github.jackwener.dsh.feature.conversation

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.*
import io.github.jackwener.dsh.core.remote.*
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

// The remote catalog is authoritative. Never use a local provider or invent a context limit.
internal fun remoteModelRoutes(models: List<DesktopModel>, default: String, label: (String, String) -> String): List<ModelRoute> =
    models.filterNot { it.stale || it.provider.isBlank() || it.model.isBlank() }.groupBy { it.provider }.map { (provider, entries) ->
        val byId = entries.associateBy { it.model }
        val display = entries.firstNotNullOfOrNull { it.providerName.takeIf(String::isNotBlank) } ?: provider
        ModelRoute(provider, display, byId.keys.toList(),
            label = { byId[it]?.name?.ifBlank { null } ?: it },
            window = { byId[it]?.window?.takeIf { n -> n > 0 } },
            levels = { model ->
                val entry = byId[model]
                val options = reasoningSteps(entry?.efforts.orEmpty().map { it.id to label(it.id, it.name) })
                // Only legacy catalogs need a distinct implicit setting. New hosts supply a real stop.
                if (options.isEmpty() || entry?.knownDefault != null) options else listOf("@default" to default) + options
            }, defaultLevel = { byId[it]?.knownDefault })
    }

internal val DesktopModel.knownDefault: String? get() = defaultEffort.takeIf { level ->
    level.isNotBlank() && !level.equals("default", true) && efforts.any { it.id == level }
}

internal fun DesktopModel.confirmedEffort(current: DesktopModel?, level: String?, changed: Boolean): String {
    if (changed) return level?.takeIf { value -> value != "@default" && efforts.any { it.id == value } }.orEmpty()
    // Showing the host's default on the slider must not turn it into a fixed override.
    return current?.takeIf { it.provider == provider && it.model == model }?.effort.orEmpty()
}

@Composable
internal fun RemoteModelPicker(current: DesktopModel?, models: List<DesktopModel>, height: Dp,
                               onDismiss: () -> Unit, onConfirm: (DesktopModel) -> Unit, modifier: Modifier = Modifier) {
    val default = stringResource(R.string.desktop_default)
    val names = listOf("off", "low", "medium", "high", "max").associateWith { desktopEffortLabel(it) }
    val routes = remember(models, names, default) {
        remoteModelRoutes(models, default) { key, fallback -> names[key.lowercase()] ?: fallback }
    }
    val entry = models.firstOrNull { it.provider == current?.provider && it.model == current.model && !it.stale }
    val initial = ModelDraft(current?.provider.orEmpty(), current?.model.orEmpty(),
        current?.effort?.takeIf { id -> entry?.efforts?.any { it.id == id } == true } ?: entry?.knownDefault)
    SugarPickerContent(routes, initial, height, onConfirm = { provider, model, level, changed, _ ->
        models.firstOrNull { !it.stale && it.provider == provider && it.model == model }?.let { item ->
            onConfirm(item.copy(effort = item.confirmedEffort(current, level, changed)))
        }
    }, modifier = modifier, onDismiss = onDismiss)
}

@Composable
internal fun PhonePicker(vm: ConversationController, host: String, id: String, connection: RemoteState.Connected, running: Boolean) {
    val dock = LocalModelPickerDock.current ?: return
    val ime = WindowInsets.ime
    val nav = WindowInsets.navigationBars
    val density = LocalDensity.current
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val route = remember(host, id, connection, dock.open) { vm.phoneModels.choice(host, id) }
    val label = route?.let { compactModelLabel(it.name, it.model) + if (it.effort.isBlank()) "" else " · " + desktopEffortLabel(it.effort) }
    SugarModelChip(label ?: stringResource(R.string.desktop_model),
        route?.let { it.provider + " · " + it.model } ?: stringResource(R.string.desktop_model), dock.open, !running) {
        dock.show((ime.getBottom(density) - nav.getBottom(density)).coerceAtLeast(0), with(density) { 320.dp.roundToPx() })
        focus.clearFocus()
        keyboard?.hide()
    }
}

@Composable
internal fun PhoneModelPanel(vm: ConversationController, host: String, id: String, connection: RemoteState.Connected,
                             height: Dp, modifier: Modifier, dismiss: () -> Unit, done: () -> Unit) = key(host, id, connection) {
    var catalog by remember { mutableStateOf<DesktopReply?>(null) }
    var failed by remember { mutableStateOf(false) }
    var reload by remember { mutableIntStateOf(0) }
    LaunchedEffect(reload) {
        failed = false
        try { catalog = vm.phoneEngine(host).phoneCatalog(connection) }
        catch (_: Exception) { currentCoroutineContext().ensureActive(); failed = true }
    }
    val entries = catalog?.models.orEmpty().filterNot { it.stale }
    if (entries.isEmpty()) {
        val error = failed || catalog != null
        DesktopEmpty(stringResource(if (error) R.string.desktop_model_error else R.string.loading),
            modifier.fillMaxWidth().height(height).background(ChatPalette.composer, Radius.lg)) {
            if (error) DButton(stringResource(R.string.desktop_refresh), { reload++ }, variant = BtnVariant.Outline)
        }
    } else RemoteModelPicker(vm.phoneModels.choice(host, id) ?: catalog?.selected, entries, height, dismiss,
        { model -> vm.phoneModels.save(host, id, model); done() }, modifier)
}
