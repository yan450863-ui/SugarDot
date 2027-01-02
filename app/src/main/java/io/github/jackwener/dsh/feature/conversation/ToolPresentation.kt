package io.github.jackwener.dsh.feature.conversation

import android.content.Context
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.session.Block
import io.github.jackwener.dsh.core.session.ToolState
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * Step-group activities (dsh ChatGroupSeat titles) plus phone activities. [counted] titles take
 * the number of calls ("已点击 3 次").
 */
enum class Activity(@StringRes val live: Int, @StringRes val done: Int, val counted: Boolean = false) {
    Read(R.string.act_read_live, R.string.act_read_done),
    Image(R.string.tool_view_image, R.string.tool_view_image),
    Search(R.string.act_search_live, R.string.act_search_done),
    Edit(R.string.act_edit_live, R.string.act_edit_done),
    Write(R.string.act_write_live, R.string.act_write_done),
    Command(R.string.act_cmd_live, R.string.act_cmd_done),
    WebSearch(R.string.act_websearch_live, R.string.act_websearch_done),
    WebFetch(R.string.act_webfetch_live, R.string.act_webfetch_done),
    Subagent(R.string.act_subagent_live, R.string.act_subagent_done),
    Question(R.string.act_question_live, R.string.act_question_done),
    ScreenRead(R.string.act_screen_live, R.string.act_screen_done),
    Tap(R.string.act_tap_live, R.string.act_tap_done, counted = true),
    Swipe(R.string.act_swipe_live, R.string.act_swipe_done, counted = true),
    Type(R.string.act_type_live, R.string.act_type_done),
    Key(R.string.act_key_live, R.string.act_key_done, counted = true),
    Apps(R.string.act_apps_live, R.string.act_apps_done),
    System(R.string.act_system_live, R.string.act_system_done),
    Notifications(R.string.act_notif_live, R.string.act_notif_done),
    Messages(R.string.act_msg_live, R.string.act_msg_done),
    Browser(R.string.act_browser_live, R.string.act_browser_done),
    Files(R.string.act_files_live, R.string.act_files_done),
    Clipboard(R.string.act_clip_live, R.string.act_clip_done),
    Media(R.string.act_media_live, R.string.act_media_done),
    Rules(R.string.act_rules_live, R.string.act_rules_done),
    Other(R.string.act_other_live, R.string.act_other_done),
}

/** How one tool renders: icon, row title, group activity, and the one-line summary from its arguments. */
data class ToolInfo(@DrawableRes val icon: Int, @StringRes val title: Int, val activity: Activity, val body: BodyKind = BodyKind.InOut)

/** Which expanded-body renderer a tool uses. */
enum class BodyKind { InOut, Terminal, Read, Search, Web, Screen, Gesture, Text, Question }

internal val Block.Tool.isImageView get() = name == "read_image" || name == "view_image"

internal data class IntegrationCall(val server: String, val method: String)

internal fun Block.Tool.integrationCall(): IntegrationCall? {
    val (title, separator) = when {
        name == "desktop_tool" -> ((args?.get("title") as? JsonPrimitive)?.contentOrNull ?: return null) to " · "
        name.startsWith("mcp__") -> name.removePrefix("mcp__") to "__"
        else -> return null
    }
    val server = title.substringBefore(separator)
    val method = title.substringAfter(separator, "")
    return if (server.isBlank() || method.isBlank()) null else IntegrationCall(server, method)
}

internal fun String.integrationLabel() = split('_', '-', ' ').filter { it.isNotBlank() }
    .joinToString(" ") { it.replaceFirstChar { letter -> letter.titlecase() } }

internal fun Block.Tool.filePaths(): List<String> {
    val path = listOf("path", "file_path").firstNotNullOfOrNull {
        (args?.get(it) as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotBlank)
    } ?: return emptyList()
    return path.lines().filter { it.isNotBlank() }.map { it.replace('\\', '/').removePrefix("./") }
}

internal fun fileActivity(name: String): Activity? = when (name) {
    "read", "file_read" -> Activity.Read
    "edit", "str_replace_editor", "write", "file_write" -> Activity.Edit
    else -> null
}

