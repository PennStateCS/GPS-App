# Full 3-D rigid calibration covariance — design (not implemented)

Status 2026-11-29: `RigidCalibration.fit` returns a proper rotation and translation with residuals but **no
covariance**. This note is the agreed design for adding it later as a separate, reviewed change after the validated
translation / heading foundations (see the geokit-ar README).

## Model and parameterisation

Observation model for control i (source aᵢ exact, target bᵢ with independent isotropic error, weight wᵢ):

    bᵢ = R aᵢ + t + εᵢ,   Cov(εᵢ) = σ² / wᵢ · I₃  (absolute weights: σ² = 1)

Quaternions and Euler angles are poor perturbation coordinates (q ≡ −q, unit-norm constraint; gimbal lock). Use a
**local rotation vector** δθ about the fitted rotation R̂ (right perturbation in the target frame):

    R(δθ) = exp([δθ]×) R̂,   δθ ∈ ℝ³, nonsingular at δθ = 0 for every R̂ (including 180°)

and, as for heading fits, centre the translation at the weighted source centroid c: bᵢ = R(aᵢ − c) + s, t = s − R c.

## Jacobian and covariance

At the optimum, with qᵢ = R̂ (aᵢ − c):

    ∂bᵢ/∂s = I₃,   ∂bᵢ/∂δθ = −[qᵢ]×

Stack Aᵢ = [I₃ | −[qᵢ]×] (3 × 6), W = diag(wᵢ I₃). Then

- absolute weights: C_c = (Aᵀ W A)⁻¹, computed with geokit-core `WeightedLeastSquares` (QR, column scaling) — not
  normal equations;
- relative weights: C_c = σ̂₀² (Aᵀ W A)⁻¹, σ̂₀² = Σ wᵢ |rᵢ|² / (3n − 6), null when 3n − 6 = 0 (n = 2 is already
  rejected; n = 3 non-collinear gives 3 degrees of freedom).

Because Σ wᵢ qᵢ = 0 at the centroid, the s–δθ cross block vanishes for exact controls and stays small otherwise, which
is why the centred form is well conditioned for UTM / ECEF offsets. Public (origin) parameters: t = s − R c, so
dt = ds + [R̂ c]× δθ; transform with M = [[I₃, [R̂ c]×], [0, I₃]] as C = M C_c Mᵀ, and expose both, as
`CalibrationUncertainty` does for heading.

## Prediction and point uncertainty

For a source point p: J(p) = [I₃ | −[R̂ (p − c)]×], Cov(p̂) = J C_c Jᵀ (+ R̂ S R̂ᵀ for an independent source covariance
S, never for a fit control). Rotation uncertainty contributes |p − c| · σ_θ perpendicular to the lever arm; the
first-order result is optimistic for large σ_θ · |p − c| (validate with Monte Carlo as for heading).

## Observability and degeneracy

The δθ block of Aᵀ W A equals Σ wᵢ ([qᵢ]×ᵀ[qᵢ]×) = Σ wᵢ (|qᵢ|² I − qᵢ qᵢᵀ), i.e. the weighted inertia tensor. Its
smallest eigenvalue measures the weakest rotation axis: zero for collinear controls (rotation about the line), small
for nearly collinear ones. Report it (as an RMS lever arm, metres) alongside the covariance, reject a rank-deficient
design with `InsufficientControlGeometryException`, and keep the existing weighted collinearity / ambiguity checks so a
negligible-weight control cannot make the design look observable.

## Recommended API

```kotlin
public class RigidCalibrationUncertainty internal constructor(...) {
    public val transform: RigidTransform3D
    public val centroid: CalibrationPoint                 // reference point of the centred parameters
    public fun centredParameterCovariance(): DoubleArray  // 6×6: s (E,N,U), δθ (rad, target-frame axes)
    public fun parameterCovariance(): DoubleArray         // 6×6: t at the source origin, δθ
    public val weakestRotationLeverArmM: Double           // √(λmin of the weighted inertia tensor / Σw)
    public fun propagated(point: CalibrationPoint): CartesianCovariance
    public fun propagatedWithIndependentPoint(point: CalibrationPoint, source: CartesianCovariance): CartesianCovariance
}
public object RigidCalibrationDiagnostics {
    public fun uncertainty(points: List<ControlPoint>, absoluteWeights: Boolean): RigidCalibrationUncertainty?
}
```

## Verification plan

Reference: weighted Kabsch fit plus SciPy QR covariance on the same 6-parameter design (independent Jacobian checked
by finite differences of `scipy.spatial.transform.Rotation`), centred and origin forms; Monte Carlo (≥ 20 000 refits)
for good, planar, nearly collinear and far-extrapolation geometries, comparing variances, the rotation-vector
covariance and 95 % coverage within sampling error; invariance to weight scale and common offsets; rotations near 180°.
