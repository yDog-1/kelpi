package jp.ydog.kelpi.pi

import jp.ydog.herdr.kt.transport.ByteStreamTransport
import jp.ydog.herdr.kt.transport.ssh.InMemorySshHostKeyStore
import jp.ydog.herdr.kt.transport.ssh.SshCredentials
import jp.ydog.herdr.kt.transport.ssh.SshExecConfig
import jp.ydog.herdr.kt.transport.ssh.SshExecTransport
import jp.ydog.herdr.kt.transport.ssh.SshHostKey
import jp.ydog.herdr.kt.transport.ssh.SshHostKeyVerification
import jp.ydog.herdr.kt.transport.ssh.SshTransportException
import jp.ydog.kelpi.history.HISTORY_PAGE_SIZE
import jp.ydog.kelpi.history.HistoryCursor
import jp.ydog.kelpi.history.HistoryDirection
import jp.ydog.kelpi.history.LiveHistoryResult
import jp.ydog.kelpi.history.historyEntry
import jp.ydog.kelpi.session.BranchLeafId
import jp.ydog.kelpi.session.ChatRun
import jp.ydog.kelpi.session.ChatSessionKey
import jp.ydog.kelpi.session.ChatText
import jp.ydog.kelpi.session.LiveSession
import jp.ydog.kelpi.session.PiActivity
import jp.ydog.kelpi.session.PiProcess
import jp.ydog.kelpi.session.PiSessionId
import jp.ydog.kelpi.session.PiTurnCheckpoint
import jp.ydog.kelpi.session.PiTurnCheckpoints
import jp.ydog.kelpi.session.RequestId
import jp.ydog.kelpi.session.SendDeadline
import jp.ydog.kelpi.session.SendOutcome
import jp.ydog.kelpi.session.SessionClient
import jp.ydog.kelpi.session.SessionOption
import jp.ydog.kelpi.session.TerminalTarget
import jp.ydog.kelpi.session.TextCompleteness
import jp.ydog.kelpi.transport.HostTrustFailure
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import java.io.ByteArrayOutputStream
import java.util.UUID

private const val MAX_LINE = 397_312
internal const val MAX_INPUT = 65_536
internal const val MAX_TEXT = 65_536
internal const val PROTOCOL_VERSION = 4
private const val STATUS_TIMEOUT_MILLIS = 30_000L

/** A helper endpoint configured to reach exactly the supplied live Pi process. */
class PiSshEndpoint(
    val host: String,
    val port: Int,
    val user: String,
    val credentials: SshCredentials.KeyFiles,
    val hostKey: SshHostKey,
    val helper: String,
    val session: LiveSession,
) {
    init {
        require(helper.isNotBlank() && '\u0000' !in helper)
    }

    internal suspend fun open(): ByteStreamTransport {
        val keys = InMemorySshHostKeyStore().apply { record(host, port, hostKey) }
        return SshExecTransport.open(
            SshExecConfig(
                host = host,
                port = port,
                user = user,
                credentials = credentials,
                hostKeys = SshHostKeyVerification(keys),
                remoteCommand = listOf(helper),
            ),
        )
    }
}

