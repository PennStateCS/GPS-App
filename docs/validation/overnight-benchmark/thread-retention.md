# Thread retention across AR screen visits

Status: **COMPLETED_WITH_FINDINGS** — owner attributed by measurement, no application-level fix exists.

## Summary

Each AR screen visit permanently leaks one `Executors.newFixedThreadPool(4)`. The pool belongs to
**ARCore's Geospatial gRPC client**, not to application code. `Session.close()` tears down the
channel but never shuts the executor down, and a fixed pool with zero keep-alive never exits.

## How it was attributed

The route that worked was **JDWP/JDI**, not thread names and not the ANR trace
(`/data/anr/trace_00` is root-only on this device). The installed build is debuggable, so a JDI
program attached over `adb forward tcp:… jdwp:<pid>`, walked from each `pool-N-thread-M` thread to
its `ThreadPoolExecutor`, and listed that executor's referrers. No app build and no repository
change was needed.

This matters methodologically: a thread *name* like `pool-17-thread-2` identifies nothing — it is
`Executors.defaultThreadFactory()`, used by any library in the process. Referrer walking is what
turned a guess into an attribution.

## Measured

**With AR open** (cycles 1 and 2 independently):

- The per-session pool is core=4, max=4, keepAlive=0, `LinkedBlockingQueue`, default thread
  factory — the shape of `Executors.newFixedThreadPool(4)`.
- Every referrer resolves through the **`com.google.ar.core`** APK classloader (Google Play
  Services for AR 1.57.262640293). None through the application's classloader.
- The direct holder is an obfuscated class carrying the literal `"arcore.googleapis.com"`, a
  1,800,000 ms timeout and 1 MiB / 16 MiB buffer limits — a gRPC `ManagedChannelImpl` by field
  shape (class identity inferred; the host string is measured).
- That channel is held by **`com.google.geo.ar.lib.ArcoreGrpcClient`** in field **`t2Channel`**.
  Its sibling `blueskyChannel` was null throughout.

**After AR close:**

- The same executor is still `RUNNING` with 4 parked workers.
- It has **zero referrers** besides its own worker threads and a `FinalizerReference`. The channel
  and `ArcoreGrpcClient` are gone.
- So the executor is unreachable *and* unstoppable: nothing in the process holds a reference to
  call `shutdown()` on, and its live non-daemon workers keep it rooted.

**Per-cycle:** exactly one new 4-thread pool per AR visit (pools 17, 26, 33, 39, 45 in one process).
The remaining ~1 thread/cycle is `androidmapsapi-` or binder-pool growth.

## Classification

| Thread group | Classification | Evidence |
|---|---|---|
| Filament `JobSystem::loop` ×6 | **Correctly released** | gone after close, every cycle |
| ARCore `tango_pool_hp` ×4, `tango_pool_lp` ×6 | **Correctly released** | gone after close |
| `grpc-okhttp`, most `drishti/` | **Correctly released** | gone after close |
| ARCore Geospatial gRPC `pool-N` ×4 | **Retained unexpectedly** | orphaned, RUNNING, one per visit |
| `pool-18` group (1 Java + 7 native) | **Intentionally process-scoped** | created once; no second instance in later cycles |
| `DefaultDispatcher` ×11 | **Intentionally process-scoped** | shared coroutine pool, bounded, does not grow per cycle |
| `MTC_vio` ×5, `CameraManagerGlobal`, `CameraDeviceExecutor`, `MetadataUnit` | **Intentionally process-scoped** | did not grow in cycle 2 |
| `ar-track-log` ×1 | **Intentionally process-scoped** | app singleton, created on first AR use |
| `androidmapsapi-` growth | **Retained unexpectedly, bounded?** | ~1.75 threads per Map visit; not characterised further |

## Why there is no application-level fix

- The executor lives in another APK's classloader and has no referrers after close. Reaching it
  would require reflection on hidden internals (`Thread.target`, `Worker.this$0`) — not shippable.
- Interrupting the workers achieves nothing: a `RUNNING` pool's workers return to waiting.
- The application's own teardown was audited and is correct: `onDestroyView` runs every cycle
  (log-confirmed), Filament and ARCore's own pools are released, listener registration is
  symmetric, and `session.close()` runs on an application-scoped coroutine that is never cancelled.

The real remedy is to stop constructing and closing an ARCore `Session` per visit — hold one for the
host Activity and `pause()`/`resume()` it. **That reuse stops the growth is an inference; it was not
tested.** It is also a change to AR session lifecycle whose main risk is anchoring and tracking
correctness, which cannot be validated on a stationary desk. This is worth reporting upstream to
Google as an ARCore defect.

## Dismissed hypotheses

- **Overlapping session lifecycles on fast re-entry: no effect measured.** Three cycles at ~3 s
  between close and reopen gave +5 threads/cycle, the same as at 10 s. The coordination gap in the
  code is real (`OpenInARFragment.kt:1502-1511` vs `tryCreateSession` at 1577) and nothing logs
  close completion, so overlap was neither demonstrated nor excluded — but it does not worsen the
  leak.
- **`startVpsCheck()`**: confirmed in code — the future from `checkVpsAvailabilityAsync` is
  discarded and the callback captures the fragment (`OpenInARFragment.kt:510`). Dismissed as the
  cause: at most one request per visit, and the leaked executors have no referrers. Worth fixing as
  hygiene, following the existing `pendingTerrainAnchors` cancellation pattern (lines 244-252).
- **Pool numbering advancing ~6 per session** is partly the app's socket.io client replacing its
  single-thread scheduler. The live count stays at 1, so that is churn, not a leak.

## Open

`blueskyChannel` was null on a stationary desk. If it is created once Geospatial localisation
actually runs and follows the same pattern, the field leak could exceed the ~4 threads/visit
measured here. **Inferred, not measured** — it needs a tracked session outdoors.
