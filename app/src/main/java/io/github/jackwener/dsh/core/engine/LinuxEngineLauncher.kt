package io.github.jackwener.dsh.core.engine

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.os.Bundle
import android.os.Environment
import android.os.Process
import android.system.Os
import android.system.OsConstants
import android.util.Log
import io.github.jackwener.dsh.core.platform.Workspace
import java.io.File
import java.net.InetAddress
import java.nio.file.Files
import java.util.TimeZone
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlin.concurrent.thread

internal object LinuxEngineLauncher {
    private const val NODE = "/usr/local/bin/node"
    private const val PATH = "/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin"
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    data class Started(val process: java.lang.Process, val pid: Int) {
        fun stop() {
            if (process.isAlive) runCatching { Os.kill(pid, OsConstants.SIGQUIT) }
        }
    }

    fun start(context: Context, env: Bundle, rootfs: File, engineDir: File, bridgeName: String, stderr: File): Started {
        val vars = EngineRuntimeEnv.linuxVariables(context, env, NODE, bridgeName)
        val home = File(vars.getValue("HOME")).apply { mkdirs() }
        val agent = Workspace.agent(context).apply { mkdirs() }
        val bindings = listOfNotNull(
            home,
            agent.takeIf { it.isDirectory && !Files.isSymbolicLink(it.toPath()) },
            File(vars.getValue("DSH_HOME")).apply { mkdirs() },
            File(vars.getValue("TMPDIR")).apply { mkdirs() },
            engineDir,
            vars["NODE_COMPILE_CACHE"]?.let(::File),
            vars["NODE_EXTRA_CA_CERTS"]?.let(::File),
        )
        val argv = listOf(NODE, "--expose-internals", File(engineDir,
            "node_modules/@dsh-android/bundle-android/main.mjs").path)
        return launch(context, rootfs, argv, home, bindings, vars, stderr)
    }

    fun startCommand(
        context: Context, rootfs: File, argv: List<String>, cwd: File, bindings: List<File> = emptyList(),
        privateHome: File? = null,
    ): Started {
        val home = (privateHome ?: File(context.filesDir, "home")).apply { mkdirs() }
        val temp = (privateHome?.let { File(it, "tmp") } ?: File(context.cacheDir, "tmp")).apply { mkdirs() }
        val vars = mapOf(
            "HOME" to home.path,
            "TMPDIR" to temp.path,
            "PATH" to PATH,
            "SHELL" to "/bin/bash",
            "LANG" to "C.UTF-8",
            "TZ" to TimeZone.getDefault().id,
        )
        return launch(context, rootfs, argv, cwd, listOf(home, temp, cwd) + bindings, vars,
            if (privateHome == null) null else File("/dev/null"))
    }

