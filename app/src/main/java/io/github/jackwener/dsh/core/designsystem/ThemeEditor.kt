package io.github.jackwener.dsh.core.designsystem

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.data.*
import io.github.jackwener.dsh.feature.conversation.decodePreview
import kotlinx.coroutines.*
import java.util.UUID
import kotlin.math.roundToInt

@Composable
internal fun ThemeModeShortcut(motion: Boolean) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val dark = Dsh.colors.isDark
    val skin = LocalSkin.current
    val labels = listOf(stringResource(R.string.theme_light_mode), stringResource(R.string.theme_dark_mode))
    val feedback = rememberFeedback()
    val ready = LocalThemeLibrary.current != null
    ChoiceStrip(labels, if (dark) 1 else 0, Modifier.width(96.dp), compact = true, motion = motion,
        enabled = { ready }, icon = { index, ink ->
            DIcon(if (index == 0) R.drawable.sugar_sun else R.drawable.sugar_night, size = 20.dp, tint = ink)
        }) { index ->
        val mode = if (index == 0) ThemeMode.Light else ThemeMode.Dark
        if (mode != skin.mode) scope.launch {
            if (context.saveSkin(skin.copy(mode = mode), skin, feedback = feedback)) {
                feedback.show(labels[index])
            }
        }
    }
}

private val walls = listOf(R.string.skin_gradient, R.string.skin_plain, R.string.skin_meadow, R.string.skin_lake,
    R.string.skin_dusk, R.string.skin_night, R.string.skin_coast, R.string.skin_photo)
private val sections = listOf(R.string.skin_wall, R.string.skin_accent, R.string.skin_bubble, R.string.skin_corner, R.string.skin_text)

@Composable
private fun Skin.label() = name.ifEmpty { stringResource(if (id == "glow") R.string.skin_glow else walls[themeWalls.indexOf(wall)]) }

private data class Edit(val skin: Skin, val image: Bitmap? = null)

@Composable
internal fun ThemeEditor(close: () -> Unit) {
    var saving by remember { mutableStateOf(false) }
    val feedback = rememberFeedback()
    val context = LocalContext.current
    if (LocalThemeLibrary.current == null) {
        LaunchedEffect(Unit) { feedback.show(context.getString(R.string.skin_error), error = true); close() }
        return
    }
    Dialog({ if (!saving) close() }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        CompositionLocalProvider(LocalFeedback provides null) {
            FeedbackHost {
                ThemeEditorContent(close, { saving = it }, onApplied = {
                    feedback.show(context.getString(R.string.skin_saved))
                    close()
                })
            }
        }
    }
}

