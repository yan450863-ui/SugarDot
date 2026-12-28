package io.github.jackwener.dsh.feature.settings

import io.github.jackwener.dsh.core.designsystem.BoundedBottomSheet
import io.github.jackwener.dsh.core.designsystem.pressable
import android.content.Intent
import io.github.jackwener.dsh.core.engine.EngineRuntimeEnv
import io.github.jackwener.dsh.core.platform.AppLanguage
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.LocalUriHandler
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.jackwener.dsh.BuildConfig
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.data.BusySend
import io.github.jackwener.dsh.core.data.ThemeMode
import io.github.jackwener.dsh.core.data.Effort
import io.github.jackwener.dsh.core.designsystem.BtnSize
import io.github.jackwener.dsh.core.designsystem.findActivity
import io.github.jackwener.dsh.core.designsystem.BtnVariant
import io.github.jackwener.dsh.core.designsystem.DButton
import io.github.jackwener.dsh.core.designsystem.DIcon
import io.github.jackwener.dsh.core.designsystem.DInput
import io.github.jackwener.dsh.core.designsystem.DDialog
import io.github.jackwener.dsh.core.designsystem.DSwitch
import io.github.jackwener.dsh.core.designsystem.DTopBar
import io.github.jackwener.dsh.core.designsystem.DotKind
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.FilterPill
import io.github.jackwener.dsh.core.designsystem.Fmt
import io.github.jackwener.dsh.core.designsystem.Hairline
import io.github.jackwener.dsh.core.designsystem.HDivider
import io.github.jackwener.dsh.core.designsystem.IconBtn
import io.github.jackwener.dsh.core.designsystem.LocalSugarSettings
import io.github.jackwener.dsh.core.designsystem.FeedbackHost
import io.github.jackwener.dsh.core.designsystem.LocalDshColors
import io.github.jackwener.dsh.core.designsystem.SettingsDsh
import io.github.jackwener.dsh.core.designsystem.schemeOf
import io.github.jackwener.dsh.core.designsystem.Radius
import io.github.jackwener.dsh.core.designsystem.SettingsCard
import io.github.jackwener.dsh.core.designsystem.SettingsRow
import io.github.jackwener.dsh.core.designsystem.SettingsRowIcon
import io.github.jackwener.dsh.core.designsystem.Segmented
import io.github.jackwener.dsh.core.designsystem.StateDot
import io.github.jackwener.dsh.core.designsystem.Tag
import io.github.jackwener.dsh.core.designsystem.Tone
import io.github.jackwener.dsh.core.diagnostics.Redactor
import io.github.jackwener.dsh.core.engine.EngineState
import io.github.jackwener.dsh.core.magpie.MAGPIE_PRESET
import io.github.jackwener.dsh.core.model.ToolGroup
import io.github.jackwener.dsh.core.designsystem.LocalSearchPanel
import io.github.jackwener.dsh.core.designsystem.LocalSearchTarget
import io.github.jackwener.dsh.core.designsystem.settingSearchTarget
import io.github.jackwener.dsh.core.provider.PRESETS
import io.github.jackwener.dsh.core.provider.CUSTOM
import io.github.jackwener.dsh.core.provider.NATIVE_DEEPSEEK
import io.github.jackwener.dsh.feature.account.DeepSeekOfficialMark
import io.github.jackwener.dsh.feature.conversation.HomeViewModel
import io.github.jackwener.dsh.nav.AppNotesRoute
import io.github.jackwener.dsh.nav.AutomationRoute
import io.github.jackwener.dsh.nav.MagpieRoute
import io.github.jackwener.dsh.nav.NotifAppsRoute
import io.github.jackwener.dsh.nav.ProviderRoute
import io.github.jackwener.dsh.nav.Route
import io.github.jackwener.dsh.nav.SectionRoute
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private fun openKeyPage(context: android.content.Context) {
    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://platform.deepseek.com/api_keys")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
}

@Composable
fun isZh(): Boolean = LocalConfiguration.current.locales[0].language == "zh"

enum class SettingsSection(val label: Int, val icon: Int) {
    Account(R.string.acct_nav, R.drawable.dsw_user_outline), General(R.string.set_entry_points, R.drawable.dsw_panel_left_outline),
    Memory(R.string.memory_settings, R.drawable.dsw_context_injection_outline),
    VisualReplies(R.string.vr_title, R.drawable.sugar_gallery),
    Model(R.string.set_model, R.drawable.dsw_database_outline), Agent(R.string.settings_agent_experience, R.drawable.dsw_skill_outline),
    Magpie(R.string.magpie_gateway, R.drawable.dsw_api_outline),
    LegacyProviders(R.string.magpie_legacy_providers, R.drawable.dsw_archive_off_outline),
    Routing(R.string.routing_balance, R.drawable.dsw_branch_outline),
    WebSearch(R.string.search_settings_title, R.drawable.dsw_search_outline),
    ChatFolders(R.string.chat_folders_title, R.drawable.dsw_folder_open_outline),
    SystemPresets(R.string.system_presets_title, R.drawable.dsw_agent_preset_outline),
    FunctionModels(R.string.settings_default_capabilities, R.drawable.dsw_context_injection_outline),
    Extensions(R.string.set_extensions, R.drawable.dsw_cordis_plugin_outline),
    /** 远程主机 (#51): computers whose dsh the app drives over SSH. */
    Remote(R.string.set_remote, R.drawable.dsw_workspace_tree_outline),
    Usage(R.string.set_usage, R.drawable.dsw_gauge_outline), Privacy(R.string.privacy_title, R.drawable.dsw_shield_outline), Phone(R.string.phone_access_title, R.drawable.dsw_perm_full_access),
    About(R.string.set_about, R.drawable.dsw_info_outline),
    GettingStarted(R.string.getting_started, R.drawable.dsw_question_outline),
    OptimizationFeedback(R.string.optimization_feedback, R.drawable.dsw_edit_outline),
    GitHubLogin(R.string.settings_github_login, R.drawable.dsw_globe_outline),
    AppUpdate(R.string.upd_app_title, R.drawable.dsw_download_outline),
    ReleaseHistory(R.string.release_history_title, R.drawable.dsw_flat_list_outline),
    NetworkDiagnosis(R.string.network_diagnosis_title, R.drawable.dsw_inspect_outline),
    ExportFolders(R.string.app_authorization_storage, R.drawable.dsw_data_outline),
    MultiApp(R.string.multi_app_title, R.drawable.dsw_share_outline),
    CapabilityChecks(R.string.capability_check_title, R.drawable.dsw_check_circle_outline),
    Keychain(R.string.kc_title, R.drawable.dsw_shield_outline),
    Backup(R.string.backup_title, R.drawable.dsw_archive_outline);
    companion object {
        fun of(name: String?): SettingsSection? = when {
            name.equals("Account", true) -> Model
            name.equals("Maintenance", true) -> About
            else -> entries.firstOrNull { it.name.equals(name, true) }
        }
    }
}

/**
 * A settings page: top bar (Back = up one level, the same as system Back) over one scrolling
 * column. Every settings page is its own destination (nav.Routes), so there is no in-page back logic.
 */
@Composable
fun SettingsPage(title: String, onBack: () -> Unit, actions: @Composable () -> Unit = {},
                 footer: @Composable () -> Unit = {}, header: @Composable () -> Unit = {},
                 scroll: androidx.compose.foundation.ScrollState = rememberScrollState(), scrollContent: Boolean = true, serviceStyle: Boolean = false,
                 content: @Composable () -> Unit) {
    val colors = if (Dsh.colors.isDark) Dsh.colors else SettingsDsh
    CompositionLocalProvider(LocalSugarSettings provides true, LocalDshColors provides colors) {
        MaterialTheme(colorScheme = schemeOf(colors)) {
            val backdrop = if (serviceStyle) Brush.linearGradient(listOf(
                androidx.compose.ui.graphics.lerp(colors.bgBase, colors.info, .095f),
                androidx.compose.ui.graphics.lerp(colors.bgBase, colors.kindTools, .078f), colors.bgBase),
                end = androidx.compose.ui.geometry.Offset(950f, 620f)) else Brush.verticalGradient(
                    0f to Dsh.colors.brandPrimary.copy(alpha = .045f),
                    .22f to Dsh.colors.bgBase,
                    1f to Dsh.colors.bgBase,
                )
            FeedbackHost {
            Column(Modifier.fillMaxSize().background(colors.bgBase).background(backdrop).statusBarsPadding().imePadding(),
                horizontalAlignment = Alignment.CenterHorizontally) {
                Row(Modifier.widthIn(max = 640.dp).fillMaxWidth().heightIn(min = 60.dp).padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(Modifier.size(48.dp).pressable(onBack, CircleShape, onClickLabel = stringResource(R.string.back)),
                        contentAlignment = Alignment.Center) {
                        DIcon(R.drawable.dsw_chevron_left_outline, size = 19.dp,
                            contentDescription = stringResource(R.string.back), tint = colors.labelPrimary)
                    }
                    Text(title, Modifier.weight(1f), style = if (serviceStyle) DshType.xl24.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.Bold) else DshType.l20, color = Dsh.colors.labelPrimary,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                    actions()
                }
                Column(Modifier.widthIn(max = 640.dp).fillMaxWidth()) { header() }
                // Apply IME insets before scrolling so visible editor controls stay above the keyboard.
                Column(Modifier.widthIn(max = 640.dp).weight(1f).fillMaxWidth()
                    .then(if (scrollContent) Modifier.verticalScroll(scroll) else Modifier)
                    .padding(start = 16.dp, end = 16.dp, top = 6.dp, bottom = if (scrollContent) 28.dp else 0.dp)) {
                    content()
                }
                Column(Modifier.widthIn(max = 640.dp).fillMaxWidth().navigationBarsPadding()) { footer() }
            }
            }
        }
    }
}

