package io.github.jackwener.dsh.core.session

import io.github.jackwener.dsh.core.workspace.WorkspaceIndex

// Issued only for a live local turn. A missing or broken binding is not a global chat.
internal data class MemoryAccess(val attempt: Int, val projectId: String?, val rootPath: String)

internal fun WorkspaceIndex.memorySpace(id: String, attempt: Int): MemoryAccess? {
    val binding = bindings[id] ?: return null
    if (error != null || binding.sessionId != id) return null
    val project = binding.projectId
    if (project != null && (project.isBlank() || projects.singleOrNull { it.id == project }?.path != binding.rootPath)) return null
    return MemoryAccess(attempt, project, binding.rootPath)
}
