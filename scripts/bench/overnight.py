#!/usr/bin/env python3
"""Resumable overnight benchmark runner for SurReal AR.

Runs device benchmarks independently of any conversational session: every task
writes its status to a manifest as soon as it finishes, so an interrupted run
resumes without repeating completed work and never reports an unfinished task
as passed.

  python overnight.py --list
  python overnight.py --run ar_cycles_A1 ar_cycles_B1
  python overnight.py --plan plan.txt          # one task id per line
  python overnight.py --deadline 08:00         # hard stop (local time)

Design rules this enforces, from the benchmark brief:
  * A task that does not finish is recorded TIME_LIMIT_REACHED or FAILED, never COMPLETED.
  * The global deadline is checked before starting any task; a task whose typical
    duration would overrun is SKIPPED with a reason rather than started.
  * Device disconnection and app death are detected and recorded, not retried forever.
  * Raw output goes outside the repository; only summaries belong in git.
"""
from __future__ import annotations
import argparse, csv, json, os, re, subprocess, sys, time
from datetime import datetime, timedelta

PKG = "app.surrealar"
ACTIVITY = ".MainActivity"
ROOT = os.path.dirname(os.path.abspath(__file__))
OUT = os.environ.get("BENCH_OUT") or os.path.join(ROOT, "_out")
MANIFEST = os.path.join(OUT, "manifest.json")

# Drawer tap targets (landscape 2960x1848). Confirmed by observed effect.
#
# The device runs Samsung DeX: the app's task sits in a root task named "Desk" with
# mWindowingMode=freeform, so by default it occupies a ~1601x1201 window at (679,257) and every
# absolute coordinate is wrong. maximize() resizes the task to the full display before any tap,
# which makes the coordinates below valid. A fresh task (after force-stop/am start, or a
# reinstall) reverts to the small window, so maximize() must run after EVERY app start.
#
# Quick Actions on Home is used in preference to the drawer: one tap, and it does not depend on
# drawer animation timing.
DISPLAY_W, DISPLAY_H = 2960, 1848
# Home > Quick Actions > Open AR. The right column (Field Status + Coordinate Settings) grew taller
# on recent builds, pushing Quick Actions down, so the tap moved. Recalibrated 2026-12-01 for the
# 1185dda6 build; the two older coordinates are kept as fallback candidates in open_ar().
TAP_AR_QUICK = (2572, 1678)     # Home > Quick Actions > Open AR (verified maximised, 2026-12-01)
TAP_AR_QUICK_PREV = (2332, 1221)    # prior build layout, kept as a fallback candidate
TAP_AR_QUICK_LEGACY = (2331, 1069)  # pre-maximise calibration, kept as a fallback candidate
TAP_MAP_QUICK = (2115, 1069)    # Home > Quick Actions > Open Map (unused; recorded for future use)
TAP_MENU = (62, 49)             # hamburger
TAP_AR = (203, 538)             # drawer > Augmented Reality
TAP_MAP = (121, 453)
TAP_COORDS = (164, 363)
TAP_MODELS = (138, 629)

# ---------------------------------------------------------------- adb plumbing
class DeviceGone(RuntimeError): pass
class AppGone(RuntimeError): pass
class ArDidNotOpen(RuntimeError): pass
class ArLost(RuntimeError):
    """AR was open and stopped being open part-way through a soak."""
    def __init__(self, msg, ar_minutes):
        super().__init__(msg); self.ar_minutes = ar_minutes

def adb(*args, timeout=60, check=False):
    p = subprocess.run(["adb", *args], capture_output=True, text=True, timeout=timeout)
    if check and p.returncode != 0:
        raise DeviceGone(f"adb {' '.join(args)} -> {p.returncode}: {p.stderr.strip()[:200]}")
    return p.stdout

def sh(cmd, timeout=60):
    return adb("shell", cmd, timeout=timeout)

def device_ok() -> bool:
    try:
        return "device" in [l.split("\t")[-1].strip()
                            for l in adb("devices", timeout=20).splitlines()[1:] if l.strip()]
    except Exception:
        return False

def app_pid():
    return (sh(f"pidof {PKG}").strip().split() or [""])[0]

