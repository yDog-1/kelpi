package jp.ydog.kelpi

import jp.ydog.kelpi.hoststorage.SavedHostOwner.ProfileSummary
import jp.ydog.kelpi.hoststorage.StructuredTerminalAddress
import jp.ydog.kelpi.session.ForegroundConnection.Status
import jp.ydog.kelpi.transport.HostTrustFailure.Reason
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.UUID

class LauncherControlsTest {
    @Test
    fun disconnectedHostRequiresExplicitConnect() {
        assertEquals(LauncherControls(true, false, false, false), controls(Status.DISCONNECTED))
        assertEquals(LauncherControls(true, false, false, false), controls(Status.FAILED))
        assertEquals(LauncherControls(false, false, false, false), controls(Status.CONNECTING))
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
            assertEquals(LauncherControls(false, false, false, false), controls(Status.CONNECTING, trust = reason))
        }
    }

    @Test
    fun removalBlocksNewConnectionAndConnectedContent() {
        assertEquals(LauncherControls(false, false, false, false, remove = false), controls(Status.DISCONNECTED, removing = true))
        assertEquals(LauncherControls(false, false, false, false, remove = false), controls(Status.READY, binding = true, removing = true))
        assertEquals(LauncherControls(false, false, false, false, remove = false), controls(Status.READY, binding = true, busy = true))
    }

    @Test
    fun savedHostWithoutAnAddressOffersRemovalButNoConnectionInRendererOffBuild() {
        for (status in Status.entries) {
            assertEquals(
                LauncherControls(false, false, false, false, unavailable = true),
                controls(status, binding = true, trust = Reason.CHANGED, hasTerminalRenderer = false),
            )
        }
        assertEquals(
            LauncherControls(false, false, false, false, unavailable = true, remove = false),
            controls(Status.DISCONNECTED, busy = true, hasTerminalRenderer = false),
        )
    }

    @Test
    fun missingProfileIsNotAnUnavailableSavedHost() {
        val controls = controls(Status.DISCONNECTED, hasTerminalRenderer = false, profile = null)
        assertEquals(false, controls.unavailable)
    }

    @Test
    fun savedHostWithoutAnAddressCanConnectAndShowTerminalInRendererOnBuild() {
        assertEquals(LauncherControls(true, false, false, false), controls(Status.DISCONNECTED, hasTerminalRenderer = true))
        assertEquals(LauncherControls(false, true, false, true), controls(Status.READY, binding = true, hasTerminalRenderer = true))
    }

    @Test
    fun savedStructuredHostCanConnectAndShowChatInRendererOffBuild() {
        val profile = legacyProfile.copy(structuredTerminal = StructuredTerminalAddress("box/t1"))
        assertEquals(
            LauncherControls(true, false, false, false),
            controls(Status.DISCONNECTED, hasTerminalRenderer = false, profile = profile),
        )
        assertEquals(
            LauncherControls(false, true, false, true),
            controls(Status.READY, binding = true, hasTerminalRenderer = false, profile = profile),
        )
    }

    private val legacyProfile = ProfileSummary(UUID.randomUUID(), "box.example", 22, "alice", "SHA256:example", null)

    private fun controls(
        status: Status,
        busy: Boolean = false,
        removing: Boolean = false,
        binding: Boolean = false,
        trust: Reason? = null,
        hasTerminalRenderer: Boolean = true,
        profile: ProfileSummary? = legacyProfile,
    ) = launcherControls(status, busy, removing, binding, trust, hasTerminalRenderer, profile)
}