class PiSessionClient internal constructor(
    private val expected: LiveSession,
    private val scope: CoroutineScope,
    initialPermit: String? = null,
    private val requireProductionIdentity: Boolean = false,
    private val requireForeground: Boolean = false,
    private val turns: PiTurnCheckpoints? = null,
    restoredTurn: PiTurnCheckpoint.Interrupted? = null,
    private val open: suspend () -> ByteStreamTransport,
) : SessionClient {
    constructor(endpoint: PiSshEndpoint, scope: CoroutineScope) : this(endpoint.session, scope, open = endpoint::open)

    internal constructor(
        attachment: PiAttachment,
        scope: CoroutineScope,
        requireForeground: Boolean = false,
        turns: PiTurnCheckpoints? = null,
        restoredTurn: PiTurnCheckpoint.Interrupted? = null,
        open: suspend () -> ByteStreamTransport,
    ) : this(attachment.session, scope, attachment.permit, attachment.production, requireForeground, turns, restoredTurn, open)

    private val lock = Mutex()
    private val sessionState = MutableStateFlow(listOf(SessionOption(expected.terminal, expected)))
    override val sessions = sessionState.asStateFlow()
    private val runState = MutableStateFlow<Map<ChatSessionKey, ChatRun>>(restoredTurn?.let { mapOf(expected.key to it.run) }.orEmpty())
    override val runs = runState.asStateFlow()
    private var currentRun: ChatRun?
        get() = runState.value[expected.key]
        set(run) {
            runState.value = if (run == null) emptyMap() else mapOf(expected.key to run)
        }
    private var worker: Job? = null
    private var preparing = false
    private var submission: Submission? = restoredTurn?.let { Submission(it.run.request, it.token) }
    private var cursor = expected
    private var predecessor: String? = null
    private var attachPermit = initialPermit

    override suspend fun send(
        session: LiveSession,
        request: RequestId,
        text: String,
    ): SendOutcome =
        supervisorScope {
            async {
                sendIf(session, request, text) { commit ->
                    commit()
                    null
                }
            }.await()
        }

    private sealed interface Preparation {
        data class Refused(
            val outcome: SendOutcome,
        ) : Preparation

        data class Ready(
            val pending: Submission,
            val prompt: ByteArray,
        ) : Preparation
    }

    internal suspend fun sendIf(
        session: LiveSession,
        request: RequestId,
        text: String,
        deadline: SendDeadline? = null,
        openForPrompt: suspend () -> ByteStreamTransport? = { open() },
        admit: suspend (commit: () -> Unit) -> SendOutcome?,
    ): SendOutcome {
        if (request.value.isEmpty() || request.value.length > 256 || text.isEmpty()) {
            return SendOutcome.Rejected("invalid input")
        }
        val reserve = { reservePrompt(session, request, text) }
        val preparation =
            if (deadline == null) lock.withLock { reserve() } else deadline.withLock(lock) { reserve() }
        when (preparation) {
            null -> return SendOutcome.NotAdmitted
            is Preparation.Refused -> return preparation.outcome
            is Preparation.Ready -> Unit
        }
        val caller = currentCoroutineContext()
        val result = CompletableDeferred<SendOutcome>()
        var transport: ByteStreamTransport? = null
        var committed = false
        try {
            transport =
                try {
                    openForPrompt()
                } catch (failure: HostTrustFailure) {
                    throw failure
                } catch (_: SshTransportException.HostKeyRejected) {
                    return SendOutcome.Rejected("host key rejected")
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    return SendOutcome.NotAdmitted
                } ?: return SendOutcome.NotAdmitted
            admit {
                caller.ensureActive()
                committed = true
            }?.let { return it }
            check(committed)
        } finally {
            withContext(NonCancellable) {
                try {
                    lock.withLock {
                        preparing = false
                        if (committed) {
                            launchAdmitted(session, request, preparation, checkNotNull(transport), result)
                            transport = null
                        }
                    }
                } finally {
                    transport?.close()
                }
            }
        }
        return result.await()
    }

    private fun reservePrompt(
        session: LiveSession,
        request: RequestId,
        text: String,
    ): Preparation {
        if (session != cursor) return Preparation.Refused(SendOutcome.Stale)
        val run = currentRun
        if (preparing || worker?.isCompleted == false || (run != null && run !is ChatRun.Settled)) {
            return Preparation.Refused(SendOutcome.Rejected("run in progress or unconfirmed"))
        }
        val pending = Submission(request)
        val prompt =
            pending.encode("prompt-v4") {
                put("text", text)
                put("expected", identity(session))
                put("priorToken", predecessor?.let(::JsonPrimitive) ?: JsonNull)
                if (requireForeground) put("requireForeground", true)
                attachPermit?.let { put("attachPermit", it) }
            }
        if (prompt.size > MAX_INPUT) return Preparation.Refused(SendOutcome.Rejected("input too large"))
        preparing = true
        return Preparation.Ready(pending, prompt)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun launchAdmitted(
        session: LiveSession,
        request: RequestId,
        preparation: Preparation.Ready,
        transport: ByteStreamTransport,
        result: CompletableDeferred<SendOutcome>,
    ) {
        val (pending, prompt) = preparation
        submission = pending
        val previousCheckpoint = turns?.start(session, request, pending.token)
        currentRun = null
        worker =
            scope.launch(start = CoroutineStart.ATOMIC) {
                var receipt: Settlement? = null
                var refreshed: PiAttachment? = null
                var terminalEvent = false
                var rejection: SendOutcome? = null
                var trustFailure: HostTrustFailure? = null
                try {
                    if (!isActive) {
                        transport.close()
                        currentCoroutineContext().ensureActive()
                    }
                    var terminalRejection: SendOutcome? = null
                    exchange(transport, prompt) { message ->
                        check(!terminalEvent)
                        when (message.string("kind")) {
                            "accepted" -> {
                                pending.requireMatch(message)
                                check(!result.isCompleted)
                                currentRun = ChatRun.Receiving(session, request, ChatText(""))
                                result.complete(SendOutcome.Accepted)
                            }

                            "delta" -> {
                                pending.requireMatch(message)
                                check(result.isCompleted && result.await() == SendOutcome.Accepted)
                                val previous = (currentRun as? ChatRun.Receiving ?: error("run not receiving")).text.value
                                val combined = previous + message.string("text")
                                check(combined.length <= MAX_TEXT)
                                val partial = ChatText(combined)
                                turns?.recordText(expected.key, partial)
                                currentRun = ChatRun.Receiving(session, request, partial)
                            }

                            "settled" -> {
                                pending.requireMatch(message)
                                check(result.isCompleted && result.await() == SendOutcome.Accepted)
                                val receiving = currentRun as? ChatRun.Receiving ?: error("run not receiving")
                                receipt = message.verifiedSettlement(receiving)
                                terminalEvent = true
                            }

                            "error" -> {
                                check(!result.isCompleted)
                                val error = message.string("error")
                                terminalEvent = true
                                terminalRejection =
                                    when (error) {
                                        "stale identity", "stale attachment", "not foreground" -> SendOutcome.Stale
                                        "invalid input", "input too large", "busy, stale or duplicate" -> SendOutcome.Rejected(error)
                                        else -> null
                                    }
                            }

                            else -> {
                                error("invalid bridge event")
                            }
                        }
                    }
                    rejection = terminalRejection
                    if (rejection == SendOutcome.Stale) {
                        try {
                            refreshed = refreshAttachment(session)
                        } catch (untrusted: HostTrustFailure) {
                            trustFailure = untrusted
                        }
                    }
                } catch (e: CancellationException) {
                    receipt = null
                    throw e
                } catch (_: Exception) {
                    receipt = null
                    rejection = null
                } finally {
                    withContext(NonCancellable) {
                        lock.withLock {
                            worker = null
                            val rejected = rejection
                            val settled = receipt
                            val untrusted = trustFailure
                            when {
                                untrusted != null -> {
                                    turns?.rollbackUnsent(expected.key, pending.token, previousCheckpoint)
                                    currentRun = null
                                    result.completeExceptionally(untrusted)
                                }

                                rejected != null -> {
                                    turns?.forget(expected.key)
                                    refreshed?.let {
                                        predecessor = null
                                        attachPermit = it.permit
                                        publishCursor(it.session)
                                    }
                                    currentRun = null
                                    result.complete(rejected)
                                }

                                settled != null -> {
                                    settle(session, request, pending, settled)
                                }

                                else -> {
                                    currentRun = ChatRun.Interrupted(session, request, currentRun?.text ?: ChatText(""))
                                    result.complete(SendOutcome.Unknown)
                                }
                            }
                        }
                    }
                }
            }
        worker?.invokeOnCompletion { result.complete(SendOutcome.Unknown) }
    }

    override suspend fun reconnect(session: LiveSession) {
        if (session.key != expected.key) return
        val trustFailure =
            scope
                .async {
                    lock.withLock {
                        val current = currentRun as? ChatRun.Interrupted ?: return@withLock null
                        val pending = checkNotNull(submission)
                        if (preparing || worker != null) return@withLock null
                        val receipt =
                            try {
                                withTimeoutOrNull(STATUS_TIMEOUT_MILLIS) { pending.recoverSettlement(current) }
                            } catch (untrusted: HostTrustFailure) {
                                return@withLock untrusted
                            } ?: return@withLock null
                        settle(current.session, current.request, pending, receipt)
                        null
                    }
                }.await()
        if (trustFailure != null) throw trustFailure
    }

    private suspend fun Submission.recoverSettlement(run: ChatRun): Settlement? {
        val transport =
            try {
                open()
            } catch (e: CancellationException) {
                throw e
            } catch (untrusted: HostTrustFailure) {
                throw untrusted
            } catch (_: Exception) {
                return null
            }
        return try {
            var recovered: Settlement? = null
            exchange(transport, encode("status")) { record ->
                check(recovered == null)
                requireMatch(record)
                recovered = record.verifiedSettlement(run)
            }
            recovered
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    private suspend fun refreshAttachment(session: LiveSession): PiAttachment? =
        try {
            withTimeoutOrNull(5_000) { discoverPiAttachment(session.terminal, requireProductionIdentity, open = open) }?.takeIf {
                it.permit != null && it.session.copy(leaf = session.leaf) == session
            }
        } catch (e: CancellationException) {
            throw e
        } catch (untrusted: HostTrustFailure) {
            throw untrusted
        } catch (_: Exception) {
            null
        }

    private fun settle(
        session: LiveSession,
        request: RequestId,
        pending: Submission,
        receipt: Settlement,
    ) {
        val run = ChatRun.Settled(session, request, ChatText(receipt.text), TextCompleteness.Unknown)
        turns?.settle(run)
        predecessor = pending.token
        attachPermit = null
        currentRun = run
        publishCursor(session.copy(leaf = receipt.leaf))
    }

    private fun publishCursor(session: LiveSession) {
        cursor = session
        sessionState.value = listOf(SessionOption(session.terminal, session))
    }
}

/** A connection-local namespace for identities read through the same verified SSH socket opener. */
internal class PiBridgeHost(
    val openSocket: suspend (Int) -> ByteStreamTransport,
)

internal data class PiAttachment(
    val session: LiveSession,
    val permit: String?,
    val production: Boolean = false,
    val capabilities: PiCapabilityMetadata = PiCapabilityMetadata.Absent,
    val reportedActivity: PiActivity? = null,
    val hasActivityField: Boolean = false,
    val host: PiBridgeHost? = null,
) {
    val activity: PiActivity?
        get() =
            when {
                !production || !hasActivityField -> null
                piCompatibility(PiOperation.Activity, this) == PiCompatibility.Supported -> reportedActivity ?: PiActivity.Unknown
                else -> PiActivity.Unknown
            }
}

internal suspend fun discoverPiAttachment(
    terminal: TerminalTarget,
    requireProductionIdentity: Boolean = false,
    host: PiBridgeHost? = null,
    open: suspend () -> ByteStreamTransport,
): PiAttachment {
    var discovered: PiAttachment? = null
    val request = if (requireProductionIdentity) """{"op":"identity","version":$PROTOCOL_VERSION}""" else """{"op":"identity"}"""
    exchange(open(), "$request\n".encodeToByteArray()) { record ->
        check(discovered == null && record.string("kind") == "identity")
        val production = record["bridge"] == JsonPrimitive("kelpi-streamlocal-v1") && record["version"] == JsonPrimitive(PROTOCOL_VERSION)
        check(!requireProductionIdentity || production) { "not a Kelpi StreamLocal bridge" }
        if (production) {
            check(record.string("terminal") == terminal.id.value) { "bridge belongs to a different Core terminal" }
        }
        val fields = record["identity"] as? JsonObject ?: error("missing identity")
        val pid = (fields["pid"] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull
        checkNotNull(pid)
        val startTicks = fields.string("startTicks")
        val sessionId = fields.string("sessionId")
        val leafId = if (fields["leafId"] == JsonNull) null else fields.string("leafId")
        check(pid > 0 && startTicks.isNotEmpty() && startTicks.all { it in '0'..'9' })
        check(sessionId.isNotEmpty() && leafId != "")
        val permit = if ("attachPermit" in record) record.string("attachPermit") else null
        check(permit == null || UUID.fromString(permit).toString() == permit)
        discovered =
            PiAttachment(
                LiveSession(terminal, PiProcess(pid, startTicks), PiSessionId(sessionId), leafId?.let(::BranchLeafId)),
                permit,
                production,
                record.piCapabilities(),
                record.reportedPiActivity(),
                hasActivityField = "activity" in record,
                host = host,
            )
    }
    return checkNotNull(discovered)
}

private fun JsonObject.reportedPiActivity(): PiActivity? =
    when (this[PiOperation.Activity.wireName]) {
        JsonPrimitive("needs_input") -> PiActivity.NeedsInput
        JsonPrimitive("done") -> PiActivity.Done
        JsonPrimitive("working") -> PiActivity.Working
        JsonPrimitive("idle") -> PiActivity.Idle
        JsonPrimitive("unknown") -> PiActivity.Unknown
        else -> null
    }

internal class PiHistoryRead(
    val result: LiveHistoryResult,
    val evidence: PiHistoryEvidence? = null,
)

internal class PiHistoryEvidence private constructor(
    private val host: PiBridgeHost,
    private val sessionKey: ChatSessionKey,
    private val observed: PiCompatibility,
) {
    fun compatibilityFor(attachment: PiAttachment): PiCompatibility {
        if (!attachment.production || attachment.host !== host || attachment.session.key != sessionKey) return PiCompatibility.Unknown
        if (observed == PiCompatibility.MissingOrIncompatible && attachment.capabilities != PiCapabilityMetadata.Absent) {
            return PiCompatibility.Unknown
        }
        return observed
    }

    companion object {
        suspend fun read(
            host: PiBridgeHost,
            session: LiveSession,
            cursor: HistoryCursor?,
            direction: HistoryDirection,
            attachment: PiAttachment? = null,
        ): PiHistoryRead {
            val verified = attachment?.takeIf { it.host === host && it.session.key == session.key }
            if (piCompatibility(PiOperation.History, verified) == PiCompatibility.MissingOrIncompatible) {
                return PiHistoryRead(LiveHistoryResult.Unsupported)
            }
            val open: suspend () -> ByteStreamTransport = { host.openSocket(session.process.pid) }
            val request =
                buildJsonObject {
                    put("op", PiOperation.History.wireName)
                    put("version", PROTOCOL_VERSION)
                    put("expected", identity(session))
                    put("terminal", session.terminal.id.value)
                    if (cursor != null) {
                        put("direction", if (direction == HistoryDirection.Older) "older" else "newer")
                        put(
                            "cursor",
                            buildJsonObject {
                                put("epoch", cursor.epoch)
                                put("anchor", cursor.anchor?.let(::JsonPrimitive) ?: JsonNull)
                                put("tail", cursor.tail?.let(::JsonPrimitive) ?: JsonNull)
                            },
                        )
                    }
                }.toString().plus("\n").encodeToByteArray()
            return try {
                withTimeoutOrNull(12_000) {
                    var result: LiveHistoryResult? = null
                    var legacyRejection = false
                    exchange(open(), request) { response ->
                        check(result == null)
                        result =
                            when (response.string("kind")) {
                                "history-changed" -> {
                                    LiveHistoryResult.Changed
                                }

                                "error" -> {
                                    legacyRejection = cursor == null && response["error"] == JsonPrimitive("invalid input")
                                    LiveHistoryResult.Unavailable
                                }

                                "history" -> {
                                    decodeHistoryPage(session, cursor, response)
                                }

                                else -> {
                                    LiveHistoryResult.Unavailable
                                }
                            }
                    }
                    if (legacyRejection) {
                        // Only an unadvertised legacy endpoint is known to use this generic error
                        // for an unknown operation. Verify the same session and wire version; a
                        // malformed or partial advertisement cannot confirm that legacy behavior.
                        val current = discoverPiAttachment(session.terminal, requireProductionIdentity = true, host = host, open = open)
                        if (current.session.key == session.key) {
                            if (current.capabilities == PiCapabilityMetadata.Absent &&
                                (verified == null || verified.capabilities == PiCapabilityMetadata.Absent)
                            ) {
                                return@withTimeoutOrNull PiHistoryRead(
                                    LiveHistoryResult.Unsupported,
                                    PiHistoryEvidence(host, current.session.key, PiCompatibility.MissingOrIncompatible),
                                )
                            }
                            if (piCompatibility(PiOperation.History, current) == PiCompatibility.MissingOrIncompatible) {
                                result = LiveHistoryResult.Unsupported
                            }
                        }
                    }
                    val page = result
                    if (page is LiveHistoryResult.Page) {
                        PiHistoryRead(page, PiHistoryEvidence(host, session.key, PiCompatibility.Supported))
                    } else {
                        PiHistoryRead(page ?: LiveHistoryResult.Unavailable)
                    }
                } ?: PiHistoryRead(LiveHistoryResult.Unavailable)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                PiHistoryRead(LiveHistoryResult.Unavailable)
            }
        }
    }
}

private fun decodeHistoryPage(
    session: LiveSession,
    cursor: HistoryCursor?,
    response: JsonObject,
): LiveHistoryResult.Page {
    val expected = identity(session)
    val actual = response["identity"] as JsonObject
    check(expected.keys.filterNot { it == "leafId" }.all { actual[it] == expected[it] })
    check(response.string("terminal") == session.terminal.id.value)
    val epoch = response.string("epoch")
    check(UUID.fromString(epoch).toString() == epoch && (cursor == null || cursor.epoch == epoch))
    val entries = (response["entries"] as JsonArray).map { historyEntry(it as JsonObject) }
    check(entries.size <= HISTORY_PAGE_SIZE && entries.map { it.id }.distinct().size == entries.size)

    fun flag(key: String): Boolean =
        when (response[key]) {
            JsonPrimitive(true) -> true
            JsonPrimitive(false) -> false
            else -> error("invalid history flag")
        }
    val older = flag("older")
    val newer = flag("newer")
    check(entries.isNotEmpty() || !newer)
    val leaf = if (actual["leafId"] == JsonNull) null else BranchLeafId(actual.string("leafId"))
    return LiveHistoryResult.Page(epoch, leaf, entries, older, newer)
}

private suspend fun exchange(
    transport: ByteStreamTransport,
    bytes: ByteArray,
    receive: suspend (JsonObject) -> Unit,
) {
    try {
        val wire = PiBridgeWire(transport)
        wire.write(bytes)
        while (true) receive(wire.read() ?: break)
    } finally {
        transport.close()
    }
}

internal class PiBridgeWire(
    private val transport: ByteStreamTransport,
) {
    private val buffer = ByteArray(4096)
    private var pos = 0
    private var end = 0

    suspend fun write(bytes: ByteArray) {
        var offset = 0
        while (offset < bytes.size) {
            val count = transport.write(bytes, offset, bytes.size - offset)
            check(count in 1..(bytes.size - offset))
            offset += count
        }
    }

    suspend fun read(): JsonObject? {
        val line = ByteArrayOutputStream()
        while (true) {
            if (pos == end) {
                val count = transport.read(buffer, 0, buffer.size)
                if (count < 0) {
                    check(line.size() == 0)
                    return null
                }
                check(count in 1..buffer.size)
                pos = 0
                end = count
            }
            val next = buffer[pos++]
            if (next == '\n'.code.toByte()) break
            check(line.size() < MAX_LINE)
            line.write(next.toInt())
        }
        val decoded = line.toByteArray().decodeToString(throwOnInvalidSequence = true)
        val obj = Json.parseToJsonElement(decoded) as? JsonObject ?: error("invalid record")
        check(obj.toString() == decoded) { "expected compact JSON without duplicate keys" }
        return obj
    }
}

internal fun identity(session: LiveSession): JsonObject =
    buildJsonObject {
        put("pid", session.process.pid)
        put("startTicks", session.process.startTicks)
        put("sessionId", session.session.value)
        put("leafId", session.leaf?.value?.let(::JsonPrimitive) ?: JsonNull)
    }

internal data class Settlement(
    val leaf: BranchLeafId,
    val text: String,
)

internal fun JsonObject.verifiedSettlement(run: ChatRun): Settlement {
    check(string("kind") == "settled")
    val original = identity(run.session)
    check(this["acceptedIdentity"] == original)
    val current = this["settledIdentity"] as? JsonObject ?: error("missing settled identity")
    val leaf = current.string("leafId")
    check(leaf.isNotEmpty() && JsonPrimitive(leaf) != original["leafId"])
    check(current - "leafId" == original - "leafId")
    val text = string("text").also { check(it.length <= MAX_TEXT && it.startsWith(run.text.value)) }
    return Settlement(BranchLeafId(leaf), text)
}

internal fun JsonObject.string(key: String): String {
    val value = this[key] as? JsonPrimitive ?: error("missing $key")
    check(value.isString)
    return value.contentOrNull ?: error("missing $key")
}

internal class Submission(
    private val request: RequestId,
    val token: String = UUID.randomUUID().toString(),
) {
    fun encode(
        op: String,
        fields: JsonObjectBuilder.() -> Unit = {},
    ): ByteArray =
        buildJsonObject {
            put("op", op)
            put("version", PROTOCOL_VERSION)
            put("requestId", request.value)
            put("token", token)
            fields()
        }.toString().plus("\n").toByteArray(Charsets.UTF_8)

    fun requireMatch(record: JsonObject) {
        check(record["version"] == JsonPrimitive(PROTOCOL_VERSION))
        check(record.string("requestId") == request.value && record.string("token") == token)
    }
}
