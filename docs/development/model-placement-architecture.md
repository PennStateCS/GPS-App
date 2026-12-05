# Model Placement Architecture (canonical placement)

How a model's placement on a surveyed point is represented, stored, read, written and migrated, after
Phase 2 Milestone B5. This is the reference for anyone touching the save/edit/render paths or the Room
schema around model placement. It describes the code as it stands on
`feature/ar-phase2-advanced-placement-integration`; the milestone narrative lives in
[ar-phase2-advanced-placement-integration-report.md](ar-phase2-advanced-placement-integration-report.md).

> **Off-limits reminder.** The coordinate capture workflow, GNSS math and AR rendering are field-tested
> and precision-critical (see `CLAUDE.md`). Placement storage and the save/edit paths described here were
> changed under the Phase 2 scoped approval; the renderer composition itself (`ModelTransform`, pinned by
> `ModelTransformGoldenTest`) is unchanged and is not re-opened by this document.

---

## 1. The one representation: `CanonicalPlacement`

A model's **adjustment** — how the operator oriented, scaled and nudged the model relative to its
geospatial anchor — is one value:

- a **proper 3D rotation**, stored as a GeoKit unit quaternion `Rotation3` (scalar-first `(w, x, y, z)`,
  canonical non-negative `w`);
- a **uniform positive scale**;
- a **translation** in the anchor **East-Up-South (EUS)** frame (`east = +X`, `up = +Y`, `north = −Z`).

There is no app-side quaternion/matrix math: rotation is built and read only through GeoKit
(`Rotation3.fromEuler` / `toEuler`, via `AuthoritativePlacement`). Euler angles (yaw/pitch/roll degrees)
exist only for display and operator input — they are never the stored source of truth and are never
accumulated.

Only the *adjustment* is canonical. The **anchoring metadata** — `modelPlacementOrigin`,
`modelOriginOffset{X,Y,Z}M`, `modelVerticalOffsetM` — is retained per-coordinate and resolved at render
time; it is written directly on the row, not through the canonical helpers.

## 2. Durable storage: eight columns on `coordinates`

Since **DB v18** the adjustment is stored in eight nullable `REAL` columns:

| Column | Meaning |
|---|---|
| `modelQuatW`, `modelQuatX`, `modelQuatY`, `modelQuatZ` | unit quaternion (scalar-first) |
| `modelAdjScale` | uniform positive scale |
| `modelAdjEusXM`, `modelAdjEusYM`, `modelAdjEusZM` | EUS translation, metres |

**DB v19** dropped the seven superseded scalar columns (`modelScale`, `modelYawDeg`, `modelPitchDeg`,
`modelRollDeg`, `modelMoveEastM`, `modelMoveNorthM`, `modelMoveUpM`). The eight canonical columns are now
the **sole** durable placement authority. All eight are written together or all left NULL; there is no
partial-write path in normal operation (see §5).

## 3. Reading: `ColumnState`

The eight columns are classified before use, never read field-by-field:

`CanonicalPlacement.readColumns(w, x, y, z, scale, eusX, eusY, eusZ)` → `ColumnState`:

- **`Present`** — all eight written and valid → carries the reconstructed `placement`.
- **`Absent`** — all eight NULL → no placement was ever written (a model-default pose is used instead).
- **`Incomplete`** — some written, some NULL (a *torn* record, e.g. an interrupted legacy write).
- **`Invalid`** — all eight present but not a usable placement (e.g. non-positive or non-finite scale,
  non-unit quaternion).

`Coordinate.currentCanonicalPlacement()` returns the placement only for `Present`, else `null`. A torn or
invalid record is **never** silently reinterpreted as a placement — it is surfaced (§5, §6).

## 4. Resolution for display / render

`Coordinate.resolveDisplayPlacement(model)` produces the GeoKit `ModelPlacement` the renderer and the
coordinate-detail UI consume: the adjustment from the canonical columns (when `Present`), plus the
anchoring metadata from the retained columns and the model defaults. A coordinate with **no** canonical
placement yields the model-default pose; a **torn/invalid** record also falls back to the model default
*for display* while the renderer's own readiness path surfaces the fault — display never blocks on a
corrupt record, but a corrupt record is never promoted into a durable write (§5).

## 5. Writing (§7 write-path integrity)

Every durable write of a model-linked coordinate goes through the helpers in
`ui/openinar/placement/CanonicalPlacementWrite.kt` and resolves a **write base** first:

`Coordinate.canonicalWriteBase { absentDefault }` → `CanonicalWriteBase`:

- `Present` → **`Usable`** with the stored placement (authoritative);
- `Absent` → **`Usable`** with the caller's explicit `absentDefault` (model default or identity) — the one
  legitimate default-initialisation path;
- `Incomplete` / `Invalid` → **`Rejected(reason)`**.

