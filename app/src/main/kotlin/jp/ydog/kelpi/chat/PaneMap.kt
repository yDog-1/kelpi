package jp.ydog.kelpi.chat

import jp.ydog.herdr.kt.compat.herdrapp.DocumentSource
import jp.ydog.herdr.kt.compat.herdrapp.LayoutNode
import jp.ydog.herdr.kt.compat.herdrapp.LayoutSnapshot
import jp.ydog.kelpi.session.SessionOption
import jp.ydog.kelpi.session.TerminalId
import jp.ydog.kelpi.session.TerminalTarget

internal sealed interface TerminalDestination {
    val target: TerminalTarget

    data class Direct(
        override val target: TerminalTarget,
    ) : TerminalDestination

    data class Pane(
        val route: PaneRoute,
    ) : TerminalDestination {
        override val target get() = TerminalTarget(route.terminal)
    }
}

internal class PaneUnavailable : Exception()

// Core's id_shaped grammar (d21484342, terminals.rs) for unqualified terminal IDs.
private val localTerminalId = Regex("t[1-9][0123456789bcdfghjkmnpqrstvwxyz]*")

internal data class PaneRoute(
    val space: String,
    val tab: String,
    val pane: String,
    val terminal: TerminalId,
)

internal data class PaneMapRow(
    val space: String,
    val tab: String,
    val pane: String,
    val description: String,
    val route: PaneRoute?,
)

internal fun paneMap(
    layout: LayoutSnapshot?,
    sessions: List<SessionOption>,
): List<PaneMapRow> {
    if (layout?.source != DocumentSource.SUPPORTED) return emptyList()
    val rows = mutableListOf<PaneMapRow>()
    val spaces = layout.spaces.groupingBy { it.id }.eachCount()
    val nodeCounts = mutableMapOf<Triple<String, String, String>, Int>()
    for (space in layout.spaces) {
        val tabs = space.tabs.groupingBy { it.id }.eachCount()
        if (space.tabs.isEmpty() && space.labelOnlyTerminals.isEmpty()) {
            rows.add(PaneMapRow(space.name.ifBlank { space.id }, "", "", "No panes exposed", null))
        }
        for (tab in space.tabs) {
            val start = rows.size

            fun visit(node: LayoutNode) {
                val nodeKey = Triple(space.id, tab.id, node.id.value)
                nodeCounts[nodeKey] = (nodeCounts[nodeKey] ?: 0) + 1
                when (node) {
                    is LayoutNode.Container -> {
                        node.children.forEach(::visit)
                    }

                    is LayoutNode.TerminalPane -> {
                        val id = node.id.value
                        val address = node.address.value
                        val option = sessions.singleOrNull { it.terminal.id.value == address }
                        val isLocalId = localTerminalId.matches(address)
                        val route =
                            if (space.id.isNotBlank() && tab.id.isNotBlank() && id.isNotBlank() &&
                                spaces[space.id] == 1 && tabs[tab.id] == 1 && node.terminal?.address == address && option != null &&
                                isLocalId
                            ) {
                                PaneRoute(space.id, tab.id, id, option.terminal.id)
                            } else {
                                null
                            }
                        val description =
                            when {
                                !isLocalId -> "Remote or named terminal unavailable: $address"
                                option == null || node.terminal == null -> "Unavailable: $address"
                                else -> address
                            }
                        rows.add(PaneMapRow(space.name.ifBlank { space.id }, tab.name.ifBlank { tab.id }, id, description, route))
                    }

                    is LayoutNode.ModPane -> {
                        rows.add(PaneMapRow(space.name, tab.name, node.id.value, "Unsupported: ${node.name}", null))
                    }

                    is LayoutNode.Unknown -> {
                        rows.add(PaneMapRow(space.name, tab.name, node.id.value, "Unsupported: ${node.type}", null))
                    }
                }
                node.floating.forEach(::visit)
            }
            tab.root?.let(::visit)
            tab.labelOnlyTerminals.forEach { rows.add(PaneMapRow(space.name, tab.name, "", "Label only: ${it.address}", null)) }
            if (rows.size == start) rows.add(PaneMapRow(space.name, tab.name, "", "No panes exposed", null))
        }
        space.labelOnlyTerminals.forEach { rows.add(PaneMapRow(space.name, "", "", "Label only: ${it.address}", null)) }
    }
    return rows.map { row ->
        val route = row.route
        if (route != null && nodeCounts[Triple(route.space, route.tab, route.pane)] != 1) row.copy(route = null) else row
    }
}
