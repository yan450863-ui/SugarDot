package io.github.jackwener.dsh.feature.extensions

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.BtnSize
import io.github.jackwener.dsh.core.designsystem.BtnVariant
import io.github.jackwener.dsh.core.designsystem.DButton
import io.github.jackwener.dsh.core.designsystem.DDialog
import io.github.jackwener.dsh.core.designsystem.DIcon
import io.github.jackwener.dsh.core.designsystem.DInput
import io.github.jackwener.dsh.core.designsystem.DSwitch
import io.github.jackwener.dsh.core.designsystem.DotKind
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.EmptyNote
import io.github.jackwener.dsh.core.designsystem.IconBtn
import io.github.jackwener.dsh.core.designsystem.Segmented
import io.github.jackwener.dsh.core.designsystem.SettingsCard
import io.github.jackwener.dsh.core.designsystem.SettingsGroupTitle
import io.github.jackwener.dsh.core.designsystem.SettingsRow
import io.github.jackwener.dsh.core.designsystem.SettingsRowIcon
import io.github.jackwener.dsh.core.designsystem.Spinner
import io.github.jackwener.dsh.core.designsystem.StateDot
import io.github.jackwener.dsh.core.designsystem.Tone
import io.github.jackwener.dsh.core.extensions.ExtException
import io.github.jackwener.dsh.core.extensions.ExtText
import io.github.jackwener.dsh.core.extensions.InstallSource
import io.github.jackwener.dsh.core.extensions.McpCandidate
import io.github.jackwener.dsh.core.extensions.McpImport
import io.github.jackwener.dsh.core.extensions.McpRemoteAddress
import io.github.jackwener.dsh.core.extensions.McpServer
import io.github.jackwener.dsh.core.extensions.McpServerStatus
import io.github.jackwener.dsh.core.extensions.McpTestResult
import io.github.jackwener.dsh.core.extensions.UserError
import io.github.jackwener.dsh.feature.settings.SettingsDisclosure
import io.github.jackwener.dsh.feature.settings.SettingsDisclosureHeader
import io.github.jackwener.dsh.feature.settings.SettingsField
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** MCP 服务 (§11): saved servers and connection methods. */
@Composable
fun McpTab(vm: ExtensionsViewModel, open: (io.github.jackwener.dsh.nav.Route) -> Unit) {
    val c = Dsh.colors
    val s by vm.settings.collectAsStateWithLifecycle()
    val status by vm.mcpStatus.collectAsStateWithLifecycle()
    var paste by remember { mutableStateOf(false) }
    var connectAnywhere by rememberSaveable { mutableStateOf(false) }
    var connectMagpie by rememberSaveable { mutableStateOf(false) }
    val engine by vm.engineState.collectAsStateWithLifecycle()
    LaunchedEffect(s.mcpServers, engine) {
        if (s.mcpServers.isNotEmpty() && engine == io.github.jackwener.dsh.core.engine.EngineState.Ready) vm.loadMcpStatus()
    }

    if (s.mcpServers.isEmpty()) EmptyNote(stringResource(R.string.ext_mcp_empty)) else {
        SettingsGroupTitle(stringResource(R.string.ext_mcp_saved_servers))
        SettingsCard { s.mcpServers.forEachIndexed { i, m ->
            val st = status?.servers?.firstOrNull { it.server == m.id }
            SettingsRow(m.name, listOf(stringResource(if (m.local) R.string.ext_mcp_kind_npm else R.string.ext_mcp_kind_remote), mcpStateText(m, st)).joinToString(" · "),
                divider = i > 0, onClick = { open(io.github.jackwener.dsh.nav.McpRoute(m.id)) },
                leading = { StateDot(mcpDot(m, st)) },
                trailing = { McpSwitch(vm, m) })
        } }
    }
    if (s.mcpServers.any { it.local }) Text(stringResource(R.string.ext_mcp_local_note, McpServer.MAX_LOCAL_ENABLED), Modifier.padding(start = 4.dp, top = 6.dp),
        style = DshType.xxs12, color = c.labelTertiary)
    SettingsGroupTitle(stringResource(R.string.ext_mcp_new))
    SettingsCard {
        SettingsRow(stringResource(R.string.ext_mcp_magpie_add), divider = false, onClick = { connectMagpie = true },
            leading = { SettingsRowIcon(R.drawable.dsw_link_outline) },
            trailing = { DIcon(R.drawable.dsw_chevron_right_outline, size = 14.dp, tint = c.labelTertiary) })
        SettingsRow(stringResource(R.string.aa_add), dividerInset = 62.dp, onClick = { connectAnywhere = true },
            leading = { SettingsRowIcon(R.drawable.dsw_workspace_tree_outline) },
            trailing = { DIcon(R.drawable.dsw_chevron_right_outline, size = 14.dp, tint = c.labelTertiary) })
        SettingsDisclosure(R.string.ext_mcp_other_add, stringResource(R.string.ext_mcp_other_add), icon = R.drawable.dsw_plus_outline) { close ->
            SettingsRow(stringResource(R.string.ext_mcp_add_form), divider = false, onClick = { close(); open(io.github.jackwener.dsh.nav.McpRoute()) })
            SettingsRow(stringResource(R.string.ext_mcp_add_json), onClick = { close(); paste = true })
            SettingsRow(stringResource(R.string.ext_mcp_add_npm), onClick = { close(); open(io.github.jackwener.dsh.nav.McpRoute(npm = true)) })
        }
    }
    if (paste) PasteJsonDialog(vm) { paste = false }
    if (connectMagpie) MagpieMcpDialog(vm) { connectMagpie = false }
    if (connectAnywhere) AgentsAnywhereDialog(vm.agentsAnywhere) {
        connectAnywhere = false
        vm.loadMcpStatus()
    }
}