/** Settings overview with related preferences together and destinations for detailed configuration. */
@Composable
fun SettingsIndexScreen(home: HomeViewModel, onBack: () -> Unit, open: (Route) -> Unit, vm: SettingsViewModel = hiltViewModel()) {
    SettingsOverview(onBack) { query ->
        val focus = androidx.compose.ui.platform.LocalFocusManager.current
        SettingsIndex(vm, home, open = { focus.clearFocus(); open(it) }, query = query)
    }
}

/** One settings section page; its sub-pages are opened with [open]. [onTop]: the current page (sheets show on one page only). */
@Composable
fun SettingsSectionScreen(section: SettingsSection, home: HomeViewModel, onBack: () -> Unit, open: (Route) -> Unit, onTop: Boolean = true, vm: SettingsViewModel = hiltViewModel(), function: String? = null,
                          target: String? = null, panel: String? = null) {
    val modelServices = section in setOf(SettingsSection.Account, SettingsSection.Model, SettingsSection.Magpie,
        SettingsSection.LegacyProviders, SettingsSection.Routing)
    var usageInfo by rememberSaveable { mutableStateOf(false) }
    var searchingServices by rememberSaveable { mutableStateOf(false) }
    var providersOpen by rememberSaveable { mutableStateOf(panel == "addProvider") }
    var chatGptSignIn by remember { mutableStateOf(false) }
    val about = if (section == SettingsSection.About) aboutSearchRoute(LocalContext.current, target, panel) else null
    CompositionLocalProvider(LocalSearchTarget provides (if (about != null) about.target else target),
        LocalSearchPanel provides (if (about != null) about.panel else panel)) {
        SettingsPage(stringResource(when {
            section == SettingsSection.CapabilityChecks -> R.string.settings_model_test
            section == SettingsSection.WebSearch -> R.string.overview_install
            section == SettingsSection.Magpie && BuildConfig.HAS_MAGPIE -> R.string.set_model
            else -> section.label
        }), onBack, actions = {
            if (section == SettingsSection.Extensions) io.github.jackwener.dsh.feature.extensions.ExtensionActions()
            if (section == SettingsSection.Usage) IconBtn(R.drawable.dsw_info_outline, { usageInfo = true },
                contentDescription = "统计说明", size = 48.dp, iconSize = 20.dp, tint = Dsh.colors.labelSecondary)
            if (modelServices) {
                ServiceTool(R.drawable.dsw_search_outline, stringResource(R.string.search_models)) { searchingServices = !searchingServices }
                ServiceTool(R.drawable.dsw_plus_outline, stringResource(R.string.provider_unified_add), primary = true) { providersOpen = true }
            }
        }, serviceStyle = modelServices || section == SettingsSection.Usage, scrollContent = section != SettingsSection.Extensions && section != SettingsSection.Memory) {
            val addProvider = { open(SectionRoute(SettingsSection.Model, panel = "addProvider")) }
            when (section) {
                SettingsSection.Memory -> {
                    val context = LocalContext.current
                    io.github.jackwener.dsh.feature.conversation.ChatRecordsPanel(
                        io.github.jackwener.dsh.feature.conversation.ChatRecordsRequest(io.github.jackwener.dsh.core.mainchat.RecordKind.MEMORY),
                        allProjects = true, projectName = { home.workspaceRepository.project(it)?.name },
                        projectIds = home.workspaceRepository.state.collectAsStateWithLifecycle().value.projects.map { it.id }
                    ) { android.widget.Toast.makeText(context, it.label, android.widget.Toast.LENGTH_SHORT).show() }
                }
                SettingsSection.Keychain -> ConnectionsPage(vm,
                    returnToChat = if (panel == "github-connect" && onTop) onBack else null) { open(SectionRoute(it)) }
                SettingsSection.VisualReplies -> VisualReplySettings(vm)
                SettingsSection.General -> GeneralSection(vm)
                SettingsSection.Account, SettingsSection.Model, SettingsSection.Magpie,
                SettingsSection.LegacyProviders, SettingsSection.Routing -> MagpieSettings(open,
                    requestChatGptSignIn = chatGptSignIn, onSignInPrompt = { chatGptSignIn = false },
                    searching = searchingServices, closeSearch = { searchingServices = false }, settings = vm)
                SettingsSection.Agent -> {
                    LaunchedEffect(Unit) { open(AppNotesRoute) }
                }
                SettingsSection.WebSearch -> BuiltinSearchCard()
                SettingsSection.ChatFolders -> ChatFolderSettings(vm.workspaces)
                SettingsSection.SystemPresets -> SystemPresetSettings()
                SettingsSection.FunctionModels -> FunctionModelsSection(vm, addProvider, open,
                    FunctionModelGroup.entries.firstOrNull { it.name == function })
                SettingsSection.Extensions -> io.github.jackwener.dsh.feature.extensions.ExtensionsSection(open, onTop)
                SettingsSection.Remote -> RemoteSection(hiltViewModel(), { home.setWorkspace(it) }) { open(io.github.jackwener.dsh.nav.RemoteHostRoute(it)) }
                SettingsSection.Usage -> MagpieUsageSection(usageInfo, { usageInfo = false })
                SettingsSection.Privacy -> PrivacySettings(vm)
                SettingsSection.Phone -> PhoneSection(vm) { open(NotifAppsRoute) }
                SettingsSection.About -> AboutSection(
                    vm = vm, onTop = onTop,
                    openGuide = { open(SectionRoute(SettingsSection.GettingStarted)) },
                    openUpdate = { open(SectionRoute(SettingsSection.AppUpdate)) },
                    openHistory = { open(SectionRoute(SettingsSection.ReleaseHistory)) },
                    openNetwork = { open(SectionRoute(SettingsSection.NetworkDiagnosis)) },
                    openFeedback = { open(SectionRoute(SettingsSection.OptimizationFeedback)) })
                SettingsSection.GettingStarted -> GettingStartedSection { open(SectionRoute(it)) }
                SettingsSection.OptimizationFeedback -> OptimizationFeedbackSection(
                    openGitHubLogin = { open(SectionRoute(SettingsSection.GitHubLogin)) }, onTop = onTop)
                SettingsSection.GitHubLogin -> GitHubLoginSection()
                SettingsSection.AppUpdate -> AppUpdateSection(vm,
                    openHistory = { open(SectionRoute(SettingsSection.ReleaseHistory)) })
                SettingsSection.ReleaseHistory -> ReleaseHistorySection()
                SettingsSection.NetworkDiagnosis -> NetworkDiagnosisSection()
                SettingsSection.ExportFolders -> SettingsCard { io.github.jackwener.dsh.feature.sessiondetails.AgentExportPermissionRows() }
                SettingsSection.MultiApp -> MultiAppSettings(vm) { open(SectionRoute(it)) }
                SettingsSection.CapabilityChecks -> CapabilityChecks(vm, { open(SectionRoute(it)) }, modelOnly = true)
                SettingsSection.Backup -> BackupSettings()
            }
            if (providersOpen) {
                AddProviderDialog(
                    dismiss = { providersOpen = false },
                    open = open,
                    signIn = { chatGptSignIn = true },
                )
            }
        }
    }
}

