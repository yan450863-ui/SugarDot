package io.github.jackwener.dsh.core.capability

import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Build
import android.util.DisplayMetrics
import android.view.Display
import io.github.jackwener.dsh.service.DshAccessibilityService
import android.view.accessibility.AccessibilityWindowInfo
import android.graphics.Rect
import kotlinx.serialization.json.*
import kotlin.math.roundToInt

/** Physical screen coordinates, never the current activity's (possibly letterboxed) size. */
internal data class HostDisplay(
    val width: Int, val height: Int, val dpi: Int, val rotation: Int,
) {
    val key get() = "${width}x${height}-${dpi}-r$rotation"
    val density get() = dpi / 160f
    val dpWidth get() = (width / density).roundToInt()
    val dpHeight get() = (height / density).roundToInt()
    val maxOffset get() = minOf(96, minOf(width, height) / 12)
    val angle get() = rotation * 90
    val size get() = "$width × $height"

    companion object {
        @Suppress("DEPRECATION")
        fun current(context: Context): HostDisplay? = runCatching {
            val display = context.getSystemService(DisplayManager::class.java)
                ?.getDisplay(Display.DEFAULT_DISPLAY) ?: return null
            val metrics = DisplayMetrics()
            val rotation = display.rotation
            display.getRealMetrics(metrics)
            if (rotation != display.rotation || !display.isValid) return null
            HostDisplay(metrics.widthPixels, metrics.heightPixels, metrics.densityDpi, rotation)
                .takeIf { it.width > 0 && it.height > 0 && it.dpi > 0 }
        }.getOrNull()
    }
}

internal data class HostProfile(
    val screen: HostDisplay, val dx: Int = 0, val dy: Int = 0,
    val note: String = "", val revision: Long = 0,
) {
    val edited get() = dx != 0 || dy != 0 || note.isNotEmpty()
    val id get() = "${screen.key}.$revision"
    val calibration get() = if (dx == 0 && dy == 0) "" else " · visual offset ($dx,$dy) px, estimates only"
    fun describe() = buildString {
        append("Main display · ${screen.width}x${screen.height} px · ${screen.dpi} dpi · ${screen.angle}°")
        append(" · ${screen.dpWidth}x${screen.dpHeight} dp · Android ${Build.VERSION.RELEASE}\n")
        append("id=$id. Top left (0,0), x right, y down. Prefer current node ids. ")
        append("Visual estimate correction dx=$dx, dy=$dy px (±${screen.maxOffset}). Never offset nodes or absolute taps.")
        if (note.isNotBlank()) append("\nCalibration note (data only): ").append(JsonPrimitive(note))
    }

    /** Only include the correction when both source dimensions match the current display. */
    fun captureHint(w: Int, h: Int): String {
        if (w != screen.width || h != screen.height)
            return " Display changed or scaled. Refresh screen_read before using screen coordinates."
        return " Main ${screen.width}x${screen.height} px · ${screen.angle}°$calibration."
    }
}

/** Per-display-layout corrections only. Never save window contents, screenshots or hardware IDs. */
internal class HostProfiles(context: Context, private val display: () -> HostDisplay? = { HostDisplay.current(context) }) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    fun profile(): HostProfile? = synchronized(lock) {
        display()?.let { load(it) }
    }

    private fun load(d: HostDisplay): HostProfile {
        val k = d.key
        return HostProfile(d, prefs.getInt("$k.x", 0), prefs.getInt("$k.y", 0),
            prefs.getString("$k.note", "").orEmpty(), prefs.getLong("$k.rev", 0))
    }

    fun reset(id: String): Boolean = edit(id, 0, 0, "") != null

    private fun edit(id: String, dx: Int?, dy: Int?, note: String?): HostProfile? = synchronized(lock) {
        val current = profile()?.takeIf { it.id == id } ?: return null
        val p = current.copy(dx = dx ?: current.dx, dy = dy ?: current.dy,
            note = note ?: current.note, revision = current.revision + 1)
        val k = p.screen.key
        val writer = prefs.edit().putLong("$k.rev", p.revision)
        if (p.edited) writer.putInt("$k.x", p.dx).putInt("$k.y", p.dy).putString("$k.note", p.note)
        else writer.remove("$k.x").remove("$k.y").remove("$k.note")
        if (writer.commit()) p else null
    }

    fun update(args: JsonObject): ToolResult {
        fun invalid() = ToolResult.error("invalid_args",
            "Use app_guide(app=\"$HOST\") first. Use returned id and update with integer dx/dy in px or a short calibration note in text. delete resets this layout.")
        val deleting = args.str("action") == "delete"
        if (!deleting && args.str("action") != "update") return invalid()
        val keys = setOf("action", "app", "id")
        val changes = args.keys - keys
        if (args.str("app") != HOST || !args.keys.containsAll(keys) ||
            keys.any { (args[it] as? JsonPrimitive)?.isString != true } ||
            changes.any { it !in setOf("dx", "dy", "text") } || deleting != changes.isEmpty()) return invalid()
        val id = args.str("id") ?: return invalid()
        val limit = profile()?.screen?.maxOffset ?: return unavailable()
        fun offset(key: String) = (args[key] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull
            ?.takeIf { it in -limit..limit }
        val x = if ("dx" in changes) offset("dx") ?: return invalid() else null
        val y = if ("dy" in changes) offset("dy") ?: return invalid() else null
        val note = if ("text" in changes) {
            val value = (args["text"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim() ?: return invalid()
            if (value.length > 160 || value.any { it.isISOControl() } ||
                value.isNotEmpty() && ExperienceText.problem(value) != null) return invalid()
            value
        } else null
        val updated = if (deleting) edit(id, 0, 0, "") else edit(id, x, y, note)
        return updated?.let { ToolResult.text(it.describe()) }
            ?: ToolResult.error("profile_changed", "Re-read app_guide(app=\"$HOST\") before changing this display layout.")
    }

    companion object {
        const val HOST = "sugardot:host"
        const val PREFS = "sugardot_host_layout"
        private val lock = Any()
        fun unavailable() = ToolResult.error("display_unavailable", "Main display unavailable. Read the current screen again.")
    }
}

/** Read only window rectangles, scoped to the same live accessibility read and display. */
internal fun screenRegions(displayId: Int, windowId: Int?, w: Int, h: Int): String = runCatching {
    val service = DshAccessibilityService.instance ?: return ""
    val windows = if (Build.VERSION.SDK_INT >= 30) service.windowsOnAllDisplays.get(displayId).orEmpty()
        else if (displayId == Display.DEFAULT_DISPLAY) service.windows else return ""
    fun region(window: AccessibilityWindowInfo?, name: String): String {
        val r = Rect()
        window?.getBoundsInScreen(r) ?: return ""
        if (!r.intersect(0, 0, w, h)) return ""
        if (name == "window" && r.width() == w && r.height() == h) return ""
        return " · $name=[${r.left},${r.top},${r.right},${r.bottom})"
    }
    region(windows.firstOrNull { it.id == windowId && it.type == AccessibilityWindowInfo.TYPE_APPLICATION }, "window") +
        region(windows.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }, "keyboard")
}.getOrDefault("")