def top_package():
    """Package of the currently focused/resumed activity, or '' if it can't be read.

    Used to tell a genuine soak apart from a run that drifted elsewhere — a missed Back that walked
    the app to the Samsung launcher (the nav_soak failure), a system dialog, or another app stealing
    focus. Several dumpsys fields are tried because their presence varies by Android build.
    """
    out = sh("dumpsys activity activities", timeout=30)
    for pat in (r"mResumedActivity:.*?\s+([A-Za-z0-9_.]+)/",
                r"topResumedActivity=.*?\s+([A-Za-z0-9_.]+)/",
                r"mFocusedApp=.*?\s+([A-Za-z0-9_.]+)/"):
        m = re.search(pat, out)
        if m:
            return m.group(1)
    return ""

def foreground_ok():
    """True when our app owns the foreground. Unknown (empty read) is treated as OK, not a failure."""
    tp = top_package()
    return tp in ("", PKG)

def thermal_status():
    """Android thermal throttling level (0 NONE … 6 SHUTDOWN), or '' if unavailable.

    >= 2 (MODERATE) means the SoC is throttling and memory/CPU figures can shift for reasons
    unrelated to the app — recorded per sample and flagged, never a reason to fail a task.
    """
    out = sh("dumpsys thermalservice", timeout=30)
    m = re.search(r"Thermal Status:\s*([0-9]+)", out)
    if m:
        return int(m.group(1))
    m = re.search(r"mStatus=([0-9]+)", out)
    return int(m.group(1)) if m else ""

def batt_temp_c():
    """Battery temperature in °C (tenths from dumpsys), or '' if unavailable."""
    out = sh("dumpsys battery", timeout=30)
    m = re.search(r"temperature:\s*([0-9]+)", out)
    return round(int(m.group(1)) / 10.0, 1) if m else ""

def tap(xy):
    sh(f"input tap {xy[0]} {xy[1]}")

def back():
    sh("input keyevent 4")

def wake():
    sh("input keyevent KEYCODE_WAKEUP")

# ---------------------------------------------------------------- measurement
NUM = r"([0-9]+)"

# In-app resource-lifecycle counters (OpenInARFragment logs one AR_RESSTATS line a minute). Pulling
# the latest into each memory row lets tonight's analysis plot native growth against the exact source
# — occluder/depth-buffer churn, asset create vs destroy, IBL rebuilds — rather than guessing.
RESSTAT_FIELDS = {
    "rs_assets_created": "assetsCreated", "rs_assets_destroyed": "assetsDestroyed",
    "rs_active_assets": "activeAssets", "rs_pending_loads": "pendingLoads",
    "rs_ibl": "ibl", "rs_occ_uploads": "occUploads", "rs_occ_bytes": "occBytes",
    "rs_depth_meshes": "depthMeshes", "rs_depth_bytes": "depthBytes", "rs_frames": "frames",
}

def ar_resstats():
    """Latest in-app AR_RESSTATS counters as {col: value}; blanks when none has been logged yet."""
    blank = {c: "" for c in RESSTAT_FIELDS}
    try:
        out = adb("logcat", "-d", "-e", "AR_RESSTATS", timeout=30)
    except Exception:
        return blank
    lines = [l for l in out.splitlines() if "AR_RESSTATS" in l]
    if not lines:
        return blank
    last = lines[-1]
    row = dict(blank)
    for col, key in RESSTAT_FIELDS.items():
        m = re.search(rf"\b{re.escape(key)}=([0-9]+)", last)
        if m:
            row[col] = int(m.group(1))
    return row

