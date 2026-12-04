# GeoKit frames, transforms and conventions

This page collects the coordinate frames and mathematical conventions used by GeoKit. It covers the existing ones
(`ArFrames`, `LocalEnu`, the projections) and the ones added on `feature/geokit-forward-development`. When code and this
page disagree, the KDoc in the code is authoritative; please fix this page.

## Frames

```mermaid
flowchart LR
    GEO["Geodetic<br/>lat, lon (deg), h (m, ellipsoidal)"]
    ECEF["ECEF<br/>X, Y, Z (m)"]
    ENU["Local ENU<br/>east, north, up (m)<br/>about a fixed origin"]
    GRID["Projected grid<br/>easting, northing (m)<br/>SPCS / UTM"]
    GROUND["Site ground<br/>grid scaled about a project origin<br/>(engineering, not a CRS)"]
    EUS["AR anchor frame<br/>East-Up-South (m)<br/>north = −Z"]
    WORLD["ARCore world<br/>+Y up, horizontal axes arbitrary"]
    MODEL["glTF model<br/>+Y up, +Z treated as north"]

    GEO -- "Ellipsoid.toEcef / fromEcef" --> ECEF
    ECEF -- "LocalEnu (rotation at origin)" --> ENU
    GEO -- "SpcsProjection.forward / inverse" --> GRID
    GRID -- "GridGroundScale.toGround / toGrid" --> GROUND
    ENU -- "ArFrames.enuToAnchor / anchorToEnu" --> EUS
    EUS -- "anchor pose (ARCore)" --> WORLD
    MODEL -- "base correction R(180° about Y) · placement" --> EUS
```

| Frame | Axes and units | Where defined |
|---|---|---|
| Geodetic | latitude, longitude in degrees; ellipsoidal height in metres | `GeodeticPosition`, `Ellipsoid` |
| ECEF | right-handed, metres, geocentric | `Ellipsoid.toEcef` |
| Local ENU | east, north, up in metres about a fixed origin | `LocalEnu` |
| Projected grid | easting, northing in metres; grid north differs from true north by the convergence γ | `SpcsProjection`, `Utm` |
| Site ground | grid coordinates scaled about a project origin by 1 / combined factor | `GridGroundScale` |
| AR anchor (EUS) | east = +X, up = +Y, north = −Z, metres | `ArFrames` |
| ARCore world | metres, +Y up, horizontal axes arbitrary per session | `ArFrames` |
| glTF model | metres, +Y up; the app treats +Z as north | `ArFrames` |

## Rotations and transforms

| Convention | Choice |
|---|---|
| Handedness | Right-handed everywhere |
| Rotation sense | Active: `apply(v)` rotates the vector. Positive angles follow the right-hand rule (+90° about +Z takes +X to +Y). |
| Vectors | Column vectors: `v' = R·v` |
| Quaternion storage | (w, x, y, z), unit length, canonical w ≥ 0 |
| Composition | `(a * b).apply(v) == a.apply(b.apply(v))`: the right operand applies first |
| Matrix layout | `matrixRowMajor()` for maths; `matrixColumnMajor()` and `homogeneousColumnMajor()` for OpenGL and ARCore (element (r, c) at `c * 4 + r`) |
| Euler angles | Explicit `EulerSequence(first, second, third, intrinsic)`. Intrinsic (i, j, k) with angles (a, b, c) is `Ri(a)·Rj(b)·Rk(c)`. `YAW_PITCH_ROLL` is intrinsic Z-Y-X. Gimbal lock is flagged, never hidden. |
| Rigid transform | `p' = R·p + t`; `relative(aToWorld, bToWorld)` maps frame-A coordinates to frame-B |
| Similarity | `p' = s·R·p + t`, s > 0; `scalePpm = (s − 1)·10⁶` |
| Normals | Cofactor matrix `cof(A) = det(A)·A⁻ᵀ`: correct under non-uniform scale and reflection, keeps winding |

```mermaid
flowchart LR
    A["frame A"] -- "aToWorld" --> W["world"]
    B["frame B"] -- "bToWorld" --> W
    A -. "relative(aToWorld, bToWorld) = bToWorld⁻¹ · aToWorld" .-> B
```

### Large coordinates

Doubles carry about 16 significant digits. A UTM northing of 4 500 000 m therefore keeps about 1 nm of resolution,
but a rotation applied about the frame origin turns a 10⁻⁶ rad rotation error into a 4.5 m position error. Express
transforms about a local origin near the work (`RigidTransform3.rebased`), and propagate uncertainty about that same
origin (`TransformUncertainty`).

## Grid, ground and convergence

```mermaid
flowchart TB
    E["Ellipsoid distance"] -- "× point scale k" --> G["Grid distance"]
    H["Horizontal ground distance at height h"] -- "× elevation factor R/(R+h)" --> E
    H -- "× combined factor = k · R/(R+h)" --> G
```

