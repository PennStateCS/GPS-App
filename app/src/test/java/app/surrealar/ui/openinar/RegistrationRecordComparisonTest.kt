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
class RegistrationRecordComparisonTest {
    private fun enu(e: Double, n: Double, u: Double) = JSONArray().put(e).put(n).put(u)
    private fun anchor(height: Double = 300.0) = JSONObject().put("id", "anchor").put("latitude", 40.0)
        .put("longitude", -76.0).put("ellipsoidalHeightM", height).put("frame", "ITRF2014").put("epoch", 2026.5)
    private fun reference(id: String) = JSONObject().put("id", id).put("latitude", 40.0).put("ellipsoidalHeightM", 301.0)

    private data class Control(val id: String, val role: String, val local: Triple<Double, Double, Double>,
        val target: Triple<Double, Double, Double>, val residual: Triple<Double, Double, Double>, val weight: Double = 1.0)

    private fun record(controls: List<Control>, yaw: Double = 0.0, yawDelta: Double = 0.0, scale: Double = 1.0,
        sha: String = "a".repeat(64), anchorHeight: Double = 300.0, warnings: List<String> = emptyList()): JSONObject {
        fun report(role: String) = controls.filter { it.role == role }.let { list ->
            JSONObject().put("spatialRmsM", 0.01).put("maxSpatialM", 0.02).put("points", JSONArray().apply {
                list.forEach { c -> put(JSONObject().put("id", c.id).put("enu", enu(c.residual.first, c.residual.second, c.residual.third))) }
            })
        }
        return JSONObject().put("version", RegistrationArchive.VERSION).put("modelId", "model").put("modelSha256", sha)
            .put("anchor", anchor(anchorHeight)).put("frame", "anchor ENU metres; ellipsoidal height")
            .put("epochPolicy", "static").put("appVersion", "1.0").put("globalScale", 1.0)
            .put("placement", JSONObject().put("scale", scale).put("yaw", yaw).put("pitch", 0.0).put("roll", 0.0).put("origin", "CENTER"))
            .put("pairs", JSONArray().apply {
                controls.forEach { c -> put(JSONObject().put("reference", reference(c.id)).put("role", c.role).put("weight", c.weight)
                    .put("local", enu(c.local.first, c.local.second, c.local.third))
                    .put("targetEnu", enu(c.target.first, c.target.second, c.target.third))) }
            })
            .put("heading", JSONObject().put("rendererYawDelta", yawDelta).put("fit", report("FIT")).put("check", report("CHECK")))
            .put("warnings", JSONArray(warnings))
    }

    private val zero = Triple(0.0, 0.0, 0.0)
    private val base = listOf(
        Control("p1", "FIT", Triple(0.0, 0.0, 0.0), Triple(10.0, 0.0, 0.0), zero),
        Control("p2", "FIT", Triple(1.0, 0.0, 0.0), Triple(0.0, 10.0, 0.0), zero),
        Control("p3", "FIT", Triple(2.0, 0.0, 0.0), Triple(-10.0, 0.0, 0.0), zero),
        Control("c1", "CHECK", Triple(3.0, 0.0, 0.0), Triple(0.0, -10.0, 0.0), zero),
    )

    @Test fun `identical records show no differences`() {
        val r = RegistrationRecordComparison.compare(record(base), record(base))
        assertTrue(r.comparable)
        assertTrue(r.pairs.isEmpty())
        val h = r.solutions.single()
        assertEquals(4, h.commonPoints)
        assertEquals(0.0, h.maxDisplacementM!!, 0.0)
        assertEquals(0.0, h.finalYawDifferenceDeg!!, 0.0)
    }

    @Test fun `model point displacement is target minus residual difference, including checks`() {
        // In B the predicted position of p2 is 3 cm east and of c1 4 cm up (residual = target − predicted).
        val b = base.map {
            when (it.id) {
                "p2" -> it.copy(residual = Triple(-0.03, 0.0, 0.0))
                "c1" -> it.copy(residual = Triple(0.0, 0.0, -0.04))
                else -> it
            }
        }
        val h = RegistrationRecordComparison.compare(record(base), record(b)).solutions.single()
        assertEquals(0.04, h.maxDisplacementM!!, 1e-12)
        assertEquals("c1", h.maxDisplacementId)
        assertEquals(kotlin.math.sqrt((0.03 * 0.03 + 0.04 * 0.04) / 4), h.rmsDisplacementM!!, 1e-12)
    }

