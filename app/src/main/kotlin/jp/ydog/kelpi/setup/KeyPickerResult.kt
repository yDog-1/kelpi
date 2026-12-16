package jp.ydog.kelpi.setup

internal enum class KeyOperation { Picking, Loading }

internal fun <Document : Any> handleKeyPickerResult(
    document: Document?,
    operation: KeyOperation?,
    onImport: (Document) -> Unit,
    onCancel: () -> Unit,
    onUnmatchedDocument: () -> Unit,
) {
    when (operation) {
        KeyOperation.Picking -> if (document == null) onCancel() else onImport(document)
        KeyOperation.Loading -> Unit
        null -> if (document != null) onUnmatchedDocument()
    }
}
