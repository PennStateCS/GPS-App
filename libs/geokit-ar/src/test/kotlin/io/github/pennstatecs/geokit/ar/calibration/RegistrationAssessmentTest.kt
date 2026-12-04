package io.github.pennstatecs.geokit.ar.calibration

import org.junit.Assert.*
import org.junit.Test

class RegistrationAssessmentTest {
    private fun p(e:Double,n:Double,u:Double=0.0)=CalibrationPoint(e,n,u)
    @Test fun fitsKnownHeadingWithoutUsingIndependentChecks() {
        val expected=HeadingTransform(35.0,p(2.0,-3.0,4.0))
        val fit=listOf(p(0.0,0.0),p(10.0,0.0),p(0.0,8.0)).mapIndexed { i,v ->
            ControlPoint("fit$i",v,expected.apply(v))
        }
        val check=listOf(ControlPoint("check",p(3.0,3.0),p(99.0,99.0)))
        val r=RegistrationAssessment.calculate(fit,check,.1,RegistrationQuality.Criteria())
        assertEquals(35.0,r.heading!!.transform.headingDeg,1e-9)
        assertEquals(0.0,r.heading!!.fitResiduals.spatialRmsM,1e-9)
        assertTrue(r.assessment.headingCheck!!.spatialRmsM>10)
        assertEquals("check",r.assessment.headingCheck!!.residuals.single().id)
    }
    @Test fun emptyFitDoesNotInvokeSolver() {
        val r=RegistrationAssessment.calculate(emptyList(),emptyList(),.1,RegistrationQuality.Criteria())
        assertNull(r.translation); assertNull(r.heading)
        assertEquals(0,r.fitCount)
    }

    @Test fun scaleDiscrepancyVisibleEvenWhenRigidResidualPasses() {
        val source=listOf(p(100.0,0.0),p(-100.0,0.0),p(0.0,100.0),p(0.0,-100.0))
        val fit=source.mapIndexed { i,v -> ControlPoint("p$i",v,p(v.eastM/1.001,v.northM/1.001)) }
        val check=listOf(ControlPoint("check",p(200.0,0.0),p(200.0/1.001,0.0)))
        val result=RegistrationAssessment.calculate(fit,check,.1,RegistrationQuality.Criteria())
        assertEquals(.0999000999000999,result.heading!!.fitResiduals.spatialRmsM,1e-12)
        assertEquals(1000.0,result.horizontalScaleDiscrepancyPpm!!,1e-8)
        assertEquals(.1998001998001998,result.scaleDisplacementM(200.0)!!,1e-12)
        assertEquals(0.0,result.heading!!.transform.headingDeg,1e-9)
        val withoutCheck=RegistrationAssessment.calculate(fit,emptyList(),.1,RegistrationQuality.Criteria())
        assertEquals(result.horizontalScaleDiscrepancyPpm,withoutCheck.horizontalScaleDiscrepancyPpm)
    }
    @Test fun diagnosticsHonorCallerFloorBelowLibraryDefault() {
        // RMS radius = 0.004 m, well below the public diagnostics' default 0.01 m.
        // Removing any one control leaves a radius > 0.003 m, above the requested 0.001 m.
        val fit=listOf(p(-.004,0.0),p(.004,0.0),p(0.0,-.004),p(0.0,.004))
            .mapIndexed { i,v -> ControlPoint("p$i",v,p(v.eastM+.001,v.northM-.002)) }
        val r=RegistrationAssessment.calculate(fit,emptyList(),.001,RegistrationQuality.Criteria())
        assertEquals(0.0,r.heading!!.transform.headingDeg,1e-9)
        val heading=r.quality.heading!!
        assertNotNull(heading.uncertainty)
        assertEquals(4,heading.heldOut.size)
        assertTrue(heading.heldOut.all { it.residualM!=null && it.residualM<1e-12 && it.reason==null })
        assertNotNull(r.quality.robust)
        assertNull(r.quality.robustUnavailable)
    }

