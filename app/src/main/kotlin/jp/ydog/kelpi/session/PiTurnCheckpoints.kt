package jp.ydog.kelpi.session

import java.util.concurrent.ConcurrentHashMap

internal data class PiTurnCheckpoint(
    val run: ChatRun,
    val token: String,
    val draftPending: Boolean = true,
)

/** Kept only for the lifetime of one explicitly opened connection. */
internal class PiTurnCheckpoints {
    private val turns = ConcurrentHashMap<ChatSessionKey, PiTurnCheckpoint>()

    operator fun get(key: ChatSessionKey): PiTurnCheckpoint? = turns[key]

    fun start(
        session: LiveSession,
        request: RequestId,
        token: String,
    ): PiTurnCheckpoint? = turns.put(session.key, PiTurnCheckpoint(ChatRun.Interrupted(session, request, ChatText("")), token))

    fun recordText(
        key: ChatSessionKey,
        text: ChatText,
    ) {
        turns.computeIfPresent(key) { _, turn ->
            val run = turn.run as? ChatRun.Interrupted
            if (run == null) turn else turn.copy(run = run.copy(text = text))
        }
    }

    fun settle(run: ChatRun.Settled) {
        turns.computeIfPresent(run.session.key) { _, turn ->
            if (turn.run.request == run.request) turn.copy(run = run) else turn
        }
    }

    fun draftHandled(
        key: ChatSessionKey,
        request: RequestId,
    ) {
        turns.computeIfPresent(key) { _, turn ->
            if (turn.run.request == request) turn.copy(draftPending = false) else turn
        }
    }

    fun retainSettled(keep: (ChatSessionKey, RequestId) -> Boolean) {
        for (key in turns.keys) {
            turns.computeIfPresent(key) { _, turn ->
                turn.takeUnless { it.run is ChatRun.Settled && !keep(key, it.run.request) }
            }
        }
    }

    fun rejectUntrusted(
        key: ChatSessionKey,
        request: RequestId,
        previous: PiTurnCheckpoint?,
    ) {
        turns.computeIfPresent(key) { _, turn ->
            if (turn.run.request == request) previous else turn
        }
    }

    fun forget(key: ChatSessionKey) {
        turns.remove(key)
    }
}
