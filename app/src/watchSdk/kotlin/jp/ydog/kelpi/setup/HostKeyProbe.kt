package jp.ydog.kelpi.setup

import jp.ydog.herdr.kt.transport.ssh.SshHostKey
import java.io.IOException

// The historical monitoring proof predates the pre-authentication probe. Never fall back to an SSH open.
internal suspend fun probeHostKey(endpoint: SshEndpoint): SshHostKey =
    throw IOException("Host-key probing is unavailable in the monitoring proof ($endpoint)")
