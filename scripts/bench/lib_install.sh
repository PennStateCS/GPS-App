# shellcheck shell=bash
# Robust APK installation for the benchmark harnesses.
#
# `adb install` performs a *streamed* install over the adb connection
# (exec:cmd package install). On this Windows host that path intermittently wedges
# indefinitely: observed hanging for over 25 minutes with the device idle, 201 GB free on
# /data, no dex2oat process, and no /data/app/vmdl*.tmp staging directory ever created,
# while plain `adb shell` stayed instantly responsive throughout. Pushing the APK and
# installing it on-device instead completes in about 3 seconds.
#
# This cost the overnight AR A/B matrix its third repetition, so the harnesses no longer
# use `adb install`.
#
# `-r` reinstalls while preserving application data, which the benchmark brief requires.
install_apk() {                 # install_apk <local-apk>; echoes pm output, non-zero on failure
  local apk="$1" remote="/data/local/tmp/bench_install.apk" win out
  win="$(cygpath -w "$apk" 2>/dev/null || echo "$apk")"
  # MSYS2_ARG_CONV_EXCL stops MSYS rewriting the remote path into a Windows one.
  if ! MSYS2_ARG_CONV_EXCL='*' adb push "$win" "$remote" >/dev/null 2>&1; then
    echo "push failed"; return 1
  fi
  # The command string must not begin with '/', or MSYS rewrites it as a host path.
  out="$(adb shell "pm install -r -t $remote" 2>&1 | tr -d '\r')"
  echo "$out"
  case "$out" in *Success*) return 0 ;; *) return 1 ;; esac
}

# Reclaim device memory between cells. Repeated AR runs left the app resident at ~537 MB
# and the tablet with under 1 GB free of 11.4 GB (1.5 GB swapped), which is what pushed the
# overnight matrix into IO thrash: load average reached 26 on 8 cores at 711 % idle.
# force-stop and kill-all are non-destructive -- neither clears application data.
reclaim_memory() {              # reclaim_memory [package]
  local pkg="${1:-app.surrealar}"
  adb shell "am force-stop $pkg" >/dev/null 2>&1
  adb shell am kill-all >/dev/null 2>&1
  sleep 5
}
