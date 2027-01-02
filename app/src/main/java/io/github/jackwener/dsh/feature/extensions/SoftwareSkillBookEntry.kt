package io.github.jackwener.dsh.feature.extensions

import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.ViewModel
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.jackwener.dsh.core.designsystem.BtnVariant
import io.github.jackwener.dsh.core.designsystem.ChoiceStrip
import io.github.jackwener.dsh.core.designsystem.DButton
import io.github.jackwener.dsh.core.designsystem.DDialog
import io.github.jackwener.dsh.core.designsystem.DIcon
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.Fmt
import io.github.jackwener.dsh.core.designsystem.NamedSwitch
import io.github.jackwener.dsh.core.designsystem.SettingsCard
import io.github.jackwener.dsh.core.designsystem.SettingsGroupTitle
import io.github.jackwener.dsh.core.designsystem.SettingsRow
import io.github.jackwener.dsh.core.engine.EngineState
import io.github.jackwener.dsh.core.engine.LinuxRuntimeInstaller
import io.github.jackwener.dsh.core.extensions.SkillInfo
import io.github.jackwener.dsh.core.extensions.SkillOrigin
import io.github.jackwener.dsh.core.skills.BROWSER
import io.github.jackwener.dsh.core.skills.SoftwareSkillBook
import io.github.jackwener.dsh.core.skills.SUGARDIVE_SKILL
import io.github.jackwener.dsh.core.skills.TROUBLESHOOTING_SKILL
import io.github.jackwener.dsh.feature.settings.SettingsPage
import io.github.jackwener.dsh.R
import java.io.File
import java.nio.file.Files
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

@HiltViewModel
internal class SoftwareSkillBookViewModel @Inject constructor(val book: SoftwareSkillBook, @ApplicationContext private val context: Context) : ViewModel() {
    data class Saved(val key: String, val brief: String, val usage: String)

    suspend fun savedTools(): List<Saved> = withContext(Dispatchers.IO) {
        val root = LinuxRuntimeInstaller.installedRoot(context) ?: return@withContext emptyList()
        val base = File(root, "opt/sugardot-tools")
        val key = Regex("[a-z0-9][a-z0-9._+-]{0,63}")
        fun children(dir: File) = dir.listFiles().orEmpty().filter {
            key.matches(it.name) && !Files.isSymbolicLink(it.toPath()) && it.isDirectory
        }
        if (base.canonicalFile != File(root.canonicalFile, "opt/sugardot-tools")) return@withContext emptyList()
        children(base).flatMap { tool -> children(tool).mapNotNull { version ->
            runCatching {
                val file = File(version, "skill.json")
                require(!Files.isSymbolicLink(file.toPath()) && file.isFile && file.length() <= 16384)
                val data = JSONObject(file.readText())
                require(data.getString("id") == tool.name && data.getString("version") == version.name)
                Saved("${tool.name} · ${version.name}", data.getString("brief").take(64), data.getString("usage").take(800))
            }.getOrNull()
        } }.sortedBy { it.key }
    }
}

private data class SkillCopy(
    val id: String,
    @StringRes val title: Int,
    @StringRes val trigger: Int,
    @StringRes val body: Int,
)

private val skillCopies = listOf(
    SkillCopy("multi-app-connectivity", R.string.multi_app_title, R.string.multi_app_skill_trigger, R.string.multi_app_skill_body),
    SkillCopy(SUGARDIVE_SKILL, R.string.software_skill_sugardive_title, R.string.software_skill_sugardive_trigger,
        R.string.software_skill_sugardive_body),
    SkillCopy("dive-dialogue", R.string.dive_skill_dialogue, R.string.dive_skill_trigger, R.string.dive_skill_dialogue_body),
    SkillCopy("dive-guidance", R.string.dive_skill_guidance, R.string.dive_skill_trigger, R.string.dive_skill_guidance_body),
    SkillCopy("dive-control", R.string.dive_skill_control, R.string.dive_skill_trigger, R.string.dive_skill_control_body),
    SkillCopy(TROUBLESHOOTING_SKILL, R.string.software_skill_troubleshooting_title, R.string.software_skill_troubleshooting_trigger,
        R.string.software_skill_troubleshooting_body),
    SkillCopy(io.github.jackwener.dsh.core.skills.GIT_SKILL, R.string.git_skill_title, R.string.git_skill_trigger, R.string.git_skill_body),
    SkillCopy(io.github.jackwener.dsh.core.skills.GITHUB_SKILL, R.string.github_skill_title, R.string.github_skill_trigger, R.string.github_skill_body),
    SkillCopy("development", R.string.development_skill_title, R.string.developer_skills_hint, R.string.developer_skills_body),
    SkillCopy(BROWSER, R.string.software_skill_browser_guide_title, R.string.software_skill_browser_trigger, R.string.software_skill_browser_guide_body),
    SkillCopy("browser-download", R.string.software_skill_download_title, R.string.software_skill_download_trigger, R.string.software_skill_download_body),
    SkillCopy("browser-network", R.string.software_skill_network_title, R.string.software_skill_network_trigger, R.string.software_skill_network_body),
    SkillCopy("file-export", R.string.software_skill_export_title, R.string.software_skill_export_trigger, R.string.software_skill_export_body),
    SkillCopy("user-handoff", R.string.software_skill_handoff_title, R.string.software_skill_handoff_trigger, R.string.software_skill_handoff_body),
)

