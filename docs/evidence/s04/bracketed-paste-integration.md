# Bracketed-paste renderer patch integration

The renderer bootstrap applies `docs/evidence/s04/connectbot-origin-close.patch` first, then `gradle/patches/connectbot-bracketed-paste.patch`, then `gradle/patches/connectbot-ime-view.patch`. The bracketed-paste patch does not touch `Terminal.kt`. Patch hashes and the resulting source tree pins are in `gradle/terminal-renderer.properties`.

The renderer exposes `TerminalEmulator.bracketedPasteEnabled: Boolean`. It reads libvterm's current DEC private mode 2004 through a synchronized native call; the initial and reset state is false. Reading after close throws the existing `TerminalClosedException`. This is a snapshot, not an atomic transaction with a later paste write: terminal output can change the mode after the read. Callers should sample it as close to encoding the paste as their input ordering permits.

Run the host-only libvterm test with `bash docs/evidence/s04/run-bracketed-paste-test.sh /path/to/termlib-git-repository`. It checks the initial state, fragmented enable and disable sequences, resize, and reset. It does not exercise JNI, Android, or ordering against concurrent input.
