package io.github.jackwener.dsh.core.skills

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.jackwener.dsh.core.capability.ActionOutcome
import io.github.jackwener.dsh.core.session.LoggedEvent
import io.github.jackwener.dsh.core.session.b
import io.github.jackwener.dsh.core.session.s
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.JsonNull
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton

data class SoftwareSkillLoad(val id: String, val reason: String, val epochMillis: Long)

internal data class SoftwareSkill(val id: String, val reason: String)

private const val DOWNLOAD = "browser-download"
private const val NETWORK = "browser-network"
private const val EXPORT = "file-export"
private const val HANDOFF = "user-handoff"
internal const val SUGARDIVE_SKILL = "sugardive"
internal val liveDiveSkills = setOf("dive-dialogue", "dive-guidance", "dive-control")
internal const val TROUBLESHOOTING_SKILL = "operation-troubleshooting"
private const val MULTI_APP = "multi-app-connectivity"
internal const val BROWSER = "browser-automation"
internal const val GIT_SKILL = "git-management"
internal const val GITHUB_SKILL = "github-releases"
private val githubCommand = Regex("""^\s*(?:gh(?:\s|$)|command\s+-v\s+gh(?:\s|$)|git(?:\s+-C\s+\S+)?\s+(?:clone|fetch|ls-remote|push|pull)\s+(?:[^\s]+\s+)*(?:https://github\.com/|git@github\.com:))""")
private val gitCommand = Regex("""^\s*(?:git(?:\s|$)|sugarapp\s+(?:git|snapshot)(?:\s|$)|sugarapp\s+init\s+[^;&|]+\s+--git(?:\s|$))""")
private val projectCommand = Regex("""^\s*sugarapp\s+(?:doctor|inspect|init|check|venv|pack|apk|verify)(?:\s|$)""")
private val skills = liveDiveSkills + setOf(SUGARDIVE_SKILL, GIT_SKILL, GITHUB_SKILL, DOWNLOAD, NETWORK, EXPORT, HANDOFF, "development", TROUBLESHOOTING_SKILL, MULTI_APP, BROWSER)
private val browserActions = setOf("browser_open", "browser_act", "browser_wait", "browser_read", "browser_images", "browser_choose", "browser_screenshot")
private val downloadActions = setOf("browser_download", "jian_download_status")
private fun isDownloadError(error: String?): Boolean = error == "invalid_attachment_url" ||
    error?.startsWith("download_") == true || error?.startsWith("jian_download_") == true
private val exportActions = setOf("file_export_to_agent", "file_move_to_agent")
private val handoffErrors = setOf("permission_missing", "waiting_for_user", "user_declined", "device_locked_timeout",
    "browser_manual_control", "app_in_use", "agent_display_off", "user_took_over", "not_authorized",
    "shizuku_unavailable", "shizuku_required", "webview_update_required", "manual_browser_required", "manual_signin_required", "manual_payment_required")
private val exportErrors = setOf("agent_folder_not_authorized", "agent_export_wrong_folder", "agent_export_changed")
private val networkErrors = setOf("browser_load_failed", "browser_wait_timeout", "browser_navigation_timeout", "timeout")
private val troubleshootingErrors = setOf("invalid_args", "loop_guard", "result_unknown", "failed", "timeout")
private val linuxErrors = setOf("linux_not_installed", "linux_busy", "linux_failed", "linux_exit", "timeout")
private const val NO_EFFECT = "no_effect"