@Composable
private fun AddProviderDialog(dismiss: () -> Unit, open: (Route) -> Unit, signIn: () -> Unit) {
    var query by remember { mutableStateOf("") }
    fun matches(text: String) = text.contains(query.trim(), ignoreCase = true)
    fun provider(preset: String?) = open(MagpieRoute(MagpiePageKind.Provider.name, preset = preset))
    ServiceSheet(stringResource(R.string.provider_unified_add), dismiss, header = {
        SettingsSearch(query) { query = it }
    }) {
        val custom = stringResource(R.string.ms_custom)
        if (matches(custom)) SettingsLink(custom, icon = R.drawable.dsw_plus_outline, divider = false,
            onClick = { dismiss(); provider(null) })
        if (matches("ChatGPT") || matches("DeepSeek")) {
            ServiceHeading(R.string.provider_unified_account)
            SettingsCard {
                if (matches("ChatGPT")) SettingsRow("ChatGPT", divider = false, leading = { ProviderMark("builtin:openai", "ChatGPT", 27.dp) }, onClick = { dismiss(); signIn() })
                if (matches("DeepSeek")) SettingsRow("DeepSeek", divider = matches("ChatGPT"), leading = { ProviderMark("builtin:deepseek-color", "DeepSeek", 27.dp) },
                    onClick = { dismiss(); open(ProviderRoute(id = NATIVE_DEEPSEEK)) })
            }
        }
        val (local, cloud) = PRESETS.filter { it.id != CUSTOM && matches(it.name + " " + it.id) }.partition { it.localHint != null }
        for ((label, items) in listOf(R.string.ms_common to cloud, R.string.ms_local to local)) {
            if (items.isEmpty()) continue
            ServiceHeading(label)
            SettingsCard { items.forEachIndexed { i, preset ->
                SettingsRow(if (preset.id == "deepseek") "DeepSeek API" else preset.name, divider = i > 0,
                    leading = { ProviderMark("builtin:${preset.id}", preset.name, 27.dp) },
                    onClick = { dismiss(); provider(preset.id) })
            } }
        }
        if (local.isEmpty() && cloud.isEmpty() && !matches(custom) && !matches("ChatGPT") && !matches("DeepSeek")) {
            Text(stringResource(R.string.ms_empty), Modifier.padding(16.dp), color = Dsh.colors.labelSecondary)
        }
    }
}

/** 模型服务 → a provider: the preset picker (a preset opens the editor as the next level), or the editor; [onDone] returns to 模型服务. */
@Composable
fun ProviderScreen(route: ProviderRoute, onBack: () -> Unit, open: (Route) -> Unit, onDone: () -> Unit, vm: SettingsViewModel = hiltViewModel()) {
    val official = route.id == io.github.jackwener.dsh.core.provider.NATIVE_DEEPSEEK || route.preset == "deepseek"
    SettingsPage(stringResource(if (official) R.string.deepseek_official_title else R.string.prov_title), onBack,
        actions = { if (official) io.github.jackwener.dsh.feature.account.DeepSeekAccountAction(vm.account) }) {
        if (official) DeepSeekProviderPage(vm)
        else ProviderPage(vm, route.id ?: NEW_PROVIDER, route.preset, onPreset = { open(ProviderRoute(preset = it)) }, onDone = onDone)
    }
}

/** 远程主机 → a host (edit), or a new one (null). */
@Composable
fun RemoteHostScreen(id: String?, onBack: () -> Unit, vm: RemoteViewModel = hiltViewModel()) =
    SettingsPage(stringResource(if (id == null) R.string.remote_add else R.string.remote_edit), onBack) { RemoteHostPage(vm, id, onDone = onBack) }

@Composable
private fun SettingsIndex(vm: SettingsViewModel, home: HomeViewModel, open: (Route) -> Unit, query: String) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    val model = settings.choice
    val modelName = model.provider?.modelNames?.get(model.model) ?: model.model.takeIf { it.isNotBlank() }
    var folderTab by rememberSaveable { mutableStateOf<Boolean?>(null) }
    folderTab?.let { AgentFolderSheet(vm.workspaces, initiallyExternal = it) { folderTab = null } }
    val onOpen: (SettingsSection) -> Unit = { open(SectionRoute(it)) }
    val installed = installationSummary()
    val themes = ThemeMode.entries.map { mode ->
        stringResource(when (mode) {
            ThemeMode.System -> R.string.theme_system
            ThemeMode.Light -> R.string.theme_light
            ThemeMode.Dark -> R.string.theme_dark
        })
    }
    val groups = listOf(
        R.string.overview_core to listOf(
            settingsIndexEntry(SettingsSection.Model, onOpen, summary = modelName?.substringAfterLast('/'), keywords = model.model),
            settingsIndexEntry(SettingsSection.Usage, onOpen, keywords = "余额 花费 费用 消耗 token 用量统计"),
            settingsIndexEntry(SettingsSection.Extensions, onOpen, keywords = "插件 技能 扩展市场 DSH 推荐 导入 安装 已安装 可更新 skills"),
            settingsIndexEntry(SettingsSection.Phone, onOpen, keywords = "应用授权 手机能力 权限管理 系统权限 手机权限"),
        ),
        R.string.overview_agent to listOf(
            settingsIndexEntry(SettingsSection.FunctionModels, onOpen, keywords = "功能模型"),
            SettingsIndexEntry(stringResource(R.string.overview_install), keywords = "联网搜索 图片搜索 网页搜索 图源 Linux 安装扩展 增强模块 编程工具 Android Java APK 编译 打包 Linux v2 依赖包 运行环境 终端 安装 更新 卸载 导入 Python Git") {
                InstallationRow(installed)
            },
            SettingsIndexEntry(stringResource(R.string.settings_agent_experience), keywords = "应用经验 学习 记忆 示范 教学 待确认 已保存") {
                PreferenceRow(stringResource(R.string.settings_agent_experience), null, R.drawable.dsw_skill_outline) { open(AppNotesRoute) }
            },
            SettingsIndexEntry(stringResource(R.string.automation), keywords = "定时任务 计划任务 定时提醒 规则") {
                PreferenceRow(stringResource(R.string.automation), null, R.drawable.dsw_clock_outline) { open(AutomationRoute) }
            },
            settingsIndexEntry(SettingsSection.MultiApp, onOpen),
        ),
        R.string.settings_group_workspace to listOf(
                settingsIndexEntry(SettingsSection.SystemPresets, onOpen, keywords = "系统提示词 人设 角色 prompt"),
                settingsIndexEntry(SettingsSection.ChatFolders, { folderTab = false }, keywords = "对话文件夹 工作区"),
                settingsIndexEntry(SettingsSection.Remote, onOpen, keywords = "SSH 服务器 远程连接"),
                SettingsIndexEntry(stringResource(R.string.set_busy_send), keywords = "忙时发送 排队 插话 繁忙 排队发送") {
                    BusySendChoice(settings.busySend, vm::setBusySend)
                },
        ),
        R.string.settings_group_preferences to listOf(
                SettingsIndexEntry(stringResource(R.string.overview_night), themes[settings.theme.ordinal],
                    keywords = "主题 外观 夜间 暗色 深色 浅色 跟随系统 dark night appearance system light theme") {
                    OverviewChoice(R.string.overview_night, R.drawable.sugar_night, themes, settings.theme.ordinal) {
                        vm.setTheme(ThemeMode.entries[it])
                    }
                },
                SettingsIndexEntry(stringResource(R.string.set_language)) { LanguageChoice() },
                settingsIndexEntry(SettingsSection.Memory, onOpen, keywords = "全局记忆 项目记忆 自动记忆 用户档案 固定"),
                settingsIndexEntry(SettingsSection.VisualReplies, onOpen, summary = stringResource(visualModes[settings.visuals.mode.ordinal]),
                    keywords = "图文 配图 画廊 交互 图表 visual images"),
                settingsIndexEntry(SettingsSection.General, onOpen),
                settingsIndexEntry(SettingsSection.Keychain, onOpen, keywords = "登录 密码 网站 凭据 令牌 授权 钥匙串 GitHub CLI MCP OAuth Token password keychain credentials"),
                settingsIndexEntry(SettingsSection.Privacy, onOpen),
        ),
        R.string.set_more to listOf(
                SettingsIndexEntry(stringResource(R.string.agent_project_site), keywords = "GitHub") {
                    val uri = LocalUriHandler.current
                    PreferenceRow(stringResource(R.string.agent_project_site), stringResource(R.string.agent_visit),
                        R.drawable.dsw_globe_outline, inlineSummary = true) {
                        runCatching { uri.openUri("https://github.com/yan450863-ui/SugarDot") }
                    }
                },
                settingsIndexEntry(SettingsSection.About, onOpen, summary = BuildConfig.VERSION_NAME,
                    keywords = "版本号 关于糖点"),
        ),
    )
    if (query.isNotBlank()) {
        SettingsResults(query, groups, settings, open) { folderTab = it }
        return
    }
    RuntimeCard(home, installed, open)
    CoreTiles(onOpen)
    groups.drop(1).forEach { (label, group) ->
        if (label != 0) Text(stringResource(label), Modifier.padding(start = 6.dp, top = 20.dp, bottom = 8.dp),
            style = DshType.xs13m, color = Dsh.colors.labelSecondary)
        else Spacer(Modifier.height(12.dp))
        if (group.isNotEmpty()) OverviewGroup {
            group.forEachIndexed { index, entry ->
                if (index > 0) HDivider(Modifier.padding(start = 51.dp, end = 12.dp))
                androidx.compose.runtime.key(entry.title) { entry.content() }
            }
        }
    }
}

