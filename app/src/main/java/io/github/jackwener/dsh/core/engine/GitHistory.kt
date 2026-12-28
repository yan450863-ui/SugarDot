package io.github.jackwener.dsh.core.engine

import android.content.Context
import io.github.jackwener.dsh.core.capability.tools.validateLinuxRoot
import io.github.jackwener.dsh.core.workspace.WorkspaceRepository
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeoutOrNull

internal data class GitVersion(val hash: String, val parents: List<String>, val date: String,
    val labels: String, val subject: String, val current: Boolean, val author: String = "")
internal data class GitHistory(val folders: List<String> = emptyList(), val folder: String = "",
    val branch: String = "", val versions: List<GitVersion> = emptyList(), val message: String? = null, val patch: String? = null)

// Only validated full object IDs are passed to the diff command.
internal const val HISTORY_COMMAND = """
export GIT_OPTIONAL_LOCKS=0 GIT_CONFIG_NOSYSTEM=1 GIT_CONFIG_GLOBAL=/dev/null GIT_NO_LAZY_FETCH=1 GIT_ALLOW_PROTOCOL='' GIT_NO_REPLACE_OBJECTS=1
function historyGit { /usr/bin/git --no-pager --git-dir=.git -c log.showSignature=false -c core.fsmonitor=false "$@"; }
historyGit symbolic-ref --quiet --short HEAD || echo HEAD
historyGit log --all --topo-order --no-color --no-show-signature --decorate=short --max-count=24 --format='%H%x00%P%x00%cs%x00%D%x00%s%x00%an'
"""

internal fun diffCommand(hash: String, base: String?): String {
    val oid = Regex("[0-9a-f]{40}([0-9a-f]{24})?")
    require(oid.matches(hash) && (base == null || oid.matches(base)))
    val options = "--no-ext-diff --no-textconv --no-color --no-renames --stat=48 --patch --unified=2"
    val action = if (base == null) "show --root --diff-merges=first-parent --format= $options $hash --"
        else "diff $options $base $hash --"
    return HISTORY_COMMAND.substringBefore("historyGit symbolic-ref") + "historyGit -c core.quotePath=false $action"
}

internal fun parseHistory(text: String): Pair<String, List<GitVersion>> {
    val lines = text.lineSequence().iterator()
    val branch = lines.next()
    val rows = lines.asSequence().filter { it.isNotEmpty() }.map { line ->
        val parts = line.split(0.toChar(), limit = 6)
        require(parts.size in 5..6)
        val refs = parts[3].split(", ")
        val current = refs.any { it == "HEAD" || it.startsWith("HEAD -> ") }
        GitVersion(parts[0], parts[1].split(' ').filter(String::isNotEmpty), parts[2],
            refs.filterNot { it == "HEAD" || it.startsWith("HEAD -> ") }.joinToString(" · ").take(120),
            parts[4].take(240).ifBlank { "无提交说明" }, current, parts.getOrNull(5).orEmpty().take(80))
    }.toList()
    return branch to rows
}

internal data class GitOperation(val branch: Boolean, val name: String) {
    fun command(context: Context, folder: String, hash: String): String {
        require(hash.matches(Regex("[0-9a-f]{40}([0-9a-f]{24})?")))
        require(name.matches(Regex("[a-zA-Z0-9][a-zA-Z0-9_-]{0,47}")))
        val script = context.assets.open("git_version.py").bufferedReader().use { it.readText() }
        val action = if (branch) "branch" else "restore"
        val location = if (folder == ".") "inside" else "sibling"
        return HISTORY_COMMAND.substringBefore("historyGit symbolic-ref") +
            "/usr/bin/python3 -I - $hash $action $name $location <<'PY'\n$script\nPY"
    }
}

internal suspend fun readGitHistory(context: Context, repository: WorkspaceRepository, session: String,
    directory: String?, selected: String?, hash: String? = null, base: String? = null, operation: GitOperation? = null): GitHistory? {
    if (!LinuxExtension.kitEnabled(context)) return null
    val runtime = LinuxRuntimeInstaller.installedRoot(context) ?: return null
    if (ProgrammingKit.state(runtime) != ProgrammingKit.State.Installed) return null
    val binding = repository.binding(session) ?: return GitHistory(message = "请先选择工作目录")
    val bound = repository.agentExportRoot(binding)
    val root = File(repository.pathForLinux(bound.path))
    validateLinuxRoot(bound, File(binding.rootPath), root)
    val current = LinuxToolWorkspace.resolve(root, directory?.let(repository::pathForLinux), null).cwd
    fun isRepo(file: File) = !Files.isSymbolicLink(file.toPath()) &&
        LinuxFsOps.lstat(File(file, ".git")) == FileKind.DIRECTORY
    val repos = linkedSetOf<File>()
    var ancestor = current
    while (true) {
        if (isRepo(ancestor)) { repos.add(ancestor); break }
        if (ancestor == root || !ancestor.toPath().startsWith(root.toPath())) break
        ancestor = ancestor.parentFile ?: break
    }
    Files.newDirectoryStream(current.toPath()).use { paths ->
        paths.asSequence().take(512).filter { !it.fileName.toString().startsWith('.') && Files.isDirectory(it) }
            .map { it.toFile() }.filter(::isRepo).take(32).sortedBy { it.name }.forEach { repos.add(it) }
    }
    if (repos.isEmpty()) return GitHistory(message = "当前目录还没有 Git 仓库")
    val folders = repos.map { it.relativeTo(root).path.ifEmpty { "." } }
    val folder = selected?.takeIf { it in folders } ?: folders.first()
    if (hash != null && folder != selected) return GitHistory(message = "仓库已变更，请刷新")
    val command = if (hash == null) HISTORY_COMMAND else operation?.command(context, folder, hash) ?: diffCommand(hash, base)
    val workspace = LinuxToolWorkspace.resolve(root, null, folder)
    val output = LinuxToolOutput()
    if (operation != null) {
        check(bound.canWrite() && workspace.cwd.canWrite())
        val git = File(workspace.cwd, ".git")
        for (part in listOf("refs", "refs/heads", "logs", "logs/refs", "logs/refs/heads")) {
            check(!Files.isSymbolicLink(File(git, part).toPath()))
        }
    }
    val exit = withTimeoutOrNull(if (operation == null) 8000L else 60000L) {
        runInterruptible {
            LinuxToolsLifecycle.acquire().use {
                check(repository.binding(session) == binding && isRepo(workspace.cwd))
                runLinuxProcess(LinuxEngineLauncher.startToolCommand(context, runtime, workspace, command), output) {}
            }
        }
    }
    val page = output.page(0, 32768)
    val result = GitHistory(folders, folder)
    if (operation != null) {
        if (exit == null) return result.copy(message = "操作超时，请刷新检查结果")
        if (exit == 0 && page.stdout.startsWith("已")) return result.copy(patch = page.stdout.trim())
        return result.copy(message = page.stderr.trim().take(160).ifBlank { "操作失败，请刷新确认" })
    }
    if (exit == null) return result.copy(message = "读取超时，请刷新")
    if (exit != 0) return result.copy(message = "无法读取 Git 历史，请检查仓库")
    val text = if (page.more || page.truncated) page.stdout.substringBeforeLast('\n', "") else page.stdout
    if (hash != null) return result.copy(patch = text.trimEnd().ifEmpty { "文件内容无变化" } +
        if (page.more || page.truncated) "\n… 差异较长，仅展示开头" else "")
    val (branch, versions) = parseHistory(text)
    return result.copy(branch = branch, versions = versions,
        message = if (versions.isEmpty()) "还没有提交记录" else null)
}
