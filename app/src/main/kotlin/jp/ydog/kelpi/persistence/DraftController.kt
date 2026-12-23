package jp.ydog.kelpi.persistence

import jp.ydog.kelpi.session.PiSessionId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

internal const val DRAFT_MAX_LENGTH = 65_536

val draftIoDispatcher = Dispatchers.IO.limitedParallelism(1)

interface DraftPersistence {
    fun read(session: PiSessionId): String?

    fun write(
        session: PiSessionId,
        text: String,
    )

    fun clear(session: PiSessionId)

    fun clearAll()
}

class StoredDraftPersistence(
    private val store: DraftStore,
    private val host: HostProfileId,
) : DraftPersistence {
    override fun read(session: PiSessionId): String? = store.draft(DraftKey(host, session))

    override fun write(
        session: PiSessionId,
        text: String,
    ) = store.saveDraft(DraftKey(host, session), text)

    override fun clear(session: PiSessionId) = store.clearDraft(DraftKey(host, session))

    override fun clearAll() = store.clearHostDrafts(host)
}

class InMemoryDraftPersistence : DraftPersistence {
    private val values = mutableMapOf<PiSessionId, String>()

    @Synchronized
    override fun read(session: PiSessionId): String? = values[session]

    @Synchronized
    override fun write(
        session: PiSessionId,
        text: String,
    ) {
        values[session] = text
    }

    @Synchronized
    override fun clear(session: PiSessionId) {
        values.remove(session)
    }

    @Synchronized
    override fun clearAll() {
        values.clear()
    }
}

data class DraftState(
    val text: String = "",
    val loading: Boolean = true,
    val error: Throwable? = null,
    val revision: Long = 0,
    val savedRevision: Long = 0,
)

class DraftController(
    private val store: DraftPersistence,
    scope: CoroutineScope,
    dispatcher: CoroutineDispatcher,
    val persistent: Boolean = false,
) {
    private data class Entry(
        var state: DraftState = DraftState(),
        var loaded: Boolean = false,
        var generation: Long = 0,
    )

    private sealed interface Command {
        val session: PiSessionId

        data class Load(
            override val session: PiSessionId,
        ) : Command

        data class Save(
            override val session: PiSessionId,
            val text: String,
            val generation: Long,
            val revision: Long,
        ) : Command
    }

    private val entries = mutableMapOf<PiSessionId, Entry>()
    private val mutableDrafts = MutableStateFlow<Map<PiSessionId, DraftState>>(emptyMap())
    val drafts = mutableDrafts.asStateFlow()
    private val commands = Channel<Command>(Channel.UNLIMITED)

    private var retired = false
    private val writer =
        scope
            .launch(dispatcher) {
                for (command in commands) {
                    when (command) {
                        is Command.Load -> read(command.session)
                        is Command.Save -> save(command.session, command.text, command.generation, command.revision)
                    }
                }
            }.also { it.invokeOnCompletion { commands.cancel() } }

    @Synchronized
    internal fun retire() {
        retired = true
        commands.close()
    }

    internal suspend fun awaitRetired() = writer.join()

    @Synchronized
    fun load(session: PiSessionId) {
        check(!retired) { "Draft owner is retired" }
        val existing = entries[session]
        if (existing != null && (existing.loaded || existing.state.loading || existing.state.error != null)) return
        val entry = existing ?: Entry().also { entries[session] = it }
        entry.state = entry.state.copy(loading = true, error = null)
        publish()
        commands.trySend(Command.Load(session)).getOrThrow()
    }

    @Synchronized
    fun edit(
        session: PiSessionId,
        text: String,
    ): Boolean {
        check(!retired) { "Draft owner is retired" }
        require(text.length <= DRAFT_MAX_LENGTH)
        if (session !in entries) load(session)
        val entry = entries.getValue(session)
        if (!entry.loaded || entry.state.loading) return false
        entry.state = entry.state.copy(text = text, revision = entry.state.revision + 1)
        publish()
        if (entry.state.error == null) commands.trySend(Command.Save(session, text, entry.generation, entry.state.revision)).getOrThrow()
        return true
    }

    @Synchronized
    fun retry(session: PiSessionId) {
        check(!retired) { "Draft owner is retired" }
        val entry = entries[session] ?: return
        if (entry.state.error == null || entry.state.loading) return
        if (!entry.loaded) {
            entry.state = entry.state.copy(loading = true, error = null)
            publish()
            commands.trySend(Command.Load(session)).getOrThrow()
        } else {
            entry.state = entry.state.copy(error = null)
            publish()
            commands.trySend(Command.Save(session, entry.state.text, entry.generation, entry.state.revision)).getOrThrow()
        }
    }

    @Synchronized
    fun clearIfUnchanged(
        session: PiSessionId,
        sentText: String,
        sentRevision: Long,
    ) {
        check(!retired) { "Draft owner is retired" }
        val entry = entries[session] ?: return
        if (entry.state.text == sentText && entry.state.revision == sentRevision) edit(session, "")
    }

    private fun read(session: PiSessionId) {
        try {
            val text = store.read(session).orEmpty()
            synchronized(this) {
                val entry = entries.getValue(session)
                entry.loaded = true
                entry.state = entry.state.copy(text = text, loading = false, error = null)
                publish()
            }
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            synchronized(this) {
                val entry = entries.getValue(session)
                entry.state = entry.state.copy(loading = false, error = error)
                publish()
            }
        }
    }

    private fun save(
        session: PiSessionId,
        text: String,
        generation: Long,
        revision: Long,
    ) {
        if (!synchronized(
                this,
            ) { entries.getValue(session).let { it.loaded && it.state.error == null && it.generation == generation } }
        ) {
            return
        }
        try {
            if (text.isEmpty()) store.clear(session) else store.write(session, text)
            synchronized(this) {
                val entry = entries.getValue(session)
                entry.state = entry.state.copy(error = null, savedRevision = revision)
                publish()
            }
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            synchronized(this) {
                val entry = entries.getValue(session)
                entry.generation++
                entry.state = entry.state.copy(error = error)
                publish()
            }
        }
    }

    private fun publish() {
        mutableDrafts.value = entries.mapValues { it.value.state }
    }
}
