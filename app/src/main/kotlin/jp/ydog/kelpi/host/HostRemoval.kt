package jp.ydog.kelpi.host

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.UUID

/**
 * One instance per process owner. Use fresh UUIDs for new profiles, never IDs of removed profiles.
 * Register consumers before loading the profile they will use, so [stopAndJoinConsumers] can
 * drain opens already in flight. New opens may not use cached credentials or bypass a null load.
 * Retries may call teardown again. Removal deletes local app records, not remote authorized keys,
 * and is not secure erasure of Android storage.
 */
internal class HostRemoval(
    private val records: Records,
    private val purgeDrafts: suspend (UUID) -> Unit,
    private val stopAndJoinConsumers: suspend (UUID) -> Unit,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    class Records(
        val pendingIds: () -> List<UUID>,
        val begin: (UUID) -> Boolean,
        val hasIntent: (UUID) -> Boolean,
        val finish: (UUID) -> Unit,
    )

    private val mutex = Mutex()

    suspend fun pendingIds(): List<UUID> = withContext(dispatcher) { records.pendingIds() }

    suspend fun removeConfirmed(id: UUID) =
        mutex.withLock {
            if (withContext(dispatcher) { records.begin(id) }) cleanUp(id)
        }

    suspend fun resume(id: UUID) =
        mutex.withLock {
            if (withContext(dispatcher) { records.hasIntent(id) }) cleanUp(id)
        }

    private suspend fun cleanUp(id: UUID) {
        stopAndJoinConsumers(id)
        purgeDrafts(id)
        withContext(dispatcher) { records.finish(id) }
    }
}
