package jp.ydog.kelpi

import jp.ydog.kelpi.session.ForegroundConnection
import jp.ydog.kelpi.transport.HostTrustFailure

internal data class LauncherControls(
    val connect: Boolean,
    val disconnect: Boolean,
    val refreshTrust: Boolean,
    val showConnected: Boolean,
    val remove: Boolean = true,
)

internal fun launcherControls(
    status: ForegroundConnection.Status,
    busy: Boolean,
    removalPending: Boolean,
    hasBinding: Boolean,
    trustFailure: HostTrustFailure.Reason?,
): LauncherControls {
    val ready = status == ForegroundConnection.Status.READY
    val idle = !busy && !removalPending
    val available = idle
    val connecting = status == ForegroundConnection.Status.CONNECTING || status == ForegroundConnection.Status.RECONNECTING
    return LauncherControls(
        connect = available && (status == ForegroundConnection.Status.DISCONNECTED || status == ForegroundConnection.Status.FAILED),
        disconnect = available && (ready || connecting),
        refreshTrust = available && ready && trustFailure != null,
        showConnected = available && ready && hasBinding && trustFailure == null,
        remove = idle,
    )
}