@Composable
internal fun McpSwitch(vm: ExtensionsViewModel, m: McpServer, enabled: Boolean = true) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val limit = stringResource(R.string.ext_mcp_local_limit, McpServer.MAX_LOCAL_ENABLED)
    DSwitch(m.enabled, { on -> scope.launch { if (!vm.setMcpEnabled(m.id, on)) android.widget.Toast.makeText(context, limit, android.widget.Toast.LENGTH_LONG).show() } }, enabled = enabled)
}

@Composable
internal fun mcpStateText(m: McpServer, st: McpServerStatus?): String = when {
    !m.enabled -> stringResource(R.string.ext_mcp_state_off)
    m.agentsAnywhereExpiresAt != null && m.agentsAnywhereExpiresAt <= System.currentTimeMillis() -> stringResource(R.string.aa_access_expired)
    st == null -> stringResource(R.string.ext_status_pending)
    st.state == "connected" -> stringResource(R.string.ext_mcp_state_connected, st.toolNames.size)
    st.state == "failed" -> stringResource(R.string.ext_mcp_state_failed) + (st.errorText?.let { " · $it" } ?: "")
    st.state == "disabled" -> stringResource(R.string.ext_mcp_state_off)
    else -> stringResource(R.string.ext_mcp_state_connecting)
}

private fun mcpDot(m: McpServer, st: McpServerStatus?) = when {
    !m.enabled -> DotKind.Idle
    st?.state == "connected" -> DotKind.Done
    st?.state == "failed" -> DotKind.Error
    else -> DotKind.Info
}

private val McpHeaderName = Regex("[!#$%&'*+.^_`|~0-9A-Za-z-]+")

