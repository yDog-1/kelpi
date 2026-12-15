# H02: read-only synthetic history

`HistoryReader` scans direct `.jsonl` children of explicitly supplied local roots. The tests use version 3 records shaped like the synthetic live and ended files in [H01](../h01/probe.py). They do not launch Pi or use real histories. The reader returns the host, root, file name, and session header ID for each file. Equal session IDs in different files remain separate. It returns user and assistant text from retained records, including non-current branches. Search is case-insensitive and scans those texts in memory. It does not establish the current branch or process state.

The reader opens each root component and file without following symlinks through a secure directory stream. It refuses roots when the platform does not provide that interface. Reads are capped at 4 MiB per file and 16 MiB per scan, with limits on roots, directory entries, records, line length, and JSON depth. Malformed, incomplete, oversized, ambiguous, or inaccessible files are reported rather than silently treated as complete. The scan is not an atomic snapshot of a live file. A concurrent append can cause rejection or produce a valid prefix. The regular-file check is not race-free against a file being replaced by a special file before opening, so do not run this reader against a directory an adversary can modify. Hard links are not excluded.

The implementation has no remote transport, persistent index, UI, or resume operation. It does not classify files as live or ended. H01 knows process ownership only because its probe starts and waits for the processes. A retained file, PID, or successful read cannot establish safe writer exclusion. Do not resume a file until an ownership and exclusion protocol is established.

Run the app tests and formatting check with the pinned SDK published as described in `AGENTS.md`:

```sh
nix develop --command ./gradlew :app:testDebugUnitTest ktlintCheck --offline
```

The local unit tests cover H01-shaped live and ended records, duplicate session IDs, text blocks, search, incomplete and oversized files, ambiguous JSON keys, and symlinks. They write only to JUnit temporary directories. On this Linux host the app tests and Kotlin checks passed. Android device behavior and Android support for secure directory streams have not been checked.

No latency or traffic result is reported. The tests use two tiny local synthetic files, not a representative history workload or SSH transport. Define the workload and traffic boundary before measuring. H02 remains partial until remote browsing, representative measurement, and safe resume are verified.