object ToolPresentation {
    private fun completedTitle(context: Context, tools: List<Block.Tool>): String {
        val groups = tools.groupBy { tool ->
            if (tool.integrationCall() != null) Activity.Command
            else fileActivity(tool.name) ?: info(tool.name).activity
        }
        return groups.entries.joinToString(" · ") { (activity, calls) ->
            val first = calls.first()
            when {
                activity == Activity.Command -> {
                    val servers = calls.mapNotNull { it.integrationCall()?.server }.distinct()
                    if (servers.isEmpty()) context.getString(R.string.commands_ran, calls.size)
                    else context.getString(R.string.process_integration_used,
                        servers.joinToString(", ") { it.integrationLabel() }, calls.size)
                }
                activity == Activity.WebSearch -> context.getString(R.string.web_searches_run, calls.size)
                activity == Activity.Search -> context.getString(R.string.searches_run, calls.size)
                first.isImageView -> context.getString(R.string.images_viewed, calls.size)
                groups.size > 1 && fileActivity(first.name) != null -> {
                    val count = calls.flatMap { it.filePaths().ifEmpty { listOf(it.key) } }.distinct().size
                    context.getString(if (activity == Activity.Read) R.string.process_read_files else R.string.process_edited_files, count)
                }
                else -> fileTitle(context, calls) ?: (context.getString(info(first.name).title) + " × " + calls.size)
            }
        }
    }

    internal fun fileTitle(context: Context, tools: List<Block.Tool>): String? {
        val activity = fileActivity(tools.first().name) ?: return null
        val read = activity == Activity.Read
        val paths = tools.flatMap { it.filePaths().ifEmpty { return context.getString(activity.done) } }.distinct()
        return if (paths.size == 1) context.getString(
            if (read) R.string.process_read_file else R.string.process_edited_file, paths.single().substringAfterLast('/'))
        else context.getString(if (read) R.string.process_read_files else R.string.process_edited_files, paths.size)
    }

