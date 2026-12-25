package io.github.jackwener.dsh.core.platform

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import java.io.File
import java.nio.file.Files

/**
 * App-private working directories: `<filesDir>/SugarDot` for projects and `<filesDir>/home` for
 * existing sessions. They keep working without
 * storage permissions and with Node's hard links and locks, and is reachable from outside through
 * [WorkspaceProvider] (the system Files app's "DSH" root, any app's file picker) without copies.
 * A conversation can work in a subfolder of it (dsh's per-session working directory).
 *
 * Documents resolve inside their own root, including after following symlinks.
 */
object Workspace {
    const val ROOT_ID = "home"
    const val AGENT_ROOT_ID = "agent"

    fun home(context: Context): File = File(context.filesDir, "home")

    const val DIRECTORY_NAME = "SugarDot"

    // Existing projects use absolute paths. Keep their root and stable document IDs.
    fun agent(context: Context): File {
        val legacy = File(context.filesDir, "agent")
        return if (legacy.isDirectory && !Files.isSymbolicLink(legacy.toPath())) legacy
        else File(context.filesDir, DIRECTORY_NAME)
    }

    fun authority(context: Context): String = "${context.packageName}.workspace"

    internal fun directoryOf(context: Context, rootId: String): File? = when (rootId) {
        ROOT_ID -> home(context)
        AGENT_ROOT_ID -> agent(context)
        else -> null
    }?.takeUnless { Files.isSymbolicLink(it.toPath()) }

    /** The file of [docId] under [home], or null when it names nothing inside home. */
    fun fileOf(home: File, docId: String, rootId: String = ROOT_ID): File? {
        if (docId != rootId && !docId.startsWith("$rootId/")) return null
        val rel = docId.removePrefix(rootId).trimStart('/')
        if (rel.split('/').any { it == ".." }) return null
        val file = if (rel.isEmpty()) home else File(home, rel)
        return file.takeIf { inside(home, it) }
    }

    /** The document id of [file] (a path under [home]), or null outside it. */
    fun docIdOf(home: File, file: File, rootId: String = ROOT_ID): String? {
        val canonicalRelative = relativeInside(home, file) ?: return null
        val base = home.absoluteFile.toPath().normalize()
        val target = file.absoluteFile.toPath().normalize()
        val relative = if (target.startsWith(base)) base.relativize(target).toString() else canonicalRelative
        return if (relative.isEmpty()) rootId else "$rootId/" + relative.replace(File.separatorChar, '/')
    }

    fun documentUri(context: Context, file: File): Uri? {
        val id = listOf(AGENT_ROOT_ID, ROOT_ID).firstNotNullOfOrNull { rootId ->
            directoryOf(context, rootId)?.let { docIdOf(it, file, rootId) }
        } ?: return null
        return DocumentsContract.buildDocumentUri(authority(context), id)
    }

    /** PRoot mounts HOME at its launcher path. Android's canonical spelling may be absent in Debian. */
    internal fun pathForLinux(home: File, path: String): String {
        val relative = relativeInside(home, File(path)) ?: return path
        return if (relative.isEmpty()) home.absolutePath else File(home, relative).absolutePath
    }

    /** [file] is [home] or below it, also after resolving symlinks. */
    fun inside(home: File, file: File): Boolean = relativeInside(home, file) != null

    private fun relativeInside(home: File, file: File): String? = runCatching {
        val base = home.canonicalFile.toPath()
        val target = file.canonicalFile.toPath()
        if (target.startsWith(base)) base.relativize(target).toString() else null
    }.getOrNull()

    /** [path] as the user sees it: `~` for home, `~/a/b` below it, else as is. */
    fun displayPath(home: String, path: String): String {
        val h = home.trimEnd('/')
        return when {
            path.trimEnd('/') == h -> "~"
            path.startsWith("$h/") -> "~/" + path.removePrefix("$h/").trimEnd('/')
            else -> path
        }
    }

    fun rootUri(context: Context): Uri = DocumentsContract.buildRootUri(authority(context), AGENT_ROOT_ID)

    fun rootDocumentUri(context: Context): Uri = DocumentsContract.buildDocumentUri(authority(context), AGENT_ROOT_ID)

    /** The file behind a document or tree [uri] of this provider (a picked file or folder), else null. */
    fun fileOfUri(context: Context, uri: Uri): File? {
        if (uri.authority != authority(context)) return null
        val docId = runCatching {
            if (DocumentsContract.isDocumentUri(context, uri)) DocumentsContract.getDocumentId(uri) else DocumentsContract.getTreeDocumentId(uri)
        }.getOrNull() ?: return null
        val rootId = docId.substringBefore('/')
        return directoryOf(context, rootId)?.let { fileOf(it, docId, rootId) }
    }

    /**
     * Opens the workspace in the system Files app (DocumentsUI shows a root on ACTION_VIEW of its
     * root URI); false when no app takes it.
     */
    fun openInFiles(context: Context): Boolean {
        val view = Intent(Intent.ACTION_VIEW).setDataAndType(rootUri(context), DocumentsContract.Root.MIME_TYPE_ITEM)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        return try { context.startActivity(view); true } catch (_: ActivityNotFoundException) { false } catch (_: SecurityException) { false }
    }
}
