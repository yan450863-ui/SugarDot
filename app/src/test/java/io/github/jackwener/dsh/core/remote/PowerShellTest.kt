package io.github.jackwener.dsh.core.remote

import org.apache.sshd.server.SshServer
import org.apache.sshd.server.keyprovider.SimpleGeneratorHostKeyProvider
import org.apache.sshd.server.shell.ProcessShellFactory
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.UUID

class PowerShellTest {
    @Test(timeout = 45000) fun realWindowsSession() {
        assumeTrue(System.getProperty("os.name").startsWith("Windows"))
        val secret = UUID.randomUUID().toString()
        val server = SshServer.setUpDefaultServer().apply {
            host = "127.0.0.1"
            port = 0
            keyPairProvider = SimpleGeneratorHostKeyProvider().apply { algorithm = "RSA" }
            setPasswordAuthenticator { user, pass, _ -> user == "local" && pass == secret }
            setCommandFactory { channel, command ->
                check(command == "powershell.exe -NoLogo -NoProfile -NonInteractive -Command -")
                ProcessShellFactory(command, command.split(" ")).createShell(channel)
            }
            start()
        }
        try {
            val target = SshTarget("127.0.0.1", server.port, "local", password = secret)
            val error = runCatching { SshConnection.powerShell(target).close() }.exceptionOrNull() as RemoteException
            assertEquals(RemoteException.Kind.HostKeyUnknown, error.kind)
            val trusted = target.copy(trustedHostKey = error.presentedKey!!)
            val connection = SshConnection.powerShell(trusted)
            connection.use {
                val reader = it.stdout.bufferedReader()
                fun send(s: String) {
                    connection.sendPowerShell(s)
                }
                send("Set-Location ([IO.Path]::GetTempPath()); \$value = 40; Write-Output 'ready'")
                assertEquals("ready", reader.readLine())
                send("Write-Output (\$value + 2); Write-Output ((Get-Location).Path -eq [IO.Path]::GetTempPath().TrimEnd('\\'))")
                assertEquals("42", reader.readLine())
                assertEquals("True", reader.readLine())
                send("Write-Output '中文'")
                assertEquals("中文", reader.readLine())
                send("Join-Path (Get-Location) '中文目录' | Split-Path -Leaf")
                assertEquals("中文目录", reader.readLine())
                send("Write-Error 'terminal-error'; Write-Output 'after-error'")
                val errors = reader.lineSequence().takeWhile { line -> line != "after-error" }.joinToString()
                assertTrue(errors, errors.contains("terminal-error"))
            }
            assertFalse(connection.isOpen)
        } finally { server.stop(true) }
    }
}

