package io.github.pennstatecs.geokit.stats

import io.github.pennstatecs.geokit.geometry.AbsoluteOrientation
import io.github.pennstatecs.geokit.geometry.GeometricFit
import io.github.pennstatecs.geokit.geometry.RigidTransform3
import io.github.pennstatecs.geokit.geometry.RobustGeometricFit
import io.github.pennstatecs.geokit.geometry.Rotation3
import io.github.pennstatecs.geokit.geometry.Vector3
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.ln

class RansacTest {
    private fun gauss(r: DeterministicRandom): Double {
        // Box–Muller on the deterministic stream (1 − u avoids ln 0).
        val u = 1 - r.nextDouble(); val v = r.nextDouble()
        return kotlin.math.sqrt(-2 * ln(u)) * kotlin.math.cos(2 * Math.PI * v)
    }

    @Test fun generatorIsReproducibleAndNextIntIsInRangeAndUnbiasedToSamplingError() {
        val a = DeterministicRandom(42); val b = DeterministicRandom(42)
        repeat(100) { assertEquals(a.nextLong(), b.nextLong()) }
        // Published SplitMix64 reference: first output for seed 0 is 0xE220A8397B1DCDAF.
        assertEquals(-0x1ddf57c684e23251L, DeterministicRandom(0).nextLong())
        val r = DeterministicRandom(7); val counts = IntArray(7); val n = 70_000
        repeat(n) { counts[r.nextInt(7)]++ }
        // Each count is Binomial(n, 1/7): σ ≈ 92.6; 5σ bound.
        counts.forEach { assertTrue("count $it", abs(it - n / 7.0) < 5 * kotlin.math.sqrt(n * (1 / 7.0) * (6 / 7.0))) }
    }

    @Test fun requiredIterationsMatchesTheClosedForm() {
        assertEquals(35L, Ransac.requiredIterations(0.5, 3, 0.99))           // ln 0.01 / ln 0.875 = 34.49
        assertEquals(1L, Ransac.requiredIterations(1.0, 3, 0.99))
        assertEquals(Long.MAX_VALUE, Ransac.requiredIterations(0.0, 3, 0.99))
        assertEquals(17L, Ransac.requiredIterations(0.5, 2, 0.99))           // ln 0.01 / ln 0.75 = 16.01
        assertEquals(10L, Ransac.combinations(5, 2, 100)); assertEquals(101L, Ransac.combinations(60, 30, 100))
        assertEquals(161700L, Ransac.combinations(100, 3, 1_000_000))
    }

    /** n points on z = 0.1x − 0.2y + 5 with σ noise, plus outliers at least [gap] off the plane. */
    private fun planeData(n: Int, outliers: Int, sigma: Double, gap: Double, seed: Long): Pair<List<Vector3>, Set<Int>> {
        val r = DeterministicRandom(seed); val pts = ArrayList<Vector3>(); val bad = HashSet<Int>()
        repeat(n) {
            val x = r.nextDouble() * 20 - 10; val y = r.nextDouble() * 20 - 10
            val isBad = it < outliers
            val off = if (isBad) (gap + r.nextDouble() * 5) * (if (r.nextInt(2) == 0) 1 else -1) else sigma * gauss(r)
            pts += Vector3(x + 1e6, y + 4e6, 0.1 * x - 0.2 * y + 5 + off * kotlin.math.sqrt(1 + 0.01 + 0.04))
            if (isBad) bad += it
        }
        return pts to bad
    }

    @Test fun planeWithFortyPercentOutliersRecoversTheInlierSetExactly() {
        val (pts, bad) = planeData(500, 200, 0.002, 0.5, 11)
        val res = RobustGeometricFit.plane(pts, RansacOptions(threshold = 0.01, seed = 1))
        assertEquals(RansacTermination.CONFIDENCE_REACHED, res.termination)
        assertEquals((0 until 500).filter { it !in bad }, res.inliers().toList())
        val fit = res.model!!
        // True unit normal ∝ (−0.1, 0.2, 1); 300 points with 2 mm noise over 20 m: the tilt error is ~1e-5 rad.
        val nTrue = Vector3(-0.1, 0.2, 1.0).unit()
        assertTrue(abs(abs(fit.plane.normal dot nTrue) - 1) < 1e-8)
        assertEquals(0.002, fit.rmsDistance, 0.0003)
        // Plain least squares on everything is far off: the robust fit is doing work.
        assertTrue(GeometricFit.plane(pts).rmsDistance > 0.5)
    }

