package jp.ydog.kelpi.inbox

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import jp.ydog.kelpi.R
import jp.ydog.kelpi.chat.ChatController
import jp.ydog.kelpi.chat.ChatRoute
import jp.ydog.kelpi.persistence.DraftController
import jp.ydog.kelpi.persistence.InMemoryDraftPersistence
import jp.ydog.kelpi.persistence.draftIoDispatcher
import jp.ydog.kelpi.session.ChatSessionKey
import jp.ydog.kelpi.session.FakeSessionClient
import jp.ydog.kelpi.session.LiveSession
import jp.ydog.kelpi.session.PiProcess
import jp.ydog.kelpi.session.PiSessionId
import jp.ydog.kelpi.session.SessionOption
import jp.ydog.kelpi.session.TerminalId
import jp.ydog.kelpi.session.TerminalTarget
import jp.ydog.kelpi.session.chatFixtureSessions
import jp.ydog.kelpi.transport.HostTrustState
import kotlinx.coroutines.flow.MutableStateFlow

class InboxFixtureActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (intent.getBooleanExtra("metadata", false)) {
            setContent { InboxMetadataFixture(PreferenceInboxMetadata(applicationContext)) }
            return
        }
        val fixture = InboxFixture()
        val client = FakeSessionClient(fixture.sessions)
        setContent {
            val scope = rememberCoroutineScope()
            val chat =
                remember {
                    ChatController(
                        client,
                        DraftController(InMemoryDraftPersistence(), scope, draftIoDispatcher),
                        scope,
                        MutableStateFlow(HostTrustState.Snapshot()),
                    )
                }
            val sessions by client.sessions.collectAsState()
            var opened by remember { mutableStateOf<ChatSessionKey?>(null) }
            val agent = opened
            BackHandler(enabled = agent != null) { opened = null }
            MaterialTheme {
                Surface(Modifier.fillMaxSize()) {
                    Column(Modifier.systemBarsPadding()) {
                        Text("Synthetic Inbox · no host connection", Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
                        if (agent == null) {
                            val hasCedar = fixture.cedar in sessions
                            TextButton(onClick = {
                                client.updateSessions(if (hasCedar) fixture.sessions - fixture.cedar else fixture.sessions)
                            }) { Text(if (hasCedar) "Omit Cedar from snapshot" else "Restore Cedar to snapshot") }
                            InboxScreen(
                                entries =
                                    inboxRows(
                                        sessions,
                                        fixture.observations,
                                    ).map { InboxEntry(it.agent, it, fixture.names.getValue(it.agent)) },
                                emptyState = InboxEmptyState.ConfirmedEmpty,
                                onOpen = { target -> if (chat.selectAgent(target)) opened = target },
                                modifier = Modifier.weight(1f),
                            )
                        } else {
                            TextButton(onClick = { opened = null }) { Text(stringResource(R.string.inbox_back)) }
                            Text(
                                fixture.names.getValue(agent),
                                modifier = Modifier.padding(horizontal = 24.dp),
                                style = MaterialTheme.typography.titleLarge,
                            )
                            ChatRoute(chat, agent = agent)
                        }
                    }
                }
            }
        }
    }
}

private class InboxFixture {
    private val shared = chatFixtureSessions()
    val cedar = option("cedar", 44)
    private val agents =
        listOf(
            Agent("Cedar", cedar, InboxObservation(InboxStatus.Working)),
            Agent("Elm", option("elm", 46)),
            Agent("Birch", shared[1], InboxObservation(InboxStatus.Done)),
            Agent("Dune", option("dune", 45), InboxObservation(InboxStatus.Idle)),
            Agent("Fjord", option("fjord", 47), InboxObservation(InboxStatus.Working, stale = true)),
            Agent("Atlas", shared[0], InboxObservation(InboxStatus.NeedsYou)),
        )
    val sessions = agents.map { it.option }
    val names = agents.associate { it.key to it.name }
    val observations = agents.mapNotNull { agent -> agent.observation?.let { agent.key to it } }.toMap()

    private data class Agent(
        val name: String,
        val option: SessionOption,
        val observation: InboxObservation? = null,
    ) {
        val key = checkNotNull(option.chat).key
    }

    private fun option(
        name: String,
        pid: Int,
    ): SessionOption {
        val terminal = TerminalTarget(TerminalId("debug:$name"))
        return SessionOption(terminal, LiveSession(terminal, PiProcess(pid, "125"), PiSessionId("debug-$name"), null))
    }
}
