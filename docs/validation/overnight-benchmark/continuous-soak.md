# Continuous non-AR soak with the receiver live

Status: **segment 1 COMPLETED** (15 min); **segment 2 COMPLETED_WITH_FINDINGS** (50.6 min,
00:26–01:17, of which 42.8 min are usable). Quantified below. A **third, accidental non-AR
window of 84.5 min** arrived later from the failed AR soak and is reported in `ar-soak.md` §4;
it corroborates segment 2 and is summarised in §"Corroboration" below.

The AR soak and navigation soak were blocked (B-1). This one needs no screen taps, so it ran: the
app foregrounded on Home with the Emlid RS2+ streaming ~45 NMEA sentences/s, sampled every 60 s.
It answers research question 12 — *are there leaks outside the AR screen?* — over hours rather than
minutes.

Harness: `scripts/bench/gnss_soak.sh`, plus a parallel file-descriptor sampler
(`fd_soak.csv`), because `/proc/<pid>/fd` needs `run-as` and the main script records 0 there.

## Segment 1 — 15 minutes

| minute | PSS MB | native MB | java MB | graphics MB | threads |
|---:|---:|---:|---:|---:|---:|
| 0 | 268 | 79 | 50 | 66 | 89 |
| 1 | 295 | 92 | 63 | 65 | 88 |
| 3 | 298 | 93 | 64 | 65 | 88 |
| 5 | 285 | 89 | 57 | 63 | 88 |
| 8 | 294 | 92 | 60 | 66 | 88 |
| 10 | 296 | 93 | 60 | 66 | 88 |
| 12 | 268 | 81 | 47 | 65 | 87 |
| 14 | 286 | 90 | 58 | 63 | 86 |

**Flat after a one-minute warm-up.** The 268 → 295 MB step in the first minute is startup settling;
from minute 1 to minute 14 PSS oscillates between 268 and 298 MB with no trend, native between 81
and 93 MB, and graphics is constant at 63–66 MB. Thread count *fell* slightly, 89 → 86.

The ~30 MB oscillation is the same idle variance seen throughout this work (see
`environment.md`) — it is GC rhythm, not growth, which is exactly why no conclusion anywhere in
this directory rests on a single sample.

**Reading:** with a live 45 Hz RTK stream and the map on screen, the application does not
accumulate memory, threads or graphics allocations outside the AR screen. The NMEA pipeline's
headroom (`gnss-performance.md`: ~610,000 sentences/s against 45/s) is consistent with that — it is
nowhere near working hard.

## Conditions

- Tablet **charging** throughout (USB powered); battery rose 71 % → 73 % during the segment.
- Thermal status 0, AP 36.5 °C — no throttling.
- Receiver held RTK Fix, 24–27 satellites.
- **The app ran in a Samsung DeX window, not fullscreen** (blocker B-1). Graphics figures therefore
  reflect a windowed surface and are not comparable with the fullscreen AR measurements elsewhere.
  The growth question — the point of this soak — is unaffected.

## Segment 2 — 50.6 minutes, quantified

Restarted at 00:26 after segment 1 was interrupted for another attempt at the AR blocker. It ran
until 01:17, when the device was needed for the AR A/B matrix (B-1 had just been resolved).
**It did not run the planned 3.4 hours** — a non-AR soak and an AR benchmark cannot share one
tablet, and the matrix was the higher-priority task.

### The dataset had to be cleaned before it could be read

99 samples were written. The last 15 are **contaminated by my own AR testing** — the B-1
verification taps began around 01:10, and the worst sample reads **708 MB PSS and 180 threads**
against a baseline of ~270 MB and ~96 threads. A naive regression over all 99 samples gives
**+289.7 MB/hour**, which is an artefact of my own interference, not a leak. Quoting that number
would have been the single worst error available in this directory.

A hard cut at `2026-11-30T06:10:00Z` (01:10 EST), *before any interaction*, leaves 84 samples
spanning 42.8 min. Excluding a 3-minute warm-up leaves **n = 78 over 39.6 min**. Two samplers wrote
the same file at offset times; samples are keyed on `uptime_s` and all 84 keys are distinct, so the
series is denser rather than duplicated.

### Result — linear regression with 95 % CI on the slope

| metric | slope / hour | 95 % CI | observed range | significant? |
|---|---:|---:|---|---|
| total PSS | +1.33 MB | ±4.05 | 264–279 MB | **no** |
| native heap | +2.61 MB | ±2.33 | 79–88 MB | yes |
| java heap | −1.11 MB | ±1.57 | 44–51 MB | **no** |
| graphics | −1.33 MB | ±1.07 | 63–66 MB | yes, but **negative** |
| threads | +1.89 | ±0.37 | 95–97 | yes |

**Reading: no meaningful growth outside the AR screen.** PSS and java heap show no trend at all. The
three "significant" slopes are significant only because the scatter is so small, and all three are
trivial in magnitude: native moves ~1.9 MB and threads ~1.4 across the entire window, and graphics
trends *downward*, which is the opposite of a leak. Extrapolating a +2.6 MB/h native slope from a
40-minute window out to a working day would be unsound, and nothing here supports doing so.

Set against the AR screen, which retains ~28 MB of native heap per five visits
(`ar-memory-leak.md`), the non-AR application is quiet.

### Honesty note

This is 40 usable minutes, not the 3.4 hours the brief asked for, and the shortfall is mine to own:
I ran AR tests on the same device while the soak was still collecting. Segment 1's data is kept
separately in `gnss_soak_part1.csv`; the two are not concatenated because the process was restarted
between them. **Research question 12 is answered for ~40 minutes and remains open for multi-hour
runs** — recorded in `manual-validation-required.md`.

Reproduce with `scripts/bench/soakstat.py <gnss_soak.csv>`.

## Corroboration — an independent 84.5-minute window

The AR soak (`ar-soak.md`) ended at 04:03 when something outside the harness replaced the package,
and the harness went on sampling the restarted process, which sat on Home until 05:28. That accident produced **84.5 min of non-AR data
from a different process, on a different screen, with the device untouched throughout** — free of
the interference that cost segment 2 most of its samples.

One caveat on this window: **which build it ran is unknown.** The package was replaced at 04:03
immediately before it, and the device was later found reverted to `main`, so this window is either
`main` or the fix branch and the logs cannot say which (`ar-soak.md` §1). It does not affect the
conclusion — segment 2 and this window agree, and neither build changes behaviour outside AR, where
the Filament fix has nothing to do.

| metric | segment 2 (39.6 min, n = 78) | accidental window (84.5 min, n = 168) | agree? |
|---|---:|---:|---|
| total PSS | +1.33 ±4.05 MB/h | +3.54 ±1.76 MB/h | **yes**, intervals overlap |
| native heap | +2.61 ±2.33 MB/h | +1.68 ±0.86 MB/h | **yes**, intervals overlap |
| threads | +1.89 ±0.37 | +0.62 ±0.21 | both trivial, both < 2/h |

**Research question 12 now rests on ~124 usable minutes across two independent runs**, not 40, and
the two agree on every metric that matters. The conclusion is unchanged and better supported: the
application does not meaningfully accumulate memory outside the AR screen. It remains **open for
multi-hour runs** — the longest clean window is still only 84.5 min.

The contrast with AR also sharpens, comparing native heap with native heap: **1.7–2.6 MB/h outside
AR against ~20 MB/h inside a single AR session**, on either build (N-12) — a factor of roughly 8 to
12. Whatever grows, grows in AR.