    @Test fun equalInputAndSeedGiveBitIdenticalResultsAndOtherSeedsAgreeOnInliers() {
        val (pts, _) = planeData(300, 90, 0.002, 0.5, 5)
        val a = RobustGeometricFit.plane(pts, RansacOptions(0.01, seed = 9))
        val b = RobustGeometricFit.plane(pts, RansacOptions(0.01, seed = 9))
        assertEquals(a.iterations, b.iterations); assertArrayEquals(a.inliers(), b.inliers())
        assertEquals(a.model!!.plane.normal, b.model!!.plane.normal); assertEquals(a.cost, b.cost, 0.0)
        val c = RobustGeometricFit.plane(pts, RansacOptions(0.01, seed = 10))
        assertArrayEquals(a.inliers(), c.inliers())
    }

    @Test fun smallProblemsAreEnumeratedExhaustivelyAndMatchBruteForce() {
        val (pts, _) = planeData(12, 4, 0.002, 0.3, 3)
        val o = RansacOptions(0.01, refitRounds = 0, scoring = RansacScoring.INLIER_COUNT)
        val res = RobustGeometricFit.plane(pts, o)
        assertEquals(RansacTermination.EXHAUSTIVE, res.termination); assertEquals(220, res.iterations)
        var bestCount = -1
        for (i in 0 until 12) for (j in i + 1 until 12) for (k in j + 1 until 12) {
            val n = (pts[j] - pts[i]).cross(pts[k] - pts[i]); if (n.norm == 0.0) continue
            val u = n.unit(); val c = pts[i]
            bestCount = maxOf(bestCount, pts.count { abs(u dot (it - c)) <= 0.01 })
        }
        // The minimal-model plane is evaluated about its centroid rather than a vertex; allow one point of rounding.
        assertTrue("${res.inlierCount} vs $bestCount", abs(res.inlierCount - bestCount) <= 1)
    }

    @Test fun degenerateDataGivesNoModel() {
        val line = List(50) { Vector3(it.toDouble(), 2.0 * it, -it.toDouble()) }
        val res = RobustGeometricFit.plane(line, RansacOptions(0.01, maxIterations = 200))
        assertEquals(RansacTermination.NO_MODEL, res.termination); assertNull(res.model); assertEquals(0, res.inlierCount)
        assertEquals(200, res.iterations)
    }

    @Test fun lineFitIgnoresOutliers() {
        val r = DeterministicRandom(4); val d = Vector3(1.0, 2.0, 2.0).unit()
        val pts = List(200) { i ->
            val t = r.nextDouble() * 30
            if (i % 4 == 0) Vector3(r.nextDouble() * 30, r.nextDouble() * 30, r.nextDouble() * 30) + Vector3(0.0, 0.0, 100.0)
            else Vector3(5.0, 6.0, 7.0) + d * t + Vector3(gauss(r), gauss(r), gauss(r)) * 0.001
        }
        val res = RobustGeometricFit.line(pts, RansacOptions(0.006, seed = 2))
        assertEquals((0 until 200).filter { it % 4 != 0 }, res.inliers().toList())
        assertTrue(abs(abs(res.model!!.direction dot d) - 1) < 1e-8)
    }

    private val truth = RigidTransform3(Rotation3.fromAxisAngle(Vector3(0.3, -0.2, 1.0), 2.1), Vector3(5e5, 4.4e6, 300.0))

    @Test fun hornIsExactForNoiselessDataAtSurveyMagnitudesAndRejectsCollinearSources() {
        val r = DeterministicRandom(8)
        val src = List(10) { Vector3(r.nextDouble() * 100, r.nextDouble() * 100, r.nextDouble() * 10) }
        val t = AbsoluteOrientation.rigid(src, src.map(truth::applyPoint))!!
        val ang = t.rotation.angleTo(truth.rotation); // Targets near 4.4e6 m are rounded to ½ ulp ≈ 4.7e-10 m; over a ~50 m spread that is ~1e-11 rad.
        assertTrue("angle $ang", ang < 3e-11)
        src.forEach { assertTrue((t.applyPoint(it) - truth.applyPoint(it)).norm < 1e-8) }   // 4.4e6 has ulp 9e-10
        assertNull(AbsoluteOrientation.rigid(List(5) { Vector3(it.toDouble(), 0.0, 0.0) }, List(5) { Vector3(0.0, it.toDouble(), 0.0) }))
        // A mirror image is fitted by the best proper rotation, never a reflection.
        val mirrored = AbsoluteOrientation.rigid(src, src.map { Vector3(-it.x, it.y, it.z) })!!
        assertTrue(mirrored.rotation.matrixRowMajor().let { m -> m[0] * (m[4] * m[8] - m[5] * m[7]) - m[1] * (m[3] * m[8] - m[5] * m[6]) + m[2] * (m[3] * m[7] - m[4] * m[6]) } > 0.999)
    }

