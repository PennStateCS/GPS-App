package io.github.pennstatecs.geokit.ar.calibration

import io.github.pennstatecs.geokit.accuracy.CartesianCovariance
import io.github.pennstatecs.geokit.geometry.Rotation3
import io.github.pennstatecs.geokit.geometry.Vector3
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.sqrt
import kotlin.random.Random

class CalibrationUncertaintyBridgeTest {
    private fun cp(v: Vector3) = CalibrationPoint(v.x, v.y, v.z)
    private fun v(p: CalibrationPoint) = Vector3(p.eastM, p.northM, p.upM)

    /** Noisy controls around [centre], mapped by a known rotation and translation; deterministic. */
    private fun fitted(seed: Int, centre: Vector3, rot: Rotation3, n: Int = 7, spread: Double = 40.0, noise: Double = 0.01): RigidCalibrationUncertainty {
        val r = Random(seed); val t = Vector3(12.0, -7.0, 3.0)
        val pts = (0 until n).map { i ->
            val a = centre + Vector3(r.nextDouble(-spread, spread), r.nextDouble(-spread, spread), r.nextDouble(-spread / 4, spread / 4))
            val b = rot.apply(a - centre) + centre + t + Vector3(r.nextDouble(-noise, noise), r.nextDouble(-noise, noise), r.nextDouble(-noise, noise))
            ControlPoint("c$i", cp(a), cp(b), 1.0 + i % 3)
        }
        return RigidCalibrationDiagnostics.uncertainty(pts, absoluteWeights = false)
    }

    private fun relClose(a: CartesianCovariance, b: CartesianCovariance, rel: Double) {
        val x = a.matrix(); val y = b.matrix(); val s = y.maxOf { abs(it) }
        for (i in 0..8) assertTrue("${x.toList()} vs ${y.toList()}", abs(x[i] - y[i]) <= rel * s)
    }

    private val rotations = listOf(Rotation3.IDENTITY, Rotation3.fromAxisAngle(Vector3.Z, 1.2),
        Rotation3.fromAxisAngle(Vector3(1.0, -2.0, 0.5).unit(), 0.4), Rotation3.fromAxisAngle(Vector3.X, 3.0))

    @Test fun transformRoundTripsBetweenLibraries() {
        val u = fitted(1, Vector3(100.0, 200.0, 10.0), rotations[2])
        val core = CalibrationUncertaintyBridge.toCore(u.transform)
        val back = CalibrationUncertaintyBridge.fromCore(core)
        val a = CalibrationPoint(3.0, 4.0, 5.0)
        assertEquals(0.0, (v(u.transform.apply(a)) - core.applyPoint(v(a))).norm, 1e-12)
        assertEquals(0.0, (v(back.apply(a)) - v(u.transform.apply(a))).norm, 1e-12)
    }

    @Test fun corePropagationEqualsTheCalibrationsOwnForAnyOriginAndRotation() {
        for ((k, rot) in rotations.withIndex()) for (centre in listOf(Vector3(0.0, 0.0, 0.0), Vector3(50.0, -30.0, 5.0))) {
            val u = fitted(10 + k, centre, rot)
            val c = v(u.centroid)
            for (origin in listOf(c, Vector3.ZERO, c + Vector3(500.0, -200.0, 30.0))) {
                val core = CalibrationUncertaintyBridge.toCore(u, origin)
                for (q in listOf(c, c + Vector3(80.0, 0.0, 0.0), c + Vector3(-20.0, 60.0, 15.0))) {
                    assertEquals(0.0, (core.apply(q) - v(u.transform.apply(cp(q)))).norm, 1e-9)
                    relClose(core.propagate(q), u.propagated(cp(q)), 1e-9)
                }
            }
        }
    }