internal data class SettingsIndexEntry(
    val title: String,
    val summary: String? = null,
    val keywords: String? = null,
    val content: @Composable () -> Unit,
)

@Composable
private fun SettingsIndexIcon(icon: Int) = SettingsRowIcon(icon)

@Composable
private fun settingsIndexEntry(
    section: SettingsSection,
    onOpen: (SettingsSection) -> Unit,
    summary: String? = null,
    keywords: String? = null,
): SettingsIndexEntry {
    val title = stringResource(section.label)
    return SettingsIndexEntry(title, summary, keywords) {
        PreferenceRow(title, summary, section.icon) { onOpen(section) }
    }
}

@Composable
private fun LanguageChoice() {
    val context = LocalContext.current
    val tick = resumeTick()
    val languages = remember(context) { AppLanguage.supported(context) }
    val language = remember(context, tick) { AppLanguage.current(context) }
    OverviewChoice(R.string.set_language, R.drawable.dsw_globe_outline,
        listOf(stringResource(R.string.language_system)) + languages.map(AppLanguage::displayName),
        AppLanguage.selectedIndex(language, languages)) { index ->
        context.findActivity()?.let { AppLanguage.set(it, languages.getOrNull(index - 1)) }
    }
}

@Composable
private fun BusySendChoice(behavior: BusySend, onSelect: (BusySend) -> Unit) {
    BusySwitch(behavior == BusySend.Steer) { onSelect(if (it) BusySend.Steer else BusySend.Queue) }
}

/** Re-evaluates on every ON_RESUME (coming back from a system settings page). */
@Composable
internal fun resumeTick(): Int {
    val owner = LocalLifecycleOwner.current
    var tick by remember { mutableStateOf(0) }
    DisposableEffect(owner) {
        val obs = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_RESUME) tick++ }
        owner.lifecycle.addObserver(obs); onDispose { owner.lifecycle.removeObserver(obs) }
    }
    return tick
}

private val visualModes = listOf(R.string.vr_simple, R.string.vr_smart, R.string.vr_rich)

@Composable
private fun VisualReplySettings(vm: SettingsViewModel) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    val searchVm: SearchSettingsViewModel = hiltViewModel()
    val search by searchVm.settings.collectAsStateWithLifecycle()
    val v = settings.visuals
    val modes = io.github.jackwener.dsh.core.data.VisualMode.entries
    val active = v.mode != modes.first()
    val prefs = LocalContext.current.getSharedPreferences("visual-web", 0)
    var reading by remember { mutableStateOf(prefs.getInt("reading", 1)) }
    var night by remember { mutableStateOf(prefs.getBoolean("readingNight", false)) }
    val choices = listOf(7, 30, 90)
    var days by remember { mutableStateOf(prefs.getInt("photoDays", 30)) }
    SettingsCard(Modifier.padding(top = 8.dp)) {
        SettingsRow("阅读排版", "调整对话正文的字号和行距", stacked = true) {
            Column(Modifier.fillMaxWidth()) {
                io.github.jackwener.dsh.core.designsystem.Segmented(listOf("紧凑", "标准", "舒适"), reading, {
                    reading = it
                    prefs.edit().putInt("reading", it).apply()
                }, Modifier.fillMaxWidth())
                Text("阅读预览 · 重新打开对话，继续上次的阅读。", Modifier.padding(vertical = 10.dp),
                    style = io.github.jackwener.dsh.core.designsystem.readingStyle(reading), color = Dsh.colors.labelPrimary)
            }
        }
        SettingsRow("深色阅读", "用于助手回复和图文详情") {
            DSwitch(night, { night = it; prefs.edit().putBoolean("readingNight", it).apply() })
        }
        SettingsRow("图片预览缓存", "按闲置时间清理，最多 1 GB。来源限制或系统清理可能使图片提前失效。", stacked = true) {
            io.github.jackwener.dsh.core.designsystem.Segmented(choices.map { it.toString() + " 天" }, choices.indexOf(days), {
                days = choices[it]
                prefs.edit().putInt("photoDays", days).apply()
            }, Modifier.fillMaxWidth())
        }
    }
    SettingsCard(Modifier.padding(top = 8.dp)) {
        SettingsRow(stringResource(R.string.vr_style), stringResource(when (v.mode.ordinal) {
            0 -> R.string.vr_simple_hint
            1 -> R.string.vr_smart_hint
            else -> R.string.vr_rich_hint
        }), divider = false, stacked = true) {
            SettingsPill(visualModes, v.mode.ordinal, Modifier.fillMaxWidth()) { vm.setVisuals(mode = modes[it]) }
        }
    }
    SettingsCard(Modifier.padding(top = 8.dp)) {
        val available = active && search.enabled && v.images
        SettingsRow(stringResource(R.string.vr_generate), stringResource(R.string.vr_generate_hint), divider = false) {
            DSwitch(available && v.generate, { vm.setVisuals(generate = it) }, enabled = available)
        }
    }
    SettingsCard(Modifier.padding(top = 8.dp)) {
        SettingsRow(stringResource(R.string.vr_widgets), stringResource(R.string.vr_widgets_hint), divider = false) {
            DSwitch(active && v.widgets, { vm.setVisuals(widgets = it) }, enabled = active)
        }
    }
}

@Composable
private fun GeneralSection(vm: SettingsViewModel) {
    val s by vm.settings.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val tick = resumeTick()
    val canOverlay = remember(tick) { Settings.canDrawOverlays(context) }
    val isAssistant = remember(tick) { vm.isDefaultAssistant() }
    // The floating ball needs "display over other apps" first; it is only switched on once granted.
    var wantBall by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(canOverlay) { if (wantBall && canOverlay) { wantBall = false; vm.setBall(true) } }
    val openOverlay = {
        wantBall = true
        runCatching { context.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}"))) }
            .onFailure { runCatching { context.startActivity(PermissionCatalog.appDetails(context)) } }
        Unit
    }
    Spacer(Modifier.height(8.dp))
    SettingsCard {
        val ballBlocked = !canOverlay
        val statusDescription = when {
            ballBlocked -> stringResource(R.string.overlay_needed)
            !s.floatingBall -> stringResource(R.string.ball_status_requires_floating_ball)
            s.taskIsland -> stringResource(R.string.island_status_desc)
            else -> stringResource(R.string.ball_status_setting_desc)
        }
        SettingsRow(stringResource(R.string.ball_status_setting), statusDescription, divider = false,
            trailing = { DSwitch(s.ballStatus && s.floatingBall && canOverlay, { vm.setBallStatus(it) }, enabled = s.floatingBall && canOverlay) })
        SettingsRow(stringResource(R.string.floating_ball), stringResource(if (ballBlocked) R.string.overlay_needed else R.string.floating_ball_desc),
            onClick = if (ballBlocked) openOverlay else null,
            trailing = { DSwitch(s.floatingBall && canOverlay, { on -> if (on && !canOverlay) openOverlay() else { wantBall = false; vm.setBall(on) } }) })
        SettingsRow(stringResource(R.string.task_position),
            trailing = {
                SettingsPill(R.string.task_beside, R.string.task_island, s.taskIsland, Modifier.width(146.dp)) {
                    vm.setTaskIsland(it)
                }
            })
    }
    SettingsCard(Modifier.padding(top = 8.dp)) {
        SettingsRow(stringResource(R.string.default_assistant), stringResource(R.string.default_assistant_desc), onClick = { vm.openAssistantSettings(context) },
            trailing = {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (isAssistant) Tag(stringResource(R.string.assistant_is_default), Tone.Success)
                    DIcon(R.drawable.dsw_chevron_right_outline, size = 14.dp, tint = Dsh.colors.labelTertiary)
                }
            })
        SettingsRow(stringResource(R.string.allow_external_apps), stringResource(R.string.allow_external_apps_desc),
            trailing = { DSwitch(s.allowExternalApps, { vm.setAllowExternalApps(it) }) })
    }
    SettingsCard(Modifier.padding(top = 8.dp)) { ReadAloudVoiceSetting() }
}

