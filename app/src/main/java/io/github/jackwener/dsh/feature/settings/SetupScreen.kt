package io.github.jackwener.dsh.feature.settings

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.jackwener.dsh.BuildConfig
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.*
import io.github.jackwener.dsh.core.provider.CUSTOM

private val panel = RoundedCornerShape(21.dp)
private val blue = Color(0xFF345BD6)

@Composable
internal fun SetupPage(vm: SetupViewModel, step: Int, finish: () -> Unit, back: (() -> Unit)? = null,
                       footer: @Composable ColumnScope.() -> Unit, content: @Composable ColumnScope.() -> Unit) {
    val c = Dsh.colors
    val background = if (c.isDark) listOf(c.bgLayer2, c.bgBase) else
        listOf(Color(0xFFEAF1FF), Color(0xFFF0F1FF), Color(0xFFF7F9FE))
    LaunchedEffect(vm.finished) { if (vm.finished) finish() }
    BackHandler(vm.canCancelFetch) { vm.cancelFetch() }
    Column(Modifier.fillMaxSize().background(Brush.verticalGradient(background)).statusBarsPadding()
        .navigationBarsPadding().imePadding().widthIn(max = 560.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.fillMaxWidth().height(54.dp), contentAlignment = Alignment.Center) {
            if (back != null) IconBtn(R.drawable.dsw_chevron_left_outline, back, Modifier.align(Alignment.CenterStart).padding(start = 10.dp),
                contentDescription = stringResource(R.string.back), size = 48.dp, iconSize = 22.dp, enabled = !vm.busy)
            Row(Modifier.semantics { progressBarRangeInfo = ProgressBarRangeInfo(step.toFloat(), 1f..3f, 1) },
                horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                repeat(3) { i -> Box(Modifier.size(39.dp, 5.dp).background(if (i < step) c.selectionAccent else c.selectionAccent.copy(alpha = .16f), CircleShape)) }
            }
        }
        Column(Modifier.weight(1f).widthIn(max = 560.dp).fillMaxWidth().padding(horizontal = 24.dp), content = content)
        Column(Modifier.widthIn(max = 560.dp).fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(5.dp)) {
            vm.error?.let { Text(stringResource(it), color = c.error, style = DshType.s14) }
            footer()
        }
    }
}

@Composable
internal fun SetupAction(label: Int, enabled: Boolean, onClick: () -> Unit) {
    Box(Modifier.fillMaxWidth().heightIn(min = 56.dp).clip(CircleShape).background(if (enabled) blue else blue.copy(alpha = .46f))
        .pressable(onClick, CircleShape, enabled = enabled, onClickLabel = stringResource(label))
        .padding(12.dp), contentAlignment = Alignment.Center) {
        Text(stringResource(label), color = Color.White, style = DshType.base16m, textAlign = TextAlign.Center)
    }
}

@Composable
internal fun SetupRow(label: String, icon: @Composable () -> Unit, detail: String? = null, status: String? = null,
                      enabled: Boolean = true, onClick: () -> Unit) {
    val c = Dsh.colors
    Row(Modifier.fillMaxWidth().heightIn(min = 68.dp).clip(panel).background(if (c.isDark) c.bgModule else Color.White)
        .pressable(onClick, panel, enabled = enabled, onClickLabel = label).padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        icon()
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(label, style = DshType.base16m, color = c.labelPrimary)
            detail?.let { Text(it, style = DshType.xs13, color = c.labelSecondary) }
        }
        if (status != null) Text(status, style = DshType.xs13m, color = if (enabled) c.selectionAccent else c.labelSecondary)
        else DIcon(R.drawable.dsw_chevron_right_outline, tint = c.labelTertiary)
    }
}

