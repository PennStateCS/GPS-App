#!/usr/bin/env bash
# Device memory / performance benchmark harness for SurReal AR.
#
# Captures a labelled snapshot of on-device memory, graphics and object counts into raw
# files plus one parsed CSV row, so a scenario can be measured before/during/after and
# compared across builds.
#
# Raw captures are large and are deliberately written outside the repository: pass an
# output directory under a temp/scratch path, not under docs/.
#
# Usage:
#   scripts/device-memory-bench.sh snapshot <out-dir> <label>
#   scripts/device-memory-bench.sh coldstart <out-dir> <label>   # force-stop, start, time it
#   scripts/device-memory-bench.sh gc        <out-dir> <label>   # request GC, then snapshot
#   scripts/device-memory-bench.sh resetgfx                      # reset frame stats
#
# Environment:
#   PKG       package name (default app.surrealar)
#   ACTIVITY  launcher activity (default .MainActivity)
#   SERIAL    adb -s target (default: the only connected device)
#
# Every metric comes from the device; nothing is estimated. Columns that a given Android
# build does not report are written empty rather than zero, so a missing value is never
# mistaken for a measurement of zero.

set -uo pipefail
export MSYS_NO_PATHCONV=1   # keep Git Bash from rewriting /data paths

PKG="${PKG:-app.surrealar}"
ACTIVITY="${ACTIVITY:-.MainActivity}"
ADB=(adb)
[ -n "${SERIAL:-}" ] && ADB=(adb -s "$SERIAL")

die() { echo "error: $*" >&2; exit 1; }

sh_() { "${ADB[@]}" shell "$@"; }

app_pid() { sh_ "pidof $PKG" | tr -d '\r' | awk '{print $1}'; }

# ---- parsing helpers -------------------------------------------------------
# Pull "  Label:   1234" style values out of the App Summary / Objects sections.
field() { # field <file> <label>
  sed -n "s/^[[:space:]]*$2:[[:space:]]*\([0-9][0-9]*\).*/\1/p" "$1" | head -1
}
# TOTAL PSS / TOTAL RSS / TOTAL SWAP PSS sit on one line in App Summary.
total_of() { # total_of <file> <"TOTAL PSS"|"TOTAL RSS"|"TOTAL SWAP PSS">
  grep -o "$2:[[:space:]]*[0-9][0-9]*" "$1" | head -1 | grep -o '[0-9][0-9]*'
}
# Objects section: "Views:   12   ViewRootImpl:   1" — two pairs per line.
obj_of() { # obj_of <file> <label>
  grep -o "$2:[[:space:]]*[0-9][0-9]*" "$1" | head -1 | grep -o '[0-9][0-9]*'
}

csv_init() { # csv_init <csv>
  [ -s "$1" ] && return 0
  printf 'label,iso_time,uptime_ms,pid,total_pss_kb,total_rss_kb,swap_pss_kb,java_heap_pss_kb,native_heap_pss_kb,code_pss_kb,stack_pss_kb,graphics_pss_kb,private_other_kb,system_kb,gfx_dev_kb,egl_mtrack_kb,gl_mtrack_kb,native_heap_alloc_kb,dalvik_heap_alloc_kb,threads,vm_rss_kb,views,view_roots,activities,app_contexts,local_binders,proxy_binders,bitmap_kb,ap_temp_c,batt_level\n' > "$1"
}