    fun info(name: String): ToolInfo = when (name) {
        "git_status_update" -> ToolInfo(R.drawable.dsw_branch_outline, R.string.git_panel_update, Activity.Other, BodyKind.Text)
        "linux_output" -> ToolInfo(R.drawable.dsw_api_outline, R.string.tool_linux_output, Activity.Other)
        "read_image", "view_image" -> ToolInfo(R.drawable.sugar_gallery, R.string.tool_view_image, Activity.Image, BodyKind.Read)
        "read", "file_read" -> ToolInfo(R.drawable.dsw_browse_outline, R.string.tool_read, Activity.Read, BodyKind.Read)
        "file_stat" -> ToolInfo(R.drawable.dsw_browse_outline, R.string.tool_file_stat, Activity.Read, BodyKind.Text)
        "theme_font_install" -> ToolInfo(R.drawable.dsw_browse_outline, R.string.skin_font_install, Activity.Files, BodyKind.Text)
        "file_list" -> ToolInfo(R.drawable.dsw_folder_open_outline, R.string.tool_file_list, Activity.Read, BodyKind.Text)
        "grep" -> ToolInfo(R.drawable.dsw_search_outline, R.string.tool_grep, Activity.Search, BodyKind.Search)
        "glob", "file_search" -> ToolInfo(R.drawable.dsw_search_outline, R.string.tool_glob, Activity.Search, BodyKind.Search)
        "edit", "str_replace_editor" -> ToolInfo(R.drawable.dsw_edit_outline, R.string.tool_edit, Activity.Edit, BodyKind.InOut)
        "write", "file_write" -> ToolInfo(R.drawable.dsw_edit_outline, R.string.tool_write, Activity.Write, BodyKind.InOut)
        "file_mkdir", "file_move", "file_delete", "archive_create", "archive_extract" ->
            ToolInfo(if (name == "file_delete") R.drawable.dsw_trash_outline else R.drawable.dsw_folder_close, titleOf(name), Activity.Files, BodyKind.Text)
        "bash", "pwsh", "shell", "shell_exec", "linux_shell", "linux_exec" -> ToolInfo(R.drawable.dsw_api_outline, R.string.tool_bash, Activity.Command, BodyKind.Terminal)
        "adb_shell" -> ToolInfo(R.drawable.dsw_api_outline, R.string.tool_adb_shell, Activity.Command, BodyKind.Terminal)
        "termux_run" -> ToolInfo(R.drawable.dsw_api_outline, R.string.tool_termux_run, Activity.Command, BodyKind.Terminal)
        "web_search" -> ToolInfo(R.drawable.dsw_globe_outline, R.string.tool_web_search, Activity.WebSearch, BodyKind.Web)
        "web_fetch" -> ToolInfo(R.drawable.dsw_browse_outline, R.string.tool_web_fetch, Activity.WebFetch, BodyKind.Web)
        "ask_user_question" -> ToolInfo(R.drawable.dsw_question_outline, R.string.tool_ask, Activity.Question, BodyKind.Question)
        "screen_find" -> ToolInfo(R.drawable.dsw_inspect_outline, R.string.tool_screen_find, Activity.ScreenRead, BodyKind.Text)
        "screen_read" -> ToolInfo(R.drawable.dsw_inspect_outline, R.string.tool_screen_read, Activity.ScreenRead, BodyKind.Text)
        "screen_mark" -> ToolInfo(R.drawable.dsw_inspect_outline, R.string.dive_mark, Activity.ScreenRead, BodyKind.Text)
        "screen_capture" -> ToolInfo(R.drawable.dsw_fullscreen_outline, R.string.tool_screen_capture, Activity.ScreenRead, BodyKind.Screen)
        "screen_tap" -> ToolInfo(R.drawable.dsw_right_up_outline, R.string.tool_screen_tap, Activity.Tap, BodyKind.Gesture)
        "screen_swipe", "screen_scroll" -> ToolInfo(R.drawable.dsw_chevrons_up_down_outline, if (name == "screen_swipe") R.string.tool_screen_swipe else R.string.tool_screen_scroll, Activity.Swipe, BodyKind.Gesture)
        "screen_set_wheel" -> ToolInfo(R.drawable.dsw_chevrons_up_down_outline, R.string.tool_screen_set_wheel, Activity.Swipe, BodyKind.Gesture)
        "screen_type" -> ToolInfo(R.drawable.dsw_edit_outline, R.string.tool_screen_type, Activity.Type, BodyKind.Gesture)
        "screen_key" -> ToolInfo(R.drawable.dsw_chevron_left_outline, R.string.tool_screen_key, Activity.Key, BodyKind.Gesture)
        "app_list", "app_info", "app_guide", "app_note" -> ToolInfo(R.drawable.dsw_apps_add_outline, titleOf(name), Activity.Apps, BodyKind.Text)
        "app_launch", "app_open_link", "app_send_intent", "share_to_app" -> ToolInfo(R.drawable.dsw_right_up_outline, titleOf(name), Activity.Apps, BodyKind.Gesture)
        "device_status" -> ToolInfo(R.drawable.dsw_gauge_outline, R.string.tool_device_status, Activity.System, BodyKind.Text)
        "sound_mode", "volume_set", "dnd_set", "brightness_set", "flashlight", "alarm_set", "alarm_show", "wifi_toggle", "bluetooth_toggle", "mobile_data_toggle", "setting_put" ->
            ToolInfo(if (name == "alarm_set" || name == "alarm_show") R.drawable.dsw_alarm_clock_outline else R.drawable.dsw_sliders_two_outline, titleOf(name), Activity.System, BodyKind.Gesture)
        "notification_list", "notification_dismiss" -> ToolInfo(R.drawable.dsw_queue_outline, titleOf(name), Activity.Notifications, BodyKind.Text)
        "contacts_search", "sms_read", "call_log_read", "calendar_read", "calendar_add", "calendar_new_event", "sms_send" ->
            ToolInfo(if (name == "sms_send") R.drawable.dsw_paper_plane_outline else R.drawable.dsw_user_outline, titleOf(name), Activity.Messages, BodyKind.Text)
        "browser_open", "browser_read", "browser_act", "browser_wait", "browser_release", "browser_click", "browser_type", "browser_scroll", "browser_back" ->
            ToolInfo(R.drawable.dsw_globe_outline, titleOf(name), Activity.Browser, if (name == "browser_read" || name == "browser_open") BodyKind.Text else BodyKind.Gesture)
        "jian_browser_open" -> ToolInfo(R.drawable.dsw_globe_outline, R.string.tool_jian_browser_open, Activity.Browser, BodyKind.Text)
        "jian_browser_snapshot" -> ToolInfo(R.drawable.dsw_globe_outline, R.string.tool_browser_read, Activity.Browser, BodyKind.Text)
        "browser_download" -> ToolInfo(R.drawable.dsw_download_outline, R.string.tool_browser_download, Activity.Browser, BodyKind.Text)
        "jian_download_status" -> ToolInfo(R.drawable.dsw_download_outline, R.string.tool_jian_download_status, Activity.Browser, BodyKind.Text)
        "browser_choose" -> ToolInfo(R.drawable.dsw_fullscreen_outline, R.string.tool_browser_screenshot, Activity.Browser, BodyKind.Text)
        "browser_images" -> ToolInfo(R.drawable.dsw_globe_outline, R.string.tool_browser_read, Activity.Browser, BodyKind.Text)
        "browser_screenshot" -> ToolInfo(R.drawable.dsw_fullscreen_outline, R.string.tool_browser_screenshot, Activity.Browser, BodyKind.Screen)
        "clipboard_get", "clipboard_set" -> ToolInfo(R.drawable.dsw_copy_outline, titleOf(name), Activity.Clipboard, BodyKind.Text)
        "media_control" -> ToolInfo(R.drawable.dsw_play_outline, R.string.tool_media, Activity.Media, BodyKind.Gesture)
        "rule_create", "rule_list", "rule_update", "rule_delete" -> ToolInfo(R.drawable.dsw_clock_outline, titleOf(name), Activity.Rules, BodyKind.InOut)
        "hand_to_user" -> ToolInfo(R.drawable.dsw_user_outline, R.string.tool_hand_to_user, Activity.Other, BodyKind.Text)
        "schedule_create", "schedule_update", "schedule_delete", "schedule_list" -> ToolInfo(R.drawable.dsw_clock_outline, R.string.tool_schedule, Activity.Rules, BodyKind.InOut)
        "skill" -> ToolInfo(R.drawable.dsw_skill_outline, R.string.tool_skill, Activity.Other, BodyKind.InOut)
        // Activates tool definitions on demand (issue #36).
        "load_tools" -> ToolInfo(R.drawable.dsw_apps_add_outline, R.string.tool_load_tools, Activity.Other, BodyKind.InOut)
        else -> when {
            name.startsWith("mcp__") -> ToolInfo(R.drawable.dsw_cordis_plugin_outline, R.string.tool_generic, Activity.Other)
            "agent" in name || name == "send_message" || name.startsWith("team_task_") ->
                ToolInfo(R.drawable.dsw_users_outline, R.string.tool_subagent, Activity.Subagent, BodyKind.InOut)
            else -> ToolInfo(R.drawable.dsw_sparkle, R.string.tool_generic, Activity.Other, BodyKind.InOut)
        }
    }

