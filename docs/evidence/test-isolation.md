# Isolate a manual test

Use this guide when a Kelpi check needs Android, an SSH host, or another service outside the test process. The procedure for the specific check defines its isolation requirements.

1. **Name the product behavior.** Write down what the user needs to observe and what would fail the check. For example, a disposable SSH key still authenticates after restarting Kelpi, but the key and saved profile do not return after a restore. Keep product results separate from setup and cleanup results.
2. **Choose the test boundary.** Follow the specific procedure's controls for repeatability and external inputs. Remove workload the check does not need. Use standard tools to start and operate the device.
3. **Use disposable resources.** Assign one operator an exclusive test environment. Use a fresh guest or test service, clean state, and synthetic credentials. Do not use a shared device, live Core session, or production SSH host. Use only the connections the specific procedure allows.
4. **Check the boundary before running the app.** Verify that commands target the assigned environment and that the network meets the procedure's requirements. Read evidence from the environment it describes. For example, a network-namespace check must not infer interface state from an inherited sysfs mount. If you cannot verify the boundary, stop rather than falling back to a shared service.
5. **Run the smallest useful check.** Use the normal app entry point. Keep independent backup controls where needed to tell exclusion from a broken restore. Do not automate a prototype's screen sequence or treat a setup diagnostic as an app test. Reuse applicable evidence rather than repeating a passed check.
6. **Record the outcome and tear down.** Record the tested artifact, configuration, product observation, and cleanup result without exposing keys or raw captures. If startup blocks the check, record the product result as not run. Verify that the resources owned by the test are gone and report any unverified cleanup separately. Do not reuse a failed lease.

Use the [ordinary APK replay](android-replay/README.md) for the W01 stale-send and Inbox replacement scenarios. It records APK provenance and cleanup separately from the product result.

## Use standard Android device tooling

- For a one-off manual Android check, give [Appium UiAutomator2](https://appium.github.io/appium-uiautomator2-driver/latest/reference/capabilities/#emulator-avd) the name of a dedicated Android Virtual Device (AVD). Let Appium start the AVD and wait for it to be ready, or attach to the identified emulator. Use [Appium Inspector](https://github.com/appium/appium-inspector) to inspect and operate the app without writing an end-to-end test. Do not rely on automatic device selection. Verify that you stop the device you started when the session ends. Follow the [focused K02 storage check](k02/backup/README.md#focused-r01k02-ordinary-apk-storage-verification) for its device, connection, and external-input controls.
- For an existing Android instrumentation suite, consider [Gradle Managed Devices](https://developer.android.com/studio/test/gradle-managed-devices). Gradle creates, deploys to, and tears down those devices. This option supports API 27 and later. Do not add an instrumentation suite just to run a one-off prototype check.
- If startup fails, record whether the tool failed to start the emulator, detect the device, or install the app. Keep the error and exit status after removing sensitive details. A lost terminal session or missing log does not identify the failing component.

## Example: separate setup from credential storage

During K02, a smaller probe introduced a different isolation setup to check socket ownership without starting Android. That setup stopped before the probe could run. The probe passed after it reused the established two-step namespace launch and route checks. That pass established only that the probe worked in isolation. It did not show that Kelpi could save a key or exclude it from backup.

That historical probe does not establish the current [K02 storage procedure](k02/backup/README.md#focused-r01k02-ordinary-apk-storage-verification). For current one-host release verification, use the [R01 public release checks](../roadmap.md#r01-public-release-checks). The [R01 operator walkthrough](r01/operator-acceptance.md) covers the historical relay-based build.
