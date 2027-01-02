package io.github.jackwener.dsh.core.designsystem

import android.graphics.ImageDecoder
import android.provider.OpenableColumns
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.activity.result.contract.ActivityResultContracts.OpenDocument
import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.ui.graphics.Color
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
    val skin = LocalSkin.current
    val feedback = rememberFeedback()
    DayNightChoice(motion, enabled = LocalThemeLibrary.current != null) { mode, label ->
        scope.launch {
            if (context.saveSkin(skin.copy(mode = mode), skin, feedback = feedback)) {
                feedback.show(label)
            }
        }
    }
}

private val walls = listOf(R.string.skin_gradient, R.string.skin_plain, R.string.skin_meadow, R.string.skin_lake,
    R.string.skin_dusk, R.string.skin_night, R.string.skin_coast, R.string.skin_photo)
private val layouts = listOf(R.string.skin_chat, R.string.skin_reading, R.string.skin_reverse)
private val bubbles = listOf(R.string.skin_none, R.string.skin_single, R.string.skin_other, R.string.skin_boxed)
private val sections = listOf(R.string.skin_wall, R.string.skin_accent, R.string.skin_layout,
    R.string.skin_bubble, R.string.skin_corner, R.string.skin_text, R.string.skin_settings)
private val iconLabels = listOf(R.string.set_model, R.string.set_usage, R.string.set_extensions, R.string.overview_access,
    R.string.skin_title, R.string.skin_icon_add, R.string.skin_icon_send)

@Composable
private fun Skin.label() = name.ifEmpty { stringResource(if (id == "glow") R.string.skin_glow else walls[themeWalls.indexOf(wall)]) }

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

