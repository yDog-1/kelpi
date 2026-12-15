package jp.ydog.kelpi.pi

import jp.ydog.herdr.kt.transport.ByteStreamTransport
import jp.ydog.herdr.kt.transport.ssh.InMemorySshHostKeyStore
import jp.ydog.herdr.kt.transport.ssh.SshCredentials
import jp.ydog.herdr.kt.transport.ssh.SshExecConfig
import jp.ydog.herdr.kt.transport.ssh.SshExecTransport
import jp.ydog.herdr.kt.transport.ssh.SshHostKey
import jp.ydog.herdr.kt.transport.ssh.SshHostKeyVerification
import jp.ydog.herdr.kt.transport.ssh.SshTransportException
import jp.ydog.kelpi.session.BranchLeafId
import jp.ydog.kelpi.session.ChatRun
import jp.ydog.kelpi.session.ChatText
import jp.ydog.kelpi.session.LiveSession
import jp.ydog.kelpi.session.PiProcess
import jp.ydog.kelpi.session.PiSessionId
import jp.ydog.kelpi.session.RequestId
import jp.ydog.kelpi.session.SendOutcome
import jp.ydog.kelpi.session.SessionClient
import jp.ydog.kelpi.session.SessionOption
import jp.ydog.kelpi.session.TerminalTarget
import jp.ydog.kelpi.session.TextCompleteness
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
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

private class HostKeyRejectedBeforeWrite(
    cause: Throwable,
) : Exception(cause)

private const val MAX_LINE = 397_312
private const val MAX_INPUT = 65_536
private const val MAX_TEXT = 65_536
private const val PROTOCOL_VERSION = 3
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
    private val open: suspend () -> ByteStreamTransport,
) : SessionClient {
    constructor(endpoint: PiSshEndpoint, scope: CoroutineScope) : this(endpoint.session, scope, endpoint::open)

    private val lock = Mutex()
    private val sessionState = MutableStateFlow(listOf(SessionOption(expected.terminal, expected)))
    override val sessions = sessionState.asStateFlow()
    private val runState = MutableStateFlow<ChatRun?>(null)
    override val currentRun = runState.asStateFlow()
    private var worker: Job? = null
    private var submission: Submission? = null

    override suspend fun send(
        session: LiveSession,
        request: RequestId,
        text: String,
    ): SendOutcome {
        if (session != expected) return SendOutcome.Stale
        if (request.value.isEmpty() || request.value.length > 256 || text.isEmpty()) {
            return SendOutcome.Rejected("invalid input")
        }
        val pending = Submission(request)
        val prompt =
            pending.encode("prompt-v3") {
                put("text", text)
                put("expected", identity(session))
            }
        if (prompt.size > MAX_INPUT) return SendOutcome.Rejected("input too large")
        val result = CompletableDeferred<SendOutcome>()
        lock.withLock {
            if (worker?.isCompleted == false || runState.value != null) return SendOutcome.Rejected("one run only")
            submission = pending
            worker =
                scope.launch {
                    var terminalText: String? = null
                    var terminalEvent = false
                    var rejection: SendOutcome? = null
                    try {
                        var terminalRejection: SendOutcome? = null
                        exchange(open, prompt) { message ->
                            check(!terminalEvent)
                            when (message.string("kind")) {
                                "accepted" -> {
                                    pending.requireMatch(message)
                                    check(!result.isCompleted)
                                    runState.value = ChatRun.Receiving(session, request, ChatText(""))
                                    result.complete(SendOutcome.Accepted)
                                }
                                "delta" -> {
                                    pending.requireMatch(message)
                                    check(result.isCompleted && result.await() == SendOutcome.Accepted)
                                    val previous = (runState.value as? ChatRun.Receiving ?: error("run not receiving")).text.value
                                    val combined = previous + message.string("text")
                                    check(combined.length <= MAX_TEXT)
                                    runState.value = ChatRun.Receiving(session, request, ChatText(combined))
                                }
                                "settled" -> {
                                    pending.requireMatch(message)
                                    check(result.isCompleted && result.await() == SendOutcome.Accepted)
                                    check(runState.value is ChatRun.Receiving)
                                    terminalText = message.string("text").also { check(it.length <= MAX_TEXT) }
                                    terminalEvent = true
                                }
                                "error" -> {
                                    check(!result.isCompleted)
                                    val error = message.string("error")
                                    terminalEvent = true
                                    terminalRejection =
                                        when (error) {
                                            "stale identity" -> SendOutcome.Stale
                                            "invalid input", "input too large", "busy or duplicate" -> SendOutcome.Rejected(error)
                                            else -> null
                                        }
                                }
                                else -> error("invalid bridge event")
                            }
                        }
                        rejection = terminalRejection
                        terminalText?.let { settle(session, request, it) }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: HostKeyRejectedBeforeWrite) {
                        rejection = SendOutcome.Rejected("host key rejected")
                    } catch (_: Exception) {
                        rejection = null
                    } finally {
                        val rejected = rejection
                        if (rejected != null) {
                            runState.value = null
                            result.complete(rejected)
                        } else {
                            val current = runState.value
                            if (current !is ChatRun.Settled) {
                                runState.value = ChatRun.Interrupted(session, request, current?.text ?: ChatText(""))
                            }
                            result.complete(SendOutcome.Unknown)
                        }
                    }
                }
            worker?.invokeOnCompletion { result.complete(SendOutcome.Unknown) }
        }
        return result.await()
    }

    override suspend fun reconnect() {
        lock.withLock {
            val current = runState.value as? ChatRun.Interrupted ?: return
            val pending = checkNotNull(submission)
            val text = withTimeoutOrNull(STATUS_TIMEOUT_MILLIS) { pending.recoverText(current) } ?: return
            settle(current.session, current.request, text)
        }
    }

    private suspend fun Submission.recoverText(run: ChatRun): String? =
        try {
            var recovered: String? = null
            exchange(open, encode("status")) { record ->
                check(recovered == null)
                requireMatch(record)
                recovered = record.verifiedSettledText(run)
            }
            recovered
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }

    private fun settle(
        session: LiveSession,
        request: RequestId,
        text: String,
    ) {
        check(text.length <= MAX_TEXT)
        runState.value = ChatRun.Settled(session, request, ChatText(text), TextCompleteness.Unknown)
    }
}