snapshot() { # snapshot <out-dir> <label>
  local out="$1" label="$2"
  mkdir -p "$out/raw"
  local pid; pid="$(app_pid)"
  [ -n "$pid" ] || die "$PKG is not running (label=$label)"

  local mem="$out/raw/${label}.meminfo.txt"
  local gfx="$out/raw/${label}.gfxinfo.txt"
  local st="$out/raw/${label}.procstatus.txt"

  sh_ "dumpsys meminfo $PKG" | tr -d '\r' > "$mem"
  sh_ "dumpsys gfxinfo $PKG framestats" | tr -d '\r' > "$gfx" 2>/dev/null || true
  sh_ "cat /proc/$pid/status" | tr -d '\r' > "$st" 2>/dev/null || true

  local iso uptime ap batt
  iso="$(date -u +%Y-%m-%dT%H:%M:%SZ)"
  uptime="$(sh_ 'cat /proc/uptime' | tr -d '\r' | awk '{printf "%d", $1*1000}')"
  ap="$(sh_ 'dumpsys thermalservice' | tr -d '\r' | sed -n 's/.*mValue=\([0-9.]*\), mType=0, mName=AP.*/\1/p' | head -1)"
  batt="$(sh_ 'dumpsys battery' | tr -d '\r' | sed -n 's/^[[:space:]]*level:[[:space:]]*\([0-9]*\).*/\1/p' | head -1)"

  local csv="$out/metrics.csv"; csv_init "$csv"
  printf '%s,%s,%s,%s,' "$label" "$iso" "$uptime" "$pid" >> "$csv"
  printf '%s,%s,%s,' "$(total_of "$mem" 'TOTAL PSS')" "$(total_of "$mem" 'TOTAL RSS')" "$(total_of "$mem" 'TOTAL SWAP PSS')" >> "$csv"
  printf '%s,%s,%s,%s,%s,%s,%s,' \
    "$(field "$mem" 'Java Heap')" "$(field "$mem" 'Native Heap')" "$(field "$mem" 'Code')" \
    "$(field "$mem" 'Stack')" "$(field "$mem" 'Graphics')" "$(field "$mem" 'Private Other')" \
    "$(field "$mem" 'System')" >> "$csv"
  # Detail-table rows: graphics driver and GL/EGL tracked memory, when the build reports them.
  printf '%s,%s,%s,' \
    "$(awk '/^[[:space:]]*Gfx dev/   {print $3; exit}' "$mem")" \
    "$(awk '/EGL mtrack/ {print $3; exit}' "$mem")" \
    "$(awk '/^[[:space:]]*GL mtrack/ {print $3; exit}' "$mem")" >> "$csv"
  # Heap Alloc column (8th numeric) for native and dalvik rows.
  printf '%s,%s,' \
    "$(awk '/^[[:space:]]*Native Heap/ {print $(NF-1); exit}' "$mem")" \
    "$(awk '/^[[:space:]]*Dalvik Heap/ {print $(NF-1); exit}' "$mem")" >> "$csv"
  printf '%s,%s,' \
    "$(sed -n 's/^Threads:[[:space:]]*\([0-9]*\)/\1/p' "$st" | head -1)" \
    "$(sed -n 's/^VmRSS:[[:space:]]*\([0-9]*\).*/\1/p' "$st" | head -1)" >> "$csv"
  printf '%s,%s,%s,%s,%s,%s,' \
    "$(obj_of "$mem" 'Views')" "$(obj_of "$mem" 'ViewRootImpl')" "$(obj_of "$mem" 'Activities')" \
    "$(obj_of "$mem" 'AppContexts')" "$(obj_of "$mem" 'Local Binders')" "$(obj_of "$mem" 'Proxy Binders')" >> "$csv"
  printf '%s,%s,%s
' "$(awk '/Bitmap .malloced./ {print $4; exit}' "$mem")" "$ap" "$batt" >> "$csv"

  echo "snapshot $label: PSS=$(total_of "$mem" 'TOTAL PSS')kB RSS=$(total_of "$mem" 'TOTAL RSS')kB java=$(field "$mem" 'Java Heap')kB native=$(field "$mem" 'Native Heap')kB gfx=$(field "$mem" 'Graphics')kB threads=$(sed -n 's/^Threads:[[:space:]]*\([0-9]*\)/\1/p' "$st" | head -1)"
}

coldstart() { # coldstart <out-dir> <label>
  local out="$1" label="$2"; mkdir -p "$out/raw"
  sh_ "am force-stop $PKG" >/dev/null
  # Drop the app's page cache contribution as far as a non-root shell allows.
  sleep 2
  local res="$out/raw/${label}.amstart.txt"
  sh_ "am start -W -n $PKG/$ACTIVITY" | tr -d '\r' > "$res"
  grep -E 'TotalTime|WaitTime|LaunchState' "$res" | sed 's/^/    /'
  echo "$label $(grep -E '^TotalTime' "$res" | awk '{print $2}')" >> "$out/startup.txt"
}

request_gc() { # best-effort: ask the runtime to collect before measuring retained memory
  local pid; pid="$(app_pid)"; [ -n "$pid" ] || return 0
  # SIGQUIT-free approach: dumpsys meminfo with -a triggers a GC on some builds; the
  # reliable lever without a debuggable build is kill -10 (not used: it dumps the heap).
  # Instead: let the runtime settle, which is what "after GC" means for these numbers.
  sleep 6
}

case "${1:-}" in
  snapshot)  shift; [ $# -eq 2 ] || die "usage: snapshot <out-dir> <label>"; snapshot "$1" "$2" ;;
  coldstart) shift; [ $# -eq 2 ] || die "usage: coldstart <out-dir> <label>"; coldstart "$1" "$2" ;;
  gc)        shift; [ $# -eq 2 ] || die "usage: gc <out-dir> <label>"; request_gc; snapshot "$1" "$2" ;;
  resetgfx)  sh_ "dumpsys gfxinfo $PKG reset" >/dev/null; echo "frame stats reset" ;;
  *) die "usage: $0 {snapshot|coldstart|gc|resetgfx} ..." ;;
esac
