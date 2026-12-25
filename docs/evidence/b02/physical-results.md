# Record physical background SSH verification

Use this worksheet with the [B02 procedure](README.md) for an approved, disposable physical Android device. It records evidence; it does not replace the setup, safety checks, or action steps in that procedure. Do not use a device merely because it appears on USB. If ownership, approval, ADB access, or isolation is missing, stop and record the run as blocked.

Copy this file outside the checkout for each run. Do not commit raw logs, private keys, host addresses, session files, or other sensitive data. Replace sensitive identifiers with consistent labels in the summary. Keep captures in the private test directory described by the B02 procedure.

## Run identity and boundary

- Operator and UTC date:
- Approval and exclusive assignment of device and host:
- Device model, Android API, build fingerprint, and OEM battery restrictions:
- Selected device serial label and verified ADB target:
- Revision, dirty state, and debug APK SHA-256:
- Notification permission, battery saver, charging, lock, and network:
- Disposable host and listener labels, independently verified host key fingerprint, and route used:
- Core terminal label, Pi PID and process start time, and session ID label:
- Baseline prompt and response observed:
- Host observer and local Pi peer verified independently of the Android network path:
- Blockers or deviations:

Do not proceed if the device, host, route, or test identity cannot be verified. A USB reverse mapping does not establish radio-loss or reboot evidence.

## Record each action

Copy the following block for each action: app switch, screen off with lock, network interruption, in-app Disconnect, and Android reboot. Add separate blocks for Exit if it is a distinct product control, and for forced Doze if tested. Use a fresh marker for each phone turn. Follow the B02 procedure for held turns, observation intervals, and peer prompts.

- Action and marker:
- Start, action, recovery, and end times in UTC; actual dwell and observation durations:
- Preconditions verified, including first fragment and active routes when applicable:
- Android lifecycle, service, notification, connection attempts, and visible result:
- Host evidence: original SSH peer tuple and connection identity; survived, replaced, closed, or unknown:
- Pi evidence: terminal, PID, process start time, and session ID before and after; local peer result:
- Marker counts before and after: Pi user message records; model calls with marker as latest user message:
- Recovery interaction: automatic transport reconnect, explicit **Reconnect**, or not applicable:
- Host-key verification and fresh data after recovery:
- Result: pass, fail, blocked, or not run:
- Evidence references, uncertainty, and limits:

For network interruption, record the route loss and restoration separately from the SSH result. Record whether the original verified host was reachable again. A TCP cut is not a radio-loss test. If connection attribution is missing, mark transport survival unknown.

For Disconnect and Exit, record whether the service, notification, and SSH connections stayed absent throughout the observation window. Record whether the original Pi accepted the local peer prompt. Do not treat Home, force-stop, or Android's **Active apps** stop as the product control.

For reboot, record boot IDs before and after, host reachability, and observations before launch and after first unlock. Record whether the saved profile remained idle until intentional **Connect**. A changed boot ID without a reachable host cannot establish the no-restart result.

A single Pi journal entry and model invocation show no duplicate execution in those sources. They do not prove that no duplicate request was sent. Record wire-level no-replay as unverified unless request evidence establishes it. Do not press **Send** to recover an uncertain turn.

## Close the run

- Cleanup of assigned profile or app, fixture keys, reverse mappings, and owned processes:
- Cleanup verification or remaining unverified resources:
- Summary of passed, failed, blocked, and unrun actions:
- Platform limits and unresolved observations:

Keep physical-device results separate from emulator results. Do not infer indefinite connection survival or absence of retries beyond the recorded observation window.
