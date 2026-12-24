package jp.ydog.kelpi.session

import jp.ydog.herdr.kt.compat.herdrapp.DocumentSource
import jp.ydog.herdr.kt.compat.herdrapp.LayoutNode
import jp.ydog.herdr.kt.compat.herdrapp.LayoutSnapshot
import jp.ydog.herdr.kt.compat.herdrapp.LayoutSpace
import jp.ydog.herdr.kt.compat.herdrapp.LayoutTab

internal fun LayoutSnapshot.hasPaneMembership(
    spaceId: String,
    address: String,
): Boolean =
    source == DocumentSource.SUPPORTED &&
        spaces.singleOrNull { it.id == spaceId }?.tabs?.any { address in it.paneAddresses() } == true

internal fun LayoutSpace.terminalAddresses(): List<String> =
    tabs.flatMap { it.paneAddresses() + it.labelOnlyTerminals.map { terminal -> terminal.address } } +
        labelOnlyTerminals.map { it.address }

internal fun LayoutTab.paneAddresses(): List<String> = root?.addresses().orEmpty()

private fun LayoutNode.addresses(): List<String> {
    val addresses =
        when (this) {
            is LayoutNode.TerminalPane -> listOfNotNull(terminal?.address)
            is LayoutNode.Container -> children.flatMap { it.addresses() }
            is LayoutNode.ModPane, is LayoutNode.Unknown -> emptyList()
        }
    return addresses + floating.flatMap { it.addresses() }
}
