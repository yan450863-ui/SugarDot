package io.github.jackwener.dsh.feature.settings

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.os.Build
import android.os.PersistableBundle
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.jackwener.dsh.BuildConfig
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.BtnVariant
import io.github.jackwener.dsh.core.designsystem.DButton
import io.github.jackwener.dsh.core.designsystem.DDialog
import io.github.jackwener.dsh.core.designsystem.DIcon
import io.github.jackwener.dsh.core.designsystem.DInput
import io.github.jackwener.dsh.core.designsystem.DSwitch
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.SettingsCard
import io.github.jackwener.dsh.core.designsystem.SettingsRow
import io.github.jackwener.dsh.core.designsystem.copyText
import io.github.jackwener.dsh.core.image.IMAGE_GATEWAY_URL
import io.github.jackwener.dsh.core.image.ImageGatewayStatus
import io.github.jackwener.dsh.core.image.ImageProviderRoute
import io.github.jackwener.dsh.core.image.ImageRoutingRepository
import io.github.jackwener.dsh.core.image.imageRouteId
import io.github.jackwener.dsh.core.image.normalizedImageBaseUrl
import io.github.jackwener.dsh.core.magpie.MAGPIE_PRESET
import io.github.jackwener.dsh.core.provider.ProviderConfig
import io.github.jackwener.dsh.core.provider.activeCredential
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.net.URI
import javax.inject.Inject

@HiltViewModel
class ImageRoutingViewModel @Inject constructor(val repository: ImageRoutingRepository) : ViewModel()

@Composable
internal fun ImageFunctionSettings(
    vm: SettingsViewModel, onAddProvider: () -> Unit, initiallyExpanded: Boolean = false,
    magpieSettings: @Composable (hasDirectDefault: Boolean) -> Unit,
) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    val repository = hiltViewModel<ImageRoutingViewModel>().repository
    val images by repository.settings.collectAsStateWithLifecycle()
    val gatewayStatus by repository.gatewayStatus.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val saveFailed = stringResource(R.string.routing_save_failed)
    val notSet = stringResource(R.string.routing_default_none)
    val allProviders = settings.providers.filterNot { it.preset == MAGPIE_PRESET }
    var imageProviderId by rememberSaveable { mutableStateOf<String?>(null) }
    val imageProvider = allProviders.firstOrNull { it.id == imageProviderId }
        ?: allProviders.firstOrNull { it.id in images.providers } ?: allProviders.firstOrNull()
    val routeOptions = allProviders.flatMap { provider ->
        val route = images.providers[provider.id] ?: return@flatMap emptyList()
        if (!provider.enabled || provider.missingImageCredential() ||
            normalizedImageBaseUrl(route.baseUrl.ifBlank { provider.baseUrl }) == null) return@flatMap emptyList()
        route.models.map { model ->
            RoutingChoice(imageRouteId(provider.id, model), model, provider.name)
        }
    }
    val savedDefault = images.defaultModel
    val defaultChoice = routeOptions.firstOrNull { it.id == savedDefault }
    val defaultSummary = when {
        defaultChoice != null -> "${defaultChoice.detail} · ${defaultChoice.label}"
        savedDefault != null -> stringResource(R.string.routing_default_unavailable, savedDefault)
        else -> notSet
    }
    val gatewaySummary = stringResource(when (gatewayStatus) {
        ImageGatewayStatus.Off -> R.string.off
        ImageGatewayStatus.Starting -> R.string.routing_gateway_starting
        ImageGatewayStatus.Listening -> R.string.routing_gateway_running
        ImageGatewayStatus.Stopping -> R.string.routing_gateway_stopping
        ImageGatewayStatus.Unavailable -> R.string.routing_gateway_unavailable
    })
    var busy by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<String?>(null) }
    fun update(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        failure = null
        scope.launch {
            try {
                action()
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                failure = saveFailed
            } finally {
                busy = false
            }
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        FunctionSettingsGroup(stringResource(R.string.routing_image), defaultSummary.takeUnless { BuildConfig.HAS_MAGPIE },
            R.drawable.dsw_apps_add_outline, initiallyExpanded) {
            magpieSettings(savedDefault != null)
            RoutingPicker(stringResource(if (BuildConfig.HAS_MAGPIE) R.string.magpie_direct_image_default else R.string.routing_default), defaultSummary,
                listOf(RoutingChoice(null, notSet)) + routeOptions, savedDefault,
                enabled = !busy && (routeOptions.isNotEmpty() || savedDefault != null)) { choice ->
                update { repository.setDefault(choice) }
            }
            if (imageProvider == null) {
                if (!BuildConfig.HAS_MAGPIE) AddRoutingProvider(onAddProvider)
            } else {
                RoutingPicker(stringResource(R.string.routing_provider), imageProvider.name,
                    allProviders.map { RoutingChoice(it.id, it.name) }, imageProvider.id, !busy) { imageProviderId = it }
                key(imageProvider.id) {
                    ImageProviderFields(imageProvider, images.providers[imageProvider.id], busy) { baseUrl, models ->
                        update { repository.saveProvider(imageProvider, baseUrl, models) }
                    }
                }
            }
            FunctionSettingsGroup(stringResource(R.string.routing_gateway), gatewaySummary, R.drawable.dsw_api_outline) {
                GatewayFields(images.gatewayEnabled, gatewayStatus, busy,
                    onEnabled = { enabled -> update { repository.setGatewayEnabled(enabled) } },
                    onRetry = repository::retryGateway, readKey = repository::gatewayKey,
                    onRotate = { update { repository.rotateGatewayKey() } })
            }
        }
        failure?.let {
            Text(it, Modifier.padding(horizontal = 12.dp), style = DshType.xs13, color = Dsh.colors.error)
        }
    }
}

