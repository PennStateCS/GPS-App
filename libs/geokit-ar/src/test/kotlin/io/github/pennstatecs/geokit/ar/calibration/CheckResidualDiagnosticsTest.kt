package io.github.pennstatecs.geokit.ar.calibration

import org.junit.Assert.*
import org.junit.Test

class CheckResidualDiagnosticsTest {
    private fun p(e:Double,n:Double,u:Double=0.0)=CalibrationPoint(e,n,u)
    private fun report(vararg deltas:CalibrationPoint):ResidualReport =
        ControlPointCalibration.evaluate(HeadingTransform(0.0,p(0.0,0.0)),
            deltas.mapIndexed { i,d -> ControlPoint("c$i",p(0.0,0.0),d) })

    @Test fun signedMeanRetainsDirectionAndDoesNotUseWeights() {
        val r=ControlPointCalibration.evaluate(HeadingTransform(0.0,p(0.0,0.0)),
            listOf(ControlPoint("a",p(0.0,0.0),p(2.0,-4.0,6.0),100.0),
                ControlPoint("b",p(0.0,0.0),p(0.0,2.0,-2.0),1.0)))
        val mean=CheckResidualDiagnostics.signedMean(r)
        assertEquals(1.0,mean.eastM,1e-12)
        assertEquals(-1.0,mean.northM,1e-12)
        assertEquals(2.0,mean.upM,1e-12)
        val warnings=CheckResidualDiagnostics.warnings("Heading",r,r,.1)
        assertTrue(warnings.any { it.contains("E +1.000 m, N -1.000 m") })
        assertTrue(warnings.any { it.contains("vertical check residual +2.000 m") })
    }

    @Test fun opposingResidualsDoNotSuggestCommonOffset() {
        val r=report(p(1.0,-2.0,3.0),p(-1.0,2.0,-3.0))
        val mean=CheckResidualDiagnostics.signedMean(r)
        assertEquals(0.0,mean.eastM,0.0)
        assertEquals(0.0,mean.northM,0.0)
        assertEquals(0.0,mean.upM,0.0)
        assertTrue(CheckResidualDiagnostics.warnings("Heading",r,r,.1).isEmpty())
        assertTrue(r.spatialRmsM>3.0)
    }

    @Test fun singleCheckDoesNotEstablishMeanPattern() {
        val r=report(p(2.0,0.0,-2.0))
        assertTrue(CheckResidualDiagnostics.warnings("Heading",r,r,.1).isEmpty())
    }

    @Test fun worseningHorizontalOrVerticalComponentIsNotHiddenByBetter3dRms() {
        val before=report(p(4.0,0.0,0.0))
        val after=report(p(0.0,0.0,3.0))
        assertTrue(CheckResidualDiagnostics.warnings("Heading",before,after,.1)
            .contains("Heading worsens vertical check-point RMS despite non-increasing 3D RMS"))
        assertFalse(CheckResidualDiagnostics.warnings("Heading",before,after,.1)
            .any { it.contains("worsens horizontal") })
        assertTrue(CheckResidualDiagnostics.warnings("Heading",report(p(0.0,0.0,4.0)),report(p(3.0,0.0,0.0)),.1)
            .contains("Heading worsens horizontal check-point RMS despite non-increasing 3D RMS"))
    }

    @Test fun meanRemainsFiniteForExtremeRepresentableResiduals() {
        val r=report(p(1e307,0.0),p(1e307,0.0))
        assertEquals(1e307,CheckResidualDiagnostics.signedMean(r).eastM,1e292)
    }
}
