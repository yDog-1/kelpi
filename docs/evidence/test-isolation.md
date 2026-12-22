# Isolate a manual test

Use this guide when a Kelpi check needs Android, an SSH host, or another service outside the test process. The procedure for the specific check defines its isolation requirements.

1. **Name the product behavior.** Write down what the user needs to observe and what would fail the check. For example, a disposable SSH key still authenticates after restarting Kelpi, but the key and saved profile do not return after a restore. Keep product results separate from setup and cleanup results.
2. **Reuse a setup that has passed.** Keep its isolation boundary and preflight tools. Remove workload the check does not need. When you need a different way to start or operate the device, use a standard tool and verify that change separately before running the app.
3. **Use disposable resources.** Assign one operator an exclusive test environment. Use a fresh guest or test service, isolated state, and synthetic credentials. Do not attach to a shared device, default ADB server, live Core session, or production SSH host. Use only the connections the specific procedure allows.
4. **Check the boundary before running the app.** Verify that commands target the assigned environment and that the network meets the procedure's requirements. Read evidence from the environment it describes. For example, a network-namespace check must not infer interface state from an inherited sysfs mount. If you cannot verify the boundary, stop rather than falling back to a shared service.
5. **Run the smallest useful check.** Use the normal app entry point. Keep independent backup controls where needed to tell exclusion from a broken restore. Do not automate a prototype's screen sequence or treat a setup diagnostic as an app test. Reuse applicable evidence rather than repeating a passed check.
6. **Record the outcome and tear down.** Record the tested artifact, configuration, product observation, and cleanup result without exposing keys or raw captures. If startup blocks the check, record the product result as not run. Verify that the resources owned by the test are gone and report any unverified cleanup separately. Do not reuse a failed lease.

## Use standard Android device tooling

- For a one-off manual Android check, give [Appium UiAutomator2](https://appium.github.io/appium-uiautomator2-driver/latest/reference/capabilities/#emulator-avd) the name of a dedicated Android Virtual Device (AVD). Let Appium start the AVD and wait for it to be ready. Use [Appium Inspector](https://github.com/appium/appium-inspector) to inspect and operate the app without writing an end-to-end test. Do not rely on automatic device selection. Keep ownership of the emulator explicit, and verify that you stop the device you started when the session ends. UiAutomator2 uses ADB port forwarding. Use it only when the test procedure allows forwarding. The [focused K02 storage check](k02/backup/README.md#focused-r01k02-ordinary-apk-storage-verification) permits the selected guest's `systemPort` forward and owned loopback Appium API within its private boundary.
- For an existing Android instrumentation suite, consider [Gradle Managed Devices](https://developer.android.com/studio/test/gradle-managed-devices). Gradle creates, deploys to, and tears down those devices. This option supports API 27 and later. Do not add an instrumentation suite just to run a one-off prototype check.
- If startup fails, record whether the tool failed to start the emulator, detect the device, or install the app. Keep the error and exit status after removing sensitive details. A lost terminal session or missing log does not identify the failing component.

## Example: separate setup from credential storage

During K02, a smaller probe introduced a different isolation setup to check socket ownership without starting Android. That setup stopped before the probe could run. The probe passed after it reused the established two-step namespace launch and route checks. That pass established only that the probe worked in isolation. It did not show that Kelpi could save a key or exclude it from backup.

Keep the [K02 storage procedure's isolation requirements](k02/backup/README.md#focused-r01k02-ordinary-apk-storage-verification) for that run. Use the [R01 operator walkthrough](r01/operator-acceptance.md) for the separate one-host flow.
