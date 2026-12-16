package jp.ydog.kelpi.setup

import org.junit.Assert.assertEquals
import org.junit.Test

class KeyPickerResultTest {
    @Test
    fun documentWithNoActiveOperationRequestsRetryWithoutImportingOrCancelling() {
        assertEquals(listOf("retry"), effects(document = "selected", operation = null))
    }

    @Test
    fun cancellationWithNoActiveOperationDoesNothing() {
        assertEquals(emptyList<String>(), effects(document = null, operation = null))
    }

    @Test
    fun pickerResultsDoNotInterruptLoadingOrRequestRetry() {
        assertEquals(emptyList<String>(), effects(document = "selected", operation = KeyOperation.Loading))
        assertEquals(emptyList<String>(), effects(document = null, operation = KeyOperation.Loading))
    }

    @Test
    fun matchedCancellationEndsThePickWithoutImportingOrRequestingRetry() {
        assertEquals(listOf("cancel"), effects(document = null, operation = KeyOperation.Picking))
    }

    @Test
    fun matchedDocumentImportsTheSelection() {
        assertEquals(listOf("import selected"), effects(document = "selected", operation = KeyOperation.Picking))
    }

    private fun effects(
        document: String?,
        operation: KeyOperation?,
    ): List<String> =
        buildList {
            handleKeyPickerResult(
                document = document,
                operation = operation,
                onImport = { add("import $it") },
                onCancel = { add("cancel") },
                onUnmatchedDocument = { add("retry") },
            )
        }
}
