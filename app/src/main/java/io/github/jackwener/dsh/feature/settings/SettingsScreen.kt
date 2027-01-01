package io.github.jackwener.dsh.feature.settings

import io.github.jackwener.dsh.core.designsystem.rememberFeedback
import io.github.jackwener.dsh.core.designsystem.BoundedBottomSheet
import io.github.jackwener.dsh.core.designsystem.pressable
import android.content.Context
import android.content.Intent
import androidx.compose.runtime.produceState
import io.github.jackwener.dsh.feature.extensions.ExtensionsViewModel
import io.github.jackwener.dsh.core.extensions.ExtException
import io.github.jackwener.dsh.core.provider.DEEPSEEK_MODELS
import java.time.LocalDate
import java.time.ZoneId
import io.github.jackwener.dsh.core.engine.EngineRuntimeEnv
import io.github.jackwener.dsh.core.platform.AppLanguage
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.LocalUriHandler
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.jackwener.dsh.BuildConfig
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.data.BusySend
import io.github.jackwener.dsh.core.data.ThemeMode
import io.github.jackwener.dsh.core.designsystem.BtnSize
import io.github.jackwener.dsh.core.designsystem.findActivity
import io.github.jackwener.dsh.core.designsystem.BtnVariant
import io.github.jackwener.dsh.core.designsystem.DButton
import io.github.jackwener.dsh.core.designsystem.DIcon
import io.github.jackwener.dsh.core.designsystem.DInput
import io.github.jackwener.dsh.core.designsystem.DSwitch
import io.github.jackwener.dsh.core.designsystem.NamedSwitch
import io.github.jackwener.dsh.core.designsystem.DotKind
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.HDivider
import io.github.jackwener.dsh.core.designsystem.IconBtn
import io.github.jackwener.dsh.core.designsystem.LocalSugarSettings
import io.github.jackwener.dsh.core.designsystem.ExpandBody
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
import io.github.jackwener.dsh.core.model.ToolGroup
import io.github.jackwener.dsh.core.designsystem.LocalSearchPanel
import io.github.jackwener.dsh.core.designsystem.LocalSearchTarget
import io.github.jackwener.dsh.core.designsystem.settingSearchTarget
import io.github.jackwener.dsh.core.provider.PRESETS
import io.github.jackwener.dsh.core.provider.CUSTOM
import io.github.jackwener.dsh.core.provider.NATIVE_DEEPSEEK
import io.github.jackwener.dsh.feature.conversation.HomeViewModel
import io.github.jackwener.dsh.nav.AppNotesRoute
import io.github.jackwener.dsh.nav.AutomationRoute
import io.github.jackwener.dsh.nav.MagpieRoute
import io.github.jackwener.dsh.nav.NotifAppsRoute
import io.github.jackwener.dsh.nav.ProviderRoute
import io.github.jackwener.dsh.nav.Route
import io.github.jackwener.dsh.nav.SectionRoute
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch

@Composable
fun isZh(): Boolean = LocalConfiguration.current.locales[0].language == "zh"