@Composable
internal fun ThemeEditorContent(close: () -> Unit, saving: (Boolean) -> Unit = {}, onApplied: () -> Unit = close) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val feedback = rememberFeedback()
    val latest = LocalThemeLibrary.current
    if (latest == null) {
        LaunchedEffect(Unit) { close() }
        return
    }
    val book = remember { latest }
    var draft by remember { mutableStateOf(Edit(book.current)) }
    val skin = draft.skin
    val source = book.get(skin.id)
    val fork = skin.id in themePresets && (draft.image != null || skin != source.copy(mode = skin.mode))
    val history = remember { mutableStateListOf<Edit>() }
    var panel by remember { mutableIntStateOf(0) }
    val color = when (panel) {
        R.string.skin_wall -> skin.base.takeIf { skin.wall in listOf("plain", "glow") }
        R.string.skin_accent -> skin.accent
        R.string.skin_bubble -> skin.bubble
        else -> null
    }
    var hex by remember(panel, color) { mutableStateOf(color.orEmpty()) }
    val invalidColor = color != null && !themeHex.matches(hex)
    var busy by remember { mutableStateOf(false) }
    val listScroll = rememberScrollState()
    val panelScroll = key(panel) { rememberScrollState() }
    BackHandler(enabled = panel != 0) { if (!busy) panel = 0 }
    fun change(next: Edit) {
        if (next == draft || busy) return
        if (history.size >= 50) history.removeAt(0)
        history.add(draft)
        draft = next
    }
    fun modify(next: Skin) = change(draft.copy(skin = next))
    @Composable fun ColorEditor(set: (String) -> Skin) {
        ColorChoices(hex, invalidColor) {
            hex = it
            if (themeHex.matches(it)) modify(set(it))
        }
    }
    val picker = rememberLauncherForActivityResult(PickVisualMedia()) { uri ->
        if (uri != null) scope.launch {
            busy = true
            val bitmap = withContext(Dispatchers.IO) { runCatching {
                require(uri.scheme == "content")
                decodePreview(ImageDecoder.createSource(context.contentResolver, uri), 1800)
            }.getOrNull() }
            busy = false
            if (bitmap == null) feedback.show(context.getString(R.string.skin_failed), error = true)
            else {
                history.removeAll { it.image != null }
                change(Edit(skin.copy(wall = "photo", photo = "", boxed = true), bitmap))
            }
        }
    }
    val baseName = source.label()
    Surface(Modifier.fillMaxSize(), color = Dsh.colors.bgBase) {
        Column(Modifier.safeDrawingPadding().imePadding().padding(horizontal = 16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                IconBtn(R.drawable.dsw_close_outline, close, enabled = !busy, contentDescription = stringResource(R.string.skin_close))
                Text(stringResource(R.string.skin_title), Modifier.weight(1f), style = DshType.l20)
                IconBtn(R.drawable.dsw_refresh_outline, { draft = history.removeAt(history.lastIndex) }, enabled = !busy && history.isNotEmpty(),
                    contentDescription = stringResource(R.string.skin_undo))
                DButton(stringResource(R.string.skin_apply), {
                    busy = true
                    saving(true)
                    scope.launch {
                        val record = if (!fork) skin else {
                            val title = context.getString(R.string.skin_copy, baseName)
                            val names = book.personal.values.map { it.name }.toSet()
                            val name = generateSequence(1) { it + 1 }.map { if (it == 1) title else "$title $it" }.first { it !in names }
                            skin.copy(id = UUID.randomUUID().toString(), name = name)
                        }
                        val ok = context.saveSkin(record, source.takeUnless { fork }, draft.image, feedback)
                        busy = false
                        saving(false)
                        if (ok) onApplied()
                    }
                }, size = BtnSize.Sm, enabled = !busy && !invalidColor)
            }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            Column(Modifier.weight(1f).verticalScroll(if (panel == 0) listScroll else panelScroll).padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                SkinPreview(skin, draft.image, Modifier.fillMaxWidth().heightIn(min = 235.dp), editor = true)
                if (panel == 0) {
                    ThemeStrip(themePresets.keys.map(book::get), skin.id) { change(Edit(it)) }
                    if (book.personal.isNotEmpty()) {
                        Text(stringResource(R.string.skin_mine), style = DshType.base16m)
                        ThemeStrip(book.personal.values.toList(), skin.id) { change(Edit(it)) }
                    }
                    Text(stringResource(R.string.overview_night), style = DshType.s14m, color = Dsh.colors.labelSecondary)
                    ChoiceStrip(listOf(stringResource(R.string.theme_system), stringResource(R.string.skin_disabled),
                        stringResource(R.string.skin_enabled)), skin.mode.ordinal, Modifier.fillMaxWidth(), compact = true,
                        weights = listOf(1.6f, 1f, 1f)) { modify(skin.copy(mode = ThemeMode.entries[it])) }
                    Text(stringResource(R.string.skin_custom), style = DshType.s14m, color = Dsh.colors.labelSecondary)
                    SettingsCard {
                        sections.forEachIndexed { index, item ->
                            val value = when (item) {
                                R.string.skin_wall -> if (skin.wall == "photo") stringResource(R.string.skin_custom_photo) else stringResource(walls[themeWalls.indexOf(skin.wall)])
                                R.string.skin_accent -> skin.accent
                                R.string.skin_bubble -> stringResource(if (skin.boxed) R.string.skin_boxed else R.string.skin_single) + " · " + skin.radius
                                R.string.skin_corner -> skin.corner.toString()
                                else -> "${skin.size} · ${skin.leading}%"
                            }
                            SettingsRow(stringResource(item), value, onClick = { panel = item }, divider = index > 0) {
                                if (item == R.string.skin_wall && skin.wall == "photo") {
                                    Box(Modifier.size(32.dp).clip(Radius.sm)) {
                                        SkinBackdrop(skin, skin.mode.useDarkPalette(isSystemInDarkTheme()), draft.image, 120)
                                    }
                                }
                                if (item == R.string.skin_accent) Box(Modifier.size(22.dp).background(skin.accent.skinColor(), CircleShape)
                                    .border(Hairline, Dsh.colors.borderL3, CircleShape))
                                DIcon(R.drawable.dsw_chevron_right_outline, tint = Dsh.colors.labelSecondary)
                            }
                        }
                    }
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(panel), Modifier.weight(1f), style = DshType.base16m)
                        DButton(stringResource(R.string.skin_done), { panel = 0 }, enabled = !busy && !invalidColor, variant = BtnVariant.Ghost)
                    }
                    when (panel) {
                        R.string.skin_wall -> {
                            DButton(stringResource(R.string.skin_photo), {
                                picker.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly))
                            }, variant = BtnVariant.Outline, enabled = !busy)
                            ChoiceChips(walls.dropLast(1), themeWalls.indexOf(skin.wall)) { modify(skin.copy(wall = themeWalls[it])) }
                            if (color != null) ColorEditor { skin.copy(base = it) }
                            RangeRow(R.string.skin_opacity, skin.opacity, 0..100) { modify(skin.copy(opacity = it)) }
                            if (skin.wall !in listOf("plain", "glow")) {
                                RangeRow(R.string.skin_blur, skin.blur, 0..24) { modify(skin.copy(blur = it)) }
                                RangeRow(R.string.skin_position, skin.position, 0..100) { modify(skin.copy(position = it)) }
                            }
                        }
                        R.string.skin_accent -> ColorEditor { skin.copy(accent = it) }
                        R.string.skin_bubble -> {
                            ChoiceChips(listOf(R.string.skin_single, R.string.skin_boxed), if (skin.boxed) 1 else 0) { modify(skin.copy(boxed = it == 1)) }
                            ColorEditor { skin.copy(bubble = it) }
                            RangeRow(R.string.skin_radius, skin.radius, 0..28) { modify(skin.copy(radius = it)) }
                        }
                        R.string.skin_corner -> RangeRow(panel, skin.corner, 0..28) { modify(skin.copy(corner = it)) }
                        R.string.skin_text -> {
                            ChoiceChips(listOf(R.string.skin_system, R.string.skin_serif, R.string.skin_mono), themeFaces.indexOf(skin.face)) { modify(skin.copy(face = themeFaces[it])) }
                            RangeRow(R.string.skin_size, skin.size, 13..22) { modify(skin.copy(size = it)) }
                            RangeRow(R.string.skin_leading, skin.leading, 130..210) { modify(skin.copy(leading = it)) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ThemeStrip(skins: List<Skin>, active: String, select: (Skin) -> Unit) {
    val width = ((androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp - 48) / 5).coerceIn(62, 90)
    LazyRow(Modifier.selectableGroup(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        items(skins, key = { it.id }) { item ->
            val dark = item.mode.useDarkPalette(isSystemInDarkTheme())
            Column(Modifier.width(width.dp).clip(Radius.lg)
                .selectable(item.id == active, role = Role.RadioButton) { select(item) }.padding(2.dp),
                horizontalAlignment = Alignment.CenterHorizontally) {
                Box(Modifier.fillMaxWidth().height(78.dp).clip(Radius.lg).border(if (item.id == active) 3.dp else Hairline,
                    if (item.id == active) Dsh.colors.brandPrimary else Dsh.colors.borderL2, Radius.lg)) {
                    SkinBackdrop(item, dark, edge = 240)
                    if (item.id == "glow") DIcon(R.drawable.sugar_mascot, Modifier.align(Alignment.Center), 36.dp, androidx.compose.ui.graphics.Color.Unspecified)
                }
                Row(Modifier.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (item.id == active) DIcon(R.drawable.dsw_check_outline, size = 14.dp, tint = Dsh.colors.actionInk)
                    Text(item.label(), maxLines = 2, overflow = TextOverflow.Ellipsis, style = DshType.xs13m)
                }
            }
        }
    }
}

@Composable
private fun ChoiceChips(labels: List<Int>, selected: Int, set: (Int) -> Unit) {
    val names = labels.map { stringResource(it) }
    if (labels.size <= 3) {
        ChoiceStrip(names, selected, Modifier.fillMaxWidth(), compact = true, onSelect = set)
    } else {
        Row(Modifier.horizontalScroll(rememberScrollState()).selectableGroup(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            names.forEachIndexed { i, name ->
                Text(name, Modifier.choiceTile(i == selected) { set(i) }.padding(horizontal = 12.dp, vertical = 14.dp),
                    style = DshType.s14m, color = if (i == selected) Dsh.colors.selectedInk else Dsh.colors.labelPrimary)
            }
        }
    }
}

@Composable
private fun ColorChoices(value: String, invalid: Boolean, set: (String) -> Unit) {
    Row(Modifier.horizontalScroll(rememberScrollState()).selectableGroup()) {
        listOf("#303e57", "#425edd", "#29704b", "#226099", "#b44669", "#bca9ff", "#ffe5db", "#deefd7", "#e9e3fb", "#ffffff").forEach { hex ->
            val selected = value.equals(hex, ignoreCase = true)
            Box(Modifier.size(48.dp).clip(CircleShape).selectable(selected, role = Role.RadioButton) { set(hex) }
                .semantics { contentDescription = hex }
                .padding(5.dp).background(hex.skinColor(), CircleShape).border(if (selected) 3.dp else Hairline, Dsh.colors.labelPrimary, CircleShape))
        }
    }
    DInput(value, set, Modifier.semantics { contentDescription = "#RRGGBB" }, placeholder = "#RRGGBB", isError = invalid)
    if (invalid) Text(stringResource(R.string.skin_hex_error), style = DshType.xs13, color = Dsh.colors.error)
}

@Composable
private fun RangeRow(label: Int, value: Int, range: IntRange, set: (Int) -> Unit) {
    val title = stringResource(label)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(title, Modifier.weight(1f), style = DshType.s14m)
        Text(if (label == R.string.skin_leading || label == R.string.skin_opacity) "$value%" else value.toString(),
            style = DshType.s14m, color = Dsh.colors.labelSecondary)
    }
    DSlider(value.toFloat(), { set(it.roundToInt()) }, Modifier.semantics { contentDescription = title },
        valueRange = range.first.toFloat()..range.last.toFloat())
}
