# SurReal AR precision placement — stabilization and verification

Audit, upstream integration and stabilization of the surveyed model registration ("precision
placement") implementation on `feature/ar-precision-placement`.

**Evidence levels.** *Executed* = a command ran on this branch and its result is quoted.
*Independent reference* = compared against a derivation or tool that shares no code with the
implementation. *Source review* = read, not executed. *Device* = observed on physical hardware.
Nothing in this report establishes field accuracy; no measurement against independent survey
control was performed, and no registration code ran on a device in this pass.

## 1. Repository status

| | |
|---|---|
| Original precision placement head | `b53d8aca76668404c803f92a2faeff847317145e` |
| Original geometry base (branch point) | `ba6645d72685b8815967f4cb51aa050d93c692ee` |
| Upstream geometry head (merged) | `7c835e1e2b8aae7c3c54f40cf16bccee78c3aec7` |
| **Upstream integration commit** | `96f71f9b74a64f159531cb26befcfc7d88461c23` |
| Final code commit | `b6dd1171` (this report is committed on top of it) |
| Branch | `feature/ar-precision-placement` (pushed; **not** merged to main) |

The working tree was clean at the start; no unrelated user changes existed to preserve.

### Three corrections to the assignment's stated premises

1. **The geometry branch is already merged into `main`.** The assignment states neither branch was
   merged. `git merge-base --is-ancestor 7c835e1e origin/main` succeeds: `main` (`2968f6ff`) is a
   merge of `feature/geokit-models-geometry`. Precision placement is genuinely not merged.
   Consequently, merging the geometry branch (as instructed) rather than `main` was not merely
   permissible but equivalent in content: after the merge, `git diff HEAD origin/main` shows only
   the deletion of this branch's own 34 files and the 20 lines it intentionally rewrote, so no merge
   of `main` was needed or performed.

   **`main` advanced during this pass**, from `2968f6ff` to `53a4ce42`: five commits touching
   `.github/workflows/developer-docs.yml`, `README.md` and `app/build.gradle.kts`, all of them
   Dokka and documentation-publishing work unrelated to registration. This branch does not contain
   them, and they were deliberately not merged in (the assignment permits merging `main` only if
   necessary and explicitly approved, and nothing here needs them). They do touch
   `app/build.gradle.kts`, so whoever merges this branch should expect to reconcile that file.
2. **The branch already compiled.** The assignment anticipated compilation blockers written against
   assumed APIs. `:app:compileDebugKotlin` succeeded at the integration commit with 0 errors (§13).
   There were no compilation blockers to fix.
3. **This branch changed no library code at all.** `git diff --stat ba6645d7..b53d8aca -- libs/` is
   empty. The registration solver lives in `libs/geokit-ar/.../ar/calibration/` and the mesh picking
   in `libs/geokit-models/.../models/spatial/`, both pre-existing at `ba6645d7`. The new app files
   are therefore thin adapters over well-tested library math, and solver defects are *inherited*,
   not introduced — though this branch is what first puts them to survey use.

## 2. Upstream integration

`git merge --no-ff origin/feature/geokit-models-geometry` merged **cleanly, with zero conflicts**
(26 files, +1642/−128). All eight named upstream corrections are present and were not weakened:
the strict non-recursive `BoundedJson` validator (128-level nesting limit, duplicate-key
rejection), deep-nesting protection across the public geometry entry points, typed failures in
malformed georeferencing, prepared-model frame/epoch compatibility (`placementCompatible`),
complete strict provenance recovery, the corrected normal-convention vote, managed bundle cleanup,
and cancellation propagation.

One upstream correction was **extended** rather than merely preserved: `BoundedJson` was `internal`
to `geokit-models`, so the app could not reuse it. It is now public API (§7), which is what allowed
the deferred coordinate-backup defect to be fixed with the *same* validator instead of a fork.

## 3. Method

Six independent audit workstreams ran concurrently as subagents over the integrated commit, each
owning a disjoint set of files, all read-only, with the lead owning every build and every edit:

| Workstream | Scope |
|---|---|
| Lead | compilation, `OpenInARFragment.kt`, shared config/resources, all fixes, integration |
| A | mathematical and geospatial correctness, solver, uncertainty |
| B | renderer, geometry selection, model identity, threading |
| C | persistence, history, exports, privacy, coordinate backup |
| D | preview purity, movement state, lifecycle |
| E | performance, computation orchestration, overlay |
| F | independent test-coverage audit, fixtures, property invariants |

Read-only auditing with a single build coordinator was chosen deliberately over six writable
worktrees: it removes any possibility of two agents editing one file, avoids concurrent heavyweight
Gradle builds on one Windows machine (the documented hazard in `CLAUDE.md`), and means every change
in §7 was reviewed by the lead before it landed. Agent findings were treated as claims, not facts:
each one acted on below was re-verified against source by the lead, and two were corrected (§4).

## 4. Where agent findings were corrected

- **Agent A reported the prepared-model frame/epoch check (`placementCompatible`) as a High defect**
  because it has zero call sites in `app/`. Confirmed unused — but **not** a defect. Agent B
  independently established that registration is anchor-relative: the correction is solved in the
  anchor's own ENU frame, `anchorWorld` cancels out of the composition entirely, and model identity
  is a SHA-256 of the exact indexed bytes, which is strictly stronger than provenance metadata for
  invalidation. Moreover no AR-placed model can carry real frame/epoch provenance today
  (`ManagedGlbImport` assigns a location only to legacy-reprojected or legacy-prepared-origin
  models, with `referenceAssumed=true` and `LOW` confidence; explicitly declared models are given
  no location at all). Enforcing `placementCompatible` would therefore disable the feature outright
  rather than make it safer. Recorded as a known limitation (§10), not corrected.
- **Agents A and C disagreed about the criteria fallback.** A reported it fails safe to
  `enforce=true`; C reported it falls back permissively. Both were partly right and the real defect
  was sharper than either: `load()` fell back **per field**, so a record whose `enforce` key alone
  was lost silently disabled enforcement while the other stored limits still looked authoritative.
  Fixed as C-D4 (§7).
- **The assignment's own premise that collinear controls cannot determine heading is incorrect** for
  a planar heading-only fit: two separated controls suffice, and the library states this. The code
  correctly treats collinearity as an advisory coverage warning, not a refusal. No change made.

## 5. Mathematical verification: solver-to-renderer composition

This was the assignment's critical requirement, and the headline result is a **negative finding for
the suspected defect**: the composition is correct, including the term that is easy to omit.

The assignment warned that adding the solver's translation and heading directly onto the current
placement is wrong. For an existing placement `p = Rm·q + n` and a correction `p' = Rc·p + t`, the
required change to the stored translation is `delta_n = Rc·n + t − n`; a naive `n + t` omits the
`Rc·n − n` rotation of the lever arm.

`RegistrationComposition.delta` does not do the naive thing. It takes the renderer's outer
translation `n`, applies the correction to it, and differences the result
([RegistrationComposition.kt:21-26](../../app/src/main/java/app/surrealar/ui/openinar/RegistrationComposition.kt#L21)) —
which is exactly `Rc·n + t − n`. Four independent links were verified:

1. **Renderer form.** `ModelTransform.compose` builds `T(nudge)·Ry(yaw)·Rx(pitch)·Rz(roll)·cm`, so
   `n` is the outermost translation, and `ModelTransform.nudge` is additive in the move components.
2. **The zero-`ModelBounds` substitution at line 17 is sound.** `ModelBounds.resolveOffsets` derives
   its `nudge` solely from the origin preset and the configured offsets; only `anchorPoint` depends
   on the bounds, and `nudge()` never reads it. Verified for all four origin presets.
3. **Axis mapping.** `east=+x, up=+y, north=−z`, matching the EUS anchor frame and the line-22 flip.
4. **Heading sign.** `HeadingTransform.apply` is `[[c,s],[−s,c]]` on `(east,north)` — clockwise
   azimuth. The renderer's `Ry` is counter-clockwise (confirmed by the pre-existing comment
   `// counter-clockwise = +yaw` on the turn buttons at the branch point). Hence `−headingDeg`.
   Because `Rc` is a yaw rotation and yaw is outermost, `Ry(h)·Ry(yaw) = Ry(yaw+h)`, so adding to
   yaw is legitimate here and pitch/roll are unaffected.

**Independent numerical check** (*independent reference*). A 20,000-case Monte Carlo
reimplementing the renderer and solver from the documented conventions only — not from the app's
code path — over random placements (yaw ±180°, pitch/roll ±30°, nudge ±200 m, anchor point ±10 m,
scale 0.1–10, heading ±180°, translation ±5 m):

```
$ python docs/verification/tools/verify_registration_composition.py
cases                                  : 20000
max |error| of the APP's composition   : 3.411e-13 m
max |error| of the NAIVE n+t rule      : 4.763e+02 m

VERDICT: app composition EXACT
```

3.4e-13 m is double-precision rounding. The same harness shows the naive rule would be wrong by up
to **476 m**, so this is a sharp discriminator rather than a weak agreement. Tool committed at
[`docs/verification/tools/verify_registration_composition.py`](tools/verify_registration_composition.py).

**Hand-derived ground truth, now pinned by a test.** Agent F derived a fixture analytically using
the 3-4-5 triangle (cos = 0.8, sin = 0.6) so every intermediate value terminates, and derived the
end-to-end result twice by independent paths. For a placement with `yaw=90°`, `ORIGIN` preset,
offsets `(1,2,3)`, vertical offset `0.5`, move `(4,−5,6)` and a correction of
`36.86989764584402°` with translation `(2,−3,4)`:

| field | correct (`Rc·n + t − n`) | naive `n + t` |
|---|---|---|
| `eastM` | **−3.8** | +2.0 |
| `northM` | **−4.4** | −3.0 |
| `upM` | +4.0 | +4.0 |

East and north differ by `(−5.8, −1.4)` m. Both derivation paths agree that model-local `(1,2,3)`
lands at ENU `(−1.8, −11.4, 14.5)`. This is now
`RegistrationCompositionTest.deltaMatchesHandDerivedGroundTruth`, which asserts the expected values
*and* explicitly asserts the naive answers are not produced — the pre-existing test could not
distinguish them because it compared the implementation against two of its own dependencies.
A second new test covers negative headings and the ±180°/±360° wraparound boundary, which nothing
previously asserted numerically.

### Other mathematical findings

Verified correct by source review, independently of the tests: translation-only fit as a weighted
centroid difference; weighted planar Procrustes for heading with overflow-safe normalisation;
heading observability refused in all four degenerate cases; Huber IRLS weight `min(1, cutoff/|r|)`
on the spatial residual norm with honest `converged` reporting; rigorous exclusion of check points
from every fit, leave-one-out and covariance computation; signed residual convention
`target − transform(source)` consistent across library, app and UI; overflow-safe RMS accumulation;
ellipsoidal heights used throughout with no orthometric mixing; terrain anchors refused by four
independent gates.

**The robust-covariance safeguard is intact.** `RegistrationQuality` passes `uncertainty = null` for
robust fits with the reason stated in code, so `failures` always contains "Conditional uncertainty
unavailable" and an enforced robust registration can never satisfy enforced uncertainty
requirements. OLS covariance is never reused for the M-estimator. Downweighted controls remain in
the residual reports and are labelled "Downweighted candidates (not proven outliers)" rather than
being re-roled or deleted.

**Uncertainty is not presented as physical accuracy.** Every surface that shows a sigma also states
that it excludes systematic GNSS error, picking error, epoch motion and ARCore drift, and that
"Zero does not mean perfect accuracy".

## 6. Renderer, geometry and model identity verification

*Source review, with the threading map traced call-by-call.*

**The brief's suspected model-local recovery defect is not present, and the design makes it
structurally impossible.** There is no hand-written inverse anywhere. One matrix
(`ResolvedModelTransform.correctionMatrix`) carries the 2000 m normalisation, per-model scale,
global scale, origin preset, rotations and the move nudge; `PlacedMesh.toLocal` numerically inverts
exactly that matrix, and `ModelCoordinateResolution.resolve` re-applies exactly that matrix. Every
scale factor cancels by construction — forgetting one is not expressible.

**Anchor and survey frames are the same frame, exactly.** The geospatial anchor is created with
identity rotation at the stored coordinate's own latitude/longitude/ellipsoidal height, and
`SurveyReferenceController.origin` is that same origin, so passing `controller.origin` for both the
`anchor` and `survey` parameters of `correspondenceResolution` is correct by construction rather
than an approximation, and `resolve`'s same-origin short circuit is exact. A consequence worth
recording: **the registration is ARCore-world-drift-free**, because `anchorWorld` cancels.

**Model fingerprints identify the prepared bytes, not the source.** `indexedSha256` is a SHA-256 of
the exact in-memory bytes that produced both the Filament asset and the pick index, computed on
`Dispatchers.Default`. No file hashing is reachable from the frame loop. Size and mtime are never
trusted alone — `registrationRevision` concatenates the content hash, and every save, restore and
apply re-hashes the file on disk and compares it against the indexed hash before proceeding.
Re-preparing a model writes a new filename, so the revision changes.

**Snapshot freshness.** `correspondenceResolution` refuses to return a resolution unless scene
membership, file path, pick index, pick matrix, placement, scale and stored-anchor mode all match
what the caller expects, and `updatePlacement` forces a scene removal so the correction matrix is
recomputed before the next pick. No cross-model or cross-revision contamination path was found.
Triangle indexing rejects POINTS, LINES, TRIANGLE_STRIP and TRIANGLE_FAN rather than misreading
them as lists, range-checks every accessor and index, and composes the node hierarchy with a
winding flip for negative determinants.

**Two genuinely unsynchronised shared fields were identified** (`fileBytesCache`, cleared on the
main thread while a preload may hold it on IO; and `moveSession.targetId` read from the GL thread).
Both are recorded in §10; neither can corrupt a registration, and both sit in files whose fixes
were out of scope for this pass.

## 7. Defects corrected

Every fix below was applied by the lead after re-verifying the finding against source. Origin:
**[B]** introduced by this branch, **[I]** inherited from `ba6645d7`, **[S]** introduced by this
stabilization pass.

| # | Sev | Origin | Defect and correction | Regression coverage |
|---|---|---|---|---|
| 1 | Critical | B | History recorded the **stale pre-persistence** renderer verification. The record was written with the first `verify()` result, then I/O happened, then a *fresh* verification ran — and the stale number stayed on disk. `markApplied` now takes the final verification and writes it at the terminal transition. | `markAppliedRecordsTheFinalVerification` |
| 2 | Critical | B | A pending record was **left pending forever** when a post-write check refused the application: indistinguishable from an interrupted apply, and permanently consuming one of the 100 capacity slots. Added `markRejected` (terminal `rejected_not_applied` with a reason), called under `NonCancellable` from every post-write rejection path, and documented the full status state machine. | `markRejectedIsDistinguishable…`, `onlyAPendingRecordMayReachATerminalStatus` |
| 3 | High | B | `RegistrationCriteriaStore.load` fell back **per field**, so a record whose `enforce` key alone was lost silently relaxed the policy to the permissive defaults while the other stored limits still looked authoritative. Now all-or-nothing: once any key exists all must be present and valid, otherwise it throws and the caller's existing `enforce=true` fallback engages and warns. | `RegistrationCriteriaStoreTest` (8 tests) |
| 4 | High | B | `IllegalStateException` from `estimatedParameterCovariance` (`checkNotNull`/`check`) escaped the adapter, which caught only `IllegalArgumentException`, and would have crashed the AR fragment. Now treated as "no conditional uncertainty". | guarded; trigger not reachably constructible (§9) |
| 5 | High | B | Correspondence capture **displayed and offered to copy phantom model-local coordinates** while Earth tracking was lost: `visibleKeys` retains the last tracked frame's set, nothing is drawn, yet capture checked only camera tracking. Pairing was already blocked downstream, so no corrupt registration was possible — but a survey tool must not show a coordinate computed from a stale pick matrix. Capture now requires a live stored anchor. | instrumentation (§9) |
| 6 | High | I | **Deferred coordinate-backup vulnerability** — see §8. | `CoordinateBackupBoundedJsonTest` (13 tests) |
| 7 | Medium | I | Backup import accepted **duplicate member names** last-wins, so two tools could read one backup differently. Rejected by the same validator. | `duplicateMemberNames…`, `duplicateCoordinateField…` |
| 8 | Critical (perf) | B | **Three `stat` syscalls per Choreographer frame on the UI thread.** The 30 Hz overlay throttle sat *below* the expensive validity predicate, so `registrationRevision` ran `isFile` + `length` + `lastModified` at display rate (≈180–360 syscalls/s) for the whole registration session, on the thread that then calls `renderFrame`. The throttle now sits above it, with the cheap syscall-free conditions (tracking loss, anchor rebuild, vanished pose) deliberately left *above* the throttle so a stale overlay still disappears immediately. | ordering fix; measurement prescribed (§9) |
| 9 | High (perf) | B | Same gate also re-ran `O(R·P)` control-session revalidation plus 2R allocations every display frame; now bounded to 30 Hz by the same reordering. | as above |
| 10 | Medium | B | Registration archives and history records were parsed with **raw recursive `org.json`** — the defect class upstream had just eliminated for GLB JSON. Both now go through `BoundedJson`. | `deeplyNestedRecordIsReportedUnreadable…` |
| 11 | Medium | B | `RegistrationHistory.list` **hid** records it could not parse, while `append` counted every `.json` file against the cap — so a corrupt record consumed a slot the user could never free. Unreadable records are now surfaced with a synthetic status so they can be deleted. | `unreadableRecordsAreSurfacedSoTheyCanBeDeleted` |
| 12 | Medium | B | The documented `itrf2014` ⇄ `wgs84-as-itrf2014` alias was rejected for control points by exact string equality. Now one named alias set; every other frame still fails. | — |
| 13 | Medium | B | A load-bearing geometry guard in the robust path read as dead code (result discarded) and would have been deleted by any cleanup pass, silently dropping the 0.10 m heading floor. Documented and named. | — |
| 14 | Low-Med | B | Preview-off restore was **skipped entirely** when the coordinate lost its model link, leaving the renderer at the candidate placement. Now falls back to the proposal's own immutable original snapshot. | — |
| 15 | Low | B | A locked heading **silently dropped** a requested turn instead of refusing it, so the caller's null check never fired, nothing was recorded, and the turn button appeared dead. Now refuses. | `lockedYawRefusesTurnInsteadOfDroppingIt` |
| 16 | Low | B | A second preview request was dropped with no feedback. | — |
| 17 | Low | B | Three hardcoded button strings (lint `HardcodedText`); literal `\n` inside a KDoc block. | — |
| 18 | High (perf) | B | **The registration solve ran on the UI thread** from a dialog tap — roughly `3n + 50` closed-form fits (leave-one-out twice, two covariance solves, up to 50 IRLS iterations), plus the archive build. `RegistrationCalculation` is now split into `snapshot(manager, resolution)`, which must run on the main thread because it reads the mutable correspondence manager and the renderer's cached placement, and a **pure** `calculate(inputs)` that is safe on any thread. The fragment snapshots on Main, solves on `Dispatchers.Default`, then revalidates the live session against the snapshot (model path and id, placement, global scale, criteria, pair set, control session, live stored anchor) before publishing, so a result whose inputs went stale while it was running is discarded rather than offered. | `snapshotIsolatesTheComputationFromLaterManagerMutation`, `snapshotThenCalculateMatchesTheOneStepForm`, `snapshotListsAreUnmodifiable` |
| 19 | High (perf) | B | **The overlay re-resolved every marker's metric geometry at 30 Hz** although it is camera-independent, re-reading the mutable manager twice per tick. Metric markers and their display names are now cached behind an explicit invalidation token covering model revision, survey frame, placement, global scale, anchor id, the control pair set (which carries membership and fit/check roles) and the warning threshold; the preview state is covered because the previewed placement is the placement in the token. Screen projection still runs every tick, since the camera moves. The view-projection matrix and the world-point buffer are reused instead of allocated per tick, and `RegistrationOverlayGeometry.worldInto` gives the draw feed a non-allocating transform. The cache is cleared on entering and leaving Move mode and whenever a resolution cannot be obtained. | `worldIntoMatchesWorldAndReusesTheBuffer`, `worldIntoRejectsAnUndersizedBufferAndANonFiniteAnchor` |

**One intentional contract change [S].** Unifying the backup import on `BoundedJson` means its
rejections are `IllegalArgumentException` rather than `org.json`'s `JSONException`. Two pre-existing
assertions in `CoordinateBackupFidelityTest` asserted `JSONException` and were updated to the new
contract, with the reason recorded in the test. This is equally strict — a specific exception type
either way — and it unifies the path on the convention the upstream pass established for every
external entry point (`UnsupportedBackupException` already extended `IllegalArgumentException`). No
assertion was weakened or removed, and no production behaviour was relaxed to make a test pass.

## 8. Coordinate backup parser hardening (the deferred upstream defect)

The upstream pass deferred this as "App `CoordinateBackup` parses a user-selected backup file with
unbounded org.json recursion". It is inherited from `ba6645d7`, not introduced by this branch.

**Reproduced first.** A regression test was written and executed against the unmodified code before
any change. It asserted that a 200,000-level nested backup is rejected with
`IllegalArgumentException`; it failed, because the actual behaviour was different from — and more
confusing than — the upstream description.

**Correction to the upstream characterisation.** The deep file does raise `StackOverflowError` from
org.json's recursive tokeniser, but it does **not** reliably crash the process, because Kotlin's
`runCatching` catches `Throwable`. `isFullBackup` swallowed the `Error` and returned `false`, which
routed a deeply nested *object* document into the legacy array parser, which recursed the whole
document a second time; that propagated to another `Throwable`-catching handler and surfaced as the
snackbar "Import failed: null". So the observed symptom was a misleading failure message, not a
crash. That does not make it safe: recovering from `StackOverflowError` is undefined behaviour, a
different stack budget or a secondary overflow inside the handler can still take the process down,
the handler wrote a ~10,000-frame stack trace into the shared diagnostics log, and the file was read
fully into a `String` with no size limit at all — an OOM vector independent of nesting.

**Three unbounded parses existed on one path**, not one: `isFullBackup`, `parse`, and the legacy
`JSONArray(raw)`.

**Hardening.** Rather than fork the hardened validator, `BoundedJson` was promoted from `internal`
to public API in `geokit-models` and given a `parseArray` entry point for the legacy array root
(the object-only root that glTF and the georeference formats require is unchanged, so no existing
security property was relaxed). The import now:

- bounds the **read** at `MAX_BACKUP_CHARS` (16 MiB) while streaming, before any parse;
- validates and parses the document **exactly once** through `BoundedJson` — strict RFC 8259,
  nesting ≤ 128, duplicate member names rejected, every rejection an `IllegalArgumentException`;
- rejects a valid-but-foreign JSON object with a clear message instead of falling through to the
  legacy parser.

The backup **schema is unchanged**; `parse(raw: String)` and `isFullBackup(raw: String)` are
retained as bounded wrappers so no caller or stored file format changed.

**Executed coverage** (13 tests): 200,000-level nesting rejected; the exact 127/128 nesting
boundary; duplicate keys at root and inside a coordinate; ten malformed and non-standard inputs
(empty, truncated, garbage, trailing content, single-quoted names, trailing comma, leading zero,
comment, `NaN`, unquoted name); oversized text; a valid full backup still parsing with its values
intact; the legacy top-level array still parsing through the bounded array path; the legacy array
also depth-bounded; and each root type refused by the other's entry point.

**The second suspected defect does not exist.** The task asked whether the import writes rows as it
parses, leaving a half-updated database on a mid-file failure. It does not: the whole document is
parsed into a list, a plan is built, the user confirms, and only then is there a single write, with
replace-mode as one Room transaction. Pre-existing tests already cover this. Recorded as
verified-correct, not a defect.

## 9. What was measured, and what was not

**Not measured — stated explicitly because the assignment forbids claiming otherwise:**

- No performance improvement in this report is a measured result. Defects 8 and 9 in §7 are
  source-level corrections (three syscalls and an `O(R·P)` scan per frame moved behind an existing
  30 Hz throttle). The *cost* is an analytic syscall and allocation count; the *benefit* is not
  quantified. The cheapest objective proof is a `StrictMode.detectDiskReads().penaltyLog()` run
  during a Move-mode session: today a continuous violation stream naming `registrationRevision`,
  after the fix zero. Frame timing needs `dumpsys gfxinfo framestats` on a fixed scripted scenario
  at R = 1/5/20/50 controls on a tripod, before and after, on the same device.
- No registration code ran on a device in this pass. Nothing here establishes field accuracy.
- Defect 4 in §7 is a guard against an exception the covariance path can throw; whether realistic
  anchor-relative inputs can actually drive it there was not determined. The guard is correct
  regardless, since the alternative was a crash.
- Defects 5, 14 and 16 in §7 are reachable only through fragment UI states that the project has no
  harness for: `app/src/androidTest/java` contains no `ui/openinar` tests at all. They are fixed and
  source-reviewed, not test-covered.

## 10. Outstanding defects and known limitations

Found and verified in this pass, **not corrected** — each with why it was left.

### Accepted design properties, documented rather than changed

| Item | Why not changed |
|---|---|
| **Prepared-model frame/epoch compatibility (`placementCompatible`) is not consulted.** | Registration is anchor-relative and frame-agnostic by design: the correction is solved in the anchor's ENU frame, `anchorWorld` cancels, and invalidation is driven by a SHA-256 of the indexed bytes. No AR-placed model carries real frame/epoch provenance today, so enforcing the check would disable the feature rather than make it safer. **Recommendation:** decide which import paths registration is meant to support, then gate on provenance for those. Until then the model side of the registration has no frame or epoch provenance, and a datum or epoch difference is silently absorbed into the reported translation and heading. |
| **Acceptance criteria default to advisory (`enforce = false`).** | A solution failing every quality criterion can be previewed and applied. Changing a survey acceptance policy silently is out of scope for a stabilization pass; the corrupt-record fallback already uses `enforce = true`, so the safe value is spelled in the code. **Owner decision required.** |
| **The seven-day static-site epoch policy is an approximation, not epoch propagation.** | Honestly described in the class KDoc, the rejection message, the acknowledgement, the per-point detail line and the calculation dialog. The day conversion uses 366.0 days/year, so the 7.0-day bound is really ≈6.986 days — conservative (overstates the gap). |
| **The 1 mm renderer agreement tolerance is a numerical consistency threshold**, not a surveying accuracy claim. | Stated in `RegistrationPreview` ("renderer Float rounding allowance, not a survey acceptance tolerance") and in every user-facing string. |
| **Weighted control handling is unreachable from the UI**; every control has weight 1.0, and `restore` rejects anything else. | The UI prints "Weight: 1.000" and the docs carry a weighting disclaimer for a feature that is not wired. Either expose it from the reported accuracies or drop the disclaimers. |

### Outstanding defects requiring further development

| Sev | Origin | Defect |
|---|---|---|
| Medium | B | `RegistrationArchive.capture` and `restore` still run on the main thread (`restore` is up to 10,000 JSON serializations for a 10,000-pair archive). Both read the mutable `SurveyReferenceController`, so moving them off-thread needs its own snapshot rather than passing the live controller — the same discipline defect 18 applied to the solver. The solve itself is now off-thread (§7 defect 18). |
| Low | B | Remaining overlay allocation after §7 defect 19: `projectToScreen` returns a `ScreenProjection`, and each visible endpoint still allocates a `RegistrationOverlay.ScreenPoint`, so a marker costs 2–4 short-lived objects per tick rather than ~8. `CalibrationPoint`'s and `resolve`'s finite checks still build 3-element boxed `List<Double>`, which is library code (`geokit-ar`) and needs the geometry owner. Label overlap with 20+ controls is still unaddressed. |
| Medium | B | **History can retain up to ~800 MiB** in principle: `list()` returns the full parsed `JSONObject` of every record (100 × 8 MiB caps) and the dialog lambda captures them. Should return summaries and load one record by token on demand. |
| Medium | B | **Deleting a survey point leaves its precise control coordinates on disk**, unreachable by any UI (Agent C, privacy). |
| Medium | B | **Temporary survey exports linger in the cache** for at least 24 h, cleaned only lazily. |
| Medium | B | Correspondence **capture ignores occluding models** — no nearest-visible-model test, although the branch has exactly that logic in `modelAtScreen` 490 lines later. A model drawn in front is not consulted, so the ray passes through it. |
| Medium | B | When exact selection is unavailable (6 silent causes: >4 MiB, non-`.glb`, >20k vertices, >30k triangles, unsupported geometry, 5th indexed model) the only feedback is "No exact surface or snap within 25 cm; try again", which is **actively misleading**. The brief's "fail gracefully with a meaningful explanation" is not met. |
| Medium | B | No frame identity ties `pickMatrix` to the snapshot a caller is using; a visible key with no pose this frame keeps its transform indefinitely. |
| Medium | B | Duplicate-correspondence detection uses **exact `Double` equality**, so two SURFACE or EDGE picks a micron apart become two "independent" controls at one physical location. Duplicate *targets* are not rejected at all. |
| Medium | B | `fileBytesCache` is a plain `HashMap` cleared on the main thread while an in-flight preload can hold it on IO. `moveSession.targetId` is read from the GL thread without `@Volatile`. |
| Medium | B | Undo of an applied registration **writes no history event**, so the history keeps showing `applied_session_only` for a correction no longer in effect. The screen's own disclaimer partly covers this. |
| Medium | B | A stale in-flight `preload` can repaint the model at the **original** placement while the dialog still says "Corrected preview" — the user then judges a proposal from a picture of the uncorrected model. Application integrity is not affected (the apply gate refuses), but the visual is wrong. |
| Low-Med | B | Registration, move and undo state live only in fragment fields with **no `onSaveInstanceState`**. Rotation is safe (the activity declares `configChanges`), but `uiMode`, `locale`, `fontScale`, `density` and process death silently destroy the session. |
| Low | B | `archiveRegistration` has no in-flight guard, so repeated taps start concurrent whole-file hashes. |
| Medium | I | Library: `CalibrationDiagnostics.uncertainty` **refits internally** at the default 0.01 m floor, ignoring the caller's 0.10 m policy, so the reported sigma may describe a fit the caller would not accept. Latent, not live. |
| Medium | I | Library: `robustHeading` has no `minBaselineM` parameter, so every IRLS iteration uses the default floor; the app guards only after the fact. |
| Low | I | Library: `ResidualReport.maxSpatialM` is unweighted while the RMS fields are weighted — mixed conventions in one object, inert while all weights are 1.0. |
| Low | I | Library: `PlacedMesh` tests its determinant on a scale-normalised basis, so a strongly anisotropic placement passes and the explicit inverse loses precision. Not reachable from this app. |

### Test-coverage gaps (Agent F, prioritised, mostly not closed)

30 gaps were catalogued. Closed in this pass: hand-derived composition ground truth, negative and
wrapped headings, criteria persistence and corruption, history round trip/capacity/state machine,
locked-yaw refusal, backup parser safety. **Still open and highest-risk:** composition at real site
scale (the branch's own target model is ~156 m from its origin, where the existing `2e-5` absolute
tolerance cannot pass) and with normalisation active (`normalizationScale != 1` is untested
anywhere); archive serialization of the heading/robust/uncertainty branches (~40 % of
`RegistrationArchive` never executes under test, because the fixture has a single fit pair);
renderer freshness gates; CSV formula-injection; diagnostic privacy assertions; overlapping and
occluded geometry selection. Agent F also found `PrecisionAlignmentTest.pivotInvarianceAcrossAngles`
to be **effectively self-confirming** — its algebra cancels against the implementation's own, so it
would pass for either yaw handedness.

## 11. Verification matrix

| Area | Status | Evidence |
|---|---|---|
| Solver-to-renderer composition (`delta_n = Rc·n + t − n`) | **Implemented and verified** | §5: 20,000-case independent Monte Carlo (3.4e-13 m), hand-derived fixture now asserted, four convention links traced |
| Negative / wrapped heading corrections | **Implemented and verified** | new `negativeAndWrappedHeadingsCompose` |
| Translation, heading and Huber robust fits | **Implemented and verified** (library) | source review; library reference tests compare against NumPy/SciPy vectors and a 20,000-realisation Monte Carlo |
| Heading observability refusal | **Implemented and verified** | four degenerate cases refused as typed exceptions |
| Independent check-point exclusion | **Implemented and verified** | role split traced through fit, leave-one-out, covariance and robust paths |
| Robust-estimator covariance safeguard | **Implemented and verified** | OLS covariance never reused; enforced robust fit always fails closed |
| Uncertainty honesty (not physical accuracy) | **Implemented and verified** | every sigma surface carries the exclusion list |
| Model-local coordinate recovery incl. normalisation and scale | **Implemented and verified** (structurally) | one matrix forward and inverse; cancellation is not expressible otherwise |
| Anchor ↔ survey frame identity; drift-freedom | **Implemented and verified** | identity-rotation anchor at the stored coordinate; `anchorWorld` cancels |
| Model fingerprint = prepared indexed bytes, off UI thread | **Implemented and verified** | SHA-256 of indexed bytes on `Dispatchers.Default`; re-hashed before save/restore/apply; no hashing in the frame loop |
| Terrain anchors excluded from stored-height registration | **Implemented and verified** | four independent gates |
| Triangle indexing (strips/fans/index types/node hierarchy) | **Implemented and verified** (library) | non-list primitive modes rejected; accessors range-checked |
| Preview purity (saved placement, session move, undo history) | **Implemented and verified** | every preview write enumerated and shown reverted; toggling is drift-free |
| Single undoable application; axis locks all-or-nothing | **Implemented and verified** | one `record` + one `applySessionMove`; `coupled` nulls the whole correction |
| Stale asynchronous completion rejected | **Implemented and verified** | three gates plus a suspension-free commit block |
| Calibration history event model | **Implemented and verified** | §7 defects 1, 2, 11; state machine documented and tested |
| Interrupted-application recovery | **Implemented and verified** | pending never auto-promotes; `rejected` is a distinct terminal state |
| Acceptance criteria persistence | **Implemented and verified** | §7 defect 3; 8 tests |
| Bounded JSON for archives, history and backups | **Implemented and verified** | §7 defects 6, 7, 10; 13 + 1 tests |
| Coordinate backup parser hardening | **Implemented and verified** | §8, reproduced before fixing |
| No partial database modification on backup import | **Verified (pre-existing)** | single post-confirmation write; replace is one transaction |
| Diagnostic privacy (no survey data in ordinary logs) | **Implemented and verified** (source) | 7 boolean/count fields only, all reset on session start; archives in `noBackupFilesDir`, exports in `cacheDir`, so excluded from cloud backup |
| Per-frame filesystem I/O removed from the frame path | **Implemented, not measured** | §7 defect 8; §9 names the measurement |
| Expensive calculation off the UI thread | **Implemented and verified** | §7 defect 18; snapshot isolation tested, stale results discarded |
| Overlay caching and allocation reduction | **Implemented, not measured** | §7 defect 19; invalidation token applied, per-tick allocations reduced; §9 names the measurement |
| Occlusion-aware correspondence capture | **Not implemented** | §10 |
| Meaningful explanation when exact picking is unavailable | **Partially implemented** | capture now refuses untracked models; the six silent causes still surface one misleading message |
| Weighted controls | **Not implemented** (declared in UI) | §10 |
| Prepared-model frame/epoch gating | **Not implemented, deliberately** | §4, §10 |
| Config-change / process-death survival of a session | **Partially implemented** | rotation safe; `uiMode`/`locale`/`fontScale`/process death lose the session |
| Registration behaviour on device | **Requires physical field testing** | §12 — nothing in this pass ran on hardware |
| Field accuracy against survey control | **Requires physical field testing** | out of scope; still outstanding |

## 12. Physical-device checklists

**No device work was performed in this pass, and no destructive operation was run.** The tablet
retains its field data: nothing was uninstalled, no storage cleared, no instrumentation executed.
`connectedAndroidTest` remains blocked for the documented reason — it uninstalls the app afterwards,
erasing the field data on the only test tablet. Use `install -r` (data kept), a separate test
`applicationId`, or an emulator. ARCore Geospatial tracking is not fully testable in an emulator.

### Outstanding upstream geometry checks (carried forward, still outstanding)

1. Import an ordinary GLB, a legacy-georeferenced GLB, a textured photogrammetry GLB, a previously
   prepared GLB, and a GLB with explicit embedded metadata.
2. Select an AR model when another model overlaps or obscures it (mixed exact/approximate picking).
3. Rotate the tablet during a model import; confirm the staged bundle disappears.
4. Cancel an import before naming; confirm staged files are cleaned up.
5. Confirm prepared-model provenance survives reopening the app.
6. Confirm existing field data remains intact.

### Registration checklist (new)

External GNSS connection over TCP with RTK FIX · stored-height anchor creation (confirm the anchor
is *not* terrain-resolved) · model geometry selection in all four snap modes · behaviour when the
model has no exact pick index (expect the misleading message in §10) · survey control pairing ·
independent check-point pairing · translation registration · heading registration · robust
registration · residual overlay behaviour at 1, 5, 20 and 50 controls incl. label legibility ·
preview toggling, repeated · **capture attempted while Earth tracking is lost** (must now refuse,
§7 defect 5) · tracking loss and recovery mid-preview · anchor rebuild mid-preview · undo and redo
of an applied correction · permanent placement saving as distinct from session application ·
calibration archive creation, export and share · calibration history incl. a deliberately
interrupted application (expect a `verified_pending_application` record that does **not** become
applied after restart) · restoration after app restart · model revision invalidation (re-prepare a
model and confirm correspondences are refused) · memory and frame-rate behaviour with the overlay
on (§9 names the exact commands) · long-duration stability · and finally controlled comparison of a
registered model against independently surveyed ground truth, which is the only thing that can
establish field accuracy.

Keep the three verification levels distinct when reporting results: computational verification
(this report), Android runtime verification (not performed), physical field verification (not
performed).

## 13. Build and test results

*Executed.* Environment: Windows 11 Education (10.0.26200), PowerShell, Gradle 9.6.0 wrapper,
AGP 9.5.1, Kotlin 2.4.21, JDK 21 (JBR) toolchain targeting Java 17 for the libraries. All commands
from the repository root.

```
.\gradlew.bat :app:compileDebugKotlin                                  # at the integration commit
.\gradlew.bat :app:testDebugUnitTest
.\gradlew.bat -p libs test
.\gradlew.bat -p libs updateKotlinAbi
.\gradlew.bat -p libs test checkKotlinAbi --continue
.\gradlew.bat :app:testDebugUnitTest :app:assembleDebug :app:compileDebugAndroidTestKotlin --continue
.\gradlew.bat :app:lintDebug
.\gradlew.bat -p libs publishAllPublicationsToLocalTestRepository
.\gradlew.bat -p libs/consumer-check test
.\gradlew.bat -p libs dokkaGenerate
```

### Baseline at the integration commit `96f71f9b` (before any stabilization change)

| Task | Tests | Passed | Failed | Skipped |
|---|---|---|---|---|
| app unit tests (Robolectric included) | 2,305 | 2,303 | **0** | 2 |
| libraries (all modules + source sets) | 1,797 | 1,792 | **0** | 5 |
| consumer-check | 29 | 29 | **0** | 0 |
| `:app:compileDebugKotlin` | — | **BUILD SUCCESSFUL**, 0 errors, 30 warnings | — | — |

The app baseline of 2,305 is this branch's own number: 2,265 came from the upstream geometry branch
and the precision placement tests add the rest. The 1,797 library figure matches upstream exactly
once all of `geokit-jvm-smoke`'s source sets are counted (`test` 2 + `coreTest` 8 + `modelsTest` 4 =
14); counting only its default `test` task gives 1,785, which is why the per-module table below
lists the task as well as the module.

### Final, after the stabilization changes

| Module / task | Tests | Failures | Skipped |
|---|---|---|---|
| app `testDebugUnitTest` | **2,342** | **0** | 2 |
| geokit-core `test` | 547 | 0 | 0 |
| geokit-gnss `test` | 552 | 0 | 3 |
| geokit-ar `test` | 156 | 0 | 0 |
| geokit-models `test` | 260 | 0 | 1 |
| geokit-receiver-emlid `test` | 268 | 0 | 1 |
| geokit-jvm-smoke `test` / `coreTest` / `modelsTest` | 2 / 8 / 4 | 0 | 0 |
| **libraries total** | **1,797** | **0** | 5 |
| consumer-check `test` | 29 | 0 | 0 |

App tests went from 2,305 to **2,342: +37 new tests, 0 failures**. New files:
`RegistrationHistoryTest` (10), `RegistrationCriteriaStoreTest` (8),
`CoordinateBackupBoundedJsonTest` (11); extended: `RegistrationCompositionTest` (1 → 3),
`PrecisionMoveEditorTest` (2 → 3), `RegistrationCalculationTest` (5 → 8),
`RegistrationOverlayGeometryTest` (2 → 4).

The 7 skipped tests are all pre-existing and unrelated: opt-in performance baselines, two
placeholders, an `@Ignore`d GSV merge test, and `ModelOrphanSweeperTest`'s symbolic-link case (needs
a Windows privilege this account lacks; runs on Linux CI).