@Composable
internal fun ProviderBalanceSettings(vm: SettingsViewModel, onAddProvider: () -> Unit) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    val hasDeepSeekKey by vm.hasKeyFlow.collectAsStateWithLifecycle()
    val balanceProviders = settings.providers.filterNot { it.preset == MAGPIE_PRESET } + listOfNotNull(vm.deepSeekProvider.takeIf {
        hasDeepSeekKey || settings.deepSeekProvider != null
    })
    var balanceProviderId by rememberSaveable { mutableStateOf<String?>(null) }
    val balanceProvider = balanceProviders.firstOrNull { it.id == balanceProviderId } ?: balanceProviders.firstOrNull()
    FunctionSettingsGroup(stringResource(R.string.routing_balance), balanceProvider?.name ?: stringResource(R.string.routing_no_providers),
        R.drawable.dsw_gauge_outline) {
        if (balanceProvider == null) {
            AddRoutingProvider(onAddProvider)
        } else {
            RoutingPicker(stringResource(R.string.routing_provider), balanceProvider.name,
                balanceProviders.map { RoutingChoice(it.id, it.name) }, balanceProvider.id) { balanceProviderId = it }
            key(balanceProvider.id) { RoutedProviderBalanceCard(balanceProvider) }
        }
    }
}

@Composable
internal fun FunctionSettingsGroup(
    title: String,
    summary: String?,
    icon: Int,
    initiallyExpanded: Boolean = false,
    content: @Composable () -> Unit,
) {
    var expanded by rememberSaveable { mutableStateOf(initiallyExpanded) }
    val savedContent = rememberSaveableStateHolder()
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        SettingsCard {
            SettingsDisclosureHeader(title, summary, expanded, icon = icon) { expanded = !expanded }
        }
        if (expanded) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                savedContent.SaveableStateProvider("body", content)
            }
        }
    }
}

@Composable
private fun AddRoutingProvider(onAddProvider: () -> Unit) {
    DButton(stringResource(R.string.prov_add), onAddProvider, variant = BtnVariant.Outline)
}