enum class SettingsSection(val label: Int, val icon: Int) {
    Account(R.string.acct_nav, R.drawable.dsw_user_outline), General(R.string.set_entry_points, R.drawable.dsw_panel_left_outline),
    Memory(R.string.memory_settings, R.drawable.dsw_context_injection_outline),
    Storage(R.string.storage_title, R.drawable.dsw_data_outline),
    VisualReplies(R.string.vr_title, R.drawable.sugar_gallery),
    Model(R.string.set_model, R.drawable.dsw_database_outline), Agent(R.string.settings_agent_experience, R.drawable.dsw_skill_outline),
    Magpie(R.string.magpie_gateway, R.drawable.dsw_api_outline),
    LegacyProviders(R.string.magpie_legacy_providers, R.drawable.dsw_archive_off_outline),
    Routing(R.string.routing_balance, R.drawable.dsw_branch_outline),
    WebSearch(R.string.search_settings_title, R.drawable.dsw_search_outline),
    ChatFolders(R.string.chat_folders_title, R.drawable.dsw_folder_open_outline),
    SystemPresets(R.string.system_presets_title, R.drawable.dsw_agent_preset_outline),
    FunctionModels(R.string.set_function_models, R.drawable.dsw_context_injection_outline),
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
    DownloadCenter(R.string.download_center_title, R.drawable.dsw_download_outline),
    CapabilityChecks(R.string.capability_check_title, R.drawable.dsw_check_circle_outline),
    Keychain(R.string.privacy_repository_access, R.drawable.dsw_shield_outline),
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
                 scroll: androidx.compose.foundation.ScrollState = rememberScrollState(), scrollContent: Boolean = true, serviceStyle: Boolean = false, providerBackdrop: Boolean = serviceStyle,
                 searchField: (@Composable () -> Unit)? = null,
                 content: @Composable () -> Unit) {
    val colors = if (Dsh.colors.isDark) Dsh.colors else SettingsDsh
    CompositionLocalProvider(LocalSugarSettings provides true, LocalDshColors provides colors) {
        MaterialTheme(colorScheme = schemeOf(colors)) {
            FeedbackHost {
            val backdrop = if (serviceStyle && providerBackdrop) Modifier.background(androidx.compose.ui.graphics.Brush.linearGradient(listOf(
                androidx.compose.ui.graphics.lerp(colors.bgBase, colors.info, .095f),
                androidx.compose.ui.graphics.lerp(colors.bgBase, colors.kindTools, .078f), colors.bgBase),
                end = androidx.compose.ui.geometry.Offset(950f, 620f))) else Modifier
            Column(Modifier.fillMaxSize().background(colors.bgBase).then(backdrop).statusBarsPadding().imePadding(),
                horizontalAlignment = Alignment.CenterHorizontally) {
                Row(Modifier.widthIn(max = 640.dp).fillMaxWidth().heightIn(min = 60.dp).padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(Modifier.size(48.dp).pressable(onBack, CircleShape, onClickLabel = stringResource(R.string.back)),
                        contentAlignment = Alignment.Center) {
                        DIcon(R.drawable.dsw_chevron_left_outline, size = 19.dp,
                            contentDescription = stringResource(R.string.back), tint = colors.labelPrimary)
                    }
                    if (searchField != null) Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
                        searchField()
                    } else Text(title, Modifier.weight(1f), style = if (serviceStyle) DshType.xl24.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.Bold) else DshType.l20, color = Dsh.colors.labelPrimary,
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
    if (section == SettingsSection.Storage && panel == "archived") {
        val rows by home.archivedConversations.collectAsStateWithLifecycle(initialValue = emptyList())
        val status by home.rowStatus.collectAsStateWithLifecycle()
        HistoryPage(rows, status, onBack) { selected, delete ->
            home.manageHistory(selected, delete)
        }
        return
    }
    val modelServices = section in setOf(SettingsSection.Account, SettingsSection.Model, SettingsSection.Magpie,
        SettingsSection.LegacyProviders, SettingsSection.Routing)
    var searchingServices by rememberSaveable { mutableStateOf(false) }
    var serviceQuery by rememberSaveable { mutableStateOf("") }
    val focus = androidx.compose.ui.platform.LocalFocusManager.current
    val browsing = rememberScrollState()
    val matches = rememberScrollState()
    val filtering = modelServices && searchingServices
    fun closeSearch() { focus.clearFocus(); searchingServices = false; serviceQuery = "" }
    androidx.activity.compose.BackHandler(onTop && filtering) { closeSearch() }
    LaunchedEffect(serviceQuery) { if (serviceQuery.isNotBlank()) matches.scrollTo(0) }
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
        }), if (filtering) ::closeSearch else onBack,
            scroll = if (filtering && serviceQuery.isNotBlank()) matches else browsing,
            searchField = if (filtering) ({
                HeaderSearch(true, serviceQuery, R.string.search_models,
                    io.github.jackwener.dsh.feature.conversation.rememberHomeMotion(), ::closeSearch) { serviceQuery = it }
            }) else null, actions = {
            if (section == SettingsSection.Extensions) io.github.jackwener.dsh.feature.extensions.ExtensionActions()
            if (section == SettingsSection.VisualReplies) SettingsHelp(stringResource(R.string.vr_help)) {
                Text(stringResource(R.string.vr_style_help))
                Text(stringResource(R.string.vr_tools_help))
            }
            if (section == SettingsSection.General) SettingsHelp(stringResource(R.string.set_entry_points)) {
                Text(stringResource(R.string.floating_ball_desc))
                Text(stringResource(R.string.default_assistant_desc))
                Text(stringResource(R.string.allow_external_apps_desc))
            }
            if (section == SettingsSection.Storage) SettingsHelp(stringResource(R.string.storage_help)) {
                Text(stringResource(R.string.storage_scope))
            }
            if (section == SettingsSection.Usage) UsageHelp()
            if (modelServices && !filtering) {
                ServiceTool(R.drawable.dsw_search_outline, stringResource(R.string.search_models)) { searchingServices = true }
                ServiceTool(R.drawable.dsw_plus_outline, stringResource(R.string.provider_unified_add), primary = true) { providersOpen = true }
            }
        }, serviceStyle = modelServices || section == SettingsSection.Usage, providerBackdrop = modelServices,
            scrollContent = section !in listOf(SettingsSection.Extensions, SettingsSection.Memory, SettingsSection.Storage, SettingsSection.DownloadCenter)) {
            val addProvider = { open(SectionRoute(SettingsSection.Model, panel = "addProvider")) }
            when (section) {
                SettingsSection.Memory -> {
                    val feedback = rememberFeedback()
                    val context = LocalContext.current
                    io.github.jackwener.dsh.feature.conversation.ChatRecordsPanel(
                        io.github.jackwener.dsh.feature.conversation.ChatRecordsRequest(io.github.jackwener.dsh.core.mainchat.RecordKind.MEMORY),
                        allProjects = true, projectName = { home.workspaceRepository.project(it)?.name },
                        projectIds = home.workspaceRepository.state.collectAsStateWithLifecycle().value.projects.map { it.id }
                    ) { feedback.show(context.getString(it.label), error = it.label == io.github.jackwener.dsh.R.string.chat_missing) }
                }
                // Preserve existing conversation links to the GitHub authorization flow.
                SettingsSection.Keychain -> RepositoryAccessSettings(
                    returnToChat = if (panel == "github-connect" && onTop) onBack else null)
                SettingsSection.VisualReplies -> VisualReplySettings(vm)
                SettingsSection.Storage -> StorageConversationsSettings(home, vm.storageUsage) {
                    open(SectionRoute(SettingsSection.Storage, panel = "archived"))
                }
                SettingsSection.General -> GeneralSection(vm)
                SettingsSection.Account, SettingsSection.Model, SettingsSection.Magpie,
                SettingsSection.LegacyProviders, SettingsSection.Routing -> MagpieSettings(open,
                    requestChatGptSignIn = chatGptSignIn, onSignInPrompt = { chatGptSignIn = false },
                    term = if (filtering) serviceQuery.trim() else "", settings = vm)
                SettingsSection.Agent -> {
                    LaunchedEffect(Unit) { open(AppNotesRoute) }
                }
                SettingsSection.WebSearch -> BuiltinSearchCard()
                SettingsSection.ChatFolders -> ChatFolderSettings(vm.workspaces)
                SettingsSection.SystemPresets -> SystemPresetSettings()
                SettingsSection.FunctionModels -> FunctionModelsSection(vm, addProvider, open,
                    FunctionModelGroup.entries.firstOrNull { it.name == function })
                SettingsSection.Extensions -> io.github.jackwener.dsh.feature.extensions.ExtensionsSection(open, onTop)
                SettingsSection.Remote -> RemoteSection(hiltViewModel(), { home.setWorkspace(it); open(io.github.jackwener.dsh.nav.HomeRoute) }) { open(io.github.jackwener.dsh.nav.RemoteHostRoute(it)) }
                SettingsSection.Usage -> MagpieUsageSection()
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
                SettingsSection.DownloadCenter -> DownloadCenter(home)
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
        val common = PRESETS.filter { it.id != CUSTOM && matches("${it.name} ${it.id}") }
        if (common.isNotEmpty()) {
            ServiceHeading(R.string.ms_common)
            SettingsCard { common.forEachIndexed { i, preset ->
                SettingsRow(if (preset.id == "deepseek") "DeepSeek API" else preset.name, divider = i > 0,
                    leading = { ProviderMark(preset.builtinMark(), preset.name, 30.dp) },
                    onClick = { dismiss(); provider(preset.id) })
            } }
        }
        if (common.isEmpty() && !matches(custom) && !matches("ChatGPT") && !matches("DeepSeek")) {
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

private fun permissionStatuses(context: Context) =
    PermissionCatalog.all.filter { it.available(context) }.map { item ->
        val systemBlocked = item.runtime?.singleOrNull()?.let { PermissionCatalog.systemBlocked(context, it) } == true
        Triple(item, item.check(context) && !systemBlocked, systemBlocked)
    }

@Composable
private fun OverviewTiles(provider: String, open: (SettingsSection) -> Unit,
                          usage: MagpieSettingsViewModel = hiltViewModel(), ext: ExtensionsViewModel = hiltViewModel()) {
    val tick = resumeTick()
    val context = LocalContext.current
    val permissions = remember(context, tick) { permissionStatuses(context) }
    val granted = stringResource(R.string.sugar_permissions_granted_count, permissions.count { it.second }, permissions.size)

    val range = remember(tick) { UsageRange(UsagePeriod.Day, 0, LocalDate.now(), ZoneId.systemDefault()) }
    val state by usage.usageState.collectAsStateWithLifecycle()
    LaunchedEffect(tick) { if (tick > 0 && BuildConfig.HAS_MAGPIE) usage.refreshUsage(range) }
    val total = state.report?.takeIf { state.range == range }?.total
    val today = total?.let { data ->
        val amount = data.tokens?.let { compactUsage(it.toDouble()) + " Token" } ?: usageAmount(UsageMetric.Calls, data.calls.toDouble())
        stringResource(R.string.usage_cache_hit_today, amount)
    } ?: "—"

    val engine by ext.engineState.collectAsStateWithLifecycle()
    val cached by ext.store.list.collectAsStateWithLifecycle()
    val plugins by produceState(cached?.plugins, cached, engine, tick) {
        value = cached?.plugins
        if (engine == EngineState.Ready && tick > 0) {
            try { value = ext.repo.client.list().plugins } catch (_: ExtException) { /* Keep the last known list. */ }
        }
    }
    val enabled = plugins?.let { list -> stringResource(R.string.sugar_tools_enabled_count, list.count { it.enabled }, list.size) }
    CoreTiles(provider, today, enabled ?: "—", granted, open)
}

@Composable
private fun SettingsIndex(vm: SettingsViewModel, home: HomeViewModel, open: (Route) -> Unit, query: String) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    val model = settings.choice
    val modelName = model.provider?.modelNames?.get(model.model) ?: model.model.takeIf { it.isNotBlank() }
    var folderTab by rememberSaveable { mutableStateOf<Boolean?>(null) }
    folderTab?.let { AgentFolderSheet(vm.workspaces, initiallyExternal = it) { folderTab = null } }
    val onOpen: (SettingsSection) -> Unit = { open(SectionRoute(it)) }
    val installed = installationSummary()
    var themeOpen by rememberSaveable { mutableStateOf(false) }
    if (themeOpen) io.github.jackwener.dsh.core.designsystem.ThemeEditor { themeOpen = false }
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
            settingsIndexEntry(SettingsSection.FunctionModels, onOpen, keywords = "功能模型 默认能力"),
            SettingsIndexEntry(stringResource(R.string.overview_install), keywords = "联网搜索 图片搜索 网页搜索 图源 Linux 安装扩展 增强模块 编程工具 Android Java APK 编译 打包 Linux v2 依赖包 运行环境 终端 安装 更新 卸载 导入 Python Git") {
                InstallationRow(installed)
            },
            SettingsIndexEntry(stringResource(R.string.settings_agent_experience), keywords = "应用经验 学习 记忆 示范 教学 已启用 已停用") {
                PreferenceRow(stringResource(R.string.settings_agent_experience), null, R.drawable.dsw_skill_outline) { open(AppNotesRoute) }
            },
            SettingsIndexEntry(stringResource(R.string.automation), keywords = "定时任务 计划任务 定时提醒 规则") {
                PreferenceRow(stringResource(R.string.automation), null, R.drawable.dsw_clock_outline) { open(AutomationRoute) }
            },
            settingsIndexEntry(SettingsSection.MultiApp, onOpen),
            settingsIndexEntry(SettingsSection.DownloadCenter, onOpen, keywords = stringResource(R.string.download_center_prefer_jian)),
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
                SettingsIndexEntry(stringResource(R.string.skin_title), themes[settings.theme.ordinal],
                    keywords = "主题 外观 夜间 暗色 深色 浅色 跟随系统 dark night appearance system light theme") {
                    PreferenceRow(stringResource(R.string.skin_title), null, R.drawable.sugar_palette,
                        beforeArrow = { io.github.jackwener.dsh.core.designsystem.ThemeModeShortcut(LocalMotion.current) }) { themeOpen = true }
                },
                SettingsIndexEntry(stringResource(R.string.set_language)) { LanguageChoice() },
                settingsIndexEntry(SettingsSection.Memory, onOpen, keywords = "全局记忆 项目记忆 自动记忆 用户档案 固定"),
                settingsIndexEntry(SettingsSection.VisualReplies, onOpen, summary = stringResource(visualModes[settings.visuals.mode.ordinal]),
                    keywords = "图文 配图 画廊 交互 图表 阅读排版 深色阅读 字号 行距 visual images reading"),
                settingsIndexEntry(SettingsSection.General, onOpen),
                settingsIndexEntry(SettingsSection.Storage, onOpen, keywords = "storage"),
                settingsIndexEntry(SettingsSection.Privacy, onOpen, keywords = "登录 网站 钥匙串 浏览器 GitHub privacy keychain"),
        ),
        R.string.set_more to listOf(
                SettingsIndexEntry(stringResource(R.string.agent_project_site), keywords = "GitHub") {
                    PreferenceRow(stringResource(R.string.agent_project_site), null,
                        R.drawable.dsw_globe_outline, onClick = projectLink())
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
    Spacer(Modifier.height(12.dp))
    val provider = model.provider?.name ?: if (DEEPSEEK_MODELS.any { it.first == model.model }) "DeepSeek" else "—"
    OverviewTiles(provider, onOpen)
    groups.drop(1).forEach { (_, group) ->
        if (group.isEmpty()) return@forEach
        Spacer(Modifier.height(16.dp))
        OverviewGroup {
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
    val names = listOf(stringResource(R.string.language_system)) + languages.map(AppLanguage::displayName)
    val selected = AppLanguage.selectedIndex(language, languages)
    SettingsChoice(R.string.set_language, stringResource(R.string.set_language), null, names, selected, R.drawable.dsw_globe_outline) { index ->
        context.findActivity()?.let {
            AppLanguage.set(it, languages.getOrNull(index - 1))
        }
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
    val feedback = rememberFeedback()
    val context = LocalContext.current
    val stacked = LocalConfiguration.current.screenWidthDp < 360 || LocalDensity.current.fontScale > 1.15f
    val strip = if (stacked) Modifier.fillMaxWidth() else Modifier.width(204.dp)
    val available = active && search.enabled && v.images
    var requested by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(v.mode) {
        if (requested == v.mode.ordinal) feedback.show(context.getString(when (requested) {
            0 -> R.string.vr_simple_hint
            1 -> R.string.vr_smart_hint
            else -> R.string.vr_rich_hint
        }))
        requested = null
    }
    SettingsCard(Modifier.padding(top = 8.dp)) {
        SettingsRow(stringResource(R.string.vr_style), divider = false, stacked = stacked) {
            SettingsPill(visualModes, v.mode.ordinal, strip) {
                requested = it
                vm.setVisuals(mode = modes[it])
            }
        }
        SettingsRow(stringResource(R.string.reading_layout), stacked = stacked) {
            SettingsPill(listOf(R.string.reading_compact, R.string.reading_standard, R.string.reading_relaxed), reading, strip) {
                reading = it
                prefs.edit().putInt("reading", it).apply()
            }
        }
        Text(stringResource(R.string.reading_sample), Modifier.padding(start = 18.dp, end = 18.dp, bottom = 10.dp),
            style = io.github.jackwener.dsh.core.designsystem.readingStyle(reading), color = Dsh.colors.labelSecondary)
        SettingsRow(stringResource(R.string.reading_dark)) {
            DSwitch(night, {
                night = it
                prefs.edit().putBoolean("readingNight", it).apply()
                if (it) feedback.show(context.getString(R.string.reading_dark_scope))
            })
        }
        HDivider(Modifier.padding(start = 18.dp))
        ReadAloudVoiceSetting()
        SettingsRow(stringResource(R.string.vr_generate), stringResource(R.string.vr_generate_hint)) {
            DSwitch(available && v.generate, { vm.setVisuals(generate = it) }, enabled = available)
        }
        SettingsRow(stringResource(R.string.vr_widgets)) {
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
    val feedback = rememberFeedback()
    val openOverlay = {
        wantBall = true
        runCatching { context.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}"))) }
            .recoverCatching { context.startActivity(PermissionCatalog.appDetails(context)) }
            .onFailure { wantBall = false; feedback.show(context.getString(R.string.settings_open_failed), error = true) }
        Unit
    }
    val ballOn = s.floatingBall && canOverlay
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SettingsCard {
            SettingsRow(stringResource(R.string.floating_ball), divider = false,
                leading = { SettingsRowIcon(R.drawable.dsw_plugin_pinwheel_outline) },
                onClick = if (canOverlay) null else openOverlay,
                trailing = {
                    DSwitch(ballOn, { on ->
                        if (on && !canOverlay) openOverlay() else { wantBall = false; vm.setBall(on) }
                    })
                })
            ExpandBody(ballOn) {
                SettingsRow(stringResource(R.string.ball_status_setting),
                    leading = { SettingsRowIcon(R.drawable.dsw_gauge_outline) },
                    trailing = { DSwitch(s.ballStatus, { vm.setBallStatus(it) }) })
                ExpandBody(s.ballStatus) {
                    val stacked = LocalConfiguration.current.screenWidthDp < 360 || LocalDensity.current.fontScale > 1.1f
                    SettingsRow(stringResource(R.string.task_position), stacked = stacked,
                        leading = { SettingsRowIcon(R.drawable.dsw_panel_left_outline) },
                        trailing = {
                            SettingsPill(R.string.task_beside, R.string.task_island, s.taskIsland,
                                if (stacked) Modifier.fillMaxWidth() else Modifier.width(136.dp)) {
                                vm.setTaskIsland(it)
                            }
                        })
                }
            }
        }
        SettingsCard {
            SettingsRow(stringResource(R.string.default_assistant), divider = false,
                leading = { SettingsRowIcon(R.drawable.dsw_user_outline) },
                onClick = {
                    if (!vm.openAssistantSettings(context)) feedback.show(context.getString(R.string.settings_open_failed), error = true)
                }, trailing = {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (isAssistant) Tag(stringResource(R.string.assistant_is_default), Tone.Success)
                        DIcon(R.drawable.dsw_chevron_right_outline, size = 14.dp, tint = Dsh.colors.labelTertiary)
                    }
                })
            SettingsRow(stringResource(R.string.allow_external_apps),
                leading = { SettingsRowIcon(R.drawable.dsw_link_outline) },
                trailing = { DSwitch(s.allowExternalApps, { vm.setAllowExternalApps(it) }) })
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

// Only conversation tools use a bottom sheet. Settings use SettingsPanel or SettingsWindow.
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
        permissionStatuses(context).groupBy { it.first.displayGroup() }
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
                                    !screenShellReady() ->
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
                                    SettingsRowIcon(capability.icon, c.labelPrimary)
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
        SettingsPanel(stringResource(capability.title), { selectedCapability = null }, page = true) {
            val feedback = rememberFeedback()
            Column(Modifier.fillMaxWidth().padding(vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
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
                            val status = when {
                                !supported -> R.string.phone_screen_old
                                !s.agentScreen -> R.string.filter_off
                                !screenShellReady() -> R.string.phone_screen_pending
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
                                val label = stringResource(screen.state.label ?: R.string.screen_not_granted)
                                val hint = screen.state.hint?.let { stringResource(it) } ?: item.why(zh)
                                SettingsRow(item.title(zh), "$label · $hint", divider = index > 0,
                                    leading = { StateDot(if (screen.connected) DotKind.Done else DotKind.Idle) },
                                    trailing = {
                                        if (screen.canOpen) DButton(stringResource(R.string.screen_settings), screen.open,
                                            variant = BtnVariant.Outline, size = BtnSize.Sm, enabled = requested == null)
                                    })
                                if (capability.screenControls && android.os.Build.VERSION.SDK_INT >= 30 &&
                                    KeepAliveLauncher.rom.vendor == RomKeepAlive.Vendor.Xiaomi) {
                                    AccessibilityRecoveryRow(screen.connected)
                                }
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
                                        .recoverCatching { context.startActivity(PermissionCatalog.appDetails(context)) }
                                        .onFailure { feedback.show(context.getString(R.string.settings_open_failed), error = true) }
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
                    val wireless = remember(context) { localAdbOf(context) }
                    val adb by wireless.state.collectAsStateWithLifecycle()
                    if (wireless.supported) LocalAdbCard()
                    if (!adb.pairedOn) ShellAccessCard(showSwitch = true)
                }
                if (capability.runtimePermissions) {
                    Text(stringResource(R.string.phone_runtime_hint), Modifier.padding(horizontal = 4.dp),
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
private fun projectLink(): () -> Unit {
    val uri = LocalUriHandler.current
    val feedback = rememberFeedback()
    val error = stringResource(R.string.optimization_open_error)
    return {
        runCatching { uri.openUri("https://github.com/yan450863-ui/SugarDot") }
            .onFailure { feedback.show(error, error = true) }
    }
}

@Composable
private fun AboutSection(vm: SettingsViewModel, onTop: Boolean, openGuide: () -> Unit, openUpdate: () -> Unit, openHistory: () -> Unit,
                         openNetwork: () -> Unit, openFeedback: () -> Unit) {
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
        }
        SettingsCard {
            SettingsLink(stringResource(R.string.getting_started), icon = SettingsSection.GettingStarted.icon, divider = false, onClick = openGuide)
            SettingsLink(stringResource(R.string.network_diagnosis_title), icon = R.drawable.dsw_inspect_outline, onClick = openNetwork)
            SettingsLink(stringResource(R.string.diag_generate), icon = R.drawable.dsw_checklist_outline) { showDiagnostics = true }
            SettingsLink(stringResource(R.string.optimization_feedback), icon = R.drawable.dsw_edit_outline, onClick = openFeedback)
            SettingsLink("GitHub", icon = R.drawable.dsw_globe_outline, onClick = projectLink())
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
        FunctionSettingsGroup(stringResource(R.string.engine), engineSummary, R.drawable.dsw_settings_outline, page = true) {
            EngineSettings(vm, engine)
        }
        HDivider(Modifier.padding(start = 54.dp))
        FunctionSettingsGroup(stringResource(R.string.keep_alive), null, R.drawable.dsw_clock_outline, page = true) { KeepAliveCard(vm) }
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
    val page = rememberFeedback()
    val saved = stringResource(R.string.saved)
    var text by rememberSaveable(s.engineNodeOptions) { mutableStateOf(s.engineNodeOptions) }
    SettingsDisclosure(R.string.set_engine_options, stringResource(R.string.set_engine_options), s.engineNodeOptions.ifEmpty { stringResource(R.string.set_engine_options_none) }) { close ->
        Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val rejected = EngineRuntimeEnv.rejectedNodeOptions(text)
            val sheet = rememberFeedback()
            val scope = rememberCoroutineScope()
            val failed = stringResource(R.string.sugar_settings_save_failed)
            var saving by remember { mutableStateOf(false) }
            var failure by remember { mutableStateOf<String?>(null) }
            Text(stringResource(R.string.set_engine_options_desc), style = DshType.xxs12, color = c.labelTertiary)
            DInput(text, { text = it; failure = null }, placeholder = "--max-old-space-size=1024", enabled = !saving)
            failure?.let { Text(it, style = DshType.xs13, color = c.error) }
            if (rejected.isNotEmpty()) Text(stringResource(R.string.set_engine_options_refused, rejected.joinToString(" ")), style = DshType.xxs12, color = c.error)
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
                DButton(stringResource(R.string.save), {
                    saving = true
                    scope.launch {
                        try {
                            vm.setEngineNodeOptions(text)
                            close()
                            page.show(saved)
                        } catch (e: java.io.IOException) {
                            saving = false
                            failure = e.localizedMessage ?: failed
                            sheet.show(failed, error = true)
                        }
                    }
                }, size = BtnSize.Sm, enabled = !saving && rejected.isEmpty() && text.trim() != s.engineNodeOptions)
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
    val feedback = rememberFeedback()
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
            SettingsRow(stringResource(title), keepAliveHint(kind, zh),
                trailing = {
                    DButton(stringResource(R.string.keep_alive_open), {
                        if (!KeepAliveLauncher.open(context, kind)) feedback.show(context.getString(R.string.settings_open_failed), error = true)
                    }, variant = BtnVariant.Outline, size = BtnSize.Sm)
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
    val s by vm.settings.collectAsStateWithLifecycle()
    val loaded by vm.installedApps.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { vm.loadInstalledApps() }
    var query by rememberSaveable { mutableStateOf("") }
    val matches = remember(loaded, query) {
        val term = query.trim()
        loaded.orEmpty().filter { (name, pkg) -> name.contains(term, true) || pkg.contains(term, true) }
    }
    SettingsPage(stringResource(R.string.notification_scope), onBack, scrollContent = false) {
        SettingsSearch(query, hintId = R.string.search) { query = it }
        Text(stringResource(R.string.notification_apps_desc), Modifier.padding(horizontal = 4.dp, vertical = 10.dp),
            style = DshType.xs13, color = Dsh.colors.labelSecondary)
        when {
            loaded == null -> Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                io.github.jackwener.dsh.core.designsystem.Spinner(20.dp)
            }
            matches.isEmpty() -> Text(stringResource(R.string.notification_search_empty), Modifier.padding(16.dp),
                style = DshType.s14, color = Dsh.colors.labelSecondary)
            else -> SettingsCard {
                LazyColumn {
                    itemsIndexed(matches, key = { _, app -> app.second }) { index, (label, pkg) ->
                        SettingsRow(label, pkg, divider = index > 0) {
                            NamedSwitch(label, pkg !in s.notificationBlocked) { vm.toggleNotificationApp(pkg) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun screenShellReady(): Boolean {
    val context = LocalContext.current
    val wireless = remember(context) { localAdbOf(context) }
    val adb by wireless.state.collectAsStateWithLifecycle()
    if (adb.pairedOn) {
        return adb.ready
    }
    val shizuku by remember(context) { shellAccessOf(context) }.state.collectAsStateWithLifecycle()
    return shizuku.ready
}