@Composable
private fun ModelSection(vm: SettingsViewModel, onProvider: (String) -> Unit, onBalance: () -> Unit, legacyOnly: Boolean = false) {
    Spacer(Modifier.height(8.dp))
    ProvidersCard(vm, onProvider, legacyOnly)
    SettingsCard(Modifier.padding(top = 8.dp)) {
        SettingsLink(stringResource(R.string.routing_balance), icon = R.drawable.dsw_branch_outline, divider = false, onClick = onBalance)
    }
}

@Composable
private fun AgentSection(vm: SettingsViewModel, onAppNotes: () -> Unit) {
    val c = Dsh.colors
    val s by vm.settings.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    SettingsCard(Modifier.padding(top = 8.dp)) {
        SettingsRow(stringResource(R.string.app_notes), stringResource(R.string.app_notes_desc), divider = false, onClick = onAppNotes,
            trailing = { DIcon(R.drawable.dsw_chevron_right_outline, size = 14.dp, tint = c.labelTertiary) })
    }
    var daily by remember(s.dailyTokenLimit) { mutableStateOf(s.dailyTokenLimit.takeIf { it > 0 }?.toString().orEmpty()) }
    var session by remember(s.sessionTokenLimit) { mutableStateOf(s.sessionTokenLimit.takeIf { it > 0 }?.toString().orEmpty()) }
    var savingLimits by remember { mutableStateOf(false) }
    var limitNotice by remember { mutableStateOf<Int?>(null) }
    val limitSummary = listOfNotNull(
        s.sessionTokenLimit.takeIf { it > 0 }?.let { "${stringResource(R.string.session_limit)} ${Fmt.tokens(it)}" },
        s.dailyTokenLimit.takeIf { it > 0 }?.let { "${stringResource(R.string.daily_limit)} ${Fmt.tokens(it)}" },
    ).joinToString(" · ")
    SettingsDisclosure(R.string.set_agent_loop, stringResource(R.string.set_agent_loop),
        limitNotice?.let { stringResource(it) } ?: limitSummary.ifBlank { stringResource(R.string.off) },
        icon = R.drawable.dsw_gauge_outline) {
        val dailyValue = daily.ifBlank { "0" }.toLongOrNull()
        val sessionValue = session.ifBlank { "0" }.toLongOrNull()
        val valid = dailyValue != null && sessionValue != null
        Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SettingsField(session, { session = it.filter(Char::isDigit); limitNotice = null }, stringResource(R.string.session_limit),
                enabled = !savingLimits, keyboardType = KeyboardType.Number, isError = sessionValue == null)
            SettingsField(daily, { daily = it.filter(Char::isDigit); limitNotice = null }, stringResource(R.string.daily_limit),
                enabled = !savingLimits, keyboardType = KeyboardType.Number, isError = dailyValue == null)
            val status = if (valid) limitNotice ?: R.string.limit_hint else R.string.sugar_token_limit_invalid
            Text(stringResource(status), style = DshType.xxs12,
                color = if (!valid || status == R.string.sugar_settings_save_failed) c.error else c.labelSecondary)
            DButton(stringResource(if (savingLimits) R.string.system_preset_saving else R.string.save), {
                if (dailyValue == null || sessionValue == null || savingLimits) return@DButton
                savingLimits = true
                limitNotice = null
                scope.launch {
                    try {
                        vm.setLimits(dailyValue, sessionValue)
                        limitNotice = R.string.saved
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        limitNotice = R.string.sugar_settings_save_failed
                    } finally {
                        savingLimits = false
                    }
                }
            }, Modifier.align(Alignment.End), size = BtnSize.Sm, enabled = valid && !savingLimits &&
                (dailyValue != s.dailyTokenLimit || sessionValue != s.sessionTokenLimit))
        }
    }
}

internal fun groupLabel(g: ToolGroup) = when (g) {
    ToolGroup.Files -> R.string.grp_files to R.string.grp_files_desc
    ToolGroup.Apps -> R.string.grp_apps to R.string.grp_apps_desc
    ToolGroup.Screen -> R.string.grp_screen to R.string.grp_screen_desc
    ToolGroup.System -> R.string.grp_system to R.string.grp_system_desc
    ToolGroup.Notifications -> R.string.grp_notif to R.string.grp_notif_desc
    ToolGroup.Comms -> R.string.grp_comms to R.string.grp_comms_desc
    ToolGroup.Media -> R.string.grp_media to R.string.grp_media_desc
    ToolGroup.Clipboard -> R.string.grp_clip to R.string.grp_clip_desc
    ToolGroup.Browser -> R.string.grp_browser to R.string.grp_browser_desc
    ToolGroup.Rules -> R.string.grp_rules to R.string.grp_rules_desc
}

@Composable
private fun SettingsLink(title: String, description: String? = null, icon: Int? = null, divider: Boolean = true, onClick: () -> Unit) =
    SettingsRow(title, description, onClick = onClick, divider = divider,
        leading = { if (icon != null) SettingsIndexIcon(icon) }, dividerInset = if (icon != null) 62.dp else 16.dp,
        trailing = { DIcon(R.drawable.dsw_chevron_right_outline, size = 14.dp, tint = Dsh.colors.labelTertiary) })

internal fun phoneGroupTitle(group: ToolGroup) =
    if (group == ToolGroup.Notifications) R.string.phone_notify_tool else groupLabel(group).first

internal fun PermissionItem.displayGroup(): ToolGroup? = when {
    groups.size == ToolGroup.entries.size -> null
    ToolGroup.Screen in groups -> ToolGroup.Screen
    ToolGroup.Notifications in groups -> ToolGroup.Notifications
    else -> groups.firstOrNull()
}

internal data class PhoneCapability(
    val icon: Int,
    val title: Int,
    val description: Int,
    val groups: Set<ToolGroup>,
    val permissions: Set<String>,
    val screenControls: Boolean = false,
    val runtimePermissions: Boolean = false,
)

internal val phoneCapabilities = listOf(
    PhoneCapability(R.drawable.phone_tap, R.string.phone_screen_access, R.string.phone_screen_access_desc,
        setOf(ToolGroup.Screen), setOf("accessibility"), screenControls = true),
    PhoneCapability(R.drawable.phone_apps, R.string.phone_apps_browser, R.string.phone_apps_browser_desc,
        setOf(ToolGroup.Apps, ToolGroup.Browser), setOf("accessibility")),
    PhoneCapability(R.drawable.phone_sys, R.string.phone_system_settings, R.string.phone_system_settings_desc,
        setOf(ToolGroup.System), setOf("dnd", "write_settings", "termux")),
    PhoneCapability(R.drawable.phone_folder, R.string.phone_files_clipboard, R.string.phone_files_clipboard_desc,
        setOf(ToolGroup.Files, ToolGroup.Clipboard), setOf("files")),
    PhoneCapability(R.drawable.phone_bell, R.string.phone_notifications_media, R.string.phone_notifications_media_desc,
        setOf(ToolGroup.Notifications, ToolGroup.Media), setOf("notif_access")),
    PhoneCapability(R.drawable.phone_person, R.string.phone_contacts_messages, R.string.phone_contacts_messages_desc,
        setOf(ToolGroup.Comms), setOf("contacts_read", "sms_read", "sms_send", "call_log", "calendar_read", "calendar_write")),
    PhoneCapability(R.drawable.phone_bolt, R.string.phone_automation, R.string.phone_automation_desc,
        setOf(ToolGroup.Rules), setOf("exact_alarm", "location", "bg_location", "bluetooth")),
    PhoneCapability(R.drawable.phone_shield, R.string.phone_app_runtime, R.string.phone_app_runtime_desc,
        emptySet(), setOf("notifications", "battery", "overlay"), runtimePermissions = true),
)

