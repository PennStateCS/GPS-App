# Manual validation required

What is left to validate, and what each item actually needs. Most of it needs a person, a moving
tablet, or hardware and assets that were not available. Two items need only uninterrupted device
time and are called out as such, so they are not mistaken for things requiring a human.

## No longer required — B-1 was resolved

An earlier version of this document asked for one physical interaction: *exit Samsung DeX*. **That
is no longer needed, and the diagnosis behind it was wrong.** The cause was not DeX as such but that
the app's task ran `mode=freeform` inside a DeX `Desk` root task at `Rect(679, 257 - 2280, 1458)`,
while the tap coordinates assumed the full 2960×1848 display. Resizing the task from the host
(`am task resize <id> 0 0 2960 1848`) before driving the UI fixes it completely, with no interaction
at all — see `blockers.md`. The AR A/B repeats ran afterwards.

The AR deep link (recommendation 3) is still worth adding: it would remove the dependency on window
geometry altogether rather than compensating for it.

## Needs uninterrupted device time (no person required)

- **A multi-hour non-AR soak.** The soak yielded 42.8 usable minutes, not the planned 3.4 hours,
  because the tablet was needed for the AR A/B repeats and because my own AR testing contaminated
  its final samples (`continuous-soak.md`). That window shows no growth outside AR, but a leak slow
  enough to matter across a working day would not be visible in it. **Research question 12 is
  answered for ~40 minutes only.**
- **The AR continuous soak (D6) and the navigation soak (D7).** Both were unblocked when B-1 was
  resolved, but neither was run: the remaining device time went to the P1 A/B repeats. They are now
  ordinary scripted runs.

## Needs a moving tablet and a real scene

- **ARCore tracking and geospatial anchor placement.** Nothing in this benchmark tracked a scene;
  the tablet was stationary on a desk throughout.
- **Whether ARCore session reuse preserves anchoring correctness.** This is the gate on
  recommendation 4 and cannot be answered by memory counters.
- **`blueskyChannel` behaviour.** It was null on the desk. If it is created once Geospatial
  localisation actually runs and follows the same pattern as `t2Channel`, the field thread leak
  could exceed the ~4/visit measured here. *Inferred, not measured.*
- **Gesture interaction**: model selection, translation, rotation, nudge, and registration
  correspondence capture.
- **Frame timing under real tracking.** Stationary idle AR frame statistics are not evidence of
  performance during tracked interaction.

## Needs models loaded into the app

The user's model library holds only a 12-triangle test cube, and the model import workflow is off-limits without
scoped approval, so **nothing was imported**. Synthetic models were generated and benchmarked
against the library, but never through the app.

- Model import, validation, thumbnail generation and time to first usable frame.
- Multi-model capacity and the point at which rendering, picking or editing degrades first.
- Cache eviction and re-admission behaviour under real pressure.
- **Whether a refused geometry index is communicated clearly to a surveyor.** The code says the
  model still renders and that `MEMORY_LIMIT` is distinct from a load failure; the UI was never
  observed doing it.
- On-device retained index bytes, which gates recommendation 5.

## Needs surveyed control points

- Registration against known control, and whether the scale-discrepancy ppm figure tracks real
  network scale error.
- Any claim about surveying accuracy. Nothing in this benchmark measures positional accuracy.

## Needs other hardware

- **An API 24–25 device** to confirm the `java.nio.file` fix (branch defect D-9) at the real
  `minSdk`. The fix removes the lint errors and the logic is covered by tests, but it has not run
  on such a device.
- A lower-memory device, to check that conclusions drawn on an 11.2 GiB tablet hold where the AR
  retention would bite much sooner.

## Needs tooling not available in this session

- `heapprofd` / native heap profiling, to attribute the ~11 MB per five cycles still unexplained
  after the material-provider fix.
- Perfetto traces for frame timelines.
- Root access for `/data/anr/trace_00` — though JDWP/JDI made this unnecessary for the thread
  attribution.

## Outstanding from the earlier branch audit

- **Model and thumbnail deletion against real device storage.** The logic was rewritten twice (once
  by the branch, once for the API-26 fix) and is now covered by ten adversarial path tests plus the
  existing symlink tests, but the cleaner itself has still never run against the tablet's own
  filesystem.

  **Partly closed overnight.** The *filesystem premise* was validated on the device — see
  `file-deletion-safety.md`. On f2fs an app can create file and directory symlinks in its own
  sandbox, canonical resolution detects both escapes, and hard links (the one case canonical
  comparison cannot detect) are refused by the platform. What remains is an **instrumented
  (`androidTest`) run of `ModelFileCleaner` and `ModelOrphanSweeper` against real storage**; it was
  not attempted while the continuous soak was in flight, because installing a test APK restarts the
  app process. The soak ended at 01:17, so that obstacle is gone; what remained was device time.