private val featureGuides = listOf(
    R.string.memory_recall_guide_title to R.string.memory_recall_guide_body,
    R.string.sugar_dev_title to R.string.sugar_dev_help,
    R.string.software_skill_setup_help_title to R.string.software_skill_setup_help,
    R.string.software_skill_privacy_help_title to R.string.software_skill_privacy_help,
    R.string.software_skill_download_guide_title to R.string.software_skill_download_guide_body,
    R.string.software_skill_search_guide_title to R.string.software_skill_search_guide_body,
)

private val builtInCopy = mapOf(
    "skill-creator" to (R.string.software_skill_create_skill to R.string.software_skill_create_skill_detail),
    "plugin-creator" to (R.string.software_skill_create_plugin to R.string.software_skill_create_plugin_detail),
    "magpie-plugin-creator" to (R.string.software_skill_magpie_plugin to R.string.software_skill_magpie_plugin_detail),
    "extension-manager" to (R.string.software_skill_manage_extensions to R.string.software_skill_manage_extensions_detail),
    "sugardot-canvas" to (R.string.software_skill_canvas to R.string.software_skill_canvas_detail),
    "sugardot-inline-visual" to (R.string.software_skill_visual to R.string.software_skill_visual_detail),
)

internal fun matchesSkillBook(context: Context, builtins: List<SkillInfo>, matches: (String) -> Boolean): Boolean {
    val title = context.getString(R.string.software_skill_book_title)
    fun hit(text: String) = matches("$title 内置 技能 builtin $text".lowercase())
    return hit(context.getString(R.string.software_skill_book_summary)) || builtins.any { skill ->
        val label = builtInCopy[skill.name]?.let { context.getString(it.first) }.orEmpty()
        hit("${skill.name} $label ${skill.description}")
    } || skillCopies.any { hit("${it.id} ${context.getString(it.title)}") } || featureGuides.any { hit(context.getString(it.first)) }
}

@Composable
internal fun SoftwareSkillBookEntry(vm: SoftwareSkillBookViewModel, enabled: Boolean, open: () -> Unit) {
    val title = stringResource(R.string.software_skill_book_title)
    InstalledRow(title, R.drawable.ext_book, onDetails = open) {
        NamedSwitch(title, enabled, change = vm.book::setGuidanceEnabled)
    }
}

@Composable
internal fun SoftwareSkillBookPage(
    onBack: () -> Unit,
    extensions: ExtensionsViewModel = hiltViewModel(),
    vm: SoftwareSkillBookViewModel = hiltViewModel(),
) {
    var tab by rememberSaveable { mutableStateOf(0) }
    val engine by extensions.engineState.collectAsStateWithLifecycle()
    LaunchedEffect(extensions) { extensions.openOnce() }
    LaunchedEffect(engine) {
        if (engine == EngineState.Ready && extensions.skills.skills.value == null) extensions.skills.load()
    }
    SettingsPage(stringResource(R.string.software_skill_book_title), onBack,
        scroll = key(tab) { rememberScrollState() },
        header = {
            ChoiceStrip(listOf(stringResource(R.string.software_skill_tab_skills),
                stringResource(R.string.software_skill_tab_guides), stringResource(R.string.software_skill_tab_history)),
                tab, Modifier.fillMaxWidth().padding(horizontal = 16.dp), role = Role.Tab, onSelect = { tab = it })
        }) {
        when (tab) {
            0 -> BookSkills(extensions, vm)
            1 -> {
                SettingsGroupTitle(stringResource(R.string.software_skill_feature_guides))
                SettingsCard {
                    featureGuides.forEachIndexed { index, (heading, body) ->
                        BookRow(stringResource(heading), stringResource(body), divider = index > 0)
                    }
                }
            }
            2 -> BookHistory(vm.book)
        }
    }
}

