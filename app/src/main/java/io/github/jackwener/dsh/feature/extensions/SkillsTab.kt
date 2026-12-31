package io.github.jackwener.dsh.feature.extensions

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import io.github.jackwener.dsh.core.designsystem.DInput
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.BtnVariant
import io.github.jackwener.dsh.core.designsystem.DButton
import io.github.jackwener.dsh.core.designsystem.DCheckbox
import io.github.jackwener.dsh.core.designsystem.DDialog
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.HDivider
import io.github.jackwener.dsh.core.designsystem.Segmented
import io.github.jackwener.dsh.core.designsystem.Spinner
import io.github.jackwener.dsh.core.extensions.ExtText
import io.github.jackwener.dsh.core.extensions.SkillInfo
import io.github.jackwener.dsh.core.extensions.SkillOrigin

@Composable
internal fun skillLine(s: SkillInfo): String? = listOfNotNull(
    s.description.takeIf { it.isNotBlank() },
    s.scripts.takeIf { it.isNotEmpty() }?.let { stringResource(R.string.ext_skills_scripts, it.joinToString(", ")) },
).joinToString("\n").ifEmpty { null }

@Composable
internal fun originLabel(s: SkillInfo): String = when (s.origin) {
    SkillOrigin.PLUGIN -> stringResource(R.string.ext_skills_from_plugin, s.plugin ?: "?")
    SkillOrigin.IMPORTED, SkillOrigin.DISABLED -> stringResource(R.string.ext_skills_imported)
    SkillOrigin.AGENTS -> stringResource(R.string.ext_skills_agents)
    else -> stringResource(R.string.ext_skills_builtin)
}

/** Preview of what an import would add: tick which, choose 覆盖 / 跳过 in place for same-name ones. */
@Composable
internal fun SkillImportDialog(vm: ExtensionsViewModel) {
    val c = Dsh.colors
    val context = LocalContext.current
    val imp by vm.skills.import.collectAsStateWithLifecycle()
    val i = imp ?: return
    val p = i.preview
    val chosen = vm.skills.chosen(i)
    var link by remember(i.retryLink) { mutableStateOf(i.retryLink.orEmpty()) }
    DDialog({ vm.skills.closeImport() }, stringResource(R.string.ext_skills_import), buttons = {
        DButton(stringResource(R.string.close), { vm.skills.closeImport() }, variant = BtnVariant.Outline)
        if (i.retryLink != null) DButton(stringResource(R.string.retry), { vm.skills.preview(link.trim()) }, enabled = link.isNotBlank())
        if (p != null && i.done == null) DButton(stringResource(R.string.ext_skills_do_import, chosen.size), { vm.skills.confirm() }, enabled = chosen.isNotEmpty() && !i.loading)
    }) {
        when {
            i.loading -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Spinner(14.dp); Text(stringResource(R.string.ext_inspecting), style = DshType.xs13, color = c.labelTertiary)
            }
            i.done != null -> if (i.done.isNotEmpty()) {
                Text(stringResource(R.string.ext_skills_done, i.done.joinToString(", ")), style = DshType.s14, color = c.positiveInk)
            } else if (i.error == null) Text(stringResource(R.string.ext_skills_empty), style = DshType.s14, color = c.labelSecondary)
            p != null -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.ext_skills_found, p.skills.size), style = DshType.xs13, color = c.labelSecondary)
                p.skills.forEachIndexed { index, s ->
                    if (index > 0) HDivider()
                    val checked = s.valid && s.name in i.selected
                    Column(Modifier.fillMaxWidth()) {
                        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                            .toggleable(checked, enabled = s.valid, role = Role.Checkbox, onValueChange = { vm.skills.toggle(s.name, it) }),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            DCheckbox(checked, null, enabled = s.valid)
                            Text(s.name, Modifier.weight(1f), style = DshType.s14m, color = if (s.valid) c.labelPrimary else c.labelTertiary)
                        }
                        val sub = when {
                            !s.valid -> s.error?.let { ExtText.error(context, it) } ?: (stringResource(R.string.err_skill_invalid) + (s.problem?.let { " ($it)" } ?: ""))
                            else -> listOfNotNull(s.description.take(120).ifEmpty { null },
                                s.scripts.takeIf { it.isNotEmpty() }?.let { stringResource(R.string.ext_skills_scripts, it.take(3).joinToString(", ")) }).joinToString("\n")
                        }
                        if (sub.isNotEmpty()) Text(sub, Modifier.padding(start = 24.dp), style = DshType.xxs12, color = if (s.valid) c.labelSecondary else c.warnLabel)
                        if (s.exists && checked) Column(Modifier.fillMaxWidth().padding(top = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(stringResource(R.string.ext_skills_exists), style = DshType.xxs12, color = c.warnLabel)
                            Segmented(listOf(stringResource(R.string.ext_skills_skip), stringResource(R.string.ext_skills_overwrite)), if (s.name in i.overwrite) 1 else 0,
                                { vm.skills.setOverwrite(s.name, it == 1) }, Modifier.fillMaxWidth(), compact = true)
                        }
                    }
                }
            }
        }
        if (i.retryLink != null) DInput(link, { link = it }, placeholder = stringResource(R.string.ext_skills_url_hint), singleLine = false)
        i.error?.let { Text(ExtText.error(context, it), style = DshType.xs13, color = c.error) }
    }
}