private data class RoutingChoice(val id: String?, val label: String, val detail: String? = null)

@Composable
private fun RoutingPicker(
    title: String,
    summary: String,
    options: List<RoutingChoice>,
    selected: String?,
    enabled: Boolean = true,
    onChoice: (String?) -> Unit,
) {
    var picking by rememberSaveable { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
        RoutingLabel(title)
        DButton(summary, { picking = true }, modifier = Modifier.fillMaxWidth(), variant = BtnVariant.Outline,
            enabled = enabled, icon = R.drawable.dsw_chevron_down_outline)
    }
    if (picking && enabled) {
        DDialog({ picking = false }, title, buttons = {
            DButton(stringResource(R.string.cancel), { picking = false }, variant = BtnVariant.Outline)
        }) {
            options.forEach { option ->
                SettingsRow(option.label, option.detail, onClick = {
                    picking = false
                    onChoice(option.id)
                }, divider = false, trailing = {
                    if (selected == option.id) DIcon(R.drawable.dsw_check_outline, size = 16.dp, tint = Dsh.colors.labelPrimary)
                })
            }
        }
    }
}

@Composable
private fun ImageProviderFields(
    provider: ProviderConfig,
    saved: ImageProviderRoute?,
    busy: Boolean,
    onSave: (String, List<String>) -> Unit,
) {
    val savedUrl = saved?.baseUrl.orEmpty()
    val savedModels = saved?.models.orEmpty()
    val savedModelText = savedModels.joinToString("\n")
    var baseUrl by rememberSaveable(savedUrl) { mutableStateOf(savedUrl) }
    var modelText by rememberSaveable(savedModelText) { mutableStateOf(savedModelText) }
    val models = modelText.lineSequence().map(String::trim).filter(String::isNotEmpty).distinct().toList()
    val candidates = (provider.activeCredential?.models.orEmpty() + provider.models).distinct().filterNot(models::contains)
    val dirty = baseUrl.trim() != savedUrl || models != savedModels
    val normalizedOverride = normalizedImageBaseUrl(baseUrl)
    val effectiveBase = normalizedOverride ?: normalizedImageBaseUrl(provider.baseUrl).takeIf { baseUrl.isBlank() }
    val invalidUrl = models.isNotEmpty() && effectiveBase == null
    val invalidModels = models.size > 32 || models.any { id -> id.length > 256 || id.any { it.isWhitespace() || it.isISOControl() } }
    val savedOrigin = imageOrigin(savedUrl.ifBlank { provider.baseUrl })
    val nextOrigin = normalizedOverride?.let(::imageOrigin)
    val newOrigin = nextOrigin?.takeIf { models.isNotEmpty() && it != savedOrigin }
    var confirmNewOrigin by remember { mutableStateOf(false) }

    if (!provider.enabled || provider.missingImageCredential()) {
        RoutingLabel(stringResource(if (!provider.enabled) R.string.routing_provider_disabled else R.string.routing_provider_key_missing))
    }
    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
        RoutingLabel(stringResource(R.string.routing_image_url))
        DInput(baseUrl, { baseUrl = it }, placeholder = provider.baseUrl, keyboardType = KeyboardType.Uri)
        if (invalidUrl) RoutingLabel(stringResource(R.string.routing_invalid_url))
    }
    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
        RoutingLabel(stringResource(R.string.routing_image_ids))
        DInput(modelText, { modelText = it }, placeholder = stringResource(R.string.routing_image_ids_hint), singleLine = false)
        if (invalidModels) RoutingLabel(stringResource(R.string.routing_invalid_models))
    }
    if (candidates.isNotEmpty()) {
        RoutingPicker(stringResource(R.string.routing_image_candidates), stringResource(R.string.routing_select_model),
            candidates.map { RoutingChoice(it, it) }, null, !busy) { model ->
            if (model != null) modelText = (models + model).joinToString("\n")
        }
    }
    DButton(stringResource(R.string.save), {
        if (newOrigin != null) confirmNewOrigin = true else onSave(baseUrl.trim(), models)
    }, enabled = dirty && !busy && !invalidUrl && !invalidModels)
    if (confirmNewOrigin && newOrigin != null) DDialog({ confirmNewOrigin = false }, stringResource(R.string.routing_image_origin_title), buttons = {
        DButton(stringResource(R.string.cancel), { confirmNewOrigin = false }, variant = BtnVariant.Outline)
        DButton(stringResource(R.string.save), { confirmNewOrigin = false; onSave(baseUrl.trim(), models) }, enabled = !busy)
    }) {
        Text(stringResource(R.string.routing_image_origin_note, newOrigin), style = DshType.s14, color = Dsh.colors.labelSecondary)
    }
}

