package io.github.jackwener.dsh.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.data.Settings
import io.github.jackwener.dsh.core.designsystem.BtnVariant
import io.github.jackwener.dsh.core.designsystem.DButton
import io.github.jackwener.dsh.core.designsystem.DDialog
import io.github.jackwener.dsh.core.designsystem.DIcon
import io.github.jackwener.dsh.core.designsystem.DMenu
import io.github.jackwener.dsh.core.designsystem.DSwitch
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.MenuItem
import io.github.jackwener.dsh.core.designsystem.SettingsCard
import io.github.jackwener.dsh.core.designsystem.SettingsRow
import io.github.jackwener.dsh.core.designsystem.SettingsRowIcon
import io.github.jackwener.dsh.core.magpie.MAGPIE_PRESET
import io.github.jackwener.dsh.core.provider.DEEPSEEK_MODELS
import io.github.jackwener.dsh.core.provider.ModelSearch
import io.github.jackwener.dsh.core.provider.ReasoningLevel
import io.github.jackwener.dsh.core.search.SearchMode
import io.github.jackwener.dsh.core.search.SearchSettings
import io.github.jackwener.dsh.core.session.SessionCompaction
import io.github.jackwener.dsh.core.session.SessionModel
import io.github.jackwener.dsh.core.session.SessionTitles
import io.github.jackwener.dsh.nav.Route

internal enum class FunctionModelGroup { Search, Image }

@Composable
internal fun FunctionModelsSection(vm: SettingsViewModel, onAddProvider: () -> Unit, open: (Route) -> Unit, initialGroup: FunctionModelGroup? = null) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    val nativeDeepSeekAvailable by vm.nativeDeepSeekAvailable.collectAsStateWithLifecycle(initialValue = false)
    val searchVm: SearchSettingsViewModel = hiltViewModel()
    val search by searchVm.settings.collectAsStateWithLifecycle()
    val searchForm = rememberSearchFormDraft(search, searchVm)
    val titleModel = SessionTitles.pinned(settings)
    val compactionModel = SessionCompaction.pinned(settings)
    val compactionUnavailable = settings.compactionModel != null && compactionModel == null
    val compactionSummary = when {
        compactionUnavailable -> stringResource(R.string.function_model_unavailable)
        compactionModel != null -> stringResource(R.string.function_model_configured, textModelLabel(settings, compactionModel))
        else -> textModelLabel(settings, null)
    }

    Column(Modifier.padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val defaultModel = settings.choice
        val defaultSummary = if (settings.followLastConversationModel) stringResource(R.string.function_model_follow_last)
            else if (defaultModel.isDeepSeek && !nativeDeepSeekAvailable) stringResource(R.string.function_model_unavailable)
            else textModelLabel(settings, SessionModel(defaultModel.provider?.id.orEmpty(), defaultModel.model))
        var chatPicker by remember { mutableStateOf(false) }
        val chatTitle = stringResource(R.string.settings_chat_model)
        SettingsCard {
            SettingsRow(chatTitle, defaultSummary, divider = false, onClick = { chatPicker = true },
                leading = { SettingsRowIcon(R.drawable.dsw_data_outline) },
                trailing = { ModelPickerIcon() })
            if (chatPicker) {
                val dismiss = { chatPicker = false }
                DDialog(dismiss, chatTitle, buttons = { DButton(stringResource(R.string.close), dismiss, variant = BtnVariant.Outline) }) {
                    DefaultModelCard(vm, nativeDeepSeekAvailable)
                    if (!nativeDeepSeekAvailable && settings.providers.none { it.enabled && it.models.isNotEmpty() }) {
                        DButton(stringResource(R.string.prov_add), { dismiss(); onAddProvider() }, variant = BtnVariant.Outline)
                    }
                }
            }
            MagpieImageSettings(open, false, initiallyPicking = initialGroup == FunctionModelGroup.Image)
            val searchTitle = stringResource(R.string.search_settings_title)
            var searchOpen by remember { mutableStateOf(initialGroup == FunctionModelGroup.Search) }
            SettingsRow(searchTitle, searchSummary(search, settings), divider = true,
                onClick = { searchOpen = true }, leading = { SettingsRowIcon(R.drawable.dsw_search_outline) },
                trailing = { ModelPickerIcon() })
            if (searchOpen) {
                var manageOfficial by remember { mutableStateOf(false) }
                val dismiss = { if (manageOfficial) manageOfficial = false else searchOpen = false }
                val title = if (manageOfficial) stringResource(R.string.search_source_deepseek) else searchTitle
                DDialog(dismiss, title, buttons = { DButton(stringResource(R.string.close), dismiss, variant = BtnVariant.Outline) }) {
                    if (manageOfficial) OfficialSearchCredentialsCard(searchVm, onSearch = { manageOfficial = false })
                    else SearchSettingsCard(settings.providers.filterNot { it.preset == MAGPIE_PRESET }, search, searchForm, searchVm) {
                        manageOfficial = true
                    }
                }
            }

            TextModelPicker(stringResource(R.string.function_compaction), settings, compactionModel, nativeDeepSeekAvailable,
                summary = compactionSummary, followsConversation = !compactionUnavailable && compactionModel == null,
                divider = true, icon = R.drawable.dsw_context_injection_outline, filter = { candidate ->
                    SessionCompaction.pinned(settings.copy(compactionProvider = candidate.provider, compactionModel = candidate.model)) != null
                }, onSelect = vm::setCompactionModel)
        }
        TitleSettings(settings, titleModel, nativeDeepSeekAvailable, vm)
    }
}

