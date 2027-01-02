#!/bin/sh
# Repeats the notification record-payment test (the open flake) on ONE booted emulator, without Gradle per run.
# Evidence + gate: nothing here changes the test, its assertion, or its 5,000 ms timeout, and the script now EXITS
# NON-ZERO when any required single or class repetition fails (see summarize_notification_repeat.sh).
#   single-test runs : NOTIF_SINGLE_RUNS (default 30)
#   whole-class runs : NOTIF_CLASS_RUNS  (default 10)
# Per run it keeps the COMPLETE `am instrument` output and the unfiltered-by-truncation logcat lines for the
# FinoraFlake (state timeline), FinoraNav (navigation effect decisions), FinoraStall (compose stall probe: lifecycle,
# main-thread ping, draw passes, recomposer state, composition heartbeat), AndroidRuntime (full crash stacks) and
# ActivityManager (process start/death, relaunch) tags, plus a *.wm.logcat.txt of ActivityTaskManager/WindowManager lines mentioning finora.
# Test hooks (used only by the script regression tests): ADB, NOTIF_SKIP_INSTALL=1, NOTIF_OUT, NOTIF_WORKDIR.
SD=$(dirname "$0")
ADB=${ADB:-adb}
cd "${NOTIF_WORKDIR:-$GITHUB_WORKSPACE/android}" || exit 1
if [ "${NOTIF_SKIP_INSTALL:-0}" != "1" ]; then
  ./gradlew installDebug installDebugAndroidTest --no-daemon > /tmp/install.log 2>&1 || { tail -30 /tmp/install.log; exit 1; }
fi
R=com.finora.finance.test/androidx.test.runner.AndroidJUnitRunner
T=com.finora.finance.FinoraComposeUiTest#testNotificationActionsAndRecordPaymentContextDrainAndSurviveProcessDeathWithoutPinLock
C=com.finora.finance.FinoraComposeUiTest
OUT="${NOTIF_OUT:-$GITHUB_WORKSPACE/notif-repeat}"
mkdir -p "$OUT"
S=${NOTIF_SINGLE_RUNS:-30}
K=${NOTIF_CLASS_RUNS:-10}
LOGTAGS="FinoraFlake:V FinoraNav:V FinoraStall:V AndroidRuntime:E ActivityManager:I"
i=1
while [ $i -le "$S" ]; do
  $ADB logcat -c
  $ADB shell am instrument -w -e class "$T" "$R" > "$OUT/single-$i.txt" 2>&1
  $ADB logcat -d -s $LOGTAGS > "$OUT/single-$i.logcat.txt" 2>&1
  $ADB logcat -d -s ActivityTaskManager:I WindowManager:I 2>&1 | grep -i finora > "$OUT/single-$i.wm.logcat.txt" || true
  i=$((i+1))
done
i=1
while [ $i -le "$K" ]; do
  $ADB logcat -c
  $ADB shell am instrument -w -e class "$C" "$R" > "$OUT/class-$i.txt" 2>&1
  $ADB logcat -d -s $LOGTAGS > "$OUT/class-$i.logcat.txt" 2>&1
  $ADB logcat -d -s ActivityTaskManager:I WindowManager:I 2>&1 | grep -i finora > "$OUT/class-$i.wm.logcat.txt" || true
  i=$((i+1))
done
# Classification + gate. Any failed/malformed/missing run, or inconsistent counts, => non-zero exit.
sh "$SD/summarize_notification_repeat.sh" "$OUT" "$S" "$K"
exit $?
