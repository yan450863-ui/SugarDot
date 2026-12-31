package io.github.jackwener.dsh.feature.settings

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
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
internal fun BuiltinSearchCard(initiallyExpanded: Boolean = true) {
    val vm: SearchSettingsViewModel = hiltViewModel()
    val main: SettingsViewModel = hiltViewModel()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val app by main.settings.collectAsStateWithLifecycle()
    val web = LocalContext.current.getSharedPreferences("visual-web", 0)
    var failed by remember { mutableStateOf(false) }
    val feedback = rememberFeedback()
    val failureMessage = stringResource(R.string.public_search_failed)
    fun failure() {
        failed = true
        feedback.show(failureMessage, error = true)
    }
    fun save(action: suspend () -> Unit) {
        failed = false
        vm.save(action, ::failure)
    }
    val images = app.visuals.images && app.visuals.mode != VisualMode.Simple
    val title = stringResource(R.string.search_settings_title)
    var detail by rememberSaveable { mutableStateOf(initiallyExpanded) }
    SettingsCard {
        SettingsRow(title, stringResource(R.string.module_builtin),
            divider = false, leading = { ModuleIcon(R.drawable.dsw_globe_outline) },
            onClick = if (settings.enabled) ({ detail = !detail }) else null) {
            if (settings.enabled) Chevron(open = detail)
            NamedSwitch(title, settings.enabled, enabled = !vm.busy) { next ->
                failed = false
                vm.setEnabled(next, ::failure)
            }
        }
        if (failed) Text(stringResource(R.string.public_search_failed), Modifier.padding(horizontal = 18.dp, vertical = 8.dp),
            style = DshType.xs13, color = Dsh.colors.error)
        if (settings.enabled && detail) {
            val imagesTitle = stringResource(R.string.public_search_images)
            SettingsRow(imagesTitle, if (app.visuals.mode == VisualMode.Simple) stringResource(R.string.public_search_simple) else null) {
                NamedSwitch(imagesTitle, images, !vm.busy && app.visuals.mode != VisualMode.Simple) { next ->
                    save { main.setSearchImages(next) }
                }
            }
            if (images) {
                val modes = listOf("smart", "deep", "360", "openverse", "inat")
                var mode by remember { mutableStateOf(web.getString("mode", "smart")) }
                val labels = listOf(stringResource(R.string.vr_smart), stringResource(R.string.public_search_deep), "360", "Openverse", "iNat")
                HDivider(Modifier.padding(start = 18.dp))
                SettingsChoice(R.string.public_search_options, stringResource(R.string.public_search_options), null,
                    labels, modes.indexOf(mode).coerceAtLeast(0), enabled = !vm.busy) { index ->
                    save {
                        if (withContext(Dispatchers.IO) { web.edit().putString("mode", modes[index]).commit() }) mode = modes[index]
                        else failure()
                    }
                }
            }
            for ((key, label) in listOf("capture" to R.string.public_search_capture, "refs" to R.string.public_search_refs)) {
                var enabled by remember(key) { mutableStateOf(web.getBoolean(key, true)) }
                val name = stringResource(label)
                SettingsRow(name) {
                    NamedSwitch(name, enabled, !vm.busy) { next ->
                        save {
                            if (withContext(Dispatchers.IO) { web.edit().putBoolean(key, next).commit() }) enabled = next
                            else failure()
                        }
                    }
                }
            }
        }
    }
}