private val phoneCapabilitySections = listOf(
    R.string.phone_mobile_operation to phoneCapabilities.take(3),
    R.string.phone_data_access to phoneCapabilities.slice(3..5),
    R.string.phone_tasks_runtime to phoneCapabilities.slice(6..7),
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CapabilitySheet(onDismissRequest: () -> Unit, content: @Composable (Modifier) -> Unit) {
    val c = Dsh.colors
    val windowHeight = LocalWindowInfo.current.containerSize.height
    val handleHeight = 16.dp
    val maxBody = with(LocalDensity.current) { (windowHeight * (2f / 3f)).toDp() - handleHeight }
    // The sheet measures its drag anchors against the full window. Only cap its inner content.
    BoundedBottomSheet(
        onDismissRequest = onDismissRequest,
        containerColor = c.bgLayer2,
        contentColor = c.labelPrimary,
        shape = Radius.panel.copy(bottomStart = androidx.compose.foundation.shape.CornerSize(0.dp),
            bottomEnd = androidx.compose.foundation.shape.CornerSize(0.dp)),
        scrimColor = c.scrim,
        contentWindowInsets = { WindowInsets(0) },
        dragHandle = {
            Box(Modifier.height(handleHeight).width(34.dp), contentAlignment = Alignment.Center) {
                Box(Modifier.size(34.dp, 4.dp).background(c.labelTertiary.copy(alpha = .42f), CircleShape))
            }
        },
    ) {
        content(Modifier.fillMaxWidth().heightIn(max = maxBody.coerceAtLeast(0.dp)).navigationBarsPadding())
    }
}

@Composable
private fun PhoneSection(vm: SettingsViewModel, onNotificationApps: () -> Unit) {
    val c = Dsh.colors
    val s by vm.settings.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val zh = isZh()
    var bump by remember { mutableStateOf(0) }
    val tick = resumeTick() + bump
    // Runtime permissions denied with "don't ask again": 去授权 opens the app's settings page instead.
    var requested by rememberSaveable { mutableStateOf<String?>(null) }
    var blocked by rememberSaveable { mutableStateOf(setOf<String>()) }
    val runtime = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { res ->
        bump++
        val id = requested
        requested = null
        if (id != null && PermissionCatalog.permanentlyDenied(context, res.filterValues { !it }.keys)) blocked = blocked + id
    }
    val screen = rememberScreenAccess()
    val permissions = remember(context, tick) {
        PermissionCatalog.all.filter { it.available(context) }.map { item ->
            val systemBlocked = item.runtime?.singleOrNull()?.let { PermissionCatalog.systemBlocked(context, it) } == true
            Triple(item, item.check(context) && !systemBlocked, systemBlocked)
        }.groupBy { it.first.displayGroup() }
    }
    val allPermissions = permissions.values.flatten().associateBy { it.first.id }
    val legacyPanel = LocalSearchPanel.current == stringResource(R.string.set_capabilities)
    val target = LocalSearchTarget.current
    var selectedCapability by remember { mutableStateOf<PhoneCapability?>(null) }
    val searchCapability = remember(target, zh, context) {
        when (target) {
            context.getString(R.string.phone_advanced), "Shizuku", context.getString(R.string.adb_card_title),
            context.getString(R.string.agent_screen_setting) -> phoneCapabilities.first()
            context.getString(R.string.phone_notify_tool), context.getString(R.string.grp_notif) ->
                phoneCapabilities.first { it.title == R.string.phone_notifications_media }
            else -> {
                val permission = PermissionCatalog.all.firstOrNull { it.title(zh) == target }
                phoneCapabilities.firstOrNull { capability ->
                    permission != null && permission.id in capability.permissions || target == context.getString(capability.title) ||
                        capability.groups.any { target == context.getString(phoneGroupTitle(it)) ||
                            target == context.getString(groupLabel(it).first) }
                }
            }
        }
    }
    LaunchedEffect(target, searchCapability) {
        if (target != null && searchCapability != null) selectedCapability = searchCapability
    }
    val resolved = when {
        legacyPanel && target == stringResource(R.string.grp_notif) -> stringResource(R.string.phone_notify_tool)
        target == stringResource(R.string.set_capabilities) || target == stringResource(R.string.phone_basic) ->
            stringResource(R.string.phone_mobile_operation)
        target == stringResource(R.string.phone_advanced) -> stringResource(R.string.phone_screen_access)
        else -> target
    }
    CompositionLocalProvider(LocalSearchTarget provides resolved) {
        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
            phoneCapabilitySections.forEach { (sectionTitle, capabilities) ->
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(stringResource(sectionTitle), Modifier.settingSearchTarget(stringResource(sectionTitle))
                        .padding(start = 4.dp, top = 8.dp, bottom = 2.dp), style = DshType.xs13m, color = c.labelSecondary)
                    SettingsCard {
                        capabilities.forEachIndexed { index, capability ->
                            val singleGroup = capability.groups.singleOrNull()?.takeUnless { capability.screenControls }
                            val description = when {
                                capability.screenControls && screen.state.hint != null -> stringResource(screen.state.hint)
                                capability.screenControls && ToolGroup.Screen in s.enabledGroups && !screen.connected -> stringResource(R.string.phone_access_pending)
                                capability.screenControls && s.agentScreen &&
                                    !remember(context) { shellAccessOf(context) }.state.collectAsStateWithLifecycle().value.ready ->
                                    stringResource(R.string.phone_screen_pending)
                                ToolGroup.Notifications in capability.groups && capability.groups.any { it in s.enabledGroups } &&
                                    allPermissions["notif_access"]?.second == false -> stringResource(R.string.phone_notification_pending)
                                ToolGroup.Files in capability.groups -> stringResource(R.string.phone_files_summary,
                                    stringResource(when {
                                        ToolGroup.Files !in s.enabledGroups -> R.string.filter_off
                                        allPermissions["files"]?.second == false -> R.string.phone_permission_missing
                                        else -> R.string.phone_permission_granted
                                    }), stringResource(if (ToolGroup.Clipboard in s.enabledGroups) R.string.filter_on else R.string.filter_off))
                                ToolGroup.Apps in capability.groups && !s.enabledGroups.containsAll(capability.groups) ->
                                    stringResource(R.string.phone_apps_summary,
                                        stringResource(if (ToolGroup.Apps in s.enabledGroups) R.string.filter_on else R.string.filter_off),
                                        stringResource(if (ToolGroup.Browser in s.enabledGroups) R.string.filter_on else R.string.filter_off))
                                else -> stringResource(capability.description)
                            }
                            SettingsRow(stringResource(capability.title), description,
                                leading = {
                                    val tint = when (sectionTitle) {
                                        R.string.phone_mobile_operation -> Color(0xFF2E63CF)
                                        R.string.phone_data_access -> Color(0xFF7055C1)
                                        else -> Color(0xFF128378)
                                    }
                                    Box(Modifier.size(32.dp).background(tint.copy(alpha = .09f), Radius.md), Alignment.Center) {
                                        DIcon(capability.icon, size = 20.dp, tint = tint)
                                    }
                                },
                                onClick = { selectedCapability = capability }, divider = index > 0,
                                trailing = {
                                    if (singleGroup != null) DSwitch(singleGroup in s.enabledGroups,
                                        { vm.setGroup(singleGroup, it) })
                                    else DIcon(R.drawable.dsw_chevron_right_outline, size = 14.dp, tint = c.labelTertiary)
                                })
                        }
                    }
                }
            }
        }
        Text(stringResource(R.string.phone_global_permissions_hint), Modifier.padding(start = 4.dp, top = 10.dp),
            style = DshType.xxs12, color = c.labelTertiary)
    }

    selectedCapability?.let { capability ->
        CapabilitySheet(onDismissRequest = { selectedCapability = null }) { body ->
            Column(body) {
                Text(stringResource(capability.title), Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp),
                    style = DshType.s14m, color = c.labelPrimary)
                Column(Modifier.fillMaxWidth().weight(1f, fill = false).verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (capability.groups.isNotEmpty()) {
                        Text(stringResource(R.string.phone_group_controls), Modifier.padding(start = 4.dp, top = 6.dp),
                            style = DshType.xs13m, color = c.labelSecondary)
                        SettingsCard {
                            capability.groups.forEachIndexed { index, group ->
                                val isScreen = group == ToolGroup.Screen
                                val groupDescription = if (isScreen) stringResource(R.string.grp_screen_desc)
                                    else stringResource(groupLabel(group).second)
                                SettingsRow(if (isScreen) stringResource(R.string.phone_screen_foreground)
                                    else stringResource(phoneGroupTitle(group)), groupDescription,
                                    divider = index > 0, trailing = {
                                        DSwitch(group in s.enabledGroups, { vm.setGroup(group, it) })
                                    })
                            }
                            if (ToolGroup.Screen in capability.groups) {
                                val supported = android.os.Build.VERSION.SDK_INT >= 30
                                val shell by remember(context) { shellAccessOf(context) }.state.collectAsStateWithLifecycle()
                                val status = when {
                                    !supported -> R.string.phone_screen_old
                                    !s.agentScreen -> R.string.filter_off
                                    !shell.ready -> R.string.phone_screen_pending
                                    vm.agentScreenDegraded -> R.string.agent_screen_setting_desc_degraded
                                    else -> R.string.phone_screen_ready
                                }
                                SettingsRow(stringResource(R.string.phone_screen_background),
                                    stringResource(status) + " · " + stringResource(R.string.phone_screen_background_desc),
                                    trailing = { DSwitch(supported && s.agentScreen, vm::setAgentScreen, enabled = supported) })
                            }
                        }
                    }
                    val capabilityPermissions = if (capability.runtimePermissions) {
                        allPermissions.values.filter { (item) -> item.id in capability.permissions }
                    } else {
                        capability.permissions.mapNotNull { allPermissions[it] }
                    }
                    if (capabilityPermissions.isNotEmpty()) {
                        Text(stringResource(R.string.phone_system_permissions), Modifier.padding(start = 4.dp, top = 6.dp),
                            style = DshType.xs13m, color = c.labelSecondary)
                        SettingsCard {
                            capabilityPermissions.forEachIndexed { index, (item, granted, systemBlocked) ->
                                if (item.id == "accessibility") {
                                    val label = stringResource(screen.state.label ?: R.string.shizuku_unauthorized)
                                    val hint = screen.state.hint?.let { stringResource(it) } ?: item.why(zh)
                                    SettingsRow(item.title(zh), "$label · $hint", divider = index > 0,
                                        leading = { StateDot(if (screen.connected) DotKind.Done else DotKind.Idle) },
                                        trailing = {
                                            if (screen.canOpen) DButton(stringResource(R.string.screen_settings), screen.open,
                                                variant = BtnVariant.Outline, size = BtnSize.Sm, enabled = requested == null)
                                        })
                                    return@forEachIndexed
                                }
                                val status = when {
                                    systemBlocked -> R.string.permission_system_blocked
                                    granted -> R.string.granted
                                    item.id in blocked -> R.string.open_system_settings
                                    else -> R.string.shizuku_unauthorized
                                }
                                val runtimePermissions = item.runtime
                                val canOpen = runtimePermissions != null || item.intent(context) != null || item.id == "battery"
                                val requestPermission: () -> Unit = {
                                    if (runtimePermissions != null && !granted && item.id !in blocked && !systemBlocked) {
                                        requested = item.id
                                        runtime.launch(runtimePermissions.toTypedArray())
                                    } else {
                                        val destination = if (item.id == "battery") Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS) else item.intent(context)
                                        runCatching { context.startActivity(destination ?: PermissionCatalog.appDetails(context)) }
                                            .onFailure { runCatching { context.startActivity(PermissionCatalog.appDetails(context)) } }
                                    }
                                }
                                SettingsRow(item.title(zh), stringResource(status) + " · " + item.why(zh),
                                    divider = index > 0,
                                    leading = { StateDot(if (granted) DotKind.Done else if (systemBlocked) DotKind.Error else DotKind.Idle) },
                                    trailing = {
                                        DButton(stringResource(if (granted) R.string.phone_permission_manage else R.string.phone_permission_open),
                                            requestPermission, variant = BtnVariant.Outline, size = BtnSize.Sm,
                                            enabled = canOpen && requested == null)
                                    })
                            }
                        }
                    }
                    if (capability.title == R.string.phone_notifications_media) {
                        SettingsCard {
                            SettingsLink(stringResource(R.string.notification_apps), stringResource(R.string.notification_apps_desc),
                                divider = false, onClick = { selectedCapability = null; onNotificationApps() })
                        }
                    }
                    if (capability.screenControls) {
                        Text(stringResource(R.string.phone_screen_connections), Modifier.padding(start = 4.dp, top = 6.dp),
                            style = DshType.xs13m, color = c.labelSecondary)
                        ShellAccessCard(showSwitch = true)
                        LocalAdbCard()
                    }
                    if (capability.runtimePermissions) {
                        Text(stringResource(R.string.phone_global_permissions_hint), Modifier.padding(horizontal = 4.dp),
                            style = DshType.xxs12, color = c.labelTertiary)
                    }
                    if (permissions.values.flatten().any { (item, granted, _) -> item.restrictedSetting && !granted &&
                            (item.id != "accessibility" || screen.state == ScreenAccessState.Off) &&
                            capability.permissions.contains(item.id) }) {
                        Text(stringResource(R.string.restricted_hint), Modifier.padding(horizontal = 4.dp),
                            style = DshType.xxs12, color = c.labelTertiary)
                    }
                    Spacer(Modifier.height(8.dp))
                }
            }
        }
    }
}

