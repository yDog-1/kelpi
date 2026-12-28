# Replay live Inbox status and exact-agent draft recovery

Use an ordinary renderer-enabled debug APK, not the Inbox fixture APK. Follow the [disposable lease setup](replacement/README.md#run-the-replay). Run as an unprivileged user on x86-64 Linux with KVM, namespaces, Nix, and the development shell tools. Realize the [shared replay inputs](../android-replay/inputs.sh) and guest build dependencies before running offline. Each replay uses a new Android API 36 emulator and a disposable SSH guest with a synthetic loopback model. The status replays use a 1080 × 2400 viewport so both Inbox rows fit.

## Run the four checks

Set `candidate_apk` to the APK path, `candidate_sha256` to its SHA-256, and `bridge_commit` to the full local Git commit that supplies `host/pi/kelpi-bridge.ts`. For the recorded APK, use the base commit below. The replacement replay uses the bridge in the checkout instead, so make sure it matches that commit for the recorded run. Run from the repository root. Keep the replay logs and the diagnostics directories named in them private.

```sh
umask 077
logs=$(mktemp -d)
replay() {
  nix develop --offline --command bash docs/evidence/170/replacement/run.sh "$@"
}
replay --status-diagnostics no-fault "$candidate_apk" "$candidate_sha256" "$bridge_commit" >"$logs/no-fault.log" 2>&1 &&
  replay --status-diagnostics fault "$candidate_apk" "$candidate_sha256" "$bridge_commit" >"$logs/list-fault.log" 2>&1 &&
  replay "$candidate_apk" "$candidate_sha256" "$bridge_commit" >"$logs/replacement.log" 2>&1 &&
  replay --get-once fixed "$candidate_apk" "$candidate_sha256" "$bridge_commit" >"$logs/get-once.log" 2>&1
```

Count a pass only when the product checks and both cleanup checks pass with exit zero. The no-fault and list-fault replays hold Alpha's model response while a disposable terminal creation triggers a list refresh. Only the list-fault replay substitutes errors for successful `terminal.list` replies. The one-shot get replay holds one successful Alpha `terminal.get` reply, checks the exact draft on the open route, then substitutes a same-ID error. It checks the route after genuine replies resume on the same Core connection without an intervening tap or reconnect. The [replacement replay](replacement/README.md) tests a different Pi in the same terminal.

## Check live Pi activity

Run the same lease with `--activity` and the matching app and bridge revision:

```sh
replay --activity "$candidate_apk" "$candidate_sha256" "$bridge_commit" >"$logs/activity.log" 2>&1
```

Both Pi rows start at **Idle**. Open a real Pi confirmation in Alpha's terminal: only Alpha shows **Needs you**. Cancel it, send a synthetic model prompt from Alpha's chat, and check **Working → Unknown · Stale snapshot → Working → Done** through a held response and failed inventory read. Beta stays **Idle** whenever the snapshot is current. Reopen Alpha to verify the completed reply. Run the replacement lease separately to check the original draft, removal, and explicit replacement selection without replay. The `--status` and `--status-diagnostics` modes still check reselection of a newly saved draft after the reply. They and `--get-once` derive their expected labels from the guest bridge's verified identity replies, not from what appears on Android.

## Run the one-shot baseline control

Set `baseline_apk`, `baseline_sha256`, and `baseline_commit` to the frozen baseline APK path, SHA-256, and full source commit. Use the `replay` function and private log directory above. This is a separate lease; exit zero means the old failure was reproduced as expected.

```sh
replay --get-once baseline "$baseline_apk" "$baseline_sha256" "$baseline_commit" >"$logs/get-baseline.log" 2>&1
```

The frozen baseline from `a102b38bf3dba774df8dd82e691fb796e8e52207` had APK SHA-256 `d8f3863f246743e5b276a6b4fc6078fb2055a0e9d39eb09110383bfd111001e8`. After the injected get error, Alpha's open route became unavailable and stayed unavailable through two later genuine Alpha gets. An explicit Inbox tap restored the exact saved draft. The Pi identities and journals did not change, the model received no requests, and both cleanup checks passed. This control shows one route-loss trigger. It does not explain an earlier spontaneous route loss.

## Activity and replacement acceptance, 2026-12-28

- Renderer-enabled ordinary debug APK and Pi bridge source: `787d54a3e71ea770e6f1455a0a0c06fff1163fea`. APK SHA-256: `623ebf485290f83a2071de60e22ee04988c8c7dcdac52d661a8d804ce95a53a3`. This follow-up changes only the replay and evidence, not the APK or bridge source.
- Both runs used fresh isolated Android 16 API 36 x86-64 Google APIs emulators (`BE2A.250530.026.F3`, emulator `37.3.9.0`), published herdr-kt `0.4.0`, Core `0.1.23`, Herdr App `0.1.21`, and Pi `1.10.0`. The offline replay's configured store paths were missing; the guest dependencies were realized ahead of time and the runs used locally installed Nixpkgs, SDK, and Android image paths through the existing `W01_*` inputs.
- `--activity` exited zero: Alpha showed **Idle → Needs you → Idle → Working → Unknown · Stale snapshot → Working → Done**. Beta showed **Idle** on current snapshots and **Unknown · Stale snapshot** during the list fault. Alpha's completed reply reopened on the exact row. The journals and model log showed one intended Alpha prompt and reply, unchanged Beta history, and unchanged Pi identities. The Core proxy confirmed failure and recovery on the same connection.
- The [replacement lease](replacement/README.md) exited zero: Alpha had the exact saved draft before exit. With the same Core terminal address and shell but a different Pi, the old route remained unavailable with no composer or Send. Only explicitly tapping the replacement opened it, with an empty composer. The host recorded no history writes or model requests. Both leases passed namespace and scratch cleanup.
- The initial supplemental `--get-once fixed` attempt stopped at draft entry before fault injection. See the [passing CI APK follow-up](#one-shot-get-recovery-on-the-pr-ci-apk-2026-12-28). No physical device was tested.

## One-shot get recovery on the PR CI APK, 2026-12-28

- PR head under test: `c39f042d981b1b1e39ec960f272d3cab55b4f22f`. The [CI build job](https://github.com/yDog-1/kelpi/actions/runs/52271834138/job/161650481344) checked out `8b7860ab11cb0363fffc8ccbd798357b32cfde8f`, whose Git tree is identical to that PR head. The [ordinary renderer-enabled debug APK](https://github.com/yDog-1/kelpi/actions/runs/52271834138/artifacts/18041486142) had SHA-256 `93b13a7c1a650347782660168e9f9553cf5b68e15f8100eea030245baa9c89f6`. The fixture loaded the Pi bridge from the same checkout; its SHA-256 was `d38f2f18ef342fdf8336864f33c2c292f10be10d9e7725128df757a3a64e4b79`.
- Ran only `--get-once fixed` on an isolated Android 16 API 36 Google APIs x86-64 emulator (`BE2A.250530.026.F3`, emulator `37.3.9.0`) with Core `0.1.23`, Pi `1.10.0`, and published herdr-kt `0.4.0`. The driver used the default viewport, verified the exact text in the focused composer, and pressed Back to dismiss the keyboard only if Android reported it open.
- Alpha's selected route and exact saved draft were visible while one successful background `terminal.get` reply was held. The proxy substituted one error, then recorded two genuine Alpha gets and later list replies on the same Core connection. The same Pi route and exact saved draft were visible again without a tap or reconnect; explicit reselection also restored the draft. Host snapshots matched: the Pi identities and session journals did not change, and the model log contained zero bytes. Both cleanup checks passed and the lease exited zero.
- This follow-up changes only replay and evidence files. The two previously passing scenarios and physical hardware were not rerun.

## Inbox and Pi history after merging main, 2026-12-28

- `--history-activity` passed with the ordinary renderer-enabled debug APK built from `c274db8c352e4593ab22324288b9749505b5d632` (main `efad15dbdd4f56b93bcdb798e98f262fd29165b1`). APK SHA-256: `955ef37e71587e0a8bd82d472ad1727900e7ec5f6f8aee0ae58c3788b64f6253`. Pi bridge SHA-256: `d9c114a8a97b847097cb5886ca6d95e26eefdb0d9e613f502f3f8b3e601760e8`. This evidence-only follow-up does not change the APK or bridge inputs.
- The first application failure on the merge-only APK was opening Alpha's retained history after both rows showed **Idle**: Android showed “Could not read Pi history.” The bridge independently returned Alpha's history for its verified identity. A diagnostic build reported that the SDK had no SSH open slot available. History now shares the verification allowance, which reserves one of the four SDK open slots for other foreground actions.
- On the passing run, Alpha changed from **Idle** to **Needs you** while Beta stayed **Idle**. Opening Alpha → Beta → Alpha from the Inbox showed only the selected Pi's retained message and exact saved draft. Dismissing Alpha's dialog returned both rows to **Idle**. Both Pi identities and journals were unchanged, no model requests were recorded, and namespace and scratch cleanup passed.
- Used an isolated Android 16 API 36 Google APIs x86-64 emulator (`BE2A.250530.026.F3`, emulator `37.3.9.0`), Core `0.1.23`, Pi `1.10.0`, and published herdr-kt `0.4.0`. Did not rerun the prior activity, replacement, or one-shot scenarios, or test physical hardware.

## Recorded acceptance, 2026-12-27

- Ordinary APK SHA-256: `7c982826fb78b425db8a8663ccd3e03338bb740866681373d3140aee94a83e54`.
- Source and bridge base: `3f07ecd648b94f6564a38a826aede42861e26a9e`. The APK used an app-only patch series ending with the request-order patch, SHA-256 `32ed9c0952bb1556dcda90ca4b6f5343feec3437eb200f543d3529b36cf04bb8`.
- The aggregate patch, SHA-256 `17099f40d80dcf3c1e84b368b6c25e1e56dd22fdc724d737d243d18144138a94`, reproduces the app tree at `45be23cd0614cca5e946d3e10aef1f7c8cfd1662`. All 1,039 entries in the integration build and the replayed APK match byte-for-byte. The replayed APK was built before the integration commit.
- Android 16 API 36 x86-64, build `BE2A.250530.026.D1`, emulator `37.3.9.0`, published herdr-kt `0.4.0`, Core `0.1.23`, Herdr App `0.1.21`, Pi `1.10.0`.

All four leases ran in sequence on the same frozen fixture. Each exited zero, passed both cleanup checks, and left the fixture manifest unchanged.

| Replay | Observed result |
| --- | --- |
| No fault | Both rows appeared. Alpha showed **Working** while genuine list replies continued. Exactly one intended model request arrived and its first fragment was observed. Explicit Alpha reselection restored the exact draft, and Beta opened with an empty composer. |
| List fault | Four injected list errors left both rows visible with **Unknown · Stale snapshot**. Genuine list replies resumed on the same Core connection, and Alpha returned to **Working** before model release. The exact draft returned and Beta opened empty. The model received only the intended request. |
| Same-terminal replacement | The old route stayed unavailable without a composer or Send. Only an explicit Inbox tap opened the same-terminal replacement, which had an empty composer. No model requests or history writes occurred. |
| One-shot get | The open Alpha route and exact draft recovered on the same Core terminal and Pi without a tap or reconnect. Host checks found no journal changes, model bytes, or first fragment. |

These runs verify **Working** for the observed live response and **Unknown** when status evidence is stale or uncertain. They do not establish live mappings for **Needs you**, **Done**, or **Idle**. They do not reproduce the request-order race on Android, explain the underlying SSH stall, or cover physical devices.

## Check read-only fixture staging without Android

```sh
bash docs/evidence/170/replacement/test-fixture-staging.sh
```

The test stops at a stubbed build. It checks that the launcher keeps the build's exit code, removes the scratch copy, and leaves the read-only source unchanged.
