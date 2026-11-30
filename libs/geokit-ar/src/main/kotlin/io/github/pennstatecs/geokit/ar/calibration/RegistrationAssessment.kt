package io.github.pennstatecs.geokit.ar.calibration

/** Read-only registration in a common ENU frame. Fit and independent check controls remain separate.
 * Callers supply the engineering acceptance criteria and minimum heading radius.
 */
public object RegistrationAssessment {
    public data class Assessment(val fitBefore: ResidualReport?, val checkBefore: ResidualReport?,
        val translationCheck: ResidualReport?, val headingCheck: ResidualReport?,
        val warnings: List<String>)

    public data class Result(
        val fitCount: Int,
        val checkCount: Int,
        val sourceGeometry: ControlGeometry?,
        val targetGeometry: ControlGeometry?,
        val minimumHeadingRadiusM: Double,
        val translation: CalibrationFit?,
        val heading: CalibrationFit?,
        val headingUnavailable: String?,
        val assessment: Assessment,
        val quality: RegistrationQuality.Result
    ) {
        /** Signed horizontal RMS spread discrepancy (model / survey minus one), in ppm.
         * Not a fitted similarity transform or an accuracy estimate.
         */
        public val horizontalScaleDiscrepancyPpm: Double? get() {
            val source = sourceGeometry?.rmsRadiusM ?: return null
            val target = targetGeometry?.rmsRadiusM ?: return null
            if (minOf(source,target) < minimumHeadingRadiusM) return null
            return ((source-target)/target*1e6).takeIf { it.isFinite() }
        }

        /** Hypothetical uniform-scale displacement at a distance in source-model metres from
         * the weighted fit centroid. Not a bound on error or field accuracy.
         */
        public fun scaleDisplacementM(sourceDistanceM: Double): Double? {
            require(sourceDistanceM.isFinite() && sourceDistanceM >= 0)
            horizontalScaleDiscrepancyPpm ?: return null
            val source = sourceGeometry?.rmsRadiusM ?: return null
            val target = targetGeometry?.rmsRadiusM ?: return null
            return (kotlin.math.abs((source-target)/source)*sourceDistanceM).takeIf { it.isFinite() }
        }
    }

    public fun calculate(fit: List<ControlPoint>, check: List<ControlPoint>,
        minimumHeadingRadiusM: Double, criteria: RegistrationQuality.Criteria): Result {
        require(minimumHeadingRadiusM.isFinite() && minimumHeadingRadiusM > 0)
        val identity = HeadingTransform(0.0,CalibrationPoint(0.0,0.0,0.0))
        fun evaluate(t: HeadingTransform, points: List<ControlPoint>): ResidualReport? =
            if (points.isEmpty()) null else ControlPointCalibration.evaluate(t,points)
        val beforeFit = evaluate(identity,fit)
        val beforeCheck = evaluate(identity,check)
        if (fit.isEmpty()) return Result(0,check.size,null,null,minimumHeadingRadiusM,null,null,"No fit controls",
            Assessment(beforeFit,beforeCheck,null,null,listOf("No fit controls")),
            RegistrationQuality.calculate(fit,check,null,null,minimumHeadingRadiusM,criteria))

        val source = CalibrationDiagnostics.geometry(fit)
        val target = CalibrationDiagnostics.geometry(fit.map { ControlPoint(it.id,it.target,it.source,it.weight) })
        val translation = ControlPointCalibration.fitTranslation(fit)
        var headingIssue: String? = null
        val heading = try {
            ControlPointCalibration.fitHeading(fit,minimumHeadingRadiusM)
        } catch (e: InsufficientControlGeometryException) {
            headingIssue = e.message ?: "Insufficient heading geometry"
            null
        }
        val translationCheck = evaluate(translation.transform,check)
        val headingCheck = heading?.let { evaluate(it.transform,check) }
        val warnings = buildList {
            if (fit.size < 3) add("Few fit controls; limited redundancy")
            if (check.isEmpty()) add("No independent check points")
            else if (check.size == 1) add("Only one independent check point")
            if (source.spreadRatio?.let { it < .1 } == true ||
                target.spreadRatio?.let { it < .1 } == true) add("Controls are nearly collinear; limited spatial coverage")
            if (minOf(source.rmsRadiusM,target.rmsRadiusM) < minimumHeadingRadiusM*3)
                add("Short control spread; heading may be sensitive to observation errors")
            if (beforeCheck != null && translationCheck != null &&
                translationCheck.spatialRmsM > beforeCheck.spatialRmsM + 1e-9)
                add("Translation worsens check-point RMS")
            if (beforeCheck != null && headingCheck != null &&
                headingCheck.spatialRmsM > beforeCheck.spatialRmsM + 1e-9)
                add("Heading worsens check-point RMS")
            if (translationCheck != null && headingCheck != null &&
                headingCheck.spatialRmsM > translationCheck.spatialRmsM + 1e-9)
                add("Heading has worse check-point RMS than translation alone")
        }
        return Result(fit.size,check.size,source,target,minimumHeadingRadiusM,translation,heading,headingIssue,
            Assessment(beforeFit,beforeCheck,translationCheck,headingCheck,warnings),
            RegistrationQuality.calculate(fit,check,translation,heading,minimumHeadingRadiusM,criteria))
    }
}
