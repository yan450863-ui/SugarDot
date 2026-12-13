package io.github.jackwener.dsh.core.update

import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption
import java.util.zip.ZipInputStream

/** Private engine packages only. No saved previous version and no startup rollback. */
internal class EnginePackageStore(
    private val root: File,
    private val host: EngineHost,
    private val verify: (String) -> EngineUpdateManifest,
) {
    private val pending get() = File(root, "pending.json")
    private val current get() = File(root, "current.json")
    private val highest get() = File(root, "highest.json")
    val downloads get() = File(root, "downloads")

    fun selected() = locked { read(current)?.also(::requireReady) }

    fun queued() = locked { nextUpdate() }

    /** A mirror cannot replace an already seen offer, including after an app restart. */
    fun offer(raw: String): EngineUpdateManifest? = locked {
        val m = verify(raw)
        if (!m.fits(host)) return@locked m // Show incompatible without advancing this host's revision.
        m.takeIf { rememberIfNewer(it) }
    }

    private fun rememberIfNewer(m: EngineUpdateManifest): Boolean {
        val active = read(current)
        if (!m.newerThan(active?.revision ?: 0, active?.artifact?.sha256 ?: host.bundledSha)) return false
        val seen = read(highest)
        if (seen != null && m.revision <= seen.revision) {
            require(m.matchesApproval(seen, host)) { "stale or conflicting engine offer" }
        } else atomicWrite(highest, m.raw)
        return true
    }

    fun directory(m: EngineUpdateManifest) = File(root, m.artifact.sha256)

    /** Fully download, authenticate and unpack before publishing a pending update. */
    fun prepare(m: EngineUpdateManifest, archive: File) = locked {
        require(verify(m.raw).matchesApproval(m, host)) { "unexpected engine offer" }
        require(archive.length() == m.artifact.size && Sha256.of(archive) == m.artifact.sha256) { "engine digest mismatch" }
        require(rememberIfNewer(m)) { "stale engine update" }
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
            requireBundle(staging, m)
            File(staging, ".installed").writeText(m.artifact.sha256)
            check(!target.exists()) { "engine package already exists" }
            check(staging.renameTo(target)) { "cannot stage engine" }
            atomicWrite(pending, m.raw)
        } finally { staging.deleteRecursively() }
    }

    private fun nextUpdate(): EngineUpdateManifest? {
        val m = read(pending) ?: return null
        val active = read(current)
        if (m == active) {
            // Process death between committing current.json and cleaning up pending.json.
            requireReady(m)
            finishSwitch(m)
            return null
        }
        if (!m.newerThan(active?.revision ?: 0, active?.artifact?.sha256 ?: host.bundledSha) ||
            !m.matchesApproval(read(highest), host)) return null
        return m.also(::requireReady)
    }

    /** Called only with the old engine stopped, or by a fresh :engine process at startup. */
    fun activate(): EngineUpdateManifest? = locked {
        val m = nextUpdate() ?: return@locked null
        atomicWrite(current, m.raw)
        finishSwitch(m)
        m
    }

    private fun finishSwitch(m: EngineUpdateManifest) {
        check(pending.delete()) { "cannot finish engine activation" }
        // Delete old packages after switching. They are never used as a fallback.
        root.listFiles()?.filter { it.isDirectory && it.name != m.artifact.sha256 && it.name != "downloads" }
            ?.forEach { it.deleteRecursively() }
    }

    private fun read(file: File): EngineUpdateManifest? {
        if (!file.isFile) return null
        require(file.length() <= HttpUpdateNet.MAX_MANIFEST)
        // A newer APK supplies its own engine. An override for another APK cannot replace it.
        return verify(file.readText()).takeIf { it.fits(host) }
    }

    private fun requireReady(m: EngineUpdateManifest) {
        val dir = directory(m)
        val marker = File(dir, ".installed")
        require(marker.isFile && marker.length() == 64L && marker.readText() == m.artifact.sha256) { "incomplete engine package" }
        requireBundle(dir, m)
    }

    private fun requireBundle(dir: File, m: EngineUpdateManifest) {
        for (path in listOf(ENTRY, PRELOAD)) {
            val script = File(dir, path)
            require(Files.isRegularFile(script.toPath(), LinkOption.NOFOLLOW_LINKS) && script.length() > 0) {
                "missing or empty engine script: $path"
            }
        }
        val version = File(dir, "engine-version.txt")
        require(version.isFile && version.length() <= 128 && version.readText().trim() == m.version) { "engine version mismatch" }
    }

    private fun <T> locked(block: () -> T): T = synchronized(lock) {
        check(root.isDirectory || root.mkdirs())
        RandomAccessFile(File(root, ".lock"), "rw").use { file -> file.channel.lock().use { block() } }
    }

    companion object {
        private val lock = Any()
        private const val BUNDLE = "node_modules/@dsh-android/bundle-android"
        const val ENTRY = "$BUNDLE/main.mjs"
        const val PRELOAD = "$BUNDLE/android-env.cjs"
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
                    val parts = entry.name.removeSuffix("/").split('/')
                    require('\\' !in entry.name && ':' !in entry.name && parts.first() != ".installed" &&
                        parts.none { it.isEmpty() || it == "." || it == ".." }) { "invalid engine path" }
                    require(!entry.name.endsWith(".node") && !entry.name.endsWith(".so") && ".so." !in parts.last()) {
                        "native libraries belong in the Android APK"
                    }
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
