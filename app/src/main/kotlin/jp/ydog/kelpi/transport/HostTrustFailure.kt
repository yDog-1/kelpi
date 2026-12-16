package jp.ydog.kelpi.transport

import java.io.IOException

/** Thrown by a transport opener when SSH rejects the host key before opening the stream. */
class HostTrustFailure(
    val reason: Reason,
) : IOException("SSH host key ${reason.name.lowercase()}") {
    enum class Reason { UNKNOWN, CHANGED }
}

internal interface HostTrustState {
    val trustFailure: HostTrustFailure.Reason?

    data class Snapshot(
        override val trustFailure: HostTrustFailure.Reason? = null,
    ) : HostTrustState
}