| Other check | Result |
|---|---|
| `updateKotlinAbi` / `checkKotlinAbi` | **pass** — geokit-models dump **+10 lines, nothing removed** (the `BoundedJson` promotion; additions only) |
| `assembleDebug` | **pass** — `app-debug.apk`, 73,730,458 bytes |
| `lintDebug` | **pass — 0 errors, 0 fatal** (1,029 warnings, all pre-existing) |
| `compileDebugAndroidTestKotlin` | **pass** |
| local publish / consumer-check / dokka | **pass** / **pass** (29 tests) / **pass** |
| instrumentation tests on device | **not executed** — `connectedAndroidTest` uninstalls the app, which would erase the field data on the only tablet |

## 14. Work by workstream

| Workstream | Outcome |
|---|---|
| Lead | Integrated upstream (clean merge); established the compile and test baseline; independently verified the composition numerically and by convention trace; resolved two conflicting agent findings and rejected one High finding on evidence; applied every fix in §7; owned all 10 build invocations; wrote this report. |
| A — maths/geospatial | 16 findings (2 High, 2 of them later reclassified: one confirmed as the covariance crash, one rejected as a design property). Produced the authoritative composition verdict (**correct**) with a four-link convention trace, and a large verified-correct list for the solver, uncertainty and epoch-policy honesty that saved re-auditing. Also corrected the assignment's premise about collinear controls. |
| B — renderer/identity | 11 app findings + 2 library, plus a full threading map naming the only two unsynchronised shared fields. Established that model-local recovery is structurally correct, that the registration is ARCore-drift-free, and that fingerprints identify the prepared indexed bytes — which is what justified rejecting A's frame-provenance finding. |
| C — persistence/privacy | 14 findings (2 Critical, 4 High). Produced the coordinate-backup hardening plan and, importantly, **corrected the upstream characterisation** of that defect (misleading failure, not a reliable crash) and disproved the suspected partial-database-write second defect. |
| D — preview/lifecycle | 9 findings, plus a 20-row lifecycle matrix and an enumeration proving preview purity for saved placement, session move and undo history. Confirmed the in-flight guard, the three-gate stale-completion rejection and single-operation undo/redo are genuinely correct. |
| E — performance | Analytic UI-thread and overlay-waste tables with per-frame operation and allocation counts, a complete cache-invalidation token design, and a measurement protocol with exact commands. Correctly refused to claim any measured improvement. Found the per-frame `stat` defect independently of B. |
| F — test coverage | Verdict table over all 13 existing test files, 30 prioritised gaps, a hand-derived ground-truth fixture (now a test), property invariants, and the finding that one existing test is self-confirming. Established that the library math is strongly covered and the app-side risk is all at the seam. |