@Composable
internal fun SetupStart(vm: SetupViewModel, onChoose: (SetupService) -> Unit, finish: () -> Unit) {
    val c = Dsh.colors
    SetupPage(vm, 1, finish, footer = {
        DButton(stringResource(R.string.setup_later), vm::skip, variant = BtnVariant.Ghost, enabled = !vm.busy)
    }) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(vertical = 16.dp),
            verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
            SugarMark(148.dp)
            Spacer(Modifier.height(20.dp))
            Text(stringResource(R.string.setup_service), style = DshType.display30, color = c.labelPrimary, textAlign = TextAlign.Center)
            if (BuildConfig.HAS_MAGPIE) Text(stringResource(R.string.setup_hint), Modifier.padding(top = 10.dp), style = DshType.base16, color = c.labelSecondary)
            Spacer(Modifier.height(36.dp))
            if (BuildConfig.HAS_MAGPIE) {
                SetupRow(stringResource(R.string.setup_gpt), { ProviderMark("builtin:openai", "ChatGPT") }, enabled = !vm.busy) { onChoose(SetupService.ChatGPT) }
                Spacer(Modifier.height(12.dp))
            }
            SetupRow(stringResource(R.string.setup_deep), { ProviderMark("builtin:deepseek-color", "DeepSeek") }, enabled = !vm.busy) { onChoose(SetupService.DeepSeek) }
            if (BuildConfig.HAS_MAGPIE) {
                Spacer(Modifier.height(12.dp))
                SetupRow(stringResource(R.string.onb_use_key), { DIcon(R.drawable.phone_shield, size = 32.dp, tint = c.selectionAccent) }, enabled = !vm.busy) { onChoose(SetupService.Api) }
            }
        }
    }
}

@Composable
internal fun SetupModel(vm: SetupViewModel, sessionId: String, service: SetupService, back: () -> Unit,
                        permissions: () -> Unit, finish: () -> Unit) {
    val focus = LocalFocusManager.current
    val account by vm.account.state.collectAsStateWithLifecycle()
    val catalog by vm.catalog.collectAsStateWithLifecycle()
    val api = service == SetupService.Api
    var started by rememberSaveable(service) { mutableStateOf(false) }
    LaunchedEffect(service, account.signedIn, catalog) {
        vm.enter(service)
        vm.updateAccountChoices()
        if (service == SetupService.DeepSeek && !started && !account.signedIn) {
            started = true
            vm.account.startSignIn()
        }
    }
    val ready = service == vm.service && vm.ready
    SetupPage(vm, 2, finish, back, footer = {
        if (ready) {
            SetupAction(R.string.setup_save, !vm.busy) { focus.clearFocus(); vm.save(sessionId) }
            DButton(stringResource(R.string.setup_optional), { focus.clearFocus(); permissions() },
                enabled = !vm.busy, variant = BtnVariant.Ghost)
        } else if (api) {
            SetupAction(if (vm.busy) R.string.magpie_fetching_models else R.string.magpie_fetch_models, vm.canFetch && !vm.busy) {
                focus.clearFocus(); vm.fetch()
            }
        }
    }) {
        LazyColumn(Modifier.fillMaxSize().selectableGroup(), contentPadding = PaddingValues(top = 32.dp, bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)) {
            item { Text(stringResource(R.string.setup_config), Modifier.padding(bottom = 14.dp), style = DshType.display30, color = Dsh.colors.labelPrimary) }
            if (api) item { ApiForm(vm) }
            else item {
                val gpt = service == SetupService.ChatGPT
                val name = if (gpt) "ChatGPT" else "DeepSeek"
                Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    ProviderMark(if (gpt) "builtin:openai" else "builtin:deepseek-color", name)
                    Text(name, Modifier.weight(1f), style = DshType.base16m, color = Dsh.colors.labelPrimary)
                    if (ready) Text(stringResource(R.string.deepseek_official_signed_in), style = DshType.s14, color = Dsh.colors.selectionAccent)
                }
            }
            if (ready) items(vm.choices, key = { it.id }) { model ->
                val checked = model.id == vm.selected
                val c = Dsh.colors
                Row(Modifier.fillMaxWidth().heightIn(min = 64.dp)
                    .choiceTile(checked, panel, enabled = !vm.busy,
                        idle = if (c.isDark) c.bgModule else Color.White, role = Role.RadioButton) {
                        focus.clearFocus(); vm.select(model.id)
                    }
                    .padding(16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(model.label, Modifier.weight(1f), color = if (checked) c.selectionAccent else c.labelPrimary, style = DshType.base16m)
                    if (checked) DIcon(R.drawable.dsw_check_circle_fill, size = 23.dp, tint = c.selectionAccent)
                    else Box(Modifier.size(22.dp).border(1.dp, c.labelTertiary, CircleShape))
                }
            }
        }
    }
}