    @StringRes private fun titleOf(name: String): Int = when (name) {
        "file_mkdir" -> R.string.tool_file_mkdir
        "file_move" -> R.string.tool_file_move
        "file_delete" -> R.string.tool_file_delete
        "archive_create" -> R.string.tool_archive_create
        "archive_extract" -> R.string.tool_archive_extract
        "app_list" -> R.string.tool_app_list
        "app_info" -> R.string.tool_app_info
        "app_guide" -> R.string.tool_app_guide
        "app_note" -> R.string.tool_app_note
        "app_launch" -> R.string.tool_app_launch
        "app_open_link" -> R.string.tool_app_open_link
        "app_send_intent" -> R.string.tool_app_send_intent
        "share_to_app" -> R.string.tool_share
        "sound_mode" -> R.string.tool_sound_mode
        "volume_set" -> R.string.tool_volume
        "dnd_set" -> R.string.tool_dnd
        "brightness_set" -> R.string.tool_brightness
        "flashlight" -> R.string.tool_flashlight
        "alarm_set" -> R.string.tool_alarm
        "alarm_show" -> R.string.tool_alarm_show
        "wifi_toggle" -> R.string.tool_wifi
        "bluetooth_toggle" -> R.string.tool_bluetooth
        "mobile_data_toggle" -> R.string.tool_mobile_data
        "setting_put" -> R.string.tool_setting_put
        "notification_list" -> R.string.tool_notif_list
        "notification_dismiss" -> R.string.tool_notif_dismiss
        "contacts_search" -> R.string.tool_contacts
        "sms_read" -> R.string.tool_sms_read
        "call_log_read" -> R.string.tool_call_log
        "calendar_read" -> R.string.tool_calendar_read
        "calendar_add" -> R.string.tool_calendar_add
        "calendar_new_event" -> R.string.tool_calendar_new_event
        "sms_send" -> R.string.tool_sms_send
        "browser_open" -> R.string.tool_browser_open
        "browser_read" -> R.string.tool_browser_read
        "browser_act" -> R.string.tool_browser_act
        "browser_wait" -> R.string.tool_browser_wait
        "browser_release" -> R.string.tool_browser_release
        "browser_click" -> R.string.tool_browser_click
        "browser_type" -> R.string.tool_browser_type
        "browser_scroll" -> R.string.tool_browser_scroll
        "browser_back" -> R.string.tool_browser_back
        "clipboard_get" -> R.string.tool_clip_get
        "clipboard_set" -> R.string.tool_clip_set
        "rule_create" -> R.string.tool_rule_create
        "rule_list" -> R.string.tool_rule_list
        "rule_update" -> R.string.tool_rule_update
        "rule_delete" -> R.string.tool_rule_delete
        else -> R.string.tool_generic
    }

