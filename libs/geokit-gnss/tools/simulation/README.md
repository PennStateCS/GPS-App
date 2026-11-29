# Simulation reference vectors

`gen_simulation_vectors.py` writes the independent NumPy / SciPy fixtures in `libs/geokit-gnss/src/test/resources/simulation/`
for the synthetic GNSS noise of `WaypointGnss` / `GnssNoiseModel` (formulas, conventions and reference methods are in the
script's docstring). Gradle tests read only the fixtures (no Python at test time).

| Fixture | Reference | Checked by |
|---|---|---|
| `gm_coefficients.txt` | α = exp(−Δt/τ) and √(1−α²) in 60-digit `decimal` (series for 1 − e^(−2x) at small x), 20 cases from Δt/τ = 1e-300 to 1e5 | `SimulationReferenceTest` |
| `covariance_factor.txt` | accept / reject class from `numpy.linalg.eigvalsh` of the correlation matrix: 14 named matrices (diagonal, ±correlation, rank 1 and 2, zero-variance axes, near-singular, unequal and extreme scales), 400 random PSD matrices of rank 1–3 (half with a 1e-10…1e-5 perturbation, scales e^±8), 40 materially indefinite matrices that `CartesianCovariance` still accepts | `SimulationReferenceTest` (F Fᵀ against the request to 2e-12 in correlation units; rejections) |
| `gauss_markov.txt` | theoretical moments of the stationary first-order Gauss–Markov process for 14 experiments (zero noise; τ = 0, τ ≪ Δt, τ = Δt, τ ≫ Δt, τ = 1e9 s; diagonal, ±correlated, rank-1, rank-2, zero-axis, unequal-scale and near-singular covariances), sampling tolerances and a NumPy simulation of each | `SimulationReferenceTest` |

Statistics (per experiment, R = 20 000 independent realisations, seeds `SplittableRandom(seed)`): covariance of e[0]
and of e[K] (SE √((ΣᵢᵢΣⱼⱼ + Σᵢⱼ²)/(R−1))), means (SE √(Σᵢᵢ/R)), autocorrelation corr(e[0]ₐ, e[k]ₐ) against
exp(−kΔt/τ) by Fisher z (SE 1/√(R−3)), and cross-axis lagged covariances against α^k Σₐᵦ. All 504 checks must stay
below the Bonferroni bound z = 5.2008 (family-wise false-alarm probability 1e-4 for a correct generator). The NumPy run
of the correct process stays below it; the same checks reject an innovation of 1 instead of √(1−α²) (max |z| up to
≈ 5000 when α > 0) and an e[0] = 0 start.

Independent realisations need well-mixed seeds: `java.util.Random` seeds that differ by small amounts give correlated
first draws (lag-1 correlation ≈ 0.42 of the first Gaussian across consecutive seeds), so the test derives seeds from
`java.util.SplittableRandom`.

Seeds: `numpy.random.default_rng([20261205, case])`. Used: Python 3.15.2, NumPy 2.5.5, SciPy 1.18.1 (recorded in each
file header). Regenerating produces identical bytes for those versions (only rounded summaries of the NumPy runs are
written).

```
python -m venv .venv && .venv/Scripts/python -m pip install numpy==2.5.5 scipy==1.18.1
.venv/Scripts/python -I -W error libs/geokit-gnss/tools/simulation/gen_simulation_vectors.py libs/geokit-gnss/src/test/resources/simulation
.\gradlew.bat -p libs :geokit-gnss:test
```

Regenerate only after an intended change to the reference cases, never to make a failing GeoKit result pass.
