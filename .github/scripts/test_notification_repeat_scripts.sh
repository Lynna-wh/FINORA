#!/bin/sh
# Regression tests for repeat_notification_flake.sh / summarize_notification_repeat.sh using STUB instrumentation output.
# Runs anywhere with a POSIX sh (no emulator). Exit 0 only when every case behaves as specified.
SD=$(cd "$(dirname "$0")" && pwd)
SUMM="$SD/summarize_notification_repeat.sh"
COL="$SD/repeat_notification_flake.sh"
T=$(mktemp -d); trap 'rm -rf "$T"' EXIT
FAILS=0
ok()   { echo "PASS  $1"; }
bad()  { echo "FAIL  $1"; FAILS=$((FAILS+1)); }
expect_rc() { # name expected actual
  if [ "$2" = "$3" ]; then ok "$1 (rc=$3)"; else bad "$1 expected rc=$2 got rc=$3"; fi; }

pass_single() { printf '\ncom.finora.finance.FinoraComposeUiTest:.\n\nTime: 2.1\n\nOK (1 test)\n\n' > "$1"; }
pass_class()  { printf '\ncom.finora.finance.FinoraComposeUiTest:............\n\nTime: 30\n\nOK (12 tests)\n\n' > "$1"; }
assert_single() { printf '\ncom.finora.finance.FinoraComposeUiTest:\nError in t(com.finora.finance.FinoraComposeUiTest):\njava.lang.AssertionError: wait[subs-screen] timeout: x\n\nFAILURES!!!\nTests run: 1,  Failures: 1\n\n' > "$1"; }
crash_single()  { printf '\ncom.finora.finance.FinoraComposeUiTest:\nError in t(com.finora.finance.FinoraComposeUiTest):\njava.lang.IllegalStateException: You must call setGraph() before calling getGraph()\n\tat androidx.navigation.NavController.getGraph(NavController.kt:103)\n\nFAILURES!!!\nTests run: 1,  Failures: 1\n\n' > "$1"; }
fail_class()    { printf '\ncom.finora.finance.FinoraComposeUiTest:.....\nError in testDatabaseReadError(com.finora.finance.FinoraComposeUiTest):\nandroidx.compose.ui.test.ComposeTimeoutException: Condition still not satisfied after 5000 ms\n\nFAILURES!!!\nTests run: 12,  Failures: 1\n\nThere was 1 failure:\n1) testDatabaseReadError(com.finora.finance.FinoraComposeUiTest)\nandroidx.compose.ui.test.ComposeTimeoutException\n' > "$1"; }
crash_class()   { printf 'INSTRUMENTATION_RESULT: shortMsg=Process crashed.\nINSTRUMENTATION_CODE: 0\n' > "$1"; }

mk() { # dir singles classes
  mkdir -p "$1"; i=1; while [ $i -le "$2" ]; do pass_single "$1/single-$i.txt"; i=$((i+1)); done
  i=1; while [ $i -le "$3" ]; do pass_class "$1/class-$i.txt"; i=$((i+1)); done; }

# 1. all passing
mk "$T/a" 5 3; sh "$SUMM" "$T/a" 5 3 >/dev/null; expect_rc "all pass" 0 $?
grep -q '^SUMMARY single_total=5 single_ok=5 single_fail=0 class_total=3 class_ok=3 class_fail=0' "$T/a/summary.txt" && ok "all pass counts" || bad "all pass counts"

# 2. single-test failure (assertion) and crash
mk "$T/b" 5 3; assert_single "$T/b/single-2.txt"; sh "$SUMM" "$T/b" 5 3 >/dev/null; expect_rc "single assertion failure" 1 $?
grep -q 'single_ok=4 single_fail=1' "$T/b/summary.txt" && grep -q '^SINGLE 2 FAIL ASSERTION' "$T/b/summary.txt" && ok "single failure classified ASSERTION" || bad "single failure classified ASSERTION"
mk "$T/b2" 5 3; crash_single "$T/b2/single-4.txt"; sh "$SUMM" "$T/b2" 5 3 >/dev/null; expect_rc "single crash failure" 1 $?
grep -q '^SINGLE 4 FAIL CRASH' "$T/b2/summary.txt" && grep -q 'setGraph' "$T/b2/summary.txt" && ok "crash classified CRASH with message" || bad "crash classification"

# 3. whole-class failure: executed class with failed test names vs class that never executed
mk "$T/c" 5 3; fail_class "$T/c/class-2.txt"; sh "$SUMM" "$T/c" 5 3 >/dev/null; expect_rc "class test failure" 1 $?
grep -q '^CLASS 2 FAIL class_executed=yes tests_run=12 failed_tests=1 names=\[testDatabaseReadError\]' "$T/c/summary.txt" && ok "class failure names failed test" || bad "class failure names failed test"
mk "$T/c2" 5 3; crash_class "$T/c2/class-1.txt"; sh "$SUMM" "$T/c2" 5 3 >/dev/null; expect_rc "class execution crash" 1 $?
grep -q '^CLASS 1 FAIL class_executed=no CRASH' "$T/c2/summary.txt" && ok "class crash distinguished from test failure" || bad "class crash distinguished"

