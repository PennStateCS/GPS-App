# geokit-ar

`io.github.pennstatecs.geokit:geokit-ar` · version `GEOKIT_VERSION` (0.1.0-SNAPSHOT) · package `io.github.pennstatecs.geokit.ar` · Gradle project `:geokit-ar` in `libs/geokit-ar`. Part of the [geokit](../README.md) libraries. Depends on [`:geokit-core`](../geokit-core/README.md).

Android-free maths for placing surveyed models and points in AR: the frame conventions, the model
placement types and transform, touch-gesture maths for moving a model, screen projection, the
AR-vs-GNSS offset and floor selection. Plain Kotlin/JVM with `explicitApi()`: no Android, ARCore,
Filament, Room or Hilt types. The app's ARCore/Filament code (`app.surrealar.ui.openinar`) feeds it
plain numbers and float arrays and applies the results.

| Package | Contents |
|---|---|
| `.frame` | `ArFrames`: East-Up-South ⇄ ENU (`anchorToEnu`, `enuToAnchor`, `worldDirToAnchor`, `worldDeltaToEnu`), column-major `transformPoint` / `multiplyMV` / `multiplyMM` / `identity`, NDC ⇄ screen pixels |
| `.model` | `Vec3`, `ModelPlacementOrigin` (stored tokens), `PlacementOffsets`, `ModelBounds` (`anchorPoint`, `resolveOffsets`), `ModelPlacement` + `ModelMove`, `ModelCorrectionMatrix.base`, `ModelTransform` (`NORMALIZE_HALF_EXTENT_M`, `normalizationScale`, `nudge`, `compose`, `toLocal`) |
| `.gesture` | `ArMoveMath` (screen ray to ground plane, world delta / view nudge to east-north-up, twist to yaw, vertical drag to metres) |
| `.projection` | `projectToScreen`, `ScreenProjection`; `screenEdgePoint` / `ScreenEdgePoint` (off-screen indicator: centre ray clipped to the margin-inset viewport, plus direction in degrees, 0 = right, 90 = down; null instead of NaN for an empty viewport, non-finite point, invalid margin or a point at the centre) |
| `.accuracy` | `ArGnssOffset.compute` (WGS84 geodesic north/east offset from the GNSS fix to ARCore's camera, bearing, camera-height difference), `ArPlacementError.expectedErrorM` (h + d·tan yaw: a rough estimate from ARCore's own accuracies, not a worst case or a measurement; null outside 0° ≤ yaw < 90° or for a negative horizontal accuracy), `LocalizationAccuracy` (threshold-free: `isValid` = finite and ≥ 0, `meets(accuracy, limit)`, `isMaterialImprovement(before, after, maxRatio, minImprovement)`; NaN, infinite or negative estimates never pass or count as an improvement) |
| `.ground` | `GroundSurface`, `MainFloor.choose` (lowest large detected surface) |

## Frame conventions

