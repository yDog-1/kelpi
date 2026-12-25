package jp.ydog.kelpi.session

internal data class CoreInventory(
    val targets: List<TerminalTarget>? = null,
    val freshness: InventoryFreshness = InventoryFreshness.UNKNOWN,
    val layout: LayoutState = LayoutState(),
)
