package io.github.jackwener.dsh.feature.settings

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.BtnSize
import io.github.jackwener.dsh.core.designsystem.BtnVariant
import io.github.jackwener.dsh.core.designsystem.DButton
import io.github.jackwener.dsh.core.designsystem.DDialog
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.SettingsCard
import io.github.jackwener.dsh.core.feedback.OptimizationDraft
import io.github.jackwener.dsh.core.feedback.OptimizationDraftStore
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@HiltViewModel
internal class OptimizationFeedbackViewModel @Inject constructor(val drafts: OptimizationDraftStore) : ViewModel()

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun OptimizationFeedbackSection(vm: OptimizationFeedbackViewModel = hiltViewModel()) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val colors = Dsh.colors
    var title by rememberSaveable { mutableStateOf("") }
    var body by rememberSaveable { mutableStateOf("") }
    var pending by remember { mutableStateOf<OptimizationDraft?>(null) }
    var replace by remember { mutableStateOf<OptimizationDraft?>(null) }
    var storeError by remember { mutableStateOf(false) }
    var openError by rememberSaveable { mutableStateOf(false) }
    var discarding by remember { mutableStateOf(false) }
    val draft = remember(title, body) { OptimizationDraft.from(title, body) }

    suspend fun refresh() {
        try {
            pending = vm.drafts.read()
            storeError = false
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            storeError = true
        }
    }

    fun useSuggestion(value: OptimizationDraft) {
        title = value.title
        body = value.body
        openError = false
    }
    LaunchedEffect(vm) { refresh() }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        pending?.let { suggestion ->
            SettingsCard {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                    Text(stringResource(R.string.optimization_model_draft), style = DshType.xs13m, color = colors.labelSecondary)
                    Text(suggestion.title, style = DshType.s14m)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        DButton(stringResource(R.string.optimization_use_draft), {
                            if (title.isBlank() && body.isBlank()) useSuggestion(suggestion) else replace = suggestion
                        }, size = BtnSize.Sm, enabled = !discarding)
                        DButton(stringResource(R.string.optimization_discard_draft), {
                            discarding = true
                            scope.launch {
                                try {
                                    vm.drafts.discard(suggestion)
                                    refresh()
                                } catch (error: CancellationException) {
                                    throw error
                                } catch (_: Exception) {
                                    storeError = true
                                } finally {
                                    discarding = false
                                }
                            }
                        }, size = BtnSize.Sm, variant = BtnVariant.Ghost, enabled = !discarding)
                    }
                }
            }
        }
        if (storeError) {
            Text(stringResource(R.string.optimization_draft_error), style = DshType.xs13, color = colors.error)
            DButton(stringResource(R.string.privacy_reload), { scope.launch { refresh() } },
                size = BtnSize.Sm, variant = BtnVariant.Outline)
        }
        SettingsCard {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                SettingsField(title, { title = it }, stringResource(R.string.optimization_title), Modifier.fillMaxWidth(),
                    isError = title.length > OptimizationDraft.MAX_TITLE)
                val bodyBytes = body.trim().toByteArray(Charsets.UTF_8).size
                SettingsField(body, { body = it }, stringResource(R.string.optimization_body), Modifier.fillMaxWidth(),
                    minLines = 4, maxLines = 8, isError = bodyBytes > OptimizationDraft.MAX_BODY_BYTES,
                    placeholder = stringResource(R.string.optimization_body_hint))
                if (draft == null && title.isNotBlank() && body.isNotBlank()) {
                    Text(stringResource(R.string.optimization_invalid), style = DshType.xs13, color = colors.error)
                }
                Text(stringResource(R.string.optimization_public_notice), style = DshType.xs13, color = colors.labelSecondary)
                if (openError) Text(stringResource(R.string.optimization_open_error), style = DshType.xs13, color = colors.error)
                DButton(stringResource(R.string.optimization_open_github), {
                    val ready = draft ?: return@DButton
                    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(ready.issueUrl())).addCategory(Intent.CATEGORY_BROWSABLE)
                    openError = runCatching { context.startActivity(intent) }.isFailure
                }, Modifier.align(Alignment.End), enabled = draft != null)
            }
        }
    }
    replace?.let { suggestion ->
        DDialog({ replace = null }, stringResource(R.string.optimization_replace_title), buttons = {
            DButton(stringResource(R.string.cancel), { replace = null }, variant = BtnVariant.Outline)
            DButton(stringResource(R.string.optimization_use_draft), { useSuggestion(suggestion); replace = null })
        }) {
            Text(stringResource(R.string.optimization_replace_body), style = DshType.s14)
        }
    }
}
