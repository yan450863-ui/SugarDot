package io.github.jackwener.dsh.core.update

import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.zip.ZipInputStream

/** Private engine packages only. No saved previous version and no startup rollback. */
internal class EnginePackageStore(private val root: File) {
    private val pending get() = File(root, "pending.json")
    private val current get() = File(root, "current.json")
    val downloads get() = File(root, "downloads")

    fun selected(host: EngineHost, verify: (String) -> EngineUpdateManifest): EngineUpdateManifest? = locked {
        read(current, host, verify)?.also { requireReady(it) }
    }

    fun queued(host: EngineHost, verify: (String) -> EngineUpdateManifest): EngineUpdateManifest? = locked {
        read(pending, host, verify)?.also { requireReady(it) }
    }

    fun directory(m: EngineUpdateManifest) = File(root, m.artifact.sha256)

    /** Fully download, authenticate and unpack before publishing a pending update. */
    fun prepare(m: EngineUpdateManifest, archive: File) = locked {
        require(archive.length() == m.artifact.size && Sha256.of(archive) == m.artifact.sha256) { "engine digest mismatch" }
        val target = directory(m)
        if (target.isDirectory) {
            requireReady(m)
            atomicWrite(pending, m.raw)
            return@locked
        }
        val staging = File(root, ".staging")
        staging.deleteRecursively()
        check(staging.mkdirs())
        try {
            unpack(archive, staging)
            require(File(staging, ENTRY).isFile) { "missing engine entry" }
            require(File(staging, "engine-version.txt").readText().trim() == m.version) { "engine version mismatch" }
            File(staging, ".installed").writeText(m.artifact.sha256)
            check(!target.exists()) { "engine package already exists" }
            check(staging.renameTo(target)) { "cannot stage engine" }
            atomicWrite(pending, m.raw)
        } finally { staging.deleteRecursively() }
    }

    /** Called only with the old engine stopped, or by a fresh :engine process at startup. */
    fun activate(host: EngineHost, verify: (String) -> EngineUpdateManifest): EngineUpdateManifest? = locked {
        val m = read(pending, host, verify) ?: return@locked null
        requireReady(m)
        val active = read(current, host, verify)
        require((active != null && m.revision == active.revision && m.artifact.sha256 == active.artifact.sha256) ||
            m.newerThan(active?.revision ?: 0, active?.artifact?.sha256 ?: host.bundledSha)) { "stale engine update" }
        atomicWrite(current, m.raw)
        check(pending.delete()) { "cannot finish engine activation" }
        // Delete old packages after switching. They are never used as a fallback.
        root.listFiles()?.filter { it.isDirectory && it.name != m.artifact.sha256 && it.name != "downloads" }
            ?.forEach { it.deleteRecursively() }
        m
    }

    private fun read(file: File, host: EngineHost, verify: (String) -> EngineUpdateManifest): EngineUpdateManifest? {
        if (!file.isFile) return null
        require(file.length() <= HttpUpdateNet.MAX_MANIFEST)
        // A newer APK supplies its own engine. An override for another APK cannot replace it.
        return verify(file.readText()).takeIf { it.fits(host) }
    }

    private fun requireReady(m: EngineUpdateManifest) {
        val dir = directory(m)
        require(File(dir, ".installed").takeIf { it.isFile }?.readText() == m.artifact.sha256 &&
            File(dir, ENTRY).isFile) { "incomplete engine package" }
    }

    private fun <T> locked(block: () -> T): T = synchronized(lock) {
        check(root.isDirectory || root.mkdirs())
        RandomAccessFile(File(root, ".lock"), "rw").use { file -> file.channel.lock().use { block() } }
    }

    companion object {
        private val lock = Any()
        const val ENTRY = "node_modules/@dsh-android/bundle-android/main.mjs"
        private const val MAX_UNPACKED = 512L * 1024 * 1024

        private fun atomicWrite(file: File, text: String) {
            val temp = File(file.parentFile, file.name + ".tmp")
            FileOutputStream(temp).use { it.write(text.toByteArray(Charsets.UTF_8)); it.fd.sync() }
            Files.move(temp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        }

        internal fun unpack(archive: File, dir: File) {
            val prefix = dir.canonicalPath + File.separator
            var bytes = 0L
            var entries = 0
            val names = HashSet<String>()
            ZipInputStream(archive.inputStream().buffered()).use { zip ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val entry = zip.nextEntry ?: break
                    require(++entries <= 100_000 && names.add(entry.name)) { "too many or duplicate engine entries" }
                    require('\\' !in entry.name && ':' !in entry.name && !entry.name.startsWith('/') &&
                        entry.name.split('/').none { it == ".." } && entry.name != ".installed") { "invalid engine path" }
                    val out = File(dir, entry.name).canonicalFile
                    require(out.path.startsWith(prefix)) { "engine path outside installation" }
                    if (entry.isDirectory) check(out.isDirectory || out.mkdirs()) else {
                        check(out.parentFile!!.isDirectory || out.parentFile!!.mkdirs())
                        out.outputStream().use { stream ->
                            while (true) {
                                val count = zip.read(buffer)
                                if (count < 0) break
                                bytes += count
                                require(bytes <= MAX_UNPACKED) { "engine expands beyond limit" }
                                stream.write(buffer, 0, count)
                            }
                        }
                    }
                    zip.closeEntry()
                }
            }
        }
    }
}
