package io.github.jackwener.dsh.feature.settings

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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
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
import io.github.jackwener.dsh.core.data.Effort
import io.github.jackwener.dsh.core.data.WorkDetails
import io.github.jackwener.dsh.core.designsystem.BtnSize
import io.github.jackwener.dsh.core.designsystem.findActivity
import io.github.jackwener.dsh.core.designsystem.BtnVariant
import io.github.jackwener.dsh.core.designsystem.CodeCard
import io.github.jackwener.dsh.core.designsystem.DButton
import io.github.jackwener.dsh.core.designsystem.DIcon
import io.github.jackwener.dsh.core.designsystem.DInput
import io.github.jackwener.dsh.core.designsystem.DDialog
import io.github.jackwener.dsh.core.designsystem.DSwitch
import io.github.jackwener.dsh.core.designsystem.DTopBar
import io.github.jackwener.dsh.core.designsystem.DotKind
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.EmptyNote
import io.github.jackwener.dsh.core.designsystem.FilterPill
import io.github.jackwener.dsh.core.designsystem.Fmt
import io.github.jackwener.dsh.core.designsystem.Hairline
import io.github.jackwener.dsh.core.designsystem.HDivider
import io.github.jackwener.dsh.core.designsystem.IconBtn
import io.github.jackwener.dsh.core.designsystem.LocalSugarSettings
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
import io.github.jackwener.dsh.core.engine.EngineState
import io.github.jackwener.dsh.core.magpie.MAGPIE_PRESET
import io.github.jackwener.dsh.core.model.ToolGroup
import io.github.jackwener.dsh.core.provider.ModelSearch
import io.github.jackwener.dsh.core.provider.PRESETS
import io.github.jackwener.dsh.core.provider.CUSTOM
import io.github.jackwener.dsh.core.provider.NATIVE_DEEPSEEK
import io.github.jackwener.dsh.feature.account.DeepSeekOfficialMark
import io.github.jackwener.dsh.feature.conversation.HomeViewModel
import io.github.jackwener.dsh.nav.AppNotesRoute
import io.github.jackwener.dsh.nav.AutomationRoute
import io.github.jackwener.dsh.nav.MagpiePluginsRoute
import io.github.jackwener.dsh.nav.MagpieRoute
import io.github.jackwener.dsh.nav.NotifAppsRoute
import io.github.jackwener.dsh.nav.ProviderRoute
import io.github.jackwener.dsh.nav.Route
import io.github.jackwener.dsh.nav.SectionRoute
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private fun openKeyPage(context: android.content.Context) {
    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://platform.deepseek.com/api_keys")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
}

@Composable
fun isZh(): Boolean = LocalConfiguration.current.locales[0].language == "zh"

enum class SettingsSection(val label: Int, val icon: Int) {
    Account(R.string.acct_nav, R.drawable.dsw_user_outline), General(R.string.set_entry_points, R.drawable.dsw_panel_left_outline),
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
    Usage(R.string.set_usage, R.drawable.dsw_gauge_outline), Privacy(R.string.privacy_title, R.drawable.dsw_shield_outline), Phone(R.string.app_authorization, R.drawable.dsw_perm_full_access),
    About(R.string.set_about, R.drawable.dsw_info_outline),
    OptimizationFeedback(R.string.optimization_feedback, R.drawable.dsw_edit_outline),
    GitHubLogin(R.string.settings_github_login, R.drawable.dsw_globe_outline),
    AppUpdate(R.string.upd_app_title, R.drawable.dsw_download_outline),
    EngineUpdate(R.string.engine_update_title, R.drawable.dsw_download_outline),
    ReleaseHistory(R.string.release_history_title, R.drawable.dsw_flat_list_outline),
    NetworkDiagnosis(R.string.network_diagnosis_title, R.drawable.dsw_inspect_outline),
    Maintenance(R.string.sugar_diagnostics_report, R.drawable.dsw_inspect_outline),
    ExportFolders(R.string.app_authorization_storage, R.drawable.dsw_data_outline),
    MultiApp(R.string.multi_app_title, R.drawable.dsw_share_outline),
    CapabilityChecks(R.string.capability_check_title, R.drawable.dsw_check_circle_outline),
    Backup(R.string.backup_title, R.drawable.dsw_archive_outline);
    companion object {
        fun of(name: String?): SettingsSection? =
            if (name.equals("Account", true)) Model else entries.firstOrNull { it.name.equals(name, true) }
    }
}

/**
 * A settings page: top bar (Back = up one level, the same as system Back) over one scrolling
 * column. Every settings page is its own destination (nav.Routes), so there is no in-page back logic.
 */
