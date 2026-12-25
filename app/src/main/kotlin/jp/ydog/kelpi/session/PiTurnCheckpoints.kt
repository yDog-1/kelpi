package jp.ydog.kelpi.session

import java.util.concurrent.ConcurrentHashMap

internal sealed interface PiTurnCheckpoint {
    val run: ChatRun
    val draftHandled: Boolean

    data class Interrupted(
        override val run: ChatRun.Interrupted,
        val token: String,
        override val draftHandled: Boolean = false,
    ) : PiTurnCheckpoint

    data class Settled(
        override val run: ChatRun.Settled,
        override val draftHandled: Boolean,
    ) : PiTurnCheckpoint
}

/** Keeps the latest turn per Pi only for the lifetime of one explicitly opened connection. */
internal class PiTurnCheckpoints {
    private val turns = ConcurrentHashMap<ChatSessionKey, PiTurnCheckpoint>()

    operator fun get(key: ChatSessionKey): PiTurnCheckpoint? = turns[key]

    fun start(
        session: LiveSession,
        request: RequestId,
        token: String,
    ): PiTurnCheckpoint.Settled? =
        turns.put(
            session.key,
            PiTurnCheckpoint.Interrupted(ChatRun.Interrupted(session, request, ChatText("")), token),
        ) as? PiTurnCheckpoint.Settled

    fun rollbackUnsent(
        key: ChatSessionKey,
        token: String,
        previous: PiTurnCheckpoint.Settled?,
    ) {
        turns.computeIfPresent(key) { _, turn ->
            if (turn is PiTurnCheckpoint.Interrupted && turn.token == token) previous else turn
        }
    }

    fun recordText(
        key: ChatSessionKey,
        text: ChatText,
    ) {
        turns.computeIfPresent(key) { _, turn ->
            when (turn) {
                is PiTurnCheckpoint.Interrupted -> turn.copy(run = turn.run.copy(text = text))
                is PiTurnCheckpoint.Settled -> turn
            }
        }
    }

    fun settle(run: ChatRun.Settled) {
        turns.computeIfPresent(run.session.key) { _, turn ->
            if (turn.run.request == run.request) PiTurnCheckpoint.Settled(run, turn.draftHandled) else turn
        }
    }

    fun draftHandled(
        key: ChatSessionKey,
        request: RequestId,
    ) {
        turns.computeIfPresent(key) { _, turn ->
            if (turn.run.request != request) return@computeIfPresent turn
            when (turn) {
                is PiTurnCheckpoint.Interrupted -> turn.copy(draftHandled = true)
                is PiTurnCheckpoint.Settled -> turn.copy(draftHandled = true)
            }
        }
    }

    fun forget(key: ChatSessionKey) {
        turns.remove(key)
    }

    fun forgetSettled(
        key: ChatSessionKey,
        request: RequestId,
    ) {
        turns.computeIfPresent(key) { _, turn ->
            if (turn is PiTurnCheckpoint.Settled && turn.run.request == request) null else turn
        }
    }
}
