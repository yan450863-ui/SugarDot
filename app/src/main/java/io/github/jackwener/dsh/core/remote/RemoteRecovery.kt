package io.github.jackwener.dsh.core.remote

internal fun RemoteHost.canRestoreDsh() = desktopBridge &&
    !hostKey.isNullOrBlank() && !hostKeyFingerprint.isNullOrBlank()

// The project label is refreshed after connection. All connection settings must still match.
internal fun RemoteHost.matchesSelection(workspace: String?, stored: List<RemoteHost>) =
    id == workspace && canRestoreDsh() && stored.any { it.id == id && it.copy(lastProject = lastProject, keepAlive = keepAlive, relayEnabled = relayEnabled, coopTrusted = coopTrusted) == this }

internal fun RemoteException.Kind.transientLinkError() = when (this) {
    RemoteException.Kind.Offline, RemoteException.Kind.Dns, RemoteException.Kind.Timeout, RemoteException.Kind.RelayNetwork,
    RemoteException.Kind.Refused, RemoteException.Kind.Unreachable, RemoteException.Kind.Disconnected -> true
    else -> false
}

internal fun RemoteState.mayReconnect() = this !is RemoteState.Failed || error.kind.transientLinkError()

internal fun currentLoss(closed: Int, current: Int, expected: Int, live: Boolean) =
    live && closed == current && closed != expected

internal fun restoreTarget(last: String?, workspace: String?, hosts: List<RemoteHost>): String? =
    last?.takeIf { it == workspace && hosts.any { host -> host.id == it && host.canRestoreDsh() } }

internal fun recoveryAllowed(epoch: Long, current: Long, paused: Boolean, foreground: Boolean, state: RemoteState) =
    epoch == current && !paused && foreground && state.mayReconnect()