    private fun JsonObject.str(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }

    /** Keep long commands intact in the scrolling status line, leaving the history summary compact. */
    fun runningSummary(context: Context, t: Block.Tool): String? {
        val command = if (t.name in setOf("bash", "pwsh", "shell", "shell_exec", "linux_shell", "linux_exec", "adb_shell", "termux_run")) t.args?.str("command") else null
        if (command == null) return summary(context, t)?.lineSequence()?.firstOrNull()?.trim()?.takeIf { it.isNotEmpty() }
        val singleLine = command.trim().replace(Regex("\\R"), " ↵ ")
        return if (singleLine.length > 4096) singleLine.take(4096) + "…" else singleLine
    }

    /** One-line row summary built from the call arguments (path, command, query, target...). */
    fun summary(context: Context, t: Block.Tool): String? {
        if (t.name == "linux_output") return null
        val a = t.args ?: return t.arguments.take(80).ifBlank { null }
        return when (t.name) {
            "git_status_update" -> a.str("repo")
            "bash", "pwsh", "shell", "shell_exec", "linux_shell", "linux_exec", "adb_shell", "termux_run" -> a.str("command")?.lineSequence()?.firstOrNull()
            "read", "write", "edit", "str_replace_editor", "read_image", "view_image", "file_read", "file_write" ->
                a.str("path") ?: a.str("file_path") ?: a.str("image_path") ?: a.str("paths")
            "grep", "glob" -> a.str("pattern") ?: a.str("query")
            "web_search" -> a.str("query")
            "web_fetch" -> a.str("url")
            "load_tools" -> (a["names"] as? kotlinx.serialization.json.JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }?.joinToString(", ")
            "screen_find" -> a.str("query")
            "screen_tap" -> a.str("text")?.let { "“$it”" } ?: a.str("node")?.let { "#$it" }
                ?: if (a.str("x") != null) "(${a.str("x")}, ${a.str("y")})" else null
            "screen_swipe" -> "(${a.str("x1")}, ${a.str("y1")}) → (${a.str("x2")}, ${a.str("y2")})"
            "screen_scroll", "browser_scroll" -> a.str("direction")
            "screen_type", "browser_type" -> a.str("text")?.let { "“${it.take(60)}”" }
            "screen_key" -> a.str("key")
            "screen_set_wheel" -> a.str("value")?.let { "→ “$it”" }
            "calendar_new_event" -> a.str("title")
            "app_launch", "app_info", "share_to_app" -> a.str("package")
            "app_open_link" -> a.str("uri")
            "hand_to_user" -> a.str("reason")
            "app_guide" -> listOfNotNull(a.str("app"), a.str("query") ?: a.str("id")).joinToString(" · ")
            "app_note" -> a.str("text")?.let { "“${it.take(60)}”" } ?: a.str("id") ?: a.str("app")
            "app_send_intent" -> a.str("action")
            "browser_open", "jian_browser_open" -> a.str("url")
            "browser_download" -> a.str("url")?.substringAfterLast('/')
            "jian_browser_snapshot", "jian_download_status" -> null
            "browser_click" -> a.str("id")?.let { "[$it]" }
            "browser_act" -> listOfNotNull(a.str("action"), a.str("elementId")?.let { "[$it]" }).joinToString(" · ")
            "sms_send" -> a.str("to")
            "volume_set", "brightness_set" -> a.str("percent")?.let { "$it%" } ?: a.str("stream")
            "wifi_toggle", "bluetooth_toggle", "mobile_data_toggle", "flashlight", "dnd_set" ->
                a.str("on")?.let { if (it == "true") context.getString(R.string.on) else context.getString(R.string.off) } ?: a.str("mode")
            "alarm_set" -> a.str("hour")?.let { h -> "%02d:%02d".format(h.toIntOrNull() ?: 0, a.str("minute")?.toIntOrNull() ?: 0) }
            "sound_mode" -> a.str("mode")
            "media_control" -> a.str("action")
            "contacts_search", "app_list", "file_search" -> a.str("query")
            "file_list", "file_stat", "file_mkdir", "file_delete" -> a.str("path") ?: a.str("paths")
            "file_move" -> listOfNotNull(a.str("path") ?: a["paths"]?.toString(), a.str("dest")).joinToString(" → ")
            "rule_create", "rule_update" -> (a["rule"] as? JsonObject)?.str("name") ?: a.str("id")
            "setting_put" -> listOfNotNull(a.str("namespace"), a.str("key")).joinToString(".")
            "clipboard_set" -> a.str("text")?.take(60)
            else -> a.entries.firstOrNull { it.value is JsonPrimitive }?.let { (it.value as JsonPrimitive).contentOrNull }?.take(80)
        }
    }

