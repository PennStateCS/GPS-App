package app.surrealar.ui.openinar

import android.app.Application
import app.surrealar.data.local.entity.CoordinateEntity
import app.surrealar.domain.model.FrameTokens
import io.github.pennstatecs.geokit.ar.model.ModelPlacement
import io.github.pennstatecs.geokit.gnss.model.Provider
import io.github.pennstatecs.geokit.models.mesh.MeshPoint
import io.github.pennstatecs.geokit.models.spatial.MeshSnapping
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class RegistrationVerificationReportTest {
    private val anchor = CoordinateEntity(id = "anchor", name = "Anchor", latitude = 40.0, longitude = -76.0,
        altitude = 300.0, timestamp = 1L, icon = "pin", color = 0, provider = Provider.EXTERNAL_TCP,
        captureMethod = "external_gnss", horizontalAccuracyM = .02, verticalAccuracyM = .03,
        sourceFrame = FrameTokens.WGS84_AS_ITRF2014, coordinateEpoch = 2026.5)
    private val hash = "b".repeat(64)

    /** Three weighted fit controls and one check, with the model offset from the targets so residuals are nonzero. */
    private fun record(withCheck: Boolean = true): JSONObject {
        val controller = SurveyReferenceController(anchor, "v1", AltitudePolicy.STORED)
        val references = listOf(
            anchor.copy(id = "a", name = "North-east pin", longitude = anchor.longitude + .0001, altitude = 302.0),
            anchor.copy(id = "b", latitude = anchor.latitude + .0001, altitude = 301.0),
            anchor.copy(id = "c", longitude = anchor.longitude - .0001, altitude = 300.5),
            anchor.copy(id = "chk", latitude = anchor.latitude - .0001, altitude = 300.2))
        val used = if (withCheck) references else references.take(3)
        used.forEachIndexed { i, ref ->
            val enu = controller.origin.toEnu(ref.latitude, ref.longitude, ref.altitude)
            val local = MeshPoint(enu[0] - 1.0 + 0.01 * i, enu[2] - 2.0, -enu[1] + 3.0)
            controller.pair(MeshSnapping.Selection(local, local, i, 1.0, 0.0, MeshSnapping.Snap.VERTEX), ref,
                if (i == 3) ControlPointCorrespondenceManager.Role.CHECK else ControlPointCorrespondenceManager.Role.FIT,
                weight = (i + 1).toDouble())
        }
        val identity = floatArrayOf(1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f)
        val result = RegistrationCalculation.calculate(controller.manager,
            ModelCoordinateResolution("v1", controller.frameId, identity, controller.origin, controller.origin))
        return RegistrationArchive.capture(anchor, "model", hash, controller, ModelPlacement(), 1f, result)
    }

    @Test fun reportCoversIdentityControlsSolutionsAndLimitations() {
        val record = record()
        assertEquals(RegistrationArchive.REGISTRATION_ALGORITHM_VERSION, record.getInt("registrationAlgorithmVersion"))
        assertTrue(record.has("buildRevision"))
        val text = RegistrationVerificationReport.text(record)
        for (expected in listOf(
            "Status: calculated, not applied",
            "Registration algorithm version: ${RegistrationArchive.REGISTRATION_ALGORITHM_VERSION}",
            "Archive format version: ${RegistrationArchive.VERSION}",
            "Model: model", "Model fingerprint (SHA-256): $hash",
            "Anchor: anchor; 40.000000000, -76.000000000, h 300.000 m (ellipsoidal)",
            "frame ${FrameTokens.WGS84_AS_ITRF2014}", "epoch 2026.5", "reported accuracy H 0.02 m, V 0.03 m",
            "Coordinate frame: anchor ENU metres; ellipsoidal height",
            "a \"North-east pin\" — fit, relative weight 1.00", "chk \"Anchor\" — check, relative weight 4.00",
            "3 fit / 1 independent check controls",
            "Translation + heading solution", "Calculated fit quality (controls used in the fit; not validation):",
            "Independent validation (checks withheld from the fit):", "chk [check]: residual E",
            "Network geometry and numerical conditioning", "Translation + heading: ",
            "Configured acceptance criteria", "Limitations",
        )) assertTrue("missing: $expected\n$text", text.contains(expected))
        RegistrationVerificationReport.LIMITATIONS.forEach { assertTrue(text.contains(it)) }
        // Fit and check residuals are reported in separate sections, never merged.
        val heading = text.substringAfter("Translation + heading solution")
        assertTrue(heading.indexOf("Calculated fit quality") < heading.indexOf("Independent validation"))
        assertFalse(heading.substringBefore("Independent validation").contains("chk [check]"))
    }

    @Test fun solutionsWithoutChecksAreReportedAsUnvalidated() {
        val text = RegistrationVerificationReport.text(record(withCheck = false))
        assertTrue(text.contains("No independent checks: this solution is unvalidated"))
        assertTrue(text.contains("3 fit / 0 independent check controls"))
    }

    @Test fun olderArchivesWithoutNewFieldsStillProduceAReport() {
        val legacy = record()
        listOf("registrationAlgorithmVersion", "buildRevision", "geometryAssessment", "geometryAssessmentVersion",
            "quality", "createdAtMs").forEach { legacy.remove(it) }
        val text = RegistrationVerificationReport.text(legacy)
        assertTrue(text.contains("Registration algorithm version: not recorded"))
        assertTrue(text.contains("Build revision (app and GeoKit): not recorded"))
        assertTrue(text.contains("Pre-solve geometry assessment: not recorded"))
        assertTrue(text.contains("Calculated: not recorded"))
        assertTrue(text.contains("Limitations"))
    }

    @Test fun unknownFutureFindingsArePreservedVerbatim() {
        val record = record()
        record.put("geometryAssessment", JSONArray().put(JSONObject().put("model", "HEADING").put("classification", "WEAK")
            .put("findings", JSONArray().put(JSONObject().put("type", "SOMETHING_NEW").put("ids", JSONArray().put("a"))))))
        val text = RegistrationVerificationReport.text(record)
        assertTrue(text.contains("Translation + heading: weak"))
        assertTrue(text.contains("SOMETHING_NEW [a]"))
    }

    @Test fun residualCsvAppendsRelativeWeights() {
        val csv = RegistrationArchive.csv(record()).lines()
        assertEquals("reference_id,role,stage,east_m,north_m,up_m,spatial_m,relative_weight", csv.first())
        assertTrue(csv.any { it.startsWith("\"chk\",\"CHECK\",heading_check,") && it.endsWith(",4.0") })
        assertTrue(csv.any { it.startsWith("\"a\",\"FIT\",heading_fit,") && it.endsWith(",1.0") })
    }
}
