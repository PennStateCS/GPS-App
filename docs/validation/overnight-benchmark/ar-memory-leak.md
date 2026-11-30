# AR screen resource retention

Status: **COMPLETED_WITH_FINDINGS**. Root cause found and fixed; the before/after comparison is
confirmed over **three repetitions per arm** (B-1, which had blocked it, was resolved at 01:20).

Answers research questions 1–4 of the brief.

## 1. What is retained per AR visit

Five identical enter/leave cycles, with no decay over two minutes idle. Two independent datasets
exist: the early exploratory runs, and the three `main` runs of the repeat matrix.

| | early runs | repeat matrix, `main` (n = 3) | per visit |
|---|---|---|---|
| threads | +23 to +26 | +21 to +24 | ~4–5 |
| native heap | +26 to +33 MB | +23.9 to +29.5 MB | ~5–6 MB |
| total PSS | +55 to +75 MB | **−4.2 to +39.8 MB** | **not measurable** |

**Native heap and thread retention reproduce; PSS does not.** The two native ranges overlap and the
two thread ranges overlap, so those are the solid figures. The early "+55 to +75 MB PSS" did **not**
reproduce — across three repeats PSS growth ranged from −4.2 to +39.8 MB on the same build — so the
once-published "~12 MB PSS per visit" is withdrawn as unestablished. Total PSS on this device
carries ~25 MB of idle variance (`environment.md`) and cannot resolve a per-visit effect of this
size. Use native heap.

A **single long AR session is stable** — 8+ minutes settling ~60 MB below its entry peak with flat
graphics and thread count, no thermal throttling. The problem is re-entering AR, not running it.

## 2. Who owns it — two independent causes

### (a) ARCore's Geospatial gRPC executor — not fixable in this application

Attributed by JDWP/JDI referrer walking (full detail in `thread-retention.md`). Each visit leaks one
`Executors.newFixedThreadPool(4)` belonging to
`com.google.geo.ar.lib.ArcoreGrpcClient.t2Channel`, a managed channel to `arcore.googleapis.com`.
`Session.close()` disposes the channel but never shuts the executor down; keep-alive is zero so the
workers never exit, and after close its **only referrers are its own worker threads and a
`FinalizerReference`** — nothing remains that could call `shutdown()`, so it is unreachable and
unstoppable from application code. (Earlier drafts here said "zero referrers", which is wrong as
written; `thread-retention.md` always carried the precise form.)

