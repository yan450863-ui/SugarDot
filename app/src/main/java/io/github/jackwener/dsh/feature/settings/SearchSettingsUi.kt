package io.github.jackwener.dsh.feature.settings

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.data.VisualMode
import io.github.jackwener.dsh.core.designsystem.*
import io.github.jackwener.dsh.core.search.SearchRepository
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import io.github.jackwener.dsh.feature.runtime.ModuleIcon
import javax.inject.Inject

@HiltViewModel
internal class SearchSettingsViewModel @Inject constructor(private val repository: SearchRepository) : ViewModel() {
    val settings = repository.settings
    var busy by mutableStateOf(false)
        private set

    fun save(action: suspend () -> Unit, failure: () -> Unit) {
        if (busy) return
        busy = true
        viewModelScope.launch {
            try { action() }
            catch (_: java.io.IOException) { failure() }
            finally { busy = false }
        }
    }

    fun setMaxResults(count: Int, failure: () -> Unit) = save({ repository.setMaxResults(count) }, failure)
    fun setEnabled(enabled: Boolean, failure: () -> Unit) = save({ repository.setEnabled(enabled) }, failure)
}

@Composable
internal fun BuiltinSearchCard() {
    val vm: SearchSettingsViewModel = hiltViewModel()
    val main: SettingsViewModel = hiltViewModel()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val app by main.settings.collectAsStateWithLifecycle()
    val web = LocalContext.current.getSharedPreferences("visual-web", 0)
    val feedback = LocalFeedback.current
    val error = stringResource(R.string.public_search_failed)
    val failed: () -> Unit = { feedback?.show(error, error = true) }
    val images = app.visuals.images && app.visuals.mode != VisualMode.Simple
    val title = stringResource(R.string.search_settings_title)
    var detail by remember { mutableStateOf(false) }
    SettingsCard {
        SettingsRow(title, stringResource(R.string.module_search_short) + " · " + stringResource(R.string.module_builtin),
            divider = false, leading = { ModuleIcon(R.drawable.dsw_globe_outline) },
            onClick = if (settings.enabled) ({ detail = !detail }) else null) {
            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                if (settings.enabled) DIcon(if (detail) R.drawable.dsw_chevron_up_outline else R.drawable.dsw_chevron_down_outline,
                    Modifier.padding(end = 6.dp), size = 15.dp, tint = Dsh.colors.labelSecondary)
                DSwitch(settings.enabled, { vm.setEnabled(it, failed) }, enabled = !vm.busy)
            }
        }
        if (settings.enabled && detail) {
            SettingsRow(stringResource(R.string.public_search_images),
                if (app.visuals.mode == VisualMode.Simple) stringResource(R.string.public_search_simple) else null,
                trailing = { DSwitch(images, { vm.save({ main.setSearchImages(it) }, failed) },
                    enabled = !vm.busy && app.visuals.mode != VisualMode.Simple) })
            if (images) {
                val modes = listOf("smart", "deep", "360", "openverse", "inat")
                var mode by remember { mutableStateOf(web.getString("mode", "smart")) }
                val labels = listOf(stringResource(R.string.vr_smart), stringResource(R.string.public_search_deep), "360", "Openverse", "iNat")
                var choosing by remember { mutableStateOf(false) }
                SettingsRow(stringResource(R.string.public_search_options), onClick = { choosing = true }) {
                    Text(labels[modes.indexOf(mode).coerceAtLeast(0)], style = DshType.s14m, color = Dsh.colors.info)
                }
                if (choosing) DDialog({ choosing = false }, stringResource(R.string.public_search_options), buttons = {
                    DButton(stringResource(R.string.cancel), { choosing = false }, variant = BtnVariant.Ghost)
                }) {
                    labels.forEachIndexed { index, label ->
                        MenuItem(label, {
                            choosing = false
                            vm.save({
                                if (withContext(Dispatchers.IO) { web.edit().putString("mode", modes[index]).commit() }) mode = modes[index]
                                else failed()
                            }, failed)
                        }, selected = mode == modes[index])
                    }
                }
            }
            for ((key, label) in listOf("capture" to R.string.public_search_capture, "refs" to R.string.public_search_refs)) {
                var enabled by remember(key) { mutableStateOf(web.getBoolean(key, true)) }
                SettingsRow(stringResource(label), trailing = { DSwitch(enabled, { next ->
                    vm.save({
                        if (withContext(Dispatchers.IO) { web.edit().putBoolean(key, next).commit() }) enabled = next
                        else failed()
                    }, failed)
                }, !vm.busy) })
            }
        }
    }
}
