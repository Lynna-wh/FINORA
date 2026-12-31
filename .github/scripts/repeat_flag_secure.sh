#!/bin/sh
# Repeats the FLAG_SECURE UI test and the whole Compose UI class on one booted emulator (adb instrument, no Gradle per run).
cd "$GITHUB_WORKSPACE/android" || exit 1
./gradlew installDebug installDebugAndroidTest --no-daemon > /tmp/install.log 2>&1 || { tail -30 /tmp/install.log; exit 1; }
R=com.finora.finance.test/androidx.test.runner.AndroidJUnitRunner
: > "$GITHUB_WORKSPACE/repeat-results.txt"
i=1
while [ $i -le 40 ]; do
  adb shell am instrument -w -e class com.finora.finance.FinoraComposeUiTest#testScreenshotPrivacySettingControlsWindowFlagSecure $R > /tmp/r.txt 2>&1
  if grep -q '^OK (1 test)' /tmp/r.txt; then echo "SINGLE $i PASS" >> "$GITHUB_WORKSPACE/repeat-results.txt"; else echo "SINGLE $i FAIL $(grep -m3 -E 'Condition|Exception|Error' /tmp/r.txt | tr '\n' ' ' | cut -c1-300)" >> "$GITHUB_WORKSPACE/repeat-results.txt"; fi
  i=$((i+1))
done
i=1
while [ $i -le 10 ]; do
  adb shell am instrument -w -e class com.finora.finance.FinoraComposeUiTest $R > /tmp/c.txt 2>&1
  echo "CLASS $i $(grep -E '^OK \(|^Tests run' /tmp/c.txt | tr '\n' ' ') $(grep -c 'ComposeTimeoutException' /tmp/c.txt) timeouts" >> "$GITHUB_WORKSPACE/repeat-results.txt"
  grep -E 'reset timeout|wait\[|Error in|AssertionError|FinoraComposeUiTest\.kt:[0-9]+' /tmp/c.txt | head -8 >> "$GITHUB_WORKSPACE/repeat-details.txt"
  i=$((i+1))
done
exit 0
