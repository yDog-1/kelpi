# S01 session boundary

The app owns the types in `jp.ydog.kelpi.session`. Passing herdr-kt and Pi protocol types directly into Compose would couple the view to two protocols and their versions. The app-owned boundary instead carries the fields P05 checked before input: Core terminal address, Pi PID and process start ticks, session ID, and current branch leaf. A null leaf represents an empty branch. `TerminalTarget` is independent of `LiveSession`, so terminal-only sessions do not need structured chat.

`SessionClient` exposes session options and the latest request's cumulative response state. Each run carries its live session identity. Receiving, settled, and interrupted are distinct. The snapshot retains at most 65,536 UTF-16 code units, the limit used in P05. Cumulative text lets a UI read the latest state without losing deltas when `StateFlow` conflates updates. A settled run also reports whether its text is complete, truncated, or of unknown completeness. P05 silently truncates, so an adapter cannot claim completeness when it cannot establish it. A send reports accepted, unknown, stale, or rejected. Unknown means the client cannot determine whether the input was accepted. Reconnect must not submit it again. The adapter must check the complete identity before sending. The P05 bridge is a feasibility fixture, not a production adapter. It retained only one bounded run and did not survive a Pi restart. This interface does not promise recovery beyond what an adapter can establish.

`FakeSessionClient` in the debug source set is the shared deterministic fixture for S03 tests and previews. Tests or previews supply session options, select the next send outcome, and update the current run. Reconnect does not change or replay submitted inputs. The fixture does not simulate SSH or a Pi bridge. Dialogs and other unproven structured operations are intentionally absent.

Run `scripts/publish-herdr-kt.sh /path/to/herdr-kt` in the development shell before building. It archives the A01 commit, applies the committed SDK patch if present, and publishes its Maven metadata and AAR to the ignored `.herdr-maven` directory. The receipt records the base commit, patch SHA-256 (or `none`), and publication SHA-256. Gradle checks all three before resolving the SDK. A legacy unpatched receipt is accepted only when HEAD has no patch. Concurrent publishers build in separate directories and reuse the first valid publication for the same recipe; they never replace a different recipe in place. If validation fails, stop any builds and publishers, move `.herdr-maven` aside, and publish again.

Run `./gradlew :app:verifyAndroidArtifact :app:assembleDebug :app:testDebugUnitTest ktlintCheck` to check artifact selection, build, tests, and style. Gradle's snapshot warning refers to the local publication. The Git commit used to create it is the source pin.

To check the unpatched, matching, stale, and invalid recipes, run `scripts/test-herdr-kt-publication.sh /path/to/herdr-kt` in the development shell. The script tests the current commit in a scratch checkout and verifies a harmless marker in the published Android AAR.

To check concurrent first publication, run both publishers in one fresh scratch checkout in the development shell. Both must succeed, and Gradle must accept the resulting repository.

```bash
(
    set -e
    test ! -e .herdr-maven && test ! -L .herdr-maven || exit 1
    scripts/publish-herdr-kt.sh /path/to/herdr-kt & first=$!
    scripts/publish-herdr-kt.sh /path/to/herdr-kt & second=$!
    status=0
    wait "$first" || status=1
    wait "$second" || status=1
    test "$status" -eq 0
    ./gradlew :app:verifyAndroidArtifact
)
```
