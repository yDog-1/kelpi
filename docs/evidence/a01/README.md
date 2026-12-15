# A01: Android SDK consumption

**Pass for build-time consumption only.** The pinned herdr-kt source published its Android AAR to a disposable local Maven repository. A separate Android application resolved that AAR, compiled an actual `JsonLineCodec` call and a Compose UI, and assembled a debug APK. The manifest merger rejected minSdk 24 and accepted 26. No compatibility checks were disabled. This selects **minSdk 26** for the first integration; it does not establish runtime behavior on API 26 or determine whether a different SDK build could support a lower API.

## Toolchain tested

- herdr-kt commit `d1cf92ff2b9772fce7d30c1bd3422b0246be2e44`, published as `jp.ydog.herdr-kt:herdr-kt:0.1.0-SNAPSHOT`; Gradle selected `herdr-kt-android` AAR and its transitive dependencies from publication metadata.
- Gradle 9.6.1 (pinned SDK wrapper); Android Gradle Plugin 9.2.0; Compose compiler plugin 2.4.21; AGP built-in Kotlin support; SDK itself uses Kotlin 2.4.21. No Kotlin metadata version check was bypassed.
- Compose BOM 2025.10.01, Activity Compose 1.11.0, Material 3 from the BOM; Java toolchain/JDK 17.0.21.1+2; compileSdk/targetSdk 36; build tools 36.0.0; minSdk 26.
- Linux x86-64, installed Android SDK API 36. On this NixOS host the downloaded Maven AAPT2 cannot execute. The run selected the installed SDK's working AAPT2 2.20-13193326 with `android.aapt2FromMavenOverride`; this changes the executable, not Android or Kotlin compatibility checks. AGP labels that option experimental.

## Reproduce

Use an existing herdr-kt Git repository containing the exact commit. Install the specified SDK and JDK, accept the applicable SDK license independently, and ensure Gradle dependencies can be resolved. The script archives the pinned commit, publishes to a fresh temporary Maven repository, checks the expected minSdk 24 failure, then builds at 26. It deletes all generated artifacts on exit and does not change the source repositories. The AAR and snapshot repository are rebuilt on every run; the SHA, not the snapshot version, pins the source. The Gradle wrapper verifies its distribution checksum.

```sh
export ANDROID_HOME=/path/to/installed/android-sdk
export JAVA_HOME=/path/to/jdk-17
# Only if the Maven AAPT2 cannot run on this host:
export AAPT2_OVERRIDE="$ANDROID_HOME/build-tools/36.0.0/aapt2"
docs/evidence/a01/run.sh /path/to/herdr-kt
```

## Sanitized run record

Command as above, with Android SDK `/nix/store/1zjradvhwpf85c3qnkikf3nir7ymyg8f-androidsdk/libexec/android-sdk`, JDK `/nix/store/3wjagmg92qd8i4sn8qqgv74781iwgag7-openjdk-17.0.21.1+2/lib/openjdk`, AAPT2 from that SDK, and the local herdr-kt checkout. Exit **0**.

```text
SDK publishAllPublicationsToReleaseTestRepository: BUILD SUCCESSFUL
uses-sdk:minSdkVersion 24 cannot be smaller than version 26 declared in library [jp.ydog.herdr-kt:herdr-kt-android:0.1.0-SNAPSHOT]
Expected manifest rejection at minSdk 24 confirmed.
Resolved SDK AAR: jp.ydog.herdr-kt:herdr-kt-android:0.1.0-SNAPSHOT (aar)
:checkDebugAarMetadata, :compileDebugKotlin, :processDebugMainManifest,
:processDebugResources, :dexBuilderDebug, :packageDebug, :assembleDebug: passed
BUILD SUCCESSFUL
```

The first attempt with Gradle's downloaded AAPT2 failed to launch on NixOS; an attempt with another installed SDK's unpatched AAPT2 failed similarly. The final run uses the working installed binary. AGP warned that the AAPT2 override is experimental and that `libandroidx.graphics.path.so` could not be stripped and was packaged unchanged. Gradle warned of deprecated features incompatible with Gradle 10. These did not disable checks or prevent APK assembly.

The earlier initial feasibility record observed that Kelpi's then-current Kotlin 2.2 toolchain rejected the SDK's 2.4 metadata after raising minSdk. This probe establishes that the toolchain above compiles that reference without suppressing the check; it does not claim every combination in between fails or succeeds. Integrating this toolchain into the real app remains separate work.

## Boundary

This is not an SSH, host-key, device, emulator, lifecycle, or security-storage test. The APK was assembled but not installed or executed. A02 must use a consumed AAR to retrieve real session data on both emulator and physical device and reject a changed host key; this result does not pass A02.
