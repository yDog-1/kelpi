package jp.ydog.kelpi

import jp.ydog.kelpi.session.ForegroundConnection.Status
import jp.ydog.kelpi.transport.HostTrustFailure.Reason
import org.junit.Assert.assertEquals
import org.junit.Test

class LauncherControlsTest {
    @Test
    fun disconnectedHostRequiresExplicitConnect() {
        assertEquals(LauncherControls(true, false, false, false), controls(Status.DISCONNECTED))
        assertEquals(LauncherControls(true, false, false, false), controls(Status.FAILED))
    }

    @Test
    fun disconnectRemainsAvailableWhileConnectingOrReconnecting() {
        assertEquals(LauncherControls(false, true, false, false), controls(Status.CONNECTING))
        assertEquals(LauncherControls(false, true, false, false), controls(Status.RECONNECTING))
    }

    @Test
    fun readyRequiresRegisteredBindingBeforeShowingConnectedContent() {
        assertEquals(LauncherControls(false, true, false, false), controls(Status.READY))
        assertEquals(LauncherControls(false, true, false, true), controls(Status.READY, binding = true))
    }

    @Test
    fun trustFailuresHideConnectedContentAndOfferOnlySamePinRefresh() {
        for (reason in Reason.entries) {
            assertEquals(
                LauncherControls(false, true, true, false),
                controls(Status.READY, binding = true, trust = reason),
            )
            assertEquals(LauncherControls(false, true, true, false), controls(Status.READY, trust = reason))
            assertEquals(LauncherControls(false, true, false, false), controls(Status.CONNECTING, trust = reason))
        }
    }

    @Test
    fun removalBlocksNewConnectionAndConnectedContent() {
        assertEquals(LauncherControls(false, false, false, false, remove = false), controls(Status.DISCONNECTED, removing = true))
        assertEquals(LauncherControls(false, false, false, false, remove = false), controls(Status.READY, binding = true, removing = true))
        assertEquals(LauncherControls(false, false, false, false, remove = false), controls(Status.READY, binding = true, busy = true))
    }

    private fun controls(
        status: Status,
        busy: Boolean = false,
        removing: Boolean = false,
        binding: Boolean = false,
        trust: Reason? = null,
    ) = launcherControls(status, busy, removing, binding, trust)
}
