# Set up a Kelpi host

Kelpi connects to Core with `hc connect` over SSH. Structured Pi chat uses a Pi extension and SSH Unix socket forwarding, not the relay. A build with the [optional terminal renderer](../docs/evidence/s04-view/README.md#opt-in-to-production-packaging) can also open Core terminals.

## Prepare SSH and Core

1. Install `hc` on the host and make it available on the account's `PATH` for non-interactive SSH commands.
2. Use a dedicated, unprivileged account and a new dedicated public key. Authorize the key for ordinary SSH command execution only if you intend to grant that access. The key holder can run commands as the account, not only control Core. Use public-key authentication and disable password and keyboard-interactive authentication for the account.
3. Allow shell command execution for the new key. Do not apply a forced command in `authorized_keys` or `ForceCommand` in `sshd_config` to this connection. Kelpi runs both `hc connect` and `id -u` remotely.
4. For structured chat, allow local Unix socket forwarding in OpenSSH with `AllowStreamLocalForwarding local` or `AllowStreamLocalForwarding yes`. Check that the key and any other server restrictions also permit forwarding.
5. Start the Core terminals under that account using its default Core endpoint. `hc connect` resolves the endpoint and can start Core if it is not running. You do not need to set `HC_SOCKET` for the default endpoint.
6. Verify the server's SSH host key through a trusted channel and pin it in Kelpi.

Do not remove restrictions from an existing key or change an existing forced-command account silently. In particular, a key restricted to `kelpi-relay` is not an ordinary SSH key. Use a separate key and, if necessary, a separate account or server policy for the new workflow.

## Set up structured Pi chat

1. Copy the [Kelpi Pi extension](pi/kelpi-bridge.ts) into the `extensions/` directory under your Pi agent directory. Restart Pi to load it.
2. Start Pi under the SSH account in a Core terminal on the same Linux machine as Core. Pi can be the terminal's process or its foreground process-group leader. Keep Pi running in the foreground when Kelpi connects.
3. Connect Kelpi to the host and select the live Pi terminal. If structured chat is unavailable, use the terminal instead.

The extension creates a private socket at `/tmp/kelpi-pi-<uid>/<pid>.sock`. The directory is owned by the account and has mode `0700`. The socket has mode `0600`. This path does not depend on `XDG_RUNTIME_DIR`. Android obtains the account UID through SSH remote execution of `id -u`, uses the Pi PID reported by Core, and opens the socket with an SSH `direct-streamlocal` channel. Core and Pi must report PIDs in the same host PID namespace.

The extension depends on Linux process information and a safe `/tmp`. Other host platforms are not supported by this path. SSH access to the account and its sockets grants significant control over the account and Pi session. Protect the private key and remove its public key from `authorized_keys` to revoke new connections.

Kelpi does not replay input after a disconnect. If a prompt's outcome is unknown, use **Reconnect** in the original chat to check the run. Kelpi blocks new prompts while that run is unconfirmed. If the original Pi session is gone, disconnect and reopen the host to use its other chats. This does not establish whether the earlier prompt was received.

## Verify the extension locally

From the repository root on Linux, run `node --test host/pi/kelpi-bridge.test.mjs` with Node.js 22.18 or later and Pi 1.10.0 on `PATH`. The test uses a loopback model server and does not contact a model provider or an SSH host.

## Historical relay and replay files

The [archived relay](../docs/evidence/r01/kelpi-relay) and the other files under `docs/evidence/` describe or exercise earlier relay and replay workflows. They are distinct from the production Pi extension and direct-streamlocal workflow above. Historical test records apply only to the builds and setups they identify. See the [v0.1.0 compatibility notes](../docs/compatibility.md) for the earlier tested relay setup.
