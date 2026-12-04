package io.github.pennstatecs.geokit.ar.calibration

import io.github.pennstatecs.geokit.ar.calibration.ControlGeometryAssessment.Classification
import io.github.pennstatecs.geokit.ar.calibration.ControlGeometryAssessment.FindingType
import io.github.pennstatecs.geokit.ar.calibration.ControlGeometryAssessment.Model
import io.github.pennstatecs.geokit.ar.calibration.ControlGeometryAssessment.RecommendationType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

class ControlGeometryAssessmentTest {
    private fun p(e: Double, n: Double, u: Double = 0.0) = CalibrationPoint(e, n, u)
    private fun controls(vararg points: CalibrationPoint, prefix: String = "f") =
        points.mapIndexed { i, q -> ControlPoint("$prefix$i", q, q) }
    private val square = controls(p(-1.0, -1.0), p(1.0, -1.0), p(1.0, 1.0), p(-1.0, 1.0))
    private val octahedron = controls(p(1.0, 0.0), p(-1.0, 0.0), p(0.0, 1.0), p(0.0, -1.0), p(0.0, 0.0, 1.0), p(0.0, 0.0, -1.0))
    private val check = controls(p(0.2, 0.3), prefix = "c")

    @Test fun `each model has its own identifiability requirement`() {
        val one = controls(p(0.0, 0.0))
        val translation = ControlGeometryAssessment.assess(Model.TRANSLATION, one, check)
        assertTrue(translation.solvable)
        assertTrue(translation.has(FindingType.NO_REDUNDANCY))
        assertEquals(Classification.WEAK, translation.classification)
        assertEquals(Classification.UNSOLVABLE, ControlGeometryAssessment.assess(Model.HEADING, one, check).classification)

        // Vertical-only separation determines translation but not heading.
        val vertical = controls(p(5.0, 5.0, 0.0), p(5.0, 5.0, 3.0))
        assertTrue(ControlGeometryAssessment.assess(Model.TRANSLATION, vertical, check).solvable)
        val heading = ControlGeometryAssessment.assess(Model.HEADING, vertical, check)
        assertTrue(heading.has(FindingType.UNIDENTIFIABLE))
        assertTrue(heading.recommendations.any { it.type == RecommendationType.INCREASE_HORIZONTAL_SEPARATION })

        // Collinear horizontal controls determine heading but not a full rotation.
        val line = controls(p(0.0, 0.0), p(10.0, 0.0), p(20.0, 0.0), p(30.0, 0.0))
        assertTrue(ControlGeometryAssessment.assess(Model.HEADING, line, check).solvable)
        for (model in listOf(Model.RIGID, Model.SIMILARITY)) {
            val a = ControlGeometryAssessment.assess(model, line, check)
            assertEquals(Classification.UNSOLVABLE, a.classification)
            assertEquals(0.0, a.relativeConditioning!!, 0.0)
            assertTrue(a.recommendations.any { it.type == RecommendationType.ADD_CONTROL_OFF_LINE })
            assertTrue(a.influence.all { it.localRedundancy == null && it.leverage == null })
        }
        assertTrue(ControlGeometryAssessment.assess(Model.RIGID, square.take(2), check).has(FindingType.TOO_FEW_CONTROLS))
        assertNull(ControlGeometryAssessment.assess(Model.RIGID, square.take(2), check).relativeConditioning)
    }

    @Test fun `analytic conditioning for planar and isotropic networks`() {
        // Square: principal second moments (1, 1, 0) of ρ² = 2, rotational information 1 − λ/ρ² = (½, ½, 1).
        val rigid = ControlGeometryAssessment.assess(Model.RIGID, square, check)
        assertEquals(0.5, rigid.relativeConditioning!!, 1e-14)
        assertTrue(rigid.solvable)
        assertFalse(rigid.has(FindingType.PLANAR_HANDEDNESS_UNRESOLVED))
        val similarity = ControlGeometryAssessment.assess(Model.SIMILARITY, square, check)
        assertEquals(0.5, similarity.relativeConditioning!!, 1e-14)
        assertTrue(similarity.has(FindingType.PLANAR_HANDEDNESS_UNRESOLVED))
        assertTrue(similarity.recommendations.any { it.type == RecommendationType.ADD_HEIGHT_VARIATION })
        // Regular octahedron: isotropic, perfectly conditioned, handedness resolved.
        val iso = ControlGeometryAssessment.assess(Model.SIMILARITY, octahedron, check)
        // Normalized rotational information 1 − ⅓ per axis against the unit translation (and scale) entries.
        assertEquals(2.0 / 3, iso.relativeConditioning!!, 1e-14)
        assertEquals(2.0 / 3, ControlGeometryAssessment.assess(Model.RIGID, octahedron, check).relativeConditioning!!, 1e-14)
        assertFalse(iso.has(FindingType.PLANAR_HANDEDNESS_UNRESOLVED))
        assertEquals(Classification.ADEQUATE, iso.classification)
        val spreads = iso.principalSpreadsM()
        for (s in spreads) assertEquals(sqrt(1.0 / 3), s, 1e-14)
        assertEquals(1.0, ControlGeometryAssessment.assess(Model.TRANSLATION, octahedron, check).relativeConditioning!!, 0.0)
        assertEquals(1.0, ControlGeometryAssessment.assess(Model.HEADING, square, check).relativeConditioning!!, 1e-14)
    }

