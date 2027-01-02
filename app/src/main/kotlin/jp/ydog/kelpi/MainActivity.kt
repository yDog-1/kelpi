package jp.ydog.kelpi

import android.content.ActivityNotFoundException
import android.os.Build
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import jp.ydog.kelpi.hoststorage.SavedHostOwner.PiAction
import jp.ydog.kelpi.hoststorage.piManagementTarget
import jp.ydog.kelpi.inbox.ConnectedInbox
import jp.ydog.kelpi.inbox.InboxHost
import jp.ydog.kelpi.session.ForegroundConnection
import jp.ydog.kelpi.setup.HostKeyCheck
import jp.ydog.kelpi.setup.HostKeyVerificationDialog
import jp.ydog.kelpi.setup.SetupScreen
import jp.ydog.kelpi.setup.SshEndpoint
import jp.ydog.kelpi.setup.readSshConfigDocument
import jp.ydog.kelpi.terminal.TerminalComposerDialog
import java.util.UUID

class MainActivity : ComponentActivity() {
    private lateinit var model: LauncherViewModel
    private val configPicker =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            val resolver = applicationContext.contentResolver
            model.configPickReturned(
                uri?.let { document ->
                    { readSshConfigDocument(resolver, document) }
                },
            )
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val restoredConfigPickId = savedStateRegistry.consumeRestoredStateForKey(CONFIG_PICK_STATE)?.getString(CONFIG_PICK_ID)
        model =
            ViewModelProvider(
                this,
                object : ViewModelProvider.Factory {
                    @Suppress("UNCHECKED_CAST")
                    override fun <T : ViewModel> create(modelClass: Class<T>): T =
                        LauncherViewModel(applicationContext, restoredConfigPickId) as T
                },
            )[LauncherViewModel::class.java]
        savedStateRegistry.registerSavedStateProvider(CONFIG_PICK_STATE) {
            Bundle().apply { model.configPickId?.let { putString(CONFIG_PICK_ID, it) } }
        }
        enableEdgeToEdge()
        setContent {
            val colors = if (isSystemInDarkTheme()) darkColorScheme() else lightColorScheme()
            MaterialTheme(colorScheme = colors) { LauncherScreen(model, ::chooseConfig, ::startConnection) }
        }
    }

    override fun onStart() {
        super.onStart()
        Log.i("KelpiConnection", "activity visible")
    }

    override fun onStop() {
        super.onStop()
        Log.i("KelpiConnection", "activity hidden")
    }

    override fun onDestroy() {
        if (isFinishing) model.finishConfigPick()
        super.onDestroy()
    }

    private fun chooseConfig() {
        if (!model.beginConfigPick()) return
        try {
            configPicker.launch(arrayOf("*/*"))
        } catch (_: ActivityNotFoundException) {
            model.configPickerUnavailable()
        }
    }

    private fun startConnection(id: UUID): Boolean {
        if (!lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return false
        return SshConnectionService.start(this, id)
    }
}

private const val CONFIG_PICK_STATE = "ssh-config-picker"
private const val CONFIG_PICK_ID = "id"

