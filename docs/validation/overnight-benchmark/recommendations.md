# Recommendations

Ordered by value for effort, from the evidence in this directory. Each says what it rests on, so a
recommendation built on a single sample is not mistaken for one built on a repeated measurement.

## Merge now

**1. `fix/filament-material-provider-leak` (`1b24c48e`).** Destroys the Filament material provider
on AR teardown. Rests on a **source-verified ownership defect**, not on the benchmark:
`AssetLoader.destroy()` demonstrably frees only the loader, and the gltfio 1.81.0 AAR exposes
`UbershaderProvider.destroy()`/`destroyMaterials()` precisely because the caller owns them. The
benchmark now agrees: over **three repetitions per arm**, native heap growth across five AR cycles
falls from 27.3 MB to 4.3 MB (**−84 %**) with non-overlapping ranges, and thread growth is unchanged
as predicted. Two caveats worth carrying into review — the earlier **−46 % PSS figure is withdrawn**
(PSS cannot resolve this effect on this device), and the comparison spans the whole branch rather
than this commit alone. Low risk: it adds a release to an existing teardown sequence in the
documented order, and the full suite is green apart from a known flake.

## Do next, in this order

**First — run the N-12 plateau test before acting on anything else here.** (Deliberately
unnumbered: items 2–8 below are cited by number from three other documents, so they keep the
numbers they had. This one is newer than all of them and comes before all of them.) This is the only
finding that survives the fix, and it is the one most likely to change what this directory
recommends. Native heap grows **~20 MB/h while the user simply stays in AR** (`ar-soak.md`),
measured twice with threads flat in both: +22.5 ±1.6 MB/h over 34.9 min on the fix branch and
+19.4 ±5.8 MB/h over 29.6 min on `main`. Two to four uninterrupted hours in AR answers the only
question that matters — does it level off?

- If it **plateaus**, N-12 is Low severity and no work follows.
- If it is **linear**, continuous AR use is the normal field workflow and this becomes the
  highest-priority defect in the register, above everything below.

Cost is one unattended device-hours run: `--run ar_soak_120`, which now aborts honestly if AR is
lost. Read `manual-validation-required.md` first for what truncated the first attempt to 35 minutes
and for the APK-checksum requirement. **Do not act on the ~20 MB/h figure before this**: the rate is
reproduced, but two half-hour windows and a 16× extrapolation to a working day is not a basis for
changing code.

**2. Report N-2 to Google — DONE.** Filed as [google-ar/arcore-android-sdk#1808](https://github.com/google-ar/arcore-android-sdk/issues/1808)
on 2026-11-30: open, labelled `bug`, zero comments and no maintainer response yet. It carries
`com.google.geo.ar.lib.ArcoreGrpcClient.t2Channel`, Play Services for AR 1.57.262640293, SDK 1.57.0,
SM-X940 / Android 17 / build `CP2A.260605.016.X940XXU1AZH3`, the observed pool names
(`pool-17/26/33/39/45`, 4 workers each over five visits), the JDWP/JDI referrer-walk method, and
reproduction steps. After close the pool's only referrers are its own workers and a
`FinalizerReference`, so nothing in this application can fix it. **Nothing further is owed here
until Google responds**; watch the issue rather than re-investigating.

**3. Add a deep link to open the AR screen.** `am start -n …/.MainActivity -e screen ar` or similar,
debug-only if preferred. This is a small change that would have prevented the blocker that cost
half the device programme, and it makes every future AR benchmark reproducible regardless of window
mode. Highest value-per-line of anything in this list.

**4. Evaluate ARCore session reuse on its own branch.** Hold one `Session` for the host Activity and
`pause()`/`resume()` across visits. It is the only remedy for N-2, but it changes AR session
lifecycle and the behaviour most at risk is anchoring and tracking — so it needs field validation,
not a memory counter. **Do not bundle it with anything else.**

**5. Confirm N-3 on-device before changing the geometry budget.** Instrument retained index bytes on
the tablet for two or three model tiers. If ART agrees with the desktop ~2× over-estimate, re-derive
the per-triangle constant from measurement and keep an explicit documented margin. **Do not simply
raise the budget**: the estimate is what protects a 256 MiB heap, and erring the other way causes
OOM rather than a refused index.

## Worth doing, low urgency

**6. `startVpsCheck()` hygiene (N-6).** Hold the future and cancel it in `onDestroyView`, following
the existing `pendingTerrainAnchors` pattern. It is not the leak; it is a retained request and a
captured fragment.

**7. Instrument ARCore session lifecycle (N-7).** Log close-start and close-complete with session
ids. Nothing currently records when an async close finishes, which is why overlap with the next
construction could be neither demonstrated nor excluded.

**8. A `NativeResourceTracker` invariant test.** Assert that every resource marked created is
released on teardown. This is the class of defect N-1 belonged to, and such a test would have
caught it. More valuable than a test for the specific provider.

## Explicitly do *not* do

**Do not enable `largeHeap`.** It would raise the admission ceiling from 171,685 to the full
300,000-triangle cap, but correcting the ~2× pessimistic estimate (item 5) achieves a comparable
increase without doubling the heap the app asks the system for — which costs more on smaller
devices. Fix the estimate first, then re-ask.

**Do not parallelise geometry index construction.** Four concurrent builds measured 0.18–0.59× the
throughput of four sequential ones. The existing single-permit `geometryBuildSemaphore` is correct.

**Do not optimise the coordinate layer.** UTM forward is 859 ns with 96 nm round-trip error;
geodesic distance is 5 µs and exactly symmetric. Effort spent there buys nothing.

**Do not touch the database yet.** The queries are O(n) and reach ~1 s at 50,000 records, but the
device holds **6**. Revisit when real jobs approach a few thousand points, and prefer a paged list
query over restructuring the deliberately-full-scan bounds query, whose comment correctly explains
that mixed-datum rows cannot be filtered safely in SQL.

## Still unknown

Whether the material-provider fix holds up across repeated runs; whether session reuse actually
stops the thread growth; what the ~11 MB of per-five-cycle native growth remaining after the fix
is; and everything requiring a model loaded into the running app — multi-model capacity, frame
timing, time to first usable frame, and whether a refused geometry index is communicated clearly to
a surveyor.
