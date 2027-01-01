package io.github.jackwener.dsh.core.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream

class RemoteLaunchTest {
    @Test fun phoneLabelIsNotThePairingIdentity() {
        assertEquals("Redmi K70", RemotePairing.phoneName("Redmi", "K70"))
        assertEquals("Redmi K70", RemotePairing.phoneName("REDMI", "Redmi K70"))
        assertEquals("Android", RemotePairing.phoneName(null, null))
        val code = RemotePairing("192.168.1.8", 2223, "sugardot-codex", "key1", "new")
        val saved = code.pairedHost("a", "sd-1234567890abcdef", "dummy", null).copy(host = "192.168.1.7")
        assertTrue(code.matches(saved))
        assertFalse(code.matches(saved.copy(hostKeyFingerprint = "key2")))
        assertFalse(code.matches(saved.copy(kind = RemoteKind.DshNext)))
    }

    @Test fun pairedScanRequiresTwoDistinctServicesOnOnePrivateHost() {
        val codex = """SugarDot/1 {"host":"192.168.2.9","port":2223,"user":"sugardot-codex","fingerprint":"SHA256:AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA","token":"TTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTT"}"""
        val dsh = codex.replace("2223", "2222").replace("-codex", "").replace("AAA", "BBB").replace("TTT", "UUU")
        fun scan(other: String) = RemotePairing.parseScan("SugarDotPair/1 " +
            kotlinx.serialization.json.JsonArray(listOf(codex, other).map { kotlinx.serialization.json.JsonPrimitive(it) }))
        assertEquals(listOf("Codex", "DSH NEXT"), scan(dsh).map { it.label })
        assertEquals("Codex", RemotePairing.parseScan(codex).single().label)
        val tools = codex.replace("2223", "2224").replace("-codex", "-work").replace("AAA", "CCC").replace("TTT", "VVV")
        assertTrue(scan(tools).last().workspaceTools)
        val combined = RemotePairing.parseScan("SugarDotPair/1 " +
            kotlinx.serialization.json.JsonArray(listOf(codex, dsh, tools).map { kotlinx.serialization.json.JsonPrimitive(it) }))
        assertEquals(listOf("Codex", "DSH NEXT"), combined.filterNot { it.workspaceTools }.map { it.label })
        for (bad in listOf(codex, dsh.replace("2.9", "2.8"), dsh.replace("2222", "2224"), dsh.replace("sugardot", "sugardot-files"))) {
            assertTrue(runCatching { scan(bad) }.isFailure)
        }
    }

    @Test fun `saved DSH pairing keeps its custom name and last project across address changes`() {
        val code = RemotePairing("192.168.1.2", 2223, "sugardot", "fingerprint", "temporary")
        val saved = code.pairedHost("id", "sd-0123456789abcdef", "key", null)
        assertEquals(RemoteKind.DshNext, saved.kind)
        assertEquals("DSH NEXT · 192.168.1.2", saved.displayName)
        assertFalse(saved.shareApiKey)
        assertTrue(saved.relayEnabled && saved.keepAlive)
        val renamed = saved.copy(name = "Studio", lastProject = "SugarDot", relayEnabled = false, keepAlive = false)
        val refreshed = RemotePairing("192.168.1.3", 2223, "sugardot", "fingerprint", "other")
            .pairedHost("id", "sd-0123456789abcdef", "key", renamed)
        assertEquals("Studio", refreshed.displayName)
        assertFalse(refreshed.relayEnabled)
        assertFalse(refreshed.keepAlive)
        assertEquals("SugarDot", refreshed.lastProject)
        assertEquals("192.168.1.3:2223", refreshed.endpoint)
        assertEquals(refreshed, kotlinx.serialization.json.Json.decodeFromString(RemoteHost.serializer(),
            kotlinx.serialization.json.Json.encodeToString(RemoteHost.serializer(), refreshed)))
    }

    @Test fun `retired pairing codes are rejected and DSH codes still parse`() {
        val code = """SugarDot/1 {"host":"192.168.1.2","port":2222,"user":"sugardot","fingerprint":"SHA256:${"A".repeat(43)}","token":"${"T".repeat(32)}"}"""
        assertEquals("DSH NEXT", RemotePairing.parse(code).label)
        val pairing = RemotePairing.parse(code.replace("sugardot", "sugardot-codex").replace("2222", "2223"))
        val host = pairing.pairedHost("codex-id", "sd-0123456789abcdef", "key", null)
        assertEquals("Codex · 192.168.1.2", host.displayName)
        assertTrue(host.available && host.desktopBridge && host.canRestoreDsh())
        assertFalse(host.shareApiKey)
        assertTrue(runCatching { RemotePairing.parse(code.replace("sugardot", "codex")) }.isFailure)
    }

