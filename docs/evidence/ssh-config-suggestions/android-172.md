# Native SSH config picker check

The first renderer-enabled debug APK was built from `feat/android-ssh-config-suggestions` at base `8e05873` plus the initial #172 changes. Its SHA-256 was `3bff6293a3cc74af7e3fc7ebd93fcf71a557bd13d8d6f0f556520f5a07d904d4`. The APK contains `lib/x86_64/libjni_cb_term.so`.

A private Android 16 API 36 x86_64 emulator ran build `BE2A.250530.026.D1`. The emulator used a new AVD and home, ports 5790 and 5791, and a dedicated ADB server on port 21672. After restricting the ADB server to the emulator, `emulator-5790` was its only device. The Downloads files, RSA host public key, and generated client key were synthetic. No real host or credential was used.

## Activity recreation

**Don't keep activities** was enabled through Android Developer options. On the pre-fix renderer-enabled APK, the picker returned after `MainActivity` was destroyed and created again. The endpoint fields lost `manual.example`, `2207`, and `manualuser`. The port reset to `22`. A probe build with the draft in the launcher ViewModel alone still reset the form.

On the first fix APK:

- Canceled **Choose SSH config** with those manual endpoints, a confirmed host pin, and a generated client key. The endpoints, exact host fingerprint, checked confirmation, and exact client public key survived.
- Reopened **Choose SSH config** and selected `synthetic.txt`. The `demo` suggestion appeared without changing the manual endpoints, pin confirmation, or client public key. Tapping the suggestion updated the endpoint fields and unchecked the pin confirmation.
- Android's event log recorded `wm_on_destroy_called`, `wm_on_create_called`, and `wm_on_activity_result_called` in the same app process on both picker returns.

## Ordinary picker use

With **Don't keep activities** disabled, selection showed `demo` without changing the manual form. Tapping `demo` filled `demo.example.test`, `2222`, and `testuser`. The host remained editable and was changed to `demo.example.test.edited`. Canceling another pick left the suggestion and the edited fields intact.

A file containing `Include elsewhere` and a file containing `Host attached` with `HostName mapped.example#attached` each reported **No supported SSH config entries found.** Both preserved the edited endpoints. Neither opened an SSH connection. A force-stop and relaunch returned to a fresh form.

No save or connection was attempted on the emulator. Save and host removal resetting setup were checked in `LauncherViewModelTest`. Unreadable document handling was checked in `SshConfigSuggestionsTest`, not on the emulator. No release APK, physical device, or live SSH session was tested.

`ktlintFormat`, `ktlintCheck`, `:app:testDebugUnitTest`, and `:app:assembleDebug` passed using the local Android SDK 36 AAPT2 override and the existing renderer publication. The JVM suite passed 261 tests with one opt-in Core smoke test skipped. The emulator and dedicated ADB server were shut down, all three ports were free, and the temporary AVD and synthetic files were removed.

## PR #200 ownership and in-flight read follow-up

The renderer-enabled APK built from `720fb3859dfd4edc9321bbb0bb5f16a3603108e5` plus the ownership and read-lifecycle changes had SHA-256 `c1548569e07c6b511dfec5dd04dd5fb811e1d4ac98ea2fa40fb6d64cc7ca93a5`. It ran on a fresh private Android 16 API 36 emulator, build `BE2A.250530.026.F3`, with a dedicated ADB server. The test used synthetic keys and a synthetic `DocumentsProvider` that held its document pipe until an explicit release.

- With **Don't keep activities** enabled, select the held document in the native picker. Wait for **Reading SSH config…**. Return Home, then reopen the same launcher task. Android logged Activity destruction and recreation in the same process, after the read began and before the provider released the bytes. The recreated form kept the manual fields and received the suggestion after release. Only a tap applied the suggestion.
- Open and cancel a picker in a second launcher. Its form stayed empty. The original launcher kept its endpoint fields, exact fingerprint, confirmation, and generated client public key. The JVM test separately verified distinct tokens and rejected absent and mismatched tokens.
- Finish a launcher while another synthetic read is blocked. The provider's writer received `EPIPE`, which confirmed that Kelpi closed the read end before the provider released it. The synthetic helper reported the error; Kelpi did not crash.
- Use the ordinary Downloads picker. File selection showed the suggestion without changing the edited fields. Canceling another pick preserved both values and suggestions.

`ktlintFormat`, `ktlintCheck`, `:app:testDebugUnitTest`, and `:app:assembleDebug` passed. The JVM suite passed 264 tests with one opt-in skip. The emulator and its ADB server stopped, their ports were free, and the temporary AVD and synthetic host key were removed. The replay did not test process death, a cloud document provider, a release APK, a physical device, or live SSH.
