package jp.ydog.kelpi.session

import jp.ydog.herdr.kt.transport.ByteStreamTransport
import jp.ydog.kelpi.session.ForegroundConnection.Command
import kotlinx.coroutines.withTimeoutOrNull

private const val UNIX_PATH_MAX_BYTES = 107
private const val PI_SOCKET_DIR = ".kelpi-pi"

internal fun savedHostCoreConnection(open: suspend (Command) -> ByteStreamTransport): CoreConnection =
    CoreConnection(
        openCore = { open(Command.CORE) },
        inventorySource = ::observeCoreInventory,
        openSocket = { pid -> openVerifiedPiSocket(pid, open) },
    )

internal suspend fun openVerifiedPiSocket(
    pid: Int,
    open: suspend (Command) -> ByteStreamTransport,
): ByteStreamTransport {
    require(pid > 0)
    val path =
        checkNotNull(
            withTimeoutOrNull(10_000) { readVerifiedPiSocket(open(Command.VerifyPiSocketPath(pid)), pid) },
        ) { "Pi socket verification timed out" }
    return open(Command.PiSocket(path))
}

private suspend fun readVerifiedPiSocket(
    transport: ByteStreamTransport,
    pid: Int,
): String {
    try {
        val output = ByteArray(UNIX_PATH_MAX_BYTES + 2)
        var size = 0
        while (size < output.size) {
            val read = transport.read(output, size, output.size - size)
            if (read == -1) break
            check(read in 1..(output.size - size))
            size += read
        }
        check(size in 2 until output.size && output[size - 1] == '\n'.code.toByte()) { "Pi socket path not verified" }
        val path = output.decodeToString(endIndex = size - 1, throwOnInvalidSequence = true)
        val suffix = "/$PI_SOCKET_DIR/$pid.sock"
        val home = path.removeSuffix(suffix)
        check(path.endsWith(suffix) && home.startsWith('/') && path.none { it < ' ' || it == '\u007f' })
        check(home.drop(1).split('/').none { it.isEmpty() || it == "." || it == ".." })
        return path
    } finally {
        transport.close()
    }
}

internal fun piSocketVerificationCommand(pid: Int): List<String> {
    require(pid > 0)
    return listOf("sh", "-c", verifyPiSocket, "kelpi-verify-pi-socket", pid.toString())
}

// Walk from the root down using lstat (GNU stat without -L). A checked parent
// prevents other accounts from swapping the next entry between inspection and forwarding.
private val verifyPiSocket =
    $$"""
    set -eu
    export LC_ALL=C
    uid=$(id -u)
    passwd=$(getent passwd "$uid")
    IFS=: read -r login password account_uid gid gecos home shell <<EOF
    $passwd
    EOF
    [ "$account_uid" = "$uid" ] || exit 1
    case "$home" in /*) ;; *) exit 1 ;; esac
    case "$home/" in *//*|*/./*|*/../*|*[[:cntrl:]]*) exit 1 ;; esac
    dir="$home/$$PI_SOCKET_DIR"
    path="$dir/$1.sock"
    [ "${#path}" -le $$UNIX_PATH_MAX_BYTES ] || exit 1

    metadata() {
        info=$(stat -c '%u %f' -- "$1" 2>/dev/null) || exit 1
        owner=${info%% *}
        mode=$((0x${info#* }))
    }
    protected_dir() {
        metadata "$1"
        [ "$((mode & 0170000))" -eq "$((0040000))" ] && [ "$((mode & 0022))" -eq 0 ] || exit 1
    }

    protected_dir /
    [ "$owner" = 0 ] || exit 1
    parent=
    remaining=${home#/}
    while [ -n "$remaining" ]; do
        part=${remaining%%/*}
        parent="$parent/$part"
        protected_dir "$parent"
        [ "$owner" = 0 ] || [ "$owner" = "$uid" ] || exit 1
        case "$remaining" in */*) remaining=${remaining#*/} ;; *) remaining= ;; esac
    done
    [ "$owner" = "$uid" ] || exit 1
    metadata "$dir"
    [ "$owner" = "$uid" ] && [ "$mode" -eq "$((0040700))" ] || exit 1
    metadata "$path"
    [ "$owner" = "$uid" ] && [ "$mode" -eq "$((0140600))" ] || exit 1
    printf '%s\n' "$path"
    """.trimIndent()
