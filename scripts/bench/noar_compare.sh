#!/usr/bin/env bash
source "$(dirname "${BASH_SOURCE[0]}")/lib_install.sh"
# Non-AR device comparison across APKs: cold start, idle memory and heap configuration.
#
# Needs no screen taps, so it works even when UI automation is blocked. Reports the
# runtime heap limit actually in force, which is what determines the geometry budget.
#
#   noar_compare.sh <out.csv> <label>=<apk> [<label>=<apk> ...]
set -u
OUT="$1"; shift
PKG=app.surrealar
REPS="${REPS:-5}"

hdr="arm,rep,cold_ms,idle_pss_kb,idle_native_kb,idle_java_kb,dalvik_heap_size_kb,dalvik_heap_alloc_kb,threads"
[ -f "$OUT" ] || echo "$hdr" > "$OUT"

for spec in "$@"; do
  label="${spec%%=*}"; apk="${spec#*=}"
  echo "=== $label: installing"
  reclaim_memory "$PKG" >/dev/null 2>&1
  install_apk "$apk" >/dev/null 2>&1 || { echo "  install failed"; continue; }
  sleep 4
  for r in $(seq 1 "$REPS"); do
    adb shell am force-stop $PKG >/dev/null 2>&1; sleep 2
    adb shell input keyevent KEYCODE_WAKEUP >/dev/null 2>&1
    cold=$(adb shell "am start -W -n $PKG/.MainActivity" 2>/dev/null | tr -d '\r' | sed -n 's/^TotalTime:[[:space:]]*\([0-9]*\)/\1/p')
    sleep 25                                   # let startup settle before measuring idle
    mem=$(adb shell "dumpsys meminfo $PKG" 2>/dev/null | tr -d '\r')
    pid=$(adb shell pidof $PKG | tr -d '\r' | awk '{print $1}')
    pss=$(echo "$mem"    | grep -o 'TOTAL PSS:[[:space:]]*[0-9]*' | grep -o '[0-9]*')
    nat=$(echo "$mem"    | sed -n 's/^[[:space:]]*Native Heap:[[:space:]]*\([0-9]*\).*/\1/p' | head -1)
    jav=$(echo "$mem"    | sed -n 's/^[[:space:]]*Java Heap:[[:space:]]*\([0-9]*\).*/\1/p' | head -1)
    # Dalvik Heap detail row: Pss Private Private Swap Rss HeapSize HeapAlloc HeapFree
    hsz=$(echo "$mem" | awk '/^[[:space:]]*Dalvik Heap/ {print $(NF-2); exit}')
    hal=$(echo "$mem" | awk '/^[[:space:]]*Dalvik Heap/ {print $(NF-1); exit}')
    thr=$(adb shell "ls /proc/$pid/task | wc -l" 2>/dev/null | tr -d '\r')
    echo "$label,$r,${cold:-},${pss:-},${nat:-},${jav:-},${hsz:-},${hal:-},${thr:-}" >> "$OUT"
    echo "  rep $r: cold=${cold}ms pss=${pss}kB heapSize=${hsz}kB threads=${thr}"
  done
done
echo "written to $OUT"
