package jp.ydog.kelpi.persistence

import jp.ydog.kelpi.hoststorage.HostProfileStore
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
    private val profiles: HostProfileStore,
    private val drafts: DraftOwners,
    private val stopAndJoinConsumers: suspend (UUID) -> Unit,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private val mutex = Mutex()

    suspend fun pendingIds(): List<UUID> = withContext(dispatcher) { profiles.pendingRemovalIds() }

    suspend fun removeConfirmed(id: UUID) =
        mutex.withLock {
            if (withContext(dispatcher) { profiles.beginRemoval(id) }) cleanUp(id)
        }

    suspend fun resume(id: UUID) =
        mutex.withLock {
            if (withContext(dispatcher) { profiles.hasRemovalIntent(id) }) cleanUp(id)
        }

    private suspend fun cleanUp(id: UUID) {
        stopAndJoinConsumers(id)
        drafts.removeHost(HostProfileId(id.toString()))
        withContext(dispatcher) { profiles.finishRemoval(id) }
    }
}
