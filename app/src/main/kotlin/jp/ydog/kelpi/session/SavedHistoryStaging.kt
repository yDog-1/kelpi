package jp.ydog.kelpi.session

import jp.ydog.herdr.kt.transport.ByteStreamTransport
import jp.ydog.herdr.kt.transport.writeFully
import jp.ydog.kelpi.history.HistoryReader
import jp.ydog.kelpi.session.ForegroundConnection.Command.Continuation
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

internal const val CONTINUATION_SCRATCH = ".kelpi-continuation-v1"

internal data class StagingLocator(
    val hostId: UUID,
    val attempt: UUID,
)

internal sealed interface StagingResult<out T> {
    data class Confirmed<T>(
        val value: T,
    ) : StagingResult<T>

    /** No artifact was created by this request, or cleanup refused without deleting anything. */
    data object Refused : StagingResult<Nothing>

    /** Do not infer absence from a failed or missing acknowledgement. */
    data class Unknown(
        val locator: StagingLocator,
    ) : StagingResult<Nothing>
}

internal class StagedArtifactIdentity private constructor(
    val wire: String,
) {
    companion object {
        // Scratch (dev, inode), attempt (dev, inode, ctime), file (dev, inode, ctime, size).
        private val format = Regex("[0-9]{1,20}(:[0-9]{1,20}){8}")

        fun parse(wire: String): StagedArtifactIdentity? = wire.takeIf(format::matches)?.let(::StagedArtifactIdentity)
    }
}

