package io.github.jackwener.dsh.feature.conversation

import androidx.compose.foundation.layout.*
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.data.SubagentMode
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.Segmented
import io.github.jackwener.dsh.feature.settings.rememberSettingHint

@Composable
internal fun DelegationControls(mode: SubagentMode, limit: Int, vm: HomeViewModel) {
    val context = LocalContext.current
    val hint = rememberSettingHint()
    var busy by remember { mutableStateOf(false) }
    fun save(next: SubagentMode? = null, count: Int? = null, message: String) {
        if (busy) return
        if (next == mode || count == limit) { hint(message); return }
        busy = true
        vm.updateDelegation(next, count) { synced ->
            busy = false
            hint(when (synced) {
                true -> message
                false -> context.getString(R.string.delegate_pending)
                null -> context.getString(R.string.delegate_failed)
            })
        }
    }
    WorkCard {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(stringResource(R.string.delegate_mode), style = DshType.xs13m, color = workInk)
            Segmented(listOf(stringResource(R.string.delegate_off), stringResource(R.string.delegate_smart)),
                if (mode == SubagentMode.Smart) 1 else 0, { index ->
                    save(next = if (index == 1) SubagentMode.Smart else SubagentMode.Off,
                        message = context.getString(if (index == 1) R.string.delegate_smart_hint else R.string.delegate_off_hint))
                })
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.delegate_limit), Modifier.weight(1f), style = DshType.xs13m, color = workInk)
                @Composable fun Step(delta: Int, label: Int) {
                    val description = stringResource(label)
                    val n = limit + delta
                    IconButton(onClick = { save(count = n, message = context.getString(R.string.delegate_limit_hint, n)) },
                        enabled = !busy && n in 1..8, modifier = Modifier.semantics { contentDescription = description }) {
                        Text(if (delta < 0) "−" else "+", style = DshType.base16m)
                    }
                }
                Step(-1, R.string.delegate_less)
                Text(limit.toString(), style = DshType.base16m, color = workInk)
                Step(1, R.string.delegate_more)
            }
        }
    }
}
