package io.github.jackwener.dsh.feature.settings

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import io.github.jackwener.dsh.core.platform.DeviceShell
import io.github.jackwener.dsh.core.platform.ShellAccess
import io.github.jackwener.dsh.core.platform.ShellState
import io.github.jackwener.dsh.core.platform.ShizukuShell
import io.github.jackwener.dsh.core.platform.adb.LocalAdb
import io.github.jackwener.dsh.core.platform.adb.AdbMdns
import io.github.jackwener.dsh.core.platform.adb.AdbNotPairedException
import io.github.jackwener.dsh.core.platform.adb.AdbPairingException
import io.github.jackwener.dsh.core.platform.adb.AdbPairingNotifier
import io.github.jackwener.dsh.core.platform.adb.LocalAdbState
import io.github.jackwener.dsh.core.platform.adb.NoPortException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.InetAddress

/** #71: what the ADB channel's card and the model are told for each state and failure. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36])
class LocalAdbStateTest {
    private val app: Application = ApplicationProvider.getApplicationContext()

    @Test fun enabledPairingNeverBorrowsAnotherChannelsReadiness() {
        val removed = LocalAdbState.failed(AdbNotPairedException("revoked"))
        assertTrue(removed.needsPairing)
        assertTrue(LocalAdbState.NotPaired.needsPairing)
        assertFalse(LocalAdbState.Off.needsPairing)
        for (state in listOf(removed, LocalAdbState.Connecting, LocalAdbState.failed(NoPortException("off")),
            LocalAdbState.failed(java.io.IOException("failed")))) {
            assertFalse(state.shellReady(true))
        }
        assertTrue(LocalAdbState.Ready(2000).shellReady(false))
        assertTrue(LocalAdbState.Off.shellReady(true))
        assertTrue(LocalAdbState.NotPaired.shellReady(true))
        assertFalse(LocalAdbState.NotPaired.shellReady(false))
    }

    @Test fun missingShizukuExplainsWirelessPairing() {
        val shell = DeviceShell(ShizukuShell(app, ShellAccess(app)), LocalAdb(app))
        assertEquals(ShellState.NotInstalled, shell.access.state.value)
        assertEquals(LocalAdbState.NotPaired, shell.adb.state.value)
        assertTrue(shell.reason().contains("wireless debugging"))
        assertFalse(shell.reason().contains("Shizuku"))
    }

    @Test fun connectFailuresMapToWhatTheUserCanDo() {
        assertEquals(LocalAdbState.Issue.PairingRemoved, (LocalAdbState.failed(AdbNotPairedException("rejected")) as LocalAdbState.Unreachable).issue)
        assertEquals(LocalAdbState.Issue.WirelessDebuggingOff, (LocalAdbState.failed(NoPortException("none")) as LocalAdbState.Unreachable).issue)
        assertEquals(LocalAdbState.Issue.WirelessDebuggingOff, (LocalAdbState.failed(java.net.ConnectException("refused")) as LocalAdbState.Unreachable).issue)
        assertEquals(LocalAdbState.Issue.Failed, (LocalAdbState.failed(java.io.IOException("x")) as LocalAdbState.Unreachable).issue)
    }

    @Test fun onlyAWorkingChannelIsReadyAndOnlySetUpOnesCount() {
        assertTrue(LocalAdbState.Ready(2000).ready)
        assertTrue(LocalAdbState.failed(NoPortException("none")).pairedOn)
        assertFalse(LocalAdbState.NotPaired.pairedOn)
        assertFalse(LocalAdbState.Off.pairedOn)
        assertFalse(LocalAdbState.Unsupported.ready)
    }

    @Test fun foregroundOnlyResumesAPairedEnabledTransport() {
        assertTrue(LocalAdbState.Connecting.resumeOnStart)
        assertFalse(LocalAdbState.Connecting.ready)
        assertTrue(LocalAdbState.failed(NoPortException("wifi off")).resumeOnStart)
        assertFalse(LocalAdbState.failed(AdbNotPairedException("removed")).resumeOnStart)
        assertFalse(LocalAdbState.Off.resumeOnStart)
        assertFalse(LocalAdbState.NotPaired.resumeOnStart)
        assertFalse(LocalAdbState.Unsupported.resumeOnStart)
        assertFalse(LocalAdbState.Ready(2000).resumeOnStart)
    }

    @Test fun labelsAreDistinctAndTheReadyOneNamesTheUid() {
        val states = listOf(LocalAdbState.Unsupported, LocalAdbState.NotPaired, LocalAdbState.Off, LocalAdbState.Connecting,
            LocalAdbState.Ready(2000), LocalAdbState.failed(NoPortException("")), LocalAdbState.failed(AdbNotPairedException("")),
            LocalAdbState.failed(java.io.IOException("")))
        val labels = states.map { localAdbStateLabel(app, it) }
        assertEquals(labels.size, labels.toSet().size)
        assertTrue(localAdbStateLabel(app, LocalAdbState.Ready(2000)).contains("2000"))
        val reasons = states.map { it.reason }
        assertEquals(reasons.size, reasons.toSet().size)
        val failures = AdbPairingException.Kind.entries.map { AdbPairingNotifier.failureText(app, it) }
        assertEquals(failures.size, failures.toSet().size)
    }

    @Test fun onlyThisPhonesOwnAddressesCountAsLocal() {
        assertTrue(AdbMdns.isLocal(InetAddress.getLoopbackAddress()))
        assertFalse(AdbMdns.isLocal(InetAddress.getByName("203.0.113.7")))
    }
}
