package jp.ydog.kelpi.chat

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import jp.ydog.kelpi.persistence.DraftController
import jp.ydog.kelpi.persistence.InMemoryDraftPersistence
import jp.ydog.kelpi.persistence.draftIoDispatcher
import jp.ydog.kelpi.session.BranchLeafId
import jp.ydog.kelpi.session.ChatRun
import jp.ydog.kelpi.session.ChatText
import jp.ydog.kelpi.session.FakeSessionClient
import jp.ydog.kelpi.session.LiveSession
import jp.ydog.kelpi.session.PiProcess
import jp.ydog.kelpi.session.PiSessionId
import jp.ydog.kelpi.session.RequestId
import jp.ydog.kelpi.session.SendOutcome
import jp.ydog.kelpi.session.SessionClient
import jp.ydog.kelpi.session.SessionOption
import jp.ydog.kelpi.session.TerminalId
import jp.ydog.kelpi.session.TerminalTarget
import jp.ydog.kelpi.session.TextCompleteness
import jp.ydog.kelpi.transport.HostTrustState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow

class ChatDriverActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val terminal = TerminalTarget(TerminalId("debug:chat"))
        val live = LiveSession(terminal, PiProcess(42, "123"), PiSessionId("debug-session"), BranchLeafId("leaf"))
        val other = TerminalTarget(TerminalId("debug:other"))
        val otherLive = LiveSession(other, PiProcess(43, "124"), PiSessionId("debug-other"), null)
        val terminalOnly = TerminalTarget(TerminalId("debug:terminal-only"))
        val client =
            FakeSessionClient(listOf(SessionOption(terminal, live), SessionOption(other, otherLive), SessionOption(terminalOnly, null)))
        var gate: CompletableDeferred<Unit>? = null
        val delayedClient =
            object : SessionClient by client {
                override suspend fun send(
                    session: LiveSession,
                    request: RequestId,
                    text: String,
                ): SendOutcome {
                    gate?.await()
                    return client.send(session, request, text)
                }
            }
        setContent {
            val scope = rememberCoroutineScope()
            val chat =
                remember(delayedClient) {
                    ChatController(
                        delayedClient,
                        DraftController(InMemoryDraftPersistence(), scope, draftIoDispatcher),
                        scope,
                        MutableStateFlow(HostTrustState.Snapshot()),
                    )
                }
            var outcome by remember { mutableStateOf("Accepted") }
            var terminalOpened by remember { mutableStateOf(false) }
            MaterialTheme {
                Column(Modifier.fillMaxSize().systemBarsPadding()) {
                    Text("Terminal actions are simulated; no remote interaction.")
                    Text("Fake send outcome: $outcome")
                    Row(Modifier.horizontalScroll(rememberScrollState())) {
                        Button(onClick = {
                            client.nextOutcome = SendOutcome.Accepted
                            outcome = "Accepted"
                        }) { Text("Accept") }
                        Button(onClick = {
                            client.nextOutcome = SendOutcome.Rejected("Debug rejection")
                            outcome = "Rejected"
                        }) { Text("Reject") }
                        Button(onClick = {
                            client.nextOutcome = SendOutcome.Unknown
                            outcome = "Unknown"
                        }) { Text("Unknown") }
                    }
                    Row(Modifier.horizontalScroll(rememberScrollState())) {
                        Button(onClick = {
                            client.nextOutcome = SendOutcome.Stale
                            outcome = "Stale"
                        }) { Text("Stale") }
                        Button(onClick = { gate = CompletableDeferred() }) { Text("Hold") }
                        Button(onClick = {
                            gate?.complete(Unit)
                            gate = null
                        }) { Text("Release") }
                    }
                    Row(Modifier.horizontalScroll(rememberScrollState())) {
                        Button(onClick = {
                            client.lastSubmission?.let { (session, request) ->
                                client.updateRun(ChatRun.Receiving(session, request, ChatText("Streaming response")))
                            }
                        }) { Text("Stream") }
                        Button(onClick = {
                            client.lastSubmission?.let { (session, request) ->
                                client.updateRun(
                                    ChatRun.Settled(session, request, ChatText("Settled response"), TextCompleteness.Complete),
                                )
                            }
                        }) { Text("Settle") }
                        Button(onClick = {
                            client.lastSubmission?.let { (session, request) ->
                                client.updateRun(ChatRun.Interrupted(session, request, ChatText("Interrupted response")))
                            }
                        }) { Text("Interrupt") }
                    }
                    if (terminalOpened) Text("Terminal requested")
                    ChatScreen(chat, onTerminal = { terminalOpened = true })
                }
            }
        }
    }
}
