package io.github.jackwener.dsh.feature.conversation

import java.io.File

private val imageExtensions = setOf("png", "jpg", "jpeg", "webp", "gif", "bmp", "svg")
private val generatedImageName = Regex("image-[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}\\.(?:png|jpe?g|webp)")
private const val MAX_WORKSPACE_IMAGES = 6

internal fun isWorkspaceImagePath(path: String): Boolean =
    path.substringAfterLast('/', path).substringAfterLast('.', "").lowercase() in imageExtensions

/** An image tool result is a file link, not necessarily echoed by the model. */
internal fun workspaceInlineImagePaths(
    root: File,
    replies: List<String>,
    generatedResults: List<String>,
    changedFiles: List<String>,
    workingDirectory: String?,
): List<String> {
    fun resolve(link: String): String? =
        WorkspaceArtifactPaths.resolveLink(root, link, changedFiles, workingDirectory)?.takeIf(::isWorkspaceImagePath)
    val embedded = replies.asSequence().flatMap { WorkspaceArtifactPaths.markdownImageDestinations(it).asSequence() }
        .mapNotNull(::resolve).toSet()
    val generated = generatedResults.asSequence().filter { it.length <= 4096 }
        .flatMap { WorkspaceArtifactPaths.markdownDestinations(it).asSequence() }
        .filter { generatedImageName.matches(it.removePrefix("./")) }
    val replyLinks = replies.asSequence().flatMap { WorkspaceArtifactPaths.markdownDestinations(it).asSequence() }
    return (generated + replyLinks).mapNotNull(::resolve).filterNot { it in embedded }
        .distinct().take(MAX_WORKSPACE_IMAGES).toList()
}
