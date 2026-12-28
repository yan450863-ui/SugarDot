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
import javax.inject.Inject

@HiltViewModel
internal class SearchSettingsViewModel @Inject constructor(private val repository: SearchRepository) : ViewModel() {
    val settings = repository.settings
    var busy by mutableStateOf(false)
        private set
    var failed by mutableStateOf(false)
        private set

    fun setEnabled(enabled: Boolean) {
        if (busy) return
        busy = true
        failed = false
        viewModelScope.launch {
            try { repository.setEnabled(enabled) }
            catch (_: java.io.IOException) { failed = true }
            finally { busy = false }
        }
    }
}

@Composable
internal fun BuiltinSearchCard() {
    val vm: SearchSettingsViewModel = hiltViewModel()
    val main: SettingsViewModel = hiltViewModel()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val app by main.settings.collectAsStateWithLifecycle()
    val web = LocalContext.current.getSharedPreferences("visual-web", 0)
    val images = app.visuals.images && app.visuals.mode != VisualMode.Simple
    var detail by remember { mutableStateOf(false) }
    SettingsCard {
        SettingsRow(stringResource(R.string.search_settings_title), stringResource(R.string.public_search_summary), divider = false) {
            DSwitch(settings.enabled, vm::setEnabled, enabled = !vm.busy)
        }
        if (vm.failed) Text(stringResource(R.string.public_search_failed), Modifier.padding(12.dp), color = Dsh.colors.error)
        if (settings.enabled) {
            SettingsRow(stringResource(R.string.public_search_images), stringResource(
                if (app.visuals.mode == VisualMode.Simple) R.string.public_search_simple else R.string.public_search_sources),
                trailing = { DSwitch(images, { main.setVisuals(images = it) }, enabled = app.visuals.mode != VisualMode.Simple) })
            SettingsRow(stringResource(R.string.public_search_options), onClick = { detail = !detail }, trailing = {
                DIcon(if (detail) R.drawable.dsw_chevron_down_outline else R.drawable.dsw_chevron_right_outline, size = 16.dp, tint = Dsh.colors.labelSecondary)
            })
            if (detail) {
                if (images) {
                    val modes = listOf("smart", "deep", "360", "openverse", "inat")
                    var mode by remember { mutableStateOf(web.getString("mode", "smart")) }
                    Column(Modifier.fillMaxWidth().padding(12.dp)) {
                        val labels = listOf(stringResource(R.string.vr_smart), stringResource(R.string.public_search_deep), "360", "Openverse", "iNat")
                        labels.forEachIndexed { index, label ->
                            MenuItem(label, {
                                mode = modes[index]
                                web.edit().putString("mode", mode).apply()
                            }, selected = mode == modes[index])
                        }
                    }
                }
                for ((key, label) in listOf("capture" to R.string.public_search_capture, "refs" to R.string.public_search_refs)) {
                    var enabled by remember(key) { mutableStateOf(web.getBoolean(key, true)) }
                    SettingsRow(stringResource(label), trailing = { DSwitch(enabled, {
                        enabled = it
                        web.edit().putBoolean(key, it).apply()
                    }) })
                }
            }
        }
    }
}