## 15. Definition of completion

| Required | Status |
|---|---|
| Upstream geometry stabilization integrated | **Done** — clean merge, `96f71f9b`; all eight corrections preserved, one extended |
| Compilation blockers resolved | **None existed** — the branch compiled at the integration commit |
| All available relevant tests executed | **Done** — 2,337 app + 1,797 library + 29 consumer, 0 failures |
| Mathematical correctness independently assessed | **Done** — §5, including an independent 20,000-case check |
| Renderer composition verified | **Done** — §5, four convention links plus hand-derived ground truth |
| Persistence and history failures addressed | **Done** — §7 defects 1, 2, 10, 11 |
| Preview lifecycle and stale-state handling stabilized | **Partly** — purity and stale-completion rejection verified correct and left intact; defects 14 and 16 fixed; the stale-`preload` repaint and the undo history event remain open (§10) |
| Expensive computation moved off the UI thread | **Done for the solver** — snapshot on Main, solve on `Dispatchers.Default`, revalidate before publishing (§7 defect 18). The archive build and `restore` remain on Main (§10). |
| Overlay performance reviewed and improved | **Done** — per-frame syscalls removed from the gate, colour lookups and label formatting out of `onDraw`, and the metric-geometry cache implemented behind an explicit invalidation token (§7 defects 8, 19). Not measured (§9). |
| Deferred coordinate backup JSON vulnerability addressed | **Done** — §8, reproduced before fixing |
| Parallel workstreams integrated and reviewed | **Done** — every applied change reviewed by the lead; two findings corrected, one rejected (§4) |
| Remaining physical-device requirements documented | **Done** — §12 |
| Final verification report committed | **This document** |
| Branch pushed without merging into main | **Done** — see §16 |

