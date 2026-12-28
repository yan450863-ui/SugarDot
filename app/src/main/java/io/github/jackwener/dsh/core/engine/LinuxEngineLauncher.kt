package io.github.jackwener.dsh.core.engine

import android.content.Context
import android.net.ConnectivityManager
import android.os.Process
import android.system.Os
import android.system.OsConstants
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.TimeZone
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlin.concurrent.thread

internal object LinuxEngineLauncher {
    private const val PATH = "/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin"

    data class Started(val process: java.lang.Process, val pid: Int) {
        fun stop() {
            if (process.isAlive) runCatching { Os.kill(pid, OsConstants.SIGQUIT) }
        }
    }

    /** Installer/self-test only. The installer owns the maintenance window and waits for exit. */
    fun startCommand(
        context: Context, rootfs: File, argv: List<String>, cwd: File, bindings: List<File> = emptyList(),
        privateHome: File? = null,
    ): Started {
        val home = (privateHome ?: File(context.filesDir, "home")).apply { mkdirs() }
        val temp = (privateHome?.let { File(it, "tmp") } ?: File(context.cacheDir, "tmp")).apply { mkdirs() }
        return launch(context, rootfs, argv, cwd, listOf(home, temp, cwd) + bindings,
            environment(home.path, temp.path), if (privateHome == null) null else File("/dev/null"))
    }

    /** Only the validated session root is shared with the command. Keep stdout and stderr separate. */
    fun startToolCommand(context: Context, rootfs: File, workspace: LinuxToolWorkspace, command: String): Started {
        if (!LinuxExtension.enabled(context, LinuxExtension.Module.Linux)) {
            throw LinuxToolsBusyException("Linux v2 已停用，请在设置 → 增强模块中开启。此次命令未执行。")
        }
        val cache = File(context.cacheDir, "linux-tools").apply { mkdirs() }
        check(cache.isDirectory && !Files.isSymbolicLink(cache.toPath())) { "无法创建 Linux 临时目录" }
        LinuxToolsLifecycle.registerCacheDirectory(cache)
        val scratch = Files.createTempDirectory(cache.toPath(), "exec-").toFile()
        val vars = environment(workspace.root.path, "/tmp") + mapOf(
            "GIT_TERMINAL_PROMPT" to "0", "PYTHONUNBUFFERED" to "1",
            "SUGAR_ANDROID_KIT" to if (LinuxExtension.kitEnabled(context)) "1" else "0",
        )
        return launch(context, rootfs, listOf("/bin/bash", "--noprofile", "--norc", "-c", command),
            workspace.cwd, listOf(workspace.root), vars, null, scratch)
    }

    private fun environment(home: String, temp: String) = mapOf(
        "HOME" to home,
        "TMPDIR" to temp,
        "PATH" to PATH,
        "SHELL" to "/bin/bash",
        "LANG" to "C.UTF-8",
        "TZ" to TimeZone.getDefault().id,
    )

