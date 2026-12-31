package io.github.jackwener.dsh.feature.settings

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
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
import io.github.jackwener.dsh.core.designsystem.ChoiceStrip
import io.github.jackwener.dsh.core.designsystem.HDivider

import io.github.jackwener.dsh.core.ecosystem.DownloadPhase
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



    val list = rememberLazyListState()
    var selected by rememberSaveable { mutableStateOf(0) }
    val groups = listOf(tasks, tasks.filter { it.phase == DownloadPhase.Complete },
        tasks.filter { it.pending }, tasks.filter { it.phase == DownloadPhase.Failed })
    val visible = groups[selected]
    SettingsCard {
        SettingsRow(stringResource(R.string.download_center_prefer_jian), divider = false, trailing = {
            DSwitch(preferJian, downloads::setPreferJian)

        })
    }
    Spacer(Modifier.height(12.dp))
    SettingsCard {
        ChoiceStrip(listOf(R.string.ms_all, R.string.download_center_done, R.string.background_download_running,
            R.string.download_center_failed).map { stringResource(it) }, selected, Modifier.fillMaxWidth(),
            tabs = true, compact = true, weights = listOf(.85f, 1f, 1f, 1.2f),
            badge = { groups[it].size.toString() }) {
            selected = it
            list.requestScrollToItem(0)
        }
        HDivider()
        LazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = PaddingValues(bottom = 20.dp)) {
            if (visible.isEmpty()) item {
                Text(stringResource(R.string.download_center_empty), Modifier.fillMaxWidth().padding(vertical = 32.dp),
                    textAlign = TextAlign.Center, color = Dsh.colors.labelSecondary)
            }
            itemsIndexed(visible, key = { _, task -> task.id }) { index, task ->
                if (index > 0) HDivider(Modifier.padding(start = 56.dp, end = 12.dp))
                BackgroundTaskRow(task, focused = false, onOpen = { openId = task.id },
                    onRetry = { scope.launch { downloads.retry(task.id) } }, onInspect = { inspectId = task.id })
            }
        }
    }
    DownloadDialogs(home, tasks, openId, inspectId) {
        openId = null
        inspectId = null
    }
}
