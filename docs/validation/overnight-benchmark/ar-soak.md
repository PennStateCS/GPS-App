# Continuous AR soak — growth *inside* a single AR session

Status: **`PARTIALLY_COMPLETED`.** 120 minutes were requested; **34.9 minutes of genuine
continuous AR were obtained**, then something outside the harness replaced the package, killing the
process, and the run silently continued against a restarted process that was never in AR. Both
segments are analysed below, each labelled by what it actually measured — and by which build it
actually ran, which also turned out not to be what was installed.

This is the first measurement in this directory of what happens while a user *stays* in AR.
Everything else about the leak (`ar-memory-leak.md`) measures enter/leave cycles.

## 1. What actually ran

| segment | pid | window | duration | threads | what it measured |
|---|---|---|---|---|---|
| A | 28741 | 03:28:04 → 04:03:00 | **34.9 min**, n = 70 | 175 → 174 | **continuous AR**, verified |
| B | 720 | 04:03:31 → 05:28:00 | 84.5 min, n = 168 | 86 → 86 | **not AR** — app on Home |

Segment A is the AR soak. Segment B is an accidental second non-AR soak, and is treated as such
(§4) rather than discarded.

### Why it stopped — not a crash, and not the application

```
04:03:12.273 D CorePackageUpdate: Going ahead with stop and kill for app.surrealar
04:03:12.295 I ActivityManager: Force stopping app.surrealar appid=10368 user=0: killDueToPackageUpdate
04:03:12.300 I ActivityManager: Killing 28741:app.surrealar/u0a368 (adj 0): stop app.surrealar due to killDueToPackageUpdate
04:03:12.331 D WindowManager: Changing focus from app.surrealar/.MainActivity
                              to com.android.vending/...PlayProtectDialogsActivity
04:03:12.819 I wm_restart_activity: [0,102057714,221,app.surrealar/.MainActivity]
```

**Something replaced the package, and it was not this harness.** `killDueToPackageUpdate` is the
ordinary kernel of `pm install -r`: Android kills the running process when a package is replaced.
It appears 7 times in this session's log, and 5 of those line up exactly with installs the harness
itself performed. **The one at 04:03:12 does not** — the harness's last install was at 03:27:25 and
it ran nothing else until 05:28. The system then restarted `MainActivity`, which comes up on Home,
not in AR.

What is **not** established is the mechanism. Play Protect had raised its dialog at 03:02 and took
focus at 04:03:12.331, immediately after the kill, and it had asked to upload the sideloaded APK —
so it is the obvious suspect. But focus passing to a dialog already sitting in the task stack is
exactly what happens when the foreground app dies, so the correlation is also what a coincidence
would look like. **An earlier draft of this document asserted that Play Protect force-stopped the
app. That was an overreach and is withdrawn**; the package was replaced by something outside this
harness, and which process did it is unknown.

What is ruled out: no crash, no ANR, no low-memory kill — `dumpsys dropbox` holds no crash, ANR or
lowmem entry for the package at any time this session.

### The build actually under test changed, unnoticed

The same event has a second consequence, found only by checksumming the installed APK at 05:50:

| | |
|---|---|
| harness's last install (03:27:25) | `apk_fix.apk`, md5 `451419cc…`, 74,601,674 B — still on the device as the pushed `bench_install.apk` |
| **actually installed at 05:50** | **`apk_base.apk`**, md5 `dd9853f1…`, 73,730,434 B — byte-identical to `main` |

So the device **silently reverted to `main`** at some point after 03:27. A package replacement kills
the process, which gives a clean way to date each segment's build:

| segment | pid stable throughout? | build | basis |
|---|---|---|---|
| A — the AR soak | yes, 28741 | **fix `1b24c48e`** | installed 03:27:25; no replacement until 04:03:12, after A ended |
| B — non-AR tail | yes, 720 | **unknown** | a replacement at 04:03:12 preceded it; `/data/app` is unreadable without root, so what it installed cannot be recovered |
| D16 — see §5 | yes, 25237 | **`main` `e565a5a5`** | `main` is installed now and no replacement occurred during the run |

**Segment A, which carries N-12, is on the fixed build — that much is solid.** Segment B's build is
genuinely unknown and is reported as such; it affects nothing, because segment B's conclusion
(no growth outside AR) agrees with D9 on either build.

The methodological lesson is sharper than the finding: **this session checksummed the installed APK
once, at the end, and only then discovered the build under test was not the one installed.** Every
long device run should verify the installed artefact's hash at both ends. Had the revert happened
20 minutes earlier, N-12 would have been attributed to the wrong build with nothing in the logs
contradicting it.

**This dialog was answered "Don't send."** It offered to upload this application to Google;
that is not a decision a benchmark run gets to make about unreleased software, and declining is
also the privacy-preserving option. It is recorded in `manual-validation-required.md` because it
will recur on any fresh sideload.

### The harness defect this exposed — and the fix

