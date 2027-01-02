package io.github.jackwener.dsh.core.session

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** A model report in this conversation, independent of the device's Git history. */
data class GitStatus(
    val repo: String, val state: String, val main: String?, val current: String?,
    val branches: List<String>, val local: String?, val remote: String?, val updated: Long,
) {
    companion object {
        const val TOOL = "git_status_update"
        val states = listOf("clean", "modified", "conflict", "empty", "unknown")

        fun from(args: JsonObject, time: Long): GitStatus? {
            fun field(name: String) = args.s(name)?.trim()?.takeIf { it.isNotEmpty() }
            val repo = field("repo") ?: return null
            val state = field("state")?.takeIf { it in states } ?: return null
            val main = field("main")
            val head = field("current")
            val detached = head?.takeIf { it == "HEAD" || it.startsWith("HEAD ") }
            val current = head?.takeUnless { detached != null }
            val others = args.a("branches").orEmpty().mapNotNull {
                (it as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf(String::isNotEmpty)
            }
            val local = listOfNotNull(detached, field("local")).joinToString(" · ").ifBlank { null }
            return GitStatus(repo, state, main, current, (listOfNotNull(main, current) + others).distinct(),
                local, field("remote"), time)
        }
    }
}
