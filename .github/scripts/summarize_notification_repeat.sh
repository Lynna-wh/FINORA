#!/bin/sh
# Classifies every notification repeat run from its saved `am instrument` output and FAILS (non-zero) on any failure.
#   usage: summarize_notification_repeat.sh <outdir> <expected_single_runs> <expected_class_runs>
#          summarize_notification_repeat.sh --check-summary <summary.txt>      (re-verifies a written summary only)
# Exit codes: 0 all runs passed and counts are consistent | 1 at least one failed/malformed/missing run
#             3 summary counts are internally inconsistent (ok + fail != total, or declared != recomputed)
# Malformed or missing output counts as a FAILURE (never as a pass). Evidence only: no test, assertion or timeout is touched.

count() { grep -c "$1" "$2" 2>/dev/null || true; }

verify_summary() {  # $1 = summary file; recomputes counts from the run lines and compares with the SUMMARY line
  f=$1
  st=$(count '^SINGLE [0-9]* ' "$f"); so=$(count '^SINGLE [0-9]* PASS' "$f"); sf=$(count '^SINGLE [0-9]* FAIL' "$f")
  ct=$(count '^CLASS [0-9]* ' "$f");  co=$(count '^CLASS [0-9]* OK' "$f");    cf=$(count '^CLASS [0-9]* FAIL' "$f")
  bad=0
  [ $((so + sf)) -eq "$st" ] || { echo "INCONSISTENT single: ok($so)+fail($sf)!=total($st)"; bad=1; }
  [ $((co + cf)) -eq "$ct" ] || { echo "INCONSISTENT class: ok($co)+fail($cf)!=total($ct)"; bad=1; }
  decl=$(grep '^SUMMARY ' "$f" | tail -1)
  want="SUMMARY single_total=$st single_ok=$so single_fail=$sf class_total=$ct class_ok=$co class_fail=$cf"
  case "$decl" in "$want"*) ;; *) echo "INCONSISTENT declared summary [$decl] != recomputed [$want]"; bad=1;; esac
  [ $bad -eq 0 ] && return 0
  return 3
}

if [ "$1" = "--check-summary" ]; then
  [ -f "$2" ] || { echo "MISSING summary file $2"; exit 1; }
  verify_summary "$2"; rc=$?
  [ $rc -ne 0 ] && exit $rc
  grep -q ' FAIL' "$2" && exit 1
  exit 0
fi

OUT=$1; S=${2:-30}; K=${3:-10}
[ -d "$OUT" ] || { echo "MISSING output dir $OUT"; exit 1; }
SUM="$OUT/summary.txt"; : > "$SUM"

first_detail() { grep -m3 -E 'wait\[|AssertionError|Exception|Process crashed|shortMsg' "$1" | tr '\n' ' ' | cut -c1-600; }

i=1
while [ "$i" -le "$S" ]; do
  f="$OUT/single-$i.txt"
  if [ ! -s "$f" ]; then echo "SINGLE $i FAIL MISSING_OUTPUT" >> "$SUM"
  elif grep -q '^OK (1 test)' "$f"; then echo "SINGLE $i PASS" >> "$SUM"
  elif grep -q 'FAILURES!!!\|Process crashed\|shortMsg=' "$f"; then
    cat=ASSERTION; if ! grep -q 'AssertionError\|ComposeTimeoutException' "$f"; then cat=CRASH; fi
    echo "SINGLE $i FAIL $cat file=single-$i.txt logcat=single-$i.logcat.txt $(first_detail "$f")" >> "$SUM"
  else echo "SINGLE $i FAIL MALFORMED_OUTPUT file=single-$i.txt" >> "$SUM"; fi
  i=$((i+1))
done

i=1
while [ "$i" -le "$K" ]; do
  f="$OUT/class-$i.txt"
  if [ ! -s "$f" ]; then echo "CLASS $i FAIL MISSING_OUTPUT" >> "$SUM"
  elif grep -q '^OK ([0-9][0-9]* tests\?)' "$f"; then echo "CLASS $i OK $(grep -m1 '^OK (' "$f") timeouts=$(grep -c 'ComposeTimeoutException\|wait\[' "$f")" >> "$SUM"
  elif grep -q '^Tests run: ' "$f"; then
    run=$(grep -m1 '^Tests run: ' "$f" | sed 's/Tests run: *\([0-9]*\),.*/\1/')
    nfail=$(grep -m1 '^Tests run: ' "$f" | sed 's/.*Failures: *\([0-9]*\).*/\1/')
    names=$(grep -E '^[0-9]+\) ' "$f" | sed 's/^[0-9]*) \([A-Za-z0-9_]*\)(.*/\1/' | tr '\n' ',' | sed 's/,$//')
    listed=$(grep -cE '^[0-9]+\) ' "$f")
    note=""; [ "$listed" -eq "$nfail" ] || note=" listed_failures=${listed}_MISMATCH"
    echo "CLASS $i FAIL class_executed=yes tests_run=$run failed_tests=$nfail names=[$names] file=class-$i.txt logcat=class-$i.logcat.txt$note" >> "$SUM"
  elif grep -q 'Process crashed\|shortMsg=' "$f"; then echo "CLASS $i FAIL class_executed=no CRASH file=class-$i.txt $(first_detail "$f")" >> "$SUM"
  else echo "CLASS $i FAIL MALFORMED_OUTPUT file=class-$i.txt" >> "$SUM"; fi
  i=$((i+1))
done

st=$(count '^SINGLE [0-9]* ' "$SUM"); so=$(count '^SINGLE [0-9]* PASS' "$SUM"); sf=$(count '^SINGLE [0-9]* FAIL' "$SUM")
ct=$(count '^CLASS [0-9]* ' "$SUM");  co=$(count '^CLASS [0-9]* OK' "$SUM");    cf=$(count '^CLASS [0-9]* FAIL' "$SUM")
echo "SUMMARY single_total=$st single_ok=$so single_fail=$sf class_total=$ct class_ok=$co class_fail=$cf" >> "$SUM"
verify_summary "$SUM"; rc=$?
[ $rc -ne 0 ] && exit $rc
[ "$st" -eq "$S" ] && [ "$ct" -eq "$K" ] || { echo "EXPECTED single=$S class=$K but summarized single=$st class=$ct"; exit 1; }
[ "$sf" -eq 0 ] && [ "$cf" -eq 0 ] || exit 1
exit 0
