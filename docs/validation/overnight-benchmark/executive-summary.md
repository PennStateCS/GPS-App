# Overnight benchmark — executive summary

**Window:** 2026-11-29 23:25 → 2026-11-30 08:00 EST. **Device:** Samsung SM-X940, Android 17,
Emlid RS2+ streaming RTK Fix throughout. **Branches:** `fix/filament-material-provider-leak`
(pushed), `exp/large-heap` (pushed). **`main` untouched at `e565a5a5`.**

> All soak results are in, including N-12, which arrived last. What remains is the 07:30 cleanup
> pass: restore the tablet to a validated build, verify user data intact, and confirm nothing is
> still running. Everything below is settled.

## The one-paragraph version

The AR leak has **two independent causes**, now separated. The thread growth is ARCore's own
Geospatial gRPC executor, attributed by referrer-walking over JDWP and **not fixable from this
application**. The memory growth was a genuine application defect — the Filament material provider
was never destroyed — which is **fixed**, and the fix is now confirmed over three repetitions per
arm at **−84 % native heap growth** with non-overlapping ranges. (The earlier −46 % PSS claim is
withdrawn: PSS cannot resolve an effect this size on this device.) Separately, the geometry pipeline was benchmarked at realistic sizes for the first time
(the user's model library holds only a 12-triangle cube): indexing and picking are fast and exact up to a million
triangles, and the **memory budget is ~2× too conservative**, refusing models it could comfortably
hold. The UI-automation blocker that had cost roughly half the device programme **was solved at 01:20**,
which let the A/B repeats run. The AR soak then ran and produced the session's **last and most
consequential finding: the fix does not stop everything.** Staying inside a single AR session grows
native heap by **~20 MB/h** with threads flat (**N-12**) — a rate over time, invisible to every
enter/leave benchmark here, and **reproduced on both `main` and the fix branch**, so the fix does
not address it. It is unattributed, and it rests on 34.9 + 29.6 minutes rather than the planned two
hours, because something outside the harness replaced the package 35 minutes into the 120-minute
soak and the run carried on sampling a restarted process; the navigation soak then failed
outright because Play Protect's dialog held the foreground. The device also **silently reverted to
`main`** at some point afterwards, discovered only by checksumming the installed APK at the end. Everything missing is named.

## What was found

| # | Finding | Severity | Status |
|---|---|---|---|
| N-1 | Filament `MaterialProvider` never destroyed — leaks per AR visit | High | **Fixed** (`1b24c48e`) |
| N-2 | ARCore Geospatial gRPC executor orphaned per session | Medium | Not fixable in-app; **reported upstream** ([#1808](https://github.com/google-ar/arcore-android-sdk/issues/1808), open) |
| N-3 | Geometry budget over-estimates cost ~2–2.5× | Medium | Documented; needs on-device confirmation |
| N-4 | Surface snapping 8–25× slower on non-planar geometry | Low | Informational |
| N-5 | Concurrent index construction is counterproductive | Low | Confirms existing design |
| N-6 | `startVpsCheck()` discards its future | Low | Not fixed (not the leak) |
| N-7 | No coordination between async session close and next construction | Suspected | No effect measured |
| N-8 | `DataSettingsControllerTest` flaky under load | — | Test infra, not a product defect |
| N-9 | List/bounds/nearest queries are O(n), ~1 s at 50 k records | Medium | Forward-looking; device has 6 records |
| N-10 | CI fetches Robolectric's runtime jar per run, no cache or fallback | Medium | Pre-existing; fails CI non-deterministically |
| N-11 | "Mesh too large" message quotes 200 k/300 k; device ceiling is 114 k/172 k | Low | Pre-existing; documented, not fixed |
| N-12 | **Native heap ~20 MB/h while staying in one AR session** — threads flat; on `main` *and* the fix branch | Medium* | Two runs (34.9 + 29.6 min), one per build; unattributed; **no plateau test** |

\* N-12's severity is provisional. If growth plateaus as ARCore's caches fill it is Low; if it is
unbounded it is High, because continuous AR use is the normal field workflow rather than an edge
case. Deciding that needs 2–4 uninterrupted hours and is the single highest-value next measurement
(`ar-soak.md`).

## Summary comparison — the three builds

The three-repetition rows compare `main` directly with the branch tip, so they measure **the whole
branch**, not the material-provider commit alone — which is the improvement a user moving onto this
branch would actually get. Only the superseded single run included the intermediate build, so it
remains the sole evidence isolating the provider commit's own share.

| Measure | `main` `e565a5a5` | branch `2c3b4586` | **fix** `1b24c48e` | `exp/large-heap` `33068729` | Verdict |
|---|---:|---:|---:|---:|---|
| AR native growth / 5 cycles, **3 reps/arm** | **27.3 MB** *(23.9–29.5)* | n/m | **4.3 MB** *(2.4–5.4)* | n/m | **−84 %**, ranges do not overlap |
| AR PSS growth / 5 cycles, **3 reps/arm** | 19.6 MB *(−4.2–39.8)* | n/m | −7.9 MB *(−14.0–9.0)* | n/m | **not measurable** — arms overlap |
| AR thread growth / 5 cycles, **3 reps/arm** | 22 *(21–24)* | n/m | 22 *(20–24)* | n/m | unchanged, p = 1.000 — ARCore's, not ours (N-2) |
| *earlier single run (superseded)* | 32.7 MB nat | 25.8 MB nat | 11.0 MB nat | n/m | the only data isolating the provider commit itself |
| Cold start, median (D3) | 1306 ms *(n=4)* | — | 1272 ms *(n=5)* | 1347 ms *(n=5)* | **no difference** — pooled sd 35 ms |
| Cold start, independent set | 1320 ms *(n=9)* | — | 1285 ms *(n=15)* | — | **no difference** — Mann-Whitney p = 0.28 |
| Committed Dalvik heap, idle | *not comparable* | — | 77.2–79.1 MB | 77.2–77.4 MB | `largeHeap` changed **nothing** |
| Unit tests | 2363 pass | 2363 pass | **2374 pass, 0 fail, 4 skip** | n/m | +10 new path-safety tests |
| CI | n/m | n/m | **green, both jobs** | n/m | run `46361840764`; an earlier run hit N-10 |

*n/m = not measured.* Every blank is a measurement that was not taken, not a zero.

**Cold start is unaffected by either change.** Two independently collected datasets agree: the
dedicated five-repeat measurement (medians 1306 / 1272 / 1347 ms, pooled sd 35 ms — the deltas are
about one standard deviation) and the twenty-four cold starts captured incidentally before the AR
cycles (1320 vs 1285 ms, Mann-Whitney p = 0.28). This is the *expected* result: the fix adds one
object construction at renderer setup and one destroy call at teardown, neither on the startup path.
The second dataset is usable even though some of those runs later failed their AR phase, because
cold start is recorded by `am start` before any tap is attempted.

**`largeHeap` is not worth shipping on this evidence.** The committed Dalvik heap was
**77.2–77.4 MB with `largeHeap="true"` and 77.2–79.1 MB without it** — indistinguishable. The app
never approaches the 256 MiB cap in a session with no model loaded, so the flag changes nothing
measurable; and because `dumpsys meminfo` reports *committed* rather than maximum heap, this
experiment could not confirm the cap moved at all. The `main` idle column is marked *not comparable*
rather than filled in: those samples were taken at a different point in app warm-up (committed heap
35.7–39.0 MB, 84 threads versus 86–92), so the difference is warm-up state, not build.

## Answers to the research questions

**1–2. What is retained per AR visit, and who owns it?** ~4–5 threads and ~5–6 MB native heap,
permanently (no decay over two minutes). A per-visit *PSS* figure was previously given as ~12 MB and
is **withdrawn** — across three repeats on one build PSS growth ranged from −4.2 to +39.8 MB. Threads: ARCore's `ArcoreGrpcClient.t2Channel` is handed a
`newFixedThreadPool(4)` that `Session.close()` never shuts down; after close its only referrers are
its own workers and a `FinalizerReference`, so it is unreachable *and* unstoppable. Now filed
upstream as [google-ar/arcore-android-sdk#1808](https://github.com/google-ar/arcore-android-sdk/issues/1808). Memory: the undestroyed Filament material provider.

**3. How much can application-level correction eliminate?** **Native heap growth 27.3 → 4.3 MB per
five cycles, −84 %**, confirmed over three repetitions per arm with non-overlapping ranges
(23.9–29.5 vs 2.4–5.4) and threads unchanged (p = 1.000) — the predicted signature. Significance is
not claimed: at n = 3 per arm the smallest attainable two-sided p is 0.100 and the result sits on
that floor, so non-overlap and consistency are the evidence. Two honest limits: the comparison spans
the whole branch rather than the provider commit alone, and the PSS half of the earlier claim is
withdrawn.

**4. Does ARCore session reuse help?** **Unknown — not tested.** It is the right remedy in
principle but changes AR session lifecycle, risking anchoring correctness that cannot be validated
on a stationary desk.

**6–7. Model capacity and geometry limits.** Exact admission ceiling on this tablet: **171,685
triangles / 114,457 vertices** (32 MiB budget = 256 MiB heap ÷ 8). Measured real cost at that
ceiling is 8.7 MB — about 3.7× headroom unused. Indexing a million triangles takes 312 ms and
retains 21 MB; ray-cast picking is 2–4 µs median at *any* size on synthetic models — and **9.3 µs
median / 46.4 µs p99 on the application's own 300,000-triangle asset**, which is the figure to
quote (G-4); every one of 14 models agreed
exactly with a brute-force scan, including one 500 km from its origin.

**11. GNSS efficiency.** ~610,000 sentences/s steady state against a receiver producing ~45/s —
roughly 13,000× headroom — with exactly correct fix counts, and **zero exceptions** on a stream
that was 93 % malformed.

**12. Leaks outside AR?** **No meaningful growth outside AR**, now over **~124 usable minutes from
two independent runs** — +1.33 ±4.05 MB/h PSS over 39.6 min, and +3.54 ±1.76 MB/h over an
independent 84.5 min window, intervals overlapping on both PSS and native heap. The map screen
retains ~1.75 threads per visit (Maps SDK). **Not the 4.5 hours the brief asked for** — an earlier
draft of this line claimed 4.5 hours, which was never true and is corrected here. Open for
multi-hour runs; see `continuous-soak.md`.

**12b. And *inside* AR, over time?** **Yes — this is N-12, and it is the session's last finding.**
Native heap grows **~20 MB/h** inside a single AR session, measured twice: +22.5 ±1.6 MB/h over
34.9 min on the fix branch and +19.4 ±5.8 MB/h over 29.6 min on `main`, with **threads flat in
both**. Outside AR the same application grows ~1.7–3.5 MB/h. Whatever grows, grows in AR, and the
Filament fix demonstrably does not stop it. Unattributed, one run per build, both on a stationary
desk, no plateau test (`ar-soak.md`).

**13. What to prioritise.** (a) Report N-2 to Google and evaluate session reuse on its own branch
with field validation. (b) Confirm N-3 on-device, then re-derive the budget constant. (c) Leave the
database alone until jobs grow past a few thousand points.

## What was *not* done, and why

**Blocker B-1 — device AR navigation — RESOLVED at 01:20.** For most of the window this was the
central limitation of the whole programme, and the diagnosis published while it was open was
*wrong*: it blamed the status bar for shifting the layout ~75 px. The actual cause was that the
app's task ran `mode=freeform` inside a DeX `Desk` root task at `Rect(679, 257 - 2280, 1458)`, while
the tap coordinates assumed the full 2960×1848 display — so the taps were landing outside the
window. `am task resize <id> 0 0 2960 1848`, reapplied after every app start, fixes it entirely from
the host with no interaction. The fifteen earlier approaches are listed in `blockers.md`, together
with a note on where the earlier reasoning went wrong.

The AR A/B repeats (D5) then ran to three repetitions per arm, and the soaks ran afterwards with
mixed results:

- **D6, AR soak — `PARTIALLY_COMPLETED`.** 34.9 of 120 minutes. A package replacement at 04:03 by
  something outside the harness killed the process; the harness kept sampling a restarted process on
  Home for another 84.5 minutes and reported `COMPLETED`. The 34.9 verified minutes carry **N-12**;
  the 84.5-minute tail is a valid non-AR soak and corroborates D9.
- **D7, navigation soak — `FAILED`, and nothing in it is usable.** Play Protect's dialog held the
  foreground, so the navigation taps never reached the app and its five samples measure a trimmed
  background process. It is the one soak with no data at all.
- **D16, AR soak on `main` — `COMPLETED_WITH_FINDINGS`.** 29.6 minutes, one process, the new
  AR-loss guard silent throughout. Confirms N-12 on `main` and shows the Filament fix does not
  address it.

So the AR soak question is answered for ~35 minutes per build and **remains open for the multi-hour
run that would decide N-12's severity**; the navigation soak is not answered at all.

**Blocker B-2 — `adb install` wedges on this host.** It hangs indefinitely on the streamed-install
path while `adb shell` stays responsive; it cost roughly 1.5 h and one matrix attempt before being
diagnosed. `adb push` plus on-device `pm install -r` completes in ~3 s, and the harnesses were
patched to use it (`scripts/bench/lib_install.sh`).

Also not done: model import and loading benchmarks, multi-model stress, frame timing, textured
models, on-device geometry measurement, CSV/backup benchmarks, `heapprofd` native profiling.

## Trustworthiness

Every number here came from a command that ran. Where a measurement is a single sample it says so;
where a conclusion is inferred rather than measured it says so.

**Fourteen self-corrections are recorded rather than quietly amended.** Five were found by
re-checking this directory against its own raw data, three by finishing work that had been blocked,
one by reading our own upstream bug report back against these documents, four in the final hour by
checking a `COMPLETED` status, then an installed APK, then our own arithmetic, against what was
actually there — and the last one by opening the pull request and watching something happen that
this directory said could not:

1. **Geometry over-estimate.** First stated as 3–5×; it is ~2–2.5× when compared correctly (G-1).
2. **A run reported as completed that contained no AR at all.** The runner could not yet tell a
   successful AR launch from a missed tap and recorded `COMPLETED`. It now fails such runs; the
   bogus data is retained but disregarded.
3. **The count of B-1 attempts** was published as both "seventeen" and "ten". The table holds
   **fifteen** distinct approaches, one row having been a duplicate.
4. **"The tablet holds only a 12-triangle cube"**, repeated in five places, was wrong as written.
   It is true of the user's **model library**, but the APK also ships `pin.glb` at **300,000
   triangles**, extracted to internal storage as the AR test-anchor asset. It never reaches the
   geometry pipeline — `preflight` excludes test assets by design — so no measurement changed, but
   the claim was broader than the evidence. Checking it is what surfaced N-11.
5. **"Ray-cast picking is 2–4 µs median at any size"** was measured on synthetic grids only. Against
   the application's own 300,000-triangle asset it is **9.3 µs median and 46.4 µs p99** — 3× and 6×
   the synthetic figures (**G-4**). The conclusion stands (46 µs is ~350 picks per frame) but the
   synthetic numbers were a lower bound and are now labelled as such. The same run confirmed G-1 on
   real geometry at 1.89×, so that finding was *not* a synthetic artefact.
6. **The published diagnosis of blocker B-1 was itself wrong.** It blamed the status bar for
   shifting the layout ~75 px, and claimed the task id was not discoverable and the frame not
   reproducible. The real cause was that the app's task ran `mode=freeform` inside a DeX `Desk` root
   task, so taps landed outside the window; the task id *was* discoverable (#198) and the geometry
   *was* reproducible. One `am task resize` fixed it. `blockers.md` records where the reasoning went
   astray.
7. **A soak "leak" of +289.7 MB/hour that was my own doing.** A naive regression over every soak
   sample reported that figure. The last 15 samples were contaminated by my own AR testing on the
   same device (worst sample: 708 MB PSS, 180 threads, against a ~270 MB / ~96-thread baseline).
   Cutting at the last pre-interaction timestamp gives **+1.33 MB/h, not statistically significant**.
   Publishing the uncleaned number would have been the worst error available in this directory.
8. **"PSS −46 %" is withdrawn, as is "~12 MB PSS per visit".** Both came from single runs. Three
   repetitions per arm show PSS growth varying ~44 MB *within one build* and the two arms
   overlapping almost entirely. Total PSS cannot resolve an effect of this size on this tablet; the
   surviving claim is native heap −84 % with non-overlapping ranges. The same repeats also shrank
   the unattributed post-fix residue from ~11 MB to ~4.3 MB per five cycles.

9. **"The pool has zero referrers after close"** — stated flatly in four summary documents, and
   wrong as written. Its referrers are its own worker threads plus a `FinalizerReference`; what is
   true is that **no referrer survives that could call `shutdown()`**, which is what makes it
   unstoppable. `thread-retention.md` always carried the precise form and the summaries dropped the
   qualifier. Caught by reading the filed ARCore issue
   ([google-ar/arcore-android-sdk#1808](https://github.com/google-ar/arcore-android-sdk/issues/1808))
   back against this directory — the kind of claim an ARCore engineer would check first, so the
   imprecision mattered.

10. **A second run reported `COMPLETED` that was mostly not the test it claimed.** The 120-minute
    AR soak reported `COMPLETED in 121.4 min`. It contained **34.9 minutes of AR**; the package was
    replaced at 04:03, the process restarted on Home, and the harness sampled the new pid for a
    further 84.5 minutes. This is correction 2 recurring in a different place — the runner had been
    taught to verify AR *at launch* and still could not tell when AR *stopped*. It now re-checks pid
    and thread count on every sample. Two instances of the same class of error in one session is the
    strongest argument in this directory for not trusting a status line.
11. **"Play Protect force-stopped the app" — asserted, then withdrawn within the hour.**
    `killDueToPackageUpdate` is simply what Android logs when any `pm install -r` replaces a
    package; it appears 7 times here and 5 match the harness's own installs. Something outside the
    harness replaced the package at 04:03, but naming Play Protect as the cause was reading a
    mechanism into a correlation. What Play Protect demonstrably *did* do — hold the foreground and
    fail D7 — was observed directly and stands.
12. **The build under test was not the build installed.** Checksumming the installed APK found the
    device running `main` although the last harness install was the fix build. The device had
    reverted silently. N-12 survives — pid continuity proves its 34.9 minutes ran on the fix build —
    but **segment B's build is now simply unknown**, and had the revert come 20 minutes earlier the
    finding would have been attributed to the wrong build with nothing in the logs to contradict it.
    This directory hashed the installed artefact **once, at the end**. That is now a documented
    requirement for both ends of every long run.

13. **A minimum and a maximum written as a rise.** N-12 was first stated as native heap rising
    "205.8 → 227.2 MB". That pair is the *range*: the first sample is 220.1 MB — a startup transient
    — after which the series falls to ~206 and climbs to 226.3. Raw endpoints understate the trend,
    min–max overstates it, and the regression is neither. The finding is unchanged, because the
    slope and the monotone bucket means were always the evidence; but the one sentence a reader
    would have quoted was wrong, and it was wrong in the direction that flattered the finding.
14. **"CI on feature branches never runs" — recorded as ground truth, and overstated.** The
    defect register had it right, quoting the whole trigger block and noting that *the branch had
    no pull request*. The README's summary table dropped that qualifier and flattened it to "never
    runs". `pull_request` is a trigger: opening PR #36 started a CI run within seconds, on a branch
    the ground-truth table said CI would never touch. Corrected in all three places. The lesson is
    about the compression, not the fact — the detailed finding was accurate and the one-line summary
    of it was not, which is the direction that error usually runs.

    *And this entry got its own first draft wrong.* It timestamped the PR at 07:38, which was an
    assumption carried over from the benchmark schedule rather than a clock reading. The PR was
    opened at **10:11**, more than two hours after the 08:00 deadline, on the user's instruction and
    outside the overnight window. The fix went in at 10:13. Writing a plausible time instead of
    reading one is the same failure mode as every other entry on this list.

Corrections 7 and 8 are the ones that matter most for the findings, because both replace a dramatic
number with an undramatic one. Corrections 2, 10 and 12 matter most for the *method*: twice a run
reported success while measuring something else, and once the artefact under test changed without
notice. All three were caught by checking a claim against the raw data behind it, and nothing else
would have caught them.

The honest summary of this work is that **one real memory defect was found, fixed and confirmed**;
that several of the larger figures first attached to it did not survive repetition; and that the
last measurement of the night found **a second, unrelated growth (N-12) that the fix does not
address** and that no benchmark here was shaped to see.
