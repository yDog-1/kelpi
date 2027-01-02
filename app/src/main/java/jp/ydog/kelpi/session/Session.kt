package jp.ydog.kelpi.session

import jp.ydog.herdr.kt.compat.herdrapp.LayoutSnapshot
import jp.ydog.kelpi.chat.PaneRoute
import jp.ydog.kelpi.history.HistoryCursor
import jp.ydog.kelpi.history.HistoryDirection
import jp.ydog.kelpi.history.LiveHistoryResult
import jp.ydog.kelpi.terminal.TerminalImage
import jp.ydog.kelpi.terminal.TerminalImageResult
import jp.ydog.kelpi.transport.HostTrustFailure
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

@JvmInline
value class TerminalId(
    val value: String,
)

@JvmInline
value class PiSessionId(
    val value: String,
)

@JvmInline
value class BranchLeafId(
    val value: String,
)

@JvmInline
value class RequestId(
    val value: String,
)

data class TerminalTarget(
    val id: TerminalId,
)

data class PiProcess(
    val pid: Int,
    val startTicks: String,
)

data class LiveSession(
    val terminal: TerminalTarget,
    val process: PiProcess,
    val session: PiSessionId,
    val leaf: BranchLeafId?,
) {
    val key: ChatSessionKey get() = ChatSessionKey(terminal, process, session)
}

data class ChatSessionKey(
    val terminal: TerminalTarget,
    val process: PiProcess,
    val session: PiSessionId,
)

enum class ChatUnavailableReason { CHECKING, VERIFICATION_UNAVAILABLE, EXTENSION_OR_FORWARDING, INVALID_BINDING, AMBIGUOUS, REMOTE_MACHINE }

enum class PiActivity { NeedsInput, Done, Working, Idle, Unknown }

data class SessionOption(
    val terminal: TerminalTarget,
    val chat: LiveSession?,
    val chatUnavailableReason: ChatUnavailableReason? = null,
    val coreWorking: Boolean = false,
    val unverifiedChatKey: ChatSessionKey? = null,
    val piActivity: PiActivity? = null,
)

sealed interface SendOutcome {
    data object Accepted : SendOutcome

    data object Unknown : SendOutcome

    data object NotAdmitted : SendOutcome

    data object Stale : SendOutcome

    data class Rejected(
        val reason: String,
    ) : SendOutcome
}

@JvmInline
value class ChatText(
    val value: String,
) {
    init {
        require(value.length <= 65_536)
    }
}

enum class TextCompleteness { Complete, Truncated, Unknown }

sealed interface ChatRun {
    val session: LiveSession
    val request: RequestId
    val text: ChatText

    data class Receiving(
        override val session: LiveSession,
        override val request: RequestId,
        override val text: ChatText,
    ) : ChatRun

    data class Settled(
        override val session: LiveSession,
        override val request: RequestId,
        override val text: ChatText,
        val completeness: TextCompleteness,
    ) : ChatRun

    data class Interrupted(
        override val session: LiveSession,
        override val request: RequestId,
        override val text: ChatText,
    ) : ChatRun
}

/** Current means the latest completed layout read succeeded, not that membership is unchanged since that read. */
data class LayoutState(
    val snapshot: LayoutSnapshot? = null,
    val current: Boolean = false,
)

internal enum class InventoryFreshness { UNKNOWN, STALE, CURRENT }

private val noLayout = MutableStateFlow(LayoutState())
private val currentInventory = MutableStateFlow(InventoryFreshness.CURRENT)

internal data class ImageRoute(
    val session: LiveSession,
    val spaceId: String?,
    val pane: PaneRoute?,
)

internal interface SessionClient {
    val layout: StateFlow<LayoutState> get() = noLayout
    val inventoryFreshness: StateFlow<InventoryFreshness> get() = currentInventory
    val sessions: StateFlow<List<SessionOption>>
    val runs: StateFlow<Map<ChatSessionKey, ChatRun>>

    suspend fun history(
        session: LiveSession,
        cursor: HistoryCursor? = null,
        direction: HistoryDirection = HistoryDirection.Newer,
    ): LiveHistoryResult = LiveHistoryResult.Unsupported

    /** @throws HostTrustFailure if SSH rejects the host key before Pi accepts the prompt. */
    suspend fun send(
        session: LiveSession,
        request: RequestId,
        text: String,
    ): SendOutcome

    /** Send only after checking current Herdr App membership. Clients without layout support fail closed. */
    suspend fun sendInSpace(
        spaceId: String,
        session: LiveSession,
        request: RequestId,
        text: String,
    ): SendOutcome = SendOutcome.Stale

    suspend fun supportsImage(route: ImageRoute): Boolean = false

    suspend fun sendImage(
        route: ImageRoute,
        image: TerminalImage,
        caption: String,
        admit: () -> Boolean,
    ): TerminalImageResult = TerminalImageResult.NotSent

    /**
     * Check the interrupted run for this process and session without resending the prompt.
     * Publish any recovered result to [runs] before returning.
     * @throws HostTrustFailure if SSH rejects the status channel. The interrupted run remains unconfirmed.
     */
    suspend fun reconnect(session: LiveSession)
}