@OptIn(ExperimentalLayoutApi::class)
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
    var draft by remember { mutableStateOf(SkinDraft(book.current)) }
    val skin = draft.skin
    val source = if (skin.id in themePresets) book.get(skin.id) else book.personal[skin.id]
    val fork = source != null && skin.id in themePresets && (draft.image != null || draft.images.isNotEmpty() || skin != source.copy(mode = skin.mode))
    var panel by remember { mutableIntStateOf(0) }
    var selectReply by remember(panel) { mutableStateOf(false) }
    var colorPart by remember(panel, skin.wall) { mutableIntStateOf(0) }
    var iconIndex by remember { mutableIntStateOf(0) }
    val iconSlot = iconSlots[iconIndex]
    val iconPanel = panel == R.string.skin_settings && colorPart == 2
    val boxes = (if (skin.userBox) 1 else 0) + (if (skin.boxed) 2 else 0)
    val reply = if (panel == R.string.skin_bubble && boxes != 3) boxes == 2 else selectReply
    val slot = when {
        iconPanel -> iconSlot
        panel == R.string.skin_settings && colorPart == 1 -> "card"
        panel == R.string.skin_bubble && !skin.reading && boxes != 0 -> if (reply) "reply" else "user"
        else -> null
    }
    val frame = when (slot) {
        "user" -> skin.userFrame
        "reply" -> skin.replyFrame
        "card" -> skin.cardFrame
        else -> null
    }
    var detail by remember(panel, colorPart) { mutableIntStateOf(0) }
    val color = if (detail == 2) frame?.strokeColor else when (panel) {
        R.string.skin_wall -> when { skin.imageWall -> skin.wallFill; colorPart == 1 -> skin.gradientEnd; else -> skin.base }
        R.string.skin_accent -> when (colorPart) { 1 -> skin.headerFill; 2 -> skin.inputFill; else -> skin.accent }
        R.string.skin_settings -> when (colorPart) { 1 -> skin.cardFill; 2 -> skin.iconTint; else -> skin.settingsFill }
        R.string.skin_bubble -> if (frame == null) null else if (reply) skin.replyFill else skin.bubble
        R.string.skin_text -> if (reply) skin.replyInk else skin.userInk
        else -> null
    }
    var hex by remember(panel, colorPart, color, reply, detail) { mutableStateOf(color.orEmpty()) }
    val invalidColor = color != null && !themeHex.matches(hex) && !(color.isEmpty() && hex.isEmpty())
    var busy by remember { mutableStateOf(false) }
    val listScroll = rememberScrollState()
    val panelScroll = key(panel) { rememberScrollState() }
    BackHandler(enabled = panel != 0) { if (!busy) panel = 0 }
    fun change(next: SkinDraft) {
        if (next == draft || busy) return
        draft = next
    }
    fun modify(next: Skin) = change(draft.copy(skin = next))
    @Composable fun ColorEditor(automatic: Boolean = false, set: (String) -> Skin) {
        ColorChoices(hex, invalidColor) {
            hex = it
            if (themeHex.matches(it)) modify(set(it))
        }
        if (automatic && hex.isNotEmpty()) {
            DButton(stringResource(R.string.skin_auto), { hex = ""; modify(set("")) }, variant = BtnVariant.Ghost)
        }
    }
    @Composable fun SideColor(set: (String) -> Skin) {
        ChoiceChips(listOf(R.string.skin_sender, R.string.skin_assistant), if (reply) 1 else 0) { selectReply = it == 1 }
        ColorEditor(reply || panel == R.string.skin_text, set)
    }
    val fontPicker = rememberLauncherForActivityResult(OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            busy = true
            try {
                val face = withContext(Dispatchers.IO) {
                    require(uri.scheme == "content")
                    val resolver = context.contentResolver
                    val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                        ?.use { if (it.moveToFirst()) it.getString(0) else null }
                    context.installThemeFont(requireNotNull(name)) { requireNotNull(resolver.openInputStream(uri)) }
                }
                busy = false
                modify(skin.copy(face = face))
                feedback.show(context.getString(R.string.skin_font_installed))
            } catch (e: CancellationException) { throw e } catch (_: Exception) {
                busy = false
                feedback.show(context.getString(R.string.skin_font_failed), error = true)
            }
        }
    }
    val picker = rememberLauncherForActivityResult(PickVisualMedia()) { uri ->
        if (uri != null) scope.launch {
            busy = true
            val bitmap = withContext(Dispatchers.IO) { runCatching {
                require(uri.scheme == "content")
                decodePreview(ImageDecoder.createSource(context.contentResolver, uri), if (slot != null) imageEdge(slot) else 1800)
            }.getOrNull() }
            busy = false
            if (bitmap == null) feedback.show(context.getString(R.string.skin_failed), error = true)
            else if (slot != null) change(draft.copy(images = draft.images + (slot to bitmap)))
            else {
                change(draft.copy(skin = skin.copy(wall = "photo", photo = "", boxed = true), image = bitmap))
            }
        }
    }
    @Composable fun ImageButtons(target: String) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            DButton(stringResource(R.string.skin_icon_replace), {
                picker.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly))
            }, variant = BtnVariant.Outline, enabled = !busy)
            if (target in draft.images || target in skin.images) {
                DButton(stringResource(if (iconPanel) R.string.skin_icon_clear else R.string.skin_fill_clear), {
                    change(draft.copy(skin = skin.copy(images = skin.images - target), images = draft.images - target))
                }, variant = BtnVariant.Ghost, enabled = !busy)
            }
        }
    }
    @Composable fun FrameEditor() {
        val style = frame ?: return
        val target = slot ?: return
        val card = target == "card"
        fun updated(next: SkinFrame) = when (target) {
            "card" -> skin.copy(cardFrame = next)
            "reply" -> skin.copy(replyFrame = next)
            else -> skin.copy(userFrame = next)
        }
        ChoiceStrip(listOf(R.string.skin_fill, R.string.skin_shape, R.string.skin_stroke).map { stringResource(it) },
            detail, Modifier.fillMaxWidth(), tabs = true) { detail = it }
        when (detail) {
            0 -> {
                ImageButtons(target)
                if (target in draft.images || target in skin.images) {
                    RangeRow(R.string.skin_image_alpha, style.imageAlpha, 0..100) { modify(updated(style.copy(imageAlpha = it))) }
                }
                ColorEditor(card || reply) {
                    when (target) {
                        "card" -> skin.copy(cardFill = it)
                        "reply" -> skin.copy(replyFill = it)
                        else -> skin.copy(bubble = it)
                    }
                }
                if (!card) RangeRow(R.string.skin_bubble_alpha, if (reply) skin.replyAlpha else skin.userAlpha, 0..100) {
                    modify(if (reply) skin.copy(replyAlpha = it) else skin.copy(userAlpha = it))
                }
            }
            1 -> {
                val radius = when (target) {
                    "card" -> skin.corner ?: 18
                    "reply" -> skin.replyRadius ?: skin.radius
                    else -> skin.radius
                }
                FrameShape(style, radius, target, skin.layout == "reverse", { modify(updated(it)) }) {
                    modify(when (target) {
                        "card" -> skin.copy(corner = it)
                        "reply" -> skin.copy(replyRadius = it)
                        else -> skin.copy(radius = it, replyRadius = skin.replyRadius ?: skin.radius)
                    })
                }
            }
            2 -> {
                RangeRow(R.string.skin_stroke_width, style.strokeWidth(card), 0..4) {
                    modify(updated(style.copy(stroke = it)))
                }
                ColorEditor(true) {
                    updated(style.copy(strokeColor = it, stroke = if (it.isEmpty()) style.stroke else maxOf(1, style.stroke ?: 1)))
                }
            }
        }
    }
    val baseName = (source ?: skin).label()
    val title = if (fork) stringResource(R.string.skin_copy, baseName) else baseName
    val themeName = if (fork || source == null) {
        val names = book.personal.values.map { it.name }.toSet()
        generateSequence(1) { it + 1 }.map {
            if (it == 1) title else title.take(48 - " $it".length) + " $it"
        }.first { it !in names }
    } else title
    Surface(Modifier.fillMaxSize(), color = Dsh.colors.bgBase) {
        Column(Modifier.safeDrawingPadding().imePadding().padding(horizontal = 16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                IconBtn(R.drawable.dsw_close_outline, close, enabled = !busy, contentDescription = stringResource(R.string.skin_close))
                Text(if (source == null) themeName else stringResource(R.string.skin_title), Modifier.weight(1f),
                    style = DshType.l20, maxLines = 1, overflow = TextOverflow.Ellipsis)
                DButton(stringResource(if (source == null) R.string.skin_add else R.string.skin_apply), {
                    busy = true
                    saving(true)
                    scope.launch {
                        val record = when {
                            fork -> skin.copy(id = UUID.randomUUID().toString(), name = themeName)
                            source == null -> skin.copy(name = themeName)
                            else -> skin
                        }
                        val ok = context.saveSkin(record, source.takeUnless { fork }, draft.image, feedback, draft.images)
                        busy = false
                        saving(false)
                        if (ok) onApplied()
                    }
                }, variant = BtnVariant.Info, enabled = !busy && !invalidColor)
            }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            Column(Modifier.weight(1f).verticalScroll(if (panel == 0) listScroll else panelScroll).padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                SkinPreview(draft, Modifier.fillMaxWidth().heightIn(min = 235.dp), editor = true,
                    settingsFirst = panel == R.string.skin_settings && !(iconPanel && iconSlot in listOf("add", "send")))
                if (panel == 0) {
                    ThemeStrip(themePresets.keys.map(book::get), skin.id) { change(SkinDraft(it)) }
                    if (book.personal.isNotEmpty()) {
                        Text(stringResource(R.string.skin_mine), style = DshType.base16m)
                        ThemeStrip(book.personal.values.toList(), skin.id) { change(SkinDraft(it)) }
                    }
                    SkinPackageActions(draft, themeName, busy, { busy = it; saving(it) }) { imported ->
                        draft = imported
                        listScroll.scrollTo(0)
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
                                R.string.skin_layout -> stringResource(layouts[chatLayouts.indexOf(skin.layout)])
                                R.string.skin_bubble -> stringResource(bubbles[if (skin.reading) 0 else boxes])
                                R.string.skin_corner -> skin.composerRadius.toString()
                                R.string.skin_settings -> stringResource(if (skin.iconStyle == "original") R.string.skin_original else R.string.skin_outline)
                                else -> latest.fonts[skin.face] ?: "${skin.size} · ${skin.leading}%"
                            }
                            SettingsRow(stringResource(item), value, onClick = { if (!busy) panel = item }, divider = index > 0) {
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
                            if (skin.wall == "glow") {
                                ChoiceChips(listOf(R.string.skin_base_color, R.string.skin_gradient_end), colorPart) { colorPart = it }
                            } else Text(stringResource(R.string.skin_base_color), style = DshType.s14m)
                            ColorEditor(skin.imageWall || colorPart == 1) {
                                when {
                                    skin.imageWall -> skin.copy(wallFill = it)
                                    colorPart == 1 -> skin.copy(gradientEnd = it)
                                    else -> skin.copy(base = it)
                                }
                            }
                            RangeRow(R.string.skin_opacity, skin.opacity, 0..100) { modify(skin.copy(opacity = it)) }
                            if (skin.imageWall) {
                                RangeRow(R.string.skin_blur, skin.blur, 0..24) { modify(skin.copy(blur = it)) }
                                RangeRow(R.string.skin_position, skin.position, 0..100) { modify(skin.copy(position = it)) }
                            }
                        }
                        R.string.skin_accent -> {
                            ChoiceChips(listOf(R.string.skin_accent, R.string.skin_header, R.string.skin_composer), colorPart) { colorPart = it }
                            ColorEditor(colorPart != 0) {
                                when (colorPart) {
                                    1 -> skin.copy(headerFill = it, header = if (it.isNotEmpty() && skin.header == "plain") "capsule" else skin.header)
                                    2 -> skin.copy(inputFill = it)
                                    else -> skin.copy(accent = it)
                                }
                            }
                        }
                        R.string.skin_layout -> {
                            ChoiceChips(layouts, chatLayouts.indexOf(skin.layout)) { modify(skin.copy(layout = chatLayouts[it])) }
                            Text(stringResource(R.string.skin_header), style = DshType.s14m)
                            ChoiceChips(listOf(R.string.skin_capsule, R.string.skin_transparent, R.string.skin_wide),
                                barStyles.indexOf(skin.header)) { modify(skin.copy(header = barStyles[it])) }
                            Text(stringResource(R.string.skin_composer), style = DshType.s14m)
                            ChoiceChips(listOf(R.string.skin_glow, R.string.skin_floating, R.string.skin_docked),
                                inputStyles.indexOf(skin.input)) { modify(skin.copy(input = inputStyles[it])) }
                            Text(stringResource(R.string.skin_steps), style = DshType.s14m)
                            ChoiceChips(listOf(R.string.skin_list, R.string.skin_timeline), if (skin.timeline) 1 else 0) { modify(skin.copy(timeline = it == 1)) }
                            RangeRow(R.string.skin_margin, skin.margin, 4..32) { modify(skin.copy(margin = it)) }
                            RangeRow(R.string.skin_gap, skin.gap, 0..28) { modify(skin.copy(gap = it)) }
                            if (!skin.reading) {
                                RangeRow(R.string.skin_user_width, skin.userWidth, 50..100) { modify(skin.copy(userWidth = it)) }
                                RangeRow(R.string.skin_reply_width, skin.replyWidth, 50..100) { modify(skin.copy(replyWidth = it)) }
                            }
                        }
                        R.string.skin_bubble -> {
                            ChoiceChips(bubbles, if (skin.reading) 0 else boxes) {
                                modify(skin.copy(userBox = it % 2 == 1, boxed = it >= 2,
                                    layout = if (skin.reading && it != 0) "chat" else skin.layout))
                            }
                            if (!skin.reading && boxes != 0) {
                                if (boxes == 3) ChoiceChips(listOf(R.string.skin_sender, R.string.skin_assistant), if (reply) 1 else 0) {
                                    selectReply = it == 1
                                }
                                FrameEditor()
                            }
                        }
                        R.string.skin_corner -> {
                            RangeRow(R.string.skin_controls, skin.controlRadius ?: 16, 0..28) { modify(skin.copy(controlRadius = it)) }
                            RangeRow(R.string.skin_input_radius, skin.composerRadius, 0..28) { modify(skin.copy(inputRadius = it)) }
                            RangeRow(R.string.skin_input_alpha, skin.inputAlpha, 55..100) { modify(skin.copy(inputAlpha = it)) }
                        }
                        R.string.skin_settings -> {
                            ChoiceChips(listOf(R.string.skin_canvas, R.string.skin_cards, R.string.skin_icons), colorPart) { colorPart = it }
                            if (iconPanel) {
                                ChoiceChips(listOf(R.string.skin_original, R.string.skin_outline), if (skin.iconStyle == "outline") 1 else 0) {
                                    modify(skin.copy(iconStyle = if (it == 1) "outline" else "original"))
                                }
                            }
                            if (colorPart == 1) FrameEditor()
                            else ColorEditor(automatic = true) {
                                if (iconPanel) skin.copy(iconTint = it) else skin.copy(settingsFill = it)
                            }
                            if (iconPanel) {
                                ChoiceTiles(iconLabels.map { stringResource(it) }, iconIndex, wrap = true) { iconIndex = it }
                                ImageButtons(iconSlot)
                            }
                        }
                        R.string.skin_text -> {
                            ChoiceChips(listOf(R.string.skin_system, R.string.skin_serif, R.string.skin_mono), themeFaces.indexOf(skin.face)) { modify(skin.copy(face = themeFaces[it])) }
                            if (latest.fonts.isNotEmpty()) {
                                val fonts = latest.fonts.entries.toList()
                                ChoiceTiles(fonts.map { it.value }, fonts.indexOfFirst { it.key == skin.face }) {
                                    modify(skin.copy(face = fonts[it].key))
                                }
                            }
                            DButton(stringResource(R.string.skin_font_install), { fontPicker.launch(arrayOf("*/*")) },
                                variant = BtnVariant.Outline, enabled = !busy)
                            RangeRow(R.string.skin_size, skin.size, 13..22) { modify(skin.copy(size = it)) }
                            RangeRow(R.string.skin_leading, skin.leading, 130..210) { modify(skin.copy(leading = it)) }
                            RangeRow(R.string.skin_weight, skin.weight, 300..800) { modify(skin.copy(weight = it)) }
                            RangeRow(R.string.skin_tracking, skin.tracking, -1..4) { modify(skin.copy(tracking = it)) }
                            RangeRow(R.string.skin_paragraph, skin.paragraph, 0..24) { modify(skin.copy(paragraph = it)) }
                            Text(stringResource(R.string.skin_ink), style = DshType.s14m)
                            SideColor { if (reply) skin.copy(replyInk = it) else skin.copy(userInk = it) }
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
    } else ChoiceTiles(names, selected, set = set)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ChoiceTiles(names: List<String>, selected: Int, wrap: Boolean = false, set: (Int) -> Unit) {
    val size = if (wrap) Modifier.fillMaxWidth() else Modifier.horizontalScroll(rememberScrollState())
    FlowRow(size.selectableGroup(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        names.forEachIndexed { i, name ->
            Text(name, Modifier.choiceTile(i == selected) { set(i) }.padding(horizontal = 12.dp, vertical = 14.dp),
                style = DshType.s14m, color = if (i == selected) Dsh.colors.selectedInk else Dsh.colors.labelPrimary)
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
    var mixing by remember { mutableStateOf(false) }
    val rgb = value.takeIf(themeHex::matches) ?: "#808080"
    DInput(value, set, Modifier.semantics { contentDescription = "#RRGGBB" }, placeholder = "#RRGGBB", isError = invalid,
        trailing = {
            Row(Modifier.choiceTile(mixing, role = Role.Button) { mixing = !mixing }.heightIn(min = 48.dp)
                .padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (themeHex.matches(value)) Box(Modifier.size(20.dp).background(rgb.skinColor(), CircleShape)
                    .border(Hairline, Dsh.colors.borderL3, CircleShape))
                Text("RGB", style = DshType.s14m, color = Dsh.colors.labelPrimary)
            }
        })
    if (invalid) Text(stringResource(R.string.skin_hex_error), style = DshType.xs13, color = Dsh.colors.error)
    AnimatedVisibility(mixing) {
        Column {
            listOf(Color(0xFFC84248), Color(0xFF20825A), Color(0xFF386BC6)).forEachIndexed { i, tint ->
                val channel = "RGB"[i].toString()
                val start = 1 + 2 * i
                val level = rgb.substring(start, start + 2).toInt(16)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(channel, Modifier.width(16.dp), style = DshType.s14m)
                    DSlider(level.toFloat(), { next ->
                        set(rgb.replaceRange(start, start + 2, "%02X".format(next.roundToInt())))
                    }, Modifier.weight(1f).semantics { contentDescription = channel }, 0f..255f, accent = tint)
                    Text(level.toString(), Modifier.widthIn(min = 28.dp), style = DshType.s14m)
                }
            }
        }
    }
}

@Composable
private fun FrameShape(
    frame: SkinFrame, radius: Int, target: String, reverse: Boolean,
    change: (SkinFrame) -> Unit, setRadius: (Int) -> Unit,
) {
    val corners = frame.corners
    ChoiceChips(listOf(R.string.skin_overall, R.string.skin_corners), if (corners == null) 0 else 1) { choice ->
        val values = MutableList(4) { radius }
        if (target == "user") values[if (reverse) 3 else 2] = minOf(radius, 6)
        change(frame.copy(corners = if (choice == 0) null else corners ?: values))
    }
    if (corners == null) {
        val label = when (target) {
            "card" -> R.string.skin_card_radius
            "reply" -> R.string.skin_reply_radius
            else -> R.string.skin_radius
        }
        RangeRow(label, radius, 0..28, set = setRadius)
    } else {
        val labels = listOf(R.string.skin_top_left, R.string.skin_top_right, R.string.skin_bottom_right, R.string.skin_bottom_left)
        for (pair in listOf(listOf(0, 1), listOf(3, 2))) {
            Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                for (i in pair) Column(Modifier.weight(1f)) {
                    RangeRow(labels[i], corners[i], 0..28) { value ->
                        change(frame.copy(corners = corners.toMutableList().apply { this[i] = value }))
                    }
                }
            }
        }
    }
    RangeRow(R.string.skin_padding, frame.padding ?: 12, 0..24, automatic = frame.padding == null) {
        change(frame.copy(padding = it))
    }
    if (frame.padding != null) DButton(stringResource(R.string.skin_auto), { change(frame.copy(padding = null)) },
        variant = BtnVariant.Ghost)
}

@Composable
private fun RangeRow(label: Int, value: Int, range: IntRange, automatic: Boolean = false, set: (Int) -> Unit) {
    val title = stringResource(label)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(title, Modifier.weight(1f), style = DshType.s14m)
        Text(if (automatic) stringResource(R.string.skin_auto) else if (label == R.string.skin_leading || range.last == 100) "$value%" else value.toString(),
            style = DshType.s14m, color = Dsh.colors.labelSecondary)
    }
    DSlider(value.toFloat(), { set(it.roundToInt()) }, Modifier.semantics { contentDescription = title },
        valueRange = range.first.toFloat()..range.last.toFloat())
}