    @Test fun originZeroReproducesTheOriginFormCovarianceReordered() {
        val u = fitted(3, Vector3(20.0, 10.0, 2.0), rotations[1])
        val core = CalibrationUncertaintyBridge.toCore(u, Vector3.ZERO).covariance()
        val origin = u.parameterCovariance() // (t, δθ)
        val perm = intArrayOf(3, 4, 5, 0, 1, 2) // core index i ← ar index perm[i]
        val s = origin.maxOf { abs(it) }
        for (i in 0..5) for (j in 0..5) assertEquals(origin[6 * perm[i] + perm[j]], core[6 * i + j], 1e-12 * s)
        // About the centroid it is a pure block permutation of the centred covariance.
        val cc = u.centredParameterCovariance(); val atC = CalibrationUncertaintyBridge.toCore(u).covariance()
        for (i in 0..5) for (j in 0..5) assertEquals(cc[6 * perm[i] + perm[j]], atC[6 * i + j], 0.0)
    }

    @Test fun analyticJacobianMatchesFiniteDifferencesOfTheExactReparameterisation() {
        val u = fitted(4, Vector3(5.0, 5.0, 1.0), rotations[2])
        val rHat = Rotation3.fromMatrixRowMajor(u.transform.rotation())
        val c = v(u.centroid); val s0 = v(u.transform.apply(u.centroid))
        val o = c + Vector3(-70.0, 40.0, 12.0)
        // Exact map (s, δθ) → core (δθ′, δt_o): R = exp(δθ)R̂, t_o = s + R(o − c); δθ′ = log(R R̂ᵀ), δt_o = t_o − t̂_o.
        fun exact(x: DoubleArray): DoubleArray {
            val r = Rotation3.fromRotationVector(Vector3(x[3], x[4], x[5])) * rHat
            val to = s0 + Vector3(x[0], x[1], x[2]) + r.apply(o - c)
            val dt = to - (s0 + rHat.apply(o - c)); val dth = (r * rHat.inverse()).rotationVector()
            return doubleArrayOf(dth.x, dth.y, dth.z, dt.x, dt.y, dt.z)
        }
        val j = CalibrationUncertaintyBridge.jacobian(u, o)
        val h = 1e-6
        for (col in 0..5) {
            val p = DoubleArray(6).also { it[col] = h }; val m = DoubleArray(6).also { it[col] = -h }
            val fp = exact(p); val fm = exact(m)
            for (row in 0..5) assertEquals("J[$row,$col]", j[6 * row + col], (fp[row] - fm[row]) / (2 * h), 1e-6)
        }
    }

    @Test fun deterministicMonteCarloAgreesWithFirstOrderPropagation() {
        val u = fitted(5, Vector3(0.0, 0.0, 0.0), rotations[1], noise = 0.02)
        val core = CalibrationUncertaintyBridge.toCore(u)
        val cc = u.centredParameterCovariance(); val l = cholesky(cc, 6)
        val rHat = Rotation3.fromMatrixRowMajor(u.transform.rotation())
        val c = v(u.centroid); val s0 = v(u.transform.apply(u.centroid))
        val q = c + Vector3(60.0, -45.0, 10.0)
        val r = Random(2024); val n = 40_000
        val samples = Array(n) {
            val z = DoubleArray(6) { gaussian(r) }
            val x = DoubleArray(6) { i -> (0..i).sumOf { l[6 * i + it] * z[it] } }
            // Exact nonlinear model with the sampled parameters.
            (Rotation3.fromRotationVector(Vector3(x[3], x[4], x[5])) * rHat).apply(q - c) + s0 + Vector3(x[0], x[1], x[2])
        }
        val mean = samples.fold(Vector3.ZERO) { a, b -> a + b } * (1.0 / n)
        fun cov(a: (Vector3) -> Double, b: (Vector3) -> Double) = samples.sumOf { (a(it) - a(mean)) * (b(it) - b(mean)) } / (n - 1)
        val mc = CartesianCovariance(cov({ it.x }, { it.x }), cov({ it.y }, { it.y }), cov({ it.z }, { it.z }),
            cov({ it.x }, { it.y }), cov({ it.x }, { it.z }), cov({ it.y }, { it.z }))
        // Sampling error of a variance with 40 000 samples ≈ √(2/n) ≈ 0.7 %; allow 3 %.
        relClose(mc, core.propagate(q), 0.03)
    }

