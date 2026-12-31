package io.github.jackwener.dsh.feature.extensions

import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.*
import org.json.JSONObject

@Composable
internal fun RequestPluginDialogs(vm: RequestPlugins) {
    val item = vm.selected ?: return
    val entries by vm.entries.collectAsStateWithLifecycle()
    val importing = vm.importing
    val old = entries.firstOrNull { it.name == item.name }
    var removing by remember(item, importing) { mutableStateOf(false) }
    var options by remember(item, importing) { mutableStateOf(item.options) }
    val changed = options != item.options
    val parsed = remember(options) { runCatching { JSONObject(options) }.getOrNull() }
    fun close() { if (!vm.busy) vm.select(null) }
    val action = when {
        importing -> "install"
        removing -> "remove"
        changed -> "configure"
        item.enabled -> "disable"
        else -> "enable"
    }
    val button = when (action) {
        "install" -> if (old == null) R.string.ext_install else R.string.mp_replace
        "remove" -> R.string.ext_uninstall
        "configure" -> R.string.save
        "disable" -> R.string.ext_disable
        else -> R.string.ext_enable
    }
    DDialog(::close, item.name, buttons = {
        DButton(stringResource(R.string.cancel), ::close, variant = BtnVariant.Ghost)
        DButton(stringResource(button), { vm.apply(action, parsed.takeIf { changed }) },
            enabled = !vm.busy && (!changed || removing || parsed != null))
    }) {
        val version = if (importing && old != null) old.version + " → " + item.version else item.version
        Text("Magpie · $version · " + item.capabilities, style = DshType.s14m)
        vm.actionError?.let { Text(it, color = Dsh.colors.error, style = DshType.xs13) }
        if (removing) {
            Text(stringResource(R.string.mp_remove), style = DshType.s14)
        } else {
            Text(stringResource(R.string.mp_trust), style = DshType.xs13)
            if (importing) {
                Text(stringResource(R.string.mp_review), style = DshType.s14m)
                if (item.options != "{}") DInput(item.options, {}, singleLine = false, maxLines = 5, enabled = false)
            } else {
                Text(stringResource(if (item.enabled) R.string.enabled else R.string.ext_status_disabled) + " · JSON", style = DshType.s14m)
                DInput(options, { options = it }, singleLine = false, minLines = 2, maxLines = 8,
                    enabled = !vm.busy, isError = parsed == null)
                if (parsed == null) Text(stringResource(R.string.mp_invalid), color = Dsh.colors.error, style = DshType.xs13)
                DButton(stringResource(R.string.ext_uninstall), { removing = true }, variant = BtnVariant.Outline, enabled = !vm.busy)
            }
        }
    }
}
