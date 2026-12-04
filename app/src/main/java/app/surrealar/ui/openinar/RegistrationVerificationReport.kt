package app.surrealar.ui.openinar

import io.github.pennstatecs.geokit.ar.calibration.ControlGeometryAssessment.FindingType
import io.github.pennstatecs.geokit.ar.calibration.ControlGeometryAssessment.RecommendationType
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.util.Locale

/**
 * Human-readable registration verification report.
 *
 * The archive record ([RegistrationArchive.capture]) is the report model: the JSON export is the record itself, the
 * residual CSV ([RegistrationArchive.csv]) and this text are views of it. Reading the record rather than live objects
 * keeps the three consistent and lets saved archives be reported later. Every field is read optionally, so archives
 * written before a field existed still produce a report, with the missing items marked "not recorded".
 *
 * Calculated fit quality (agreement with the controls used in the fit) is kept apart from independent validation
 * (check controls withheld from the fit). Neither is presented as surveying accuracy.
 */
internal object RegistrationVerificationReport {
    private const val NOT_RECORDED = "not recorded"
    private val SOLUTIONS = listOf(
        "vertical" to "Vertical only",
        "translation" to "Translation",
        "heading" to "Translation + heading",
    )

    val LIMITATIONS = listOf(
        "Fit RMS measures agreement with the controls used in the fit. It is not an accuracy estimate: it can be small " +
            "with few controls, and it cannot reveal errors at critical controls.",
        "Independent-check residuals test the registration only at the check locations. With no checks the " +
            "registration is unvalidated.",
        "Uncertainties are conditional on the stated assumptions (relative weights, exact model features, independent " +
            "isotropic target errors). They exclude systematic survey error, model fidelity and AR tracking drift.",
        "Coordinates are compared in the anchor's local ENU frame under a static-site epoch policy; no plate-motion or " +
            "epoch propagation is applied.",
        "This is a calculated registration, not a placement: nothing in this report was applied to the model.",
        "Not a survey-grade certification. Field verification against independent control remains necessary.",
    )