    @Test fun `nearly collinear is poorly conditioned, not unsolvable`() {
        val nearly = controls(p(0.0, 0.0), p(15.0, 0.001), p(30.0, 0.0))
        val a = ControlGeometryAssessment.assess(Model.RIGID, nearly, check)
        assertEquals(Classification.POORLY_CONDITIONED, a.classification)
        assertTrue(a.relativeConditioning!! > 0.0 && a.relativeConditioning!! < 1e-6)
        assertTrue(a.recommendations.any { it.type == RecommendationType.ADD_CONTROL_OFF_LINE })
    }

    @Test fun `flat elongated network asks for height when tilt about the long axis is weak`() {
        // A 100 m by 0.5 m flat strip: rotation about its long (east) axis has a 0.25 m lever arm.
        val strip = controls(p(-50.0, -0.25), p(50.0, -0.25), p(50.0, 0.25), p(-50.0, 0.25), p(0.0, 0.0))
        val a = ControlGeometryAssessment.assess(Model.RIGID, strip, check)
        assertTrue(a.has(FindingType.POOR_CONDITIONING))
        assertTrue(a.recommendations.any { it.type == RecommendationType.ADD_HEIGHT_VARIATION })
    }

    @Test fun `critical and weakly controlled controls are identified`() {
        // Three collinear controls plus one off the line: removing the off-line control loses a rotation axis.
        val pts = controls(p(0.0, 0.0), p(10.0, 0.0), p(20.0, 0.0), p(10.0, 5.0))
        val a = ControlGeometryAssessment.assess(Model.RIGID, pts, check)
        val critical = a.findings.single { it.type == FindingType.CRITICAL_CONTROL }
        assertEquals(listOf("f3"), critical.ids)
        assertEquals(0.0, a.influence.single { it.id == "f3" }.localRedundancy!!, 1e-9)
        assertTrue(a.recommendations.single { it.type == RecommendationType.ADD_REDUNDANT_CONTROL_NEAR }.ids.contains("f3"))
        // Exactly determined rigid fit with three controls: no redundancy at all.
        // Three controls for a rigid fit: three redundant coordinates in total, yet every control is critical.
        val three = ControlGeometryAssessment.assess(Model.RIGID, square.take(3), check)
        assertEquals(3, three.redundancy)
        assertFalse(three.has(FindingType.NO_REDUNDANCY))
        assertEquals(listOf("f0", "f1", "f2"), three.findings.single { it.type == FindingType.CRITICAL_CONTROL }.ids)
        // A distant control in an otherwise compact network carries high leverage.
        val lever = controls(p(0.0, 0.0), p(1.0, 0.0), p(0.0, 1.0), p(1.0, 1.0), p(0.5, 0.5, 0.5), p(40.0, 40.0, 0.0))
        val b = ControlGeometryAssessment.assess(Model.RIGID, lever, check)
        val far = b.influence.single { it.id == "f5" }
        assertTrue(far.localRedundancy!! < 0.3)
        assertTrue(b.findings.any { it.type == FindingType.WEAKLY_CONTROLLED && "f5" in it.ids })
    }

