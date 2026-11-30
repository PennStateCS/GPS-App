# Model capacity on this tablet

Status: **COMPLETED_WITH_FINDINGS** for the geometry/admission half; **NOT MEASURED** for the
rendering and interaction half. The reason is not blocker B-1 (now resolved) but task D12: the model
import workflow was off-limits because the tablet holds the user's real field data, so no model was
ever loaded through the app. Benchmarked instead on the desktop, including the APK's own
300,000-triangle `pin.glb` (H12).

Answers the brief's "Model Capacity" acceptance questions as far as the evidence allows, and says
plainly where it does not.

## The admission boundary, exactly

Derived from the shipped constants and the device's measured heap limit, then checked against the
generated tiers.

```
Runtime.maxMemory()              256 MiB   (dalvik.vm.heapgrowthlimit; no largeHeap in the manifest)
GeometryIndexBudget.capacity()    32 MiB   = heap/8, capped at 64 MiB
MAX_VERTICES / MAX_TRIANGLES   200,000 / 300,000
buildLimits(32 MiB) fraction      0.5723   = (32 MiB − 1 MiB) / (32·200k + 168·300k)
  →  admits up to            114,457 vertices  and  171,685 triangles
```

A model is refused if it exceeds **either** limit. Against the measured tiers:

| tier | vertices | triangles | admitted? | why |
|---|---:|---:|---|---|
| medium | 25,600 | 50,562 | **yes** | well inside |
| medium_large | 50,625 | 100,352 | **yes** | well inside |
| budget_a | 75,625 | 150,152 | **yes** | inside both limits |
| budget_b | 88,209 | 175,232 | **no** | 175,232 > 171,685 triangles |
| large | 101,124 | 200,978 | **no** | triangles |
| very_large | 151,321 | 301,088 | **no** | both |
| extreme_a / extreme_b | 251k / 503k | 500k / 1,002k | **no** | both, by a wide margin |

**So the practical ceiling for exact picking on this tablet is ~171,000 triangles / ~114,000
vertices**, and the boundary falls between the 150 k and 175 k tiers — which is why those two tiers
were generated.

## What that ceiling costs in reality

At the boundary the measured real cost (mesh + index) is **8.7 MB** against a **32 MiB** budget —
about 3.7× headroom left unused, because the estimate is ~2× pessimistic (finding G-1 in
`geometry-index-performance.md`). A model of roughly 350–400 k triangles would fit the budget in
practice.

## What a refusal actually means for the surveyor

Worth stating because "model too big" is not a single behaviour. From the code paths
(`ArFilamentRenderer.requestGeometry` → `ModelGeometryAvailability.MEMORY_LIMIT`), when the index
is refused:

- the model still **renders** — refusal affects the pick index, not the Filament asset;
- **exact picking, vertex/edge/face snapping and registration correspondence become unavailable**;
- other models keep their indexes — this is the DF-2 fix: refusal replaced eviction;
- the state is reported as `MEMORY_LIMIT`, distinct from a load failure.

**This is the part that could not be confirmed on the device.** The code says the model remains
renderable and that the limitation is surfaced distinctly; B-1 prevented loading a large model into
the app to watch it happen. Whether the UI communicates it clearly to a surveyor in the field is
**unverified**.

## Does `largeHeap` help?

Arithmetic only — the behavioural comparison needs model loading, which was blocked.

```
largeHeap=true  →  maxMemory 512 MiB  →  capacity() = min(512/8, 64 MiB) = 64 MiB (hits the cap)
buildLimits(64 MiB) fraction = (64 MiB − 1 MiB) / 56.8e6 = 1.16  → clamped to 1.0
  →  admits the full MAX_VERTICES / MAX_TRIANGLES = 200,000 / 300,000
buildEstimate(200k, 300k) = 57.8 MB ≤ 64 MiB ✓
```

So enabling `largeHeap` would raise the admission ceiling from **171,685 to 300,000 triangles**
(1.75×), at which point the binding constraint stops being the budget and becomes the hard
`MAX_TRIANGLES` constant.

An APK with `largeHeap="true"` was built (branch `exp/large-heap`, commit `33068729`) and installed.
The non-AR comparison found **no measurable difference** in cold start (1347 ms vs 1272 ms median,
ranges overlapping) or in committed heap. That is expected and not evidence of anything:
`dumpsys meminfo` reports the *committed* Dalvik heap, which tracks allocation, not
`Runtime.maxMemory()`. The experiment cannot be concluded without loading models.

**Recommendation: do not enable `largeHeap` on the strength of this.** It would raise the ceiling,
but the measurements say the budget is already ~2× too conservative, so correcting the cost model
would deliver a similar increase without doubling the heap the app asks the system for — which has
costs of its own on smaller devices. Fix the estimate first, then re-ask whether the heap needs to
grow.

## Not answered

How many models can be loaded simultaneously; frame timing against realistic models; time to first
usable frame; texture memory; whether rendering or picking degrades first in practice. All of these
need models loaded into the running app, which B-1 prevented.