@Composable
private fun TitleSettings(settings: Settings, pinned: SessionModel?, nativeDeepSeekAvailable: Boolean, vm: SettingsViewModel) {
    SettingsCard {
        SettingsRow(stringResource(R.string.title_group), divider = false,
            leading = { SettingsRowIcon(R.drawable.dsw_edit_outline) },
            trailing = { DSwitch(settings.autoTitle, vm::setAutoTitle) })
        if (settings.autoTitle) {
            TextModelPicker(stringResource(R.string.title_model), settings, pinned, nativeDeepSeekAvailable, onSelect = vm::setTitleModel)
            val effort = SessionTitles.effort(settings)
            val levels = listOf(ReasoningLevel(SessionTitles.LOWEST, "")) + SessionTitles.levels(settings)
            var effortMenu by remember { mutableStateOf(false) }
            Box {
                SettingsRow(stringResource(R.string.title_effort),
                    titleEffortName(effort, levels.firstOrNull { it.id == effort }?.name ?: effort),
                    onClick = { effortMenu = true }, trailing = { ModelPickerIcon() })
                DMenu(effortMenu, { effortMenu = false }) {
                    levels.forEach { level ->
                        MenuItem(titleEffortName(level.id, level.name), {
                            effortMenu = false
                            vm.setTitleEffort(level.id.takeUnless { it == SessionTitles.LOWEST })
                        }, selected = level.id == effort)
                    }
                }
            }
        }
    }
}