    fun text(record: JSONObject, checkpoint: () -> Unit = {}): String = buildString {
        appendLine("Registration verification report")
        appendLine("Status: " + status(record.optString("status")))

        appendLine(); appendLine("Identity and versions")
        appendLine("• Calculated: " + record.optLong("createdAtMs", -1L).takeIf { it >= 0 }
            ?.let { Instant.ofEpochMilli(it).toString() }.orNot())
        appendLine("• Registration methods: " + methods(record))
        appendLine("• Registration algorithm version: " + record.optInt("registrationAlgorithmVersion", 0)
            .takeIf { it > 0 }?.toString().orNot())
        appendLine("• Archive format version: " + record.optInt("version", 0).takeIf { it > 0 }?.toString().orNot())
        appendLine("• Geometry assessment version: " + record.optInt("geometryAssessmentVersion", 0)
            .takeIf { it > 0 }?.toString().orNot())
        appendLine("• App version: " + text(record, "appVersion"))
        appendLine("• Build revision (app and GeoKit): " + text(record, "buildRevision"))
        appendLine("• Model: " + text(record, "modelId"))
        appendLine("• Model fingerprint (SHA-256): " + text(record, "modelSha256"))
        record.optJSONObject("anchor")?.let { appendLine("• Anchor: " + provenance(it)) }
            ?: appendLine("• Anchor: $NOT_RECORDED")
        appendLine("• Coordinate frame: " + text(record, "frame"))
        appendLine("• Epoch policy: " + text(record, "epochPolicy"))
        record.optJSONObject("placement")?.let { appendLine("• Placement the solution was calculated against: " + placement(it)) }

        val pairs = record.optJSONArray("pairs") ?: JSONArray()
        val roles = HashMap<String, String>()
        appendLine(); appendLine("Controls")
        var fit = 0; var check = 0
        for (i in 0 until pairs.length()) {
            checkpoint()
            val p = pairs.optJSONObject(i) ?: continue
            val ref = p.optJSONObject("reference")
            val id = ref?.optString("id").orEmpty()
            val role = p.optString("role")
            roles[id] = role
            if (role == "FIT") fit++ else if (role == "CHECK") check++
            val name = p.optString("name").takeIf { it.isNotBlank() && it != id }?.let { " \"$it\"" } ?: ""
            appendLine(String.format(Locale.US, "• %s%s — %s, relative weight %s, snap %s (%.3f m), epoch gap %s days",
                id, name, role.lowercase(Locale.US), number(p, "weight", "%.3g"), p.optString("snap").lowercase(Locale.US),
                p.optDouble("snapDisplacementM", 0.0), number(p, "epochGapDays", "%.1f")))
            ref?.let { appendLine("    " + provenance(it, includeId = false)) }
        }
        appendLine("$fit fit / $check independent check controls")

        appendLine(); appendLine("Before registration (current placement)")
        residuals("Fit controls", record.optJSONObject("fitBefore"), roles, checkpoint)
        residuals("Independent checks", record.optJSONObject("checkBefore"), roles, checkpoint)

        val quality = record.optJSONObject("quality")
        for ((key, label) in SOLUTIONS) {
            val s = record.optJSONObject(key)
            if (s == null) {
                if (key == "heading") record.optString("headingUnavailable").takeIf { it.isNotBlank() && it != "null" }
                    ?.let { appendLine(); appendLine("$label: unavailable — $it") }
                continue
            }
            solution(label, s, quality?.optJSONObject(key), roles, checkpoint)
            if (key == "vertical") failures(s.optJSONArray("failures"))
        }
        quality?.optJSONObject("robust")?.let { robust ->
            robust.optJSONObject("solution")?.let { solution("Robust heading", it, null, roles, checkpoint) }
            appendLine(String.format(Locale.US, "• Robust iterations: %d (%s)", robust.optInt("iterations"),
                if (robust.optBoolean("converged")) "converged" else "did not converge"))
            failures(robust.optJSONArray("failures"))
        } ?: quality?.optString("robustUnavailable")?.takeIf { it.isNotBlank() && it != "null" }
            ?.let { appendLine(); appendLine("Robust heading: unavailable — $it") }

        appendLine(); appendLine("Network geometry and numerical conditioning")
        record.optJSONObject("sourceGeometry")?.let { g ->
            appendLine(String.format(Locale.US, "• Model-side control spread: RMS radius %.3f m, major %.3f m, minor %.3f m",
                g.optDouble("rmsRadiusM"), g.optDouble("majorSpreadM"), g.optDouble("minorSpreadM")))
        }
        record.optDouble("horizontalScaleDiscrepancyPpm").takeIf { it.isFinite() }?.let {
            appendLine(String.format(Locale.US, "• Horizontal scale discrepancy (diagnostic, not applied): %+.0f ppm" +
                " (%.3f m at 100 m)", it, record.optDouble("scaleDisplacementAt100SourceM", Double.NaN)))
        }
        val assessments = record.optJSONArray("geometryAssessment")
        if (assessments == null || assessments.length() == 0) appendLine("• Pre-solve geometry assessment: $NOT_RECORDED")
        else for (i in 0 until assessments.length()) assessments.optJSONObject(i)?.let { geometry(it) }

        val warnings = record.optJSONArray("warnings")
        if (warnings != null && warnings.length() > 0) {
            appendLine(); appendLine("Diagnostics (advisory)")
            for (i in 0 until warnings.length()) appendLine("• " + warnings.optString(i))
        }

        quality?.optJSONObject("criteria")?.let { c ->
            appendLine(); appendLine("Configured acceptance criteria — " + if (c.optBoolean("enforce")) "enforced" else "advisory")
            appendLine(String.format(Locale.US, "• Fit RMS ≤ %s m; check RMS ≤ %s m; any check ≤ %s m; at least %d checks",
                number(c, "maxFitRmsM", "%.3f"), number(c, "maxCheckRmsM", "%.3f"), number(c, "maxCheckPointM", "%.3f"),
                c.optInt("minChecks")))
            quality?.optString("assumptions")?.takeIf { it.isNotBlank() }?.let { appendLine("• Uncertainty assumptions: $it") }
        }

        appendLine(); appendLine("Limitations")
        LIMITATIONS.forEach { appendLine("• $it") }
    }

    private fun String?.orNot() = this?.takeIf { it.isNotBlank() } ?: NOT_RECORDED
    private fun text(o: JSONObject, key: String) =
        (if (o.has(key) && !o.isNull(key)) o.optString(key) else null).orNot()
    private fun number(o: JSONObject?, key: String, format: String) =
        o?.optDouble(key)?.takeIf { it.isFinite() }?.let { String.format(Locale.US, format, it) } ?: NOT_RECORDED
    private fun vector(a: JSONArray?) = if (a == null || a.length() != 3) NOT_RECORDED
        else String.format(Locale.US, "E %+.4f, N %+.4f, U %+.4f m", a.optDouble(0), a.optDouble(1), a.optDouble(2))