internal suspend fun discoverPiSession(
    terminal: TerminalTarget,
    open: suspend () -> ByteStreamTransport,
): LiveSession {
    var discovered: LiveSession? = null
    exchange(open, """{"op":"identity"}""".plus("\n").encodeToByteArray()) { record ->
        check(discovered == null && record.string("kind") == "identity")
        val fields = record["identity"] as? JsonObject ?: error("missing identity")
        val pid = (fields["pid"] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull
        checkNotNull(pid)
        val startTicks = fields.string("startTicks")
        val sessionId = fields.string("sessionId")
        val leafId = if (fields["leafId"] == JsonNull) null else fields.string("leafId")
        check(pid > 0 && startTicks.isNotEmpty() && startTicks.all { it in '0'..'9' })
        check(sessionId.isNotEmpty() && leafId != "")
        discovered = LiveSession(terminal, PiProcess(pid, startTicks), PiSessionId(sessionId), leafId?.let(::BranchLeafId))
    }
    return checkNotNull(discovered)
}

private suspend fun exchange(
    open: suspend () -> ByteStreamTransport,
    bytes: ByteArray,
    receive: suspend (JsonObject) -> Unit,
) {
    val transport =
        try {
            open()
        } catch (e: SshTransportException.HostKeyRejected) {
            throw HostKeyRejectedBeforeWrite(e)
        }
    try {
        var offset = 0
        while (offset < bytes.size) {
            val count = transport.write(bytes, offset, bytes.size - offset)
            check(count > 0)
            offset += count
        }
        val buffer = ByteArray(4096)
        val line = ByteArrayOutputStream()
        while (true) {
            val count = transport.read(buffer, 0, buffer.size)
            if (count < 0) break
            check(count > 0)
            for (index in 0 until count) {
                if (buffer[index] == '\n'.code.toByte()) {
                    val decoded =
                        Charsets.UTF_8
                            .newDecoder()
                            .decode(java.nio.ByteBuffer.wrap(line.toByteArray()))
                            .toString()
                    val obj = Json.parseToJsonElement(decoded) as? JsonObject ?: error("invalid record")
                    check(obj.toString() == decoded) { "expected compact JSON without duplicate keys" }
                    line.reset()
                    receive(obj)
                } else {
                    check(line.size() < MAX_LINE)
                    line.write(buffer[index].toInt())
                }
            }
        }
        check(line.size() == 0)
    } finally {
        transport.close()
    }
}

private fun identity(session: LiveSession): JsonObject =
    buildJsonObject {
        put("pid", session.process.pid)
        put("startTicks", session.process.startTicks)
        put("sessionId", session.session.value)
        put("leafId", session.leaf?.value?.let(::JsonPrimitive) ?: JsonNull)
    }

private fun JsonObject.verifiedSettledText(run: ChatRun): String {
    check(string("kind") == "status")
    check(string("phase") == "settled")
    val original = identity(run.session)
    check(this["acceptedIdentity"] == original)
    val current = this["currentIdentity"] as? JsonObject ?: error("missing current identity")
    val leaf = current.string("leafId")
    check(leaf.isNotEmpty() && JsonPrimitive(leaf) != original["leafId"])
    check(current - "leafId" == original - "leafId")
    return string("text").also { check(it.length <= MAX_TEXT && it.startsWith(run.text.value)) }
}

private fun JsonObject.string(key: String): String {
    val value = this[key] as? JsonPrimitive ?: error("missing $key")
    check(value.isString)
    return value.contentOrNull ?: error("missing $key")
}

private class Submission(
    private val request: RequestId,
) {
    private val token = UUID.randomUUID().toString()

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
