package io.github.jackwener.dsh.core.remote

import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Opt in with local executable paths. No user home, credentials or model prompts. */
class DshWebRealTest {
    @Test(timeout = 60000) fun isolatedCliLoginCreateReadRestore() {
        val node = System.getenv("DSH_WEB_TEST_NODE")
        val cli = System.getenv("DSH_WEB_TEST_CLI")
        assumeTrue(!node.isNullOrBlank() && !cli.isNullOrBlank())
        val home = kotlin.io.path.createTempDirectory(File("build").toPath(), "dsh-web-").toFile().absoluteFile
        var process: Process? = null
        try {
            val builder = ProcessBuilder(node, cli, "--profile", "web", "--host", "127.0.0.1", "--port", "0", "--no-open")
                .directory(home).redirectErrorStream(true)
            with(builder.environment()) {
                clear()
                for (name in listOf("SystemRoot", "WINDIR", "ComSpec", "PATHEXT")) System.getenv(name)?.let { put(name, it) }
                put("PATH", File(node).parent)
                for (name in listOf("HOME", "USERPROFILE", "TEMP", "TMP", "TMPDIR", "APPDATA", "LOCALAPPDATA", "XDG_CONFIG_HOME", "XDG_CACHE_HOME")) put(name, home.path)
                put("DSH_HOME", File(home, "dsh").path)
            }
            val child = builder.start()
            process = child
            val invite = java.util.concurrent.CompletableFuture<WebInvite>()
            kotlin.concurrent.thread(isDaemon = true) {
                child.inputStream.bufferedReader().useLines { lines ->
                    for (line in lines) {
                        val url = line.split(' ').firstOrNull { it.startsWith("http://127.0.0.1:") && "?token=" in it } ?: continue
                        WebInvite.parse(url)?.let { invite.complete(it) }
                    }
                }
            }
            val parsed = invite.get(25, TimeUnit.SECONDS)
            runBlocking {
                val web = DshWeb.pair(parsed)
                val empty = buildJsonObject {}
                val login = web.storedLogin()
                val id = try {
                    check(web.list().isEmpty())
                    checkNotNull(web.dispatch("create", null, empty).id)
                } finally { web.close() }
                check(!login.contains(parsed.ticket))
                val restored = DshWeb.restore(parsed.root.toString(), login)
                try {
                    check(restored.list().single().id == id)
                    val page = restored.dispatch("read", id, empty)
                    check(page.cursor != null && page.messages.isEmpty() && !page.running)
                    assertEquals(page.cursor, restored.dispatch("status", id, empty).cursor)
                } finally { restored.close() }
            }
        } finally {
            process?.let { child ->
                child.destroy()
                if (!child.waitFor(3, TimeUnit.SECONDS)) child.destroyForcibly().waitFor(5, TimeUnit.SECONDS)
            }
            // A Windows native addon can remain mapped briefly after Node exits.
            for (attempt in 1..30) {
                if (home.deleteRecursively()) break
                Thread.sleep(100)
            }
            check(!home.exists()) { "Isolated CLI cleanup failed" }
        }
    }
}
