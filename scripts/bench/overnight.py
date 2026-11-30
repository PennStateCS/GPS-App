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
TAP_AR_QUICK = (2332, 1221)     # Home > Quick Actions > Open AR (verified maximised, 2026-11-30)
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

def tap(xy):
    sh(f"input tap {xy[0]} {xy[1]}")

def back():
    sh("input keyevent 4")

def wake():
    sh("input keyevent KEYCODE_WAKEUP")

# ---------------------------------------------------------------- measurement
NUM = r"([0-9]+)"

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
        label=label, iso=datetime.now().isoformat(timespec="seconds"), pid=pid,
        total_pss_kb=total("TOTAL PSS"), total_rss_kb=total("TOTAL RSS"),
        swap_pss_kb=total("TOTAL SWAP PSS"),
        java_heap_kb=summary("Java Heap"), native_heap_kb=summary("Native Heap"),
        code_kb=summary("Code"), stack_kb=summary("Stack"), graphics_kb=summary("Graphics"),
        egl_kb=detail("EGL mtrack"), gl_kb=detail("GL mtrack"),
        threads=procf("Threads"), vm_rss_kb=procf("VmRSS"),
        views=obj("Views"), view_roots=obj("ViewRootImpl"), activities=obj("Activities"),
        app_contexts=obj("AppContexts"),
    )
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
    """Continuous AR with periodic sampling."""
    cold_start(run_dir, "cold1"); time.sleep(10)
    open_ar(15)
    pid0 = app_pid()
    end = time.time() + minutes * 60
    n = 0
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
        r = snapshot(run_dir, f"soak_t{n}")
        if n % 10 == 0:
            log(f"  t+{n*interval}s PSS={r['total_pss_kb']} native={r['native_heap_kb']} thr={r['threads']}")
        n += 1
        time.sleep(interval)
    leave_ar(20); snapshot(run_dir, "soak_out")
    return {"minutes": minutes, "samples": n}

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

# id -> (fn, kwargs, typical_minutes)
REGISTRY = {
    "ar_cycles_5":      (bm_ar_cycles, dict(cycles=5,  dwell=13), 9),
    "ar_cycles_10":     (bm_ar_cycles, dict(cycles=10, dwell=13), 16),
    "ar_cycles_fast":   (bm_ar_cycles, dict(cycles=10, dwell=5, out_settle=3), 9),
    "ar_soak_30":       (bm_ar_soak,   dict(minutes=30), 33),
    "ar_soak_120":      (bm_ar_soak,   dict(minutes=120), 123),
    "nav_soak_30":      (bm_nav_soak,  dict(minutes=30), 33),
    "nav_soak_120":     (bm_nav_soak,  dict(minutes=120), 123),
    "idle_10":          (bm_idle,      dict(minutes=10), 12),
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
