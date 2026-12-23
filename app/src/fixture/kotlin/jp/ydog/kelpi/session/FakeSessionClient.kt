package jp.ydog.kelpi.session

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class FakeSessionClient(
    options: List<SessionOption>,
) : SessionClient {
    private val mutableSessions = MutableStateFlow(options)
    override val sessions: StateFlow<List<SessionOption>> = mutableSessions.asStateFlow()
    private val mutableRuns = MutableStateFlow<Map<ChatSessionKey, ChatRun>>(emptyMap())
    override val runs = mutableRuns.asStateFlow()
    private val sent = mutableSetOf<RequestId>()

    internal data class Submission(
        val session: LiveSession,
        val request: RequestId,
        val text: String,
    )

    private val mutableSubmitted = mutableListOf<Submission>()

    var nextOutcome: SendOutcome = SendOutcome.Accepted
    val submitted: List<Pair<RequestId, String>> get() = mutableSubmitted.map { it.request to it.text }
    internal val lastSubmission: Submission? get() = mutableSubmitted.lastOrNull()

    override suspend fun send(
        session: LiveSession,
        request: RequestId,
        text: String,
    ): SendOutcome {
        if (sessions.value.none { it.chat == session }) return SendOutcome.Stale
        if (!sent.add(request)) return SendOutcome.Rejected("duplicate request")
        val result = nextOutcome
        if (result == SendOutcome.Accepted || result == SendOutcome.Unknown) {
            mutableSubmitted.add(Submission(session, request, text))
            if (result == SendOutcome.Accepted) updateRun(ChatRun.Receiving(session, request, ChatText("")))
        }
        return result
    }

    override suspend fun reconnect(session: LiveSession) = Unit

    fun updateSessions(options: List<SessionOption>) {
        mutableSessions.value = options
    }

    fun updateRun(run: ChatRun) {
        mutableRuns.value += run.session.key to run
        if (run is ChatRun.Settled) {
            val cursor = run.session.copy(leaf = BranchLeafId("fixture-settled:${run.request.value}"))
            mutableSessions.value = mutableSessions.value.map { if (it.chat == run.session) it.copy(chat = cursor) else it }
        }
    }
}