private fun imageOrigin(baseUrl: String): String? {
    val uri = runCatching { URI(baseUrl) }.getOrNull() ?: return null
    val scheme = uri.scheme?.lowercase() ?: return null
    val host = uri.host?.lowercase() ?: return null
    val defaultPort = if (scheme == "https") 443 else 80
    val port = uri.port.takeIf { it != -1 && it != defaultPort }
    return "$scheme://$host" + (port?.let { ":$it" } ?: "")
}

private fun ProviderConfig.missingImageCredential() = activeCredential == null &&
    (credentials.isNotEmpty() || hasKey || selectedCredentialId != null)

@Composable
private fun GatewayFields(
    enabled: Boolean,
    status: ImageGatewayStatus,
    busy: Boolean,
    onEnabled: (Boolean) -> Unit,
    onRetry: () -> Unit,
    readKey: () -> String?,
    onRotate: () -> Unit,
) {
    val context = LocalContext.current
    var confirmRotation by rememberSaveable { mutableStateOf(false) }
    SettingsCard {
        SettingsRow(stringResource(R.string.routing_gateway_enable), stringResource(R.string.routing_gateway_local), divider = false,
            trailing = { DSwitch(enabled, onEnabled, enabled = !busy) })
    }
    if (status == ImageGatewayStatus.Unavailable) {
        DButton(stringResource(R.string.retry), onRetry, variant = BtnVariant.Outline, enabled = !busy)
    }
    if (!enabled) return

    RoutingLabel(stringResource(R.string.routing_gateway_address))
    DButton(IMAGE_GATEWAY_URL, { copyText(context, IMAGE_GATEWAY_URL) }, variant = BtnVariant.Outline,
        icon = R.drawable.dsw_copy_outline)
    RoutingLabel(stringResource(R.string.routing_gateway_key))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        DButton(stringResource(R.string.copy), {
            readKey()?.let { value ->
                val clip = ClipData.newPlainText(context.getString(R.string.routing_gateway_key), value)
                if (Build.VERSION.SDK_INT >= 33) clip.description.extras = PersistableBundle().apply {
                    putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
                }
                context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(clip)
            }
        }, variant = BtnVariant.Outline, enabled = !busy, icon = R.drawable.dsw_copy_outline)
        DButton(stringResource(R.string.routing_gateway_rotate), { confirmRotation = true }, variant = BtnVariant.Outline, enabled = !busy)
    }
    if (confirmRotation) DDialog({ confirmRotation = false }, stringResource(R.string.routing_gateway_rotate), buttons = {
        DButton(stringResource(R.string.cancel), { confirmRotation = false }, variant = BtnVariant.Outline)
        DButton(stringResource(R.string.routing_gateway_rotate), { confirmRotation = false; onRotate() })
    }) {
        Text(stringResource(R.string.routing_gateway_rotate_note), style = DshType.s14, color = Dsh.colors.labelSecondary)
    }
}

@Composable
private fun RoutingLabel(text: String) {
    Text(text, style = DshType.xs13m, color = Dsh.colors.labelSecondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
}