@Composable
fun SettingsPage(title: String, onBack: () -> Unit, actions: @Composable () -> Unit = {},
                 footer: @Composable () -> Unit = {}, content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalSugarSettings provides true, LocalDshColors provides SettingsDsh) {
      MaterialTheme(colorScheme = schemeOf(SettingsDsh)) {
        SettingsDisclosureHost { modifier ->
            Column(modifier.fillMaxSize().background(Dsh.colors.bgBase).statusBarsPadding().imePadding(),
                horizontalAlignment = Alignment.CenterHorizontally) {
                Row(Modifier.widthIn(max = 640.dp).fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(Modifier.size(44.dp).clip(CircleShape).background(Dsh.colors.bgLayer1)
                        .clickable(role = Role.Button, onClick = onBack), contentAlignment = Alignment.Center) {
                        DIcon(R.drawable.dsw_chevron_left_outline, size = 19.dp,
                            contentDescription = stringResource(R.string.back))
                    }
                    Text(title, Modifier.weight(1f), style = DshType.l20, color = Dsh.colors.labelPrimary,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                    actions()
                }
                // Apply IME insets before scrolling so visible editor controls stay above the keyboard.
                Column(Modifier.widthIn(max = 640.dp).weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())
                    .padding(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 24.dp)) {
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
fun SettingsIndexScreen(onBack: () -> Unit, open: (Route) -> Unit, vm: SettingsViewModel = hiltViewModel()) {
    var query by rememberSaveable { mutableStateOf("") }
    var searchOpen by rememberSaveable { mutableStateOf(false) }
    SettingsPage(stringResource(R.string.settings), onBack,
        actions = {
            SettingsSearchAction(query, searchOpen,
                onOpen = { searchOpen = true },
                onChange = { query = it; searchOpen = true },
                onClose = { query = ""; searchOpen = false })
        }) {
        SettingsIndex(vm, open = open, query = query)
    }
}

/** One settings section page; its sub-pages are opened with [open]. [onTop]: the current page (sheets show on one page only). */
@Composable
fun SettingsSectionScreen(section: SettingsSection, home: HomeViewModel, onBack: () -> Unit, open: (Route) -> Unit, onTop: Boolean = true, vm: SettingsViewModel = hiltViewModel(), function: String? = null) {
    val modelServices = section in setOf(SettingsSection.Account, SettingsSection.Model, SettingsSection.Magpie,
        SettingsSection.LegacyProviders, SettingsSection.Routing)
    var providersOpen by rememberSaveable { mutableStateOf(false) }
    var chatGptSignIn by remember { mutableStateOf(false) }
    SettingsPage(stringResource(when {
        section == SettingsSection.CapabilityChecks -> R.string.settings_model_test
        section == SettingsSection.WebSearch -> R.string.set_function_models
        section == SettingsSection.Magpie && BuildConfig.HAS_MAGPIE -> R.string.set_model
        else -> section.label
    }), onBack, actions = {
        if (modelServices) DButton(stringResource(R.string.magpie_add_provider), { providersOpen = true },
            variant = BtnVariant.Outline, size = BtnSize.Sm)
    }) {
        val addProvider = { open(SectionRoute(SettingsSection.Model)) }
        when (section) {
            SettingsSection.General -> GeneralSection(vm)
            SettingsSection.Account, SettingsSection.Model, SettingsSection.Magpie,
            SettingsSection.LegacyProviders, SettingsSection.Routing -> MagpieSettings(open,
                requestChatGptSignIn = chatGptSignIn, onSignInPrompt = { chatGptSignIn = false })
            SettingsSection.Agent -> {
                LaunchedEffect(Unit) { open(AppNotesRoute) }
            }
            SettingsSection.WebSearch -> FunctionModelsSection(vm, addProvider, open, FunctionModelGroup.Search)
            SettingsSection.ChatFolders -> ChatFolderSettings(vm.workspaces)
            SettingsSection.SystemPresets -> SystemPresetSettings()
            SettingsSection.FunctionModels -> FunctionModelsSection(vm, addProvider, open,
                FunctionModelGroup.entries.firstOrNull { it.name == function })
            SettingsSection.Extensions -> io.github.jackwener.dsh.feature.extensions.ExtensionsSection(open, onTop)
            SettingsSection.Remote -> RemoteSection(hiltViewModel(), { home.setWorkspace(it) }) { open(io.github.jackwener.dsh.nav.RemoteHostRoute(it)) }
            SettingsSection.Usage -> MagpieUsageSection()
            SettingsSection.Privacy -> PrivacySettings(vm)
            SettingsSection.Phone -> PhoneSection(vm) { open(NotifAppsRoute) }
            SettingsSection.About -> AboutSection(
                openUpdate = { open(SectionRoute(SettingsSection.AppUpdate)) },
                openEngineUpdate = { open(SectionRoute(SettingsSection.EngineUpdate)) },
                openHistory = { open(SectionRoute(SettingsSection.ReleaseHistory)) },
                openNetwork = { open(SectionRoute(SettingsSection.NetworkDiagnosis)) },
                openFeedback = { open(SectionRoute(SettingsSection.OptimizationFeedback)) })
            SettingsSection.OptimizationFeedback -> OptimizationFeedbackSection(
                openGitHubLogin = { open(SectionRoute(SettingsSection.GitHubLogin)) }, onTop = onTop)
            SettingsSection.GitHubLogin -> GitHubLoginSection()
            SettingsSection.AppUpdate -> AppUpdateSection(vm,
                openHistory = { open(SectionRoute(SettingsSection.ReleaseHistory)) })
            SettingsSection.EngineUpdate -> io.github.jackwener.dsh.feature.update.EngineUpdateSection(vm.engineUpdater)
            SettingsSection.ReleaseHistory -> ReleaseHistorySection()
            SettingsSection.NetworkDiagnosis -> NetworkDiagnosisSection()
            SettingsSection.Maintenance -> MaintenanceSection(vm)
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

@Composable
private fun AddProviderDialog(dismiss: () -> Unit, open: (Route) -> Unit, signIn: () -> Unit) {
    val title = stringResource(R.string.magpie_add_provider)
    fun provider(preset: String?) = open(MagpieRoute(MagpiePageKind.Provider.name, preset = preset))
    DDialog(dismiss, title, buttons = { DButton(stringResource(R.string.close), dismiss, variant = BtnVariant.Outline) }) {
        Column {
            SettingsLink(stringResource(R.string.prov_custom), icon = R.drawable.dsw_plus_outline, divider = false,
                onClick = { dismiss(); provider(null) })
            SettingsRow("DeepSeek", leading = { ProviderMark("builtin:deepseek-color", "DeepSeek") },
                onClick = { dismiss(); open(ProviderRoute(id = NATIVE_DEEPSEEK)) })
            SettingsRow("ChatGPT", leading = { ProviderMark("builtin:openai", "ChatGPT") }, onClick = { dismiss(); signIn() })
            PRESETS.filterNot { it.id == CUSTOM || it.id == "deepseek" }.forEach { preset ->
                SettingsRow(preset.name, leading = { ProviderMark("builtin:${preset.id}", preset.name) },
                    onClick = { dismiss(); provider(preset.id) })
            }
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
private fun SettingsIndex(vm: SettingsViewModel, open: (Route) -> Unit, query: String) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    val model = settings.choice
    val modelName = model.provider?.modelNames?.get(model.model) ?: model.model.takeIf { model.provider != null }
    val onOpen: (SettingsSection) -> Unit = { open(SectionRoute(it)) }
    val groups = listOf(
        listOf(
                settingsIndexEntry(SettingsSection.SystemPresets, onOpen),
                settingsIndexEntry(SettingsSection.ChatFolders, onOpen),
                SettingsIndexEntry(stringResource(R.string.set_busy_send), keywords = stringResource(R.string.busy_queue)) {
                    BusySendChoice(settings.busySend, vm::setBusySend)
                },
        ),
        listOf(
                SettingsIndexEntry(stringResource(R.string.settings_agent_experience)) {
                    SettingsIndexRow(stringResource(R.string.settings_agent_experience), R.drawable.dsw_skill_outline) { open(AppNotesRoute) }
                },
                SettingsIndexEntry(stringResource(R.string.automation)) {
                    SettingsIndexRow(stringResource(R.string.automation), R.drawable.dsw_clock_outline) { open(AutomationRoute) }
                },
        ),
        listOf(
                settingsIndexEntry(SettingsSection.Phone, onOpen),
                settingsIndexEntry(SettingsSection.MultiApp, onOpen),
                settingsIndexEntry(SettingsSection.Privacy, onOpen),
        ),
        listOf(
                SettingsIndexEntry(stringResource(R.string.set_language)) { LanguageChoice() },
                settingsIndexEntry(SettingsSection.General, onOpen),
                SettingsIndexEntry(stringResource(R.string.set_work_details)) {
                    WorkDetailsChoice(settings.workDetails, vm::setWorkDetails)
                },
        ),
        listOf(
                settingsIndexEntry(SettingsSection.Usage, onOpen),
                settingsIndexEntry(SettingsSection.Remote, onOpen),
                settingsIndexEntry(SettingsSection.Backup, onOpen),
                settingsIndexEntry(SettingsSection.ExportFolders, onOpen),
                settingsIndexEntry(SettingsSection.Maintenance, onOpen),
                settingsIndexEntry(SettingsSection.About, onOpen,
                    keywords = "GitHub ${stringResource(R.string.optimization_feedback)} ${stringResource(R.string.upd_app_title)} ${stringResource(R.string.engine_update_title)} ${stringResource(R.string.network_diagnosis_title)}"),
        ),
    )
    val officialTitle = stringResource(R.string.deepseek_official_title)
    val officialSummary = stringResource(R.string.deepseek_official_settings_summary)
    val openOfficial = { open(ProviderRoute(id = io.github.jackwener.dsh.core.provider.NATIVE_DEEPSEEK)) }
    val official = SettingsIndexEntry(officialTitle, summary = officialSummary, keywords = "DeepSeek API OAuth") {
        SettingsIndexRow(officialTitle, R.drawable.deepseek_official_mark, summary = officialSummary, onClick = openOfficial)
    }
    val githubLogin = SettingsIndexEntry(stringResource(R.string.settings_github_login), keywords = "GitHub") {
        GitHubLoginContent()
    }
    val modelServices = stringResource(SettingsSection.Model.label)
    val modelEntries = listOfNotNull(
        if (BuildConfig.HAS_MAGPIE) SettingsIndexEntry(stringResource(R.string.magpie_groups), keywords = modelServices) {
            SettingsIndexRow(stringResource(R.string.magpie_groups), R.drawable.dsw_branch_outline) {
                open(MagpieRoute(MagpiePageKind.Groups.name))
            }
        } else null,
    )
    Column(Modifier.padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(21.dp)) {
        if (query.isBlank()) {
            SettingsHomeHero(vm) { onOpen(SettingsSection.Model) }
            SettingsCard { githubLogin.content() }
            SettingsHomeShortcuts({ onOpen(SettingsSection.FunctionModels) }, { onOpen(SettingsSection.Extensions) })
            groups.forEach { group ->
                SettingsCard {
                    group.forEach { entry -> entry.content() }
                }
            }
        } else {
            val results = (listOf(official, settingsIndexEntry(SettingsSection.Model, onOpen, summary = modelName), githubLogin,
                settingsIndexEntry(SettingsSection.FunctionModels, onOpen), settingsIndexEntry(SettingsSection.Extensions, onOpen)) + groups.flatten() + modelEntries).filter {
                ModelSearch.matches(query, it.title, it.summary, it.keywords)
            }
            if (results.isEmpty()) EmptyNote(stringResource(R.string.settings_search_none))
            else SettingsCard { results.forEach { entry -> entry.content() } }
        }
    }
}

@Composable
private fun SettingsSearchAction(
    query: String,
    open: Boolean,
    onOpen: () -> Unit,
    onChange: (String) -> Unit,
    onClose: () -> Unit,
) {
    if (open || query.isNotBlank()) {
        DInput(query, onChange, Modifier.widthIn(min = 150.dp, max = 220.dp).height(40.dp),
            placeholder = stringResource(R.string.settings_search_hint), minHeight = 40.dp,
            trailing = {
                IconBtn(R.drawable.dsw_close_outline, onClose, size = 36.dp,
                    contentDescription = stringResource(R.string.settings_search_clear))
            })
    } else {
        IconBtn(R.drawable.dsw_search_outline, onOpen, size = 40.dp,
            contentDescription = stringResource(R.string.settings_search_hint))
    }
}

@Composable
private fun OfficialAccountCard(vm: SettingsViewModel, onOpen: () -> Unit) {
    val state by vm.account.state.collectAsStateWithLifecycle()
    val action = when {
        state.signedIn -> R.string.deepseek_official_signed_in
        state.active -> R.string.acct_waiting
        else -> R.string.acct_sign_in
    }
    SettingsCard {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            DeepSeekOfficialMark(36.dp)
            Text(stringResource(R.string.deepseek_official_title), Modifier.weight(1f),
                style = DshType.base16m, color = Dsh.colors.labelPrimary)
            DButton(stringResource(action), onOpen, size = BtnSize.Sm,
                variant = if (state.signedIn || state.active) BtnVariant.Outline else BtnVariant.Primary)
        }
    }
}

private data class SettingsIndexEntry(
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
    badge: Int = 0,
    summary: String? = null,
    keywords: String? = null,
): SettingsIndexEntry {
    val title = stringResource(section.label)
    return SettingsIndexEntry(title, summary, keywords) {
        SettingsIndexRow(title, section.icon, badge, summary) { onOpen(section) }
    }
}

@Composable
private fun SettingsIndexRow(title: String, icon: Int, badge: Int = 0, summary: String? = null, onClick: () -> Unit) {
    val c = Dsh.colors
    val titleStyle = DshType.base16m.copy(fontSize = 17.sp)
    Row(Modifier.fillMaxWidth().heightIn(min = 60.dp).clickable(role = Role.Button, onClick = onClick)
        .padding(horizontal = 14.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        if (icon == R.drawable.deepseek_official_mark) DeepSeekOfficialMark(36.dp) else SettingsIndexIcon(icon)
        if (summary.isNullOrBlank()) Text(title, Modifier.weight(1f), style = titleStyle, color = c.labelPrimary)
        else {
            Text(title, Modifier.weight(.57f), style = titleStyle, color = c.labelPrimary)
            Text(summary, Modifier.weight(.43f, fill = false), style = DshType.xs13, color = c.labelSecondary,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        if (badge > 0) Tag(stringResource(R.string.ext_updates_badge, badge), Tone.Info)
        DIcon(R.drawable.dsw_chevron_right_outline, size = 15.dp, tint = c.labelSecondary)
    }
}

@Composable
private fun LanguageChoice() {
    val context = LocalContext.current
    val tick = resumeTick()
    val languages = remember(context) { AppLanguage.supported(context) }
    val language = remember(context, tick) { AppLanguage.current(context) }
    SettingsChoice(R.string.set_language, stringResource(R.string.set_language), null,
        listOf(stringResource(R.string.language_system)) + languages.map(AppLanguage::displayName),
        AppLanguage.selectedIndex(language, languages), icon = R.drawable.dsw_globe_outline) { index ->
        context.findActivity()?.let { AppLanguage.set(it, languages.getOrNull(index - 1)) }
    }
}

@Composable
private fun WorkDetailsChoice(details: WorkDetails, onSelect: (WorkDetails) -> Unit) {
    InlineSettingsChoice(stringResource(R.string.set_work_details), R.drawable.dsw_checklist_outline,
        listOf(stringResource(R.string.details_compact), stringResource(R.string.details_standard), stringResource(R.string.details_detailed)),
        details.ordinal) { onSelect(WorkDetails.entries[it]) }
}

@Composable
private fun BusySendChoice(behavior: BusySend, onSelect: (BusySend) -> Unit) {
    InlineSettingsChoice(stringResource(R.string.set_busy_send), R.drawable.dsw_send_outline,
        listOf(stringResource(R.string.busy_queue), stringResource(R.string.busy_steer)), behavior.ordinal) {
        onSelect(BusySend.entries[it])
    }
}

@Composable
private fun InlineSettingsChoice(title: String, icon: Int, options: List<String>, selected: Int, select: (Int) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            SettingsIndexIcon(icon)
            Text(title, style = DshType.base16m, color = Dsh.colors.labelPrimary)
        }
        Segmented(options, selected, select, Modifier.fillMaxWidth())
    }
}

/** Re-evaluates on every ON_RESUME (coming back from a system settings page). */
@Composable
private fun resumeTick(): Int {
    val owner = LocalLifecycleOwner.current
    var tick by remember { mutableStateOf(0) }
    DisposableEffect(owner) {
        val obs = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_RESUME) tick++ }
        owner.lifecycle.addObserver(obs); onDispose { owner.lifecycle.removeObserver(obs) }
    }
    return tick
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
        val ballBlocked = (s.floatingBall || wantBall) && !canOverlay
        SettingsRow(stringResource(R.string.floating_ball), stringResource(if (ballBlocked) R.string.overlay_needed else R.string.floating_ball_desc), divider = false,
            onClick = if (ballBlocked) openOverlay else null,
            trailing = { DSwitch(s.floatingBall && canOverlay, { on -> if (on && !canOverlay) openOverlay() else { wantBall = false; vm.setBall(on) } }) })
        if (s.floatingBall && canOverlay) SettingsRow(stringResource(R.string.ball_status_setting), stringResource(R.string.ball_status_setting_desc),
            trailing = { DSwitch(s.ballStatus, { vm.setBallStatus(it) }) })
        SettingsRow(stringResource(R.string.default_assistant), stringResource(R.string.default_assistant_desc), onClick = { vm.openAssistantSettings(context) },
            trailing = {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (isAssistant) Tag(stringResource(R.string.assistant_is_default), Tone.Success)
                    DIcon(R.drawable.dsw_chevron_right_outline, size = 14.dp, tint = Dsh.colors.labelTertiary)
                }
            })
        SettingsRow(stringResource(R.string.allow_external_apps), stringResource(R.string.allow_external_apps_desc),
            trailing = { DSwitch(s.allowExternalApps, { vm.setAllowExternalApps(it) }) })
        ReadAloudVoiceSetting()
    }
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

/** 手机权限: every Android permission the tools may need, with status and a jump to its system page. */
@Composable
private fun PhoneSection(vm: SettingsViewModel, onNotificationApps: () -> Unit) {
    val c = Dsh.colors
    val s by vm.settings.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val zh = isZh()
    var bump by remember { mutableStateOf(0) }
    val tick = resumeTick() + bump
    // Runtime permissions denied with "don't ask again": 去授权 opens the app's settings page instead.
    var requested by remember { mutableStateOf<String?>(null) }
    var blocked by rememberSaveable { mutableStateOf(setOf<String>()) }
    val runtime = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { res ->
        bump++
        val id = requested
        requested = null
        if (id != null && res.values.none { it } && PermissionCatalog.permanentlyDenied(context, res.keys)) blocked = blocked + id
    }
    val permissions = remember(context, tick) {
        PermissionCatalog.all.filter { it.available(context) }.map { item ->
            val systemBlocked = item.runtime?.singleOrNull()?.let { PermissionCatalog.systemBlocked(context, it) } == true
            Triple(item, item.check(context) && !systemBlocked, systemBlocked)
        }
    }
    SettingsCard {
        permissions.forEach { (p, granted, systemBlocked) ->
            val openSettings = p.id in blocked || systemBlocked
            val detail = if (systemBlocked) stringResource(R.string.permission_system_blocked) else null
            SettingsRow(p.title(zh), detail, divider = false,
                leading = { StateDot(if (granted) DotKind.Done else if (systemBlocked) DotKind.Error else DotKind.Idle) },
                trailing = {
                    if (granted) Text(stringResource(R.string.granted), style = DshType.xs13, color = c.labelSecondary)
                    else DButton(stringResource(if (openSettings) R.string.open_system_settings else R.string.go_grant), {
                        val rt = p.runtime
                        if (rt != null && !openSettings) { requested = p.id; runtime.launch(rt.toTypedArray()) }
                        else if (rt != null) runCatching { context.startActivity(PermissionCatalog.appDetails(context).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                        else runCatching { context.startActivity((p.intent(context) ?: PermissionCatalog.appDetails(context)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                    }, variant = BtnVariant.Outline, size = BtnSize.Sm)
                })
        }
        if (permissions.any { (item, granted, _) -> item.restrictedSetting && !granted }) {
            Text(stringResource(R.string.restricted_hint), Modifier.padding(horizontal = 14.dp), style = DshType.xxs12, color = c.labelSecondary)
        }
    }
    Spacer(Modifier.height(8.dp))
    SettingsDisclosure(R.string.set_capabilities, stringResource(R.string.set_capabilities),
        stringResource(R.string.sugar_tools_enabled_count, s.enabledGroups.size, ToolGroup.entries.size),
        icon = R.drawable.dsw_apps_add_outline) {
        ToolGroup.entries.forEach { group ->
            val (title, _) = groupLabel(group)
            SettingsRow(stringResource(title), divider = false,
                trailing = { DSwitch(group in s.enabledGroups, { vm.setGroup(group, it) }) })
        }
    }
    SettingsCard(Modifier.padding(top = 8.dp)) {
        SettingsRow(stringResource(R.string.notification_apps), stringResource(R.string.notification_apps_desc), divider = false, onClick = onNotificationApps,
            trailing = { DIcon(R.drawable.dsw_chevron_right_outline, size = 14.dp, tint = c.labelTertiary) })
    }
    Spacer(Modifier.height(8.dp))
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        ShellAccessCard()
        LocalAdbCard()
        SettingsCard {
            val degraded = remember { vm.agentScreenDegraded }
            SettingsRow(stringResource(R.string.agent_screen_setting), stringResource(R.string.agent_screen_setting_desc) +
                (if (degraded) "\n" + stringResource(R.string.agent_screen_setting_desc_degraded) else ""), divider = false,
                trailing = { DSwitch(s.agentScreen, vm::setAgentScreen) })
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
private fun AboutSection(openUpdate: () -> Unit, openEngineUpdate: () -> Unit, openHistory: () -> Unit,
                         openNetwork: () -> Unit, openFeedback: () -> Unit) {
    val uri = LocalUriHandler.current
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.fillMaxWidth().padding(vertical = 20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            androidx.compose.foundation.Image(androidx.compose.ui.res.painterResource(R.drawable.sugar_brand),
                stringResource(R.string.app_name), Modifier.size(64.dp))
            Text(stringResource(R.string.version, BuildConfig.VERSION_NAME), Modifier.padding(top = 8.dp),
                style = DshType.base16m, color = Dsh.colors.labelPrimary)
        }
        SettingsCard {
            SettingsLink(stringResource(R.string.upd_app_title), icon = R.drawable.dsw_download_outline, divider = false, onClick = openUpdate)
            SettingsLink(stringResource(R.string.engine_update_title), icon = R.drawable.dsw_download_outline, onClick = openEngineUpdate)
            SettingsLink(stringResource(R.string.release_history_title), icon = R.drawable.dsw_flat_list_outline, onClick = openHistory)
            SettingsLink(stringResource(R.string.network_diagnosis_title), icon = R.drawable.dsw_inspect_outline, onClick = openNetwork)
        }
        SettingsCard {
            SettingsLink(stringResource(R.string.optimization_feedback), icon = R.drawable.dsw_edit_outline, divider = false, onClick = openFeedback)
            SettingsLink("GitHub", icon = R.drawable.dsw_globe_outline, onClick = {
                runCatching { uri.openUri("https://github.com/yan450863-ui/SugarDot") }
            })
        }
    }
}

@Composable
private fun MaintenanceSection(vm: SettingsViewModel) {
    val checks by vm.doctor.collectAsStateWithLifecycle()
    val engine by vm.engineState.collectAsStateWithLifecycle()
    val report by vm.diagnostics.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { vm.runDoctor() }
    Spacer(Modifier.height(8.dp))
    SettingsCard {
        SettingsLink(stringResource(R.string.sugar_diagnostics_report), stringResource(R.string.diag_entry_desc),
            icon = R.drawable.dsw_inspect_outline, divider = false, onClick = { vm.openDiagnostics() })
    }
    report?.let { DiagnosticsSheet(it, vm::closeDiagnostics) }
    val checkSummary = checks.takeIf { it.isNotEmpty() }?.let {
        stringResource(R.string.sugar_diagnostics_check_summary, it.count { check -> check.ok == true }, it.size)
    }
    val engineSummary = stringResource(when (engine) {
        EngineState.Ready -> R.string.engine_ready
        EngineState.Starting -> R.string.starting_engine
        EngineState.Stopped -> R.string.engine_idle
        is EngineState.Failed -> R.string.sugar_engine_unavailable
    })
    Column(Modifier.padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        FunctionSettingsGroup(stringResource(R.string.doctor), checkSummary, R.drawable.dsw_checklist_outline,
            initiallyExpanded = engine is EngineState.Failed) {
            checks.filterNot { it.fix != null }.forEach { ch ->
                SettingsRow(ch.title, ch.detail, divider = false,
                    leading = { StateDot(when (ch.ok) { true -> DotKind.Done; false -> DotKind.Error; null -> DotKind.Idle }) },
                    onClick = ch.fix?.let { f -> { runCatching { vm.context.startActivity(Intent(f).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } } })
            }
            DButton(stringResource(R.string.doctor_rerun), { vm.runDoctor() }, variant = BtnVariant.Outline,
                size = BtnSize.Sm, icon = R.drawable.dsw_refresh_outline)
        }
        FunctionSettingsGroup(stringResource(R.string.engine), engineSummary, R.drawable.dsw_settings_outline) {
            EngineSettings(vm, engine)
        }
        FunctionSettingsGroup(stringResource(R.string.engine_log), null, R.drawable.dsw_inspect_outline) {
            EngineDiagnosticLogs(vm, engine)
        }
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
        vm.engineVersion?.let { SettingsRow(stringResource(R.string.engine_version), "DeepSeek Harness $it", divider = false) }
        (engine as? EngineState.Failed)?.let { failure ->
            SettingsRow(stringResource(R.string.sugar_engine_unavailable), failure.message.take(300),
                divider = vm.engineVersion != null, leading = { StateDot(DotKind.Error) })
        }
        DButton(stringResource(R.string.restart_engine), { vm.restartEngine(); vm.runDoctor() }, Modifier.padding(horizontal = 14.dp),
            variant = BtnVariant.Outline, size = BtnSize.Sm, enabled = !starting)
        SettingsRow(stringResource(R.string.ext_safe_mode_start), stringResource(R.string.ext_safe_mode_start_desc),
            onClick = if (starting) null else ({ ext.startSafeMode(); vm.runDoctor() }),
            leading = { SettingsRowIcon(R.drawable.dsw_shield_outline) }, dividerInset = 62.dp,
            trailing = { DIcon(R.drawable.dsw_chevron_right_outline, size = 14.dp, tint = Dsh.colors.labelTertiary) })
        EngineOptionRows(vm)
    }
    FunctionSettingsGroup(stringResource(R.string.keep_alive), null, R.drawable.dsw_clock_outline) { KeepAliveCard(vm) }
}

@Composable
private fun EngineDiagnosticLogs(vm: SettingsViewModel, engine: EngineState) {
    val snapshot by produceState<Pair<String?, String?>?>(null, vm, engine) {
        value = withContext(Dispatchers.IO) {
            vm.engineLog to runCatching { vm.lastEngineExit }.getOrNull()
        }
    }
    val logs = snapshot
    if (logs == null || (logs.first.isNullOrBlank() && logs.second.isNullOrBlank())) {
        Text(stringResource(if (logs == null) R.string.loading else R.string.sugar_diagnostics_no_logs),
            Modifier.padding(horizontal = 14.dp), style = DshType.xs13, color = Dsh.colors.labelSecondary)
    } else {
        logs.first?.takeIf { it.isNotBlank() }?.let { CodeCard(it, label = "engine.log", maxHeight = 320.dp) }
        logs.second?.takeIf { it.isNotBlank() }?.let { CodeCard(it, label = stringResource(R.string.engine_last_exit), maxHeight = 320.dp) }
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
    val c = Dsh.colors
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
        RomKeepAlive.kinds(rom.vendor).forEach { kind ->
            // Re-read on every resume so coming back from system settings updates the battery row.
            val status = remember(tick, kind) { KeepAliveLauncher.status(context, kind) }
            val statusText = stringResource(when (status) {
                RomKeepAlive.RowStatus.Exempt -> R.string.keep_alive_exempt
                RomKeepAlive.RowStatus.NotExempt -> R.string.keep_alive_not_exempt
                RomKeepAlive.RowStatus.Unreadable -> R.string.keep_alive_unreadable
                RomKeepAlive.RowStatus.ManualCheck -> R.string.keep_alive_manual_check
            })
            // Vendor switches can't be read, so those rows get no dot: a grey dot read as "off". State is always spelled out in text.
            val dot = when (status) {
                RomKeepAlive.RowStatus.Exempt -> DotKind.Done
                RomKeepAlive.RowStatus.NotExempt -> DotKind.Error
                RomKeepAlive.RowStatus.Unreadable -> DotKind.Warn
                RomKeepAlive.RowStatus.ManualCheck -> null
            }
            SettingsRow(stringResource(when (kind) {
                RomKeepAlive.Kind.AutoStart -> R.string.keep_alive_autostart
                RomKeepAlive.Kind.Background -> R.string.keep_alive_background
                RomKeepAlive.Kind.Battery -> R.string.keep_alive_battery
            }), keepAliveHint(kind, zh) + if (status == RomKeepAlive.RowStatus.Exempt) "" else "\n" + statusText,
                leading = if (dot == null) null else ({ StateDot(dot) }),
                trailing = {
                    if (status == RomKeepAlive.RowStatus.Exempt) Text(statusText, style = DshType.xs13, color = c.labelTertiary)
                    else DButton(stringResource(R.string.keep_alive_open), { KeepAliveLauncher.open(context, kind) }, variant = BtnVariant.Outline, size = BtnSize.Sm)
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
    val direct = remember(kind) { kind == RomKeepAlive.Kind.Battery || KeepAliveLauncher.hasVendorScreen(context, kind) }
    return if (direct || RomKeepAlive.targets(vendor, kind).firstOrNull() == RomKeepAlive.APP_DETAILS) hint
    else stringResource(R.string.keep_alive_via_app_info, hint)
}

/** Notification whitelist: which apps' notifications the agent may read (default none). */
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

/**
 * First run without a credential (dsh onboarding's model step): whale + 探索未至之境, then the
 * choice — 登录 DeepSeek 账号 (primary; the sign-in dialog and the in-app sign-in screen take over) or 使用 API
 * Key (the key card). Straight into the conversation once either exists.
 */
@Composable
fun Onboarding(showKey: Boolean, onShowKey: (Boolean) -> Unit, onDone: () -> Unit, onThirdParty: () -> Unit = {}, vm: SettingsViewModel = hiltViewModel()) {
    val c = Dsh.colors
    Column(Modifier.fillMaxSize().background(c.bgBase).statusBarsPadding().navigationBarsPadding().imePadding().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        Spacer(Modifier.height(48.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            io.github.jackwener.dsh.core.designsystem.SugarMark(width = 34.dp)
            Spacer(Modifier.width(10.dp))
            Text(stringResource(R.string.hero_title), style = DshType.xl24.copy(fontWeight = androidx.compose.ui.text.font.FontWeight(500)), color = c.labelPrimary)
        }
        Spacer(Modifier.height(12.dp))
        Text(stringResource(R.string.onb_tagline), style = DshType.s14, color = c.labelTertiary, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        Spacer(Modifier.height(32.dp))
        SettingsCard {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.provider_unified_add), style = DshType.base16m, color = c.labelPrimary)
                Text(stringResource(R.string.provider_unified_welcome), style = DshType.xs13, color = c.labelTertiary)
                DButton(stringResource(R.string.prov_add), onThirdParty, Modifier.fillMaxWidth(), size = BtnSize.Lg)
            }
        }
        Spacer(Modifier.height(12.dp))
        Text(stringResource(R.string.onb_disclaimer), style = DshType.xxs12, color = c.labelTertiary, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
    }
}

@Composable
private fun HDividerSpaced() = io.github.jackwener.dsh.core.designsystem.HDivider(Modifier.padding(vertical = 4.dp))
