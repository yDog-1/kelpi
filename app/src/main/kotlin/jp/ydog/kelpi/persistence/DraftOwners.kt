package jp.ydog.kelpi.persistence

import android.content.Context
import jp.ydog.kelpi.session.PiSessionId
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

class DraftOwners(
    private val scope: CoroutineScope,
    private val dispatcher: CoroutineDispatcher,
    private val persistence: (HostProfileId) -> DraftPersistence,
) {
    private val controllers = mutableMapOf<HostProfileId, DraftController>()

    @Synchronized
    fun forHost(host: HostProfileId): DraftController =
        controllers.getOrPut(host) { DraftController(persistence(host), scope, dispatcher, persistent = true) }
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
            }
        }.also { owners = it }
}
