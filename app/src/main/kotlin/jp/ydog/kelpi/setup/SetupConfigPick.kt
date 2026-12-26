package jp.ydog.kelpi.setup

import java.util.UUID

internal class SetupConfigPick private constructor(
    val draft: SetupDraft,
) {
    val id = UUID.randomUUID().toString()

    fun clear() {
        if (pending === this) pending = null
    }

    companion object {
        private var pending: SetupConfigPick? = null

        fun start(draft: SetupDraft): SetupConfigPick = SetupConfigPick(draft).also { pending = it }

        fun restore(id: String?): SetupConfigPick? = pending?.takeIf { it.id == id }.also { pending = it }
    }
}
