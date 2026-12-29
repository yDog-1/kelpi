package jp.ydog.kelpi.pi

import jp.ydog.kelpi.history.LiveHistoryResult
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

internal enum class PiOperation(
    val wireName: String,
    val schema: String,
) {
    Identity("identity", "kelpi-streamlocal-v1"),
    Prompt("prompt-v4", "prompt-v4"),
    Status("status", "settlement-v4"),
    History("history-v1", "branch-page-v1"),
}

internal enum class PiCompatibility {
    Supported,
    MissingOrIncompatible,
    Unknown,
}

/** Evaluates one operation for one verified endpoint, independently of release and protocol numbers. */
internal fun piCompatibility(
    operation: PiOperation,
    attachment: PiAttachment?,
    history: LiveHistoryResult? = null,
): PiCompatibility {
    // A failed discovery supplies no attachment. A helper identity outside the production
    // StreamLocal contract is not evidence of that contract's operations either.
    if (attachment?.production != true) return PiCompatibility.Unknown
    val advertised = attachment.capabilities?.get(operation.wireName)
    if (advertised != null) {
        val schema = (advertised as? JsonPrimitive)?.takeIf { it.isString }?.content
        return when {
            schema == operation.schema -> PiCompatibility.Supported
            advertised == JsonPrimitive(false) || !schema.isNullOrBlank() -> PiCompatibility.MissingOrIncompatible
            else -> PiCompatibility.Unknown
        }
    }
    // The verified legacy StreamLocal identity comes from the existing chat contract.
    // A busy Pi may omit its permit; that is not a change in supported operations.
    if (operation != PiOperation.History) return PiCompatibility.Supported
    return when (history) {
        is LiveHistoryResult.Page -> PiCompatibility.Supported
        LiveHistoryResult.Unsupported -> PiCompatibility.MissingOrIncompatible
        else -> PiCompatibility.Unknown
    }
}

internal fun JsonObject.piCapabilities(): JsonObject? = this["capabilities"] as? JsonObject