@Composable
private fun ApiForm(vm: SetupViewModel) {
    var menu by remember { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    val custom = stringResource(R.string.ms_custom)
    fun label(id: String) = when (id) { "deepseek" -> "DeepSeek API"; "openai" -> "OpenAI"; "xhyapi" -> "小黄鸭"; else -> custom }
    @Composable fun brand(id: String) {
        if (id == CUSTOM) DIcon(R.drawable.dsw_browse_outline, size = 26.dp, tint = Dsh.colors.selectionAccent)
        else ProviderMark(checkNotNull(io.github.jackwener.dsh.core.provider.presetOf(id)).builtinMark(), label(id))
    }
    Column(verticalArrangement = Arrangement.spacedBy(15.dp)) {
        SetupRow(label(vm.preset), { brand(vm.preset) }, enabled = !vm.busy) { focus.clearFocus(); menu = true }
        SettingsField(vm.address, vm::editAddress, stringResource(R.string.setup_address), enabled = !vm.busy && vm.preset == CUSTOM,
            keyboardType = KeyboardType.Uri, placeholder = "https://api.example.com/v1")
        SettingsField(vm.key, vm::editKey, "API Key", secret = true, enabled = !vm.busy, keyboardType = KeyboardType.Password)
    }
    if (menu) SettingsPanel(stringResource(R.string.setup_endpoint), { menu = false }) {
        listOf("deepseek", "openai", "xhyapi", CUSTOM).forEach { id ->
            SetupRow(label(id), { brand(id) }) { vm.choosePreset(id); menu = false }
        }
    }
}

@Composable
internal fun SetupPermissions(vm: SetupViewModel, sessionId: String, back: () -> Unit, finish: () -> Unit) {
    val context = LocalContext.current
    val refresh = resumeTick()
    val runtime = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { }
    val screen = rememberScreenAccess()
    val permissionIds = listOf("notifications", "accessibility", "notif_access")
    val permissions = remember(context, refresh) { permissionIds.mapNotNull { id ->
        PermissionCatalog.byId(id)?.takeIf { it.available(context) }?.let { it to runCatching { it.check(context) }.getOrDefault(false) }
    } }
    val c = Dsh.colors
    SetupPage(vm, 3, finish, back, footer = {
        SetupAction(R.string.setup_save, !vm.busy) { vm.save(sessionId) }
        DButton(stringResource(R.string.setup_permissions_later), { vm.save(sessionId) }, variant = BtnVariant.Ghost, enabled = !vm.busy)
    }) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(top = 28.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text(stringResource(R.string.setup_permissions_title), style = DshType.display30, color = c.labelPrimary)
            Text(stringResource(R.string.setup_permissions_hint), style = DshType.base16, color = c.labelSecondary)
            permissions.forEach { (item, granted) ->
                if (item.id == "accessibility") {
                    val status = screen.state.label ?: R.string.open_system_settings
                    SetupRow(item.title(isZh()), detail = screen.state.hint?.let { stringResource(it) } ?: item.why(isZh()),
                        status = stringResource(status), enabled = screen.canOpen,
                        icon = { StateDot(if (screen.connected) DotKind.Done else DotKind.Idle) }, onClick = screen.open)
                    return@forEach
                }
                val status = if (granted) stringResource(R.string.granted) else stringResource(R.string.open_system_settings)
                SetupRow(item.title(isZh()), detail = item.why(isZh()), status = status,
                    icon = { StateDot(if (granted) DotKind.Done else DotKind.Idle) }) {
                    val runtimePermissions = item.runtime
                    if (runtimePermissions != null && !granted) runtime.launch(runtimePermissions.toTypedArray())
                    else runCatching { context.startActivity(item.intent(context) ?: PermissionCatalog.appDetails(context)) }
                        .onFailure { runCatching { context.startActivity(PermissionCatalog.appDetails(context)) } }
                }
            }
        }
    }
}
