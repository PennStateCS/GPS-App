# Blockers

## B-1 — Device AR navigation automation: **RESOLVED** (2026-11-30 01:20 EST)

Held as `BLOCKED` for most of the window; resolved near the end after the tablet's owner mentioned
the device was plugged into a monitor. That prompted a re-examination which found the actual cause.
The history below is kept in full, because the wrong diagnosis is the instructive part.

**Impact while blocked:** all tap-driven device benchmarks — the AR enter/leave A/B repeats, the AR
soak and the navigation soak. Roughly half the planned device programme.

### Root cause (confirmed)

The app's task runs in **`mode=freeform` inside a Samsung DeX root task named `Desk`**:

```
Task{845c264 #7 name=Desk type=undefined mode=freeform}
  Task{10bdc44 #198 type=standard A=10368:app.surrealar mode=freeform}
    mBounds=Rect(679, 257 - 2280, 1458)   mMaxBounds=Rect(0, 0 - 2960, 1848)
```

So the app occupied a 1601x1201 window at offset (679, 257) while every tap coordinate had been
calibrated against the full 2960x1848 display. Taps landed in the wrong place, or outside the
window entirely.

### The fix

```
adb shell am task resize <taskId> 0 0 2960 1848
```

`mBounds` becomes `Rect(0, 0 - 2960, 1848)` and the previously calibrated coordinates become valid.
**A fresh task reverts to the small window**, so this must run after every `am start`, force-stop
or reinstall — `overnight.py` now calls `maximize()` inside `cold_start()` and again at the top of
`open_ar()`, and verifies the resulting bounds rather than assuming the resize worked.

Verified end to end: cold start 1204 ms -> maximise -> 92 threads idle -> tap Open AR -> **176
threads, AR active, Geo: TRACKING, 29 satellites, anchors 6/6, models in scene 2/2** -> Back ->
returned to Home.

### Where the earlier diagnosis went wrong

Two claims in the original write-up were incorrect, and both were checkable:

1. *"The task id is not discoverable from `dumpsys` output."* It is: `#198`, in the same line that
   names the package. The parsing was at fault, not the data.
2. *"The frame was found once (`[679,257][2280,1458]`) but the extraction was not reproducible."*
   The frame was **identical hours later**. It was stable the whole time.

The stated mechanism — "the system status bar appears and disappears, shifting the layout ~75 px" —
was also wrong. The layout never shifted; the window was simply smaller than the coordinate space
the taps assumed. The `dumpsys`-says-fullscreen / screenshot-says-windowed contradiction recorded
below was `mMaxBounds` (full display) being read where `mBounds` (the actual window) was meant.

Two hypotheses raised by the owner's note were checked and **ruled out** before the real cause was
found: the monitor registers **no second display** (`Display Devices: size=1`, displays 1 and 2
report `0x0`) — it supplies power only; and the window was **not** in pop-up view (`mPopOver=off`),
so the "Swipe for pop-up view" setting was not involved.

### What happened (original account, retained)

The tablet is in **Samsung DeX mode**. Launching the app with `am start` opens it in a *freeform
window*, not fullscreen, so every absolute tap coordinate is wrong. The state was believed to be
unstable: when the app happens to be maximised the system status bar is absent, which was thought
to shift the whole layout up by ~75 px. Coordinates calibrated in one state silently miss in the
other, and a missed tap on the Home screen followed by `Back` exits the app to the DeX desktop,
where further taps land on unrelated windows.

This was not noticed immediately because the first manual navigation attempts worked — the app was
maximised at the time.

### What was tried

| Attempt | Result |
|---|---|
| Original coordinates (status bar present) | worked initially, then stopped |
| Drawer hamburger at the no-status-bar offset | no effect |
| Left-edge swipe to open the drawer | no effect |
| Quick Actions "Open AR" at no-status-bar offset | **worked once**, on an already-running maximised app |
| Window maximise control in the DeX title bar | no change to task mode |
| DeX taskbar toggle | no change |
| `am start --windowingMode 1` | app failed to start |
| `am task resize <id> 0 0 2960 1848` | task id not discoverable from `dumpsys` output |
| Computing taps as fractions of the window frame | `dumpsys window windows` did not expose a frame for the activity |
| `uiautomator dump` | unusable — "could not get idle state"; the 45 Hz NMEA stream keeps the UI permanently animating |
| `monkey -c LAUNCHER` | still opened windowed; app then died |
| `cmd statusbar click-tile …DesktopModeTile` | no effect |
| Tapping the window's maximise control at a fixed coordinate | worked **once**, not reproducibly — the window moves |
| Window-relative taps from `dumpsys window windows` | the frame was found once (`[679,257][2280,1458]`) but the extraction was not reproducible across dumps |
| Window-relative taps from `dumpsys activity activities` `mBounds` | reported `0,0 → 2960,1848` (fullscreen) while a screenshot simultaneously showed the app windowed — the two sources disagree, so neither can be trusted to place a tap |

### What would unblock it

In rough order of preference:

1. **Exit DeX mode on the tablet** (one physical interaction, or a path to toggle it over adb that
   was not found). Everything else then works: the existing coordinates were verified good in
   fullscreen with the status bar present.
2. A debug-only deep link or intent extra that opens the AR screen directly, e.g.
   `am start -n app.surrealar/.MainActivity -e screen ar`. This would remove the dependency on
   screen coordinates permanently and is worth adding for testability regardless of DeX.
3. Reading the activity's window frame reliably and computing taps as fractions of it — the
   approach is right, but the frame was not obtainable from `dumpsys` on this build.

**A reboot was deliberately not attempted.** It would probably clear DeX, but if the tablet came
back at a secure lock screen the remaining unattended hours would be lost entirely, and there was
no way to confirm in advance whether a PIN is set. Losing all device access for the night is a worse
outcome than losing the tap-driven subset.

### Evidence preserved

- Manifest entries `ar_cycles_5#base1`, `#fixA`, `#fixB` are recorded **FAILED** with the reason
  "AR did not open", not completed. This is the runner's verification guard working as intended:
  before it existed, run `#fix2` was recorded COMPLETED while containing no AR at all (87 threads,
  65 MB graphics — the idle signature). That run is retained but must be disregarded.
- Screenshots of each state are in the scratch directory (`coldstate*.png`, `diag*.png`).

### Consequence for the leak work

While blocked, the single-run A/B (`native −57 %`, `PSS −46 %` for the material-provider fix) could
not be repeated and was reported as provisional throughout. With B-1 resolved, a repeat matrix was
run — see `ar-memory-leak.md` for the confirmed figures. The fix itself was always justified
independently of the benchmark: it corrects a real ownership defect verified against the Filament
1.81.0 source, and the measurement was only ever confirmation.

### What would have unblocked it sooner

Reading `mBounds` for the app's own task, rather than the display's, and acting on it. The
information was in a `dumpsys activity activities` dump taken on the first attempt.
