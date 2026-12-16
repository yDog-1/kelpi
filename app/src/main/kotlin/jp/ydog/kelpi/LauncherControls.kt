package jp.ydog.kelpi

import jp.ydog.kelpi.hoststorage.SavedHostOwner
import jp.ydog.kelpi.session.ForegroundConnection
import jp.ydog.kelpi.transport.HostTrustFailure

internal data class LauncherControls(
    val connect: Boolean,
    val disconnect: Boolean,
    val refreshTrust: Boolean,
    val showConnected: Boolean,
    val unavailable: Boolean = false,
    val remove: Boolean = true,
)

internal fun launcherControls(
    status: ForegroundConnection.Status,
    busy: Boolean,
    removalPending: Boolean,
    hasBinding: Boolean,
    trustFailure: HostTrustFailure.Reason?,
    hasTerminalRenderer: Boolean,
    profile: SavedHostOwner.ProfileSummary?,
): LauncherControls {
    val ready = status == ForegroundConnection.Status.READY
    val unavailable = !hasTerminalRenderer && profile != null && profile.structuredTerminal == null
    val idle = !busy && !removalPending
    val available = idle && !unavailable
    return LauncherControls(
        connect = available && (status == ForegroundConnection.Status.DISCONNECTED || status == ForegroundConnection.Status.FAILED),
        disconnect = available && ready,
        refreshTrust = available && ready && trustFailure != null,
        showConnected = available && ready && hasBinding && trustFailure == null,
        unavailable = unavailable,
        remove = idle,
    )
}
