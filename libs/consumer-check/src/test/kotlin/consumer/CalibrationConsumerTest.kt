package consumer
import io.github.pennstatecs.geokit.accuracy.CartesianCovariance
import io.github.pennstatecs.geokit.stats.WeightedLeastSquares
import io.github.pennstatecs.geokit.ar.calibration.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class CalibrationConsumerTest {
    @Test fun publishedMathApis() {
        assertEquals(4.0,CartesianCovariance(1.0,4.0,9.0,0.0,0.0,0.0).ecefToEnu(0.0,0.0).xx,1e-12)
        assertEquals(2.0,WeightedLeastSquares.solve(arrayOf(doubleArrayOf(1.0)),doubleArrayOf(2.0),doubleArrayOf(1.0)).parameters()[0],1e-12)
        val a=CalibrationPoint(0.0,0.0,0.0)
        val b=CalibrationPoint(1.0,2.0,3.0)
        assertEquals(1.0,ControlPointCalibration.fitTranslation(listOf(ControlPoint("a",a,b))).transform.translation.eastM,1e-12)
    }

    /** geokit-ar's calibration API hands consumers geokit-core types (api dependency) and its typed geometry failure. */
    @Test fun calibrationUncertaintyAndGeometryFailures() {
        val pts=listOf(
            ControlPoint("a",CalibrationPoint(0.0,0.0,0.0),CalibrationPoint(10.0,5.0,1.0)),
            ControlPoint("b",CalibrationPoint(20.0,0.0,0.0),CalibrationPoint(30.0,5.0,1.0)),
            ControlPoint("c",CalibrationPoint(0.0,20.0,0.0),CalibrationPoint(10.01,25.0,1.0)))
        val u=CalibrationDiagnostics.uncertainty(pts,heading=true,absoluteWeights=true)!!
        val c:CartesianCovariance=u.propagated(u.centroid)
        assertTrue(c.xx>0.0)
        assertEquals(16,u.centredParameterCovariance().size)
        val e=assertThrows(IllegalArgumentException::class.java){ControlPointCalibration.fitHeading(pts.take(1))}
        assertTrue(e is InsufficientControlGeometryException)
        assertEquals(3,RigidCalibration.fit(pts).fitResiduals.residuals.size)
    }

    @Test fun rigidCalibrationUncertainty() {
        val pts=listOf(
            ControlPoint("a",CalibrationPoint(0.0,0.0,0.0),CalibrationPoint(1.0,2.0,0.5)),
            ControlPoint("b",CalibrationPoint(20.0,0.0,0.0),CalibrationPoint(21.01,2.0,0.5)),
            ControlPoint("c",CalibrationPoint(0.0,20.0,0.0),CalibrationPoint(1.0,21.99,0.5)),
            ControlPoint("d",CalibrationPoint(0.0,0.0,15.0),CalibrationPoint(1.0,2.0,15.51)))
        val u=RigidCalibrationDiagnostics.uncertainty(pts,absoluteWeights=true)
        val far:CartesianCovariance=u.propagated(CalibrationPoint(500.0,0.0,0.0))
        assertTrue(far.yy>u.propagated(u.centroid).yy)                       // rotation error grows with the lever arm
        assertEquals(9,u.rotationCovarianceRad2().size)
        assertTrue(!RigidCalibrationDiagnostics.rotationObservability(pts).rankDeficient)
        val line=(0..3).map{ControlPoint("l$it",CalibrationPoint(it*10.0,0.0,0.0),CalibrationPoint(it*10.0,1.0,0.0))}
        assertTrue(RigidCalibrationDiagnostics.rotationObservability(line).rankDeficient)
    }
    @Test fun publishedSimilarityKeepsScaleExplicitAndEvaluatesSeparateChecks() {
        fun pair(id: String, x: Double, y: Double, z: Double) = ControlPoint(id,
            CalibrationPoint(x, y, z), CalibrationPoint(5.0 - 2.0*y, 7.0 + 2.0*x, 2.0*z))
        val fit = SimilarityCalibration.fit(listOf(pair("a",0.0,0.0,0.0),
            pair("b",2.0,0.0,0.0), pair("c",0.0,3.0,0.0)), .95, 1.05)
        assertTrue(fit.scaleOutsideRange)
        assertEquals(2.0, fit.transform.scale, 1e-12)
        assertEquals(0.0, SimilarityCalibration.evaluate(fit.transform,
            listOf(pair("check",3.0,2.0,8.0))).maxSpatialM, 1e-11)
    }

    @Test fun publishedGeometryAssessmentDistinguishesModels() {
        val line=(0..3).map{ControlPoint("l$it",CalibrationPoint(it*10.0,0.0,0.0),CalibrationPoint(it*10.0,0.0,0.0))}
        val heading=ControlGeometryAssessment.assess(ControlGeometryAssessment.Model.HEADING,line)
        val rigid=ControlGeometryAssessment.assess(ControlGeometryAssessment.Model.RIGID,line)
        assertTrue(heading.solvable)
        assertTrue(!rigid.solvable)
        assertTrue(rigid.recommendations.any{it.type==ControlGeometryAssessment.RecommendationType.ADD_CONTROL_OFF_LINE})
    }

    @Test fun publishedTransformComparisonUsesRelativeRotation() {
        val a=ComparableTransform.of(HeadingTransform(359.0,CalibrationPoint(0.0,0.0,0.0)))
        val b=ComparableTransform.of(HeadingTransform(1.0,CalibrationPoint(0.0,0.0,0.0)))
        val d=TransformComparison.compare(a,b,listOf(CalibrationPoint(0.0,100.0,0.0)))
        assertEquals(2.0,d.headingDifferenceDeg!!,1e-12)
        assertEquals(2.0,d.rotationAngleDeg,1e-12)
    }

    @Test fun publishedCandidateAssistanceIsAdvisory() {
        val line=(0..2).map{ControlPoint("l$it",CalibrationPoint(it*10.0,0.0,0.0),CalibrationPoint(it*10.0,0.0,0.0))}
        val ranked=ControlCandidateAssistance.rank(ControlGeometryAssessment.Model.RIGID,line,emptyList(),
            listOf(ControlCandidateAssistance.Candidate("off",CalibrationPoint(10.0,8.0,0.0))))
        assertEquals(ControlCandidateAssistance.SuggestedRole.FIT,ranked.single().role)
        assertTrue(ControlCandidateAssistance.Reason.MAKES_SOLVABLE in ranked.single().reasons)
    }
}
