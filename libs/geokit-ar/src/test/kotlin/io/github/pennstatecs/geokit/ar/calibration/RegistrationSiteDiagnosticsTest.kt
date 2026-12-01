package io.github.pennstatecs.geokit.ar.calibration

import org.junit.Assert.*
import org.junit.Test

class RegistrationSiteDiagnosticsTest {
    private fun p(e:Double,n:Double,u:Double=0.0)=CalibrationPoint(e,n,u)
    private val identity=HeadingTransform(0.0,p(0.0,0.0))
    private val square=listOf(p(0.0,0.0),p(10.0,0.0),p(10.0,10.0),p(0.0,10.0))

    @Test fun headingContributionMatchesIndependentSmallAngleCalculation() {
        // 0.01 rad = 0.572957795... degrees; at 100 m first-order displacement is 1 m.
        val degrees=0.5729577951308232
        assertEquals(1.0,RegistrationSiteDiagnostics.headingContributionM(degrees,100.0),1e-12)
        assertEquals(10.0,RegistrationSiteDiagnostics.headingContributionM(degrees,1000.0),1e-12)
        assertEquals(0.0,RegistrationSiteDiagnostics.headingContributionM(degrees,0.0),0.0)
    }

    @Test fun radialTrendDetectsUniformScaleWithCommonOffsetAndIgnoresWeights() {
        val checks=square.mapIndexed { i,v ->
            ControlPoint("c$i",v,p(1.002*v.eastM+3,1.002*v.northM-4,10.0),if(i==0)1000.0 else 1.0)
        }
        assertEquals(2000.0,RegistrationSiteDiagnostics.radialTrendPpm(identity,checks,.1)!!,1e-8)
        assertTrue(RegistrationSiteDiagnostics.scaleWarning("Heading",identity,checks,.1,.1)!!
            .contains("+2000.0 ppm"))
        assertNull(RegistrationSiteDiagnostics.scaleWarning("Heading",identity,checks,.1,.3))
    }

    @Test fun radialTrendDoesNotConfuseTranslationOrTangentialResidualsWithScale() {
        val translated=square.mapIndexed { i,v -> ControlPoint("c$i",v,p(v.eastM+10,v.northM-20)) }
        val tangential=square.mapIndexed { i,v ->
            ControlPoint("c$i",v,p(v.eastM+.02*v.northM,v.northM-.02*v.eastM))
        }
        assertEquals(0.0,RegistrationSiteDiagnostics.radialTrendPpm(identity,translated,.1)!!,1e-10)
        assertEquals(0.0,RegistrationSiteDiagnostics.radialTrendPpm(identity,tangential,.1)!!,1e-8)
    }

    @Test fun radialTrendUsesCorrectedAxesAndLargeCoordinateOffsets() {
        val h=HeadingTransform(90.0,p(0.0,0.0))
        val checks=square.mapIndexed { i,v ->
            val source=p(500000+v.eastM,4500000+v.northM)
            // Independent clockwise 90-degree formula, then 0.1% shrink.
            ControlPoint("c$i",source,p(.999*source.northM,-.999*source.eastM))
        }
        assertEquals(-1000.0,RegistrationSiteDiagnostics.radialTrendPpm(h,checks,.1)!!,1e-3)
    }

    @Test fun radialTrendUnavailableWithoutEnoughSpread() {
        val checks=square.mapIndexed { i,v -> ControlPoint("c$i",v,v) }
        assertNull(RegistrationSiteDiagnostics.radialTrendPpm(identity,checks.take(2),.1))
        assertNull(RegistrationSiteDiagnostics.radialTrendPpm(identity,checks,100.0))
        assertNull(RegistrationSiteDiagnostics.radialTrendPpm(identity,
            List(3){ ControlPoint("c$it",p(1.0,1.0),p(2.0,2.0)) },.1))
    }

    @Test fun poorHeldOutGeometryAndLongLeverArmAreReported() {
        val fit=listOf(ControlPoint("a",p(-1.0,0.0),p(-1.0,0.0)),
            ControlPoint("b",p(0.0,0.0),p(0.0,.03)),
            ControlPoint("c",p(1.0,0.0),p(1.0,-.01)))
        val check=listOf(ControlPoint("far",p(500.0,0.0),p(500.0,0.0)))
        val r=RegistrationAssessment.calculate(fit,check,.75,RegistrationQuality.Criteria())
        assertNotNull(r.quality.heading!!.uncertainty)
        assertTrue(r.assessment.warnings.any { it.contains("2 of 3 held-out fits unavailable") })
        assertTrue(r.assessment.warnings.any { it.contains("Heading-only conditional 1-sigma") })
        assertTrue(r.assessment.warnings.any { it.contains("farthest independent check") })
    }

    @Test fun independentScaleTrendDoesNotChangeRegistrationScaleOrFit() {
        val fit=square.mapIndexed { i,v -> ControlPoint("f$i",v,v) }
        val checks=square.mapIndexed { i,v ->
            val source=p(20+v.eastM,20+v.northM)
            ControlPoint("c$i",source,p(1.002*source.eastM,1.002*source.northM))
        }
        val result=RegistrationAssessment.calculate(fit,checks,.1,RegistrationQuality.Criteria())
        assertEquals(0.0,result.heading!!.fitResiduals.spatialRmsM,1e-12)
        assertEquals(0.0,result.horizontalScaleDiscrepancyPpm!!,1e-12)
        assertTrue(result.assessment.warnings.any { it.startsWith("Heading: independent-check radial trend +2000.0 ppm") })
    }
}
