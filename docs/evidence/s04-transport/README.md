# S04 terminal transport probe

This historical JVM probe compiles the repository's `TerminalAttachment.kt` and `Session.kt` with the locally published herdr-kt snapshot. It calls `TerminalAttachmentOwner`, not the SDK stream directly. Core runs a synthetic shell in private local state. No Pi process or Android device is involved.

## Run

Install JDK 17, Python 3, and herdr-core 0.1.23. Run `scripts/publish-herdr-kt.sh /path/to/herdr-kt` with a checkout containing the commit pinned by the publisher. Gradle needs cached dependencies or network access.

```sh
JAVA_HOME=/path/to/jdk-17 bash docs/evidence/s04-transport/run.sh
```

The script checks the SDK publication pin and digest. It copies the actual app sources into a disposable JVM consumer, starts Core with private state, and stops Core and removes the fixture on exit. It uses the normal Gradle dependency cache.

To check that the stale-input assertion detects an input reaching the terminal, run the following command. It must fail with `stale input reached terminal`. The control sends the stale marker through the live attachment instead of the invalidated one.

```sh
KELPI_PROBE_NEGATIVE_STALE=1 JAVA_HOME=/path/to/jdk-17 bash docs/evidence/s04-transport/run.sh
```

## Recorded result

The probe passed with adapter source at commit `9beddcede2c105e10548b377a7a10aed80a5966e`, Core 0.1.23, JDK 17, and SDK commit `d1cf92ff2b9772fce7d30c1bd3422b0246be2e44`. The Core executable SHA-256 was `1df105d8412000d9747d832a172080c71c11aa7275a0abfb93a505c1aec1cfbe`. The adapter source SHA-256 was `a3227f01ac34d6861d565c592393c0ec40815fdac1b85f2568dafb912f7f9465`.

```text
PASS published SDK pin and repository digest
PASS adapter delivered human input and output, replaced old owner, and resized PTY to 91x37
PASS closed attachment could not send; terminal address and PID unchanged and live
BUILD SUCCESSFUL
```

The shell received human input and reported its PTY size after a viewport resize. A replacement attachment and a later reattachment each sent a new marker after an attempt to send through an invalid attachment. The fixture did not report either invalid marker. The negative control failed as expected and reported both `|got:stale|` and `|got:second|`. Core reported the same terminal address and PID, still live, after the attachments closed. The probe does not independently check process start time.

Automatic terminal replies and remote resize notifications are covered by unit tests, not this live probe. The probe does not establish Android, SSH, Pi attachment, terminal rendering, reconnect behavior, or custom interface operation. The adapter is partial work toward S04, not a terminal UI.
