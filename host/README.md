# Kelpi host relay

The relay runs on demand under OpenSSH. It connects to an existing herdr-core Unix socket and, optionally, to one explicitly configured Pi. It does not start Core or Pi, scan the host for sessions, or listen on a network port. Unconfigured terminals remain accessible through Core.

The tested Linux setup uses herdr-core 0.1.23, Pi 1.10.0, OpenSSH, and Python 3. See the [host check](../docs/evidence/r01/README.md) for the exact versions and coverage.

## Set up a host

1. Use a dedicated, unprivileged Linux account for the supported one-host setup. A key authorized below grants the Core protocol's full control over that Core instance, including terminal input and command execution as the account. The forced command is not a read-only or restricted-shell security boundary.
2. Under that account, create a private directory with mode `0700` for the Core socket. Set `HC_SOCKET` to an absolute path in that directory **before** starting the dedicated Core instance. Use the same explicit path for local Core clients. The relay does not read `HC_SOCKET` or look for a default socket.
3. For structured chat, create a separate mode `0700` working directory. Launch Pi directly as the Core terminal's program from that directory, with the [opt-in bridge extension](../docs/evidence/s02/bridge.ts) installed in Pi's agent directory under `extensions/`. Load the extension at startup. It creates `bridge.sock` in Pi's working directory. Do not wrap Pi in a shell that remains the terminal's PID. Record the live terminal's exact `address` from Core, for example `t2`. If the terminal is recreated under another address, update the configuration and reconnect.
4. Install `kelpi-relay` in a trusted location on the host. Create the JSON config in an account-owned directory, owned by the account and readable only by it (mode `0600`). Use absolute socket paths, not symlinks. Each socket's parent must be account-owned and have no group or other permissions.

```json
{
  "core_socket": "/home/kelpi/run/core.sock",
  "pi": {
    "terminal": "t2",
    "socket": "/home/kelpi/pi-work/bridge.sock"
  }
}
```

Omit `pi` entirely for a terminal-only host. If the configured terminal is no longer live, the bridge is missing, or their process identities do not match, the Pi command fails closed. The Core command remains available.

5. Authorize a dedicated public key with a fixed command. Replace the paths with absolute paths to trusted installed files and the system Python 3 interpreter. Replace the placeholder with the complete public-key line copied from Kelpi, including its `ssh-rsa` key type. Do not configure shell interpolation of environment variables or `SSH_ORIGINAL_COMMAND`.

```text
restrict,command="/usr/bin/python3 -I /home/kelpi/bin/kelpi-relay /home/kelpi/.config/kelpi/relay.json" <complete-public-key-line-from-Kelpi>
```

   Use SSH public-key authentication, disable password and keyboard-interactive authentication for the account, and pin the server host key in the client before connecting. Disable SSH user-controlled environment settings for the account. Remove the authorized key to disable new relay connections.

## Client contract

The exact SSH command words are `kelpi-s05-core` and `kelpi-s05-pi`. The relay also accepts the single-quoted forms emitted by the existing SDK. It rejects additional words and never evaluates the command string as shell text.

- `kelpi-s05-core` carries the Core protocol, including framed channels, over SSH stdio. Use `terminal.list` to list terminals. Before offering chat for the configured address, use `terminal.get` on the authenticated Core channel and require `state == "live"` and `pid` equal to the verified bridge identity's PID. On no match or no bridge, offer the terminal without chat.
- `kelpi-s05-pi` carries one bounded bridge JSONL request per invocation. The relay independently checks the configured Core terminal and Pi socket peer before returning an identity or forwarding a prompt or status request. The bridge checks PID, process start ticks, Pi session ID, and branch leaf before a write, and binds settlement to the submitted request and token. The relay does not retry writes. After an unconfirmed send, check the original run's status instead of resending.

The helper uses the same two command words and bridge protocol as the development client. The supported host relay does not add release app wiring or change credential storage.
