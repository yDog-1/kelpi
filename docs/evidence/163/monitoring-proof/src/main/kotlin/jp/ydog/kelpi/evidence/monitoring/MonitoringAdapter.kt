package jp.ydog.kelpi.evidence.monitoring

import jp.ydog.herdr.kt.compat.herdrapp.HerdrAppLayout
import jp.ydog.herdr.kt.compat.herdrapp.LayoutSnapshot
import jp.ydog.herdr.kt.compat.herdrapp.LayoutWatchConnection
import jp.ydog.herdr.kt.compat.herdrapp.LayoutWatchSource
import jp.ydog.herdr.kt.rpc.generated.Terminal
import jp.ydog.herdr.kt.session.HerdrSession
import jp.ydog.herdr.kt.session.RpcException
import jp.ydog.herdr.kt.session.SessionException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.transformLatest
import kotlinx.serialization.json.JsonElement

internal enum class Feed { WATCHING, DISCONNECTED, UNAVAILABLE, RETIRED }

internal data class InventoryLayout(
    val feed: Feed = Feed.WATCHING,
    val terminals: LayoutWatchSource<List<Terminal>> = LayoutWatchSource.Loading,
    val document: LayoutWatchSource<JsonElement?> = LayoutWatchSource.Loading,
    val layout: LayoutSnapshot? = null,
) {
    val current: Boolean
        get() = feed == Feed.WATCHING && terminals is LayoutWatchSource.Fresh && document is LayoutWatchSource.Fresh
}

internal class InventoryObservation(
    private val session: HerdrSession,
    private val snapshot: InventoryLayout,
) {
    fun forOwner(owner: HerdrSession?): InventoryLayout =
        if (session === owner) snapshot else snapshot.copy(feed = Feed.RETIRED)
}

/** The owner changes its active session before submitting the replacement, and still closes each session. */
@OptIn(ExperimentalCoroutinesApi::class)
internal fun monitorInventory(sessions: Flow<HerdrSession>): Flow<InventoryObservation> =
    sessions.transformLatest { session ->
        var latest = InventoryLayout()
        HerdrAppLayout.watch(session)
            .map { state ->
                val terminals = state.terminals.map { records -> records.filter { it.state == "live" } }
                val live = terminals.lastGood()?.value
                val document = state.document.lastGood()
                InventoryLayout(
                    feed = if (state.connection == LayoutWatchConnection.CONNECTED) Feed.WATCHING else Feed.DISCONNECTED,
                    terminals = terminals,
                    document = state.document,
                    layout = if (live != null && document != null) HerdrAppLayout.resolve(live, document.value) else null,
                )
            }.catch { failure ->
                if (failure !is SessionException && failure !is RpcException) throw failure
                emit(latest.copy(feed = if (session.isClosed) Feed.DISCONNECTED else Feed.UNAVAILABLE))
            }.collect {
                latest = it
                emit(InventoryObservation(session, it))
            }
    }.buffer(Channel.RENDEZVOUS)

private fun <T> LayoutWatchSource<T>.lastGood(): LayoutWatchSource.Fresh<T>? =
    when (this) {
        LayoutWatchSource.Loading -> null
        is LayoutWatchSource.Fresh -> this
        is LayoutWatchSource.Failed -> lastKnown
    }

private fun <T, R> LayoutWatchSource<T>.map(transform: (T) -> R): LayoutWatchSource<R> =
    when (this) {
        LayoutWatchSource.Loading -> LayoutWatchSource.Loading
        is LayoutWatchSource.Fresh -> LayoutWatchSource.Fresh(transform(value))
        is LayoutWatchSource.Failed -> LayoutWatchSource.Failed(lastKnown?.let { LayoutWatchSource.Fresh(transform(it.value)) }, cause)
    }
