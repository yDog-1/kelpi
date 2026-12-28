# Replay W01 and Inbox on an ordinary APK

Use the same renderer-enabled debug APK to run either scenario. Run only the checks relevant to the change. This is a local verification tool, not a required emulator job for every PR.

| Scenario | Observable pass condition |
| --- | --- |
| `w01` | Tap **Send** after Pi loses Space membership while the layout event is held. Kelpi shows the membership refusal, keeps the draft, and delivers nothing. An explicit send from **All terminals** delivers the marked draft once. See the [W01 subscription replay](../w01/stale-send/README.md#replay-the-published-sdk-subscription-path). |
| `inbox` | Replace Pi in the same terminal and shell. The old route stays unavailable. Inbox opens the replacement only after an explicit tap, with an empty composer and no session-history writes or model requests. See the [Inbox replacement replay](../170/replacement/README.md). |
| `inbox-metadata` | Pin the original Pi and make it unread with a real Pi confirmation. After exit, its row disappears. The same-address replacement is unpinned and read, and opens only after an explicit tap. See [#171 evidence](../171/README.md). |

## Run a scenario

Review the [Android SDK terms](https://developer.android.com/studio/terms) and follow the [test isolation guide](../test-isolation.md). Use an unprivileged x86-64 Linux account with Nix, KVM, and user, network, PID, and mount namespaces. Realize the pinned local store inputs in [`inputs.sh`](inputs.sh) and their guest build dependencies first. The guest build disables remote builders and substitutes. It does not put the host Nix daemon inside the private network namespace.

Download an ordinary CI APK, or [prepare the production renderer](../s04-view/README.md#prepare-the-production-renderer) and build `:app:assembleDebug` from a known checkout. Use a trusted artifact. Record its HTTPS artifact link, APK SHA-256, full built commit, and published herdr-kt version. For a PR merge build, use the checkout commit from the job log, not the PR branch head. The digest verifies the APK bytes, not the supplied source metadata.

Run from the repository root. Replace the placeholders with your artifact details:

```sh
nix develop --offline --command bash docs/evidence/android-replay/run.sh \
  w01 /path/to/app-debug.apk "$apk_sha256" "$built_commit" "$artifact_url" "$herdr_kt_version"
```

Use `inbox` or `inbox-metadata` instead of `w01` for the corresponding Inbox scenario. Each run creates a fresh API 36 emulator, private ADB server, and disposable SSH guest. The replay uses only test keys, synthetic sessions, and a loopback model. It does not use a physical device, an existing ADB server, or a production host. Use a fresh run after any failure.

The command prints the private log path under `/tmp`. Keep the raw log private and link only sanitized results in PRs and issues. Report the APK details, Android release, API and build, emulator version, herdr-kt and Core versions, product result, exit status, and both cleanup results. A pass requires the product check, namespace cleanup, and scratch cleanup to pass with exit status zero. If the app never reaches the scenario, record **Not run**, not **Pass**. The private log remains after the runtime and credentials are removed. See the [#198 replay evidence](issue-198.md) for a recorded run.