    private fun launch(
        context: Context,
        rootfs: File,
        command: List<String>,
        cwd: File,
        bindings: List<File>,
        variables: Map<String, String>,
        stderr: File?,
    ): Started {
        require(command.isNotEmpty() && command.first().startsWith("/")) { "Linux command must use an absolute executable path" }
        require(cwd.isAbsolute && bindings.all { it.isAbsolute }) { "Linux working directory and bindings must be absolute" }
        val nativeDir = File(context.applicationInfo.nativeLibraryDir)
        val proot = File(nativeDir, "libproot.so")
        val loader = File(nativeDir, "libproot-loader.so")
        val launcher = File(nativeDir, "libdshlinux.so")
        check(proot.isFile && loader.isFile && launcher.isFile) { "Android PRoot runtime is missing from this APK" }

        val prootTemp = File(context.cacheDir, "linux-proot").apply { mkdirs() }
        val resolver = File(prootTemp, "resolv.conf")
        refreshResolver(context, resolver)
        prepareSharedStorage(rootfs)

        val argv = buildList {
            add(launcher.path)
            add(Process.myPid().toString())
            add(proot.path)
            addAll(listOf("--kill-on-exit", "--link2symlink", "-0", "-r", rootfs.path))
            fun bind(source: String, destination: String = source) {
                add("-b")
                add(if (source == destination) source else "$source:$destination")
            }
            bind("/dev")
            bind("/proc")
            bind("/sys")
            bind("/storage")
            bind("/proc/self/fd", "/dev/fd")
            bind(File(rootfs, "tmp").apply { mkdirs() }.path, "/dev/shm")
            listOf("stat", "loadavg", "uptime").forEach { name ->
                val source = File(rootfs, "opt/dsh-runtime/proc/$name")
                if (source.isFile) bind(source.path, "/proc/$name")
            }
            bind(resolver.path, "/etc/resolv.conf")
            bindings.filter { it.exists() }.distinctBy { it.path }.forEach { bind(it.path) }
            addAll(listOf("-w", cwd.path))
            addAll(command)
        }
        val process = ProcessBuilder(argv).apply {
            environment().apply {
                clear()
                putAll(variables)
                put("PROOT_LOADER", loader.path)
                put("PROOT_TMP_DIR", prootTemp.path)
            }
            if (stderr != null) redirectError(stderr)
        }.start()
        // Do not let a launcher that fails to emit the PID pin either engine or model-service startup.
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
        thread(name = "linux-launcher-pid", isDaemon = true) { handshake.run() }
        try {
            return Started(process, handshake.get(10, TimeUnit.SECONDS))
        } catch (error: Exception) {
            process.destroyForcibly()
            handshake.cancel(true)
            when (error) {
                is TimeoutException -> throw java.io.IOException("Linux launcher did not report its process id", error)
                is java.util.concurrent.ExecutionException -> throw java.io.IOException(error.cause?.message, error.cause)
                is InterruptedException -> { Thread.currentThread().interrupt(); throw error }
                else -> throw error
            }
        }
    }

    @Synchronized
    private fun refreshResolver(context: Context, resolver: File) {
        val connectivity = context.getSystemService(ConnectivityManager::class.java)
        val current = connectivity.activeNetwork?.let { connectivity.getLinkProperties(it)?.dnsServers }.orEmpty()
        writeResolver(resolver, current)
        if (networkCallback != null) return
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onLinkPropertiesChanged(network: Network, properties: LinkProperties) {
                runCatching { writeResolver(resolver, properties.dnsServers) }
                    .onFailure { Log.w("LinuxEngineLauncher", "Could not refresh Linux DNS", it) }
            }

            override fun onLost(network: Network) {
                if (connectivity.activeNetwork == null) {
                    runCatching { writeResolver(resolver, emptyList()) }
                        .onFailure { Log.w("LinuxEngineLauncher", "Could not clear Linux DNS", it) }
                }
            }
        }
        runCatching {
            connectivity.registerDefaultNetworkCallback(callback)
            networkCallback = callback
        }.onFailure { Log.w("LinuxEngineLauncher", "Could not watch Linux DNS changes", it) }
    }

    @Synchronized
    private fun writeResolver(resolver: File, servers: List<InetAddress>) {
        val content = servers.mapNotNull { it.hostAddress }.distinct().take(3)
            .joinToString("") { "nameserver $it\n" }
        val pending = File(resolver.parentFile, "resolv-${Process.myPid()}.tmp")
        pending.writeText(content)
        check(pending.renameTo(resolver)) { "Could not replace Linux DNS configuration" }
    }

    @Synchronized
    private fun prepareSharedStorage(rootfs: File) {
        @Suppress("DEPRECATION")
        val sharedStorage = Environment.getExternalStorageDirectory().path
        val link = File(rootfs, "sdcard")
        if (LinuxFsOps.lstat(link) == FileKind.NONE) {
            runCatching { Os.symlink(sharedStorage, link.path) }.getOrElse { error ->
                if (LinuxFsOps.lstat(link) != FileKind.SYMLINK) throw error
            }
        }
        check(LinuxFsOps.lstat(link) == FileKind.SYMLINK && Os.readlink(link.path) == sharedStorage) {
            "Linux shared storage mapping is invalid"
        }
    }
}