- Point scale k and h come from `ProjectionDistortion`. For a conformal projection they agree, so the
  `conformalityError` doubles as a self-check.
- Convergence γ is the angle from true north to grid north, positive when grid north is clockwise (east) of true
  north. **Grid azimuth = geodetic azimuth − γ.**
- The elevation factor uses ellipsoidal height. Add the geoid height to an orthometric height first.
- A single combined factor is exact only at its reference point. State the factor and the reference point wherever
  site ground coordinates are exported, and label those coordinates as local engineering coordinates, not a CRS.

## Statistics vocabulary

| Term | Meaning in GeoKit | Not to be read as |
|---|---|---|
| RMS / residual | Agreement of observations with the fitted model | Positional accuracy |
| Robust weight < 1 | The observation disagrees with the majority under the chosen loss | Proof of a blunder |
| Leverage near 1 | The fit passes through this observation; it cannot be checked by the others | A good observation |
| Leave-one-out residual | Disagreement when the observation is predicted from the others | A field-verified error |
| Spread (pose, rotation) | Repeatability of the samples | Closeness to truth (smooth drift is self-consistent) |
| Propagated covariance | Precision under the model's assumptions | Accuracy, unless the model and inputs are validated independently |

## Model georeferencing (Iteration 2)

`ModelGeoreferencing` maps a model point to its target frame in four explicit steps. The variant says what the target
frame is, and that decides which further conversions are allowed.

```mermaid
flowchart LR
    P["model point<br/>(model units, model axes)"] -- "× unit.metres" --> M["metres"]
    M -- "ModelAxes → (x′ east, y′ north, z′ up)" --> L["local ENU-like axes"]
    L -- "rotate θ about up (CCW from target east)<br/>scale s horizontally only" --> R["rotated"]
    R -- "+ origin" --> T["target coordinates"]
    T -- "ProjectedGrid + projection inverse<br/>(ellipsoidal heights only)" --> G["geodetic"]
    T -- "LocalTangentPlane (LocalEnu)" --> G
    T -. "LocalEngineering: refused" .-> X["no geodetic result"]
```

| Item | Convention |
|---|---|
| θ | Counter-clockwise from target (grid) east to the model x′ axis; `rotationFromXAxis(abscissa, ordinate)` takes IFC's XAxisAbscissa/XAxisOrdinate |
| s | Horizontal only, within 1 % of 1 (a grid/ground factor). Unit conversion is NOT expressed through s |
| Units | `ModelLengthUnit` (METRE, MILLIMETRE, CENTIMETRE, FOOT, US_SURVEY_FOOT = 1200/3937 m). This is separate from `convert.LengthUnit`, which lists conversion output units |
| Heights | Never scaled. Ellipsoidal, orthometric (datum + geoid model) or local datum, stated in `VerticalReference` |
| Frame | `FrameEpoch` is carried verbatim; no datum or frame transformation is applied or invented |
| IFC | `IfcGeoreferencing` splits `IfcMapConversion.Scale` into the unit ratio and, if within 1 %, a grid factor (flagged as not defined by IFC4); a Scale that is ambiguous is rejected |

## Alignments and profiles (Iteration 2)

| Item | Convention |
|---|---|
| Bearing | Clockwise from grid north, degrees in [0, 360) |
| Offset | Positive to the RIGHT of increasing station |
| Curvature | +1/R for a left (counter-clockwise) turn, −1/R for a right turn |
| LandXML order | Coordinates are written NORTHING first ("N E Z"); `LandXml` returns named fields |
| Ambiguity | `HorizontalAlignment.stationOffset` lists equally close alternative stations; empty means unique |
| Profile | AASHTO equal-tangent parabola: elevation = E_BVC + g₁x + (g₂ − g₁)x²/(2L); grades are ratios (0.02 = 2 %) |
| K value | L / |A| in metres per percent of grade change |

## Surfaces and meshes (Iteration 2)

| Quantity | Meaning | Not to be read as |
|---|---|---|
| Closed (topology) | Every edge has exactly two faces | A watertight solid (self-intersection is not checked) |
| Pseudo-normal sign | Exact inside/outside for closed, manifold, consistently wound meshes; null otherwise, with a reason | A guess on open surfaces |
| Approximate Hausdorff | Maximum of sampled point-to-surface distances in both directions | The exact Hausdorff distance (it is a lower bound) |
| Chamfer | mean(A→B) + mean(B→A), unsquared | A squared or averaged Chamfer from other software |
| Coverage | Fraction of samples with a surface within the search radius | Accuracy |

## Temporal drift (Iteration 2)

`DriftDiagnostics` assumes the true pose is constant: for example, the observed pose of one fixed anchor. Runs end at
declared resets, gaps, jumps and change points. A rate is a least-squares slope inside one run. Change points come from
a BIC gate under independence, which tracking errors do not satisfy, so treat them as indications. None of this can
detect a constant offset.