    @Test fun `final yaw combines placement and solution and wraps`() {
        val a = record(base, yaw = 359.0, yawDelta = 0.5)
        val b = record(base, yaw = 0.0, yawDelta = 1.0)
        assertEquals(1.5, RegistrationRecordComparison.compare(a, b).solutions.single().finalYawDifferenceDeg!!, 1e-12)
        assertEquals(-1.5, RegistrationRecordComparison.compare(b, a).solutions.single().finalYawDifferenceDeg!!, 1e-12)
    }

    @Test fun `control changes are classified and moved model points are not compared positionally`() {
        val b = base.mapNotNull {
            when (it.id) {
                "p1" -> it.copy(role = "CHECK")
                "p2" -> it.copy(weight = 2.0)
                "p3" -> it.copy(local = Triple(2.5, 0.0, 0.0))
                "c1" -> null
                else -> it
            }
        } + Control("n1", "FIT", Triple(9.0, 9.0, 0.0), Triple(5.0, 5.0, 0.0), zero)
        val r = RegistrationRecordComparison.compare(record(base), record(b))
        val byChange = r.pairs.associate { it.referenceId + ":" + it.change.name to it.detail }
        assertEquals("FIT → CHECK", byChange["p1:ROLE"])
        assertEquals("1.0000 → 2.0000", byChange["p2:WEIGHT"])
        assertTrue(byChange.containsKey("p3:MODEL_POINT"))
        assertTrue(byChange.containsKey("c1:REMOVED"))
        assertTrue(byChange.containsKey("n1:ADDED"))
        // p1 (role change only) and p2 remain positionally comparable; p3 moved on the model; c1 is gone.
        assertEquals(2, r.solutions.single().commonPoints)
    }

    @Test fun `different model revisions or anchors are not compared numerically`() {
        val other = RegistrationRecordComparison.compare(record(base), record(base, sha = "b".repeat(64)))
        assertFalse(other.comparable)
        assertTrue(other.reasons.single().contains("revision"))
        assertTrue(other.solutions.isEmpty())
        val moved = RegistrationRecordComparison.compare(record(base), record(base, anchorHeight = 300.5))
        assertFalse(moved.comparable)
        assertTrue(moved.reasons.single().contains("Anchor"))
        val edit = JSONObject().put("kind", "registration_edit_event").put("status", "session_edit")
        assertFalse(RegistrationRecordComparison.compare(record(base), edit).comparable)
        assertFalse(RegistrationRecordComparison.isSolutionRecord(edit))
        assertTrue(RegistrationRecordComparison.format(other).contains("Not meaningfully comparable"))
    }

    @Test fun `scale and diagnostic changes are reported, not hidden`() {
        val r = RegistrationRecordComparison.compare(record(base, warnings = listOf("old")),
            record(base, scale = 1.001, warnings = listOf("new")))
        assertTrue(r.comparable)
        assertTrue(r.notes.any { it.contains("scale") })
        assertEquals(listOf("new"), r.warningsAdded)
        assertEquals(listOf("old"), r.warningsRemoved)
        val text = RegistrationRecordComparison.format(r)
        assertTrue(text.contains("Nothing is applied"))
        assertTrue(text.contains("not field accuracy"))
    }

    @Test fun `real archive captures remain comparable`() {
        val anchor = CoordinateEntity(id = "anchor", name = "Anchor", latitude = 40.0, longitude = -76.0,
            altitude = 300.0, timestamp = 1L, icon = "pin", color = 0, provider = Provider.EXTERNAL_TCP,
            captureMethod = "external_gnss", horizontalAccuracyM = .02, verticalAccuracyM = .03,
            sourceFrame = FrameTokens.WGS84_AS_ITRF2014, coordinateEpoch = 2026.5)
        val reference = anchor.copy(id = "ref", name = "Reference", altitude = 302.0)
        fun capture(): JSONObject {
            val controller = SurveyReferenceController(anchor, "v1", AltitudePolicy.STORED)
            val local = MeshPoint(0.0, 0.0, 0.0)
            controller.pair(MeshSnapping.Selection(local, local, 0, 1.0, 0.0, MeshSnapping.Snap.VERTEX),
                reference, ControlPointCorrespondenceManager.Role.FIT)
            val identity = floatArrayOf(1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f)
            val result = RegistrationCalculation.calculate(controller.manager,
                ModelCoordinateResolution("v1", controller.frameId, identity, controller.origin, controller.origin))
            return RegistrationArchive.capture(anchor, "model", "a".repeat(64), controller, ModelPlacement(), 1f, result)
        }
        val r = RegistrationRecordComparison.compare(capture(), capture())
        assertTrue(r.reasons.toString(), r.comparable)
        assertTrue(r.pairs.isEmpty())
        val translation = r.solutions.single { it.solution == "translation" }
        assertEquals(1, translation.commonPoints)
        assertEquals(0.0, translation.maxDisplacementM!!, 1e-12)
    }
}