@Composable
private fun AppUpdateSection(vm: SettingsViewModel, openHistory: () -> Unit) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    SettingsCard {
        SettingsRow(stringResource(R.string.version, BuildConfig.VERSION_NAME), divider = false)
        io.github.jackwener.dsh.feature.update.UpdateSettingsRows(vm.updater, settings.autoUpdateCheck,
            settings.patchUpdateReminder, vm::setAutoUpdateCheck, vm::setPatchUpdateReminder)
        SettingsLink(stringResource(R.string.release_history_title), icon = R.drawable.dsw_flat_list_outline, onClick = openHistory)
    }
}

@Composable
private fun AboutSection(vm: SettingsViewModel, onTop: Boolean, openGuide: () -> Unit, openUpdate: () -> Unit, openHistory: () -> Unit,
                         openNetwork: () -> Unit, openFeedback: () -> Unit) {
    val uri = LocalUriHandler.current
    var showDiagnostics by remember(onTop) { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.fillMaxWidth().padding(vertical = 20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            androidx.compose.foundation.Image(androidx.compose.ui.res.painterResource(R.drawable.sugar_brand),
                stringResource(R.string.app_name), Modifier.size(64.dp))
            Text(stringResource(R.string.version, BuildConfig.VERSION_NAME), Modifier.padding(top = 8.dp),
                style = DshType.base16m, color = Dsh.colors.labelPrimary)
            val engineLabel = stringResource(R.string.engine_version)
            Text("$engineLabel ${stringResource(R.string.engine_public_version)}", Modifier.settingSearchTarget(engineLabel).padding(top = 4.dp),
                style = DshType.s14, color = Dsh.colors.labelSecondary)
        }
        SettingsCard {
            SettingsLink(stringResource(R.string.upd_app_title), icon = R.drawable.dsw_download_outline, divider = false, onClick = openUpdate)
            SettingsLink(stringResource(R.string.release_history_title), icon = R.drawable.dsw_flat_list_outline, onClick = openHistory)
            SettingsLink(stringResource(R.string.getting_started), icon = SettingsSection.GettingStarted.icon, onClick = openGuide)
        }
        SettingsCard {
            SettingsLink(stringResource(R.string.network_diagnosis_title), icon = R.drawable.dsw_inspect_outline, divider = false, onClick = openNetwork)
            SettingsLink(stringResource(R.string.diag_generate), icon = R.drawable.dsw_checklist_outline) { showDiagnostics = true }
            SettingsLink(stringResource(R.string.optimization_feedback), icon = R.drawable.dsw_edit_outline, onClick = openFeedback)
            SettingsLink("GitHub", icon = R.drawable.dsw_globe_outline, onClick = {
                runCatching { uri.openUri("https://github.com/yan450863-ui/SugarDot") }
            })
        }
        MaintenanceSettings(vm)
    }
    if (onTop && showDiagnostics) DiagnosticsSheet(vm::buildDiagnostics) { showDiagnostics = false }
}

@Composable
private fun GettingStartedSection(open: (SettingsSection) -> Unit) {
    @Composable fun link(section: SettingsSection, detail: Int, first: Boolean = false) {
        SettingsLink(stringResource(section.label), stringResource(detail), section.icon, divider = !first) { open(section) }
    }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SettingsCard {
            link(SettingsSection.Model, R.string.getting_started_models, first = true)
            link(SettingsSection.Phone, R.string.getting_started_permissions)
            link(SettingsSection.MultiApp, R.string.getting_started_linked_apps)
            SettingsRow("Linux v2", stringResource(R.string.getting_started_linux))
        }
        SettingsCard {
            link(SettingsSection.AppUpdate, R.string.getting_started_app_update, first = true)
            link(SettingsSection.About, R.string.getting_started_about)
        }
    }
}

