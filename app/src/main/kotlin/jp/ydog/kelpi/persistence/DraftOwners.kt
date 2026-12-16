package jp.ydog.kelpi.persistence

import android.content.Context
import jp.ydog.kelpi.session.PiSessionId
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

class DraftOwners(
    private val scope: CoroutineScope,
    private val dispatcher: CoroutineDispatcher,
    private val persistence: (HostProfileId) -> DraftPersistence,
) {
    private val controllers = mutableMapOf<HostProfileId, DraftController>()
    private val retiring = mutableSetOf<HostProfileId>()
    private val removalMutex = Mutex()

    @Synchronized
    fun forHost(host: HostProfileId): DraftController {
        check(host !in retiring) { "Draft owner is being removed" }
        return controllers.getOrPut(host) { DraftController(persistence(host), scope, dispatcher, persistent = true) }
    }

    // Disconnect and join consumers before removal. Retry failures before reusing the ID.
    // Once reused, an old removal must not be retried against the new profile.
    suspend fun removeHost(host: HostProfileId) {
        removalMutex.withLock {
            val controller =
                synchronized(this) {
                    retiring.add(host)
                    controllers[host]?.also { it.retire() }
                }
            controller?.awaitRetired()
            withContext(dispatcher) { persistence(host).clearAll() }
            synchronized(this) {
                controllers.remove(host)
                retiring.remove(host)
            }
        }
    }
}

object AppDraftOwners {
    private var owners: DraftOwners? = null

    @Synchronized
    fun get(context: Context): DraftOwners =
        owners ?: DraftOwners(CoroutineScope(SupervisorJob() + Dispatchers.Default), draftIoDispatcher) { host ->
            val app = context.applicationContext
            object : DraftPersistence {
                override fun read(session: PiSessionId): String? = DraftStore(app).use { StoredDraftPersistence(it, host).read(session) }

                override fun write(
                    session: PiSessionId,
                    text: String,
                ) = DraftStore(app).use { StoredDraftPersistence(it, host).write(session, text) }

                override fun clear(session: PiSessionId) = DraftStore(app).use { StoredDraftPersistence(it, host).clear(session) }

                override fun clearAll() = DraftStore(app).use { it.clearHostDrafts(host) }
            }
        }.also { owners = it }
}
