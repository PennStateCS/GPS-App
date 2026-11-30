# AR screen resource retention

Status: **COMPLETED_WITH_FINDINGS** for root cause; **PARTIALLY_COMPLETED** for before/after
quantification (see `blockers.md` B-1).

Answers research questions 1–4 of the brief.

## 1. What is retained per AR visit

Measured before any fix, five identical enter/leave cycles, with no decay over two minutes idle:

| | per 5 cycles | per visit |
|---|---:|---:|
| threads | +23 to +26 | ~5 |
| native heap | +26 to +33 MB | ~6 MB |
| total PSS | +55 to +75 MB | ~12 MB |

A **single long AR session is stable** — 8+ minutes settling ~60 MB below its entry peak with flat
graphics and thread count, no thermal throttling. The problem is re-entering AR, not running it.

## 2. Who owns it — two independent causes

### (a) ARCore's Geospatial gRPC executor — not fixable in this application

Attributed by JDWP/JDI referrer walking (full detail in `thread-retention.md`). Each visit leaks one
`Executors.newFixedThreadPool(4)` belonging to
`com.google.geo.ar.lib.ArcoreGrpcClient.t2Channel`, a managed channel to `arcore.googleapis.com`.
`Session.close()` disposes the channel but never shuts the executor down; keep-alive is zero so the
workers never exit, and after close the pool has **zero referrers** — unreachable and unstoppable
from application code.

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

Five AR cycles, identical protocol:

| build | PSS growth | native growth | thread growth |
|---|---:|---:|---:|
| `main` 4f54f60c | 73.2 MB | 32.7 MB | 26 |
| branch 2c3b4586 | 55.4 MB | 25.8 MB | 23 |
| **+ provider fix** | **30.2 MB** | **11.0 MB** | **22** |

**Native −57 %, PSS −46 %, threads unchanged** — exactly the signature predicted: a Filament
native-memory fix should not touch an ARCore thread leak.

**Does the magnitude make sense?** A rough check, since the measurement was not repeated. The
per-visit native reduction implied by the figures above is ~3 MB (15 MB over five cycles). The
arm64-v8a `libgltfio-jni.so` in the 1.81.0 AAR is **2.80 MB** in total, and the ubershader material
package is embedded inside it — so one provider's worth of material definitions is bounded by
roughly that, before the parsed in-memory structures a provider builds on construction. A ~3 MB
per-visit native saving is therefore the right order of magnitude for exactly one leaked
`UbershaderProvider` per AR visit. Corroboration, not proof — and it says nothing about the GPU-side
shader programs, which would appear under graphics rather than native heap.

> **This is a single run and must be treated as provisional.** The repeat matrix was blocked by B-1
> before any repetition completed. Given ~25 MB of idle variance observed elsewhere, a single
> measurement of a ~25 MB difference is suggestive, not conclusive. The fix is justified
> independently of the benchmark — it corrects a real ownership defect verified against the Filament
> source — and the measurement was only ever confirmation.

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

Recommended as its own branch with field validation, and reported upstream to Google as an ARCore
defect.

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

After the provider fix, roughly 11 MB of native growth per five cycles remains unattributed. It is
not the gRPC executor (four idle threads), and it is not Filament's engine or loaders (their threads
and objects are released). Candidates not investigated: camera HAL buffers (`MTC_vio`,
`CameraDeviceExecutor` survive), ARCore native allocations outside the Java heap, and driver-side
graphics allocations invisible to `dumpsys`. This needs native heap profiling (`heapprofd`), which
was not available in this session.
