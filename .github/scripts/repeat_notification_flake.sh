#!/bin/sh
# Repeats the notification record-payment test (the open flake) on ONE booted emulator, without Gradle per run.
# Evidence only: nothing here changes the test, its assertion, or its 5,000 ms timeout.
#   single-test runs : NOTIF_SINGLE_RUNS (default 30)
#   whole-class runs : NOTIF_CLASS_RUNS  (default 10)  -- the flake was observed in class runs (test ordering / shared state)
# Per run it keeps the instrument output and the FinoraFlake/AndroidRuntime logcat lines (state timeline dumped by the test).
cd "$GITHUB_WORKSPACE/android" || exit 1
./gradlew installDebug installDebugAndroidTest --no-daemon > /tmp/install.log 2>&1 || { tail -30 /tmp/install.log; exit 1; }
R=com.finora.finance.test/androidx.test.runner.AndroidJUnitRunner
T=com.finora.finance.FinoraComposeUiTest#testNotificationActionsAndRecordPaymentContextDrainAndSurviveProcessDeathWithoutPinLock
C=com.finora.finance.FinoraComposeUiTest
OUT="$GITHUB_WORKSPACE/notif-repeat"
mkdir -p "$OUT"
: > "$OUT/summary.txt"
S=${NOTIF_SINGLE_RUNS:-30}
K=${NOTIF_CLASS_RUNS:-10}
i=1
while [ $i -le "$S" ]; do
  adb logcat -c
  adb shell am instrument -w -e class "$T" "$R" > "$OUT/single-$i.txt" 2>&1
  adb logcat -d -s FinoraFlake:V AndroidRuntime:E > "$OUT/single-$i.logcat.txt" 2>&1
  if grep -q '^OK (1 test)' "$OUT/single-$i.txt"; then
    echo "SINGLE $i PASS" >> "$OUT/summary.txt"
  else
    echo "SINGLE $i FAIL $(grep -m2 -E 'wait\[|AssertionError|Exception' "$OUT/single-$i.txt" | tr '\n' ' ' | cut -c1-400)" >> "$OUT/summary.txt"
  fi
  i=$((i+1))
done
i=1
while [ $i -le "$K" ]; do
  adb logcat -c
  adb shell am instrument -w -e class "$C" "$R" > "$OUT/class-$i.txt" 2>&1
  adb logcat -d -s FinoraFlake:V AndroidRuntime:E > "$OUT/class-$i.logcat.txt" 2>&1
  echo "CLASS $i $(grep -E '^OK \(|^Tests run' "$OUT/class-$i.txt" | tr '\n' ' ') timeouts=$(grep -c 'ComposeTimeoutException\|wait\[' "$OUT/class-$i.txt")" >> "$OUT/summary.txt"
  i=$((i+1))
done
exit 0