    internal data class GroupLabel(
        @StringRes val title: Int,
        val count: Int? = null,
        @StringRes val status: Int? = null,
    )

    private data class GroupKey(
        val activity: Activity,
        val state: ToolState,
        @StringRes val failedTitle: Int? = null,
    )

    @StringRes
    internal fun issueLabel(state: ToolState): Int? = when (state) {
        ToolState.Rejected -> R.string.tool_rejected
        ToolState.Error -> R.string.kind_error
        ToolState.Stopped -> R.string.tool_stopped
        else -> null
    }

    // Group by both action and outcome. Never count a rejected/failed/stopped call as completed.
    // Surface non-success outcomes first so the two-label limit cannot hide a rejected write.
    internal fun groupLabels(tools: List<Block.Tool>): List<GroupLabel> {
        val groups = LinkedHashMap<GroupKey, Int>()
        tools.forEach { tool ->
            val info = info(tool.name)
            val failedTitle = info.title.takeIf { issueLabel(tool.state) != null }
            groups.merge(GroupKey(info.activity, tool.state, failedTitle), 1, Int::plus)
        }
        return groups.entries.sortedWith(
            compareByDescending<Map.Entry<GroupKey, Int>> { issueLabel(it.key.state) != null }
                .thenByDescending { it.value },
        ).map { (key, count) ->
            when (key.state) {
                ToolState.Running -> GroupLabel(key.activity.live)
                ToolState.Done -> GroupLabel(key.activity.done, count.takeIf { key.activity.counted })
                else -> GroupLabel(checkNotNull(key.failedTitle), status = issueLabel(key.state))
            }
        }
    }

    fun groupTitle(context: Context, tools: List<Block.Tool>): String {
        if (tools.isNotEmpty() && tools.all { it.state == ToolState.Done }) return completedTitle(context, tools)
        val labels = groupLabels(tools)
        fun label(item: GroupLabel): String = when {
            item.status != null -> context.getString(item.title) + " · " + context.getString(item.status)
            item.count != null -> context.getString(item.title, item.count)
            else -> context.getString(item.title)
        }
        val first = labels.firstOrNull()?.let(::label) ?: return context.getString(R.string.reply_process_label)
        val title = if (labels.size >= 2) context.getString(R.string.act_join, first, label(labels[1])) else first
        return if (labels.size > 2) context.getString(R.string.act_etc, title) else title
    }
}