    @Test fun `leverage sums to the parameter count and redundancy is bounded for every model`() {
        val random = Random(20261204)
        repeat(40) { trial ->
            val count = 4 + random.nextInt(10)
            val pts = (0 until count).map {
                val q = p(random.nextDouble(-50.0, 50.0), random.nextDouble(-50.0, 50.0), random.nextDouble(-5.0, 5.0))
                ControlPoint("f$it", q, q, random.nextDouble(0.05, 1.0))
            }
            for (model in Model.entries) {
                val a = ControlGeometryAssessment.assess(model, pts, check)
                assertTrue("$trial $model", a.solvable)
                assertEquals("$trial $model", model.parameterCount.toDouble(), a.influence.sumOf { it.leverage!! }, 1e-9)
                for (i in a.influence) assertTrue(i.localRedundancy!! in 0.0..1.0)
            }
        }
    }

    @Test fun `leverage and redundancy match an independent uncentred hat-matrix computation`() {
        val random = Random(4711)
        repeat(25) { trial ->
            val count = 4 + random.nextInt(6)
            val offset = if (trial % 2 == 0) 0.0 else 4.0e6
            val pts = (0 until count).map {
                val q = p(offset + random.nextDouble(-20.0, 20.0), offset / 3 + random.nextDouble(-20.0, 20.0),
                    random.nextDouble(-3.0, 3.0))
                ControlPoint("f$it", q, q, random.nextDouble(0.1, 1.0))
            }
            for (model in Model.entries) {
                val a = ControlGeometryAssessment.assess(model, pts, check)
                val ref = referenceHatBlocks(model, pts)
                for (i in pts.indices) {
                    val h = ref[i]
                    // Tolerance: the reference is uncentred about the first control (not the site origin), which keeps its
                    // normal equations well conditioned enough for a 1e-8 comparison of dimensionless traces.
                    assertEquals("$trial $model lev", h[0] + h[4] + h[8], a.influence[i].leverage!!, 1e-8)
                    val r = DoubleArray(9) { (if (it % 4 == 0) 1.0 else 0.0) - h[it] }
                    assertEquals("$trial $model red", symmetricEigen(r, 3).first.last().coerceIn(0.0, 1.0),
                        a.influence[i].localRedundancy!!, 1e-8)
                }
            }
        }
    }

    @Test fun `assessment is invariant to rigid motion, large offsets and weight scale`() {
        val random = Random(99)
        val base = (0 until 7).map {
            val q = p(random.nextDouble(-30.0, 30.0), random.nextDouble(-30.0, 30.0), random.nextDouble(-2.0, 2.0))
            ControlPoint("f$it", q, q, random.nextDouble(0.2, 1.0))
        }
        val angle = 1.234
        fun move(q: CalibrationPoint) = p(6.0e6 + cos(angle) * q.eastM - sin(angle) * q.northM,
            -4.0e6 + sin(angle) * q.eastM + cos(angle) * q.northM, 300.0 + q.upM)
        val moved = base.map { ControlPoint(it.id, move(it.source), it.target, it.weight * 1e-30) }
        for (model in Model.entries) {
            val a = ControlGeometryAssessment.assess(model, base, check)
            val b = ControlGeometryAssessment.assess(model, moved, controls(move(p(0.2, 0.3)), prefix = "c"))
            assertEquals(a.relativeConditioning!!, b.relativeConditioning!!, 1e-9)
            for (i in base.indices) {
                assertEquals(a.influence[i].leverage!!, b.influence[i].leverage!!, 1e-9)
                assertEquals(a.influence[i].localRedundancy!!, b.influence[i].localRedundancy!!, 1e-9)
            }
            assertEquals(a.classification, b.classification)
        }
        // Full 3-D rotation for the rigid model (heading is only invariant about up).
        val r = RigidTransform3D(doubleArrayOf(0.0, 0.0, 1.0, 1.0, 0.0, 0.0, 0.0, 1.0, 0.0), p(1.0e5, 2.0e5, 3.0))
        val rotated = base.map { ControlPoint(it.id, r.apply(it.source), it.target, it.weight) }
        val a = ControlGeometryAssessment.assess(Model.RIGID, base, check)
        val b = ControlGeometryAssessment.assess(Model.RIGID, rotated, check)
        assertEquals(a.relativeConditioning!!, b.relativeConditioning!!, 1e-12)
        for (i in base.indices) assertEquals(a.influence[i].localRedundancy!!, b.influence[i].localRedundancy!!, 1e-10)
    }