    @Test fun correlatedAndRankDeficientCovariancesConvertAndStayPositiveSemidefinite() {
        val base = fitted(6, Vector3(1.0, 2.0, 3.0), rotations[2])
        // Correlated: s and δθU strongly correlated. Rank-deficient: δθE and δθN fixed (levelled), so rows/cols zero.
        val c = DoubleArray(36)
        val sig = doubleArrayOf(0.01, 0.012, 0.02, 0.0, 0.0, 0.002)
        val rho = Array(6) { i -> DoubleArray(6) { j -> if (i == j) 1.0 else 0.0 } }
        rho[0][5] = 0.8; rho[5][0] = 0.8; rho[1][5] = -0.5; rho[5][1] = -0.5
        for (i in 0..5) for (j in 0..5) c[6 * i + j] = rho[i][j] * sig[i] * sig[j]
        val u = RigidCalibrationUncertainty(base.transform, base.centroid, c, base.degreesOfFreedom, base.observability)
        for (origin in listOf(v(u.centroid), Vector3.ZERO, Vector3(1000.0, 0.0, 0.0))) {
            val core = CalibrationUncertaintyBridge.toCore(u, origin)
            val q = v(u.centroid) + Vector3(30.0, 30.0, 0.0)
            relClose(core.propagate(q), u.propagated(cp(q)), 1e-9)
        }
        // An indefinite input is rejected rather than clamped.
        val bad = c.copyOf().also { it[0] = -1e-4 }
        val ub = RigidCalibrationUncertainty(base.transform, base.centroid, bad, base.degreesOfFreedom, base.observability)
        assertThrows(IllegalArgumentException::class.java) { CalibrationUncertaintyBridge.toCore(ub) }
    }

    @Test fun largeCoordinatesKeepFullPrecisionAboutTheCentroid() {
        val utm = Vector3(512_345.0, 4_456_789.0, 350.0)
        val u = fitted(7, utm, rotations[1])
        val local = fitted(7, Vector3.ZERO, rotations[1])
        val atC = CalibrationUncertaintyBridge.toCore(u)
        val q = Vector3(80.0, -10.0, 4.0)
        // Same geometry relative to the centroid → same propagated covariance, to roundoff of site-sized numbers.
        relClose(atC.propagate(v(u.centroid) + q), CalibrationUncertaintyBridge.toCore(local).propagate(v(local.centroid) + q), 1e-6)
        // About the raw origin the rotation lever arm is 4.5·10⁶ m; the result still agrees but only by cancellation.
        val at0 = CalibrationUncertaintyBridge.toCore(u, Vector3.ZERO)
        relClose(at0.propagate(v(u.centroid) + q), atC.propagate(v(u.centroid) + q), 1e-3)
    }

    @Test fun footprintReportsTheWorstVertex() {
        val u = fitted(8, Vector3.ZERO, rotations[0], spread = 10.0, noise = 0.02)
        val core = CalibrationUncertaintyBridge.toCore(u)
        val c = v(u.centroid)
        val corners = listOf(Vector3(-5.0, -5.0, 0.0), Vector3(5.0, -5.0, 0.0), Vector3(5.0, 5.0, 0.0), Vector3(200.0, 150.0, 0.0)).map { c + it }
        val f = core.footprint(corners, 0.95)
        assertEquals(3, f.worstVertex) // farthest from the controls: rotation uncertainty dominates
        assertTrue(f.maxHorizontalSemiMajorM > f.horizontalSemiMajorM[0])
        assertEquals(f.covariances[3].horizontal().confidenceEllipse(0.95).semiMajorM, f.maxHorizontalSemiMajorM, 0.0)
        assertTrue(f.maxVerticalSigmaM > 0)
    }