    @Test fun hornMatchesTheWeightedLeastSquaresOptimum() {
        // The optimum is stationary: perturbing the rotation slightly about any axis cannot reduce the weighted cost.
        val r = DeterministicRandom(12)
        val src = List(30) { Vector3(r.nextDouble() * 10, r.nextDouble() * 10, r.nextDouble() * 10) }
        val dst = src.map { truth.applyPoint(it) + Vector3(gauss(r), gauss(r), gauss(r)) * 0.01 }
        val w = DoubleArray(30) { 0.5 + r.nextDouble() }
        val t = AbsoluteOrientation.rigid(src, dst, w)!!
        fun cost(x: RigidTransform3) = src.indices.sumOf { w[it] * (x.applyPoint(src[it]) - dst[it]).let { d -> d dot d } }
        val c0 = cost(t)
        val cs = src.indices.fold(Vector3(0.0, 0.0, 0.0)) { a, i -> a + src[i] * w[i] } * (1 / w.sum())
        for (axis in listOf(Vector3.X, Vector3.Y, Vector3.Z)) for (sgn in listOf(-1.0, 1.0)) {
            val dr = Rotation3.fromAxisAngle(axis, sgn * 1e-4)
            val rot = t.rotation * dr
            val moved = RigidTransform3(rot, t.applyPoint(cs) - rot.apply(cs))   // rotate about the weighted centroid
            assertTrue(cost(moved) >= c0 - 1e-12 * c0)
        }
    }

    @Test fun robustRigidRegistrationWithGrossOutliers() {
        val r = DeterministicRandom(21)
        val src = List(60) { Vector3(r.nextDouble() * 50, r.nextDouble() * 50, r.nextDouble() * 5) }
        val dst = src.mapIndexed { i, p -> truth.applyPoint(p) + if (i % 3 == 0) Vector3(r.nextDouble() + 0.5, -2.0, r.nextDouble()) else Vector3(gauss(r), gauss(r), gauss(r)) * 0.003 }
        val res = RobustGeometricFit.rigid(src, dst, RansacOptions(0.02, seed = 3))
        assertEquals((0 until 60).filter { it % 3 != 0 }, res.inliers().toList())
        assertTrue(res.model!!.rotation.angleTo(truth.rotation) < 2e-4)
        assertTrue(res.iterations < 200)
    }

    @Test fun absoluteOrientationIsAccurateForNearlyCollinearPoints() {
        // Exact data on a 30 m line with one point 0.1 mm off it. Horn's eigenvector alone was 2.9e-6 rad off here;
        // the Gauss–Newton polish brings it to roundoff (observed 8e-12 in rotation-matrix entries).
        val rot = Rotation3.fromAxisAngle(Vector3(0.3, -0.2, 0.9).unit(), 0.8)
        val src = listOf(Vector3(0.0, 0.0, 0.0), Vector3(10.0, 0.0, 0.0), Vector3(20.0, 1e-4, 0.0), Vector3(30.0, 0.0, 0.0))
        val t = AbsoluteOrientation.rigid(src, src.map { rot.apply(it) + Vector3(100.0, 200.0, 5.0) })!!
        val e = t.rotation.matrixRowMajor(); val r = rot.matrixRowMajor()
        assertTrue(e.indices.maxOf { abs(e[it] - r[it]) } < 1e-9)
    }

    @Test fun alternatingEqualScoreRefitsStopAtTheFirstRepeat() {
        // Model 0 fits points {0, 1}, model 1 fits {2, 3}, with equal scores; each re-fit returns the other model.
        val residual = { m: Int, i: Int -> if ((i < 2) == (m == 0)) 0.0 else 10.0 }
        fun run(rounds: Int) = Ransac.run(4, 1, RansacOptions(threshold = 1.0, seed = 1, refitRounds = rounds),
            fitMinimal = { 0 }, residual = residual, refit = { inl -> if (0 in inl) 1 else 0 })
        val results = (8..13).map { run(it) }
        // Independent of refitRounds, and the reported inliers and cost belong to the reported model.
        assertTrue(results.map { it.model }.distinct().size == 1)
        for (r in results) {
            val m = r.model!!
            assertArrayEquals((0 until 4).filter { residual(m, it) <= 1.0 }.toIntArray(), r.inliers())
            assertEquals(2 * 1.0, r.cost, 0.0) // two outliers at t² = 1 each, inliers at 0
        }
    }
}