@Composable
private fun BookSkills(extensions: ExtensionsViewModel, vm: SoftwareSkillBookViewModel) {
    val skills by extensions.skills.skills.collectAsStateWithLifecycle()
    val builtins = skills.orEmpty().filter { it.origin == SkillOrigin.BUILTIN }.distinctBy { it.name }
    val saved by produceState(emptyList<SoftwareSkillBookViewModel.Saved>(), vm) { value = vm.savedTools() }
    val enabled by vm.book.enabled.collectAsStateWithLifecycle()
    val disabled by vm.book.disabled.collectAsStateWithLifecycle()
    if (builtins.isNotEmpty()) {
        SettingsGroupTitle(stringResource(R.string.software_skill_readonly))
        SettingsCard {
            builtins.forEachIndexed { index, skill ->
                val copy = builtInCopy[skill.name]
                BookRow(copy?.let { stringResource(it.first) } ?: skill.name,
                    copy?.let { stringResource(it.second) } ?: skill.description, divider = index > 0)
            }
        }
    }
    if (saved.isNotEmpty()) {
        SettingsGroupTitle(stringResource(R.string.saved_linux_tools))
        SettingsCard {
            saved.forEachIndexed { index, item ->
                BookRow(item.key, item.usage, divider = index > 0, hint = item.brief)
            }
        }
    }
    SettingsGroupTitle(stringResource(R.string.software_skill_optional_guides))
    SettingsCard {
        skillCopies.forEachIndexed { index, skill ->
            val name = stringResource(skill.title)
            BookRow(name, stringResource(skill.body), divider = index > 0, hint = stringResource(skill.trigger)) {
                NamedSwitch(stringResource(R.string.software_skill_switch, name), skill.id !in disabled,
                    enabled = enabled) { vm.book.setEnabled(skill.id, it) }
            }
        }
    }
}

@Composable
private fun BookHistory(book: SoftwareSkillBook) {
    val recent by book.recent.collectAsStateWithLifecycle()
    val knownLoads = recent.mapNotNull { load -> skillCopies.firstOrNull { it.id == load.id }?.let { it to load } }
    SettingsGroupTitle(stringResource(R.string.software_skill_recent_title))
    SettingsCard {
        if (knownLoads.isEmpty()) {
            SettingsRow(stringResource(R.string.software_skill_recent_empty), divider = false)
        }
        knownLoads.forEachIndexed { index, (skill, load) ->
            val reason = when (load.reason) {
                "download_unsupported", "first:browser_download", "first:jian_download_status", "download_not_available", "jian_download_unavailable" -> stringResource(R.string.software_skill_reason_download)
                "browser_navigation_timeout", "browser_wait_timeout" -> stringResource(R.string.software_skill_reason_timeout)
                "timeout" -> stringResource(if (skill.id == "browser-network") R.string.software_skill_reason_timeout else R.string.software_skill_reason_tool_timeout)
                "invalid_args" -> stringResource(R.string.software_skill_reason_invalid_args)
                "result_unknown" -> stringResource(R.string.software_skill_reason_unknown)
                "no_effect", "loop_guard" -> stringResource(R.string.software_skill_reason_no_progress)
                "agent_folder_not_authorized" -> stringResource(R.string.software_skill_reason_export)
                "first:file_export_to_agent", "first:file_move_to_agent" -> stringResource(R.string.software_skill_reason_before_export)
                else -> stringResource(skill.trigger)
            }
            BookRow(stringResource(skill.title), stringResource(skill.body), divider = index > 0,
                subtitle = Fmt.dateTime(load.epochMillis), hint = reason)
        }
    }
}

@Composable
private fun BookRow(
    title: String, body: String, divider: Boolean, subtitle: String? = null, hint: String? = null,
    trailing: @Composable () -> Unit = { DIcon(R.drawable.dsw_chevron_right_outline, tint = Dsh.colors.labelSecondary) },
) {
    var open by rememberSaveable(title) { mutableStateOf(false) }
    SettingsRow(title, subtitle, onClick = { open = true }, divider = divider, trailing = trailing)
    if (open) {
        val close = { open = false }
        DDialog(close, title, buttons = {
            DButton(stringResource(R.string.close), close, variant = BtnVariant.Outline)
        }) {
            hint?.let { Text(it, style = DshType.xs13, color = Dsh.colors.labelSecondary) }
            Text(body, style = DshType.s14, color = Dsh.colors.labelPrimary)
        }
    }
}
