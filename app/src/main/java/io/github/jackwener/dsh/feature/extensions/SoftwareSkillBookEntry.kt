package io.github.jackwener.dsh.feature.extensions

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.ui.Alignment
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.BtnVariant
import io.github.jackwener.dsh.core.designsystem.DButton
import io.github.jackwener.dsh.core.designsystem.DDialog
import io.github.jackwener.dsh.core.designsystem.DIcon
import io.github.jackwener.dsh.core.designsystem.DSwitch
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.Fmt
import io.github.jackwener.dsh.core.designsystem.HDivider
import io.github.jackwener.dsh.core.designsystem.Chevron
import io.github.jackwener.dsh.core.designsystem.SettingsCard
import io.github.jackwener.dsh.core.designsystem.SettingsGroupTitle
import io.github.jackwener.dsh.core.designsystem.SettingsRow
import io.github.jackwener.dsh.core.skills.BROWSER
import io.github.jackwener.dsh.core.skills.SUGARDIVE_SKILL
import io.github.jackwener.dsh.core.skills.SoftwareSkillBook
import io.github.jackwener.dsh.core.skills.TROUBLESHOOTING_SKILL
import javax.inject.Inject
import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.jackwener.dsh.core.engine.LinuxRuntimeInstaller
import androidx.compose.runtime.produceState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.file.Files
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

@Composable
internal fun SoftwareSkillBookEntry(vm: SoftwareSkillBookViewModel = hiltViewModel()) {
    var open by rememberSaveable { mutableStateOf(false) }
    var expanded by rememberSaveable { mutableStateOf<String?>(null) }
    val title = stringResource(R.string.software_skill_book_title)
    SettingsCard {
        SettingsRow(title, stringResource(R.string.software_skill_book_count, skillCopies.size + featureGuides.size),
            divider = false, onClick = { open = true }, trailing = {
                DIcon(R.drawable.dsw_chevron_right_outline, size = 14.dp, tint = Dsh.colors.labelTertiary)
            })
    }
    if (!open) return
    val saved by produceState(emptyList<SoftwareSkillBookViewModel.Saved>(), vm) { value = vm.savedTools() }
    val disabled by vm.book.disabled.collectAsStateWithLifecycle()
    val recent by vm.book.recent.collectAsStateWithLifecycle()
    val close = { open = false; expanded = null }
    DDialog(close, title, buttons = {
        DButton(stringResource(R.string.close), close, variant = BtnVariant.Outline)
    }) {
        Column(Modifier.fillMaxWidth()) {
            if (saved.isNotEmpty()) {
                SettingsGroupTitle(stringResource(R.string.saved_linux_tools))
                saved.forEachIndexed { index, item ->
                    SettingsRow(item.key, item.brief, divider = index > 0, onClick = {
                        expanded = if (expanded == item.key) null else item.key
                    }, trailing = { Chevron(open = expanded == item.key) })
                    if (expanded == item.key) Text(item.usage, Modifier.padding(14.dp),
                        style = DshType.s14, color = Dsh.colors.labelPrimary)
                }
            }
            SettingsGroupTitle(stringResource(R.string.software_skill_feature_guides))
            featureGuides.forEachIndexed { index, (heading, body) ->
                val id = "guide:$heading"
                SettingsRow(stringResource(heading), if (expanded == id) stringResource(body) else null,
                    onClick = { expanded = if (expanded == id) null else id }, divider = index > 0,
                    trailing = { Chevron(open = expanded == id) })
            }
        }
        Column {
            SettingsGroupTitle(stringResource(R.string.software_skill_optional_guides))
            skillCopies.forEachIndexed { index, skill ->
                val name = stringResource(skill.title)
                val trigger = stringResource(skill.trigger)
                if (index > 0) HDivider()
                SettingsRow(name, trigger, divider = false, onClick = {
                    expanded = if (expanded == skill.id) null else skill.id
                }, trailing = {
                    val switchLabel = stringResource(R.string.software_skill_switch, name)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Chevron(open = expanded == skill.id, modifier = Modifier.padding(end = 8.dp))
                        Column(Modifier.semantics { contentDescription = switchLabel }) {
                            DSwitch(skill.id !in disabled, { vm.book.setEnabled(skill.id, it) })
                        }
                    }
                })
                if (expanded == skill.id) {
                    Text(stringResource(skill.body), Modifier.padding(start = 14.dp, end = 14.dp, bottom = 12.dp),
                        style = DshType.s14, color = Dsh.colors.labelPrimary)
                }
            }
        }
        Column {
            SettingsGroupTitle(stringResource(R.string.software_skill_recent_title))
            val knownLoads = recent.sortedByDescending { it.epochMillis }.mapNotNull { load ->
                skillCopies.firstOrNull { it.id == load.id }?.let { it to load }
            }.take(12)
            if (knownLoads.isEmpty()) {
                Text(stringResource(R.string.software_skill_recent_empty), Modifier.padding(horizontal = 4.dp),
                    style = DshType.xs13, color = Dsh.colors.labelSecondary)
            }
            knownLoads.forEachIndexed { index, (skill, load) ->
                if (index > 0) HDivider()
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
                SettingsRow(stringResource(skill.title), "$reason\n${Fmt.dateTime(load.epochMillis)}", divider = false)
            }
        }
    }
}
