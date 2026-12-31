package io.github.jackwener.dsh.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.DSwitch
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.SettingsCard
import io.github.jackwener.dsh.core.designsystem.SettingsRow
import io.github.jackwener.dsh.feature.conversation.BackgroundTaskRow
import io.github.jackwener.dsh.feature.conversation.DownloadDialogs
import io.github.jackwener.dsh.feature.conversation.HomeViewModel
import kotlinx.coroutines.launch

@Composable
internal fun DownloadCenter(home: HomeViewModel) {
    val downloads = home.downloads
    val tasks by downloads.tasks.collectAsStateWithLifecycle()
    val preferJian by downloads.preferJian.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var openId by rememberSaveable { mutableStateOf<String?>(null) }
    var inspectId by rememberSaveable { mutableStateOf<String?>(null) }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            SettingsCard {
                SettingsRow(stringResource(R.string.download_center_prefer_jian),
                    description = if (preferJian) null else stringResource(R.string.download_center_builtin),
                    divider = false, trailing = { DSwitch(preferJian, downloads::setPreferJian) })
            }
        }
        if (tasks.isEmpty()) item {
            Text(stringResource(R.string.download_center_empty), Modifier.fillMaxWidth().padding(vertical = 32.dp),
                textAlign = TextAlign.Center, color = Dsh.colors.labelSecondary)
        }
        items(tasks, key = { it.id }) { task ->
            BackgroundTaskRow(task, focused = false, onOpen = { openId = task.id },
                onRetry = { scope.launch { downloads.retry(task.id) } }, onInspect = { inspectId = task.id })
        }
    }
    DownloadDialogs(home, tasks, openId, inspectId) {
        openId = null
        inspectId = null
    }
}