`bm_ar_soak` verified AR *once*, at open, then sampled on a timer for two hours. When the process
was replaced it kept writing rows against the new pid, so **85 of 120 minutes were recorded as an
AR soak while the app sat on Home.** The run was reported `COMPLETED in 121.4 min`.

Nothing in the output said otherwise; the deception was entirely in the status line. Had the
summary been written from that status, this directory would have carried a two-hour AR result
built mostly from a backgrounded app — the worst class of error available here, and the second
time this session that a `COMPLETED` status has had to be checked against the data behind it.

`scripts/bench/overnight.py` now re-checks, **every sample**, that the pid is unchanged and that
threads remain above `AR_MIN_THREADS`, and raises `ArLost` otherwise, which the runner records as
`PARTIALLY_COMPLETED` with `usable_ar_minutes`. A soak that stops being an AR soak now stops.

## 2. Segment A — the finding: native heap grows while simply sitting in AR

Linear regression over 34.9 min, n = 70, 30 s sampling, **on the fixed build** (`1b24c48e`):

| metric | slope / hour | 95 % CI | observed range | significant? |
|---|---:|---:|---|---|
| **native heap** | **+25.85 MB** | ±2.63 | 205.8–227.2 MB | **yes** |
| total PSS | +24.46 MB | ±6.26 | 661.4 → 701.1 MB | yes |
| java heap | −8.59 MB | ±7.74 | 38.2 → 84.7 MB | yes, **negative** |
| graphics | +4.95 MB | ±6.89 | 268.7 → 325.8 MB | **no** |
| threads | +0.85 | ±1.54 | 172 → 177 | **no** |

**Read the slope, not the endpoints.** The "observed range" column is min–max, not
first-to-last, and for this run those differ: the **first** sample reads 220.1 MB — a startup
transient — then the series drops to ~206 and climbs from there, ending at 226.3. So the raw
endpoints understate the trend (220.1 → 226.3) while min–max overstates it (205.8 → 227.2). The
regression over all 70 samples is the honest summary, and the bucket means below are the honest
picture. An earlier draft wrote the min–max pair as a rise, which it is not.

**This is not startup settling.** The slope is stable against how much warm-up is discarded, and
the 5-minute bucket means rise monotonically — every bucket above the one before (mean of the first
three samples 210.6 MB, of the last three 226.4 MB):

| window | native slope | | bucket | mean native |
|---|---|---|---|---|
| all 34.9 min | +25.85 ±2.63 MB/h | | t+0–5 | 211.5 MB |
| drop first 2 min | +24.29 ±1.56 | | t+5–10 | 215.8 MB |
| drop first 5 min | +22.51 ±1.55 | | t+10–15 | 218.0 MB |
| drop first 10 min | +21.64 ±1.85 | | t+15–20 | 220.1 MB |
| drop first 15 min | +21.17 ±2.50 | | t+20–25 | 222.0 MB |
| drop first 20 min | +22.12 ±3.74 | | t+25–30 | 223.0 MB |
| | | | t+30–35 | 225.6 MB |

**Quote +21 to +22 MB/h for this build**, the post-warm-up figure, not the +25.85 raw slope.
§5 gives `main` at +19.4 ±5.8 MB/h over an independent run; **~20 MB/h is the figure to quote for
the application**, since the two builds cannot be told apart.

### Why this is a separate problem from N-1 and N-2

- **Threads are flat** (+0.85/h, CI spans zero). N-2 adds ~4–5 threads *per visit*; one visit that
  never ends adds none. So this is not the ARCore executor leak.
- **It is on the fixed build.** N-1 is repaired here, and N-1 was a per-renderer leak — one
  renderer, one leak, not a rate.
- **It is a rate, not a step.** N-1 and N-2 are quantised per AR visit. This accrues with time in
  AR, which no enter/leave benchmark can see.

Recorded as **N-12**. Unattributed: attribution needs `heapprofd`, which was unavailable all
session (`environment.md`).

### What it means in the field

A surveyor who opens AR and works in it continuously is the normal case, not an edge case.
At ~20 MB/h, an 8-hour day in AR would imply ~160 MB of native growth. **That extrapolation is
20× the measured window and is not a prediction** — growth may well plateau once ARCore's internal
caches fill. Nothing here measures that, and §3 says how to find out.

Two things make it less alarming than the arithmetic suggests: native heap is outside the 256 MiB
Java cap (`model-capacity.md`), and PSS at the end of 35 minutes was 701 MB on an 11.2 GiB device.
It is also not obviously the same phenomenon as the per-visit leak, so the fix does not address it.

## 3. What this does not establish

- **One run.** 34.9 minutes, one device, one build, screen never touched.
- **A static scene.** The tablet lay on a desk; the camera saw an unchanging indoor view and the
  device never moved. ARCore's plane and feature-point accumulation under a *moving* tablet is the
  realistic case and is certainly different — probably worse. Needs D14, which needs a person.
- **No attribution.** Which allocator grows is unknown without `heapprofd`.
- **No plateau test.** The question that matters — does it level off? — needs 2–4 uninterrupted
  hours. Recorded in `manual-validation-required.md`.