    @Test fun `footprint extrapolation, coverage and one-sided distribution`() {
        // Heading amplification at horizontal radius r from the centroid is √(1 + r²/(3ρₕ²)).
        val corners = listOf(p(-1.0, -1.0), p(1.0, -1.0), p(1.0, 1.0), p(-1.0, 1.0))
        val covered = ControlGeometryAssessment.assess(Model.HEADING, square, check, corners)
        assertEquals(sqrt(1.0 + 2.0 / (3 * 2.0)), covered.maxFootprintAmplification!!, 1e-12)
        assertEquals(0.0, covered.footprintOutsideFraction!!, 0.0)
        assertFalse(covered.has(FindingType.FOOTPRINT_EXTRAPOLATION))
        assertFalse(covered.has(FindingType.ONE_SIDED_DISTRIBUTION))

        val big = corners.map { p(it.eastM * 20, it.northM * 20) }
        val far = ControlGeometryAssessment.assess(Model.HEADING, square, check, big)
        assertEquals(sqrt(1.0 + 800.0 / 6.0), far.maxFootprintAmplification!!, 1e-10)
        assertEquals(1.0, far.footprintOutsideFraction!!, 0.0)
        assertTrue(far.has(FindingType.FOOTPRINT_EXTRAPOLATION) && far.has(FindingType.FOOTPRINT_OUTSIDE_CONTROL))
        assertTrue(far.recommendations.any { it.type == RecommendationType.DISTRIBUTE_ACROSS_MODEL })

        // All controls along the east edge of a 40 m footprint.
        val edge = controls(p(20.0, -20.0), p(20.0, 0.0, 1.0), p(20.0, 20.0), p(19.0, 10.0))
        val oneSided = ControlGeometryAssessment.assess(Model.RIGID, edge, check, big)
        assertTrue(oneSided.largestAzimuthGapDeg!! > 180.0)
        assertTrue(oneSided.has(FindingType.ONE_SIDED_DISTRIBUTION))
        assertTrue(oneSided.recommendations.any { it.type == RecommendationType.AVOID_SINGLE_EDGE })
        // Translation prediction does not depend on position.
        assertEquals(1.0, ControlGeometryAssessment.assess(Model.TRANSLATION, square, check, big).maxFootprintAmplification!!, 0.0)
    }

    @Test fun `checks, clusters and duplicates are descriptive`() {
        val noChecks = ControlGeometryAssessment.assess(Model.RIGID, octahedron)
        assertTrue(noChecks.has(FindingType.NO_CHECK_CONTROLS))
        assertEquals(Classification.WEAK, noChecks.classification)
        assertTrue(noChecks.recommendations.any { it.type == RecommendationType.ADD_CHECK_CONTROL })
        assertNull(noChecks.maxCheckAmplification)

        val outsideCheck = controls(p(5.0, 5.0), prefix = "c")
        val a = ControlGeometryAssessment.assess(Model.RIGID, octahedron, outsideCheck)
        assertEquals(listOf("c0"), a.findings.single { it.type == FindingType.CHECKS_OUTSIDE_FIT_HULL }.ids)
        assertEquals(Classification.ADEQUATE, a.classification)
        assertNotNull(a.maxCheckAmplification)
        assertTrue(a.maxCheckAmplification!! > 1.0)

        val dup = octahedron + ControlPoint("dup", p(1.0, 0.0), p(1.0, 0.0)) + ControlPoint("near", p(0.0, 1.01), p(0.0, 1.01))
        val b = ControlGeometryAssessment.assess(Model.RIGID, dup, check)
        assertEquals(setOf("f0", "dup"), b.findings.single { it.type == FindingType.DUPLICATE_COORDINATES }.ids.toSet())
        assertEquals(setOf("f2", "near"), b.findings.single { it.type == FindingType.CLUSTERED_CONTROLS }.ids.toSet())
        assertEquals(0.0, b.influence.single { it.id == "dup" }.nearestNeighbourM!!, 0.0)
    }

    @Test fun `invalid input is rejected explicitly`() {
        assertThrows(IllegalArgumentException::class.java) { ControlGeometryAssessment.assess(Model.RIGID, emptyList()) }
        assertThrows(IllegalArgumentException::class.java) {
            ControlGeometryAssessment.assess(Model.RIGID, octahedron, controls(p(0.0, 0.0)))
        }
        assertThrows(IllegalArgumentException::class.java) { ControlGeometryAssessment.Criteria(minLocalRedundancy = 1.5) }
        assertThrows(IllegalArgumentException::class.java) { ControlGeometryAssessment.Criteria(maxFootprintAmplification = 0.5) }
        assertThrows(IllegalArgumentException::class.java) {
            ControlGeometryAssessment.assess(Model.RIGID, octahedron + octahedron.first(), check)
        }
    }