def snapshot(run_dir, label):
    """One labelled measurement row. Raises AppGone if the process is not alive."""
    pid = app_pid()
    if not pid:
        raise AppGone(f"{PKG} not running at label={label}")
    mem = sh(f"dumpsys meminfo {PKG}", timeout=90)
    status = sh(f"cat /proc/{pid}/status", timeout=30)
    def summary(name):
        m = re.search(rf"^\s*{re.escape(name)}:\s*{NUM}", mem, re.M)
        return int(m.group(1)) if m else ""
    def total(name):
        m = re.search(rf"{re.escape(name)}:\s*{NUM}", mem)
        return int(m.group(1)) if m else ""
    def detail(pat):
        # First numeric column after the label is Pss Total.
        m = re.search(rf"^\s*{pat}\s+([0-9]+)", mem, re.M)
        return int(m.group(1)) if m else ""
    def obj(name):
        m = re.search(rf"{re.escape(name)}:\s*{NUM}", mem)
        return int(m.group(1)) if m else ""
    def procf(name):
        m = re.search(rf"^{name}:\s*{NUM}", status, re.M)
        return int(m.group(1)) if m else ""
    row = dict(
        label=label, iso=datetime.now().isoformat(timespec="seconds"),
        mono_s=round(time.monotonic(), 1), pid=pid,
        total_pss_kb=total("TOTAL PSS"), total_rss_kb=total("TOTAL RSS"),
        swap_pss_kb=total("TOTAL SWAP PSS"),
        java_heap_kb=summary("Java Heap"), native_heap_kb=summary("Native Heap"),
        code_kb=summary("Code"), stack_kb=summary("Stack"), graphics_kb=summary("Graphics"),
        egl_kb=detail("EGL mtrack"), gl_kb=detail("GL mtrack"),
        threads=procf("Threads"), vm_rss_kb=procf("VmRSS"),
        views=obj("Views"), view_roots=obj("ViewRootImpl"), activities=obj("Activities"),
        app_contexts=obj("AppContexts"),
        thermal=thermal_status(), batt_c=batt_temp_c(), top_pkg=top_package(),
    )
    row.update(ar_resstats())
    csv_path = os.path.join(run_dir, "metrics.csv")
    new = not os.path.exists(csv_path)
    with open(csv_path, "a", newline="", encoding="utf-8") as fh:
        w = csv.DictWriter(fh, fieldnames=list(row))
        if new: w.writeheader()
        w.writerow(row)
    return row

def cold_start(run_dir, label):
    sh(f"am force-stop {PKG}"); time.sleep(2); wake()
    out = sh(f"am start -W -n {PKG}/{ACTIVITY}", timeout=90)
    m = re.search(r"TotalTime:\s*([0-9]+)", out)
    ms = int(m.group(1)) if m else ""
    maximize()   # a fresh task is freeform-windowed; taps are meaningless until this runs
    with open(os.path.join(run_dir, "startup.csv"), "a", encoding="utf-8") as fh:
        fh.write(f"{label},{ms}\n")
    return ms

def app_task_id():
    """The app's task id inside the DeX 'Desk' root task, or None."""
    out = sh("dumpsys activity activities")
    m = re.search(r"Task\{\w+ #(\d+) type=standard A=\d+:" + re.escape(PKG), out)
    return m.group(1) if m else None

def maximize(settle=2.5):
    """Resize the app's freeform task to fill the display so absolute taps are valid.

    Returns True if the task now covers the display. Safe to call when already maximised.
    """
    tid = app_task_id()
    if not tid:
        return False
    sh(f"am task resize {tid} 0 0 {DISPLAY_W} {DISPLAY_H}")
    time.sleep(settle)
    out = sh("dumpsys activity activities")
    m = re.search(re.escape(PKG) + r"[\s\S]{0,400}?mBounds=Rect\((\d+), (\d+) - (\d+), (\d+)\)", out)
    if not m:
        return False
    l, t, r, b = (int(g) for g in m.groups())
    return (l, t, r, b) == (0, 0, DISPLAY_W, DISPLAY_H)

AR_MIN_THREADS = 150   # AR open is ~180-210 threads; idle app is ~86

def thread_count():
    pid = app_pid()
    if not pid: raise AppGone("process gone")
    return int(sh(f"ls /proc/{pid}/task | wc -l").strip() or 0)