    private fun status(s: String) = when (s) {
        "calculated_not_applied" -> "calculated, not applied"
        "" -> NOT_RECORDED
        else -> s
    }

    private fun methods(record: JSONObject): String {
        val available = SOLUTIONS.filter { record.optJSONObject(it.first) != null }.map { it.second } +
            listOfNotNull("Robust heading".takeIf { record.optJSONObject("quality")?.optJSONObject("robust") != null })
        return if (available.isEmpty()) "none calculated" else available.joinToString(", ") +
            " (weighted least squares in the anchor ENU frame; scale fixed at 1)"
    }

    private fun provenance(p: JSONObject, includeId: Boolean = true): String {
        fun field(key: String) = if (p.has(key) && !p.isNull(key)) p.opt(key)?.toString() else null
        val parts = ArrayList<String>()
        if (includeId) field("id")?.let { parts += it }
        if (p.has("latitude")) parts += String.format(Locale.US, "%.9f, %.9f, h %.3f m (ellipsoidal)",
            p.optDouble("latitude"), p.optDouble("longitude"), p.optDouble("ellipsoidalHeightM"))
        field("crs")?.let { parts += "EPSG:$it" }
        field("frame")?.let { parts += "frame $it" }
        field("epoch")?.let { parts += "epoch $it" }
        field("receiverFrame")?.let { parts += "receiver frame $it" }
        listOfNotNull(field("provider"), field("captureMethod")).takeIf { it.isNotEmpty() }
            ?.let { parts += "via " + it.joinToString("/") }
        field("antennaHeightM")?.let { parts += "antenna $it m" }
        val accuracy = listOfNotNull(field("hAccuracyM")?.let { "H $it m" }, field("vAccuracyM")?.let { "V $it m" })
        if (accuracy.isNotEmpty()) parts += "reported accuracy " + accuracy.joinToString(", ")
        field("rtkStatus")?.let { parts += "RTK $it" }
        p.optLong("timestamp", -1L).takeIf { it > 0 }?.let { parts += "observed " + Instant.ofEpochMilli(it) }
        return parts.joinToString("; ").ifEmpty { NOT_RECORDED }
    }

    private fun placement(p: JSONObject) = String.format(Locale.US,
        "scale %s, yaw %s°, pitch %s°, roll %s°, origin %s, move %s",
        number(p, "scale", "%.6g"), number(p, "yaw", "%.3f"), number(p, "pitch", "%.3f"), number(p, "roll", "%.3f"),
        p.optString("origin").ifEmpty { NOT_RECORDED }, vector(p.optJSONArray("moveEnu")))

    private fun StringBuilder.residuals(label: String, r: JSONObject?, roles: Map<String, String>, checkpoint: () -> Unit) {
        if (r == null || !r.has("spatialRmsM")) { appendLine("• $label: none"); return }
        val points = r.optJSONArray("points") ?: JSONArray()
        appendLine(String.format(Locale.US, "• %s (n=%d): RMS horizontal %.4f m, vertical %.4f m, 3D %.4f m; max 3D %.4f m",
            label, points.length(), r.optDouble("horizontalRmsM"), r.optDouble("verticalRmsM"), r.optDouble("spatialRmsM"),
            r.optDouble("maxSpatialM")))
        for (i in 0 until points.length()) {
            checkpoint()
            val v = points.optJSONObject(i) ?: continue
            val id = v.optString("id")
            val role = roles[id]?.let { " [${it.lowercase(Locale.US)}]" } ?: ""
            appendLine(String.format(Locale.US, "    %s%s: residual %s (|r| %.4f m)", id, role, vector(v.optJSONArray("enu")),
                v.optDouble("spatialM")))
        }
    }

    private fun StringBuilder.failures(a: JSONArray?) {
        if (a == null) return
        if (a.length() == 0) appendLine("• Meets configured numerical criteria")
        else for (i in 0 until a.length()) appendLine("• Criterion not met: " + a.optString(i))
    }