@Composable
private fun TextModelPicker(
    title: String,
    settings: Settings,
    selected: SessionModel?,
    nativeDeepSeekAvailable: Boolean,
    summary: String = textModelLabel(settings, selected),
    followsConversation: Boolean = selected == null,
    divider: Boolean = true,
    icon: Int? = null,
    filter: (SessionModel) -> Boolean = { true },
    onSelect: (String?, String?) -> Unit,
) {
    var picking by remember { mutableStateOf(false) }
    SettingsRow(title, summary, divider = divider, onClick = { picking = true },
        leading = { icon?.let { SettingsRowIcon(it) } }, trailing = { ModelPickerIcon() })
    if (!picking) return
    val groupName = stringResource(R.string.magpie_groups)
    val options = buildList {
        if (nativeDeepSeekAvailable) DEEPSEEK_MODELS.forEach { (id, label) ->
            val model = SessionModel("", id)
            if (filter(model)) add(FunctionModelOption(model, label, "DeepSeek"))
        }
        settings.providers.filter { it.enabled }.forEach { provider ->
            val providerLabel = if (provider.id == io.github.jackwener.dsh.core.magpie.MAGPIE_GROUP_PROVIDER) groupName else provider.name
            provider.models.forEach { id ->
                val model = SessionModel(provider.id, id)
                if (filter(model)) add(FunctionModelOption(model, provider.modelNames[id] ?: id, providerLabel))
            }
        }
    }
    var query by remember { mutableStateOf("") }
    val shown = options.filter { ModelSearch.matches(query, it.model.model, it.label, it.provider) }
    val close = { picking = false }
    fun choose(model: SessionModel?) {
        close()
        onSelect(model?.provider, model?.model)
    }
    DDialog(close, title, buttons = { DButton(stringResource(R.string.close), close, variant = BtnVariant.Outline) }) {
        if (ModelSearch.shown(options.size)) SettingsField(query, { query = it }, stringResource(R.string.search_models))
        Column {
            FunctionModelOptionRow(stringResource(R.string.title_model_follow), null, followsConversation) { choose(null) }
            shown.groupBy { it.provider }.forEach { (provider, models) ->
                Text(provider, Modifier.padding(start = 14.dp, top = 10.dp),
                    style = DshType.xs13m, color = Dsh.colors.labelSecondary)
                models.forEach { option ->
                    FunctionModelOptionRow(option.label, null, option.model == selected) { choose(option.model) }
                }
            }
            if (shown.isEmpty()) SettingsRow(stringResource(R.string.search_models_none), divider = false)
        }
    }
}

private data class FunctionModelOption(val model: SessionModel, val label: String, val provider: String)

@Composable
private fun FunctionModelOptionRow(label: String, detail: String?, selected: Boolean, onClick: () -> Unit) =
    SettingsRow(label, detail, divider = false, onClick = onClick, trailing = {
        if (selected) DIcon(R.drawable.dsw_check_outline, size = 16.dp, tint = Dsh.colors.selectionAccent)
    })

@Composable
private fun ModelPickerIcon() = DIcon(R.drawable.dsw_chevrons_up_down_outline, size = 14.dp, tint = Dsh.colors.labelTertiary)

@Composable
private fun textModelLabel(settings: Settings, model: SessionModel?): String = when {
    model == null -> stringResource(R.string.title_model_follow)
    model.isDeepSeek -> "${DEEPSEEK_MODELS.firstOrNull { it.first == model.model }?.second ?: model.model} · DeepSeek"
    else -> {
        val provider = settings.providers.firstOrNull { it.id == model.provider }
        val name = if (model.provider == io.github.jackwener.dsh.core.magpie.MAGPIE_GROUP_PROVIDER) stringResource(R.string.magpie_groups)
            else provider?.name ?: model.provider
        "${provider?.modelNames?.get(model.model) ?: model.model} · $name"
    }
}

@Composable
private fun searchSummary(search: SearchSettings, settings: Settings): String = when {
    !search.enabled -> stringResource(R.string.off)
    search.mode == SearchMode.Auto -> when {
        search.autoFallback.secretName == null && !search.prefersBuiltin -> stringResource(R.string.search_mode_auto)
        search.autoPreferConfigured -> stringResource(sourceLabelId(search.autoFallback))
        else -> stringResource(R.string.function_search_auto_fallback, stringResource(sourceLabelId(search.autoFallback)))
    }
    search.mode == SearchMode.Independent -> stringResource(sourceLabelId(search.manualSource))
    search.builtinGateway -> stringResource(R.string.search_source_magpie_integrated)
    search.gatewayProviderId == null -> stringResource(R.string.search_source_magpie)
    else -> settings.providers.firstOrNull { it.enabled && it.id == search.gatewayProviderId }?.name
        ?: stringResource(R.string.search_gateway_unavailable)
}

@Composable
private fun titleEffortName(id: String, name: String): String = when (id) {
    SessionTitles.LOWEST -> stringResource(R.string.title_effort_lowest)
    SessionTitles.CONVERSATION -> stringResource(R.string.title_effort_conversation)
    else -> name
}
