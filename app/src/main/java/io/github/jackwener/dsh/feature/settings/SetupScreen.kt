package io.github.jackwener.dsh.feature.settings

import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.*
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.focus.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.*
import androidx.compose.ui.unit.*
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.caverock.androidsvg.SVG
import io.github.jackwener.dsh.BuildConfig
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.*
import io.github.jackwener.dsh.feature.runtime.LinuxSetupViewModel
import kotlinx.coroutines.delay

private val panel = RoundedCornerShape(19.dp)
private val blue = Color(0xFF306CF5)
private val ink: Color @Composable get() = if (Dsh.colors.isDark) Dsh.colors.labelPrimary else Color(0xFF15223B)
private val hint: Color @Composable get() = if (Dsh.colors.isDark) Dsh.colors.labelSecondary else Color(0xFF536989)
private val feature: Color @Composable get() = if (Dsh.colors.isDark) Dsh.colors.selectionAccent else Color(0xFF316CEA)
private val setupError: Color @Composable get() = if (Dsh.colors.isDark) Dsh.colors.error else Color(0xFFB24040)
private val rowHeight = compositionLocalOf { 72.dp }

@Composable
private fun SetupGem(width: Dp) {
    val resources = LocalContext.current.resources
    val px = with(androidx.compose.ui.platform.LocalDensity.current) { width.roundToPx() }
    val (orbit, gem) = remember(resources, px) {
        fun layer(id: Int): ImageBitmap {
            val bmp = android.graphics.Bitmap.createBitmap(px, px * 110 / 144, android.graphics.Bitmap.Config.ARGB_8888)
            val canvas = android.graphics.Canvas(bmp)
            canvas.scale(px / 144f, px / 144f)
            SVG.getFromResource(resources, id).renderToCanvas(canvas)
            return bmp.asImageBitmap()
        }
        layer(R.raw.setup_orbit) to layer(R.raw.setup_gem)
    }
    val bob = rememberInfiniteTransition().animateFloat(0f, 1f, infiniteRepeatable(
        tween(2000, easing = CubicBezierEasing(.42f, 0f, .58f, 1f)), RepeatMode.Reverse))
    Box(Modifier.width(width).aspectRatio(144f / 110).alpha(if (Dsh.colors.isDark) .8f else 1f)) {
        Image(orbit, null, Modifier.fillMaxSize())
        Image(gem, null, Modifier.fillMaxSize().graphicsLayer {
            transformOrigin = TransformOrigin(.6f, .5f)
            rotationZ = 5 * bob.value
            translationY = (-3).dp.toPx() * bob.value
        })
    }
}

