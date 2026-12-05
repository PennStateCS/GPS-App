package io.github.pennstatecs.geokit.geometry

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.random.Random

class Affine3Test {
    private fun close(a: Vector3, b: Vector3, tol: Double) = assertTrue("$a vs $b", (a - b).norm <= tol)

    /** Independent 4×4 row-major product, written out without Affine3. */
    private fun mul4(a: DoubleArray, b: DoubleArray) = DoubleArray(16) { k -> (0..3).sumOf { a[(k / 4) * 4 + it] * b[it * 4 + k % 4] } }
    private fun apply4(m: DoubleArray, p: Vector3) = Vector3(
        m[0] * p.x + m[1] * p.y + m[2] * p.z + m[3], m[4] * p.x + m[5] * p.y + m[6] * p.z + m[7], m[8] * p.x + m[9] * p.y + m[10] * p.z + m[11])

    private fun randomAffine(r: Random, scale: Double = 3.0) =
        Affine3(DoubleArray(9) { r.nextDouble(-scale, scale) }, Vector3(r.nextDouble(-100.0, 100.0), r.nextDouble(-100.0, 100.0), r.nextDouble(-100.0, 100.0)))

    @Test fun identityChangesNothing() {
        val p = Vector3(1.5, -2.0, 7.25)
        assertEquals(p, Affine3.IDENTITY.applyPoint(p))
        assertEquals(1.0, Affine3.IDENTITY.determinant, 0.0)
        assertNotNull(Affine3.IDENTITY.toSimilarity())
        val a = randomAffine(Random(1))
        assertEquals(0.0, (Affine3.IDENTITY * a).maxDifference(a).first, 0.0)
        assertEquals(0.0, (a * Affine3.IDENTITY).maxDifference(a).second, 0.0)
    }

    @Test fun quarterTurnsAboutEachAxisMoveTheBasisVectors() {
        val x = Affine3.rotationAbout(Vector3.ZERO, Rotation3.fromAxisAngle(Vector3.X, PI / 2))
        val y = Affine3.rotationAbout(Vector3.ZERO, Rotation3.fromAxisAngle(Vector3.Y, PI / 2))
        val z = Affine3.rotationAbout(Vector3.ZERO, Rotation3.fromAxisAngle(Vector3.Z, PI / 2))
        close(x.applyPoint(Vector3.Y), Vector3.Z, 1e-15); close(x.applyPoint(Vector3.Z), -Vector3.Y, 1e-15)
        close(y.applyPoint(Vector3.Z), Vector3.X, 1e-15); close(y.applyPoint(Vector3.X), -Vector3.Z, 1e-15)
        close(z.applyPoint(Vector3.X), Vector3.Y, 1e-15); close(z.applyPoint(Vector3.Y), -Vector3.X, 1e-15)
    }

    @Test fun rotationAndScaleAboutAPivotKeepThePivotFixed() {
        val pivot = Vector3(12.0, -4.0, 3.0)
        val r = Rotation3.fromAxisAngle(Vector3(1.0, 2.0, 3.0).unit(), 0.7)
        val rot = Affine3.rotationAbout(pivot, r); val sc = Affine3.scaleAbout(pivot, 1.5)
        close(rot.applyPoint(pivot), pivot, 1e-13); close(sc.applyPoint(pivot), pivot, 1e-13)
        val p = Vector3(3.0, 8.0, -1.0)
        close(rot.applyPoint(p), pivot + r.apply(p - pivot), 1e-13)
        close(sc.applyPoint(p), pivot + (p - pivot) * 1.5, 1e-13)
        assertThrows(IllegalArgumentException::class.java) { Affine3.scaleAbout(pivot, 0.0) }
    }

    @Test fun compositionMatchesSequentialApplicationAndAnIndependentMatrixProduct() {
        val r = Random(7)
        repeat(50) {
            val a = randomAffine(r); val b = randomAffine(r); val p = Vector3(r.nextDouble(-10.0, 10.0), r.nextDouble(-10.0, 10.0), r.nextDouble(-10.0, 10.0))
            close((a * b).applyPoint(p), a.applyPoint(b.applyPoint(p)), 1e-10)
            val m = mul4(a.homogeneousRowMajor(), b.homogeneousRowMajor())
            close(apply4(m, p), (a * b).applyPoint(p), 1e-10)
            val c = Affine3.fromHomogeneousRowMajor(m)
            assertTrue((a * b).maxDifference(c).first < 1e-12)
        }
    }

