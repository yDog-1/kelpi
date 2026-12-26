#!/usr/bin/env bash
set -euo pipefail
if [[ $# -lt 2 || $2 != --accept-android-sdk-license ]]; then
    echo 'Usage: scripts/bootstrap-terminal-renderer.sh /path/to/termlib --accept-android-sdk-license [--allow-gradle-downloads] [--release]' >&2
    exit 2
fi
shifted_args=("${@:3}")
variant=debug
downloads=false
for arg in "${shifted_args[@]}"; do
    case "$arg" in
        --release) variant=release ;;
        --allow-gradle-downloads) downloads=true ;;
        *) echo "Unknown option: $arg" >&2; exit 2 ;;
    esac
done
: "${ANDROID_HOME:?Set ANDROID_HOME to an existing licensed Android SDK}"
: "${JDK21:?Set JDK21 to an installed JDK 21}"
source_repo=$(cd "$1" && pwd)
root=$(cd "$(dirname "$0")/.." && pwd)
source "$root/gradle/terminal-renderer.properties"
fail() { printf '%s\n' "$*" >&2; exit 2; }
check_hash() { printf '%s  %s\n' "$1" "$2" | sha256sum --check --status || fail "Checksum mismatch: $2"; }

out="$root/.terminal-renderer"
[[ $variant == debug ]] || out="$root/.terminal-renderer-release"
[[ ! -e "$out" && ! -L "$out" ]] || fail "Move $out aside before republishing. Gradle verifies the existing publication."
[[ $(uname -s)/$(uname -m) == Linux/x86_64 ]] || fail 'The renderer bootstrap expects an x86-64 Linux host.'
export JAVA_HOME="$JDK21" PATH="$JDK21/bin:$PATH" ANDROID_SDK_ROOT="$ANDROID_HOME"
[[ $("$JAVA_HOME/bin/java" -version 2>&1) == *'version "21.'* ]] || fail 'JDK21 is not a JDK 21 installation.'
[[ -f "$ANDROID_HOME/platforms/android-36/android.jar" ]] || fail 'Install Android platform 36 first.'
aapt2="$ANDROID_HOME/build-tools/36.0.0/aapt2"
[[ -x "$aapt2" ]] || fail 'Install Android build-tools 36.0.0 first.'
[[ -x "$ANDROID_HOME/ndk/$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin/clang" ]] || fail "Install NDK $ndk first."
[[ -x "$ANDROID_HOME/cmake/$cmake/bin/cmake" ]] || fail "Install CMake $cmake first."

args=(--no-daemon -Dorg.gradle.java.installations.auto-download=false -Pandroid.builder.sdkDownload=false "-Pandroid.aapt2FromMavenOverride=$aapt2")
if [[ $downloads == false ]]; then
    # --offline governs dependency resolution, not the wrapper's distribution download.
    distribution="${GRADLE_USER_HOME:-$HOME/.gradle}/wrapper/dists/gradle-$gradle-bin/$gradle_cache"
    [[ -f "$distribution/gradle-$gradle-bin.zip.ok" && -x "$distribution/gradle-$gradle/bin/gradle" ]] ||
        fail "Gradle $gradle is not cached. Populate the wrapper cache or rerun with --allow-gradle-downloads."
    args+=(--offline)
fi

patch="$root/docs/evidence/s04/connectbot-origin-close.patch"
bracketed_patch="$root/gradle/patches/connectbot-bracketed-paste.patch"
ime_patch="$root/gradle/patches/connectbot-ime-view.patch"
check_hash "$patch_sha" "$patch"
check_hash "$bracketed_patch_sha" "$bracketed_patch"
check_hash "$ime_patch_sha" "$ime_patch"
work=$(mktemp -d "$root/.terminal-publish.XXXXXXXX")
trap 'rm -rf "$work"' EXIT
src="$work/source"
stage="$work/publication"
notices="$stage/assets/notices"
mkdir -p "$notices"
git clone --quiet --no-local --no-checkout "$source_repo" "$src"
git -C "$src" -c advice.detachedHead=false checkout --quiet "$engine"
git -C "$src" apply --index "$patch"
git -C "$src" apply --index "$bracketed_patch"
git -C "$src" apply --index "$ime_patch"
[[ $(git -C "$src" write-tree) == "$patched" ]] || fail 'The patched ConnectBot tree does not match the pin.'
[[ $(git -C "$src" rev-parse "$patched:lib/src/main/cpp") == "$native" ]] || fail 'The native source tree does not match the pin.'
cp "$src/LICENSE" "$notices/CONNECTBOT-APACHE-2.0.txt"
cp "$src/lib/src/main/cpp/libvterm/LICENSE" "$notices/LIBVTERM-MIT.txt"
check_hash "$apache_sha" "$notices/CONNECTBOT-APACHE-2.0.txt"
check_hash "$mit_sha" "$notices/LIBVTERM-MIT.txt"
printf 'ConnectBot termlib, Copyright 2025 Kenny Root.\nUpstream %s with local patches in order:\noutput-origin and close: %s\nbracketed paste: %s\nIME view: %s\n' \
    "$engine" "$patch_sha" "$bracketed_patch_sha" "$ime_patch_sha" > "$notices/CONNECTBOT-MODIFICATIONS.txt"
check_hash "$modifications_sha" "$notices/CONNECTBOT-MODIFICATIONS.txt"

printf 'Building ConnectBot %s (patched tree %s) with installed NDK %s and CMake %s.\n' "$engine" "$patched" "$ndk" "$cmake"
if [[ $variant == release ]]; then task=assembleRelease; else task=assembleDebug; fi
(cd "$src" && ./gradlew "${args[@]}" ":lib:$task")
cp "$src/lib/build/outputs/aar/lib-$variant.aar" "$stage/termlib.aar"
read -r aar_sha _ < <(sha256sum "$stage/termlib.aar")
if [[ $variant == release ]]; then
    printf '%s\n%s\n%s\n%s\n' "$engine" "$patched" "$variant" "$aar_sha" > "$stage/.kelpi-terminal-pin"
else
    printf '%s\n%s\n%s\n' "$engine" "$patched" "$aar_sha" > "$stage/.kelpi-terminal-pin"
fi
mv -T "$stage" "$out"
printf 'Published %s/termlib.aar SHA-256 %s\n' "$out" "$aar_sha"