def open_ar(settle=14, verify=True):
    """Open AR from Home and CONFIRM it opened.

    The system status bar appears and disappears on this device (DeX leaves the app fullscreen
    without one), which shifts the whole layout by ~75 px. Rather than trust one coordinate, try
    each known candidate and verify by thread count after each. Raises ArDidNotOpen if none work,
    so a missed tap fails the task instead of producing a run with no AR in it.
    """
    maximize()   # taps are only valid against a maximised window
    candidates = [
        ("quick_maximised", TAP_AR_QUICK),
        ("quick_prev",     TAP_AR_QUICK_PREV),
        ("quick_legacy",   TAP_AR_QUICK_LEGACY),
        ("quick_status",  (TAP_AR_QUICK_LEGACY[0], TAP_AR_QUICK_LEGACY[1] + 68)),
        ("drawer_nostatus", None),
        ("drawer_status", None),
    ]
    for name, xy in candidates:
        if xy is not None:
            tap(xy)
        elif name == "drawer_nostatus":
            tap(TAP_MENU); time.sleep(2); tap(TAP_AR)
        else:
            tap((TAP_MENU[0], TAP_MENU[1] + 68)); time.sleep(2)
            tap((TAP_AR[0], TAP_AR[1] + 68))
        time.sleep(settle)
        if not verify:
            return True
        if thread_count() >= AR_MIN_THREADS:
            return True
        back(); time.sleep(3)          # undo any wrong screen before the next attempt
    raise ArDidNotOpen(f"threads={thread_count()} after trying "
                       f"{[c[0] for c in candidates]}; layout may have changed")


def leave_ar(settle=10):
    back(); time.sleep(settle)

# ---------------------------------------------------------------- benchmarks
def bm_ar_cycles(run_dir, cycles=5, dwell=13, out_settle=10, cold=3, log=print):
    """AR enter/leave cycles — the core leak measurement."""
    for i in range(1, cold + 1):
        log(f"  cold start {i}: {cold_start(run_dir, f'cold{i}')} ms"); time.sleep(8)
    snapshot(run_dir, "pre_ar")
    open_ar(dwell + 2); snapshot(run_dir, "ar_in0")
    for i in range(1, cycles + 1):
        leave_ar(out_settle); r = snapshot(run_dir, f"ar_out{i}")
        log(f"  cycle {i}: PSS={r['total_pss_kb']} native={r['native_heap_kb']} thr={r['threads']}")
        open_ar(dwell); snapshot(run_dir, f"ar_in{i}")
    leave_ar(15); snapshot(run_dir, "ar_final_out")
    return {"cycles": cycles, "dwell_s": dwell}

def bm_ar_soak(run_dir, minutes=30, interval=30, log=print):
    """Continuous AR with periodic sampling.

    Returns, alongside the sample count, a `quality` block so the manifest records WHY a soak is or
    is not clean: any thermal throttling seen, the worst battery temperature, and sample-cadence gaps
    (a snapshot that took far longer than `interval` means dumpsys stalled and the series has a hole).
    A soak that stops being an AR soak (process restart, threads collapse, foreground lost) raises
    ArLost with the usable minutes rather than silently writing non-AR rows.
    """
    cold_start(run_dir, "cold1"); time.sleep(10)
    open_ar(15)
    pid0 = app_pid()
    end = time.time() + minutes * 60
    n = 0
    throttled_samples = 0
    max_thermal = 0
    max_batt_c = 0.0
    max_gap_s = 0.0
    last_sample_mono = time.monotonic()
    while time.time() < end:
        # Guard, added after the first 120-min attempt was invalidated: at t+35 min
        # something outside this harness replaced the package, which killed the process
        # (killDueToPackageUpdate), and the system restarted MainActivity on Home.
        # Sampling carried on against a new pid that was never in AR, so 85 of 120
        # minutes were silently not an AR soak. The cause was never established -- do
        # not read one into this comment; see docs/validation/overnight-benchmark/
        # ar-soak.md, which withdraws an earlier claim that Play Protect did it.
        # A soak that stops being an AR soak must stop, not keep writing rows.
        pid = app_pid()
        if pid != pid0:
            raise ArLost(f"pid changed {pid0} -> {pid} at t+{n*interval}s "
                         f"(process restarted; check logcat for killDueToPackageUpdate)",
                         round(n * interval / 60.0, 1))
        thr = thread_count()
        if thr < AR_MIN_THREADS:
            raise ArLost(f"threads fell to {thr} (< {AR_MIN_THREADS}) at t+{n*interval}s "
                         f"- AR is no longer open", round(n * interval / 60.0, 1))
        # Foreground check: a missed Back/home or a system dialog can leave the process alive and
        # thread-heavy but no longer rendering AR. Only act on a confident read (non-empty, not us).
        tp = top_package()
        if tp and tp != PKG:
            raise ArLost(f"foreground is '{tp}', not {PKG}, at t+{n*interval}s "
                         f"(AR left the foreground — dialog, Back-to-launcher, or app switch)",
                         round(n * interval / 60.0, 1))
        r = snapshot(run_dir, f"soak_t{n}")
        # Sample-cadence gap: a snapshot that took much longer than the interval means dumpsys stalled
        # (the usual cause of a missing sample). Record the worst gap so the series' holes are visible.
        now_mono = time.monotonic()
        gap = now_mono - last_sample_mono
        last_sample_mono = now_mono
        if n > 0 and gap > max_gap_s:
            max_gap_s = gap
        if n > 0 and gap > interval * 2:
            log(f"  ! sample gap {gap:.0f}s at t+{n*interval}s (expected ~{interval}s) — dumpsys stalled?")
        th = r.get("thermal")
        if isinstance(th, int):
            max_thermal = max(max_thermal, th)
            if th >= 2:
                throttled_samples += 1
                if throttled_samples in (1, 5, 20):
                    log(f"  ! thermal throttling status={th} at t+{n*interval}s (figures affected)")
        bc = r.get("batt_c")
        if isinstance(bc, (int, float)):
            max_batt_c = max(max_batt_c, float(bc))
        if n % 10 == 0:
            log(f"  t+{n*interval}s PSS={r['total_pss_kb']} native={r['native_heap_kb']} "
                f"thr={r['threads']} thermal={r.get('thermal')}")
        n += 1
        time.sleep(interval)
    leave_ar(20); snapshot(run_dir, "soak_out")
    quality = {
        "throttled_samples": throttled_samples,
        "max_thermal_status": max_thermal,
        "max_batt_c": round(max_batt_c, 1),
        "max_sample_gap_s": round(max_gap_s, 1),
        "clean": throttled_samples == 0 and max_gap_s <= interval * 2,
    }
    return {"minutes": minutes, "samples": n, "quality": quality}

