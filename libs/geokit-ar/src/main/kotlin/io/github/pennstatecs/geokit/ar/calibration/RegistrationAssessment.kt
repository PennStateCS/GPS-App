package io.github.pennstatecs.geokit.ar.calibration

/** Read-only registration in a common ENU frame. Fit and independent check controls remain separate.
 * Callers supply the engineering acceptance criteria and minimum heading radius.
 */
public object RegistrationAssessment {
    /** Residual reports before adjustment (fit and check) and on the independent translation and
     *  heading checks, plus any warnings. */
    public data class Assessment(val fitBefore: ResidualReport?, val checkBefore: ResidualReport?,
        val translationCheck: ResidualReport?, val headingCheck: ResidualReport?,
        val warnings: List<String>)

    /** The full registration result: fit and check counts, source and target [ControlGeometry], the
     *  translation and heading [CalibrationFit]s, the [Assessment] and the [RegistrationQuality.Result]. */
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
        val quality: RegistrationQuality.Result,
        /** Pre-solve [ControlGeometryAssessment] of the fit and check sources for the models this assessment
         *  solves ([ControlGeometryAssessment.Model.TRANSLATION] and [ControlGeometryAssessment.Model.HEADING]),
         *  using the caller's model footprint when supplied. Empty without fit controls. */
        val geometry: List<ControlGeometryAssessment.Assessment> = emptyList(),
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
        minimumHeadingRadiusM: Double, criteria: RegistrationQuality.Criteria,
        geometryCriteria: ControlGeometryAssessment.Criteria = ControlGeometryAssessment.Criteria(),
        footprint: List<CalibrationPoint> = emptyList()): Result {
        require(minimumHeadingRadiusM.isFinite() && minimumHeadingRadiusM > 0)
        requireIndependentControlIds(fit,check)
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
        val quality = RegistrationQuality.calculate(fit,check,translation,heading,minimumHeadingRadiusM,criteria)
        val warnings = buildList {
            if (fit.size < 3) add("Few fit controls; limited redundancy")
            if (fit.size >= 3 && equivalentEqualWeightCount(fit) < 2.0)
                add("Fit weights are concentrated; fewer than two equivalent equal-weight controls")
            if (check.size >= 3 && equivalentEqualWeightCount(check) < 2.0)
                add("Check weights are concentrated; inspect individual check residuals")
            if (check.isEmpty()) add("No independent check points")
            else {
                if (check.size == 1) add("Only one independent check point")
                fun coverage(label: String, coordinate: (ControlPoint)->CalibrationPoint) {
                    val outside = HorizontalControlCoverage.outsideCount(fit.map(coordinate),check.map(coordinate))
                    if (outside == null)
                        add("$label fit-control horizontal coverage has no measurable polygon")
                    else if (outside > 0)
                        add("$outside of ${check.size} check points outside $label fit-control horizontal coverage; assess extrapolation")
                }
                coverage("model") { it.source }
                coverage("survey") { it.target }
            }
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
            addAll(RegistrationSiteDiagnostics.uncertaintyWarnings(quality,fit.size,source.rmsRadiusM,check))
            val robustCheck = quality.robust?.check
            if (beforeCheck != null && robustCheck != null &&
                robustCheck.spatialRmsM > beforeCheck.spatialRmsM + 1e-9)
                add("Robust heading worsens check-point RMS")
            if (headingCheck != null && robustCheck != null &&
                robustCheck.spatialRmsM > headingCheck.spatialRmsM + 1e-9)
                add("Robust heading has worse check-point RMS than ordinary heading")
            for ((label, transform) in listOf("Translation" to translation.transform,
                "Heading" to heading?.transform, "Robust heading" to quality.robust?.fit?.transform)) {
                if (transform!=null) RegistrationSiteDiagnostics.scaleWarning(label,transform,check,
                    minimumHeadingRadiusM,criteria.maxCheckRmsM)?.let { add(it) }
            }
            if (beforeCheck != null) {
                // Weighted RMS alone can conceal a deteriorating individual check.
                for ((label, report) in listOf("Translation" to translationCheck,
                    "Heading" to headingCheck, "Robust heading" to robustCheck)) {
                    if (report != null) {
                        if (report.maxSpatialM > beforeCheck.maxSpatialM + 1e-9)
                            add("$label worsens maximum check-point error")
                        addAll(CheckResidualDiagnostics.warnings(label,beforeCheck,report,criteria.maxCheckRmsM))
                    }
                }
            }
        }
        val geometry = listOf(ControlGeometryAssessment.Model.TRANSLATION, ControlGeometryAssessment.Model.HEADING)
            .map { ControlGeometryAssessment.assess(it, fit, check, footprint, geometryCriteria) }
        return Result(fit.size,check.size,source,target,minimumHeadingRadiusM,translation,heading,headingIssue,
            Assessment(beforeFit,beforeCheck,translationCheck,headingCheck,warnings),
            quality,geometry)
    }

    /** Kish equivalent equal-weight count: describes weight concentration only, not
     * statistical independence or actual observation count. Normalizing avoids overflow.
     */
    private fun equivalentEqualWeightCount(points:List<ControlPoint>):Double {
        val maxWeight=points.maxOf { it.weight }
        var sum=0.0
        var squares=0.0
        for (point in points) {
            val w=point.weight/maxWeight
            sum+=w
            squares+=w*w
        }
        return sum*sum/squares
    }
}

/** Disjoint identifiers are necessary, but not sufficient, for independent check observations. */
internal fun requireIndependentControlIds(fit:List<ControlPoint>,check:List<ControlPoint>) {
    val ids=HashSet<String>()
    require(fit.all { ids.add(it.id) }) { "Duplicate fit control identifiers" }
    require(check.all { ids.add(it.id) }) { "Check control identifiers must be unique and distinct from fit controls" }
}