    @Test fun `old paired hosts and manual SSH entries keep distinct labels`() {
        val old = RemoteHost("id", "DSH NEXT · pc", "pc", 2223, "sd-0123456789abcdef", shareApiKey = false, hostKeyFingerprint = "fingerprint")
        assertFalse(old.available)
        val retired = old.copy(name = "Studio", kind = RemoteKind.Codex, port = 2222)
        assertFalse(retired.available)
        assertTrue(old.copy(user = "user").available)
        val json = kotlinx.serialization.json.Json
        assertEquals(retired, json.decodeFromString(RemoteHost.serializer(), json.encodeToString(RemoteHost.serializer(), retired)))
        assertEquals(RemoteKind.Ssh, old.copy(user = "user").displayKind)
        assertEquals(RemoteKind.DshNext, old.copy(port = 2222).displayKind)
        assertEquals(RemoteKind.DshNext, old.copy(kind = RemoteKind.DshNext).displayKind)
        assertEquals("Studio", old.copy(name = "Studio").displayName)
    }

    @Test fun `the exec command carries no value and no quote a login shell could read differently`() {
        val cmd = RemoteLaunch.command
        assertTrue(cmd.startsWith("sh -c '") && cmd.endsWith("'"))
        val script = cmd.removePrefix("sh -c '").removeSuffix("'")
        assertFalse('\'' in script)
        assertFalse("\\\\" in script)
        assertTrue(script.contains("exec \"\$@\" --profile sdk"))
    }

    @Test fun `preamble is NAME=value lines ending with an empty line, launcher variables first`() {
        val p = RemoteLaunch.preamble("h1", " ~/proj ", "dsh", listOf("DEEPSEEK_API_KEY" to "sk-1", "FOO" to "a b"))
        assertEquals("DSH_REMOTE_ID=h1\nDSH_REMOTE_WORKDIR=~/proj\nDSH_REMOTE_CMD=dsh\nDEEPSEEK_API_KEY=sk-1\nFOO=a b\n\n", p)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `a value with a line break is refused, it would end the preamble`() {
        RemoteLaunch.preamble("h1", "", "dsh", listOf("X" to "a\nb"))
    }

    @Test fun `handshake skips a login banner and keeps the bytes after it`() {
        val bytes = "Welcome to Ubuntu\nlast login…\nDSH-REMOTE-OK /home/me/项目\n{\"jsonrpc\":\"2.0\"}\n".toByteArray()
        val input = ByteArrayInputStream(bytes)
        assertEquals(RemoteLaunch.Handshake.Ready("/home/me/项目"), RemoteLaunch.awaitHandshake(input))
        assertEquals("{\"jsonrpc\":\"2.0\"}\n", String(input.readBytes()))
    }

    @Test fun `failures and end of stream`() {
        assertEquals(RemoteLaunch.Handshake.Failed("nodsh", "dsh"), RemoteLaunch.awaitHandshake(ByteArrayInputStream("DSH-REMOTE-ERR nodsh dsh\n".toByteArray())))
        assertEquals(RemoteLaunch.Handshake.Failed("workdir", "/x y"), RemoteLaunch.parse("DSH-REMOTE-ERR workdir /x y"))
        assertNull(RemoteLaunch.awaitHandshake(ByteArrayInputStream("bash: dsh: command not found\n".toByteArray())))
    }

    @Test fun `environment text`() {
        val env = RemoteEnv.parse("# proxy\nexport HTTPS_PROXY=http://127.0.0.1:7890\n\nNAME = \"a b\"\nEMPTY=\n").getOrThrow()
        assertEquals(listOf("HTTPS_PROXY" to "http://127.0.0.1:7890", "NAME" to "a b", "EMPTY" to ""), env)
        assertTrue(RemoteEnv.parse("1BAD=x").isFailure)
        assertTrue(RemoteEnv.parse("no equals").isFailure)
    }

    @Test fun `addresses`() {
        assertTrue(RemoteAddress.valid("192.168.1.10"))
        assertTrue(RemoteAddress.valid("home.example.com"))
        assertTrue(RemoteAddress.valid("[fe80::1%wlan0]"))
        assertTrue(RemoteAddress.valid("2001:db8::1"))
        assertFalse(RemoteAddress.valid("ssh://host"))
        assertFalse(RemoteAddress.valid("a b"))
        assertFalse(RemoteAddress.valid(""))
        assertEquals("2001:db8::1", RemoteAddress.normalize("[2001:db8::1]"))
        assertEquals("[2001:db8::1]", RemoteAddress.display("2001:db8::1"))
        assertEquals("me@[2001:db8::1]:2222", RemoteHost("i", "n", "2001:db8::1", 2222, "me").address)
        assertEquals("me@nas", RemoteHost("i", "n", "nas", 22, "me").address)
    }

    @Test fun `SshTarget never prints its secrets`() {
        val t = SshTarget("h", 22, "me", password = "hunter2", privateKey = "KEY", passphrase = "pp")
        assertFalse(t.toString().contains("hunter2") || t.toString().contains("KEY") || t.toString().contains("pp"))
        val l = RemoteRuntime.Launch("i", "", "dsh", "p", "m", listOf("DEEPSEEK_API_KEY" to "sk-secret"))
        assertFalse(l.toString().contains("sk-secret"))
    }
}