internal fun softwareSkillFor(tool: String, error: String?, outcome: ActionOutcome? = null,
                              command: String? = null, launchPreview: Boolean = false): SoftwareSkill? = when {
    tool in setOf("github_release", "github_account", "github_work", "service_cli", "github_release_upload") &&
        error !in handoffErrors && error != "cancelled" -> SoftwareSkill(GITHUB_SKILL, error ?: "first:$tool")
    tool == "linux_exec" && (error == null || error == "linux_exit") && githubCommand.containsMatchIn(command.orEmpty()) ->
        SoftwareSkill(GITHUB_SKILL, "first:gh")
    tool == "linux_exec" && (error == null || error == "linux_exit") && gitCommand.containsMatchIn(command.orEmpty()) ->
        SoftwareSkill(GIT_SKILL, "first:git")
    tool == "linux_exec" && error == null && projectCommand.containsMatchIn(command.orEmpty()) ->
        SoftwareSkill("development", "first:sugarapp")
    tool in browserActions && error in setOf("visual_unavailable", "expired", "denied") -> SoftwareSkill(BROWSER, error.orEmpty())
    tool == "linux_exec" && error in linuxErrors -> SoftwareSkill("development", checkNotNull(error))
    tool == "multi_app_check" || error == "multi_app_disabled" ||
        (tool.startsWith("browser_") && error?.startsWith("jian_browser_") == true) ||
        (tool.startsWith("jian_browser_") && error?.startsWith("jian_browser_") == true) ->
        SoftwareSkill(MULTI_APP, error ?: "first:$tool")
    (tool.startsWith("browser_") && error in setOf("stale_snapshot", "stale_element", "stale_page", "browser_control_changed")) ||
        (tool.startsWith("file_") && error in setOf("path_unavailable", "wrong_file_type", "directory_unreadable", "file_unreadable")) ->
        SoftwareSkill("development", error.orEmpty())
    ((tool in browserActions || tool in downloadActions) && isDownloadError(error)) ||
        (tool in downloadActions && (error == null || error == "result_unknown" || error == "timeout")) ->
        SoftwareSkill(DOWNLOAD, error ?: "first:$tool")
    tool in browserActions && error in networkErrors ->
        SoftwareSkill(NETWORK, checkNotNull(error))
    tool in exportActions && (error == null || error in exportErrors) -> SoftwareSkill(EXPORT, error ?: "first:$tool")
    (tool == "hand_to_user" && error == null) || error in handoffErrors ->
        SoftwareSkill(HANDOFF, error ?: "user_handoff")
    error in troubleshootingErrors || (error == null && outcome == ActionOutcome.NoEffect) ->
        SoftwareSkill(TROUBLESHOOTING_SKILL, error ?: NO_EFFECT)
    // Teach on observation, never on a plain launch, a mutation or a handoff.
    error == null && (tool == "app_guide" || tool == "screen_find" ||
        (tool == "screen_read" && outcome == ActionOutcome.ReadChanged) ||
        (tool == "app_launch" && launchPreview)) -> SoftwareSkill(SUGARDIVE_SKILL, "first:$tool")
    tool in browserActions && error == null -> SoftwareSkill(BROWSER, "first:$tool")
    else -> null
}

internal fun softwareSkillInterval(events: List<LoggedEvent>): String = events.lastOrNull {
    it.type == "compaction/end" && it.data.b("success") != false &&
        (it.data["error"] == null || it.data["error"] == JsonNull) &&
        !it.data.s("compactionId").isNullOrBlank()
}?.data?.s("compactionId").orEmpty()

internal fun softwareSkillStamp(id: String, label: String, text: String): String {
    val digest = MessageDigest.getInstance("SHA-256").digest("$label\u0000$text".toByteArray(Charsets.UTF_8))
    return "skill:$id:${digest.joinToString("") { "%02x".format(it) }}"
}