**Filed upstream** as [google-ar/arcore-android-sdk#1808](https://github.com/google-ar/arcore-android-sdk/issues/1808) on 2026-11-30 —
open, labelled `bug`, no maintainer response yet.

Accounts for the **thread** growth. Four idle threads cannot account for ~12 MB, so this is not the
memory story.

### (b) Filament material provider never destroyed — fixed

`AssetLoader` takes a `MaterialProvider` as a constructor argument but does **not** own it:
`AssetLoader.destroy()` calls only `nDestroyAssetLoader`. Verified against the gltfio 1.81.0 AAR,
where `UbershaderProvider` exposes `destroy()`, `destroyMaterials()` and `getNativeObject()`. The
app constructed it inline —

```kotlin
assetLoader = AssetLoader(engine, UbershaderProvider(engine), EntityManager.get())
```

— kept no reference, and destroyed neither its materials nor its native object. One leak per
renderer, i.e. per AR visit.

**Credit where due:** this was raised by an independent source-code review and confirmed here
against the Filament source; the overnight investigation had not found it.

## 3. How much the fix recovers

Branch `fix/filament-material-provider-leak`, commit `1b24c48e`. Retains the provider in a field,
tracks it in `NativeResourceTracker` as `MATERIAL_PROVIDER`, and releases it after the asset loader
and before the engine — matching Filament's own `ModelViewer` order — attempting `destroy()` even
if `destroyMaterials()` throws, so the native object is never stranded.

### Confirmed over three repetitions per arm

B-1 was resolved at 01:20 and the repeat matrix then ran to completion: **three runs per arm**, arms
alternating, five AR enter/leave cycles per run, identical protocol. Reproduce with
`scripts/bench/abstat.py`.

| metric | `base` median | base range | **`fix`** median | fix range | ranges overlap? |
|---|---:|---|---:|---|---|
| **native heap growth** | 27.3 MB | 23.9 – 29.5 | **4.3 MB** | 2.4 – 5.4 | **no** |
| total PSS growth | 19.6 MB | −4.2 – 39.8 | −7.9 MB | −14.0 – 9.0 | yes |
| thread growth | 22 | 21 – 24 | 22 | 20 – 24 | yes |

Per run, native: base **27.3 / 29.5 / 23.9** MB; fix **4.3 / 5.4 / 2.4** MB.

**Native heap growth falls by 84 %** — 27.3 → 4.3 MB per five cycles, a factor of 6.3 — and the two
arms' ranges never come within 18 MB of one another. That reproduced in all three pairs.

**Thread growth is unchanged**: identical medians, Mann-Whitney p = 1.000. This is precisely the
prediction the experiment existed to test — a Filament native-memory fix must not touch an ARCore
thread leak — and it holds.

### What the matrix compares, which is not quite the fix alone

`base` is `main` `e565a5a5` and `fix` is `1b24c48e`, so **the measured difference spans the whole
branch**, not the material-provider commit by itself. It is the improvement a user moving from
`main` onto this branch would actually see. Isolating the provider commit's own share needs the
intermediate build (the branch *without* the fix), and that was measured only in the earlier single
run, which put it at 25.8 → 11.0 MB native out of a 32.7 → 11.0 MB total — most of the effect, but
on one sample per arm. **The provider commit's individual contribution is therefore still
single-run; the end-to-end figure is the one with three repetitions behind it.**

### A withdrawn claim

**The previously published "PSS −46 %" is withdrawn.** With repeats, PSS growth varies by ~44 MB
*within the base arm alone* (−4.2 to +39.8 MB), the arms' ranges overlap almost completely, and the
Mann-Whitney p is 0.200. The single-run numbers behind −46 % were two draws from overlapping
distributions. **Total PSS cannot resolve an effect of this size on this device** — the ~25 MB idle
variance already recorded in `environment.md` should have warned of that sooner. Native heap, from
the very same runs, resolves it cleanly. The corrected headline is **native −84 %, PSS not
measurable, threads unchanged**.

### Significance is not claimed, and cannot be at this sample size

With n = 3 per arm the smallest attainable two-sided Mann-Whitney p is **0.100**. The native result
hits exactly that floor, so the test is saturated — no effect, however large, could score better
here. The evidence is the non-overlap, the 6.3× ratio and the consistency across all three pairs,
not a p-value. Reporting one as though it had cleared 0.05 would be false.

**Does the magnitude make sense?** The per-visit native reduction implied above is ~4.6 MB (23 MB
over five cycles). The arm64-v8a `libgltfio-jni.so` in the 1.81.0 AAR is **2.80 MB**, with the
ubershader material package embedded in it, and the structures a provider parses into memory on
construction exceed their on-disk size. So ~4.6 MB per visit is the right order of magnitude for
exactly one leaked `UbershaderProvider` per AR visit. Corroboration, not proof — and it says nothing
about GPU-side shader programs, which would appear under graphics rather than native heap.

### A caveat found the hard way

The first matrix attempt yielded only two pairs. The runner left the app resident at ~537 MB between
cells, so after four cells the tablet was under 1 GB free of 11.4 GB with 1.5 GB swapped, `adb
install` wedged (B-2), and one runner process took 59 minutes to exit. **`base2`'s negative PSS
growth was measured under that pressure.** The harnesses now reclaim memory between cells
(`scripts/bench/lib_install.sh`). Rep 3 ran with ~7 GB free throughout and its native figures fall
inside the ranges from the unguarded runs — reassuring for native, and no help whatever for PSS.

Regression: **clean**. A full re-run on the fix branch gives **2374 tests, 0 failures, 4 skipped**,
with `lintDebug`, `assembleDebug` and the libraries (including `checkKotlinAbi`) all green. An
earlier run had shown one failure, `DataSettingsControllerTest`, a Robolectric
`ShadowActivityThread` NPE; it passed in isolation and does not reappear in the clean run, so it was
a flake under parallel load (recorded as N-8). The test count rose from 2363 because of the ten new
path-safety tests; the four skips are the env-gated benchmarks, which correctly skip when their
variables are unset.

**CI: green.** Run `46361840764` on `9d3d0690` passed both jobs. An earlier dispatched run failed,
but on a Robolectric artifact download rather than on anything in the fix — 62 of 62 failures were
class-initialisation errors sharing one network stack, while the pure-JVM job in the same run
passed. Recorded as **N-10**.

## 4. Does ARCore session reuse help?

**Unknown — not tested.** It is the right remedy for cause (a) in principle: hold one `Session` for
the host Activity and `pause()`/`resume()` it rather than close and recreate. Two reasons it was not
attempted:

1. It changes AR session lifecycle, and the behaviour most at risk is anchoring and tracking
   correctness, which cannot be validated on a stationary desk and which no test in this repository
   covers.
2. B-1 removed the ability to measure whether it helped.

Recommended as its own branch with field validation. The underlying ARCore defect is now reported
upstream as [google-ar/arcore-android-sdk#1808](https://github.com/google-ar/arcore-android-sdk/issues/1808), which notes
session reuse as the likely avoidance but records it as **untested**, for exactly the anchoring
reason above.

## 5. What was ruled out

- **Overlapping session lifecycles on fast re-entry** — no effect; +5 threads/cycle at a ~3 s gap,
  the same as at 10 s. The coordination gap in the code is real and nothing logs close completion,
  so overlap was neither demonstrated nor excluded, but it does not worsen the leak.
- **`startVpsCheck()` discarding its future** — confirmed in code (`OpenInARFragment.kt:510`), the
  callback does capture the fragment, but the leaked executors have no referrers after close, so it
  is not the cause. Worth fixing as hygiene following the existing `pendingTerrainAnchors` pattern.
- **The application's own teardown** — audited and correct: `onDestroyView` runs every cycle
  (log-confirmed), Filament's `JobSystem` and ARCore's `tango_pool_*` threads are released,
  listener registration is symmetric, `session.close()` runs on a never-cancelled
  application-scoped coroutine.
- **Activity/Fragment/View retention** — object counts are flat (`Activities` 1, `ViewRootImpl` 1,
  `AppContexts` 27). What leaks is threads and native memory, not Java objects.

## 6. Remaining unexplained

After the provider fix, **~4.3 MB of native growth per five cycles** (about 0.9 MB per visit)
remains unattributed — the `fix` arm's median across three repeats, with a range of 2.4–5.4 MB. An
earlier single run put this residue at ~11 MB; the repeats show it is substantially smaller, so that
figure is superseded. It is not the gRPC executor (four idle threads), and it is not Filament's
engine or loaders (their threads and objects are released). Candidates not investigated: camera HAL buffers (`MTC_vio`,
`CameraDeviceExecutor` survive), ARCore native allocations outside the Java heap, and driver-side
graphics allocations invisible to `dumpsys`. This needs native heap profiling (`heapprofd`), which
was not available in this session.
