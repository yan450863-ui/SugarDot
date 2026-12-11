package io.github.jackwener.dsh.core.ecosystem

/** Null means the Binder round trip failed, not that a previously granted task was revoked. */
internal fun jianSnapshotDropsControl(status: String?): Boolean =
    status != null && status !in setOf("OK", "LOADING", "BUSY", "INTERNAL")

internal fun jianSnapshotTargetState(raw: String?, hasTargets: Boolean): String =
    if (hasTargets) "available" else when (raw) {
        "viewport_unavailable", "no_safe_visible_targets", "document_not_ready" -> raw
        else -> "no_clickable_targets"
    }

/** A repeated read is not an instruction to replace the existing page's grant. */
internal fun jianCanReuseReadUrl(requested: String?, existing: String?, deadline: Long, now: Long): Boolean =
    !requested.isNullOrBlank() && requested == existing && now < deadline
