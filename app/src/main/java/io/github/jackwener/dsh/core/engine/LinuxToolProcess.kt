package io.github.jackwener.dsh.core.engine

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.BitSet
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/** Both the saved cwd and the optional override must still belong to the same binding. */
internal class LinuxToolWorkspace private constructor(val root: File, val cwd: File) {
    companion object {
        fun resolve(root: File, current: String?, requested: String?): LinuxToolWorkspace {
            require(root.isAbsolute && root.isDirectory && root.parentFile != null &&
                root.toPath().none { ':' in it.toString() } && !root.path.endsWith('!')) { "会话工作区无效，命令未执行。" }
            val canonical = root.toPath().toRealPath()
            fun inside(base: File, path: String?): File {
                if (path == null || path == ".") return base
                require(path.isNotBlank() && '\u0000' !in path) { "工作目录无效。" }
                val target = when {
                    path == "~" -> root
                    path.startsWith("~/") -> File(root, path.substring(2))
                    File(path).isAbsolute -> File(path)
                    else -> File(base, path)
                }
                require(target.isDirectory && target.canRead()) { "工作目录不存在或不可读，命令未执行。" }
                val resolved = target.toPath().toRealPath()
                require(resolved.startsWith(canonical)) {
                    "请使用当前会话工作区内可访问的目录，命令未执行。"
                }
                // Preserve the launcher's spelling, e.g. /data/user/0 vs /data/data.
                return File(root, canonical.relativize(resolved).toString())
            }
            return LinuxToolWorkspace(root, inside(inside(root, current), requested))
        }
    }
}

/** A single offset covers both pipes, including stderr arriving after an earlier stdout page. */
internal class LinuxToolOutput(private val capacity: Int = 192 * 1024) {
    data class Page(val stdout: String, val stderr: String, val next: Int, val more: Boolean, val truncated: Boolean)

    private val text = StringBuilder()
    private val errors = BitSet()
    private var truncated = false

    @Synchronized
    fun append(chars: CharArray, count: Int, stderr: Boolean) {
        if (truncated) return
        val start = text.length
        var size = minOf(count, capacity - start)
        if (size > 0 && chars[size - 1].isHighSurrogate()) size--
        text.append(chars, 0, size)
        if (stderr) errors.set(start, start + size)
        if (size < count) truncated = true
    }

    @Synchronized
    fun page(offset: Int, limit: Int = 8_192): Page {
        require(offset in 0..text.length && (offset == text.length || !text[offset].isLowSurrogate())) { "输出偏移量无效。" }
        require(limit in 2..32_768) { "每段输出长度应在 2 至 32768 之间。" }
        var end = minOf(offset + limit, text.length)
        if (end > offset && text[end - 1].isHighSurrogate()) end--
        val stdout = StringBuilder()
        val stderr = StringBuilder()
        for (i in offset until end) (if (errors[i]) stderr else stdout).append(text[i])
        return Page(stdout.toString(), stderr.toString(), end, end < text.length, truncated)
    }

    fun drain(input: InputStream, stderr: Boolean) = input.reader(Charsets.UTF_8).use { source ->
        val buffer = CharArray(4097)
        while (true) {
            var count = source.read(buffer, 0, buffer.size - 1)
            if (count < 0) break
            if (count > 0 && buffer[count - 1].isHighSurrogate()) {
                val low = source.read()
                if (low >= 0) buffer[count++] = low.toChar()
            }
            append(buffer, count, stderr)
        }
    }
}

/** Reap the actual launcher even when the calling coroutine interrupted its wait. */
internal fun terminateLinuxProcess(process: Process, graceMs: Long = 1_500, stop: () -> Unit) {
    var interrupted = Thread.interrupted()
    try {
        if (process.isAlive) {
            runCatching { stop() }
            try { process.waitFor(graceMs, TimeUnit.MILLISECONDS) } catch (_: InterruptedException) { interrupted = true }
            if (process.isAlive) process.destroyForcibly()
        }
        while (process.isAlive) {
            try { process.waitFor() } catch (_: InterruptedException) { interrupted = true }
        }
    } finally {
        if (interrupted) Thread.currentThread().interrupt()
    }
}

/** Called inside runInterruptible. Startup, both pipe readers and termination belong to one lease. */
internal fun runLinuxProcess(started: LinuxEngineLauncher.Started, output: LinuxToolOutput, ready: () -> Unit): Int {
    val process = started.process
    val readFailure = AtomicReference<IOException?>()
    fun reader(input: InputStream, stderr: Boolean) = thread(name = "linux-${if (stderr) "stderr" else "stdout"}", isDaemon = true) {
        try { output.drain(input, stderr) } catch (e: IOException) { readFailure.compareAndSet(null, e) }
    }
    try {
        process.outputStream.close() // no interactive shell or password prompt
        val stdout = reader(process.inputStream, false)
        val stderr = reader(process.errorStream, true)
        ready()
        val exit = process.waitFor()
        stdout.join()
        stderr.join()
        readFailure.get()?.let { throw it }
        return exit
    } finally {
        terminateLinuxProcess(process, stop = started::stop)
        runCatching { process.inputStream.close() }
        runCatching { process.errorStream.close() }
    }
}
