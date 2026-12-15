# S06 Android launcher verification

The opt-in APK opened through its Android `MAIN` and `LAUNCHER` entry, without instrumentation or the S05 replay driver. The private emulator reached an OpenSSH endpoint on its host machine through `10.0.2.2`. It did not use ADB reverse.

| Item | Tested value |
| --- | --- |
| App change | `7e1895a` |
| APK | `app/build/outputs/apk/s06/app-s06.apk` |
| APK SHA-256 | `5788357cb97f1820244722698b52998b1c3bdb3055535874405689a4f4580645` |
| Android | API 36, Android 16, Google APIs x86-64, emulator 37.3.9 |
| Host | NixOS x86-64, OpenSSH 10.6p2, Core 0.1.23, Pi 1.10.0 |
| herdr-kt | `d1cf92ff2b9772fce7d30c1bd3422b0246be2e44` |
| Renderer AAR SHA-256 | `204176116948a82503b4745e062c503990c7be92e2ab664821e6c2ef210517e3` |

The host started two existing Pi processes. Only `t1` loaded the bridge. A second Core client observed `t1`. With a wrong host-key blob, the app showed [Host key rejected](wrong-pin.png) and the forced-command log was empty. With the original pin at the same endpoint, the app [listed `t1` and `t2`](sessions.png). The host log recorded the Core connection and the Pi identity request. The configured session offered a composer. The unconfigured session offered terminal access without a composer.

The S06 APK contains the pinned renderer libraries and notices. The APK manifest sets `allowBackup=false` and declares no instrumentation. To inspect the variant boundary, run `aapt dump xmltree APK AndroidManifest.xml` and inspect the ZIP entries and DEX strings in each APK. The ordinary debug and release APKs had no `PrototypeActivity`, `LiveFixtureActivity`, `s06.properties`, `s06-client-key`, `android.permission.INTERNET`, or `libjni_cb_term.so`. The ZIP entries in all three APKs contained no private-key block. The test credential was staged with `run-as` and removed by uninstalling the prototype. The host helper removes the synthetic keys when stopped.

This check does not cover a physical device, a separate network host, repeatable sends, use of the second client after Kelpi disconnects, or recovery after a full network outage. Follow the [setup and cleanup steps](README.md) to repeat the launcher check.