/** Internal, opt-in write boundary. Creation of a selection or snapshot never calls it. */
internal class SavedHistoryStaging(
    private val hostId: UUID,
    private val connection: Any,
    private val readyScope: CoroutineScope,
    private val checkConnection: () -> Unit,
    private val exitedSuccessfully: suspend (ByteStreamTransport) -> Boolean,
    private val open: suspend (Continuation) -> ByteStreamTransport,
) {
    private val owner = Any()

    class Authorization internal constructor(
        private val owner: Any,
        internal val root: SavedHistoryRoot,
        internal val file: SavedHistoryFile,
        val locator: StagingLocator,
    ) {
        private val unused = AtomicBoolean(true)

        internal fun claim(by: Any): Boolean = by === owner && unused.compareAndSet(true, false)
    }

    class Receipt internal constructor(
        private val owner: Any,
        val locator: StagingLocator,
        val sourceRoot: SavedHistoryRoot,
        val sourceFile: SavedHistoryFile,
        internal val identity: StagedArtifactIdentity,
    ) {
        val privateInputRelativeToHome: String get() = "$CONTINUATION_SCRATCH/${locator.attempt}/input.jsonl"

        internal fun belongsTo(by: Any): Boolean = owner === by
    }

    /** Called explicitly by a future confirmed action, never by snapshot preparation. */
    fun authorize(
        root: SavedHistoryRoot,
        file: SavedHistoryFile,
    ): Authorization {
        checkReadyLease()
        require(root.path.substringBefore('/') != CONTINUATION_SCRATCH && file.wasListedBy(root, connection))
        require((file.sizeBytes ?: 0) in 1..HistoryReader.MAX_FILE_BYTES.toLong())
        return Authorization(owner, root, file, StagingLocator(hostId, UUID.randomUUID()))
    }

    suspend fun stage(
        authorization: Authorization,
        prepared: PreparedSavedHistory,
    ): StagingResult<Receipt> {
        if (prepared.hostId != hostId || prepared.root !== authorization.root || prepared.file !== authorization.file) {
            return StagingResult.Refused
        }
        if (!authorization.claim(owner)) return StagingResult.Refused
        val bytes = prepared.copyBytes()
        if (bytes.size !in 1..HistoryReader.MAX_FILE_BYTES || bytes.size.toLong() != prepared.file.sizeBytes) {
            return StagingResult.Refused
        }
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return exchange(
            authorization.locator,
            Continuation.Stage(authorization.locator.attempt, bytes.size),
            listOf(digest, bytes),
        ) { line ->
            val prefix = "STAGED ${digest.toHexString()} "
            if (!line.startsWith(prefix)) return@exchange null
            val identity = StagedArtifactIdentity.parse(line.removePrefix(prefix)) ?: return@exchange null
            if (identity.wire.substringAfterLast(':').toLongOrNull() != bytes.size.toLong()) return@exchange null
            Receipt(owner, authorization.locator, authorization.root, authorization.file, identity)
        }
    }

    suspend fun cleanup(receipt: Receipt): StagingResult<Unit> {
        if (!receipt.belongsTo(owner) || receipt.locator.hostId != hostId) return StagingResult.Refused
        val command = Continuation.Cleanup(receipt.locator.attempt, receipt.identity)
        return exchange(receipt.locator, command, listOf(byteArrayOf(1))) { if (it == "REMOVED") Unit else null }
    }

    private suspend fun <T : Any> exchange(
        locator: StagingLocator,
        command: Continuation,
        input: List<ByteArray>,
        confirmed: (String) -> T?,
    ): StagingResult<T> {
        val unknown = StagingResult.Unknown(locator)
        currentCoroutineContext().ensureActive()
        val opening = AtomicBoolean()
        val exchange =
            readyScope.async(start = CoroutineStart.LAZY) {
                try {
                    withTimeoutOrNull(15_000) {
                        checkReadyLease()
                        opening.set(true)
                        val transport = open(command)
                        try {
                            for (part in input) {
                                var offset = 0
                                while (offset < part.size) {
                                    currentCoroutineContext().ensureActive()
                                    checkReadyLease()
                                    val length = minOf(8192, part.size - offset)
                                    transport.writeFully(part, offset, length)
                                    offset += length
                                }
                            }
                            val buffer = ByteArray(256)
                            val reply = ByteArrayOutputStream()
                            while (true) {
                                val count = transport.read(buffer)
                                if (count == -1) break
                                check(count in 1..buffer.size && reply.size() + count <= 384)
                                reply.write(buffer, 0, count)
                            }
                            check(exitedSuccessfully(transport))
                            checkReadyLease()
                            val prefix = "${locator.attempt} "
                            val line = reply.toByteArray().decodeToString(throwOnInvalidSequence = true)
                            if (!line.startsWith(prefix) || !line.endsWith('\n')) return@withTimeoutOrNull unknown
                            val outcome = line.removePrefix(prefix).dropLast(1)
                            if (outcome == "REFUSED") return@withTimeoutOrNull StagingResult.Refused
                            confirmed(outcome)?.let { StagingResult.Confirmed(it) } ?: unknown
                        } finally {
                            transport.close()
                        }
                    } ?: unknown
                } catch (_: Exception) {
                    currentCoroutineContext().ensureActive()
                    if (opening.get()) unknown else StagingResult.Refused
                }
            }
        return try {
            try {
                exchange.await()
            } finally {
                // Caller cancellation must also cancel and join the ready lease's child.
                withContext(NonCancellable) { exchange.cancelAndJoin() }
            }.also {
                currentCoroutineContext().ensureActive()
                checkReadyLease()
            }
        } catch (_: Exception) {
            // Connection revocation is not caller cancellation or proof that no bytes arrived.
            currentCoroutineContext().ensureActive()
            if (opening.get()) unknown else StagingResult.Refused
        }
    }

    private fun checkReadyLease() {
        readyScope.ensureActive()
        checkConnection()
    }
}

internal fun savedHistoryContinuationCommand(command: Continuation): List<String> =
    listOf("python3", "-I", "-c", savedHistoryContinuationScript, command.attempt.toString()) +
        when (command) {
            is Continuation.Stage -> {
                require(command.size in 1..HistoryReader.MAX_FILE_BYTES)
                listOf("stage", command.size.toString())
            }

            is Continuation.Cleanup -> {
                listOf("cleanup", command.identity.wire)
            }
        }
