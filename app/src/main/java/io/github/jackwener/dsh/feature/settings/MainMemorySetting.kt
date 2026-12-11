package io.github.jackwener.dsh.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.BtnVariant
import io.github.jackwener.dsh.core.designsystem.DButton
import io.github.jackwener.dsh.core.designsystem.DDialog
import io.github.jackwener.dsh.core.designsystem.DInput
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.DSwitch
import io.github.jackwener.dsh.core.designsystem.SettingsCard
import io.github.jackwener.dsh.core.designsystem.SettingsRow
import io.github.jackwener.dsh.core.engine.MainMemory
import io.github.jackwener.dsh.core.mainchat.containsSecret
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONObject

@Composable
internal fun MainMemorySetting() {
    val context = LocalContext.current
    if (!MainMemory.available(context)) return
    var enabled by remember(context) { mutableStateOf(MainMemory.enabled(context)) }
    var managing by remember { mutableStateOf(false) }
    SettingsCard(Modifier.padding(top = 12.dp)) {
        SettingsRow(stringResource(R.string.main_memory), stringResource(R.string.main_memory_desc), divider = false) {
            DSwitch(enabled, { value ->
                if (runCatching { MainMemory.setEnabled(context, value) }.isSuccess) enabled = value
            })
        }
        SettingsRow(stringResource(R.string.surface_memory_manage), onClick = { managing = true })
    }
    if (managing) SurfaceMemoryNotes { managing = false }
}

@Composable
internal fun SurfaceMemoryNotes(onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var notes by remember { mutableStateOf<MainMemory.Notes?>(null) }
    var editing by remember { mutableStateOf<MainMemory.Note?>(null) }
    var deleting by remember { mutableStateOf<MainMemory.Note?>(null) }
    var draft by remember { mutableStateOf("") }
    var adding by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(true) }
    var failed by remember { mutableStateOf(false) }
    suspend fun load(operation: JSONObject? = null) {
        busy = true
        failed = false
        try {
            notes = MainMemory.notes(context, notes?.revision, operation)
            editing = null
            deleting = null
            adding = false
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            failed = true
        } finally {
            busy = false
        }
    }
    LaunchedEffect(Unit) { load() }
    DDialog(onClose, stringResource(R.string.surface_memory_manage), buttons = {
        DButton(stringResource(android.R.string.ok), onClose)
    }) {
        if (failed) {
            Text(stringResource(R.string.surface_memory_retry_desc), style = DshType.s14)
            DButton(stringResource(R.string.surface_memory_reload), { scope.launch { load() } }, enabled = !busy)
        } else if (notes?.entries?.isEmpty() == true) {
            Text(stringResource(R.string.surface_memory_empty), style = DshType.s14)
        }
        if (!busy && !failed && notes != null && MainMemory.enabled(context)) {
            if (adding) {
                DInput(draft, { if (it.codePointCount(0, it.length) <= 240) draft = it }, singleLine = false)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    DButton(stringResource(R.string.cancel), { adding = false }, variant = BtnVariant.Outline)
                    DButton(stringResource(R.string.save), {
                        val entry = JSONObject().put("section", "preferences").put("text", draft.trim()).put("kind", "user_stated")
                        scope.launch { load(JSONObject().put("op", "append").put("entry", entry)) }
                    }, enabled = draft.isNotBlank() && !containsSecret(draft) && notes?.entries.orEmpty().none { it.text == draft.trim() })
                }
            } else DButton(stringResource(R.string.chat_add_memory), {
                editing = null; deleting = null; draft = ""; adding = true
            }, variant = BtnVariant.Outline)
        }
        notes?.entries?.asReversed()?.forEach { note ->
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (editing?.id == note.id) {
                    DInput(draft, { if (it.codePointCount(0, it.length) <= 240) draft = it }, singleLine = false, enabled = !busy && !failed)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        DButton(stringResource(R.string.cancel), { editing = null }, variant = BtnVariant.Outline)
                        DButton(stringResource(R.string.save), {
                            val entry = JSONObject().put("section", "preferences").put("text", draft.trim()).put("kind", "user_stated")
                            val op = JSONObject().put("op", "edit").put("entry_id", note.id).put("entry", entry)
                            scope.launch { load(op) }
                        }, enabled = !busy && !failed && draft.isNotBlank() && !containsSecret(draft) &&
                            notes?.entries.orEmpty().none { it.id != note.id && it.text == draft.trim() })
                    }
                } else {
                    Text(note.text, style = DshType.s14)
                    if (!note.locked) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        DButton(stringResource(R.string.surface_memory_edit), { editing = note; deleting = null; adding = false; draft = note.text },
                            variant = BtnVariant.Outline, enabled = !busy && !failed)
                        if (deleting?.id == note.id) {
                            DButton(stringResource(R.string.surface_memory_confirm_delete), {
                                val op = JSONObject().put("op", "delete").put("entry_id", note.id).put("purge", true)
                                scope.launch { load(op) }
                            }, enabled = !busy && !failed)
                        } else DButton(stringResource(R.string.surface_memory_delete), { deleting = note; editing = null },
                            variant = BtnVariant.Outline, enabled = !busy && !failed)
                    }
                }
            }
        }
    }
}
