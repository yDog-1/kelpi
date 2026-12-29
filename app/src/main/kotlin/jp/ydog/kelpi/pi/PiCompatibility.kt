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
    Activity("activity", "pi-activity-v1"),
    History("history-v1", "branch-page-v1"),
}

internal sealed interface PiCapabilityMetadata {
    data object Absent : PiCapabilityMetadata

    data object Malformed : PiCapabilityMetadata

    data class Present(
        val operations: JsonObject,
    ) : PiCapabilityMetadata
}

internal enum class PiCompatibility {
    Supported,
    MissingOrIncompatible,
    Unknown,
}

/**
 * Evaluates one operation for one verified endpoint, independently of release and protocol numbers.
 * History evidence must come from a read bound to the same session, not an Inbox or history UI fallback.
 */
internal fun piCompatibility(
    operation: PiOperation,
    attachment: PiAttachment?,
    history: LiveHistoryResult? = null,
): PiCompatibility {
    // A failed discovery supplies no attachment. A helper identity outside the production
    // StreamLocal contract is not evidence of that contract's operations either.
    if (attachment?.production != true) return PiCompatibility.Unknown
    val advertised = (attachment.capabilities as? PiCapabilityMetadata.Present)?.operations?.get(operation.wireName)
    if (advertised != null) {
        val schema = (advertised as? JsonPrimitive)?.takeIf { it.isString }?.content
        return when {
            schema == operation.schema -> PiCompatibility.Supported
            advertised == JsonPrimitive(false) || !schema.isNullOrBlank() -> PiCompatibility.MissingOrIncompatible
            else -> PiCompatibility.Unknown
        }
    }
    // A verified legacy identity establishes the baseline chat contract even when busy.
    return when (operation) {
        PiOperation.History -> legacyHistoryCompatibility(attachment.capabilities, history)
        PiOperation.Activity -> if (attachment.reportedActivity != null) PiCompatibility.Supported else PiCompatibility.Unknown
        PiOperation.Identity, PiOperation.Prompt, PiOperation.Status -> PiCompatibility.Supported
    }
}

private fun legacyHistoryCompatibility(
    capabilities: PiCapabilityMetadata,
    history: LiveHistoryResult?,
): PiCompatibility =
    when {
        history is LiveHistoryResult.Page -> PiCompatibility.Supported
        history == LiveHistoryResult.Unsupported && capabilities == PiCapabilityMetadata.Absent -> PiCompatibility.MissingOrIncompatible
        else -> PiCompatibility.Unknown
    }

internal fun JsonObject.piCapabilities(): PiCapabilityMetadata =
    when (val field = this["capabilities"]) {
        null -> PiCapabilityMetadata.Absent
        is JsonObject -> PiCapabilityMetadata.Present(field)
        else -> PiCapabilityMetadata.Malformed
    }
