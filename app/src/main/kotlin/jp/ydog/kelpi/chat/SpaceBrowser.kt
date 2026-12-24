package jp.ydog.kelpi.chat

import jp.ydog.herdr.kt.compat.herdrapp.LayoutNode
import jp.ydog.herdr.kt.compat.herdrapp.LayoutSnapshot
import jp.ydog.kelpi.session.SessionOption

internal sealed interface SpaceScope {
    data object Flat : SpaceScope

    data class Space(
        val id: String,
    ) : SpaceScope

    data object Unplaced : SpaceScope
}

internal data class BrowserGroup(
    val name: String,
    val scope: SpaceScope,
    val sessions: List<SessionOption>,
)

internal fun browserGroups(
    layout: LayoutSnapshot?,
    sessions: List<SessionOption>,
): List<BrowserGroup> {
    val groups = mutableListOf(BrowserGroup("All terminals", SpaceScope.Flat, sessions))
    if (layout == null || layout.spaces.isEmpty()) return groups
    val byId = sessions.associateBy { it.terminal.id.value }
    val spaceIdCounts = layout.spaces.groupingBy { it.id }.eachCount()
    for (space in layout.spaces) {
        if (spaceIdCounts.getValue(space.id) != 1) continue
        val addresses =
            space.tabs.flatMap { it.root?.addresses().orEmpty() + it.labelOnlyTerminals.map { terminal -> terminal.address } } +
                space.labelOnlyTerminals.map { it.address }
        val options = addresses.distinct().mapNotNull(byId::get)
        groups.add(BrowserGroup(space.name.ifEmpty { space.id }, SpaceScope.Space(space.id), options))
    }
    val unplaced =
        layout.unplaced
            .map { it.address }
            .distinct()
            .mapNotNull(byId::get)
    if (unplaced.isNotEmpty()) groups.add(BrowserGroup("Unplaced", SpaceScope.Unplaced, unplaced))
    return groups
}

private fun LayoutNode.addresses(): List<String> {
    val addresses =
        when (this) {
            is LayoutNode.TerminalPane -> listOfNotNull(terminal?.address)
            is LayoutNode.Container -> children.flatMap { it.addresses() }
            is LayoutNode.ModPane, is LayoutNode.Unknown -> emptyList()
        }
    return addresses + floating.flatMap { it.addresses() }
}