- **ARCore world**: metres, right-handed, +Y up against gravity; horizontal axes arbitrary per session.
- **Geospatial anchor frame**: anchors are created with an identity rotation, so the frame is
  **East-Up-South** — east = +X, up = +Y, **north = −Z**. `ArFrames.enuToAnchor` / `anchorToEnu` are
  the only place this sign flip lives; the gesture maths and the renderer's move shift go through it
  (`ModelTransform.nudge` keeps the renderer's exact `nudge.z − moveNorthM`).
- **glTF model frame**: metres, +Y up, +Z treated as north. The base correction
  `R(180°Y) · S(effScale) · T(−anchorPoint)` puts model +Z on anchor −Z (north) and model −X on +X (east).
- **Full correction** (`ModelTransform.compose`):
  `T(nudge) · Ry(yaw) · Rx(pitch) · Rz(roll) · base`, then `world = anchorWorld · correction`.
  Yaw is counter-clockwise seen from above. `compose` follows `android.opengl.Matrix`
  `setRotateM` / `rotateM` / `translateM` / `multiplyMM` operation by operation; the app's
  `ModelTransformGoldenTest` (Robolectric) checks it against the real Android sequence.
- **Matrices**: column-major `FloatArray(16)` (element row r, column c at `m[c*4 + r]`; translation in
  `m[12..14]`), as ARCore and OpenGL give them.
- **Screen**: pixels, origin top-left, y down. NDC: x right, y up, −1..1.

## Float vs Double

Render-side maths (matrices, model placement, gestures, projection) is `Float`, because ARCore poses,
Filament transforms and the stored placement values the renderer applies are `Float`. Geodetic maths
(`ArGnssOffset`, `ArPlacementError`) is `Double`, like geokit-core. Code moved here kept its types and
float expressions exactly, so the app renders the same numbers as before; do not widen or narrow types
when changing it.

## How the app uses it

- `ArFilamentRenderer` builds `ModelBounds` from Filament's bounding box, splits offsets with
  `resolveOffsets`, and sets each model's correction from `ModelCorrectionMatrix.base` +
  `ModelTransform.compose`.
- `OpenInARFragment` keeps a session `ModelMove` per point and uses `ArMoveMath` for drag/twist/nudge;
  `projectToScreen` places labels and `screenEdgePoint` places off-screen arrows (the app keeps the drawing, sizes, colours and visibility rules); `ArPlacementError` feeds the anchor-gate log.
- `GeoAnchorGate`, `ArGnssGate`, `ArViewQuality` and `ArVsGnss` (app) keep every threshold, profile, timeout and
  quality level, and use `LocalizationAccuracy` so an invalid ARCore or receiver accuracy can never localize,
  pass the gate, re-anchor or read as good.
- `ArVsGnss` (app) wraps `ArGnssOffset` with ARCore's accuracy and the GOOD/FAIR/POOR grade;
  `GroundSnapper` (app) reads ARCore planes and picks the floor with `MainFloor`.
- `ModelPlacement.resolve(coordinate, model)` is an app extension on `ModelPlacement.Companion`, because
  it reads Room entities.
- Model readiness uses `ModelTransform.verticalExtent` (the renderer's corner transform in Double; a parity test
  ties it to `compose`) and includes the saved "move up"; the readiness preview (`ArPlacementPreview`) calls
  `ModelTransform.toLocal` with the renderer's `ModelTransform.nudge` (saved moves included) and `normalizationScale`.
  All three resolve stored values through one app resolver (`PlacementResolution`); `PlacementParityTest` checks that
  the preview inverts exactly what the renderer composes.
- `GroundSnapper` steadies floor heights with `GroundHeightHysteresis` (`.ground`): a deadband plus a count of
  consecutive **updates** (not time) — the app passes 3 cm and 15 frames (~0.5 s at 30 fps).

Policy, thresholds and UI (anchor gate profiles, GNSS gate, altitude policy, view quality, lighting,
depth occlusion, grades) stay in the app.

Tests: `..\gradlew.bat :geokit-ar:test` from `libs/` (no Android), or `.\gradlew.bat :libs:geokit-ar:test` from the repository root.

## Future: control-point alignment

Not implemented; the design decisions (frames, model, numerics, quality, ownership) are in
[ARCHITECTURE.md](../ARCHITECTURE.md#future-control-point-calibration-design-note-not-implemented). In short: a
yaw + translation rigid fit (scale fixed unless shown necessary) in `Double`, at least three control points so
residuals exist, independent checkpoints for verification, and a site-ENU ⇄ ARCore-world convention next to
`ArFrames`.


### Control-point calibration

`ControlPointCalibration.fitTranslation` and `fitHeading` fit weighted, scale-preserving ENU-to-ENU transforms. Heading is positive clockwise from north. Supply points in compatible local metre frames, not raw latitude/longitude or ARCore XYZ. `evaluate` computes independent check-point residuals without refitting. Fit residuals are not field accuracy. No scale, tilt, datum conversion, outlier removal or live AR integration is performed.


### Advanced calibration diagnostics

`CalibrationDiagnostics.uncertainty` returns linearized translation/heading parameter covariance under independent isotropic target errors and exact source controls. Use `propagated` for parameter-only prediction uncertainty, or `propagatedWithIndependentPoint` for independent source uncertainty. Relative weights require redundant observations; absolute weights mean inverse variance. `geometry`, `leaveOneOut`, and `robustHeading` provide spread diagnostics, held-out predictions, and Huber reweighting with explicit convergence and multipliers. None establish field accuracy. `RigidCalibration.fit` uses weighted Horn quaternion alignment for full 3D proper rotation and translation; non-collinear controls required, scale unchanged. No parameter covariance for full 3D rigid fits yet.
