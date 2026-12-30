package io.github.jackwener.dsh.feature.settings

import io.github.jackwener.dsh.core.designsystem.rememberFeedback
import android.content.Context
import android.content.SharedPreferences
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Display
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.capability.HostProfile
import io.github.jackwener.dsh.core.capability.HostProfiles
import io.github.jackwener.dsh.core.designsystem.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

@Composable
internal fun HostInfoRow() {
    val context = LocalContext.current.applicationContext
    val store = remember(context) { HostProfiles(context) }
    var expanded by rememberSaveable { mutableStateOf(false) }
    var profile by remember { mutableStateOf<HostProfile?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    LifecycleResumeEffect(context) {
        val dm = context.getSystemService(DisplayManager::class.java)
        val changes = object : DisplayManager.DisplayListener {
            override fun onDisplayAdded(id: Int) = Unit
            override fun onDisplayRemoved(id: Int) = onDisplayChanged(id)
            override fun onDisplayChanged(id: Int) { if (id == Display.DEFAULT_DISPLAY) reload++ }
        }
        val prefs = context.getSharedPreferences(HostProfiles.PREFS, Context.MODE_PRIVATE)
        val updates = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == null || key.endsWith(".rev")) reload++
        }
        dm?.registerDisplayListener(changes, Handler(Looper.getMainLooper()))
        prefs.registerOnSharedPreferenceChangeListener(updates)
        reload++
        onPauseOrDispose {
            dm?.unregisterDisplayListener(changes)
            prefs.unregisterOnSharedPreferenceChangeListener(updates)
        }
    }
    LaunchedEffect(store, LocalConfiguration.current, reload, expanded) {
        profile = withContext(Dispatchers.IO) { store.profile() }
    }
    Row(Modifier.fillMaxWidth().background(Dsh.colors.bgModule, Radius.md)
        .pressable({ expanded = true }, Radius.md).heightIn(min = 50.dp).padding(horizontal = 13.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        DIcon(R.drawable.dsw_fullscreen_outline, size = 18.dp, tint = Dsh.colors.link)
        Text(stringResource(R.string.host_info_title), Modifier.weight(1f), style = DshType.s14m, color = Dsh.colors.labelPrimary)

        Text(profile?.screen?.let { "${it.size} px" } ?: "—", Modifier.weight(1.3f, fill = false),
            color = Dsh.colors.labelSecondary, style = DshType.xs13, maxLines = 1, overflow = TextOverflow.Ellipsis)
        DIcon(R.drawable.dsw_chevron_right_outline, size = 14.dp, tint = Dsh.colors.labelTertiary)
    }
    if (expanded) CapabilitySheet(onDismissRequest = { expanded = false }) { body ->
        val feedback = rememberFeedback()
        HostPanel(body, profile) { current ->
            scope.launch {
                if (!withContext(Dispatchers.IO) { store.reset(current.id) })
                    feedback.show(context.getString(R.string.host_info_changed), error = true)
                reload++
            }
        }
    }
}

@Composable
internal fun HostPanel(modifier: Modifier, profile: HostProfile?, reset: (HostProfile) -> Unit) {
    val c = Dsh.colors
    val accent = c.link
    Column(modifier.verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 12.dp)) {
        Text(stringResource(R.string.host_info_title), style = DshType.body, color = c.labelPrimary)
        if (profile == null) {
            Text(stringResource(R.string.host_info_unknown), Modifier.padding(vertical = 20.dp), style = DshType.s14, color = c.labelSecondary)
            return@Column
        }
        val d = profile.screen
        Row(Modifier.fillMaxWidth().padding(vertical = 14.dp).background(accent.copy(alpha = .07f), Radius.md)
            .padding(15.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Box(Modifier.size(66.dp), contentAlignment = Alignment.Center) {
                Canvas(Modifier.aspectRatio((d.width.toFloat() / d.height).coerceIn(.36f, 2.8f)).padding(2.dp)) {
                    val radius = CornerRadius(6.dp.toPx())
                    drawRoundRect(accent.copy(alpha = .08f), cornerRadius = radius)
                    drawRoundRect(accent, cornerRadius = radius, style = Stroke(1.5.dp.toPx()))
                    val cx = center.x + profile.dx * size.width / d.width
                    val cy = center.y + profile.dy * size.height / d.height
                    val len = 6.dp.toPx()
                    drawLine(accent, Offset(cx - len, cy), Offset(cx + len, cy), 1.dp.toPx())
                    drawLine(accent, Offset(cx, cy - len), Offset(cx, cy + len), 1.dp.toPx())
                }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("${d.size} px", style = DshType.body, color = c.labelPrimary)
                Text("${Build.MODEL} · Android ${Build.VERSION.RELEASE}", style = DshType.xs13, color = c.labelSecondary)
            }
        }
        HostDatum(R.string.host_info_logical, "${d.dpWidth} × ${d.dpHeight} dp")
        HostDatum(R.string.host_info_density, "${d.dpi} dpi · ${String.format(Locale.ROOT, "%.2f", d.density)}×")
        val orientation = when {
            d.width == d.height -> R.string.host_info_square
            d.width > d.height -> R.string.host_info_landscape
            else -> R.string.host_info_portrait
        }
        HostDatum(R.string.host_info_rotation, "${stringResource(orientation)} · ${d.angle}°")
        HostDatum(R.string.host_info_origin, stringResource(R.string.host_info_axes))
        Box(Modifier.padding(vertical = 8.dp).fillMaxWidth().height(1.dp).background(c.borderL1))
        HostDatum(R.string.host_info_offset, if (!profile.edited) stringResource(R.string.host_info_default)
            else "X ${profile.dx}   Y ${profile.dy} px")
        if (profile.note.isNotEmpty()) Text(profile.note, Modifier.padding(vertical = 6.dp),
            style = DshType.s14, color = c.labelSecondary)
        if (profile.edited) {
            Text(stringResource(R.string.host_info_scope), style = DshType.xs13, color = c.labelSecondary)
            Text(stringResource(R.string.host_info_reset), Modifier.align(Alignment.End)
                .pressable({ reset(profile) }, Radius.md).padding(horizontal = 8.dp, vertical = 14.dp),
                color = c.link, style = DshType.s14m)
        }
    }
}

@Composable
private fun HostDatum(label: Int, value: String) {
    Row(Modifier.fillMaxWidth().heightIn(min = 40.dp).padding(vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(stringResource(label), Modifier.weight(1f), style = DshType.xs13, color = Dsh.colors.labelSecondary)
        Text(value, Modifier.weight(1.7f, fill = false), style = DshType.s14, color = Dsh.colors.labelPrimary,
            textAlign = androidx.compose.ui.text.style.TextAlign.End)
    }
}
