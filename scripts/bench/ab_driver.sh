#!/usr/bin/env bash
source "$(dirname "${BASH_SOURCE[0]}")/lib_install.sh"
# Counterbalanced A/B: alternate two APKs, running the same benchmark on each.
#
# Alternating rather than running all of one arm then all of the other, so device
# warming, battery drain and thermal drift bias both arms equally.
#
#   ab_driver.sh <apk_a> <tag_a> <apk_b> <tag_b> <task> <reps> [deadline]
#
# Requires BENCH_OUT. Every run records its own manifest entry; a failed install
# or a failed run is recorded and the driver moves to the next cell rather than
# aborting the whole matrix.
set -u
A_APK="$1"; A_TAG="$2"; B_APK="$3"; B_TAG="$4"; TASK="$5"; REPS="${6:-3}"; DL="${7:-08:00}"
cd "$(dirname "$0")/../.."
: "${BENCH_OUT:?set BENCH_OUT}"
LOG="$BENCH_OUT/ab_driver.log"

stamp() { date "+%H:%M:%S"; }
say() { echo "[$(stamp)] $*" | tee -a "$LOG"; }

past_deadline() {
  python -I -c "
import sys,datetime as d
h,m=(int(x) for x in '$DL'.split(':'))
now=d.datetime.now(); dl=now.replace(hour=h,minute=m,second=0,microsecond=0)
if dl<=now: dl+=d.timedelta(days=1)
sys.exit(0 if (dl-now).total_seconds()<600 else 1)"
}

run_cell() {   # run_cell <apk> <tag> <rep>
  local apk="$1" tag="$2" rep="$3"
  if past_deadline; then say "deadline near, stopping"; return 1; fi
  say "install $tag (rep $rep)"
  reclaim_memory "$PKG" >>"$LOG" 2>&1
  if ! install_apk "$apk" >>"$LOG" 2>&1; then
    say "INSTALL FAILED for $tag rep $rep - skipping cell"; return 0
  fi
  sleep 4
  say "run $TASK  arm=$tag rep=$rep"
  python -I scripts/bench/overnight.py --run "$TASK" --repeat "${tag}${rep}" --deadline "$DL" >>"$LOG" 2>&1
  say "done $tag rep $rep"
}

say "=== A/B start: $A_TAG vs $B_TAG, $REPS reps of $TASK, deadline $DL ==="
for r in $(seq 1 "$REPS"); do
  # alternate the leading arm each repetition so neither is always first
  if [ $((r % 2)) -eq 1 ]; then
    run_cell "$A_APK" "$A_TAG" "$r" || break
    run_cell "$B_APK" "$B_TAG" "$r" || break
  else
    run_cell "$B_APK" "$B_TAG" "$r" || break
    run_cell "$A_APK" "$A_TAG" "$r" || break
  fi
done
say "=== A/B complete ==="
