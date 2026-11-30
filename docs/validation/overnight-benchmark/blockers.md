# Blockers

## B-1 — Device AR navigation automation: **BLOCKED**

**Impact:** all tap-driven device benchmarks — the AR enter/leave A/B repeats, the AR soak and the
navigation soak. Roughly half the planned device programme.

**Not affected:** anything driven by `am start` alone — cold-start timing, idle memory, heap
configuration, process metrics. Those continued.

### What happened

The tablet is in **Samsung DeX mode**. Launching the app with `am start` opens it in a *freeform
window*, not fullscreen, so every absolute tap coordinate is wrong. Worse, the state is not stable:
when the app happens to be maximised the system status bar is absent, which shifts the whole layout
up by ~75 px relative to a stock fullscreen app. Coordinates calibrated in one state silently miss
in the other, and a missed tap on the Home screen followed by `Back` exits the app to the DeX
desktop, where further taps land on unrelated windows.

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
| `am start --windowingMode 1` | the app failed to start at all |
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

### Honest consequence for the leak work

The single-run provisional A/B stands (`native −57 %`, `PSS −46 %` for the material-provider fix)
but **was not repeated**, so it remains provisional. It should not be quoted as a confirmed figure.
The fix itself is justified independently of the benchmark: it corrects a real ownership defect
verified against the Filament 1.81.0 source, and the measurement was only ever confirmation.