## 16. Merge-readiness recommendation

**Not ready to merge. Ready to advance to controlled physical field testing on a non-destructive
installation.**

What is established: the registration mathematics is sound, and the one error that would have made
the whole feature quietly wrong — the composition lever arm — is demonstrably correct by three
independent routes rather than by its own tests. Check points are rigorously excluded from every
fit. The robust-estimator covariance safeguard is intact and fails closed. Model identity is a
content hash of the exact rendered bytes, and the apply path re-verifies it. Survey coordinates are
structurally excluded from cloud backup, and ordinary diagnostics carry only counts. Every executed
check passes with zero failures, and the two Critical and five High defects found in this pass are
corrected with regression coverage.

What keeps it from merge-ready, in order:

1. **No code in this feature has ever run on a device.** Every result here is computational. The
   §12 checklist is the gate, and three items on it are specifically likely to find something: the
   undetermined question of whether Filament's asset space and `GlbMeshReader`'s flattened authored
   space agree for a model with a non-identity node transform (if they diverge, every resolved
   source point is wrong by that transform and the runtime verification would *not* catch it,
   because both sides share the same shifted resolution); the misleading message when exact picking
   is unavailable; and occlusion-unaware capture.
2. **Acceptance criteria default to advisory.** A solution failing every quality criterion can be
   applied. That is an owner decision, not something a stabilization pass should flip silently, but
   it should be decided before field use.
3. **None of the performance work has been measured.** The solve is now off the UI thread and the
   overlay caches its metric geometry, but no timing, frame-time or allocation figure was taken, so
   the benefit is unquantified. The protocol in §9 should be run once on the tablet — it is also the
   cheapest way to catch a regression in the new revalidation path, since a token that compares
   unequal every tick would silently restore the old cost.
4. **Weighted control handling is declared in the UI but not wired.** Either expose it or remove
   the disclaimers, so the UI does not describe a capability that does not exist.
5. **Model-side frame and epoch provenance is not checked at all** (§4, §10), by a deliberate
   design choice that should be confirmed by the owner rather than inherited by default.

No merge blocker exists in the code. Nothing in this report establishes field accuracy, and no
claim of measured performance improvement is made anywhere in it.