    @Test fun `results are deterministic and defensively copied`() {
        val a = ControlGeometryAssessment.assess(Model.SIMILARITY, octahedron, check)
        val b = ControlGeometryAssessment.assess(Model.SIMILARITY, octahedron, check)
        assertEquals(a.findings.toString(), b.findings.toString())
        assertEquals(a.influence.map { it.leverage }, b.influence.map { it.leverage })
        a.principalSpreadsM()[0] = -1.0
        assertTrue(a.principalSpreadsM()[0] > 0)
    }

    /** Uncentred, unnormalized reference: rotation about the first control, translation at that control, explicit
     * 3n × p design and Gauss–Jordan inverse of AᵀWA. Returns ωᵢ-weighted diagonal hat blocks Aᵢ (AᵀWA)⁻¹ Aᵢᵀ wᵢ. */
    @Test fun `neighbour distances match an exact reference at ordinary and underflowing scales`() {
        // At 1e-150 m the squared distances underflow, which exercises the exact fallback path.
        for (scale in listOf(1.0, 1e-150)) {
            val r = Random(11)
            val pts = (0 until 60).map {
                p(r.nextDouble(-40.0, 40.0) * scale, r.nextDouble(-40.0, 40.0) * scale, r.nextDouble(-2.0, 2.0) * scale)
            } + listOf(p(3.0 * scale, 4.0 * scale), p(3.0 * scale, 4.0 * scale))
            val a = ControlGeometryAssessment.assess(Model.TRANSLATION, controls(*pts.toTypedArray()))
            for ((i, q) in pts.withIndex()) {
                val expected = pts.indices.filter { it != i }.minOf { j ->
                    val o = pts[j]; Math.hypot(Math.hypot(q.eastM - o.eastM, q.northM - o.northM), q.upM - o.upM) }
                val got = a.influence[i].nearestNeighbourM!!
                if (expected == 0.0) assertEquals(0.0, got, 0.0) else assertEquals(1.0, got / expected, 1e-12)
            }
            assertEquals(listOf("f60", "f61"), a.findings.single { it.type == FindingType.DUPLICATE_COORDINATES }.ids)
        }
    }

    private fun referenceHatBlocks(model: Model, pts: List<ControlPoint>): List<DoubleArray> {
        val o = pts.first().source
        val pc = model.parameterCount
        fun rows(q: CalibrationPoint): Array<DoubleArray> {
            val a = doubleArrayOf(q.eastM - o.eastM, q.northM - o.northM, q.upM - o.upM)
            return Array(3) { r ->
                DoubleArray(pc) { c ->
                    when {
                        c < 3 -> if (c == r) 1.0 else 0.0
                        model == Model.HEADING -> when (r) { 0 -> a[1]; 1 -> -a[0]; else -> 0.0 }
                        c < 6 -> { // δθ × a
                            val t = DoubleArray(3).also { it[c - 3] = 1.0 }
                            doubleArrayOf(t[1] * a[2] - t[2] * a[1], t[2] * a[0] - t[0] * a[2], t[0] * a[1] - t[1] * a[0])[r]
                        }
                        else -> a[r]
                    }
                }
            }
        }
        val n = Array(pc) { DoubleArray(pc) }
        for (pt in pts) { val a = rows(pt.source); for (r in 0 until pc) for (s in 0 until pc) n[r][s] += pt.weight * (0..2).sumOf { a[it][r] * a[it][s] } }
        val inv = invert(n)
        return pts.map { pt ->
            val a = rows(pt.source)
            DoubleArray(9) { k -> pt.weight * (0 until pc).sumOf { x -> (0 until pc).sumOf { y -> a[k / 3][x] * inv[x][y] * a[k % 3][y] } } }
        }
    }

    private fun invert(m: Array<DoubleArray>): Array<DoubleArray> {
        val n = m.size
        val a = Array(n) { i -> DoubleArray(2 * n) { j -> if (j < n) m[i][j] else if (j - n == i) 1.0 else 0.0 } }
        for (c in 0 until n) {
            val pivot = (c until n).maxBy { abs(a[it][c]) }
            val t = a[c]; a[c] = a[pivot]; a[pivot] = t
            val d = a[c][c]
            for (j in 0 until 2 * n) a[c][j] /= d
            for (r in 0 until n) if (r != c) { val f = a[r][c]; for (j in 0 until 2 * n) a[r][j] -= f * a[c][j] }
        }
        return Array(n) { i -> DoubleArray(n) { j -> a[i][j + n] } }
    }
}
