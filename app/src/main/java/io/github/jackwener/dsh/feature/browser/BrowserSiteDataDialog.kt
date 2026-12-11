package io.github.jackwener.dsh.feature.browser

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.browser.BrowserController
import io.github.jackwener.dsh.core.browser.BrowserDataPolicy
import io.github.jackwener.dsh.core.browser.belongsToBrowserSite
import io.github.jackwener.dsh.core.browser.browserSiteHost
import io.github.jackwener.dsh.core.designsystem.BtnVariant
import io.github.jackwener.dsh.core.designsystem.DButton
import io.github.jackwener.dsh.core.designsystem.DDialog
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.launch

@Composable
internal fun BrowserSiteDataDialog(controller: BrowserController, targetProfile: String, close: () -> Unit) {
    val coroutine = rememberCoroutineScope()
    val supported = remember(controller) { controller.supportsSiteDataManagement() }
    var site by remember(targetProfile) { mutableStateOf("") }
    var confirmedHost by remember(targetProfile) { mutableStateOf<String?>(null) }
    var sites by remember(targetProfile) { mutableStateOf<List<String>>(emptyList()) }
    var busy by remember(targetProfile) { mutableStateOf(supported) }
    var failed by remember(targetProfile) { mutableStateOf(false) }
    var cleared by remember(targetProfile) { mutableStateOf<String?>(null) }
    val host = browserSiteHost(site)
    val scopeName = stringResource(if (targetProfile == BrowserDataPolicy.SHARED_PROFILE)
        R.string.browser_site_scope_shared else R.string.browser_site_scope_session)
    LaunchedEffect(controller, targetProfile, supported) {
        if (!supported) return@LaunchedEffect
        try {
            sites = controller.listSiteData(targetProfile)
        } catch (_: TimeoutCancellationException) {
            failed = true
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            failed = true
        } finally {
            busy = false
        }
    }
    DDialog({ if (!busy) close() }, stringResource(R.string.browser_site_data), buttons = {
        DButton(stringResource(R.string.browser_done), { if (!busy) close() }, enabled = !busy)
    }) {
        Text(scopeName, style = DshType.s14m)
        if (!supported) {
            Text(stringResource(R.string.browser_site_data_unsupported), style = DshType.s14)
        } else {
            Text(stringResource(R.string.browser_site_data_description), style = DshType.s14)
            OutlinedTextField(site, { site = it; cleared = null }, Modifier.fillMaxWidth(),
                enabled = !busy, singleLine = true, label = { Text(stringResource(R.string.browser_site_address)) })
            DButton(stringResource(R.string.browser_clear_confirm), { confirmedHost = host },
                variant = BtnVariant.Danger, enabled = host != null && !busy)
            if (busy) Text(stringResource(R.string.browser_working), style = DshType.xs13)
            if (failed) Text(stringResource(R.string.browser_site_data_failed), style = DshType.xs13, color = Dsh.colors.error)
            cleared?.let { Text(stringResource(R.string.browser_site_data_cleared, it), style = DshType.xs13) }
            if (sites.isNotEmpty()) {
                Text(stringResource(R.string.browser_site_data_detected), style = DshType.s14m)
                for (domain in sites) DButton(domain, { site = domain; cleared = null }, enabled = !busy, variant = BtnVariant.Outline)
            }
        }
    }
    confirmedHost?.let { target ->
        DDialog({ if (!busy) confirmedHost = null }, stringResource(R.string.browser_site_data), buttons = {
            DButton(stringResource(R.string.browser_cancel), { confirmedHost = null }, enabled = !busy, variant = BtnVariant.Outline)
            DButton(stringResource(R.string.browser_clear_confirm), {
                if (busy) return@DButton
                busy = true
                failed = false
                cleared = null
                // Close confirmation before running the deletion so that only one dialog remains.
                confirmedHost = null
                coroutine.launch {
                    try {
                        val deletedDomain = controller.clearSiteData(targetProfile, target)
                        sites = sites.filterNot { belongsToBrowserSite("https://$it", deletedDomain) }
                        site = ""
                        cleared = deletedDomain
                    } catch (_: TimeoutCancellationException) {
                        failed = true
                    } catch (error: CancellationException) {
                        throw error
                    } catch (_: Exception) {
                        failed = true
                    } finally {
                        busy = false
                    }
                }
            }, enabled = !busy, variant = BtnVariant.Danger)
        }) {
            Text(stringResource(R.string.browser_site_data_confirm, target, scopeName), style = DshType.s14)
        }
    }
}