@Composable
private fun LauncherScreen(
    model: LauncherViewModel,
    chooseConfig: () -> Unit,
    startConnection: (UUID) -> Boolean,
) {
    val state = model.state.collectAsState().value
    val requestedHosts = SshConnectionService.requestedHostIds.collectAsState(initial = emptySet()).value
    val pendingRemoval = state.pendingRemoval
    val savedHostId = state.id
    val setupDraft = state.setupDraft
    var removalSubject by remember { mutableStateOf<UUID?>(null) }
    var notificationSettingsOpen by remember { mutableStateOf(false) }
    var inboxOpen by remember(savedHostId) { mutableStateOf(false) }
    var hostPickerOpen by remember { mutableStateOf(false) }
    var piManagementOpen by remember(savedHostId) { mutableStateOf(false) }
    val openInbox = { inboxOpen = true }
    val terminalComposer = model.terminalComposer
    Scaffold { padding ->
        Column(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding)) {
            when {
                state.loading -> {
                    Text("Loading saved host…", Modifier.padding(24.dp))
                }

                pendingRemoval != null -> {
                    Column(Modifier.padding(24.dp)) {
                        Text(state.error ?: "Host removal is incomplete.")
                        Button(
                            onClick = { model.retryRemoval(pendingRemoval) },
                            enabled = !state.busy,
                            modifier = Modifier.testTag("retry-removal"),
                        ) { Text("Retry removal") }
                    }
                }

                savedHostId == null && state.error != null -> {
                    Column(Modifier.padding(24.dp)) {
                        Text(state.error.orEmpty())
                        Button(onClick = model::retryLoad, modifier = Modifier.testTag("retry-load")) { Text("Retry") }
                    }
                }

                setupDraft != null -> {
                    SetupScreen(
                        draft = setupDraft,
                        saving = state.busy,
                        configPick =
                            state.configPick
                                ?.state
                                ?.collectAsState()
                                ?.value,
                        onChooseConfig = chooseConfig,
                        onSubmit = { model.save(it, startConnection) },
                        onNotificationSettings = { notificationSettingsOpen = true },
                        onCancelAdd = if (savedHostId != null) model::cancelAddHost else null,
                    )
                }

                inboxOpen && savedHostId != null -> {
                    ConnectedInbox(state.inboxHosts, onBack = { inboxOpen = false })
                }

                savedHostId != null -> {
                    val access = state.access
                    val live = access?.live
                    val terminal = live?.terminal
                    val chatState =
                        live
                            ?.chat
                            ?.state
                            ?.collectAsState()
                            ?.value
                    val piState = model.piHosts.collectAsState().value[savedHostId]
                    val trust = access?.summary?.trustFailure ?: chatState?.trustFailure
                    val selectedPi = if (trust == null && chatState != null) live.piManagementTarget(chatState) else null
                    LaunchedEffect(savedHostId) { model.loadPiSetting(savedHostId) }
                    LaunchedEffect(savedHostId, selectedPi, piState?.setting, piState?.busy) {
                        if (piState?.setting?.enabled == true && selectedPi != null) {
                            model.managePi(savedHostId, PiAction.Reconcile, selectedPi, automatic = true)
                        }
                    }
                    val profile = state.profile
                    if (piManagementOpen && profile != null) {
                        PiManagementDialog(
                            profile = profile,
                            state = piState,
                            selectedPi = selectedPi,
                            setManagement = { directory, enabled -> model.setPiManagement(savedHostId, directory, enabled) },
                            run = { action -> model.managePi(savedHostId, action, selectedPi) },
                            reload = { model.loadPiSetting(savedHostId) },
                            dismiss = { piManagementOpen = false },
                        )
                    }
                    val status = access?.summary?.status ?: ForegroundConnection.Status.DISCONNECTED
                    val canReplaceKey =
                        trust != null && status == ForegroundConnection.Status.DISCONNECTED &&
                            !state.busy && piState?.busy != true && savedHostId !in requestedHosts
                    val replacementCheck = remember(profile, canReplaceKey) { HostKeyCheck() }
                    if (canReplaceKey && profile != null) {
                        HostKeyVerificationDialog(
                            replacementCheck,
                            approve = { attempt, key ->
                                replacementCheck.approve(attempt, key)?.let { model.replaceRejectedKey(profile, it) }
                            },
                            previousFingerprint = profile.fingerprint,
                        )
                    }
                    val controls =
                        launcherControls(
                            status,
                            state.busy,
                            removalPending = false,
                            terminal != null,
                            trust,
                        )
                    BoxWithConstraints(Modifier.fillMaxSize().imePadding()) {
                        val compact = controls.showConnected && maxHeight < 480.dp
                        val hostControls =
                            if (compact) {
                                Modifier.fillMaxWidth().heightIn(max = maxHeight / 4).verticalScroll(rememberScrollState())
                            } else {
                                Modifier
                            }
                        Column(if (controls.showConnected) Modifier else Modifier.verticalScroll(rememberScrollState())) {
                            Column(
                                hostControls.padding(horizontal = 16.dp, vertical = if (compact) 4.dp else 16.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text("Saved host", style = MaterialTheme.typography.titleLarge)
                                state.profile?.let {
                                    Text("${it.username}@${it.host}:${it.port}", Modifier.testTag("saved-host"))
                                    Text("Host fingerprint: ${it.fingerprint}", Modifier.testTag("saved-fingerprint"))
                                }
                                state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                                Text(
                                    when (status) {
                                        ForegroundConnection.Status.DISCONNECTED -> "Disconnected"
                                        ForegroundConnection.Status.CONNECTING -> "Connecting…"
                                        ForegroundConnection.Status.RECONNECTING -> "Reconnecting…"
                                        ForegroundConnection.Status.DISCONNECTING -> "Disconnecting…"
                                        ForegroundConnection.Status.FAILED -> "Connection failed"
                                        ForegroundConnection.Status.CLOSED -> "Host removed"
                                        ForegroundConnection.Status.READY -> "Connected"
                                    },
                                )
                                if (trust != null) {
                                    Text(
                                        "SSH host key ${trust.name.lowercase()}. Connection blocked. Verify the saved fingerprint through a trusted channel.",
                                        Modifier.testTag("trust-warning"),
                                        color = MaterialTheme.colorScheme.error,
                                    )
                                    if (canReplaceKey && profile != null) {
                                        TextButton(
                                            onClick = { replacementCheck.start(SshEndpoint(profile.host, profile.port)) },
                                            modifier = Modifier.testTag("review-replacement-key"),
                                        ) { Text("Review replacement key") }
                                    } else if (status == ForegroundConnection.Status.READY) {
                                        Text("Disconnect before reviewing a replacement key.")
                                    }
                                    if (controls.refreshTrust) {
                                        Button(
                                            onClick = { model.retryTrust(savedHostId) },
                                            modifier = Modifier.testTag("refresh-trust"),
                                        ) { Text("Refresh same pin") }
                                    }
                                }
                                when (status) {
                                    ForegroundConnection.Status.DISCONNECTED, ForegroundConnection.Status.FAILED -> {
                                        Button(
                                            onClick = { model.connect(savedHostId, startConnection) },
                                            enabled = controls.connect && savedHostId !in requestedHosts,
                                            modifier = Modifier.testTag("connect"),
                                        ) { Text("Connect") }
                                    }

                                    ForegroundConnection.Status.CONNECTING,
                                    ForegroundConnection.Status.RECONNECTING,
                                    ForegroundConnection.Status.READY,
                                    -> {
                                        Button(
                                            onClick = { model.disconnect(savedHostId) },
                                            enabled = controls.disconnect,
                                            modifier = Modifier.testTag("disconnect"),
                                        ) { Text("Disconnect") }
                                    }

                                    else -> {
                                        Unit
                                    }
                                }
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    TextButton(
                                        onClick = { hostPickerOpen = true },
                                        enabled = !state.busy,
                                    ) { Text("Saved hosts") }
                                    Button(
                                        onClick = { removalSubject = savedHostId },
                                        enabled = controls.remove && piState?.busy != true,
                                        modifier = Modifier.testTag("remove"),
                                    ) { Text("Remove host") }
                                    TextButton(
                                        onClick = { piManagementOpen = true },
                                        enabled = !state.busy && profile != null,
                                        modifier = Modifier.testTag("pi-management"),
                                    ) { Text("Pi extension") }
                                    if (!controls.showConnected) {
                                        TextButton(
                                            onClick = { notificationSettingsOpen = true },
                                            modifier = Modifier.testTag("notification-settings"),
                                        ) { Text("Activity notification settings") }
                                    }
                                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                        ConnectionNotificationButton()
                                    }
                                }
                            }
                            if (live != null && terminal != null && controls.showConnected) {
                                key(savedHostId) {
                                    OrdinaryConnectedScreen(
                                        terminal.attach,
                                        live.chat,
                                        terminal.ownerScope,
                                        terminalComposer,
                                        imageAuthorized = {
                                            val current = model.state.value
                                            current.id == savedHostId && current.setupDraft == null && current.pendingRemoval == null &&
                                                live.terminal === terminal
                                        },
                                        onInbox = openInbox,
                                    )
                                }
                            } else {
                                TextButton(onClick = openInbox) { Text(stringResource(R.string.inbox_title)) }
                            }
                        }
                    }
                }
            }
        }
    }
    TerminalComposerDialog(terminalComposer)
    if (hostPickerOpen && savedHostId != null && pendingRemoval == null) {
        SavedHostsDialog(
            hosts = state.inboxHosts.values,
            selected = savedHostId,
            onSelect = { id ->
                hostPickerOpen = false
                model.selectHost(id)
            },
            onAdd = {
                hostPickerOpen = false
                model.addHost()
            },
            onDismiss = { hostPickerOpen = false },
        )
    }
    if (notificationSettingsOpen) {
        NotificationSettings(onDismiss = { notificationSettingsOpen = false })
    }
    removalSubject?.let { expectedId ->
        AlertDialog(
            onDismissRequest = { removalSubject = null },
            title = { Text("Remove saved host?") },
            text = { Text("Remove local credentials and drafts for this host. Remote sessions are not stopped.") },
            confirmButton = {
                TextButton(onClick = {
                    removalSubject = null
                    model.remove(expectedId)
                }, modifier = Modifier.testTag("confirm-remove")) { Text("Remove") }
            },
            dismissButton = { TextButton(onClick = { removalSubject = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun SavedHostsDialog(
    hosts: Collection<InboxHost>,
    selected: UUID,
    onSelect: (UUID) -> Unit,
    onAdd: () -> Unit,
    onDismiss: () -> Unit,
) {
    val duplicateNames =
        hosts
            .groupingBy { it.name }
            .eachCount()
            .filterValues { it > 1 }
            .keys
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Saved hosts") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                hosts.forEach { host ->
                    val id = host.profile.id
                    TextButton(onClick = { onSelect(id) }, modifier = Modifier.fillMaxWidth()) {
                        Column {
                            Text(host.name)
                            if (host.name in duplicateNames) {
                                Text("Profile $id", style = MaterialTheme.typography.bodySmall)
                            }
                            if (id == selected) Text("Selected", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onAdd) { Text("Add host") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}
