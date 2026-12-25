package jp.ydog.kelpi.session

internal fun chatFixtureSessions(): List<SessionOption> =
    listOf(
        LiveSession(TerminalTarget(TerminalId("debug:chat")), PiProcess(42, "123"), PiSessionId("debug-session"), BranchLeafId("leaf")),
        LiveSession(TerminalTarget(TerminalId("debug:other")), PiProcess(43, "124"), PiSessionId("debug-other"), null),
    ).map { SessionOption(it.terminal, it) }
