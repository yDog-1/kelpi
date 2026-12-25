# R01: API 26 live logcat feasibility control

**Not verified.** All 49 synthetic shell markers arrived in order, but a
`chatty` record reported `identical` **inside** the live window. The
[K02 continuity check](../k02/backup/README.md#check) therefore failed for
this three-buffer stream. Unlike the [earlier preflight](storage-api26.md),
this observation excludes messages preceding the start marker. It does not
identify a lost Kelpi record, show that all possible windows fail, or
change either storage result. No APK was installed and no SSH key was
generated, imported or scanned.

## Control and observations

The [selected lease output](storage-api26-log-control.txt) retains counts only. The [rerun reader](storage-api26-log-control.go.txt) preserves the original observation boundary and joins the sender before canceling the reader. It reports marker-write failures separately from UI command failures. The archived Android output predates those accounting changes.

Checkout `c2a644c4312c7ae2a70ca9062d9b58a68b7813cb`. Used the
[API 26 image and tools](storage-api26.txt), revision 1 default x86_64,
OSR1.180418.004. Verified the full fingerprint and the private copy of
`system.img` (SHA-256
`082079003418387d3c8523b6e88084bcec7cabf7568de4bba6f70ff72a195177`).

1. Follow the [offline launch](storage-api26.md#reproduce-the-two-leases)
   without a VM, fixture or product install. The fresh AVD
   `R01LogQ7sGavkV` was the only device (`emulator-5690`) on the owned
   loopback ADB server (20738). Private user, mount, PID and network
   namespaces, procfs, temporary storage and Android home. No Kelpi
   packages or mappings. Used targeted ADB and platform UIAutomator for
   Settings (no Appium). Before and after: airplane mode 1, Wi-Fi disabled,
   cellular data state 0, no active default network, loopback only, no
   IPv4 or IPv6 routes or ADB mappings.
2. On Linux x86_64, copy the reader to `scan.go` in scratch and build it with
   `CGO_ENABLED=0 go build -o scan scan.go` (Go 1.27.4). Using the owned `a`
   helper from the offline launch, run `a push scan /data/local/tmp/scan`
   and `a shell /data/local/tmp/scan`. The temporary shell-owned reader
   starts `logcat -b main -b system -b crash -T 1 -B` without UID or PID
   filters.
   Leave log settings unchanged. After one second, send
   `log -t R01Probe <nonce>_00` with a fresh 16-byte hex nonce. Wait for
   that exact main-buffer record before continuing. Send suffixes 01
   through 48 one second apart. Before 06 and 25 attempt to open Settings
   with `am start -W -a android.settings.SETTINGS`; before 10 and 29 run
   `uiautomator dump /dev/tty` with output discarded; before 16 and 35
   request Home with `input keyevent 3`. Four child commands failed.
   Only the aggregate failure count was recorded, so the intended UI
   workload is **not verified**.
3. Read complete little-endian binary headers and length-delimited
   payloads in memory. Check buffer ID, tag separator, trailing NUL,
   payload size, shell UID (2000) and exact ordered control messages.
   Count warnings across all included UIDs from 00 through 48 inclusive.
   Stop counting after reading 48. Wait for the bounded sender to finish,
   then cancel the logcat child. The reader and sender share a 90-second
   timeout. Export counts only.

| Observation | Result |
| --- | --- |
| Window / successful marker commands / received / out of order | 48 s (whole seconds) / 49 / 49 / 0 |
| Main / system / crash | 189 / 14 / 0 |
| 28-byte headers / malformed / payloads ≥4,000 bytes | 203 / 0 / 0 |
| `chatty` / `identical` / `expire` / messages containing `dropped ` | 1 / 1 / 0 / 0 |
| Reader through final marker | No early EOF or timeout; zero logcat stderr bytes; child killed on deliberate cancellation |

The suppression record's header UID was not 2000. Shell markers exercise
only main, not an app UID or every buffer. Neither their delivery nor the
absence of a literal drop warning proves continuous coverage. No claim
about silent loss or a narrower UID scope follows from this control.

An earlier fresh AVD stopped before collection because the Wi-Fi check
expected `wifi` rather than `Wi-Fi` (exit 1). The corrected lease exited
0 after removing the reader and checking its absence. Both teardowns
stopped the emulator and ADB, found no remaining namespace processes or
TCP listeners and removed their scratch directories. These exit statuses
describe setup and cleanup, not product acceptance.