def bm_nav_soak(run_dir, minutes=30, log=print):
    """Repeated navigation across screens — the pattern that accumulates."""
    cold_start(run_dir, "cold1"); time.sleep(10)
    screens = [("map", TAP_MAP, 8), ("coords", TAP_COORDS, 6), ("models", TAP_MODELS, 6)]
    end = time.time() + minutes * 60
    cyc = 0
    while time.time() < end:
        cyc += 1
        for name, target, dwell in screens:
            if time.time() > end: break
            tap(TAP_MENU); time.sleep(2); tap(target); time.sleep(dwell)
            back(); time.sleep(5)
        if time.time() <= end:          # AR leg, via Quick Actions, verified
            try:
                open_ar(14); leave_ar(8)
            except ArDidNotOpen as e:
                print(f"  cycle {cyc}: AR leg skipped ({e})")
        r = snapshot(run_dir, f"nav_cycle{cyc}")
        if cyc % 5 == 0:
            log(f"  cycle {cyc}: PSS={r['total_pss_kb']} thr={r['threads']}")
    return {"minutes": minutes, "cycles": cyc}

def bm_idle(run_dir, minutes=10, interval=30, log=print):
    cold_start(run_dir, "cold1"); time.sleep(10)
    end = time.time() + minutes * 60; n = 0
    while time.time() < end:
        snapshot(run_dir, f"idle_t{n}"); n += 1; time.sleep(interval)
    return {"minutes": minutes, "samples": n}

