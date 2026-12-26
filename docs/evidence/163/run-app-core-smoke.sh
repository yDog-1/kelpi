#!/usr/bin/env bash
set -euo pipefail
evidence=$(cd "$(dirname "$0")" && pwd)
root=$(git -C "$evidence" rev-parse --show-toplevel)
source "$evidence/private-core.sh"
archive=${1:?path to the official Core v0.1.23 Linux x86-64 archive required}
shift

# The caller must also ensure Gradle configuration and init scripts do not set this
# property indirectly; this smoke is intended to use the published SDK artifact.
property_arg=false
for arg in "$@"; do
    if "$property_arg"; then
        property_arg=false
        case "$arg" in
            kelpiWatchSdkRepo|kelpiWatchSdkRepo=*)
                echo 'ERROR: kelpiWatchSdkRepo is incompatible with the published SDK smoke.' >&2
                exit 2
                ;;
        esac
    fi
    case "$arg" in
        -P|--project-prop) property_arg=true ;;
        -PkelpiWatchSdkRepo|-PkelpiWatchSdkRepo=*|--project-prop=kelpiWatchSdkRepo|--project-prop=kelpiWatchSdkRepo=*)
            echo 'ERROR: kelpiWatchSdkRepo is incompatible with the published SDK smoke.' >&2
            exit 2
            ;;
    esac
done
if [[ ${ORG_GRADLE_PROJECT_kelpiWatchSdkRepo+x} ]]; then
    echo 'ERROR: ORG_GRADLE_PROJECT_kelpiWatchSdkRepo is incompatible with the published SDK smoke.' >&2
    exit 2
fi

: "${JAVA_HOME:?set JDK 17 JAVA_HOME}"
: "${ANDROID_HOME:?set an Android SDK with platform 36 and build tools 36.0.0}"
: "${GRADLE_USER_HOME:?set a private Gradle user home}"
if ! ip=$(command -v ip); then
    echo 'SKIP: ip is required to bring up loopback for the isolated Gradle worker.' >&2
    exit 77
fi
unset KELPI_163_CORE
JAVA_HOME=$(realpath "$JAVA_HOME")
ANDROID_HOME=$(realpath "$ANDROID_HOME")
GRADLE_USER_HOME=$(realpath -m "$GRADLE_USER_HOME")
export JAVA_HOME ANDROID_HOME GRADLE_USER_HOME

scratch=$(mktemp -d /tmp/k163.XXXXXX)
trap 'rm -rf -- "$scratch"' EXIT
prepare_private_core "$scratch" "$archive"

test_class=jp.ydog.kelpi.session.CoreInventorySmokeTest
app_args=("$@" --no-daemon -PkelpiJvmOnly=true
    :app:verifyAndroidArtifact :app:testJvmUnitTest --rerun --tests "$test_class")

# Resolve runtime dependencies before disabling external networking. The smoke skips without KELPI_163_CORE.
"$root/gradlew" -p "$root" "${app_args[@]}"

run_private_core "$scratch" 120 bash -c '
    set -euo pipefail
    ip=$1
    root=$2
    export ANDROID_HOME=$3 GRADLE_USER_HOME=$4 ANDROID_USER_HOME="$HOME/.android"
    shift 4
    # The envelope appends the Core executable and sleep paths to the command.
    export KELPI_163_CORE="${@: -2:1}"
    "$ip" link set lo up
    exec "$root/gradlew" -p "$root" --offline "${@:1:$#-2}"
' kelpi-app-smoke "$ip" "$root" "$ANDROID_HOME" "$GRADLE_USER_HOME" "${app_args[@]}"

python3 - "$root/app/build/test-results/testJvmUnitTest/TEST-$test_class.xml" <<'PY'
import sys
import xml.etree.ElementTree as ET

suite = ET.parse(sys.argv[1]).getroot()
expected = {'tests': '1', 'failures': '0', 'errors': '0', 'skipped': '0'}
if any(suite.get(key) != value for key, value in expected.items()):
    raise SystemExit(f'Expected one passing app smoke test, got {suite.attrib}')
print('PASS: app smoke test ran (1 passed, 0 skipped)')
PY
