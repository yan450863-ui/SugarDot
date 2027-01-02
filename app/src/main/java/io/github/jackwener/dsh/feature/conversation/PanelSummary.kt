package io.github.jackwener.dsh.feature.conversation

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.*
import java.security.MessageDigest
import org.json.JSONObject

internal data class LastBalance(val value: String, val checked: Long) {
    fun fresh(now: Long) = now - checked in 0L until 180_000L
}

/** One local reading for a specific reply/route. Never persist keys or request bodies. */
internal class PanelBalanceCache(context: Context) {
    private val prefs = context.getSharedPreferences("panel-quota-v1", Context.MODE_PRIVATE)
    private fun key(id: String) = MessageDigest.getInstance("SHA-256").digest(id.toByteArray())
        .joinToString("") { "%02x".format(it) }

    fun read(id: String): LastBalance? = runCatching {
        val json = JSONObject(prefs.getString(key(id), null) ?: return null)
        LastBalance(json.getString("v"), json.getLong("t")).takeIf {
            System.currentTimeMillis() - it.checked in 0..86_400_000L
        }
    }.getOrNull()

    fun save(id: String, item: LastBalance) {
        val editor = prefs.edit()
        prefs.all.entries.sortedByDescending { runCatching { JSONObject(it.value.toString()).getLong("t") }.getOrDefault(0L) }
            .drop(31).forEach { editor.remove(it.key) }
        editor.putString(key(id), JSONObject().put("t", item.checked).put("v", item.value.take(96)).toString()).apply()
    }
}

@Composable
internal fun PanelSummary(icon: Int, title: String, sub: String?, value: String?, tint: Color, open: () -> Unit) {
    WorkCard(Modifier.pressable(open, RoundedCornerShape(17.dp))) {
        Row(Modifier.fillMaxWidth().heightIn(min = 41.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(9.dp)) {
            Box(Modifier.size(36.dp).background(tint.copy(.12f), RoundedCornerShape(12.dp)), contentAlignment = Alignment.Center) {
                DIcon(icon, size = 20.dp, tint = tint)
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(title, style = DshType.s14m, color = workInk, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (!sub.isNullOrEmpty()) Text(sub, style = DshType.xxs12, color = workMuted, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
            }
            if (value != null) Text(value, Modifier.widthIn(max = 108.dp).background(tint.copy(.10f), RoundedCornerShape(10.dp))
                .padding(horizontal = 8.dp, vertical = 5.dp), style = DshType.xxs12m, color = workInk,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
            DIcon(R.drawable.dsw_chevron_right_outline, size = 13.dp, tint = workMuted)
        }
    }
}

@Composable
internal fun PanelRecords(onPage: (HeaderPage) -> Unit) {
    @Composable
    fun Record(page: HeaderPage, icon: Int, label: Int) {
        Row(Modifier.heightIn(min = 44.dp).pressable({ onPage(page) }, Radius.md)
            .padding(horizontal = 7.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            DIcon(icon, size = 17.dp, tint = Dsh.colors.link)
            Text(stringResource(label), style = DshType.xs13m, color = Dsh.colors.link, maxLines = 1)
        }
    }
    Record(HeaderPage.Notes, R.drawable.dsw_flat_list_outline, R.string.chat_note)
    Record(HeaderPage.Plans, R.drawable.dsw_alarm_clock_outline, R.string.dive_schedule)
}

@Composable
internal fun PanelShortcuts(diveLabel: Int, files: () -> Unit, memory: () -> Unit, dive: () -> Unit) {
    val icon = if (diveLabel == R.string.dive_exit) R.drawable.dsw_stop_fill else R.drawable.sugar_dive
    PanelShortcutRow(listOf(Triple(files, R.drawable.dsw_folder_open_outline, R.string.sd_files),
        Triple(memory, R.drawable.dsw_context_injection_outline, R.string.chat_memory),
        Triple(dive, icon, diveLabel))) { it() }
}

@Composable
internal fun <T> PanelShortcutRow(items: List<Triple<T, Int, Int>>, onSelect: (T) -> Unit) {
    val shape = RoundedCornerShape(25.dp)
    Row(Modifier.fillMaxWidth().padding(top = 7.dp, bottom = 8.dp)
        .shadow(5.dp, shape, ambientColor = workInk.copy(.16f), spotColor = workInk.copy(.12f))
        .background(Dsh.colors.floating, shape).border(1.dp, workLine, shape).padding(5.dp),
        verticalAlignment = Alignment.CenterVertically) {
        items.forEachIndexed { i, (page, icon, label) ->
            val accent = listOf(workBlue, Color(0xFF9376CE), Color(0xFF419C8B))[i]
            if (i != 0) Box(Modifier.width(1.dp).height(23.dp).background(workLine))
            Column(Modifier.weight(1f).heightIn(min = 54.dp).pressable({ onSelect(page) }, RoundedCornerShape(19.dp))
                .padding(vertical = 4.dp), horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterVertically)) {
                Box(Modifier.size(36.dp, 26.dp).background(accent.copy(.11f), CircleShape), contentAlignment = Alignment.Center) {
                    DIcon(icon, size = 18.dp, tint = accent)
                }
                Text(stringResource(label), style = DshType.xxs12m, color = workInk, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}
