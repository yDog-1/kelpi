package jp.ydog.kelpi.session

import java.util.concurrent.ConcurrentHashMap

internal data class PiTurnCheckpoint(
    val run: ChatRun.Interrupted,
    val token: String,
    val stage: Stage = Stage.DraftPending,
) {
    enum class Stage { DraftPending, DraftHandled, SettledDraftPending }
}

/** Kept only for the lifetime of one explicitly opened connection. */
internal class PiTurnCheckpoints {
    private val turns = ConcurrentHashMap<ChatSessionKey, PiTurnCheckpoint>()

    operator fun get(key: ChatSessionKey): PiTurnCheckpoint? = turns[key]

    fun start(
        session: LiveSession,
        request: RequestId,
        token: String,
    ) {
        turns[session.key] = PiTurnCheckpoint(ChatRun.Interrupted(session, request, ChatText("")), token)
    }

    fun recordText(
        key: ChatSessionKey,
        text: ChatText,
    ) {
        turns.computeIfPresent(key) { _, turn -> turn.copy(run = turn.run.copy(text = text)) }
    }

    fun settle(key: ChatSessionKey) {
        turns.computeIfPresent(key) { _, turn ->
            if (turn.stage == PiTurnCheckpoint.Stage.DraftHandled) null else turn.copy(stage = PiTurnCheckpoint.Stage.SettledDraftPending)
        }
    }

    fun draftHandled(
        key: ChatSessionKey,
        request: RequestId,
    ) {
        turns.computeIfPresent(key) { _, turn ->
            when {
                turn.run.request != request -> turn
                turn.stage == PiTurnCheckpoint.Stage.SettledDraftPending -> null
                else -> turn.copy(stage = PiTurnCheckpoint.Stage.DraftHandled)
            }
        }
    }

    fun forget(key: ChatSessionKey) {
        turns.remove(key)
    }
}
