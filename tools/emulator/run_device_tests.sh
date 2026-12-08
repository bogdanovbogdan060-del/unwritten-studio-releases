#!/usr/bin/env bash
# Runs the instrumented tests on a booted emulator: installs the app + test APKs, places the Kokoro model in
# the app's private models directory (via run-as, debug build only), then runs the tests with am instrument.
# Usage: run_device_tests.sh <kokoro-model-dir> <report-dir>
set -euo pipefail
KOKORO=$1; REPORT=$2; mkdir -p "$REPORT"
PKG=studio.unwritten.app.dev
APK=$(ls app/build/outputs/apk/debug/*.apk | head -1)
TEST_APK=$(ls app/build/outputs/apk/androidTest/debug/*.apk | head -1)
adb wait-for-device
adb install -r -g "$APK"
adb install -r -g "$TEST_APK"
adb shell getprop ro.product.cpu.abi | tee "$REPORT/device.txt"
adb shell getprop ro.build.version.release | tee -a "$REPORT/device.txt"

# Kokoro model → /data/data/$PKG/files/models/kokoro-multi-lang-v1_0 (files needed by the engine only)
DEST=files/models/kokoro-multi-lang-v1_0
adb shell run-as $PKG mkdir -p $DEST
for f in model.onnx voices.bin tokens.txt lexicon-us-en.txt lexicon-gb-en.txt; do
  [ -f "$KOKORO/$f" ] || continue
  adb push "$KOKORO/$f" /data/local/tmp/$f >/dev/null
  adb shell "cat /data/local/tmp/$f | run-as $PKG sh -c 'cat > $DEST/$f'"
  adb shell rm /data/local/tmp/$f
done
adb shell run-as $PKG ls -l $DEST | tee "$REPORT/kokoro_files.txt"

set +e
# Two passes so a crash in one cannot hide the results of the other.
RUNNER=$PKG.test/androidx.test.runner.AndroidJUnitRunner
# First of all, on the freshly installed app with an empty database (before any other test writes data).
adb shell am instrument -w -r -e class "studio.unwritten.app.AppUiTest#freshInstallEmptyDatabase" $RUNNER | tee "$REPORT/ui_freshInstallEmptyDatabase.txt"
echo "UI-RESULT freshInstallEmptyDatabase: $(grep -E '^OK \(|^FAILURES|shortMsg' "$REPORT/ui_freshInstallEmptyDatabase.txt" | head -1)"
adb shell am instrument -w -r -e requireKokoro true -e class studio.unwritten.app.ChannelsDeviceTest,studio.unwritten.app.VoiceDeviceTest,studio.unwritten.app.CharacterDeviceTest,studio.unwritten.app.ChannelWorkspaceDeviceTest,studio.unwritten.app.LocaleDeviceTest $RUNNER | tee "$REPORT/instrument_device.txt"
# Each UI test in its own pass: a crash in one cannot hide the result of the others.
: > "$REPORT/instrument_ui.txt"
# Gmail on the emulator image crashes without Play accounts and its dialog covers the screen: turn it off.
adb shell pm disable-user --user 0 com.google.android.gm >/dev/null 2>&1 || true
adb shell am broadcast -a android.intent.action.CLOSE_SYSTEM_DIALOGS >/dev/null 2>&1 || true
for t in wizardDuplicateAndVoiceList appLanguageAndThemeAreIndependentOfChannels characterStudioAnd3dViewer identityLockInStudio identityReviewBeforeApproval rigSectionInStudio viewerShowsTrueColours viewerReviewTools characterThreeDWorkflows channelWorkspacesAreSeparate; do
  # At most 10 minutes per UI test, so one stuck test cannot use up the job's time and hide the others' results.
  timeout 600 adb shell am instrument -w -r -e class "studio.unwritten.app.AppUiTest#$t" $RUNNER | tee "$REPORT/ui_$t.txt"
  if [ "${PIPESTATUS[0]}" = 124 ]; then echo "TIMED OUT after 10 minutes" >> "$REPORT/ui_$t.txt"; adb shell am force-stop $PKG; fi
  echo "UI-RESULT $t: $(grep -E '^OK \(|^FAILURES|shortMsg|^TIMED OUT' "$REPORT/ui_$t.txt" | head -1)"
  cat "$REPORT/ui_$t.txt" >> "$REPORT/instrument_ui.txt"
done
set -e
adb pull /sdcard/Android/data/$PKG/files/shots "$REPORT/shots" >/dev/null 2>&1 || echo "no screenshots"
ls "$REPORT/shots" 2>/dev/null || true
cat "$REPORT/instrument_device.txt" "$REPORT/instrument_ui.txt" > "$REPORT/instrument.txt"
adb logcat -d > "$REPORT/logcat.txt" || true
grep -E "VOICE-TEST|THREED-TEST" "$REPORT/logcat.txt" | tee "$REPORT/voice_results.txt" || true
echo "== Test failures reported by the runner (logcat) =="
grep -E "TestRunner: (failed|finished|started)" "$REPORT/logcat.txt" | tail -20 || true
grep -A25 "TestRunner: ----- begin exception -----" "$REPORT/logcat.txt" | head -80 || true
echo "== UI test steps and app crashes =="
grep -E "UI-TEST : (step|3D|FAILED|hierarchy|tap|no draft)" "$REPORT/logcat.txt" | head -200 || true
grep -A30 "FATAL EXCEPTION" "$REPORT/logcat.txt" | head -90 || true
echo "== Filament =="
grep -E "Filament|filament" "$REPORT/logcat.txt" | grep -v NamespaceManager | tail -40 || true
echo "== Native crashes =="
grep -E -A40 "Fatal signal|\*\*\* \*\*\* \*\*\*" "$REPORT/logcat.txt" | head -80 || true
grep -E "ActivityManager: Process studio.unwritten.app.dev .* has died|am_crash|Force finishing" "$REPORT/logcat.txt" | head -10 || true
# am instrument exits 0 even on test failures: decide from its output.
echo "== Summary =="
grep -E "^OK \(|^Tests run|^FAILURES|shortMsg" "$REPORT/instrument_device.txt" "$REPORT/instrument_ui.txt" || true
grep -B2 -A12 "INSTRUMENTATION_STATUS: stack=" "$REPORT/instrument.txt" | head -120 || true
for f in instrument_device.txt ui_freshInstallEmptyDatabase.txt ui_wizardDuplicateAndVoiceList.txt ui_appLanguageAndThemeAreIndependentOfChannels.txt ui_characterStudioAnd3dViewer.txt ui_identityLockInStudio.txt ui_identityReviewBeforeApproval.txt ui_rigSectionInStudio.txt ui_viewerShowsTrueColours.txt ui_viewerReviewTools.txt ui_characterThreeDWorkflows.txt ui_channelWorkspacesAreSeparate.txt; do
  if grep -q "FAILURES!!!\|Process crashed" "$REPORT/$f" || ! grep -q "^OK (" "$REPORT/$f"; then echo "Instrumented tests FAILED ($f)"; FAIL=1; fi
done
[ -z "${FAIL:-}" ] || exit 1
