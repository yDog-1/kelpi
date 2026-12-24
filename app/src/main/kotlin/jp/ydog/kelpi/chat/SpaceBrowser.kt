package jp.ydog.kelpi.chat

import jp.ydog.herdr.kt.compat.herdrapp.LayoutSnapshot
import jp.ydog.kelpi.session.SessionOption
import jp.ydog.kelpi.session.terminalAddresses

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
        val options = space.terminalAddresses().distinct().mapNotNull(byId::get)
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
