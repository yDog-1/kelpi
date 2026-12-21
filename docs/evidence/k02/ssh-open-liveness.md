# Saved-host SSH open liveness

The snapshot tested in this record carries [`0001-bound-ssh-open.patch`](../../../gradle/herdr-kt/0001-bound-ssh-open.patch) against herdr-kt `d1cf92ff2b9772fce7d30c1bd3422b0246be2e44`. The patch leaves existing `open(config)` calls on the legacy path. The saved-host path dials resolved addresses without changing the configured pin endpoint.

## Run the loopback checks

From the Kelpi checkout, set `HERDR_KT` to the local SDK Git repository. Use JDK 17 and Android SDK 36, as for the SDK publisher.

```bash
set -euo pipefail
kelpi=$PWD
sdk=$(mktemp -d)
git -C "$HERDR_KT" archive d1cf92ff2b9772fce7d30c1bd3422b0246be2e44 | tar -x -C "$sdk"
cd "$sdk"
git apply --check "$kelpi/gradle/herdr-kt/0001-bound-ssh-open.patch"
git apply "$kelpi/gradle/herdr-kt/0001-bound-ssh-open.patch"
./gradlew -Pandroid=true assembleAndroidMain ktlintCheck
./gradlew -Pandroid=true -PsshOpenTestAar=build/outputs/aar/herdr-kt.aar sshOpenAarTest
```

`sshOpenAarTest` runs the resolved-open and legacy SSH suites on the host JVM. It loads the SDK from the AAR's `classes.jar`, not the JVM SDK output. The resolved-open suite checks the SDK class location and the JSch runtime version (`2.28.9`). You can pass a locally published AAR to `sshOpenTestAar` instead of the freshly built AAR.

The peers bind only to `127.0.0.1`. A silent peer and a peer sending pre-banner lines both observe the client close after cancellation or deadline expiry. An authenticated peer withholds channel-open acknowledgment. Credential barriers and a held dispatch separate caller completion, worker settlement, and transport handoff. The pin check uses an original name that the SDK does not resolve.

## Local result

All 35 tests passed on the host JVM using the freshly built Android AAR and JSch `2.28.9`. That includes 13 resolved-open tests and 22 legacy SSH tests. The test that holds the ready continuation failed against the prior patch without cancellation registration through handoff. The peer still had an active session after one second. The final patch closes the session before the dispatcher releases the continuation.

The AAR SHA-256 for this run was `e14be14248b696294190a4c8d49495c527c2baff848fbbb8072a1b4161a967bf`.

These checks do not run Android or a production endpoint. The app owns DNS on its independent resolver executor. A system lookup may outlive the app's wait, but it has no SDK socket or key lease. The SDK does not interrupt an entered credential callback or guarantee JVM erasure. Cancellation cannot retract an exec request the server already received.