@Composable
private fun MaintenanceSettings(vm: SettingsViewModel) {
    val engine by vm.engineState.collectAsStateWithLifecycle()
    val engineSummary = stringResource(when (engine) {
        EngineState.Ready -> R.string.engine_ready
        EngineState.Starting -> R.string.starting_engine
        EngineState.Stopped -> R.string.engine_idle
        is EngineState.Failed -> R.string.sugar_engine_unavailable
    })
    SettingsCard {
        FunctionSettingsGroup(stringResource(R.string.engine), engineSummary, R.drawable.dsw_settings_outline) {
            EngineSettings(vm, engine)
        }
        HDivider(Modifier.padding(start = 54.dp))
        FunctionSettingsGroup(stringResource(R.string.keep_alive), null, R.drawable.dsw_clock_outline) { KeepAliveCard(vm) }
        HDivider(Modifier.padding(start = 54.dp))
        FunctionSettingsGroup(stringResource(R.string.about_disclaimer_title), null, R.drawable.dsw_info_outline) {
            Text(stringResource(R.string.about_disclaimer), Modifier.padding(horizontal = 14.dp),
                style = DshType.xs13, color = Dsh.colors.labelSecondary)
        }
    }
}

@Composable
private fun EngineSettings(vm: SettingsViewModel, engine: EngineState) {
    val ext: io.github.jackwener.dsh.feature.extensions.ExtensionsViewModel = hiltViewModel()
    val starting = engine == EngineState.Starting
    SettingsCard {
        (engine as? EngineState.Failed)?.let { failure ->
            SettingsRow(stringResource(R.string.sugar_engine_unavailable), Redactor.redact(failure.message).take(300),
                divider = false, leading = { StateDot(DotKind.Error) })
        }
        val restart = stringResource(R.string.restart_engine)
        DButton(restart, { vm.restartEngine() }, Modifier.settingSearchTarget(restart).padding(horizontal = 14.dp),
            variant = BtnVariant.Outline, size = BtnSize.Sm, enabled = !starting)
        SettingsRow(stringResource(R.string.ext_safe_mode_start), stringResource(R.string.ext_safe_mode_start_desc),
            onClick = if (starting) null else ({ ext.startSafeMode() }),
            leading = { SettingsRowIcon(R.drawable.dsw_shield_outline) }, dividerInset = 62.dp,
            trailing = { DIcon(R.drawable.dsw_chevron_right_outline, size = 14.dp, tint = Dsh.colors.labelTertiary) })
        EngineOptionRows(vm)
    }
}

/**
 * 兼容模式 (`--jitless`, on by itself after repeated native crashes) and 引擎启动参数 (#66), an
 * advanced field behind a row: the options are checked as typed and a refused one is named.
 * Both apply when the engine next starts (an idle engine restarts for them).
 */
@Composable
private fun EngineOptionRows(vm: SettingsViewModel) {
    val c = Dsh.colors
    val s by vm.settings.collectAsStateWithLifecycle()
    val auto = s.engineJitless == null && s.engineJitlessAutoAt > 0
    val desc = stringResource(R.string.engine_jitless_desc) + if (auto) "\n" + stringResource(R.string.engine_jitless_auto,
        java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT, java.text.DateFormat.SHORT).format(java.util.Date(s.engineJitlessAutoAt))) else ""
    SettingsRow(stringResource(R.string.engine_jitless), desc, trailing = { DSwitch(s.engineJitlessOn, { vm.setEngineJitless(it) }) })
    var text by remember(s.engineNodeOptions) { mutableStateOf(s.engineNodeOptions) }
    SettingsDisclosure(R.string.set_engine_options, stringResource(R.string.set_engine_options), s.engineNodeOptions.ifEmpty { stringResource(R.string.set_engine_options_none) }) { close ->
        Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val rejected = EngineRuntimeEnv.rejectedNodeOptions(text)
            Text(stringResource(R.string.set_engine_options_desc), style = DshType.xxs12, color = c.labelTertiary)
            DInput(text, { text = it }, placeholder = "--max-old-space-size=1024")
            if (rejected.isNotEmpty()) Text(stringResource(R.string.set_engine_options_refused, rejected.joinToString(" ")), style = DshType.xxs12, color = c.error)
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
                DButton(stringResource(R.string.save), { vm.setEngineNodeOptions(text); close() }, size = BtnSize.Sm,
                    enabled = rejected.isEmpty() && text.trim() != s.engineNodeOptions)
            }
        }
    }
}

/** 引擎常驻, then vendor keep-alive: detected ROM, recents-lock tip and one button per setting worth changing. */
@Composable
private fun KeepAliveCard(vm: SettingsViewModel) {
    val context = LocalContext.current
    val zh = isZh()
    val tick = resumeTick()
    val rom = KeepAliveLauncher.rom
    val s by vm.settings.collectAsStateWithLifecycle()
    SettingsCard {
        val policy = io.github.jackwener.dsh.core.platform.AutoStart
        var requested by remember(tick) { mutableStateOf(policy.requested(context)) }
        val permitted = remember(tick) { policy.systemAllows(context) }
        LaunchedEffect(tick, permitted) {
            if (requested && !permitted) {
                policy.setRequested(context, false)
                requested = false
                vm.syncAutoStartRules()
            }
        }
        SettingsRow(stringResource(R.string.auto_start_app), stringResource(if (permitted) R.string.auto_start_detail else R.string.auto_start_unknown),
            divider = false, leading = { SettingsRowIcon(R.drawable.dsw_play_outline) },
            trailing = { DSwitch(requested && permitted, { on ->
                policy.setRequested(context, on)
                requested = policy.requested(context)
                vm.syncAutoStartRules()
            }, enabled = permitted || requested) })
        SettingsRow(stringResource(R.string.engine_keep_alive), stringResource(R.string.engine_keep_alive_desc),
            leading = { SettingsRowIcon(R.drawable.dsw_clock_outline) }, dividerInset = 62.dp,
            trailing = { DSwitch(s.engineKeepAlive, vm::setEngineKeepAlive) })
        SettingsRow(stringResource(R.string.keep_alive_device, rom.label(zh)),
            stringResource(R.string.keep_alive_desc) + "\n" + RomKeepAlive.recentsHint(rom.vendor).text(zh))
        for (kind in RomKeepAlive.kinds(rom.vendor)) {
            val title = when (kind) {
                RomKeepAlive.Kind.AutoStart -> R.string.keep_alive_autostart
                RomKeepAlive.Kind.Background -> R.string.keep_alive_background
                RomKeepAlive.Kind.Battery -> continue
            }
            SettingsRow(stringResource(title), keepAliveHint(kind, zh) + "\n" + stringResource(R.string.keep_alive_manual_check),
                trailing = {
                    DButton(stringResource(R.string.keep_alive_open), { KeepAliveLauncher.open(context, kind) }, variant = BtnVariant.Outline, size = BtnSize.Sm)
                })
        }
    }
}

/** The vendor hint, prefixed with "App info" when no vendor screen resolves and App info is what opens. */
@Composable
private fun keepAliveHint(kind: RomKeepAlive.Kind, zh: Boolean): String {
    val context = LocalContext.current
    val vendor = KeepAliveLauncher.rom.vendor
    val hint = RomKeepAlive.hint(vendor, kind).text(zh)
    val direct = remember(kind) { KeepAliveLauncher.hasVendorScreen(context, kind) }
    return if (direct || RomKeepAlive.targets(vendor, kind).firstOrNull() == RomKeepAlive.APP_DETAILS) hint
    else stringResource(R.string.keep_alive_via_app_info, hint)
}

/** Apps excluded from notification access. The exclusion list starts empty. */
@Composable
fun NotificationAppsScreen(onBack: () -> Unit, vm: SettingsViewModel = hiltViewModel()) {
    val c = Dsh.colors
    val s by vm.settings.collectAsStateWithLifecycle()
    val loaded by vm.installedApps.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { vm.loadInstalledApps() }
    val apps = loaded.orEmpty()
    var q by remember { mutableStateOf("") }
    Column(Modifier.fillMaxSize().background(c.bgBase).statusBarsPadding().imePadding()) {
        DTopBar(stringResource(R.string.notification_apps), onBack)
        Box(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) { DInput(q, { q = it }, placeholder = stringResource(R.string.search)) }
        if (loaded == null) Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) { io.github.jackwener.dsh.core.designsystem.Spinner(20.dp) }
        LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp).navigationBarsPadding()) {
            items(apps.filter { q.isBlank() || it.first.contains(q, true) || it.second.contains(q, true) }, key = { it.second }) { (label, pkg) ->
                SettingsRow(label, pkg, trailing = { DSwitch(pkg !in s.notificationBlocked, { vm.toggleNotificationApp(pkg) }) })
            }
        }
    }
}
