# Continuous non-AR soak with the receiver live

Status: **segment 1 COMPLETED** (15 min); **segment 2 RUNNING** (3.4 h, started 00:26, ends ~04:00).
Final figures are appended by the 07:30 pass.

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

## Segment 2

3.4 hours at the same cadence, restarted at 00:26 after segment 1 was interrupted to make one more
attempt at the AR blocker. Segment 1's data is retained in `gnss_soak_part1.csv` rather than
discarded; the two are not concatenated because the process was restarted between them.