    @Test fun inverseRoundTripsGeneralMapsAndRefusesSingularOnes() {
        val r = Random(11)
        repeat(50) {
            val a = randomAffine(r); val inv = a.inverse() ?: return@repeat
            val p = Vector3(r.nextDouble(-50.0, 50.0), r.nextDouble(-50.0, 50.0), r.nextDouble(-50.0, 50.0))
            // Error grows with the condition number; random 3×3 matrices are moderately conditioned.
            close(inv.applyPoint(a.applyPoint(p)), p, 1e-7)
        }
        val nonUniform = Affine3.diagonal(0.3048, 0.3048, 1.0) * Affine3.translation(Vector3(5.0, 6.0, 7.0))
        close(nonUniform.inverse()!!.applyPoint(nonUniform.applyPoint(Vector3(1.0, 2.0, 3.0))), Vector3(1.0, 2.0, 3.0), 1e-13)
        assertNull(Affine3(doubleArrayOf(1.0, 2.0, 3.0, 2.0, 4.0, 6.0, 0.0, 1.0, 1.0), Vector3.ZERO).inverse())
        assertNull(Affine3(DoubleArray(9), Vector3.X).inverse())
        // Extreme but regular scales still invert (the adjugate is formed on a scaled copy).
        val tiny = Affine3.diagonal(1e-200, 1e-200, 1e-200)
        close(tiny.inverse()!!.applyPoint(Vector3(1e-200, 0.0, 0.0)), Vector3.X, 1e-12)
    }

    @Test fun normalsStayPerpendicularToTransformedSurfacesUnderNonUniformScale() {
        val a = Affine3(doubleArrayOf(2.0, 0.3, 0.0, 0.0, 0.5, 0.1, 0.2, 0.0, 3.0), Vector3(1.0, 1.0, 1.0))
        val t1 = Vector3(1.0, 1.0, 0.0); val t2 = Vector3(0.0, 1.0, 1.0)
        val n = t1.cross(t2).unit()
        val nn = a.applyNormal(n)!!
        assertEquals(0.0, nn.dot(a.applyVector(t1)), 1e-12); assertEquals(0.0, nn.dot(a.applyVector(t2)), 1e-12)
        assertEquals(1.0, nn.norm, 1e-12)
        // Keeps the side: same orientation as the transformed tangent cross product (det > 0).
        assertTrue(nn.dot(a.applyVector(t1).cross(a.applyVector(t2))) > 0)
        val mirror = Affine3.diagonal(-1.0, 1.0, 1.0)
        assertTrue(mirror.isReflection); assertFalse(a.isReflection)
    }

    @Test fun transformedBoxEqualsTheBoxOfTheTransformedCorners() {
        val r = Random(3)
        repeat(30) {
            val a = randomAffine(r)
            val box = Box3(Vector3(-1.0, -2.0, 0.5), Vector3(r.nextDouble(0.0, 4.0), r.nextDouble(-1.0, 3.0), r.nextDouble(1.0, 9.0)))
            val exact = a.transformBox(box); val corners = Box3.of(box.corners().map(a::applyPoint))
            close(exact.min, corners.min, 1e-12); close(exact.max, corners.max, 1e-12)
        }
        assertThrows(IllegalArgumentException::class.java) { Box3(Vector3.X, Vector3.ZERO) }
    }

    @Test fun similarityIsRecognisedOnlyForUniformScaleTimesRotation() {
        val s = SimilarityTransform3(1.25, Rotation3.fromAxisAngle(Vector3(0.0, 0.6, 0.8), 1.1), Vector3(3.0, 2.0, 1.0))
        val back = Affine3.of(s).toSimilarity()!!
        assertEquals(1.25, back.scale, 1e-13)
        close(back.applyPoint(Vector3(4.0, 5.0, 6.0)), s.applyPoint(Vector3(4.0, 5.0, 6.0)), 1e-12)
        assertNull(Affine3.diagonal(1.0, 1.0, 0.999).toSimilarity())
        assertNull(Affine3.diagonal(-1.0, -1.0, -1.0).toSimilarity())
    }

