#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")/.."
# Offline CI must never inherit a developer's explicit live school-test opt-in.
unset SCHEDULE_LIVE_PROBE SCHEDULE_TEST_ACCOUNT SCHEDULE_TEST_PASSWORD ZSLF_LIVE_TEST ZSLF_USERNAME ZSLF_PASSWORD
python3 -B scripts/verify-wrapper.py
python3 -B scripts/display_text_guard.py --root .
python3 -B scripts/architecture_guard.py --root .
# Most KMP tests are commonTest: run them once on the JVM here. The Android
# build still compiles every module, and these host suites exercise the Android
# updater, notification/widget contracts, Compose screens, and product wiring.
host_tests=(
  :platform:updates:testAndroidHostTest
  :platform:schedule-native:testAndroidHostTest
  :feature:accountrecovery:ui:testAndroidHostTest
  :feature:auth:ui:testAndroidHostTest
  :feature:campusnet:ui:testAndroidHostTest
  :feature:run:ui:testAndroidHostTest
  :feature:schedule:ui:testAndroidHostTest
  :shared:testAndroidHostTest
)
if (( $# > 1 )); then
  echo 'Usage: scripts/ci-android.sh [--full-host-tests]' >&2; exit 2
fi
case "${1:-}" in
  '') ;;
  --full-host-tests) host_tests=(testAndroidHostTest) ;;
  *) echo 'Usage: scripts/ci-android.sh [--full-host-tests]' >&2; exit 2 ;;
esac
bash ./gradlew --no-daemon --stacktrace \
  -PbetterZslfEdition=standard \
  jvmTest -x :desktopApp:jvmTest "${host_tests[@]}" \
  :platform:android-host:testDebugUnitTest \
  :platform:android-host:lintDebug \
  :androidApp:testDebugUnitTest \
  :androidApp:lintDebug \
  :androidApp:assembleDebug
