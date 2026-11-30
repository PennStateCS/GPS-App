# Overnight benchmark — executive summary

**Window:** 2026-11-29 23:25 → 2026-11-30 08:00 EST. **Device:** Samsung SM-X940, Android 17,
Emlid RS2+ streaming RTK Fix throughout. **Branches:** `fix/filament-material-provider-leak`
(pushed), `exp/large-heap` (pushed). **`main` untouched at `e565a5a5`.**

> Final soak results and the last cleanup steps are appended by the 07:30 pass; everything below is
> settled.

## The one-paragraph version

The AR leak has **two independent causes**, now separated. The thread growth is ARCore's own
Geospatial gRPC executor, attributed by referrer-walking over JDWP and **not fixable from this
application**. The memory growth was a genuine application defect — the Filament material provider
was never destroyed — which is **fixed**, with a provisional measurement of −57 % native and −46 %
PSS growth. Separately, the geometry pipeline was benchmarked at realistic sizes for the first time
(the tablet holds only a 12-triangle cube): indexing and picking are fast and exact up to a million
triangles, and the **memory budget is ~2× too conservative**, refusing models it could comfortably
hold. Roughly half the planned device programme was lost to a UI-automation blocker; everything
blocked is named, with what would unblock it.

## What was found

| # | Finding | Severity | Status |
|---|---|---|---|
| N-1 | Filament `MaterialProvider` never destroyed — leaks per AR visit | High | **Fixed** (`1b24c48e`) |
| N-2 | ARCore Geospatial gRPC executor orphaned per session | Medium | Not fixable in-app; report upstream |
| N-3 | Geometry budget over-estimates cost ~2–2.5× | Medium | Documented; needs on-device confirmation |
| N-4 | Surface snapping 8–25× slower on non-planar geometry | Low | Informational |
| N-5 | Concurrent index construction is counterproductive | Low | Confirms existing design |
| N-6 | `startVpsCheck()` discards its future | Low | Not fixed (not the leak) |
| N-7 | No coordination between async session close and next construction | Suspected | No effect measured |
| N-8 | `DataSettingsControllerTest` flaky under load | — | Test infra, not a product defect |
| N-9 | List/bounds/nearest queries are O(n), ~1 s at 50 k records | Medium | Forward-looking; device has 6 records |

## Answers to the research questions

**1–2. What is retained per AR visit, and who owns it?** ~5 threads, ~6 MB native, ~12 MB PSS,
permanently (no decay over two minutes). Threads: ARCore's `ArcoreGrpcClient.t2Channel` is handed a
`newFixedThreadPool(4)` that `Session.close()` never shuts down; after close it has zero referrers,
so it is unreachable *and* unstoppable. Memory: the undestroyed Filament material provider.

**3. How much can application-level correction eliminate?** Native growth 25.8 → 11.0 MB (−57 %),
PSS 55.4 → 30.2 MB (−46 %), threads unchanged — the predicted signature. **Single run; the repeat
matrix was blocked.** The fix stands on the ownership defect, not on the measurement.

**4. Does ARCore session reuse help?** **Unknown — not tested.** It is the right remedy in
principle but changes AR session lifecycle, risking anchoring correctness that cannot be validated
on a stationary desk.

**6–7. Model capacity and geometry limits.** Exact admission ceiling on this tablet: **171,685
triangles / 114,457 vertices** (32 MiB budget = 256 MiB heap ÷ 8). Measured real cost at that
ceiling is 8.7 MB — about 3.7× headroom unused. Indexing a million triangles takes 312 ms and
retains 21 MB; ray-cast picking is 2–4 µs median at *any* size; every one of 14 models agreed
exactly with a brute-force scan, including one 500 km from its origin.

**11. GNSS efficiency.** ~610,000 sentences/s steady state against a receiver producing ~45/s —
roughly 13,000× headroom — with exactly correct fix counts, and **zero exceptions** on a stream
that was 93 % malformed.

**12. Leaks outside AR?** Map screen retains ~1.75 threads per visit (Maps SDK). A 4.5-hour non-AR
soak with the receiver live was run; see `continuous-soak.md`.

**13. What to prioritise.** (a) Report N-2 to Google and evaluate session reuse on its own branch
with field validation. (b) Confirm N-3 on-device, then re-derive the budget constant. (c) Leave the
database alone until jobs grow past a few thousand points.

## What was *not* done, and why

**Blocker B-1 — device AR navigation.** The tablet is in Samsung DeX; `am start` opens the app in a
freeform window and the status bar's presence shifts the layout ~75 px, so tap coordinates are
unstable. Ten approaches were tried and are listed in `blockers.md`. This cost the AR A/B repeats,
the AR soak and the navigation soak. A reboot was deliberately not attempted — it would probably
clear DeX, but a locked screen would have cost all remaining unattended device time.

Also not done: model import and loading benchmarks, multi-model stress, frame timing, textured
models, on-device geometry measurement, CSV/backup benchmarks, `heapprofd` native profiling.

## Trustworthiness

Every number here came from a command that ran. Where a measurement is a single sample it says so;
where a conclusion is inferred rather than measured it says so. Two self-corrections are recorded
rather than quietly amended: the geometry over-estimate was first stated as 3–5× and is ~2–2.5×
when compared correctly, and the first AR run was recorded `COMPLETED` by a runner that could not
yet tell a successful AR launch from a missed tap — that run contained no AR at all, the runner now
fails such runs, and the bogus data is retained but disregarded.