@Singleton
class SoftwareSkillBook @Inject constructor(@ApplicationContext context: Context) {
    private val guidanceText by lazy { io.github.jackwener.dsh.core.readPromptDefaults(context, "software-skills.json") }
    // Assets do not change during this process. Keep the hot screen-read path free of hashing.
    private val stamps = mutableMapOf<String, String>()
    private val prefs = context.getSharedPreferences("software_skill_book", Context.MODE_PRIVATE)
    private val _enabled = MutableStateFlow(prefs.getBoolean("enabled", true))
    val enabled = _enabled.asStateFlow()
    private val _disabled = MutableStateFlow(prefs.getStringSet("disabled", emptySet()).orEmpty().intersect(skills))
    private val _recent = MutableStateFlow(prefs.all.mapNotNull { (key, value) ->
        val id = key.substringAfterLast(':')
        if (!key.startsWith("reason:") || id !in skills || value !is String) return@mapNotNull null
        val time = value.substringBefore(':').toLongOrNull() ?: return@mapNotNull null
        SoftwareSkillLoad(id, value.substringAfter(':', ""), time)
    }.sortedByDescending(SoftwareSkillLoad::epochMillis).take(12))
    val disabled = _disabled.asStateFlow()
    val recent = _recent.asStateFlow()

    fun setGuidanceEnabled(enabled: Boolean) {
        prefs.edit().putBoolean("enabled", enabled).apply()
        _enabled.value = enabled
    }

    @Synchronized
    fun setEnabled(id: String, enabled: Boolean) {
        if (id !in skills) return
        val next = if (enabled) _disabled.value - id else _disabled.value + id
        prefs.edit().putStringSet("disabled", next).apply()
        _disabled.value = next
    }

    @Synchronized
    internal fun forget(sessionId: String) { prefs.edit().remove("loaded:$sessionId").apply() }

    internal fun diveSkills() = if (enabled.value) liveDiveSkills - disabled.value else emptySet()

    // Live instructions are scoped to the active model context, never stamped into conversation history.
    @Synchronized
    internal fun recordDive(sessionId: String, id: String) {
        if (id !in diveSkills()) return
        val load = SoftwareSkillLoad(id, "dive", System.currentTimeMillis())
        prefs.edit().putString("reason:$sessionId:$id", "${load.epochMillis}:dive").apply()
        _recent.value = (listOf(load) + _recent.value.filterNot { it.id == id }).take(12)
    }

    @Synchronized
    internal fun guidance(sessionId: String, interval: String, skill: SoftwareSkill,
                          offerGuide: Boolean = false, offerLearning: Boolean = false): String? {
        if (!enabled.value || sessionId.isBlank() || skill.id in _disabled.value) return null
        val key = "loaded:$sessionId"
        val marker = "interval:$interval"
        val previous = prefs.getStringSet(key, emptySet()).orEmpty()
        val loaded = if (marker in previous) previous else setOf(marker)
        val label = guidanceText.getString("label")
        // A command lookup can precede the first screen read. Send only the newly relevant parts.
        val topics = when {
            skill.id == SUGARDIVE_SKILL -> buildList {
                if (skill.reason != "first:app_guide") add(SUGARDIVE_SKILL)
                if (offerGuide || skill.reason == "first:app_guide") add("sugardive-lookup")
                if (offerLearning) add("sugardive-learn")
            }
            skill.id == "development" && skill.reason == "first:sugarapp" -> listOf("project-workflow")
            else -> listOf(skill.id)
        }
        val fresh = topics.filter { topic ->
            stamps.getOrPut(topic) { softwareSkillStamp(topic, label, guidanceText.getString(topic)) } !in loaded
        }
        if (fresh.isEmpty()) return null
        val text = fresh.joinToString("\n") { guidanceText.getString(it) }
        val next = loaded.filterNot { key -> fresh.any { key == it || key.startsWith("skill:$it:") } }
            .toSet() + fresh.map { stamps.getValue(it) }
        val load = SoftwareSkillLoad(skill.id, skill.reason, System.currentTimeMillis())
        if (!prefs.edit().putStringSet(key, next)
                .putString("reason:$sessionId:${skill.id}", "${load.epochMillis}:${load.reason}").commit()) return null
        _recent.value = (listOf(load) + _recent.value).take(12)
        return "$label $text"
    }
}
