package io.github.jackwener.dsh.feature.settings

import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.DSwitch
import io.github.jackwener.dsh.core.designsystem.SettingsCard
import io.github.jackwener.dsh.core.designsystem.SettingsRow
import io.github.jackwener.dsh.core.engine.MainMemory

@Composable
internal fun MainMemorySetting() {
    val context = LocalContext.current
    if (!MainMemory.available(context)) return
    var enabled by remember(context) { mutableStateOf(MainMemory.enabled(context)) }
    SettingsCard(Modifier.padding(top = 12.dp)) {
        SettingsRow(stringResource(R.string.main_memory), stringResource(R.string.main_memory_desc), divider = false) {
            DSwitch(enabled, { value ->
                if (runCatching { MainMemory.setEnabled(context, value) }.isSuccess) enabled = value
            })
        }
    }
}
