# Set up a Kelpi host

Kelpi connects to Core with `hc connect` over SSH. Structured Pi chat uses a Pi extension and SSH Unix socket forwarding, not the relay. The ordinary app includes the [production terminal renderer](../docs/evidence/s04-view/README.md#opt-in-to-production-packaging) to open Core terminals.

## Prepare SSH and Core

1. Install `hc` on the host and make it available on the account's `PATH` for non-interactive SSH commands.
2. Use a dedicated, unprivileged account and a new dedicated public key. Authorize the key for ordinary SSH command execution only if you intend to grant that access. The key holder can run commands as the account, not only control Core. Use public-key authentication and disable password and keyboard-interactive authentication for the account.
3. Allow shell command execution for the new key. Do not apply a forced command in `authorized_keys` or `ForceCommand` in `sshd_config` to this connection. Kelpi runs `hc connect` remotely. For Pi chat, it also runs a socket verification command that uses `sh`, `id`, `getent`, and GNU `stat`.
4. For structured chat, allow local Unix socket forwarding in OpenSSH with `AllowStreamLocalForwarding local` or `AllowStreamLocalForwarding yes`. Check that the key and any other server restrictions also permit forwarding.
5. Start the Core terminals under that account using its default Core endpoint. `hc connect` resolves the endpoint and can start Core if it is not running. You do not need to set `HC_SOCKET` for the default endpoint.
6. Verify the server's SSH host key through a trusted channel and pin it in Kelpi.

Do not remove restrictions from an existing key or change an existing forced-command account silently. In particular, a key restricted to `kelpi-relay` is not an ordinary SSH key. Use a separate key and, if necessary, a separate account or server policy for the new workflow.

## Set up structured Pi chat

1. Copy the [Kelpi Pi extension](pi/kelpi-bridge.ts) from the same revision as your app into the `extensions/` directory under your Pi agent directory. Restart Pi to load it.
2. Start Pi under the SSH account in a Core terminal on the same Linux machine as Core. Pi can be the terminal's process or its foreground process-group leader. Keep Pi running in the foreground when Kelpi connects.
3. Connect Kelpi to the host and select the live Pi terminal. If structured chat is unavailable, use the terminal instead.

The extension creates `.kelpi-pi/<pid>.sock` under the home directory in the SSH account's system user record. The full socket path must fit within 107 bytes, including the PID and directory separators. It does not use `$HOME` or `XDG_RUNTIME_DIR`. Kelpi verifies the path through pinned SSH before opening the socket. The home directory must belong to the account. Each parent directory must belong to the account or root and must not be writable by other users. Symlinks are not supported. The account must own the `.kelpi-pi` directory and socket, with modes `0700` and `0600` respectively. If verification fails, Core stays available without chat.

This path requires Linux. Core and Pi must report PIDs in the same host PID namespace. SSH access to the account and its sockets grants significant control over the account and Pi session. Protect the private key and remove its public key from `authorized_keys` to revoke new connections.

Kelpi does not replay input after a disconnect. If a prompt's outcome is unknown, use **Reconnect** in the original chat to check the run. Only that Pi session is blocked while the run is unconfirmed. If the original process is gone, Kelpi cannot confirm the outcome through its replacement. You can still send prompts to other sessions.

## Inbox activity

Use the matching extension on Pi 1.10.0. Inbox samples the verified Pi, not the Core terminal's status label. **Needs you** means Pi reported a blocking extension UI prompt; **Working** means Pi is processing a run; **Done** means Pi observed a completed model response and the run settled. **Idle** means Pi reports no active run or observed blocking prompt and has no recent settlement to report. **Done** is not a claim that the task succeeded.

The Inbox is a foreground snapshot, not an event history. It does not infer completion from exit, interruption, or failed reads. The `activity` capability describes the `pi-activity-v1` payload on `identity` replies. A recognized legacy activity value also establishes support; a missing or unrecognized value does not. Older bridges still support chat: response text streaming to Kelpi shows **Working**, but otherwise the Inbox shows **Unknown** without activity evidence.

## View Pi history

In a live Pi chat, Kelpi starts at the latest entries on the current Pi branch. Scroll upward or tap **Load older messages**. A bridge without history support still allows its existing chat and terminal actions.

The bridge's `identity` reply may include a `capabilities` object. Each key is an operation name; its value is the supported wire schema ID, or `false` for explicit non-support. Clients ignore unknown keys. An omitted declaration is not a rejection: older bridges don't advertise capabilities, and their verified chat contract still works. History can be checked with the existing read-only request. A failed connection or unconfirmed reply does not mean history is unsupported. A generic rejection only establishes missing legacy history after an identity recheck on the same session with no capability field. A malformed field or a partial map that omits history is not negative evidence. The wire version and terminal identity checks remain in place.

To read a retained file without starting Pi, connect to the host and choose **Open saved conversation**. Enter the directory containing the `.jsonl` files relative to the SSH account's home (for example, `.pi/agent/sessions/--home-example-project--`). Tap **Allow this directory and list conversations**. The permission applies only to this browser visit on this connection. The host needs Python 3 on its SSH command PATH. Kelpi does not recurse or follow symlinks, and opens only a selected, unchanged regular file up to 4 MiB. Pi v3 files do not record the last active position. Kelpi labels a single chain as the saved path, not the last active branch. If there are multiple branch tips, Kelpi does not choose one. Only retained content is available; unreadable files and entries that cannot be shown are indicated in the app.

See [the isolated APK replay checklist](../docs/evidence/pi-history/README.md) for the history acceptance scenarios.

## Managed bridge transaction

In Kelpi, select a saved host and open **Pi extension**. Confirm the exact, existing absolute extensions directory for the displayed SSH account and host-key pin, then tap **Enable management**. Approval applies only to that saved host. Kelpi checks for updates when you select a live Pi chat on an enabled host; **Check status** is read-only and **Check for update** retries the compatibility check. On a clean directory, confirm **Install bridge…** separately. Only release APKs carry pinned asset metadata and can download the bridge. Debug APKs can inspect the directory but never download bridge files. A live compatibility result applies only to the selected Pi on the current connection. Reselecting a Pi after leaving it or reconnecting triggers a fresh check on enabled hosts.

The host must already have Python 3.8 or later, Linux procfs, and a filesystem that supports `O_TMPFILE`, user extended attributes and directory locks. The backend does not create an extensions directory, follow symlinks or adopt a manual install. Confirm that the approved directory is the only discovery source for the Kelpi bridge. Kelpi does not change or check Pi's other extension paths (including project settings, packages and command-line `-e` arguments). For updates, the manager probes the selected live session on the approved pinned host; an unknown or expired result permits only inspection. First install is a separate explicit action. It does not require a running Pi: the helper checks that the bridge entry, manual copies named `kelpi-bridge-vMAJOR.MINOR.PATCH.ts`, and release slots are absent before downloading and again immediately before publication. An absent socket or failed probe never grants write permission.

A first install publishes a stable `kelpi-bridge.ts` loader containing the verified initial release. An update publishes a new, non-discoverable `.kelpi-release-vMAJOR.MINOR.PATCH.slot` in the same directory, without rewriting the loader or any prior release. The loader imports the highest verified release belonging to that installation. It checks the slot's owner, permissions and digest before loading the verified bytes. The loader uses the pinned Pi 1.10.0 Bun runtime or Node.js 22.18+ to load the standalone TypeScript asset; managed bridge assets must use portable type syntax and only Node built-ins at runtime.

An update must supply the selected operation's required schema. Only that operation can change schema, and only if it is optional. The installed identity, prompt and status schemas, and all unrelated capabilities, must stay unchanged.

The lock coordinates Kelpi attempts, not other programs running as the same account. Both publications are atomic and no-clobber: a concurrent manual file at the destination wins. Kelpi never adopts a version-named manual copy. The name scan and publication are not one atomic operation. At startup, the managed loader defers to a release-name entry that points to a readable regular file with a parseable factory declaration, without executing that copy itself. Empty or truncated copies and dangling symlinks do not cause the managed loader to skip its release. Pi can still refuse startup if it separately auto-discovers a malformed manual extension; the operator must fix or move that file. Management leaves these entries alone and still refuses writes based on the name alone. Legacy flat files stay untouched; a compatible file can be reused, but an incompatible flat managed file is not migrated and reports update unavailable. An unmarked file is treated as external. After publication, the helper reopens the approved path without following symlinks and checks that it still names the same directory and contains the verified loader or slot for the expected installation. The open directory descriptor does not prevent a concurrent rename: a publication at that boundary may land in the moved directory, but the helper reports it as unconfirmed if the approved path no longer identifies it. It neither writes to the replacement directory nor cleans up the detached result. A successful acknowledgement is a point-in-time observation, not a guarantee against later moves. A lost acknowledgement is also unconfirmed; the next check can recognize a correctly published release without fetching it again.

Running Pi processes are never reloaded by this backend. A release is selected on Pi startup or an operator-initiated reload. **Disable management** stops new automatic checks and updates without deleting anything. **Review manual cleanup…** is a separate, read-only check for the saved directory, even after disabling management. Kelpi can check the loader and slots for ownership, markers, digests and revisions at the time of inspection, but it cannot safely delete files if another same-account writer replaces them between verification and removal. It never unlinks these files. To remove them, disable management and have the host operator exclude other writers and new Pi launches during maintenance, independently verify the current `kelpi-bridge.ts` and any `.kelpi-release-*.slot` files belong to this installation and are unmodified, and remove only those verified files. Do not remove manual, modified or uncertain files. No running Pi is stopped and no session history is deleted by Kelpi.

To run the transaction tests against two disposable, separately pinned OpenSSH endpoints, run `python3 host/pi/pi-management.test.py -v` as an unprivileged user with `ssh`, `sshd` and `ssh-keygen` on `PATH`. Set `KELPI_TEST_PI` to the direct Pi 1.10.0 executable to include the real auto-discovery test. These tests use injected download bytes and do not contact GitHub.

## Verify the extension locally

From the repository root on Linux, run `node --test host/pi/kelpi-bridge.test.mjs` with Node.js 22.18 or later, Python 3, and Pi 1.10.0 on `PATH`. The test uses a loopback model server and does not contact a model provider or an SSH host.

## Historical relay and replay files

The [archived relay](../docs/evidence/r01/kelpi-relay) and the other files under `docs/evidence/` describe or exercise earlier relay and replay workflows. They are distinct from the production Pi extension and direct-streamlocal workflow above. Historical test records apply only to the builds and setups they identify. See the [v0.1.0 compatibility notes](../docs/compatibility.md) for the earlier tested relay setup.