    @Test fun registrationSolverOutputComposesIntoTheCorePlacementPipeline() {
        // A georeferenced model, then a fitted registration from the target grid (relative to the working origin) into a
        // device world frame, as the final placement stage: the pipeline must equal applying the solver's transform.
        val prov = io.github.pennstatecs.geokit.georef.GeoreferenceProvenance(io.github.pennstatecs.geokit.georef.GeoreferenceAuthority.AUTHORITATIVE, "test")
        val origin = io.github.pennstatecs.geokit.georef.TargetPosition(512_345.0, 4_456_789.0, 350.0)
        val g = io.github.pennstatecs.geokit.georef.ModelGeoreferencing.LocalEngineering(
            io.github.pennstatecs.geokit.georef.ModelFrame(io.github.pennstatecs.geokit.georef.ModelLengthUnit.MILLIMETRE,
                io.github.pennstatecs.geokit.georef.ModelAxes.GLTF_Z_NORTH), "grid", origin, 0.6, 1.0,
            io.github.pennstatecs.geokit.georef.VerticalReference.LocalDatum("site"), prov)
        val u = fitted(9, Vector3.ZERO, rotations[2], noise = 0.003)
        val reg = CalibrationUncertaintyBridge.toCore(u.transform)
        val pipe = io.github.pennstatecs.geokit.georef.ModelPlacementPipeline.of(g, targetPlacement = io.github.pennstatecs.geokit.geometry.Affine3.of(reg))
        val r = Random(3)
        repeat(20) {
            val m = Vector3(r.nextDouble(-5e4, 5e4), r.nextDouble(-5e3, 5e3), r.nextDouble(-5e4, 5e4))
            val t = g.toTarget(m)
            val viaSolver = v(u.transform.apply(CalibrationPoint(t.x - origin.x, t.y - origin.y, t.z - origin.z)))
            assertEquals(0.0, (pipe.toWorking(m) - viaSolver).norm, 1e-9)
        }
    }

    private fun gaussian(r: Random): Double {
        val u1 = r.nextDouble().coerceAtLeast(1e-300); val u2 = r.nextDouble()
        return sqrt(-2 * ln(u1)) * cos(2 * Math.PI * u2)
    }

    /** Cholesky of a PSD n×n matrix (row-major lower triangle); zero pivots give zero columns. */
    private fun cholesky(a: DoubleArray, n: Int): DoubleArray {
        val l = DoubleArray(n * n)
        for (i in 0 until n) for (j in 0..i) {
            var s = a[n * i + j]; for (k in 0 until j) s -= l[n * i + k] * l[n * j + k]
            l[n * i + j] = if (i == j) sqrt(maxOf(0.0, s)) else if (l[n * j + j] > 0) s / l[n * j + j] else 0.0
        }
        return l
    }

    @Test fun conversionStaysValidForRankDeficientAndRoundingNegativeInputAtFarOrigins() {
        val base = fitted(9, Vector3(512_345.0, 4_456_789.0, 350.0), rotations[2])
        val c0 = base.centredParameterCovariance()
        // Levelled: δθE and δθN fixed, so rank 4; and one copy with a rounding-level negative eigenvalue on a zeroed axis.
        val lev = c0.copyOf().also { for (k in 0..5) { it[6 * 3 + k] = 0.0; it[6 * k + 3] = 0.0; it[6 * 4 + k] = 0.0; it[6 * k + 4] = 0.0 } }
        val neg = lev.copyOf().also { it[6 * 3 + 3] = -1e-13 * lev.maxOf { x -> abs(x) } }
        for (cov in listOf(c0, lev, neg)) {
            val u = RigidCalibrationUncertainty(base.transform, base.centroid, cov, base.degreesOfFreedom, base.observability)
            for (origin in listOf(v(u.centroid), Vector3.ZERO, v(u.centroid) + Vector3(1e5, -2e5, 30.0))) {
                val core = CalibrationUncertaintyBridge.toCore(u, origin) // must not throw
                val a = io.github.pennstatecs.geokit.accuracy.CovarianceValidation.assess(core.covariance(), 6)
                assertTrue("${a.status} ${a.reason}", a.isValid)
                // Propagation agrees with the calibration's own to the cancellation the lever arm implies:
                // relative error ≈ ε·(|o − c| / |q − c|)², here ≤ 1.1e-16·(4.5e6/60)² ≈ 6e-7; allow 1e-5.
                val q = v(u.centroid) + Vector3(40.0, -45.0, 2.0)
                relClose(core.propagate(q), u.propagated(cp(q)), 1e-5)
            }
        }
    }
}
