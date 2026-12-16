package jp.ydog.kelpi.session

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class FakeSessionClient(
    options: List<SessionOption>,
) : SessionClient {
    private val mutableSessions = MutableStateFlow(options)
    override val sessions: StateFlow<List<SessionOption>> = mutableSessions.asStateFlow()
    private val mutableRun = MutableStateFlow<ChatRun?>(null)
    override val currentRun: StateFlow<ChatRun?> = mutableRun.asStateFlow()
    private val sent = mutableSetOf<RequestId>()
    private val mutableSubmitted = mutableListOf<Pair<RequestId, String>>()

    var nextOutcome: SendOutcome = SendOutcome.Accepted
    val submitted: List<Pair<RequestId, String>> get() = mutableSubmitted.toList()

    override suspend fun send(
        session: LiveSession,
        request: RequestId,
        text: String,
    ): SendOutcome {
        if (sessions.value.none { it.chat == session }) return SendOutcome.Stale
        if (!sent.add(request)) return SendOutcome.Rejected("duplicate request")
        val result = nextOutcome
        if (result == SendOutcome.Accepted || result == SendOutcome.Unknown) {
            mutableSubmitted.add(request to text)
            if (result == SendOutcome.Accepted) updateRun(ChatRun.Receiving(session, request, ChatText("")))
        }
        return result
    }

    override suspend fun reconnect() = Unit

    fun updateSessions(options: List<SessionOption>) {
        mutableSessions.value = options
    }

    fun updateRun(run: ChatRun) {
        mutableRun.value = run
    }
}
