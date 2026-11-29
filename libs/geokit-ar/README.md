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

## Control-point calibration (`.calibration`)

SurReal AR uses the library calibration and registration maths; nothing here changes live placement directly. The remaining app design
(site ENU ⇄ ARCore world, capture, persistence) is in
[ARCHITECTURE.md](../ARCHITECTURE.md#control-point-calibration-design-note).

**Conventions.** `CalibrationPoint` is east, north, up in metres in a caller-defined local frame; source and target must
already share ENU ordering, metres and compatible vertical references (no latitude/longitude, no ARCore XYZ, no datum
conversion). Residuals are **target − transformed source**.
- `HeadingTransform`: target_EN = R(h)·source_EN + t, target_U = source_U + t_U, R(h) = [[cos h, sin h], [−sin h, cos h]];
  heading h is positive **clockwise from north** (north rotates toward east); equivalent angles give the same transform.
  Scale is preserved.
- `RigidTransform3D`: target = R·source + t, R row-major, orthonormal, det +1 (no reflection, no scale).

**Weights** are positive *relative* reliability weights (never inferred from RTK status); results do not depend on a
common scale. `CalibrationDiagnostics.uncertainty(…, absoluteWeights = true)` instead reads them as inverse variances
per target coordinate.

**Fits.** `fitTranslation` = exact weighted centroid difference. `fitHeading` = weighted planar Procrustes (closed form,
equal to the SVD solution), vertical translation from the weighted means. `RigidCalibration.fit` = weighted Horn
quaternion alignment followed by a Gauss–Newton polish of the rotation (Horn's eigenproblem squares the conditioning of
weakly observed axes). Centroids are accumulated relative to the first control, so UTM / ECEF magnitudes cost no
precision beyond the coordinates' own ulp.

**Minimum geometry** — failures throw `InsufficientControlGeometryException` (a subclass of `IllegalArgumentException`;
other invalid input and arithmetic overflow stay plain `IllegalArgumentException`):
- translation: one control; heading: two controls whose weighted RMS horizontal radius is ≥ `minBaselineM` (default
  1 cm) in both frames. This is a weighted measure: a control with a negligible relative weight adds little (1 : 1e-12
  at 100 m → 0.1 mm). "Insufficient spread" is reported separately from "unobservable" (zero weighted cross-covariance,
  e.g. a target mirroring a symmetric source);
- rigid: three controls, not coincident, not collinear in the *weighted* geometry (second principal spread ≥ 1e-10 of the
  first, so a negligible-weight control cannot rescue a line), and an unambiguous optimum. Planar non-collinear controls
  are sufficient.

**Residual statistics** (`ResidualReport`): per-control east/north/up, horizontal and spatial magnitudes in input order
with ids preserved; weighted RMS = √(Σ wᵢ xᵢ² / Σ wᵢ) (horizontal, vertical, spatial); unweighted maximum spatial
residual. Non-finite results are rejected. Lists are unmodifiable copies, arrays defensive copies.
Distinguish: *in-sample residuals* (`fitResiduals`, optimistic), *held-out residuals* (`leaveOneOut`: each control
predicted by a fit without it), *independent check points* (`evaluate` on controls never used in the fit — the only
independent verification), *measurement uncertainty* (`uncertainty`, a model) and *absolute surveying accuracy* (needs
field checks against independent control; none of these establish it).

**Parameter covariance** (`CalibrationUncertainty`): order E, N, U[, heading radians]. Assumes exact source controls,
independent isotropic target errors per control and the supplied weights; first-order (Gauss–Newton at the optimum).
Absolute weights: (Aᵀ W A)⁻¹. Relative weights: σ̂₀² (Aᵀ W A)⁻¹ with σ̂₀² = Σ wᵢ |rᵢ|² / (3n − p); null without
redundancy (one control for translation). `parameterCovariance()` uses the public parameterisation (translation at the
source origin); internally the fit is parameterised at the weighted source `centroid`
(`centredParameterCovariance()`), transformed back exactly. Far from the origin (UTM / ECEF) the origin translation is
almost perfectly correlated with the heading and its joint 4-D confidence region is unreliable at first order (Monte
Carlo: 35 % coverage of a nominal 95 % region at 4.4e6 m); use the centred covariance or `propagated`.

**Prediction uncertainty**: `propagated(point)` = J C Jᵀ (parameter-only, conditional, first order);
`propagatedWithIndependentPoint` adds R S Rᵀ for an *independent* source-point covariance S — never for one of the fit's
own controls. Uncertainty grows with distance from the controls in directions the heading affects, but is not
monotonic in every direction from every origin. Extrapolation far beyond the network, weak geometry or large noise
makes the first-order result optimistic (Monte Carlo: a 0.4 m network predicting 30 m away covered 32 % of a nominal
95 % region).

**Robust fitting** (`robustHeading`): Huber IRLS on each control's spatial residual norm with a caller cutoff (metres).
Multipliers min(1, cutoff/|r|) (floored so they cannot underflow), original weights untouched, all controls reported,
nothing deleted; converges when multipliers change < 1e-8. Started from least squares, so it can miss high-leverage
outliers or stop at a local optimum; a downweighted geometry that cannot determine the heading throws. Multipliers
below one mark candidates for investigation, not proven outliers.

**Geometry** (`geometry`): weighted centroid, RMS radius, principal RMS spreads (summed from projections, so nearly
collinear networks keep their minor spread), minor/major ratio. Descriptive only: no universal threshold, and not the
observability of every model (two separated controls determine a heading).

**Full 3-D rigid uncertainty** (`RigidCalibrationDiagnostics.uncertainty(points, absoluteWeights)` →
`RigidCalibrationUncertainty`; Java: static `RigidCalibrationDiagnostics.uncertainty`, getters):
- six parameters: translation and a **rotation vector δθ (radians) with a left-multiplicative, target-frame
  perturbation** R = exp([δθ]×) R̂ — the convention of the fit's Gauss–Newton polish, the covariance and prediction;
- centred at the weighted source `centroid` c: bᵢ = R(aᵢ − c) + s, Jacobian [I | −[R̂(aᵢ − c)]×];
  `centredParameterCovariance()` = 6×6 of (s, δθ); `parameterCovariance()` = 6×6 of (t at the source origin, δθ) via
  dt = ds + [R̂c]× δθ, cross terms kept. Units: m² (translation), rad² (rotation), m·rad (cross);
- slices: `centroidTranslationCovariance()`, `rotationCovarianceRad2()`, `rotationSigmaRad()`,
  `translationRotationCovariance()`; `degreesOfFreedom` = 3n − 6;
- `propagated(point)` (centred Jacobian, stable at UTM / ECEF magnitudes) and `propagatedWithIndependentPoint`
  (adds R̂ S R̂ᵀ; never for the fit's own controls), returning `CartesianCovariance` for the confidence ellipse /
  ellipsoid APIs;
- `observability` (target frame) and `RigidCalibrationDiagnostics.rotationObservability(points)` (source frame, no fit):
  eigenvalues of the weighted rotational information tensor T = Σ wᵢ(|qᵢ|²I − qᵢqᵢᵀ)/Σwᵢ (m², mean squared lever arm),
  strongest / weakest axis (null when the eigenvalue is repeated within 1e-9 of the largest), weakest lever arm,
  λmin/λmax and a numerical `rankDeficient` flag (λmin ≤ 1e-12 λmax). No surveying threshold is implied.
- Same assumptions and limits as the heading uncertainty (exact source controls, independent isotropic target errors,
  first order); a design whose rotation is unobservable throws `InsufficientControlGeometryException`.

**Not implemented:** scale, tilt or datum fitting; live AR integration (nothing applies a calibration to models or
persisted data).

### Verified numerical accuracy

Independent NumPy 2.5.5 / SciPy 1.18.1 references (`tools/calibration/gen_calibration_vectors.py`, seed 20261129,
105 fixture cases, byte-reproducible) replayed by the `*ReferenceTest`, `CalibrationMonteCarloTest` and
`CalibrationPropertyTest` classes. Synthetic numerical agreement only — not field accuracy.

| What | Reference | Largest difference observed | Tolerance basis |
|---|---|---|---|
| Translation fits (incl. UTM / ECEF offsets, 1e12 : 1 weights) | exact rational centroids | 1.8e-15 m (0.25 ulp) | 8 ulp(M) |
| Heading fits (±180°, 1e-6°, collinear, clustered, km networks, offsets, mirrored target) | weighted SVD Procrustes | 2.8e-14° heading; 2.3e-10 m translation at 4.4e6 m | 64 ulp(M) / spread; translation co-varies with heading × M |
| Rigid fits (axes, near / exactly 180°, random quaternions, planar, 3-point, nearly collinear, mirrored, weights) | weighted Kabsch, det +1 | ‖ΔR‖ 4.3e-11 (nearly collinear), ≤ 3e-15 otherwise | 256 ulp(M) / weakest-axis spread |
| Residual statistics | NumPy | ≤ 64 ulp(M) | 64 ulp(M) |
| Parameter covariance (absolute / relative) | (Aᵀ W A)⁻¹ by SciPy QR | 5.9e-16 of max entry | 1e-13·κ |
| Prediction covariance (incl. rotated source covariance) | J C Jᵀ (+ R S Rᵀ) | 8.5e-16 of max variance | 1e-12·κ |
| Leave-one-out | independent refits | 1.8e-14 m | 1e-9·(1 + M) |
| Geometry (incl. nearly collinear) | NumPy eigh; 60-digit decimal | minor spread 3.6e-15 m | 256 ulp(M) |
| Robust heading | SciPy BFGS + Nelder–Mead on Σ wᵢ ρ(|rᵢ|) | objective 1.3e-13 relative; heading 6.3e-9° | optimiser tolerance |
| Linearised covariance vs Monte Carlo (20 000 refits; good / unequal-noise geometry) | empirical | variances within 2 %, coverage 0.950 | 5 sampling standard errors |
| Rigid 6-parameter covariance (centred), 12 designs incl. 180°, planar, nearly collinear, UTM / ECEF, negligible weight | Kabsch fit + SciPy QR on a Jacobian differentiated through `scipy.spatial.transform.Rotation` | 5.3e-13 of √(CᵢᵢCⱼⱼ) | 1e-15·κ² + 1e-10 |
| Rigid prediction covariance | J C Jᵀ (+ R S Rᵀ) | 1.1e-13 (1.0e-7 nearly collinear: R̂ vs Kabsch ×spread / weak lever arm) | as left + R̂ sensitivity |
| Rotational information eigenvalues / axes | numpy eigh | 2.8e-15 of λmax; axes up to sign, Rayleigh check when nearly repeated | 1e-12 λmax |
| Rigid Monte Carlo (10 000 Kabsch refits: 3-D, planar unequal noise, UTM offset) | empirical | variances within 2.5 %, correlations within 5 SE, 6-D and point coverage 0.951–0.952 | 5 sampling standard errors |


### Application registration and inspection APIs

`RegistrationAssessment.calculate` combines translation/heading fits, independent checks and
`RegistrationQuality` diagnostics; the caller chooses criteria and the heading-radius floor.
`ModelSurveyTransform` maps authored XYZ through an immutable placement into survey ENU; the caller
must establish compatible datum/epoch/height provenance. `PrecisionAlignment` and
`RegistrationComposition` return moves without applying them. `ResidualComparison` compares signed
vectors by control ID; `PlacementInspection` reports bounding-box contact and height, not volume.
