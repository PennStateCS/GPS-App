#!/usr/bin/env bash
# Long non-AR soak: the app foregrounded on Home with the external receiver streaming,
# sampled at a fixed interval. Needs no screen taps, so it runs when UI automation is blocked.
#
# Answers whether the process grows over hours outside the AR screen — the case that matters for
# an extended field session spent mostly on the map and coordinate list.
#
#   gnss_soak.sh <out.csv> <hours> [interval_s]
#
# Records file descriptors and thread count alongside memory: an fd leak from the NMEA link or
# diagnostic logging would show here and nowhere else.
set -u
OUT="$1"; HOURS="$2"; IV="${3:-60}"
PKG=app.surrealar
END=$(( $(date +%s) + $(python -I -c "print(int(float('$HOURS')*3600))") ))

echo "sample,iso,uptime_s,pss_kb,rss_kb,java_kb,native_kb,gfx_kb,threads,fds,ap_temp_c,batt,nmea_rate" > "$OUT"

adb shell am force-stop $PKG >/dev/null 2>&1; sleep 2
adb shell input keyevent KEYCODE_WAKEUP >/dev/null 2>&1
adb shell am start -n $PKG/.MainActivity >/dev/null 2>&1
sleep 25

n=0
while [ "$(date +%s)" -lt "$END" ]; do
  pid=$(adb shell pidof $PKG 2>/dev/null | tr -d '\r' | awk '{print $1}')
  if [ -z "$pid" ]; then
    echo "$n,$(date -u +%FT%TZ),,,,,,,,,,APP_GONE" >> "$OUT"
    echo "  sample $n: app gone - restarting"
    adb shell am start -n $PKG/.MainActivity >/dev/null 2>&1; sleep 20; n=$((n+1)); continue
  fi
  mem=$(adb shell "dumpsys meminfo $PKG" 2>/dev/null | tr -d '\r')
  pss=$(echo "$mem" | grep -o 'TOTAL PSS:[[:space:]]*[0-9]*' | grep -o '[0-9]*')
  rss=$(echo "$mem" | grep -o 'TOTAL RSS:[[:space:]]*[0-9]*' | grep -o '[0-9]*')
  jav=$(echo "$mem" | sed -n 's/^[[:space:]]*Java Heap:[[:space:]]*\([0-9]*\).*/\1/p' | head -1)
  nat=$(echo "$mem" | sed -n 's/^[[:space:]]*Native Heap:[[:space:]]*\([0-9]*\).*/\1/p' | head -1)
  gfx=$(echo "$mem" | sed -n 's/^[[:space:]]*Graphics:[[:space:]]*\([0-9]*\).*/\1/p' | head -1)
  thr=$(adb shell "ls /proc/$pid/task 2>/dev/null | wc -l" | tr -d '\r')
  fds=$(adb shell "ls /proc/$pid/fd 2>/dev/null | wc -l" | tr -d '\r')
  up=$(adb shell 'cat /proc/uptime' 2>/dev/null | tr -d '\r' | awk '{printf "%d",$1}')
  ap=$(adb shell 'dumpsys thermalservice' 2>/dev/null | tr -d '\r' | sed -n 's/.*mValue=\([0-9.]*\), mType=0, mName=AP.*/\1/p' | head -1)
  bat=$(adb shell 'dumpsys battery' 2>/dev/null | tr -d '\r' | sed -n 's/^[[:space:]]*level:[[:space:]]*\([0-9]*\).*/\1/p' | head -1)
  # NMEA rate as the app itself reports it, so the receiver's liveness is recorded with the memory
  rate=$(adb logcat -d -t 400 2>/dev/null | grep -oE "linesPerSecond=[0-9.]+" | tail -1 | cut -d= -f2)
  echo "$n,$(date -u +%FT%TZ),${up:-},${pss:-},${rss:-},${jav:-},${nat:-},${gfx:-},${thr:-},${fds:-},${ap:-},${bat:-},${rate:-}" >> "$OUT"
  [ $((n % 10)) -eq 0 ] && echo "  sample $n: pss=${pss}kB native=${nat}kB thr=${thr} fds=${fds} ap=${ap}C batt=${bat}%"
  n=$((n+1))
  sleep "$IV"
done
echo "soak complete: $n samples -> $OUT"