A `Rejected` base is never resolved to a default. This closes a data-integrity hazard: before §7 a torn or
invalid record was silently replaced by a model default or identity, which both manufactured a
valid-looking pose *and* discarded the record's unreadable EUS translation. Now every write path refuses:

| Path | On `Rejected` |
|---|---|
| `withCanonicalAdjustment(...)` (absolute orientation/scale edit) | returns `null`; `EditCoordinateDialogFragment` shows a reset/reassign message and does not save |
| `OpenInARViewModel.saveJournaledMove` | fails the save with an operator-facing message |
| `SaveModelMoveUseCase.baseCanonicalOf` | throws `IllegalStateException` (surfaces as a failed guarded save) |
| `ModelReadinessRepository` ROTATE_UP_AXIS fix | skips the corrupt record; `DataHealthChecker` surfaces it |

An absolute edit **preserves** the existing EUS translation (orientation/scale change where the model
points, never where the operator placed it). Assignment (`withCanonicalFromModelDefault`) freezes the
model's *current* default pose, so a later edit of the shared model default cannot shift an already-placed
model. Unlinking (`withPlacementCleared`) nulls all eight canonical columns and the anchoring metadata.

### 5.1 The durable transaction (§8)

The only persistence path for an AR move is one guarded transaction:
`CoordinateRepository.commitPlacementInGeneration(operationId, coordinateId, generation, transform)`
(`SaveModelMoveUseCase.saveJournaled`). Its payload is already the **complete** canonical placement — the
move is composed onto the authoritative base and all eight canonical columns are written together with
`updatedAt`, inside the same transaction that writes the durable operation receipt and binds it to the
registration generation. There is no scalar mirror to keep in step (the scalar columns are gone as of
v19), so the transaction payload is complete by construction. A stale expected row is refused; replay of a
committed operation returns its receipt without re-applying the move.

## 6. Migration (`MIGRATION_17_18`, `MIGRATION_18_19`)

- **v17 → v18** adds the eight canonical columns and **freezes** each existing model-linked scalar
  placement into them: `PlacementResolution.resolve(scalars, model defaults) → CanonicalPlacement.fromResolved`.
  The freeze JOINs `coordinates` to `models`, so it reaches only rows whose model still exists.
- **v18 → v19** drops the seven scalar columns by table rebuild (minSdk 24 has no `ALTER TABLE … DROP
  COLUMN`): create the exported v19 table, copy every retained column verbatim, drop, rename, recreate the
  six indices. No survey field (lat/lon/alt or any quality field) is read or written. Before the rebuild it
  re-runs the same freeze defensively.

### 6.1 §6 fail-safe guard

`MIGRATION_18_19` records every row the freeze step **attempted** (model exists → the JOIN reached it) and,
before the destructive rebuild, verifies each was actually frozen. A reached row that produced no canonical
columns means its conversion failed; dropping the scalar columns would then erase a placement that could
have been preserved, so the migration **throws** — Room rolls the whole transaction back and the v18
database (schema + data) is left intact. No default is ever substituted (that would reinterpret, not
preserve).

`PlacementResolution.resolve → CanonicalPlacement.of` is **total** (scale clamped to a positive finite
value, every angle/offset sanitised to finite), so this guard never fires for today's code — it is the
structural net against a future change that makes conversion non-total.

Rows whose `modelId` no longer resolves to a model are **deliberately not guarded**: the freeze JOIN never
reaches them, and the established contract drops their inert scalar placement, because there is no model to
render. This matches `MIGRATION_17_18` and is pinned by the v19 byte-identity migration test; guarding
these rows would abort upgrades for existing field databases that contain a dangling `modelId`.

## 7. Tests pinning this architecture

| Test | Pins |
|---|---|
| `CanonicalPlacementWriteTest` (app) | assignment freeze, absolute edit, translation preservation, torn/invalid **rejection**, clear/same-placement |
| `MigrationsRobolectricTest` (app, Robolectric real SQLite) | the whole v2→v19 chain; v19 byte-identity of retained columns + scalar-column drop; §6 freeze-preserves-convertible and dangling-model-migrates-without-abort |
| `MigrationTest` (app, instrumented on-device) | the migration chain on real Android SQLite |
| `ModelTransformGoldenTest`, `CoordinateConverterGoldenTest` (app) | renderer composition and coordinate conversion unchanged (bit-for-bit) |

## 8. Invariants (do not break)

1. The eight canonical columns are the sole durable placement authority; write all eight or none.
2. Rotation is a GeoKit `Rotation3` quaternion; Euler degrees are display/input only, never stored or
   accumulated.
3. A torn/invalid stored record is surfaced, never silently resolved into a durable write.
4. Migration never substitutes a default for an unconvertible-but-meaningful placement; it aborts and
   preserves instead.
5. No survey field is read or written by a placement migration.
6. EUS frame is `east = +X, up = +Y, north = −Z`; the anchor EUS⇄ENU flip lives only in `ArFrames`.