# 4. multiple failures, counts add up
mk "$T/d" 6 4; assert_single "$T/d/single-1.txt"; crash_single "$T/d/single-3.txt"; fail_class "$T/d/class-2.txt"; crash_class "$T/d/class-4.txt"
sh "$SUMM" "$T/d" 6 4 >/dev/null; expect_rc "multiple failures" 1 $?
grep -q '^SUMMARY single_total=6 single_ok=4 single_fail=2 class_total=4 class_ok=2 class_fail=2' "$T/d/summary.txt" && ok "multiple failure counts (ok+fail=total)" || bad "multiple failure counts"

# 5. missing and malformed output count as FAILURES (never as pass)
mk "$T/e" 4 2; rm "$T/e/single-2.txt"; printf 'garbage\n' > "$T/e/single-3.txt"; : > "$T/e/class-1.txt"; printf 'no verdict here\n' > "$T/e/class-2.txt"
sh "$SUMM" "$T/e" 4 2 >/dev/null; expect_rc "missing/malformed output" 1 $?
grep -q 'single_ok=2 single_fail=2 class_total=2 class_ok=0 class_fail=2' "$T/e/summary.txt" && ok "missing/malformed counted as failures" || bad "missing/malformed counted"
mk "$T/e2" 3 1; sh "$SUMM" "$T/e2" 3 2 >/dev/null; expect_rc "fewer class outputs than required" 1 $?

# 6. inconsistent summary counts
printf 'SINGLE 1 PASS\nSINGLE 2 PASS\nCLASS 1 OK OK (12 tests)\nSUMMARY single_total=3 single_ok=3 single_fail=0 class_total=1 class_ok=1 class_fail=0\n' > "$T/f.txt"
sh "$SUMM" --check-summary "$T/f.txt" >/dev/null; expect_rc "declared total != run lines" 3 $?
printf 'SINGLE 1 PASS\nSINGLE 2 WEIRD\nSUMMARY single_total=2 single_ok=1 single_fail=0 class_total=0 class_ok=0 class_fail=0\n' > "$T/g.txt"
sh "$SUMM" --check-summary "$T/g.txt" >/dev/null; expect_rc "ok+fail != total" 3 $?
printf 'SINGLE 1 PASS\nCLASS 1 OK OK (12 tests)\nSUMMARY single_total=1 single_ok=1 single_fail=0 class_total=1 class_ok=1 class_fail=0\n' > "$T/h.txt"
sh "$SUMM" --check-summary "$T/h.txt" >/dev/null; expect_rc "consistent summary accepted" 0 $?
sh "$SUMM" --check-summary "$T/nonexistent.txt" >/dev/null; expect_rc "missing summary file" 1 $?

# 7. collector end-to-end with a stub adb: exit code must follow the results
cat > "$T/adb" <<'S'
#!/bin/sh
# stub adb: `shell am instrument ...` prints canned output chosen by $STUB_MODE and a per-call counter.
case "$1" in
  logcat) exit 0;;
  shell)
    n=$(cat "$STUB_DIR/n" 2>/dev/null || echo 0); n=$((n+1)); echo $n > "$STUB_DIR/n"
    if [ "$STUB_MODE" = "fail2" ] && [ "$n" -eq 2 ]; then
      printf '\nError in t(x):\njava.lang.AssertionError: wait[subs-screen] timeout\n\nFAILURES!!!\nTests run: 1,  Failures: 1\n'
    elif echo "$*" | grep -q '#'; then printf '\nOK (1 test)\n'
    else printf '\nOK (12 tests)\n'; fi;;
esac
S
chmod +x "$T/adb"; mkdir -p "$T/w" "$T/stubstate"
STUB_DIR="$T/stubstate" STUB_MODE=pass ADB="$T/adb" NOTIF_SKIP_INSTALL=1 NOTIF_WORKDIR="$T/w" NOTIF_OUT="$T/o1" NOTIF_SINGLE_RUNS=3 NOTIF_CLASS_RUNS=2 sh "$COL" >/dev/null; expect_rc "collector all pass" 0 $?
rm -f "$T/stubstate/n"
STUB_DIR="$T/stubstate" STUB_MODE=fail2 ADB="$T/adb" NOTIF_SKIP_INSTALL=1 NOTIF_WORKDIR="$T/w" NOTIF_OUT="$T/o2" NOTIF_SINGLE_RUNS=3 NOTIF_CLASS_RUNS=2 sh "$COL" >/dev/null; expect_rc "collector propagates a failure (no unconditional exit 0)" 1 $?
grep -q '^SINGLE 2 FAIL' "$T/o2/summary.txt" && ok "collector keeps failing run detail" || bad "collector keeps failing run detail"

echo "----"; [ $FAILS -eq 0 ] && echo "ALL SCRIPT REGRESSION TESTS PASSED" || echo "$FAILS FAILED"
exit $FAILS