    @Test fun heldOutFitHonorsStricterCallerFloor() {
        // Full network radius sqrt(2/3) m; any two adjacent controls have 0.5 m radius.
        val fit=listOf(p(-1.0,0.0),p(0.0,0.0),p(1.0,0.0))
            .mapIndexed { i,v -> ControlPoint("p$i",v,v) }
        val r=RegistrationAssessment.calculate(fit,emptyList(),.75,RegistrationQuality.Criteria())
        assertNotNull(r.heading)
        val held=r.quality.heading!!.heldOut.associateBy { it.id }
        assertNull(held.getValue("p0").residualM)
        assertNotNull(held.getValue("p0").reason)
        assertEquals(0.0,held.getValue("p1").residualM!!,1e-12)
        assertNull(held.getValue("p2").residualM)
        assertNotNull(held.getValue("p2").reason)
    }

    @Test fun weightedTranslationAndIndependentChecksHaveSeparateRoles() {
        // Hand-derived weighted mean of E translations 1 and 5 with weights 3 and 1: 2 m.
        val fit=listOf(ControlPoint("a",p(0.0,0.0),p(1.0,0.0),3.0),
            ControlPoint("b",p(10.0,0.0),p(15.0,0.0),1.0))
        val checks=listOf(ControlPoint("check",p(20.0,0.0),p(30.0,0.0),10000.0))
        val r=RegistrationAssessment.calculate(fit,checks,.1,RegistrationQuality.Criteria())
        assertEquals(2.0,r.translation!!.transform.translation.eastM,1e-12)
        assertEquals(kotlin.math.sqrt(3.0),r.translation!!.fitResiduals.spatialRmsM,1e-12)
        assertEquals(3.0,r.translation!!.fitResiduals.maxSpatialM,1e-12)
        assertEquals(8.0,r.assessment.translationCheck!!.spatialRmsM,1e-12)
    }

    @Test fun robustCheckComparisonUsesIndependentObservations() {
        // Four symmetric controls have E translation 2; the centre control has 12.
        // Ordinary heading stays zero and the weighted mean translation is exactly 4.
        val fit=listOf(p(-5.0,-5.0),p(5.0,-5.0),p(5.0,5.0),p(-5.0,5.0))
            .mapIndexed { i,v -> ControlPoint("fit$i",v,p(v.eastM+2,v.northM)) } +
            ControlPoint("bad",p(0.0,0.0),p(12.0,0.0))
        val checks=listOf(ControlPoint("check",p(20.0,20.0),p(24.0,20.0)))
        val result=RegistrationAssessment.calculate(fit,checks,.1,RegistrationQuality.Criteria())
        assertEquals(4.0,result.heading!!.transform.translation.eastM,1e-12)
        assertEquals(0.0,result.assessment.headingCheck!!.spatialRmsM,1e-12)
        assertTrue(result.quality.robust!!.check!!.spatialRmsM>1.0)
        assertTrue(result.assessment.warnings.contains(
            "Robust heading has worse check-point RMS than ordinary heading"))
        assertFalse(result.assessment.warnings.contains("Robust heading worsens check-point RMS"))
    }

    @Test fun maximumCheckDeteriorationIsReportedDespiteImprovedRms() {
        val fit=listOf(ControlPoint("fit",p(0.0,0.0),p(2.0,0.0)))
        val check=listOf(2.0,2.0,2.0,-1.0).mapIndexed { i,e ->
            val source=p(10.0*i,20.0)
            ControlPoint("c$i",source,p(source.eastM+e,source.northM))
        }
        val result=RegistrationAssessment.calculate(fit,check,.1,RegistrationQuality.Criteria())
        assertEquals(kotlin.math.sqrt(13.0/4),result.assessment.checkBefore!!.spatialRmsM,1e-12)
        assertEquals(1.5,result.assessment.translationCheck!!.spatialRmsM,1e-12)
        assertEquals(3.0,result.assessment.translationCheck!!.maxSpatialM,1e-12)
        assertTrue(result.assessment.warnings.contains("Translation worsens maximum check-point error"))
        assertFalse(result.assessment.warnings.contains("Translation worsens check-point RMS"))
    }