    private fun launch(
        context: Context,
        rootfs: File,
        command: List<String>,
        cwd: File,
        bindings: List<File>,
        variables: Map<String, String>,
        stderr: File?,
        scratch: File? = null,
    ): Started {
        require(command.isNotEmpty() && command.first().startsWith("/")) { "Linux command must use an absolute executable path" }
        require(cwd.isAbsolute && bindings.all { it.isAbsolute }) { "Linux working directory and bindings must be absolute" }
        val nativeDir = File(context.applicationInfo.nativeLibraryDir)
        val proot = File(nativeDir, "libproot.so")
        val loader = File(nativeDir, "libproot-loader.so")
        val launcher = File(nativeDir, "libdshlinux.so")
        check(proot.isFile && loader.isFile && launcher.isFile) { "Android PRoot runtime is missing from this APK" }

        val prootTemp = if (scratch == null) File(context.cacheDir, "linux-proot") else File(scratch, "proot")
        check(prootTemp.isDirectory || prootTemp.mkdirs()) { "无法创建 PRoot 临时目录" }
        val resolver = File(prootTemp, "resolv.conf")
        refreshResolver(context, resolver)

        val tmp = scratch?.let { File(it, "tmp").apply { check(mkdir()) } }
        val argv = listOf(launcher.path, Process.myPid().toString(), proot.path) +
            prootArguments(rootfs, command, cwd, bindings, resolver, tmp)
        val process = ProcessBuilder(argv).apply {
            environment().apply {
                clear()
                putAll(variables)
                put("PROOT_LOADER", loader.path)
                put("PROOT_TMP_DIR", prootTemp.path)
            }
            if (stderr != null) redirectError(stderr)
            if (Thread.currentThread().isInterrupted) throw InterruptedException("Linux 命令已取消")
        }.start()
        // Read only the header bytes, never buffer the child's first stdout frame.
        val handshake = FutureTask {
            val header = StringBuilder()
            while (true) {
                val next = process.inputStream.read()
                check(next >= 0) { "Linux launcher exited before reporting its process id" }
                if (next == '\n'.code) break
                check(header.length < 10 && next in '0'.code..'9'.code) { "Invalid Linux launcher process id" }
                header.append(next.toChar())
            }
            checkNotNull(header.toString().toIntOrNull()?.takeIf { it > 1 }) { "Invalid Linux launcher process id" }
        }
        try {
            thread(name = "linux-launcher-pid", isDaemon = true) { handshake.run() }
            return Started(process, handshake.get(10, TimeUnit.SECONDS))
        } catch (error: Throwable) {
            handshake.cancel(true)
            // The caller's lease cannot be released until even a failed launcher has exited.
            terminateLinuxProcess(process, 0) { process.destroyForcibly() }
            when (error) {
                is TimeoutException -> throw IOException("Linux launcher did not report its process id", error)
                is java.util.concurrent.ExecutionException -> throw IOException(error.cause?.message, error.cause)
                is InterruptedException -> { Thread.currentThread().interrupt(); throw error }
                else -> throw error
            }
        }
    }

    internal fun prootArguments(rootfs: File, command: List<String>, cwd: File, bindings: List<File>,
                                resolver: File, toolTemp: File?): List<String> = buildList {
        addAll(listOf("--kill-on-exit", "--link2symlink"))
        if (toolTemp == null) add("-0") // dpkg needs the installer's emulated root identity.
        addAll(listOf("-r", rootfs.path))
        fun bind(source: String, destination: String = source) {
            require(':' !in source && !source.endsWith('!')) { "无效的 Linux 挂载路径" }
            add("-b")
            add(if (source == destination) source else "$source:$destination")
        }
        if (toolTemp == null) {
            bind("/dev")
            bind("/proc")
            bind("/sys")
            bind("/proc/self/fd", "/dev/fd")
            bind(File(rootfs, "tmp").apply { mkdirs() }.path, "/dev/shm")
        } else {
            // Avoid host /proc (including other processes' roots), /sys, /storage and app HOME.
            listOf("null", "zero", "random", "urandom").forEach { bind("/dev/$it") }
            bind(toolTemp.path, "/tmp")
            bind(toolTemp.path, "/dev/shm")
        }
        listOf("stat", "loadavg", "uptime").forEach { name ->
            val source = File(rootfs, "opt/dsh-runtime/proc/$name")
            if (source.isFile) bind(source.path, "/proc/$name")
        }
        bind(resolver.path, "/etc/resolv.conf")
        bindings.distinctBy { it.path }.forEach { bind(it.path) }
        addAll(listOf("-w", cwd.path))
        addAll(command)
    }

    // Snapshot DNS for this launch. An optional command must not leave a process-wide network listener.
    @Synchronized
    private fun refreshResolver(context: Context, resolver: File) {
        val connectivity = context.getSystemService(ConnectivityManager::class.java)
        val servers = connectivity.activeNetwork?.let { connectivity.getLinkProperties(it)?.dnsServers }.orEmpty()
        val content = servers.mapNotNull { it.hostAddress }.distinct().take(3)
            .joinToString("") { "nameserver $it\n" }
        val pending = File(resolver.parentFile, "resolv-${Process.myPid()}.tmp")
        pending.writeText(content)
        check(pending.renameTo(resolver)) { "Could not replace Linux DNS configuration" }
    }

}