/** Add or edit a server. The connection test does not persist draft changes. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun McpEditorPage(vm: ExtensionsViewModel, serverId: String?, npmNew: Boolean, onDone: () -> Unit) {
    val c = Dsh.colors
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val s by vm.settings.collectAsStateWithLifecycle()
    val status by vm.mcpStatus.collectAsStateWithLifecycle()
    val existing = serverId?.let { s.mcpServers.firstOrNull { m -> m.id == it } }
    if (serverId != null && existing == null) { LaunchedEffect(Unit) { onDone() }; return }
    if (existing?.agentsAnywhereExpiresAt != null) {
        AgentsAnywhereEditor(vm, existing, status?.servers?.firstOrNull { it.server == existing.id }, onDone)
        return
    }
    var kind by rememberSaveable { mutableStateOf(existing?.kind ?: if (npmNew) McpServer.KIND_NPM else McpServer.KIND_REMOTE) }
    var name by rememberSaveable { mutableStateOf(existing?.name.orEmpty()) }
    var url by remember { mutableStateOf(existing?.url.orEmpty()) }
    var pkg by rememberSaveable { mutableStateOf(existing?.`package`.orEmpty()) }
    var args by rememberSaveable { mutableStateOf(existing?.args?.joinToString("\n").orEmpty()) }
    val headers = remember { mutableStateListOf<Pair<String, String>>().apply { existing?.headerNames?.forEach { add(it to "") } } }
    var pending by remember { mutableStateOf<Int?>(null) }
    val busy = pending != null
    var test by remember { mutableStateOf<McpTestResult?>(null) }
    var error by remember { mutableStateOf<UserError?>(null) }
    var operationFailed by remember { mutableStateOf(false) }
    var checkedFields by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }

    fun draft(): McpServer {
        val id = existing?.id ?: McpServer.newId(name.ifBlank { url.substringAfter("://").substringBefore('/').substringBefore('.').ifBlank { pkg.substringAfterLast('/') } },
            s.mcpServers.map { it.id })
        val base = existing ?: McpServer(id)
        return if (kind == McpServer.KIND_NPM) base.copy(name = name.ifBlank { id }, kind = kind, `package` = pkg.trim(), args = args.lines().map { it.trim() }.filter { it.isNotEmpty() })
        else base.copy(name = name.ifBlank { id }, kind = kind, url = url.trim(), headerNames = headers.map { it.first.trim() }.filter { it.isNotEmpty() }.distinct())
    }
    val headerValues = { headers.filter { it.first.isNotBlank() && it.second.isNotEmpty() }.associate { it.first.trim() to it.second } }
    val remote = kind == McpServer.KIND_REMOTE
    val addressIssue = McpRemoteAddress.issue(url)
    val keepHeaders = McpRemoteAddress.matchesSaved(existing, draft())
    val headerNames = headers.map { it.first.trim() }
    val headersIssue = when {
        headerNames.any { !McpHeaderName.matches(it) } || headerNames.distinctBy { it.lowercase() }.size != headerNames.size ||
            headers.any { (_, value) -> value.any { it !in ' '..'~' && it != '\t' } } -> R.string.ext_mcp_header_invalid
        headers.any { (header, value) -> value.isBlank() && !(keepHeaders && header.trim() in existing?.headerNames.orEmpty()) } ->
            if (existing != null && !keepHeaders) R.string.ext_mcp_header_reenter else R.string.ext_mcp_header_invalid
        else -> null
    }
    fun invalidateTest() { test = null; operationFailed = false }
    fun act(message: Int, body: suspend () -> Unit) {
        if (busy) return
        pending = message
        operationFailed = false
        error = null
        scope.launch {
            try { body() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { operationFailed = true }
            finally { pending = null }
        }
    }
    fun submitRemote(save: Boolean) {
        checkedFields = true
        if (addressIssue != null || headersIssue != null || busy) return
        val server = draft()
        val values = headerValues().filterValues { it.isNotBlank() }
        act(if (save) R.string.system_preset_saving else R.string.ext_mcp_testing) {
            if (save) { vm.saveRemoteMcp(server, values); onDone() }
            else { test = null; test = vm.testMcp(server, values) }
        }
    }

    Spacer(Modifier.height(8.dp))
    if (existing == null) Segmented(listOf(stringResource(R.string.ext_mcp_kind_remote), stringResource(R.string.ext_mcp_kind_npm)),
        if (remote) 0 else 1, {
            if (!busy) { kind = if (it == 1) McpServer.KIND_NPM else McpServer.KIND_REMOTE; invalidateTest(); error = null }
        })
    Column(Modifier.fillMaxWidth().padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SettingsField(name, { name = it.take(40) }, stringResource(R.string.ext_mcp_name), enabled = !busy)
        if (remote) {
            SettingsField(url, { url = it; invalidateTest() }, stringResource(R.string.ext_mcp_url), enabled = !busy,
                keyboardType = KeyboardType.Uri, isError = checkedFields && addressIssue != null)
            if (checkedFields && addressIssue != null) {
                Text(stringResource(if (addressIssue == McpRemoteAddress.Issue.LegacySse) R.string.err_mcp_sse_only else R.string.ext_mcp_address_invalid),
                    style = DshType.xxs12, color = c.error)
            }
            var showHeaders by rememberSaveable { mutableStateOf(false) }
            val summary = if (checkedFields && headersIssue != null) stringResource(headersIssue)
                else stringResource(R.string.ext_mcp_header_count, headers.size)
            SettingsDisclosureHeader(stringResource(R.string.ext_mcp_headers), summary,
                showHeaders, enabled = !busy) { showHeaders = !showHeaders }
            if (showHeaders) {
                Column(Modifier.padding(horizontal = 14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    headers.forEachIndexed { i, (h, v) ->
                        Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            SettingsField(h, { headers[i] = it to v; invalidateTest() }, stringResource(R.string.ext_mcp_header_label),
                                Modifier.weight(1f), enabled = !busy)
                            IconBtn(R.drawable.dsw_close_outline, { if (!busy) { headers.removeAt(i); invalidateTest() } },
                                size = 48.dp, contentDescription = stringResource(R.string.delete), enabled = !busy)
                        }
                        SettingsField(v, { headers[i] = h to it; invalidateTest() },
                            stringResource(if (keepHeaders && h in existing?.headerNames.orEmpty()) R.string.ext_mcp_header_saved else R.string.ext_mcp_header_value_label),
                            enabled = !busy, secret = true)
                    }
                    DButton(stringResource(R.string.ext_mcp_header_add), { headers.add("" to ""); invalidateTest() },
                        variant = BtnVariant.Ghost, size = BtnSize.Sm, icon = R.drawable.dsw_plus_outline, enabled = !busy)
                }
            }
        } else {
            if (existing == null) SettingsField(pkg, { pkg = it }, stringResource(R.string.ext_mcp_package), enabled = !busy)
            else SettingsRow(stringResource(R.string.ext_mcp_package), pkg, divider = false)
            SettingsField(args, { args = it }, stringResource(R.string.ext_mcp_args), enabled = !busy, minLines = 2, maxLines = 5)
        }
    }

    // Existing server: switches, live tools.
    if (existing != null) {
        val st = status?.servers?.firstOrNull { it.server == existing.id }
        SettingsCard(Modifier.padding(top = 12.dp)) {
            SettingsRow(stringResource(R.string.ext_enable), mcpStateText(existing, st), divider = false, leading = { StateDot(mcpDot(existing, st)) },
                trailing = { McpSwitch(vm, existing, enabled = !busy) })
            SettingsRow(stringResource(R.string.ext_ask_before_call), stringResource(R.string.ext_ask_before_call_desc),
                trailing = { DSwitch(existing.askBeforeCall, { vm.setMcpAsk(existing.id, it) }, enabled = !busy) })
            if (st != null && st.toolNames.isNotEmpty()) {
                var showTools by rememberSaveable { mutableStateOf(false) }
                SettingsDisclosureHeader(stringResource(R.string.ext_tools), st.toolNames.size.toString(), showTools) { showTools = !showTools }
                if (showTools) st.toolNames.forEach { tool ->
                    SettingsRow(tool.removePrefix("mcp__${existing.id}__"), divider = false)
                }
            }
        }
    }

    // Test result / error, in place.
    test?.let { t ->
        if (t.ok && t.tools.isEmpty()) Notice(stringResource(R.string.ext_mcp_no_tools), Tone.Warn)
        else if (t.ok) Notice(stringResource(R.string.ext_mcp_test_ok, t.tools.size), Tone.Success)
        else Notice(stringResource(if (t.error?.code == "mcp-auth") R.string.err_mcp_auth else R.string.ext_mcp_state_failed), Tone.Warn)
    }
    error?.let { Notice(ExtText.error(context, it), Tone.Warn) }
    pending?.let { Notice(stringResource(it), Tone.Info, busy = true) }
    if (operationFailed) Notice(stringResource(R.string.ext_mcp_action_failed), Tone.Error)

    FlowRow(Modifier.fillMaxWidth().padding(top = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
        verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (existing != null) DButton(stringResource(R.string.delete), { confirmDelete = true }, variant = BtnVariant.Danger, size = BtnSize.Sm, enabled = !busy)
        if (remote) {
            DButton(stringResource(R.string.ext_mcp_magpie_test), { submitRemote(false) },
                variant = if (test == null) BtnVariant.Primary else BtnVariant.Outline, size = BtnSize.Sm, enabled = !busy && url.isNotBlank())
            test?.let { result ->
                DButton(stringResource(if (result.ok) R.string.save else R.string.ext_mcp_save_anyway), { submitRemote(true) },
                    variant = if (result.ok) BtnVariant.Primary else BtnVariant.Outline, size = BtnSize.Sm, enabled = !busy)
            }
        } else if (existing == null) {
            DButton(stringResource(R.string.ext_mcp_install_save), {
                act(R.string.loading) {
                    val r = vm.addNpmMcp(draft())
                    r.onSuccess { onDone() }.onFailure { e -> error = (e as? ExtException)?.error ?: UserError("pnpm-failed", e.message.orEmpty()) }
                }
            }, size = BtnSize.Sm, enabled = InstallSource.npmSpec(pkg.trim()) != null && !busy)
        } else {
            DButton(stringResource(R.string.save), { act(R.string.system_preset_saving) { vm.saveRemoteMcp(draft(), emptyMap()); onDone() } }, size = BtnSize.Sm, enabled = !busy)
        }
    }

    if (confirmDelete && existing != null) DDialog({ confirmDelete = false }, stringResource(R.string.delete), buttons = {
        DButton(stringResource(R.string.cancel), { confirmDelete = false }, variant = BtnVariant.Outline)
        DButton(stringResource(R.string.delete), {
            confirmDelete = false
            act(R.string.loading) { vm.deleteEditedMcp(existing.id); onDone() }
        }, variant = BtnVariant.Danger)
    }) { Text(stringResource(R.string.ext_mcp_remove_confirm, existing.name), style = DshType.s14, color = c.labelSecondary) }
}

/** 粘贴 JSON 配置: classify each entry (§11.1) and add the supported ones. */
@Composable
internal fun PasteJsonDialog(vm: ExtensionsViewModel, initial: String = "", onDismiss: () -> Unit) {
    val c = Dsh.colors
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var text by remember { mutableStateOf(initial) }
    var parsed by remember { mutableStateOf<List<McpCandidate>?>(initial.takeIf { it.isNotBlank() }?.let { runCatching { McpImport.parse(it) }.getOrNull() }) }
    var invalid by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    val supported = parsed.orEmpty().filter { it !is McpCandidate.Unsupported }
    DDialog(onDismiss, stringResource(R.string.ext_mcp_add_json), buttons = {
        DButton(stringResource(R.string.cancel), onDismiss, variant = BtnVariant.Outline)
        if (parsed == null) DButton(stringResource(R.string.ext_mcp_json_parse), {
            runCatching { McpImport.parse(text) }.onSuccess { parsed = it; invalid = false }.onFailure { invalid = true }
        }, enabled = text.isNotBlank())
        else DButton(stringResource(R.string.ext_mcp_json_add, supported.size), {
            busy = true
            scope.launch {
                val n = vm.addCandidates(supported)
                busy = false
                android.widget.Toast.makeText(context, context.getString(R.string.ext_mcp_json_added, n), android.widget.Toast.LENGTH_LONG).show()
                onDismiss()
            }
        }, enabled = supported.isNotEmpty() && !busy)
    }) {
        if (parsed == null) {
            Text(stringResource(R.string.ext_mcp_json_hint), style = DshType.xs13, color = c.labelTertiary)
            DInput(text, { text = it; invalid = false }, placeholder = "{\"mcpServers\": {…}}", singleLine = false, minHeight = 140.dp)
            if (invalid) Text(stringResource(R.string.ext_mcp_json_invalid), style = DshType.xxs12, color = c.error)
        } else {
            if (parsed!!.isEmpty()) Text(stringResource(R.string.ext_mcp_json_none), style = DshType.s14, color = c.labelSecondary)
            parsed!!.forEach { cand ->
                Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(Modifier.padding(top = 7.dp)) { StateDot(if (cand is McpCandidate.Unsupported) DotKind.Warn else DotKind.Done) }
                    Column(Modifier.weight(1f)) {
                        Text(cand.name, style = DshType.s14m, color = c.labelPrimary)
                        Text(when (cand) {
                            is McpCandidate.Remote -> stringResource(R.string.ext_mcp_remote_line, cand.url)
                            is McpCandidate.Npm -> stringResource(R.string.ext_mcp_npm_line, cand.pkg)
                            is McpCandidate.Unsupported -> if (cand.code == "mcp-runtime" && cand.runtime != null) stringResource(R.string.err_mcp_runtime, cand.runtime)
                                else ExtText.error(context, UserError(cand.code))
                        }, style = DshType.xxs12, color = if (cand is McpCandidate.Unsupported) c.warnLabel else c.labelTertiary)
                    }
                }
            }
            if (busy) Spinner(14.dp)
        }
    }
}
