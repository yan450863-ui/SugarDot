package io.github.jackwener.dsh.feature.conversation

import androidx.annotation.StringRes
import io.github.jackwener.dsh.R
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull

internal data class ApprovalSummary(
    @StringRes val action: Int,
    val paths: List<Pair<String, String?>>,
)

internal val shellApprovalTools = setOf("bash", "shell", "pwsh", "adb_shell", "termux_run")

// Some first-call receipts only include the tool's technical reason. This is solely a display
// fallback. Never substitute it for explicit arguments or use it for permission decisions.
internal fun approvalDisplayArgs(tool: String, arguments: String?, reason: String?): JsonObject? {
    val raw = arguments?.trim()?.takeUnless { it.isEmpty() || it == "{}" }
    if (raw != null) return io.github.jackwener.dsh.core.session.parseArgs(raw)
    deviceApprovalPayload(tool, reason)?.let { return io.github.jackwener.dsh.core.session.parseArgs(it) }
    if (tool !in setOf("write", "file_write", "edit", "str_replace_editor", "extension_manage")) return null
    val message = reason?.trim()?.takeIf { it.startsWith("$tool:") } ?: return null
    return io.github.jackwener.dsh.core.session.parseArgs(message.removePrefix("$tool:").trim())
}

internal fun extensionApprovalAction(args: JsonObject?): Int? = when (args?.approvalString("action")) {
    "install" -> if (args.approvalString("kind") == "magpie") R.string.mp_install_enable else R.string.ext_install
    "update" -> if (args.approvalString("kind") == "magpie") R.string.mp_update_enable else R.string.upd_update
    "enable" -> R.string.ext_enable
    "disable" -> R.string.ext_disable
    "remove" -> R.string.ext_uninstall
    else -> null
}

internal fun extensionApprovalTarget(args: JsonObject): String = listOfNotNull(
    args.approvalString("name"), args.approvalString("version")
).joinToString(" · ")

internal fun approvalFileSummary(tool: String, args: JsonObject?): ApprovalSummary? {
    args ?: return null
    fun paths(key: String): List<String> = (args[key] as? JsonArray)?.map {
        (it as? JsonPrimitive)?.takeIf(JsonPrimitive::isString)?.contentOrNull?.takeIf(String::isNotBlank)
            ?: return emptyList()
    }.orEmpty()
    return when (tool) {
        "file_move" -> {
            val items = args["items"] as? JsonArray ?: return null
            val pairs = items.map { item ->
                val entry = item as? JsonObject ?: return null
                (entry.approvalString("from") ?: return null) to (entry.approvalString("to") ?: return null)
            }.takeIf { it.isNotEmpty() } ?: return null
            val copy = (args["copy"] as? JsonPrimitive)?.booleanOrNull == true
            ApprovalSummary(if (copy) R.string.approval_copy_files else R.string.tool_file_move, pairs)
        }
        "file_delete", "file_mkdir" -> paths("paths").takeIf { it.isNotEmpty() }
            ?.let { ApprovalSummary(ToolPresentation.info(tool).title, it.map { path -> path to null }) }
        "file_write", "write", "edit", "str_replace_editor" -> (args.approvalString("path") ?: args.approvalString("file_path"))
            ?.let { ApprovalSummary(ToolPresentation.info(tool).title, listOf(it to null)) }
        "archive_create" -> {
            val output = args.approvalString("output") ?: return null
            val sources = paths("paths").takeIf { it.isNotEmpty() } ?: return null
            ApprovalSummary(R.string.tool_archive_create, sources.map { it to output })
        }
        "archive_extract" -> args.approvalString("archive")?.let {
            ApprovalSummary(R.string.tool_archive_extract, listOf(it to args.approvalString("dest")))
        }
        "bash", "shell", "adb_shell", "termux_run" -> simpleFileCommand(args.approvalString("command") ?: return null)
        else -> null
    }
}

internal fun JsonObject.approvalString(key: String): String? = (get(key) as? JsonPrimitive)
    ?.takeIf(JsonPrimitive::isString)?.contentOrNull?.takeIf(String::isNotBlank)

// A display hint for simple literal commands only; flags and shell syntax stay in the original details.
private val literalWord = Regex("[\\p{L}\\p{N}._/@%+=,:-]+|'[^'\\r\\n]+'|\"[^\"\\\\\\x24`!\\r\\n]+\"")
private val wordGap = Regex("[ \t]+")

private fun simpleFileCommand(command: String): ApprovalSummary? {
    if (command.length > 4096 || command.any { it == '\r' || it == '\n' }) return null
    val line = command.trim(' ', '\t')
    val matches = literalWord.findAll(line).toList()
    if (matches.size < 3 || matches.first().range.first != 0 || matches.last().range.last != line.lastIndex ||
        matches.zipWithNext().any { (a, b) -> !wordGap.matches(line.substring(a.range.last + 1, b.range.first)) }) return null
    val action = when (matches.first().value) {
        "mv" -> R.string.tool_file_move
        "cp" -> R.string.approval_copy_files
        else -> return null
    }
    val hasEndOfOptions = matches[1].value == "--"
    val paths = matches.drop(if (hasEndOfOptions) 2 else 1).map { token ->
        if (token.value.startsWith('\'') || token.value.startsWith('"')) token.value.substring(1, token.value.lastIndex)
        else token.value
    }
    if (paths.size < 2 || paths.any { it.isBlank() || it == "-" || (!hasEndOfOptions && it.startsWith('-')) }) return null
    return ApprovalSummary(action, paths.dropLast(1).map { it to paths.last() })
}

private val deviceReceipt = Regex("""Android [^\n]+? tool "([^"]+)" \(risk: [^)]*\) wants to run with """)

internal fun deviceApprovalPayload(tool: String, reason: String?): String? {
    val text = reason?.trim() ?: return null
    val prefix = deviceReceipt.matchAt(text, 0) ?: return null
    return text.substring(prefix.value.length).takeIf { prefix.groupValues[1] == tool }
}
