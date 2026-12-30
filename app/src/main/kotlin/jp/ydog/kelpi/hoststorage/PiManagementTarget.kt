package jp.ydog.kelpi.hoststorage

import jp.ydog.kelpi.chat.ChatViewState
import jp.ydog.kelpi.session.ChatSessionKey
import jp.ydog.kelpi.session.ForegroundConnection

/** An observation belongs to one connection lease and one selection, not just to a Pi PID/session. */
internal data class PiManagementTarget(
    val connection: ForegroundConnection.Live,
    val session: ChatSessionKey,
    val selectionEpoch: Long,
) {
    fun isCurrent(): Boolean = connection.piManagementTarget() == this
}

internal fun ForegroundConnection.Live.piManagementTarget(view: ChatViewState = chat.state.value): PiManagementTarget? {
    if (terminal == null || view.trustFailure != null) return null
    val key = view.option?.chat?.key ?: return null
    return PiManagementTarget(this, key, view.selectionEpoch)
}