## 4. Segment B — 84.5 minutes of accidental, clean non-AR soak

Not what was asked for, but the longest uninterrupted non-AR window of the session, and
**uncontaminated**: throughout it the device was untouched while host-side work went on elsewhere.
That is the flaw that cost D9 most of its data (`continuous-soak.md`).

| metric | slope / hour | 95 % CI | range | significant? |
|---|---:|---:|---|---|
| total PSS | +3.54 MB | ±1.76 | 299.4 → 358.8 MB | yes |
| native heap | +1.68 MB | ±0.86 | 76.4 → 102.8 MB | yes |
| java heap | +0.39 MB | ±0.86 | 40.7 → 71.1 MB | **no** |
| graphics | +0.64 MB | ±0.35 | 105.2 → 108.2 MB | yes |
| threads | +0.62 | ±0.21 | 84 → 87 | yes |

**Independently corroborates D9.** D9 measured +1.33 ±4.05 MB/h PSS and +2.61 ±2.33 MB/h native
over 39.6 min; this gives +3.54 ±1.76 and +1.68 ±0.86 over 84.5 min. The intervals overlap on both
metrics, from two separate processes on two different screens. Research question 12 now rests on
**~124 usable non-AR minutes across two independent runs**, not 40.

The slopes are "significant" only because the scatter is small; 3.5 MB/h is ~1 % of PSS per hour
and within the ~25–30 MB idle oscillation documented in `environment.md`. Against segment A's
~20 MB/h native in AR, the non-AR application is quiet by a factor of **~8 to 12 on the same
metric** — 1.68 MB/h native in this window, 2.61 in D9.

## 5. D16 — the same thing on `main`, which settles two questions

Run deliberately *without* reinstalling (a fresh `pm install` is what preceded the 04:03
replacement), so it ran on whatever the device had — which checksumming showed was **`main`
`e565a5a5`**. That accident is useful: it makes D16 a **cross-build check** rather than a
replication, and it is the check N-12 most needed. The tag in the raw data says `fix2`, which is
**wrong** — the tag was chosen before the revert was known. Trust the checksum, not the tag.

One pid (25237) for the whole run, the new guard active and silent, so AR held throughout.
29.6 min, n = 59. Unlike segment A, this run's first and last native samples happen to *be* its
minimum and maximum (200.4 and 232.3), with no startup spike — but the slope is still the figure to
read, and its interval is the wider of the two runs:

| metric | slope / hour | 95 % CI | observed range | significant? |
|---|---:|---:|---|---|
| **native heap** | **+24.66 MB** | ±4.98 | 200.4–232.3 MB | **yes** |
| total PSS | +22.72 MB | ±16.45 | 663.0 → 721.9 MB | yes, barely |
| java heap | −2.14 MB | ±12.03 | 32.8 → 71.0 MB | no |
| graphics | −1.51 MB | ±5.11 | 303.1 → 325.6 MB | no |
| threads | **−0.73** | ±1.99 | 174 → 180 | **no** |

### Side by side

| | segment A — **fix** `1b24c48e` | D16 — **`main`** `e565a5a5` |
|---|---|---|
| window | 34.9 min, n = 70 | 29.6 min, n = 59 |
| native, raw slope | +25.85 ±2.63 MB/h | +24.66 ±4.98 MB/h |
| native, drop 5 min | **+22.51 ±1.55** | **+19.44 ±5.84** |
| native range | 205.8–227.2 MB | 200.4–232.3 MB |
| PSS range | 661.4 → 701.1 MB | 663.0 → 721.9 MB |
| threads | +0.85 ±1.54 (flat) | −0.73 ±1.99 (flat) |

**Two questions answered.**

1. **N-12 is on `main`, measured rather than inferred.** The register previously said "yes" on the
   strength of an argument; it now says yes on the strength of a run.
2. **The Filament fix does not touch it**, as predicted. The two slopes' intervals overlap heavily
   and the absolute native and PSS levels are indistinguishable. This is the expected result: a
   soak makes **one** AR entry, so N-1 — a per-renderer leak — can contribute at most one
   renderer's worth, a few MB, not a rate.

**What this is not.** It is not a demonstration that the builds are equivalent; overlapping
intervals mean *the data cannot tell them apart*, which is a weaker statement. D16's intervals are
2–4× wider than segment A's despite similar n, so it is the noisier of the two runs. And it is
still **one run per build, same device, same stationary desk, same unchanging scene** — the two runs
replicate each other's *rate*, not each other's conditions.

What it does do is move N-12 from a single-run curiosity to **a rate reproduced twice, on two
builds, hours apart, with threads flat in both** — which is why it is now the top recommendation
rather than a footnote.

## Conditions

- Tablet charging throughout; **no thermal throttling across 125 min** — status 0 end to end.
- Receiver streaming; app fullscreen and maximised (B-1 resolved).
- Device physically stationary, screen untouched for the whole window.

Reproduce: `python -I scripts/bench/overnight.py --run ar_soak_30 --repeat <tag>`, then the
segmented regression in `scripts/bench/soakstat.py`.
