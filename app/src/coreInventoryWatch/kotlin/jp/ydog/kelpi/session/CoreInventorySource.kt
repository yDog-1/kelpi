package jp.ydog.kelpi.session

import jp.ydog.herdr.kt.compat.herdrapp.HerdrAppLayout
import jp.ydog.herdr.kt.compat.herdrapp.LayoutWatchConnection
import jp.ydog.herdr.kt.compat.herdrapp.LayoutWatchSource
import jp.ydog.herdr.kt.rpc.generated.Terminal
import jp.ydog.herdr.kt.session.HerdrSession
import jp.ydog.herdr.kt.session.RpcException
import jp.ydog.herdr.kt.session.SessionException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.json.JsonElement

internal fun observeCoreInventory(core: HerdrSession): Flow<CoreInventory> =
    flow {
        var live: List<Terminal>? = null
        var document: LayoutWatchSource.Fresh<JsonElement?>? = null
        var latest = CoreInventory()
        var backoff = 1_000L
        while (!core.isClosed) {
            HerdrAppLayout
                .watch(core)
                .catch { failure ->
                    if (failure !is SessionException && failure !is RpcException) throw failure
                }.collect { state ->
                    if (state.terminals is LayoutWatchSource.Fresh && state.document is LayoutWatchSource.Fresh) backoff = 1_000L
                    state.terminals.lastGood()?.let { value -> live = value.value.filter { it.state == "live" } }
                    state.document.lastGood()?.let { document = it }
                    val inventoryCurrent = state.connection == LayoutWatchConnection.CONNECTED && state.terminals is LayoutWatchSource.Fresh
                    val retainedLive = live
                    val retainedDocument = document
                    latest =
                        CoreInventory(
                            targets = retainedLive?.map { TerminalTarget(TerminalId(it.address)) }?.distinct(),
                            freshness =
                                when {
                                    inventoryCurrent -> InventoryFreshness.CURRENT
                                    retainedLive != null -> InventoryFreshness.STALE
                                    else -> InventoryFreshness.UNKNOWN
                                },
                            layout =
                                LayoutState(
                                    if (retainedLive != null && retainedDocument != null) {
                                        HerdrAppLayout.resolve(retainedLive, retainedDocument.value)
                                    } else {
                                        null
                                    },
                                    current = inventoryCurrent && state.document is LayoutWatchSource.Fresh,
                                ),
                        )
                    emit(latest)
                }
            emit(latest.retired())
            if (core.isClosed) break
            delay(backoff)
            backoff = (backoff * 2).coerceAtMost(10_000L)
        }
    }

private fun CoreInventory.retired(): CoreInventory =
    copy(
        freshness = if (targets == null) InventoryFreshness.UNKNOWN else InventoryFreshness.STALE,
        layout = layout.copy(current = false),
    )

private fun <T> LayoutWatchSource<T>.lastGood(): LayoutWatchSource.Fresh<T>? =
    when (this) {
        LayoutWatchSource.Loading -> null
        is LayoutWatchSource.Fresh -> this
        is LayoutWatchSource.Failed -> lastKnown
    }
