package io.github.jackwener.dsh.feature.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.*
import io.github.jackwener.dsh.core.provider.*

internal fun ModelLimits.withRuntimeWindow(window: Long?) = copy(contextWindow = window, maxTokens = null, compactionPercent = null)

@Composable
internal fun ModelWindow(limit: ModelLimits?) {
    val resolved = ThirdParty.resolve(limit, null, null)
    Column(horizontalAlignment = Alignment.End) {
        Text(Fmt.tokens(resolved.contextWindow), style = DshType.xs13m, color = Dsh.colors.labelPrimary)
        Text(stringResource(when (resolved.contextSource) {
            LimitSource.MANUAL -> R.string.svc_manual
            LimitSource.DETECTED -> R.string.svc_detected
            else -> R.string.svc_default
        }), style = DshType.xxs12, color = Dsh.colors.labelSecondary)
    }
}

@Composable
internal fun ModelMarks(tags: List<ServiceAbility>, limit: ModelLimits?, compact: Boolean = false) {
    var show by remember { mutableStateOf<ServiceAbility?>(null) }
    val c = Dsh.colors
    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        tags.forEach { tag ->
            val tone = when (tag) {
                ServiceAbility.Chat -> c.info
                ServiceAbility.Vision -> c.kindTools
                ServiceAbility.Image -> serviceGreen
                ServiceAbility.Video -> c.warnLabel
                ServiceAbility.Search -> c.business
                ServiceAbility.Tools -> if (c.isDark) c.kindTools else androidx.compose.ui.graphics.Color(0xFF686BB6)
            }
            Box(Modifier.heightIn(min = 26.dp).pressable({ show = tag }, Radius.md), contentAlignment = Alignment.Center) {
                Row(Modifier.background(tone.copy(if (compact) 0f else .115f), androidx.compose.foundation.shape.RoundedCornerShape(6.dp))
                    .padding(horizontal = if (compact) 1.dp else 5.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                    DIcon(tag.icon, size = 13.dp, tint = tone, contentDescription = stringResource(tag.label))
                    if (!compact) Text(stringResource(tag.label), style = DshType.xxs12m, color = tone)
                }
            }
        }
    }
    show?.let { tag -> ServiceSheet(stringResource(tag.label), { show = null }) {
        Text(stringResource(when {
            tag == ServiceAbility.Vision && limit?.images != null -> R.string.svc_manual
            tag == ServiceAbility.Vision && limit?.detectedImages != null -> R.string.svc_detected
            else -> R.string.svc_known
        }), Modifier.padding(12.dp), style = DshType.s14, color = c.labelSecondary)
    } }
}

@Composable
internal fun WindowPresets(value: String, change: (String) -> Unit) {
    val presets = listOf("", "272000", "500000", "1000000")
    ChoiceStrip(listOf(stringResource(R.string.svc_auto), "272K", "500K", "1M"), presets.indexOf(value),
        Modifier.fillMaxWidth(), compact = true) { change(presets[it]) }
}

@Composable
internal fun WindowBatch(chats: List<String>, enabled: Set<String>, filtered: Set<String>, close: () -> Unit,
    apply: (List<String>, Long?) -> Unit) {
    var scope by remember { mutableIntStateOf(0) }
    var value by remember { mutableStateOf("272000") }
    val ids = chats.filter { when (scope) { 1 -> it in enabled; 2 -> it in filtered; else -> true } }
    val parsed = parseTokenInput(value)
    val invalid = parsed.isFailure || parsed.getOrNull()?.let { it !in ThirdParty.MIN_CONTEXT_WINDOW..ThirdParty.MAX_CONTEXT_WINDOW } == true
    ServiceSheet(stringResource(R.string.svc_quick), close) {
        Column(Modifier.padding(horizontal = 8.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            listOf(R.string.svc_all, R.string.svc_active, R.string.svc_filtered).forEachIndexed { i, label ->
                SettingsRow(stringResource(label), divider = false, onClick = { scope = i }, trailing = {
                    if (scope == i) DIcon(R.drawable.dsw_check_outline, tint = Dsh.colors.selectionAccent)
                })
            }
            WindowPresets(value) { value = it }
            SettingsField(value, { value = it }, stringResource(R.string.prov_context_window), keyboardType = KeyboardType.Number,
                isError = invalid, placeholder = stringResource(R.string.svc_auto))
            Text(stringResource(R.string.svc_apply, ids.size), style = DshType.xs13, color = Dsh.colors.labelSecondary)
            DButton(stringResource(R.string.magpie_apply_models), { apply(ids, parsed.getOrNull()) }, Modifier.fillMaxWidth(), enabled = ids.isNotEmpty() && !invalid)
        }
    }
}

@Composable
internal fun PreviewModel(id: String, active: Boolean, tags: List<ServiceAbility>, limit: ModelLimits?, open: () -> Unit) {
    val c = Dsh.colors
    HDivider(Modifier.padding(horizontal = 14.dp))
    Row(Modifier.fillMaxWidth().heightIn(min = 45.dp).pressable(open).padding(horizontal = 14.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        ServiceDot(if (active) serviceBlue else c.labelTertiary)
        Text(id, Modifier.weight(1f), style = DshType.xs13m, color = if (active) serviceInk else serviceMuted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        ModelMarks(tags.take(3), limit, compact = true)
        if (ServiceAbility.Chat in tags) Text(Fmt.tokens(ThirdParty.resolve(limit,null,null).contextWindow), style = DshType.xxs12m, color = serviceMuted)
        DIcon(R.drawable.dsw_chevron_right_outline, size = 13.dp, tint = c.labelTertiary)
    }
}
