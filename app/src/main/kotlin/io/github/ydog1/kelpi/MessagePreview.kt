package io.github.ydog1.kelpi

internal fun messagePreview(draft: String): String? = draft.trim().ifEmpty { null }