    @Test fun concentratedWeightsWarnWithoutChangingControlCount() {
        val fit=listOf(ControlPoint("a",p(0.0,0.0),p(0.0,0.0),100.0),
            ControlPoint("b",p(10.0,0.0),p(10.0,0.0),1.0),
            ControlPoint("c",p(0.0,10.0),p(0.0,10.0),1.0))
        val check=listOf(ControlPoint("d",p(20.0,0.0),p(20.0,0.0),100.0),
            ControlPoint("e",p(20.0,10.0),p(20.0,10.0),1.0),
            ControlPoint("f",p(20.0,20.0),p(20.0,20.0),1.0))
        val result=RegistrationAssessment.calculate(fit,check,.1,RegistrationQuality.Criteria())
        assertEquals(3,result.fitCount)
        assertEquals(3,result.checkCount)
        assertTrue(result.assessment.warnings.any { it.startsWith("Fit weights are concentrated") })
        assertTrue(result.assessment.warnings.any { it.startsWith("Check weights are concentrated") })
        val equal=fit.map { ControlPoint(it.id,it.source,it.target) }
        assertFalse(RegistrationAssessment.calculate(equal,emptyList(),.1,RegistrationQuality.Criteria())
            .assessment.warnings.any { it.contains("weights are concentrated") })
    }

    @Test fun overlappingOrDuplicateControlIdsAreRejected() {
        val fit=listOf(ControlPoint("a",p(0.0,0.0),p(0.0,0.0)))
        val check=ControlPoint("a",p(10.0,0.0),p(10.0,0.0))
        try {
            RegistrationAssessment.calculate(fit,listOf(check),.1,RegistrationQuality.Criteria())
            fail("A fit identifier must not also be an independent check")
        } catch(e:IllegalArgumentException) {
            assertTrue(e.message.orEmpty().contains("distinct"))
        }
        try {
            RegistrationAssessment.calculate(emptyList(),listOf(check,check),.1,RegistrationQuality.Criteria())
            fail("Duplicate checks must not count toward independence")
        } catch(e:IllegalArgumentException) {
            assertTrue(e.message.orEmpty().contains("unique"))
        }
    }

    @Test fun distinguishesModelAndSurveyCheckCoverage() {
        val fit=listOf(p(0.0,0.0),p(10.0,0.0),p(0.0,10.0)).mapIndexed { i,v ->
            ControlPoint("f$i",v,v)
        }
        val checks=listOf(ControlPoint("outsideModel",p(9.0,9.0),p(3.0,3.0)),
            ControlPoint("insideBoth",p(2.0,2.0),p(3.0,2.0)))
        val r=RegistrationAssessment.calculate(fit,checks,.1,RegistrationQuality.Criteria())
        assertTrue(r.assessment.warnings.any { it.startsWith("1 of 2 check points outside model") })
        assertFalse(r.assessment.warnings.any { it.contains("outside survey") })
        assertEquals(0.0,r.heading!!.fitResiduals.spatialRmsM,1e-12)
        assertFalse(r.quality.heading!!.failures.any { it.contains("coverage") })
    }

    @Test fun signedCheckResidualWarningDoesNotChangeTheFitOrCriteria() {
        val fit=listOf(p(0.0,0.0),p(10.0,0.0),p(0.0,10.0)).mapIndexed { i,v ->
            ControlPoint("f$i",v,v)
        }
        val checks=listOf(ControlPoint("c1",p(2.0,2.0),p(2.0,2.0,-.2)),
            ControlPoint("c2",p(3.0,3.0),p(3.0,3.0,-.4)))
        val criteria=RegistrationQuality.Criteria(maxCheckRmsM=.1)
        val r=RegistrationAssessment.calculate(fit,checks,.1,criteria)
        assertEquals(0.0,r.heading!!.transform.translation.upM,1e-12)
        assertTrue(r.assessment.warnings.any { it.startsWith("Heading: mean signed vertical check residual -0.300 m") })
        assertTrue(r.quality.heading!!.failures.contains("Check 3D RMS exceeds limit"))
        assertEquals(criteria,r.quality.criteria)
    }

