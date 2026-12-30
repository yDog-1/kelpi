package jp.ydog.kelpi.setup

import jp.ydog.herdr.kt.transport.ssh.SshExecConfig
import jp.ydog.herdr.kt.transport.ssh.SshHostKey
import jp.ydog.herdr.kt.transport.ssh.probeSshHostKey
import jp.ydog.herdr.kt.transport.ssh.resolved.SshOpenTimeout

internal suspend fun probeHostKey(endpoint: SshEndpoint): SshHostKey =
    probeSshHostKey(endpoint.host, endpoint.port, SshOpenTimeout(SshExecConfig.DEFAULT_CONNECT_TIMEOUT_MILLIS))