def bm_ar_recovery(run_dir, ar_minutes=60, recover_minutes=15, interval=30, log=print):
    """Post-AR memory recovery: baseline → soak in AR → LEAVE AR → sample idle on Home.

    Answers whether the native heap that AR accrued is released when AR closes — the test that tells
    a bounded, reclaimed-on-teardown pattern apart from a true leak that survives the screen. The
    `pre_ar`/`ar_*`/`post_ar_*` labels let analysis compare the idle-after floor with the idle-before
    baseline for the same process.
    """
    cold_start(run_dir, "cold1"); time.sleep(10)
    snapshot(run_dir, "pre_ar")
    open_ar(15)
    pid0 = app_pid()
    end = time.time() + ar_minutes * 60
    n = 0
    while time.time() < end:
        if app_pid() != pid0:
            raise ArLost(f"pid changed during AR leg at t+{n*interval}s", round(n * interval / 60.0, 1))
        if thread_count() < AR_MIN_THREADS:
            raise ArLost(f"threads fell below {AR_MIN_THREADS} during AR leg at t+{n*interval}s",
                         round(n * interval / 60.0, 1))
        r = snapshot(run_dir, f"ar_t{n}")
        if n % 10 == 0:
            log(f"  AR t+{n*interval}s native={r['native_heap_kb']} thr={r['threads']}")
        n += 1
        time.sleep(interval)
    leave_ar(20)
    # Recovery leg: sample on Home. Native should fall back toward the pre_ar baseline within a GC or
    # two if the AR growth was reclaimable. A floor that stays well above baseline is the real signal.
    rend = time.time() + recover_minutes * 60
    m = 0
    while time.time() < rend:
        r = snapshot(run_dir, f"post_ar_t{m}")
        if m % 5 == 0:
            log(f"  recover t+{m*interval}s native={r['native_heap_kb']} thr={r['threads']}")
        m += 1
        time.sleep(interval)
    return {"ar_minutes": ar_minutes, "recover_minutes": recover_minutes,
            "ar_samples": n, "recover_samples": m}

# id -> (fn, kwargs, typical_minutes)
#
# The ten memory scenarios in docs/ar-memory-stabilization-report.md map onto these ids. Several
# scenarios (empty vs one-model vs many-models AR) differ only in the APP STATE the device is left in
# before the run, not in harness logic — bm_ar_soak measures them identically. The plan file
# scripts/bench/plan-ar-memory-stabilization.txt records which precondition turns a soak into which
# scenario, and which scenarios need a human to set up (models placed/visible) or drive (interactive).
REGISTRY = {
    "ar_cycles_5":      (bm_ar_cycles, dict(cycles=5,  dwell=13), 9),
    "ar_cycles_10":     (bm_ar_cycles, dict(cycles=10, dwell=13), 16),
    "ar_cycles_20":     (bm_ar_cycles, dict(cycles=20, dwell=13), 30),   # scenario 7: repeated enter/exit
    "ar_cycles_fast":   (bm_ar_cycles, dict(cycles=10, dwell=5, out_settle=3), 9),
    "ar_soak_30":       (bm_ar_soak,   dict(minutes=30), 33),
    "ar_soak_60":       (bm_ar_soak,   dict(minutes=60), 63),            # scenarios 2-5, 9: state-dependent
    "ar_soak_120":      (bm_ar_soak,   dict(minutes=120), 123),
    "ar_soak_240":      (bm_ar_soak,   dict(minutes=240), 243),          # scenario 8: extended static soak
    "ar_recovery_60":   (bm_ar_recovery, dict(ar_minutes=60, recover_minutes=15), 80),  # scenario 10
    "ar_recovery_30":   (bm_ar_recovery, dict(ar_minutes=30, recover_minutes=15), 50),
    "nav_soak_30":      (bm_nav_soak,  dict(minutes=30), 33),
    "nav_soak_120":     (bm_nav_soak,  dict(minutes=120), 123),
    "idle_10":          (bm_idle,      dict(minutes=10), 12),
    "idle_20":          (bm_idle,      dict(minutes=20), 22),            # scenario 1: non-AR baseline
}

# ---------------------------------------------------------------- manifest
def load_manifest():
    if os.path.exists(MANIFEST):
        with open(MANIFEST, encoding="utf-8") as fh:
            return json.load(fh)
    return {"created": datetime.now().isoformat(timespec="seconds"), "tasks": {}}

def save_manifest(m):
    os.makedirs(OUT, exist_ok=True)
    tmp = MANIFEST + ".tmp"
    with open(tmp, "w", encoding="utf-8") as fh:
        json.dump(m, fh, indent=2)
    os.replace(tmp, MANIFEST)

def build_meta():
    def git(*a):
        try: return subprocess.run(["git", *a], capture_output=True, text=True,
                                   cwd=os.path.join(ROOT, "..", "..")).stdout.strip()
        except Exception: return ""
    return {"commit": git("rev-parse", "--short", "HEAD"),
            "branch": git("rev-parse", "--abbrev-ref", "HEAD")}

