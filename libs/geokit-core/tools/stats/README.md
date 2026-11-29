# Statistics reference vectors

`gen_stats_vectors.py` writes the NumPy / SciPy reference fixtures in `libs/geokit-core/src/test/resources/stats/`:

| Fixture | Reference | Checked by |
|---|---|---|
| `horizontal_covariance.txt` | `numpy.linalg.eigh`, `scipy.stats.chi2.ppf(p, 2)` | `accuracy/HorizontalCovarianceReferenceTest` |
| `cartesian_covariance.txt` | `J C Jᵀ` in NumPy; ENU basis built geometrically (normal, cross products) | `accuracy/CartesianCovarianceReferenceTest` |
| `confidence_ellipsoid.txt` | `numpy.linalg.eigh`, `scipy.stats.chi2.ppf(p, 3)` | `accuracy/ConfidenceEllipsoidReferenceTest` |
| `running_statistics.txt` | `numpy.cov` (batch); weighted cases in exact `fractions.Fraction` arithmetic, cross-checked against `numpy.cov(aweights)` where that does not cancel | `stats/RunningStatisticsReferenceTest` |
| `weighted_least_squares.txt` | `numpy.linalg.lstsq`, SciPy QR + `solve_triangular` for (AᵀWA)⁻¹, `numpy.linalg.matrix_rank` | `stats/WeightedLeastSquaresReferenceTest` |

`gen_propagation_vectors.py` (needs pyproj 3.8.0 / PROJ 9.8.1) writes `projection_jacobians.txt` (UTM / SPCS grid
derivatives per local ENU metre from PROJ forward transformations, cross-checked against `Proj.get_factors`) and
`datum_jacobians.txt` (ENU Jacobians of PROJ's time-dependent ITRF2014 → NAD83(2011) / ITRF2020 transformations), checked
by `accuracy/SurveyUncertaintyReferenceTest`:

```
.venv/Scripts/python -m pip install pyproj==3.8.0
.venv/Scripts/python -I -W error libs/geokit-core/tools/stats/gen_propagation_vectors.py libs/geokit-core/src/test/resources/stats
```

Inputs come from `numpy.random.default_rng([20261128, case])`; the output is byte-for-byte deterministic for a given
NumPy / SciPy version (recorded in each file header). Used: Python 3.15.2, NumPy 2.5.5, SciPy 1.18.1.

```
python -m venv .venv && .venv/Scripts/python -m pip install numpy==2.5.5 scipy==1.18.1
.venv/Scripts/python -I -W error libs/geokit-core/tools/stats/gen_stats_vectors.py libs/geokit-core/src/test/resources/stats
.\gradlew.bat -p libs :geokit-core:test
```

Regenerate only after an intended change to the reference cases; never to make a failing GeoKit result pass.