    private fun StringBuilder.solution(label: String, s: JSONObject, q: JSONObject?, roles: Map<String, String>,
        checkpoint: () -> Unit) {
        appendLine(); appendLine("$label solution")
        appendLine(String.format(Locale.US, "• Parameters: translation %s; heading %s° clockwise; scale 1 (fixed)",
            vector(s.optJSONArray("translationEnu")), number(s, "headingClockwiseDeg", "%+.4f")))
        appendLine("Calculated fit quality (controls used in the fit; not validation):")
        residuals("Fit controls", s.optJSONObject("fit"), roles, checkpoint)
        appendLine("Independent validation (checks withheld from the fit):")
        val check = s.optJSONObject("check")
        if (check == null || !check.has("spatialRmsM")) appendLine("• No independent checks: this solution is unvalidated")
        else residuals("Independent checks", check, roles, checkpoint)
        q?.optJSONObject("uncertainty")?.let { u ->
            appendLine("Conditional uncertainty (1σ, under the stated assumptions):")
            appendLine("• At anchor: " + sigma(u.optJSONArray("anchorSigmaEnu")))
            appendLine("• At control centroid: " + sigma(u.optJSONArray("centroidSigmaEnu")))
            u.optDouble("headingSigmaDeg").takeIf { it.isFinite() }
                ?.let { appendLine(String.format(Locale.US, "• Heading: %.4f°", it)) }
        }
        q?.optJSONArray("heldOut")?.takeIf { it.length() > 0 }?.let { held ->
            appendLine("Leave-one-out (each fit control predicted without itself):")
            for (i in 0 until held.length()) {
                checkpoint()
                val h = held.optJSONObject(i) ?: continue
                appendLine("• ${h.optString("id")}: " + (number(h, "residualM", "%.4f m").takeIf { it != NOT_RECORDED }
                    ?: h.optString("reason").ifEmpty { NOT_RECORDED }))
            }
        }
        q?.let { failures(it.optJSONArray("failures")) }
    }

    private fun sigma(a: JSONArray?) = if (a == null || a.length() != 3) NOT_RECORDED
        else String.format(Locale.US, "E %.4f, N %.4f, U %.4f m", a.optDouble(0), a.optDouble(1), a.optDouble(2))

    private fun StringBuilder.geometry(g: JSONObject) {
        val model = g.optString("model")
        val label = when (model) {
            "TRANSLATION" -> "Translation only"; "HEADING" -> "Translation + heading"
            "RIGID" -> "Full 3D rigid"; "SIMILARITY" -> "3D similarity (with scale)"; else -> model
        }
        val metrics = listOfNotNull(
            g.optString("classification").takeIf { it.isNotBlank() }?.lowercase(Locale.US)?.replace('_', ' '),
            g.optDouble("relativeConditioning").takeIf { it.isFinite() }?.let { String.format(Locale.US, "conditioning %.3g", it) },
            g.optInt("redundancy", Int.MIN_VALUE).takeIf { it != Int.MIN_VALUE }?.let { "redundancy $it" },
            lowestRedundancy(g)?.let { String.format(Locale.US, "lowest local redundancy %.2f", it) },
            g.optDouble("maxFootprintAmplification").takeIf { it.isFinite() }
                ?.let { String.format(Locale.US, "model extrapolation ×%.2f", it) },
        )
        appendLine("• $label: " + metrics.joinToString("; "))
        g.optJSONArray("findings")?.let { a -> for (i in 0 until a.length()) a.optJSONObject(i)?.let { f ->
            val type = f.optString("type")
            val ids = ids(f.optJSONArray("ids"))
            val known = FindingType.entries.firstOrNull { it.name == type }
            appendLine("    – " + (known?.let { RegistrationGeometryGuidance.finding(it, ids) } ?: "$type $ids"))
        } }
        g.optJSONArray("recommendations")?.let { a -> for (i in 0 until a.length()) a.optJSONObject(i)?.let { r ->
            val type = r.optString("type")
            val ids = ids(r.optJSONArray("ids"))
            val known = RecommendationType.entries.firstOrNull { it.name == type }
            appendLine("    → " + (known?.let { RegistrationGeometryGuidance.recommendation(it, ids) } ?: "$type $ids"))
        } }
    }

    private fun ids(a: JSONArray?) = if (a == null) emptyList() else (0 until a.length()).map { a.optString(it) }

    private fun lowestRedundancy(g: JSONObject): Double? {
        val a = g.optJSONArray("influence") ?: return null
        return (0 until a.length()).mapNotNull { a.optJSONObject(it)?.optDouble("localRedundancy")?.takeIf { v -> v.isFinite() } }
            .minOrNull()
    }
}