# ---------------------------------------------------------------- driver
def run_task(task_id, deadline, manifest, repeat_tag=""):
    if task_id not in REGISTRY:
        print(f"!! unknown task {task_id}"); return
    fn, kwargs, typical = REGISTRY[task_id]
    key = task_id + (f"#{repeat_tag}" if repeat_tag else "")
    rec = manifest["tasks"].get(key, {})
    if rec.get("status") in ("COMPLETED", "COMPLETED_WITH_FINDINGS"):
        print(f"== {key}: already {rec['status']}, skipping"); return

    left = (deadline - datetime.now()).total_seconds() / 60
    if left < typical + 3:
        rec = {"status": "SKIPPED", "reason": f"needs ~{typical} min, {left:.0f} min left",
               "typical_minutes": typical}
        manifest["tasks"][key] = rec; save_manifest(manifest)
        print(f"== {key}: SKIPPED ({rec['reason']})"); return

    run_dir = os.path.join(OUT, key.replace("#", "_"))
    os.makedirs(run_dir, exist_ok=True)
    rec = {"status": "RUNNING", "started": datetime.now().isoformat(timespec="seconds"),
           "params": kwargs, "build": build_meta(), "out": run_dir, "typical_minutes": typical}
    manifest["tasks"][key] = rec; save_manifest(manifest)
    print(f"== {key}: start ({typical} min typical, {left:.0f} min to deadline)")

    t0 = time.time()
    try:
        if not device_ok(): raise DeviceGone("no device before start")
        extra = fn(run_dir, log=print, **kwargs) or {}
        rec.update(status="COMPLETED", result=extra)
    except ArDidNotOpen as e:
        rec.update(status="FAILED", reason=f"AR did not open: {e}")
    except ArLost as e:
        rec.update(status="PARTIALLY_COMPLETED",
                   reason=f"AR lost mid-soak: {e}",
                   result={"usable_ar_minutes": e.ar_minutes})
    except AppGone as e:
        rec.update(status="FAILED", reason=f"app died: {e}")
    except DeviceGone as e:
        rec.update(status="FAILED", reason=f"device lost: {e}")
    except subprocess.TimeoutExpired as e:
        rec.update(status="TIME_LIMIT_REACHED", reason=f"adb timeout: {e}")
    except KeyboardInterrupt:
        rec.update(status="PARTIALLY_COMPLETED", reason="interrupted")
        manifest["tasks"][key] = rec; save_manifest(manifest); raise
    except Exception as e:
        rec.update(status="FAILED", reason=f"{type(e).__name__}: {e}")
    rec["ended"] = datetime.now().isoformat(timespec="seconds")
    rec["duration_min"] = round((time.time() - t0) / 60, 1)
    manifest["tasks"][key] = rec; save_manifest(manifest)
    print(f"== {key}: {rec['status']} in {rec['duration_min']} min")

def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--run", nargs="*", default=[])
    ap.add_argument("--plan")
    ap.add_argument("--deadline", default="08:00")
    ap.add_argument("--repeat", default="")
    ap.add_argument("--list", action="store_true")
    a = ap.parse_args()
    if a.list:
        for k, (_, kw, t) in REGISTRY.items():
            print(f"  {k:<18} ~{t:>3} min  {kw}")
        return
    hh, mm = (int(x) for x in a.deadline.split(":"))
    now = datetime.now()
    dl = now.replace(hour=hh, minute=mm, second=0, microsecond=0)
    if dl <= now: dl += timedelta(days=1)
    tasks = list(a.run)
    if a.plan:
        with open(a.plan, encoding="utf-8") as fh:
            tasks += [l.strip() for l in fh if l.strip() and not l.startswith("#")]
    os.makedirs(OUT, exist_ok=True)
    m = load_manifest()
    m["deadline"] = dl.isoformat(timespec="seconds")
    save_manifest(m)
    print(f"runner: {len(tasks)} task(s), deadline {dl:%Y-%m-%d %H:%M}, out {OUT}")
    for t in tasks:
        if datetime.now() >= dl:
            print("!! deadline reached, stopping"); break
        run_task(t, dl, m, a.repeat)
    print("runner: done")

if __name__ == "__main__":
    main()
