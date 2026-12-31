package io.github.jackwener.dsh.core.platform

import io.github.jackwener.dsh.core.platform.adb.LocalAdb
import io.github.jackwener.dsh.core.platform.adb.LocalAdbState
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import javax.inject.Inject
import javax.inject.Singleton

/** The same user-authorized shell transport for commands, background displays and files. */
@Singleton
class DeviceShell @Inject constructor(val shizuku: ShizukuShell, val adb: LocalAdb) {
    val access: ShellAccess get() = shizuku.access

    // An enabled wireless pairing owns the route, even while reconnecting.
    val readyFlow: Flow<Boolean> = combine(access.state, adb.state) { s, a -> a.shellReady(s.ready) }

    suspend fun channel(): String? = when {
        adb.ensureConnected() -> "ADB"
        adb.state.value.pairedOn -> null
        shizuku.available -> "Shizuku"
        else -> null
    }

    suspend fun service(): IShellService = when (channel()) {
        "ADB" -> adb.shellService()
        "Shizuku" -> shizuku.service()
        else -> throw ShellUnavailableException(access.state.value)
    }

    internal fun owns(service: IShellService): Boolean = if (adb.state.value.pairedOn) {
        adb.owns(service)
    } else access.state.value.ready && shizuku.owns(service)

    suspend fun available(): Boolean = channel() != null

    suspend fun exec(cmd: String, timeoutMs: Long = 30_000): ShellResult = when (channel()) {
        "ADB" -> adb.exec(cmd, timeoutMs)
        "Shizuku" -> shizuku.exec(cmd, timeoutMs)
        else -> throw ShellUnavailableException(access.state.value)
    }

    fun reason(): String {
        val a = adb.state.value
        val s = access.state.value
        return when {
            a == LocalAdbState.Unsupported -> s.reason
            a.ready -> adb.serviceFailure.value ?: a.reason
            a.pairedOn || s == ShellState.NotInstalled -> a.reason
            else -> "${a.reason}. Optional alternative: ${s.reason}"
        }
    }
}