    @Test fun homogeneousLayoutsAndGltfTrsAgree() {
        val q = Rotation3.fromAxisAngle(Vector3(1.0, 1.0, 0.0).unit(), 0.4)
        val trs = Affine3.fromTrs(Vector3(1.0, 2.0, 3.0), q, Vector3(2.0, 0.5, 1.0))
        val p = Vector3(0.3, -0.7, 2.0)
        // glTF: M = T·R·S, so M·p = t + R·(S·p).
        close(trs.applyPoint(p), Vector3(1.0, 2.0, 3.0) + q.apply(Vector3(0.6, -0.35, 2.0)), 1e-14)
        val col = trs.homogeneousColumnMajor()
        assertEquals(1.0, col[12], 0.0); assertEquals(2.0, col[13], 0.0); assertEquals(3.0, col[14], 0.0)
        assertTrue(Affine3.fromHomogeneousColumnMajor(col).maxDifference(trs).let { it.first == 0.0 && it.second == 0.0 })
        assertThrows(IllegalArgumentException::class.java) {
            Affine3.fromHomogeneousRowMajor(DoubleArray(16).also { it[15] = 2.0 })
        }
    }

    @Test fun rebasedMapsRelativeCoordinatesToRelativeCoordinates() {
        val a = randomAffine(Random(5)); val so = Vector3(500_000.0, 4_400_000.0, 300.0); val to = Vector3(-7.0, 3.0, 1.0)
        val p = Vector3(12.0, -3.0, 2.0)
        close(a.rebased(so, to).applyPoint(p), a.applyPoint(so + p) - to, 1e-6)
    }

    @Test fun pivotAdjustmentRewritesAboutAnyPivotAndComposesIncrements() {
        val adj = PivotAdjustment(Vector3(10.0, 20.0, 0.0), Rotation3.fromAxisAngle(Vector3.Z, 0.2), 1.001, Vector3(0.005, -0.002, 0.001))
        val p = Vector3(13.0, 17.0, 4.0)
        close(adj.applyPoint(p), adj.pivot + adj.rotation.apply(p - adj.pivot) * 1.001 + adj.translation, 1e-13)
        val moved = adj.aboutPivot(Vector3(-100.0, 5.0, 2.0))
        close(moved.applyPoint(p), adj.applyPoint(p), 1e-12)
        val next = PivotAdjustment(Vector3(0.0, 0.0, 0.0), Rotation3.fromAxisAngle(Vector3.X, -0.05), 1.0, Vector3(1.0, 0.0, 0.0))
        close(adj.then(next).applyPoint(p), next.applyPoint(adj.applyPoint(p)), 1e-12)
        close(adj.inverse().applyPoint(adj.applyPoint(p)), p, 1e-12)
        assertThrows(IllegalArgumentException::class.java) { PivotAdjustment(Vector3.ZERO, scale = -1.0) }
    }

    @Test fun repeatedSmallIncrementsAccumulateWithoutDrift() {
        val step = PivotAdjustment(Vector3(3.0, 4.0, 0.0), Rotation3.fromAxisAngle(Vector3.Z, 2 * PI / 360))
        var total = PivotAdjustment(Vector3(3.0, 4.0, 0.0))
        repeat(360) { total = total.then(step) }
        val p = Vector3(50.0, -20.0, 1.0)
        close(total.applyPoint(p), p, 1e-11)
        // A millimetre nudge applied 1000 times is a metre.
        val nudge = PivotAdjustment(Vector3.ZERO, translation = Vector3(0.001, 0.0, 0.0))
        var n = PivotAdjustment(Vector3.ZERO); repeat(1000) { n = n.then(nudge) }
        assertEquals(1.0, n.translation.x, 1e-12)
    }

    @Test fun absoluteAndRelativePlacementsConvertBothWays() {
        val r = Random(9)
        val from = Affine3.of(SimilarityTransform3(1.0, Rotation3.fromAxisAngle(Vector3.Z, 0.3), Vector3(5.0, 6.0, 0.0)))
        val to = Affine3.of(SimilarityTransform3(1.0, Rotation3.fromAxisAngle(Vector3.Z, 0.35), Vector3(5.1, 6.0, 0.2)))
        val d = PivotAdjustment.frameIncrement(from, to)!!; val m = PivotAdjustment.modelIncrement(from, to)!!
        repeat(10) {
            val p = Vector3(r.nextDouble(-9.0, 9.0), r.nextDouble(-9.0, 9.0), r.nextDouble(-9.0, 9.0))
            close(d.applyPoint(from.applyPoint(p)), to.applyPoint(p), 1e-12)
            close(from.applyPoint(m.applyPoint(p)), to.applyPoint(p), 1e-12)
        }
        assertNull(PivotAdjustment.frameIncrement(Affine3(DoubleArray(9), Vector3.ZERO), to))
        // Same increment whichever way it is expressed: frame-side D and model-side M are conjugate.
        assertTrue((from * m).maxDifference(d * from).first < 1e-12)
        assertTrue(abs(d.determinant - 1.0) < 1e-12)
    }
}
