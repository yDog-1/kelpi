# H02: read-only synthetic history

`HistoryReader` scans direct `.jsonl` children of explicitly supplied local roots. It returns the host, canonical base plus requested root, file name, and session header ID for each file. Equal session IDs in different files remain separate. It returns user and assistant text from retained records, including non-current branches. Search is case-insensitive and scans those texts in memory. It does not establish the current branch or process state.

## Local trust boundary

`appPrivateHistoryReader` takes the base from Android's `Context.filesDir`, not from configuration, and resolves only that trusted path to its canonical name. This permits Android's `/data/user/0` and `/data/data` aliases without giving them separate conversation identities. The app must own the base and trust its ancestors. They must remain stable between canonicalization and opening the base. The factory does not accept a user-selected base, shared external storage, or an untrusted `Context`.

The caller requests 1 to 16 unique slash-separated child roots, with up to 32 components each. The reader rejects absolute paths and empty, `.`, or `..` components. It opens each requested component and `.jsonl` file relative to an open directory using `SecureDirectoryStream` and `NOFOLLOW_LINKS`. It never canonicalizes a requested child and refuses symlinks even if they point inside the base. If the provider does not supply a secure stream, the reader reports the root unavailable and does not fall back to absolute path opens.

The reader limits data to 4 MiB per file and 16 MiB per scan, with the read that crossed a limit included in `bytesRead`. It also limits directory entries, records, line length, and JSON depth. Malformed, incomplete, oversized, ambiguous, or inaccessible files are reported. The scan is not an atomic snapshot. A concurrent append can cause rejection or produce a valid prefix. A directory descriptor stays attached to the opened directory even if the directory is moved. The regular-file check and open are separate operations, and the reader does not exclude hard links. Only use the reader on a tree the app controls. It is not a sandbox for a tree an adversary can modify.

The implementation has no remote transport, persistent index, UI, or resume operation. It does not classify files as live or ended. H01 knows process ownership only because its probe starts and waits for the processes. A retained file, PID, or successful read cannot establish safe writer exclusion. Do not resume a file until an ownership and exclusion protocol is established.

## Verification

Gradle resolves the pinned herdr-kt Android AAR from Maven Central. For the ordinary debug build, prepare the [production renderer publication](../s04-view/README.md#prepare-the-production-renderer) with JDK 21 and the pinned NDK first. Warm the Gradle cache if you run the checks offline:

```sh
nix develop --command ./gradlew --offline :app:testDebugUnitTest ktlintCheck :app:assembleDebug :app:verifyAndroidArtifact
```

The JVM tests use version 3 records shaped like the synthetic live and ended files in [H01](../h01/probe.py). They cover duplicate IDs, text blocks, search, invalid files, relative path validation, and symlink refusal. They write only to JUnit temporary directories. The app checks passed against the pinned herdr-kt Android AAR.

Run the [Android probe](ProbeActivity.kt) on a booted private emulator, replacing the serial with your emulator's serial:

```sh
nix develop --command bash docs/evidence/h02/verify-android.sh emulator-5554 --offline
```

The script packages the production reader and Android factory in a disposable app. It prints the scratch path with the build and probe logs. No Pi process, history owned by a user, or remote host is involved.

On a private API 36 emulator, the probe found a secure directory stream at the history directory. The original `32f3ac1` reader returned no conversations and `bytes=0`. Opening `/` raised `AccessDeniedException`. On private x86-64 API 36 and API 26 emulators, the fixed reader returned `ok.jsonl` and `expected synthetic text`, with `bytes=129`. Both runs reported the four planted links by name: `inside.jsonl`, `outside.jsonl`, `inside-root`, and `outside-parent/<child>`. The outside links pointed into `Context.cacheDir`, beyond `Context.filesDir`. Both runs also reported identical results for the two Android base aliases and rejected `../cache` as a root request.

No latency or traffic result is reported here. The tests use tiny local synthetic files, not a representative history workload or SSH transport. See the [continuation prerequisite proof](continuation.md) for the separate Pi 1.10.0/Core 0.1.23 finding: a private snapshot can seed a new session, but exact-file resume still lacks an exclusive-writer contract. The proof does not enable either action in Kelpi.