    @Test fun relativeWeightRescalingPreservesFitAndConditionalDiagnostics() {
        val fit=listOf(
            ControlPoint("a",p(-5.0,0.0),p(-4.9,0.1),1.0),
            ControlPoint("b",p(5.0,0.0),p(5.2,-0.1),2.0),
            ControlPoint("c",p(0.0,8.0),p(-0.1,8.3),3.0),
            ControlPoint("d",p(0.0,-8.0),p(0.2,-7.9),4.0))
        val a=RegistrationAssessment.calculate(fit,emptyList(),.1,RegistrationQuality.Criteria())
        val b=RegistrationAssessment.calculate(fit.map { ControlPoint(it.id,it.source,it.target,it.weight*1e200) },
            emptyList(),.1,RegistrationQuality.Criteria())
        assertEquals(a.heading!!.transform.headingDeg,b.heading!!.transform.headingDeg,1e-10)
        assertArrayEquals(a.quality.heading!!.uncertainty!!.covariance.centredParameterCovariance(),
            b.quality.heading!!.uncertainty!!.covariance.centredParameterCovariance(),1e-10)
        assertEquals(a.quality.heading!!.failures,b.quality.heading!!.failures)
    }

    @Test fun insufficientSpreadDoesNotInventScale() {
        val result=RegistrationAssessment.calculate(listOf(ControlPoint("p",p(1.0,1.0),p(2.0,2.0))),emptyList(),.1,RegistrationQuality.Criteria())
        assertNull(result.horizontalScaleDiscrepancyPpm)
        assertNull(result.scaleDisplacementM(100.0))
    }

    @Test fun geometryAssessmentCoversTheSolvedModelsOnly() {
        fun c(id:String,e:Double,n:Double)=CalibrationPoint(e,n,0.0).let{ControlPoint(id,it,it)}
        val fit=listOf(c("a",0.0,0.0),c("b",10.0,0.0),c("c",20.0,0.0))
        val r=RegistrationAssessment.calculate(fit,emptyList(),.1,RegistrationQuality.Criteria())
        org.junit.Assert.assertEquals(listOf(ControlGeometryAssessment.Model.TRANSLATION,ControlGeometryAssessment.Model.HEADING),
            r.geometry.map{it.model})
        org.junit.Assert.assertTrue(r.geometry.all{it.solvable && it.has(ControlGeometryAssessment.FindingType.NO_CHECK_CONTROLS)})
        org.junit.Assert.assertTrue(RegistrationAssessment.calculate(emptyList(),fit,.1,RegistrationQuality.Criteria()).geometry.isEmpty())
    }

    @Test fun geometryAssessmentUsesTheSuppliedFootprint() {
        fun c(id:String,e:Double,n:Double)=CalibrationPoint(e,n,0.0).let{ControlPoint(id,it,it)}
        val fit=listOf(c("a",0.0,0.0),c("b",1.0,0.0),c("d",0.0,1.0))
        val footprint=listOf(p(0.0,0.0),p(50.0,0.0),p(50.0,50.0),p(0.0,50.0))
        val r=RegistrationAssessment.calculate(fit,emptyList(),.1,RegistrationQuality.Criteria(),footprint=footprint)
        val heading=r.geometry.single{it.model==ControlGeometryAssessment.Model.HEADING}
        assertTrue(heading.has(ControlGeometryAssessment.FindingType.FOOTPRINT_EXTRAPOLATION))
        assertEquals(0.75,heading.footprintOutsideFraction!!,1e-12)
        assertNull(RegistrationAssessment.calculate(fit,emptyList(),.1,RegistrationQuality.Criteria()).geometry.first().maxFootprintAmplification)
    }
}
