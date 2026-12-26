package io.github.jackwener.dsh.feature.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.*
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.roundToInt

@Composable
internal fun ServiceSheet(title: String, close: () -> Unit, action: @Composable () -> Unit = {}, done: Boolean = true, header: @Composable () -> Unit = {},
                          content: @Composable ColumnScope.() -> Unit) {
    CapabilitySheet(close) { body ->
        Column(body.imePadding().padding(horizontal = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, Modifier.weight(1f).padding(start = 8.dp), style = DshType.base16m, maxLines = 2, overflow = TextOverflow.Ellipsis, color = Dsh.colors.labelPrimary)
                action()
                if (done) DButton(stringResource(R.string.fr_finish), close, variant = BtnVariant.Ghost)
            }
            header()
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(bottom = 12.dp), content = content)
        }
    }
}

internal data class ServiceKey(val ref: String, val name: String, val masked: String, val protocol: String,
                               val on: Boolean, val secret: String = "", val identity: Any = Any()) {
    override fun toString() = "ServiceKey(masked)"
    fun json() = JSONObject().put("ref", ref).put("name", name).put("protocol", protocol).put("on", on)
        .apply { if (ref.isEmpty()) put("secret", secret) }
}

internal fun keyDraft(original: List<ServiceKey>, keys: List<ServiceKey>) = JSONObject()
    .put("original", JSONArray(original.map { it.ref })).put("rows", JSONArray(keys.map { it.json() }))

@Composable
internal fun ServiceKeys(keys: List<ServiceKey>, routing: String, update: (List<ServiceKey>) -> Unit,
                         route: (String) -> Unit, close: () -> Unit) {
    var editing by remember { mutableStateOf<Int?>(null) }
    var strategies by remember { mutableStateOf(false) }
    val first = keys.firstOrNull { it.on }
    val protocols = magpieKeyProtocols()
    val routes = routingOptions()
    fun move(i: Int, target: Int) {
        if (i != target && target in keys.indices) update(keys.toMutableList().apply { add(target, removeAt(i)) })
    }
    ServiceSheet(stringResource(R.string.magpie_key), close, action = {
        IconBtn(R.drawable.dsw_plus_outline, { editing = keys.size }, size = 48.dp, contentDescription = stringResource(R.string.magpie_add_key))
    }) {
        keys.forEachIndexed { i, k -> key(k.identity) {
            val primary = k === first && routing in listOf("", "order")
            val c = Dsh.colors
            val mark = if (primary) Modifier.background(c.selectionAccent.copy(alpha = .07f), Radius.md)
                .border(1.dp, c.selectionAccent.copy(alpha = .4f), Radius.md) else Modifier
            val label = k.name.ifBlank { k.masked }
            Row(Modifier.fillMaxWidth().height(66.dp).then(mark).padding(end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                val current by rememberUpdatedState(i)
                val relocate by rememberUpdatedState<(Int) -> Unit> { move(i, it) }
                val up = stringResource(R.string.fr_up)
                val down = stringResource(R.string.fr_down)
                Box(Modifier.width(40.dp).fillMaxHeight().semantics {
                    contentDescription = label
                    customActions = buildList {
                        if (i > 0) add(CustomAccessibilityAction(up) { move(i, i - 1); true })
                        if (i < keys.lastIndex) add(CustomAccessibilityAction(down) { move(i, i + 1); true })
                    }
                }.pointerInput(keys.size) {
                    var start = 0
                    var offset = 0f
                    detectDragGesturesAfterLongPress(onDragStart = { start = current; offset = 0f }) { event, drag ->
                        event.consume()
                        offset += drag.y
                        relocate((start + (offset / size.height).roundToInt()).coerceIn(keys.indices))
                    }
                }, contentAlignment = Alignment.Center) { DIcon(R.drawable.dsw_drag_handle_outline, size = 20.dp, tint = c.labelTertiary) }
                Column(Modifier.weight(1f).pressable({ editing = i }).padding(vertical = 7.dp)) {
                    Text(label, style = DshType.s14m, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(listOfNotNull(k.masked.takeIf { k.name.isNotBlank() }, protocols.find { it.first == k.protocol }?.second,
                        stringResource(R.string.fr_preferred).takeIf { primary }).joinToString(" · "),
                        style = DshType.xs13, color = if (primary) c.selectionAccent else c.labelSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Box(Modifier.semantics { contentDescription = label }) {
                    DSwitch(k.on, { on -> update(keys.toMutableList().apply { set(i, k.copy(on = on)) }) },
                        enabled = !k.on || keys.any { it !== k && it.on })
                }
            }
        } }
        SettingsRow(stringResource(R.string.magpie_routing), routes.find { it.first == routing }?.second ?: routing,
            onClick = { strategies = !strategies }, divider = false, trailing = { Chevron(open = strategies) })
        if (strategies) MagpieOptions(routes, routing, false) { route(it); strategies = false }
    }
    editing?.let { i ->
        val old = keys.getOrNull(i)
        var name by remember { mutableStateOf(old?.name.orEmpty()) }
        var secret by remember { mutableStateOf(old?.secret.orEmpty()) }
        var protocol by remember { mutableStateOf(old?.protocol.orEmpty()) }
        var visible by remember { mutableStateOf(false) }
        var deleting by remember { mutableStateOf(false) }
        val saved = !old?.ref.isNullOrEmpty()
        DDialog({ editing = null }, stringResource(if (old == null) R.string.magpie_add_key else R.string.magpie_key), buttons = {
            DButton(stringResource(R.string.cancel), { editing = null }, variant = BtnVariant.Ghost)
            DButton(stringResource(R.string.magpie_apply_models), {
                val row = (old ?: ServiceKey("", "", "", "", true)).copy(name = name.trim(), protocol = protocol,
                    secret = secret.trim(), masked = if (saved) old!!.masked else "•••• " + secret.trim().takeLast(4).takeIf { secret.trim().length > 8 }.orEmpty())
                update(keys.toMutableList().apply { if (old == null) add(row) else set(i, row) })
                editing = null
            }, enabled = saved || secret.isNotBlank() && keys.none { it !== old && it.secret == secret.trim() })
        }) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SettingsField(name, { name = it }, stringResource(R.string.ms_key_name))
                if (saved) Text(old!!.masked) else SettingsField(secret, { secret = it }, "API Key", secret = !visible, trailing = {
                    DButton(stringResource(if (visible) R.string.settings_hide_key else R.string.settings_show_key),
                        { visible = !visible }, variant = BtnVariant.Ghost, size = BtnSize.Sm)
                })
                Text(stringResource(R.string.magpie_key_protocol), style = DshType.xs13m)
                MagpieOptions(protocols, protocol, false) { protocol = it }
                if (old != null && (keys.any { it !== old && it.on } || keys.all { it.ref.isEmpty() } && keys.size == 1)) {
                    DButton(stringResource(if (deleting) R.string.ms_confirm_remove else R.string.delete), {
                        if (!deleting) deleting = true else { update(keys.filterIndexed { j, _ -> j != i }); editing = null }
                    }, variant = BtnVariant.Danger)
                }
            }
        }
    }
}
