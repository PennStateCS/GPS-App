# Calibration reference vectors

`gen_calibration_vectors.py` writes the independent NumPy / SciPy fixtures in `libs/geokit-ar/src/test/resources/calibration/`
(formulas, conventions and the reference methods are in the script's docstring):

| Fixture | Reference | Checked by |
|---|---|---|
| `translation.txt` | exact weighted centroids (`fractions.Fraction`) | `ControlPointCalibrationReferenceTest` |
| `heading.txt` | weighted 2-D Procrustes by `numpy.linalg.svd`, proper rotation | `ControlPointCalibrationReferenceTest` |
| `rigid.txt` | weighted Kabsch by SVD with det(R) = +1 | `RigidCalibrationReferenceTest` |
| `residuals.txt` | residual statistics of fixed transforms | `CalibrationDiagnosticsReferenceTest` |
| `covariance.txt` | (AᵀWA)⁻¹ via `scipy.linalg.qr` on an independently derived (finite-difference checked) Jacobian; σ̂₀² = Σwr²/(3n−p); J C Jᵀ (+ R S Rᵀ) | `CalibrationDiagnosticsReferenceTest`, `CalibrationMonteCarloTest` |
| `leave_one_out.txt` | independent refits without each control | `CalibrationDiagnosticsReferenceTest` |
| `geometry.txt` | `numpy.cov(aweights, ddof=0)` + `eigh`; 60-digit `decimal` on the exact rational covariance | `CalibrationDiagnosticsReferenceTest` |
| `robust.txt` | `scipy.optimize.minimize` (BFGS, then Nelder–Mead) of Σ wᵢ ρ_Huber(‖rᵢ‖) | `CalibrationDiagnosticsReferenceTest` |
| `monte_carlo.txt` | 20 000 Gaussian-noise refits per design (seed 20261130) with the SVD reference | `CalibrationMonteCarloTest` |

`gen_rigid_uncertainty_vectors.py` (seed 20261201, Monte Carlo 20261202) writes `rigid_uncertainty.txt`,
`rotation_observability.txt` and `rigid_monte_carlo.txt` for `RigidCalibrationUncertaintyReferenceTest`: weighted Kabsch
fits, the 6-parameter Jacobian by central differences through `scipy.spatial.transform.Rotation` (left-multiplicative
perturbation), SciPy QR covariance, the origin transform by numerical differentiation, `numpy.linalg.eigh` of the
rotational information tensor, and 10 000 Kabsch refits per Monte Carlo design (rotation error log(R_fit R_trueᵀ)).

Seeds: `numpy.random.default_rng([20261129, case])` for fixtures. Used: Python 3.15.2, NumPy 2.5.5, SciPy 1.18.1
(recorded in each file header). Regenerating produces identical bytes for those versions. Gradle tests read only the
fixtures (no Python at test time).

```
python -m venv .venv && .venv/Scripts/python -m pip install numpy==2.5.5 scipy==1.18.1
.venv/Scripts/python -I -W error libs/geokit-ar/tools/calibration/gen_calibration_vectors.py libs/geokit-ar/src/test/resources/calibration
.\gradlew.bat -p libs :geokit-ar:test
```

Regenerate only after an intended change to the reference cases, never to make a failing GeoKit result pass.