@Composable
private fun SetupPage(vm: SetupViewModel, step: Int, title: Int, finish: () -> Unit, back: (() -> Unit)?,
                      enabled: Boolean, next: () -> Unit, later: (() -> Unit)? = null,
                      content: @Composable ColumnScope.() -> Unit) {
    val from = remember(step) { vm.lastStep }
    val slide = remember(step) { Animatable(0f) }
    LaunchedEffect(step) {
        vm.lastStep = step
        slide.animateTo(1f, tween(310, easing = CubicBezierEasing(.22f, .76f, .28f, 1f)))
    }
    LaunchedEffect(vm.finished) { if (vm.finished) finish() }
    BackHandler(vm.canCancelFetch) { vm.cancelFetch() }
    val c = Dsh.colors
    BoxWithConstraints(Modifier.fillMaxSize().drawBehindSetup(c)) {
        val w = maxWidth.coerceAtMost(560.dp)
        val h = maxHeight
        val pad = (w * .06f).coerceIn(18.dp, 26.dp)
        val compact = h <= 690.dp
        val cap = if (compact) 78.dp else (h * .15f).coerceIn(80.dp, 134.dp)
        Column(Modifier.align(Alignment.TopCenter).width(w).fillMaxHeight().statusBarsPadding()
            .navigationBarsPadding().imePadding()) {
            Box(Modifier.fillMaxWidth().height(48.dp).padding(horizontal = 8.dp), contentAlignment = Alignment.Center) {
                if (back != null) IconBtn(R.drawable.setup_back, back,
                    Modifier.align(Alignment.CenterStart).padding(start = 8.dp),
                    contentDescription = stringResource(R.string.back), size = 48.dp, iconSize = 24.dp,
                    tint = if (c.isDark) c.labelPrimary else Color(0xFF142542), enabled = !vm.busy)
                Row(Modifier.semantics { progressBarRangeInfo = ProgressBarRangeInfo(step.toFloat(), 1f..4f, 2) },
                    horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (i in 1..4) {
                        fun color(n: Int) = when {
                            i == n -> if (c.isDark) c.selectionAccent else blue
                            i < n -> if (c.isDark) c.kindMessages else Color(0xFF73A2FF)
                            else -> if (c.isDark) c.labelDimmed else Color(0xFFB9CBE5)
                        }
                        val t = slide.value
                        val width = 7f + (if (i == from) 18f * (1 - t) else 0f) + (if (i == step) 18f * t else 0f)
                        Box(Modifier.size(width.dp, 7.dp).background(androidx.compose.ui.graphics.lerp(color(from), color(step), t), CircleShape))
                    }
                }
                if (step == 1) Box(Modifier.align(Alignment.CenterEnd).size(64.dp, 48.dp)
                    .pressable(vm::skip, CircleShape, enabled = !vm.busy), contentAlignment = Alignment.Center) {
                    Text(stringResource(R.string.setup_skip), color = if (c.isDark) c.labelSecondary else Color(0xFF345278),
                        fontSize = 15.sp, fontWeight = FontWeight.Medium)
                }
            }
            Column(Modifier.weight(1f).fillMaxWidth().graphicsLayer {
                alpha = slide.value
                translationX = (if (from > step) -18 else 18).dp.toPx() * (1 - slide.value)
            }.verticalScroll(rememberScrollState())
                .padding(horizontal = pad).padding(bottom = 12.dp)) {
                Box(Modifier.fillMaxWidth().height(cap), contentAlignment = Alignment.CenterStart) {
                    Text(stringResource(title), fontSize = (w.value * .078f).coerceIn(26f, 32f).sp,
                        color = ink, letterSpacing = (-.9).sp, fontWeight = FontWeight.Bold)
                    val inner = w - pad * 2
                    Box(Modifier.align(Alignment.CenterEnd).offset(x = inner * .02f)) {
                        SetupGem(inner * if (compact) .29f else .36f)
                    }
                }
                CompositionLocalProvider(rowHeight provides (h * .086f).coerceIn(58.dp, 74.dp)) { content() }
            }
            Column(Modifier.padding(horizontal = pad).padding(top = if (compact) 3.dp else 10.dp, bottom = 9.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                vm.error?.let { Text(stringResource(it), color = setupError, fontSize = 13.sp) }
                if (later != null) SetupAction(R.string.setup_permissions_later, !vm.busy, true, later)
                SetupAction(if (step == 4) R.string.setup_enhancements_start else R.string.setup_next,
                    enabled && !vm.busy, false, next)
            }
        }
    }
}

private fun Modifier.drawBehindSetup(c: DshColors) = drawBehind {
    val axis = Offset(.39073f, .9205f)
    val half = axis * ((axis.x * size.width + axis.y * size.height) / 2)
    val stops = if (c.isDark) listOf(c.bgLayer1, c.sidebar, c.bgBase)
        else listOf(Color(0xFFF5F9FF), Color(0xFFEDF3FF), Color(0xFFF8FAFF))
    drawRect(Brush.linearGradient(stops, center - half, center + half))
    val origin = Offset(size.width * .92f, size.height * .02f)
    val radius = size.width * .85f
    scale(1f, size.height * .44f / radius, origin) {
        val glow = if (c.isDark) c.kindMessages.copy(alpha = .1f) else Color(0xFFD5EAFF)
        drawCircle(Brush.radialGradient(listOf(glow, glow.copy(alpha = 0f)), origin, radius), radius, origin)
    }
}

@Composable
private fun SetupAction(label: Int, enabled: Boolean, later: Boolean, click: () -> Unit) {
    val c = Dsh.colors
    val (bg, color) = when {
        later -> if (c.isDark) c.floating to c.labelPrimary else Color.White to Color(0xFF244478)
        enabled -> if (c.isDark) NightActionFill to NightActionInk else blue to Color.White
        else -> if (c.isDark) c.buttonPrimaryDimmed to c.labelTertiary else Color(0xFFDAE5F8) to Color(0xFF63789D)
    }
    Box(Modifier.fillMaxWidth().height(if (later) 46.dp else 52.dp)
        .then(if (!enabled || c.isDark) Modifier else Modifier.dropShadow(CircleShape,
            if (later) Shadow(12.dp, Color(0x12132D5C), offset = DpOffset(0.dp, 4.dp))
            else Shadow(13.dp, Color(0x33306CF5), offset = DpOffset(0.dp, 5.dp))))
        .background(bg, CircleShape).then(if (later) Modifier.border(1.dp, if (c.isDark) c.borderL3 else Color(0xFFCFDCF0), CircleShape) else Modifier)
        .pressable(click, CircleShape, enabled), contentAlignment = Alignment.Center) {
        Text(stringResource(label), color = color, fontSize = if (later) 15.sp else 17.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun Modifier.cardSurface(active: Boolean, field: Boolean = false): Modifier {
    val c = Dsh.colors
    val fill = if (active && !field) {
        if (c.isDark) c.selectedFill else Color(0xFFF8FBFF)
    } else if (c.isDark) c.floating else Color(0xF5FFFFFF)
    val edge = if (active) {
        if (c.isDark) c.selectionAccent else Color(0xFF558AF7)
    } else if (c.isDark) c.borderL3 else Color(0x188AA9DE)
    return fillMaxWidth().dropShadow(panel, Shadow(6.dp, Color(0x09315477), offset = DpOffset(0.dp, 2.dp)))
        .background(fill, panel).border(if (active) 1.5.dp else 1.dp, edge, panel)
}

@Composable
private fun SetupRow(label: String, icon: @Composable () -> Unit, detail: String? = null, checked: Boolean? = null,
                     access: Boolean = false, enabled: Boolean = true, onClick: () -> Unit) {
    val c = Dsh.colors
    Row(Modifier.heightIn(min = rowHeight.current).cardSurface(checked == true)
        .semantics { if (checked != null) selected = checked }
        .pressable(onClick, panel, enabled).padding(horizontal = 18.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Box(Modifier.size(29.dp), contentAlignment = Alignment.Center) { icon() }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(label, color = ink, fontSize = 16.sp, fontWeight = FontWeight.Medium, lineHeight = 20.sp)
            detail?.let { Text(it, color = if (c.isDark) c.labelSecondary else Color(0xFF627089), fontSize = 13.sp, lineHeight = 17.sp) }
        }
        if (access) Text(stringResource(if (checked == true) R.string.setup_on else R.string.setup_enable),
            fontSize = 14.sp, color = if (checked == true) {
                if (c.isDark) c.positiveInk else Color(0xFF148364)
            } else if (c.isDark) c.selectionAccent else Color(0xFF1D61D4))
        else if (checked == null) DIcon(R.drawable.setup_right, size = 19.dp, tint = if (c.isDark) c.labelTertiary else Color(0xFF8292AC))
        else Box(Modifier.size(22.dp).then(if (checked) Modifier.background(if (c.isDark) c.selectionAccent else blue, CircleShape)
            else Modifier.border(1.5.dp, if (c.isDark) c.labelTertiary else Color(0xFFBECCDF), CircleShape)), contentAlignment = Alignment.Center) {
            if (checked) DIcon(R.drawable.setup_check, size = 16.dp, tint = if (c.isDark) c.onSelectionAccent else Color.White)
        }
    }
}

@Composable
private fun SetupField(value: String, edit: (String) -> Unit, placeholder: Int, brand: String?, secret: Boolean, done: () -> Unit) {
    var reveal by remember { mutableStateOf(false) }
    var focused by remember { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    val c = Dsh.colors
    val tint = if (c.isDark) c.labelSecondary else Color(0xFF576E94)
    val label = stringResource(placeholder)
    BasicTextField(value, edit, Modifier.onFocusChanged { focused = it.isFocused }.semantics { contentDescription = label }
        .height((rowHeight.current * .895f).coerceIn(53.dp, 65.dp)).cardSurface(focused, true),
        singleLine = true, textStyle = TextStyle(color = ink, fontSize = 16.sp),
        cursorBrush = SolidColor(if (c.isDark) c.selectionAccent else Color.Black),
        visualTransformation = if (secret && !reveal) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = if (secret) KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done)
            else KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next),
        keyboardActions = KeyboardActions(onNext = { focus.moveFocus(FocusDirection.Down) }, onDone = { focus.clearFocus(); done() })) { inner ->
        Row(Modifier.fillMaxSize().padding(start = 18.dp, end = 6.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (brand != null) ProviderMark("builtin:$brand", brand, 22.dp)
            else DIcon(if (secret) R.drawable.setup_key else R.drawable.setup_link, size = 22.dp, tint = tint)
            Box(Modifier.weight(1f)) {
                if (value.isEmpty()) Text(label, fontSize = 16.sp, color = if (c.isDark) c.labelTertiary else Color(0xFF71819A))
                inner()
            }
            if (secret) Box(Modifier.size(40.dp, 46.dp).pressable({ reveal = !reveal }, CircleShape),
                contentAlignment = Alignment.Center) {
                DIcon(R.drawable.setup_eye, Modifier.drawWithContent {
                    drawContent()
                    if (reveal) drawLine(tint, Offset(size.width, size.height) * .125f, Offset(size.width, size.height) * .875f, 1.6.dp.toPx())
                }, 22.dp, tint, if (reveal) "隐藏密钥" else "显示密钥")
            }
        }
    }
}

@Composable
internal fun SetupStart(vm: SetupViewModel, onChoose: (SetupService) -> Unit, finish: () -> Unit) {
    val focus = LocalFocusManager.current
    val api = vm.service == SetupService.Api
    val listed = api && vm.choices.isNotEmpty()
    LaunchedEffect(Unit) { vm.enter(SetupService.Api) }
    LaunchedEffect(vm.address, vm.key, api) {
        if (api && vm.canFetch && !listed) { delay(420); vm.fetch() }
    }
    fun next() {
        focus.clearFocus()
        if (listed) onChoose(SetupService.Api) else if (vm.canFetch) vm.fetch()
    }
    SetupPage(vm, 1, R.string.setup_official_login, finish, null, listed || (vm.error != null && vm.canFetch), ::next) {
        if (BuildConfig.HAS_MAGPIE) {
            SetupRow(stringResource(R.string.setup_gpt), { ProviderMark("builtin:openai", "ChatGPT", 29.dp) },
                enabled = !vm.busy) { onChoose(SetupService.ChatGPT) }
            Spacer(Modifier.height(12.dp))
        }
        SetupRow(stringResource(R.string.setup_deep), { ProviderMark("builtin:deepseek-color", "DeepSeek", 29.dp) },
            enabled = !vm.busy) { onChoose(SetupService.DeepSeek) }
        val c = Dsh.colors
        val h = rowHeight.current
        Row(Modifier.padding(top = h * .51f, bottom = h * .30f), horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically) {
            val line = Modifier.weight(1f).height(1.dp).background(if (c.isDark) c.borderL3 else Color(0xFFD6E0F2))
            Spacer(line)
            Text(stringResource(R.string.setup_api_hint), color = if (c.isDark) c.labelSecondary else Color(0xFF627089), fontSize = 14.sp)
            Spacer(line)
        }
        SetupField(vm.address, vm::editAddress, R.string.setup_address, vm.brand, false, ::next)
        Spacer(Modifier.height(13.dp))
        SetupField(vm.key, vm::editKey, R.string.setup_key, null, true, ::next)
        if (vm.address.isNotBlank()) Row(Modifier.padding(start = 3.dp, top = 13.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            val valid = vm.host.isNotEmpty()
            val color = if (!valid) setupError else if (c.isDark) c.selectionAccent else Color(0xFF2462C7)
            if (listed) DIcon(R.drawable.setup_check, size = 16.dp, tint = color)
            val name = serviceNameFromHost(vm.host)
            Text(when {
                !valid -> stringResource(R.string.setup_invalid)
                vm.busy -> stringResource(R.string.setup_searching)
                listed -> "$name · ${vm.choices.size} 个模型"
                else -> name
            }, color = color, fontSize = 13.sp)
        }
    }
}

@Composable
private fun SetupHint(text: String, brand: String? = null) {
    Row(Modifier.offset(y = (-8).dp).padding(bottom = 16.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (brand != null) ProviderMark("builtin:$brand", text, 20.dp)
        Text(text, color = hint, fontSize = 14.sp, lineHeight = 22.sp)
    }
}

@Composable
internal fun SetupModel(vm: SetupViewModel, service: SetupService, back: () -> Unit,
                        permissions: () -> Unit, finish: () -> Unit) {
    val account by vm.account.state.collectAsStateWithLifecycle()
    val catalog by vm.catalog.collectAsStateWithLifecycle()
    val chat = if (service == SetupService.ChatGPT) hiltViewModel<MagpieAccountsViewModel>() else null
    var started by rememberSaveable(service) { mutableStateOf(false) }
    LaunchedEffect(service, account.signedIn, catalog) {
        vm.enter(service)
        vm.updateAccountChoices()
        if (!started) {
            started = true
            if (service == SetupService.DeepSeek && !account.signedIn) vm.account.startSignIn()
            if (chat != null && vm.choices.isEmpty()) chat.signIn(SETUP_CHATGPT)
        }
    }
    val (name, brand) = when (service) {
        SetupService.ChatGPT -> "ChatGPT" to "openai"
        SetupService.DeepSeek -> "DeepSeek" to "deepseek-color"
        SetupService.Api -> serviceNameFromHost(vm.host) to vm.brand
    }
    SetupPage(vm, 2, R.string.setup_config, finish, back, service == vm.service && vm.ready, permissions) {
        SetupHint(name, brand)
        if (chat != null) {
            val state by chat.state.collectAsStateWithLifecycle()
            val uri = androidx.compose.ui.platform.LocalUriHandler.current
            LaunchedEffect(state.signIn?.id) { state.signIn?.let { runCatching { uri.openUri(it.url) } } }
            state.error?.let { Text(stringResource(it), color = setupError) }
        }
        if (service == vm.service) Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            vm.choices.forEach { model ->
                val mark = when {
                    model.id.contains("deepseek", true) -> "deepseek-color"
                    model.id.contains("gpt", true) -> "openai"
                    model.id.contains("claude", true) -> "claude-color"
                    model.id.contains("gemini", true) -> "gemini-color"
                    model.id.contains("qwen", true) -> "qwen-color"
                    else -> brand
                }
                SetupRow(model.label, {
                    if (mark != null) ProviderMark("builtin:$mark", model.label, 29.dp)
                    else DIcon(R.drawable.setup_link, size = 29.dp, tint = feature)
                }, checked = model.id == vm.selected) { vm.select(model.id) }
            }
        }
    }
}

@Composable
internal fun SetupPermissions(vm: SetupViewModel, sessionId: String, back: () -> Unit, next: () -> Unit, finish: () -> Unit) {
    val context = LocalContext.current
    val refresh = resumeTick()
    var revision by remember { mutableIntStateOf(0) }
    val runtime = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { revision++ }
    val screen = rememberScreenAccess()
    SetupPage(vm, 3, R.string.setup_permissions_title, finish, back, true, next, { vm.save(sessionId, finish) }) {
        SetupHint(stringResource(R.string.setup_permissions_hint))
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            @Composable fun permission(id: String, title: Int, detail: Int, icon: Int) {
                val item = PermissionCatalog.byId(id)?.takeIf { it.available(context) } ?: return
                val access = id == "accessibility"
                val granted = if (access) screen.connected else remember(refresh, revision, id) {
                    runCatching { item.check(context) }.getOrDefault(false)
                }
                SetupRow(stringResource(title), { DIcon(icon, size = 29.dp, tint = feature) },
                    stringResource(detail), granted, access = true, enabled = !access || screen.canOpen) {
                    val permissions = item.runtime
                    if (access) screen.open()
                    else if (permissions != null && !granted) runtime.launch(permissions.toTypedArray())
                    else runCatching { context.startActivity(item.intent(context) ?: PermissionCatalog.appDetails(context)) }
                        .onFailure { runCatching { context.startActivity(PermissionCatalog.appDetails(context)) } }
                }
            }
            permission("notifications", R.string.setup_notify, R.string.setup_notify_detail, R.drawable.setup_bell)
            permission("accessibility", R.string.setup_access, R.string.setup_access_detail, R.drawable.setup_screen)
            permission("notif_access", R.string.setup_read, R.string.setup_read_detail, R.drawable.setup_read)
        }
    }
}

@Composable
internal fun SetupEnhancements(vm: SetupViewModel, sessionId: String, back: () -> Unit, finish: () -> Unit) {
    var linux by rememberSaveable { mutableStateOf(true) }
    var kit by rememberSaveable { mutableStateOf(false) }
    val activity = LocalContext.current.findActivity() as ComponentActivity
    val modules = remember(activity) { ViewModelProvider(activity)[LinuxSetupViewModel::class.java] }
    val state by modules.state.collectAsStateWithLifecycle()
    LaunchedEffect(modules) { modules.refresh() }
    SetupPage(vm, 4, R.string.setup_enhancements_title, finish, back, linux && state.checked && !state.busy,
        next = { vm.save(sessionId) { modules.installMissing(kit); finish() } },
        later = { vm.save(sessionId, finish) }) {
        SetupHint(stringResource(R.string.setup_enhancements_hint))
        SetupRow(stringResource(R.string.setup_linux_v2), { DIcon(R.drawable.setup_terminal, size = 29.dp, tint = feature) },
            stringResource(R.string.setup_linux_detail), linux) { linux = !linux; if (!linux) kit = false }
        Spacer(Modifier.height(12.dp))
        SetupRow(stringResource(R.string.setup_programming_tools), { DIcon(R.drawable.setup_code, size = 29.dp, tint = feature) },
            stringResource(R.string.setup_kit_detail), kit) { kit = !kit; if (kit) linux = true }
    }
}
