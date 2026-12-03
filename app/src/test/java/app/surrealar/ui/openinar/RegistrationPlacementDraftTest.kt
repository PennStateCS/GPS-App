package app.surrealar.ui.openinar

import io.github.pennstatecs.geokit.ar.model.ModelMove
import io.github.pennstatecs.geokit.ar.model.ModelPlacement
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class RegistrationPlacementDraftTest {
    private val base = ModelPlacement(yawDeg = 12.345f, moveEastM = 3f)
    private val state = RegistrationPlacementDraft.State(ModelMove(.0123f, 2f, -1f, .025f),
        PrecisionMoveEditor.History(listOf(ModelMove()), listOf(ModelMove(upM = 4f))))

    @Test fun roundTripRetainsExactFloatValuesAndHistory() {
        val json = RegistrationPlacementDraft.encode(base, Long.MAX_VALUE, .75f, state)
        val parsed = org.json.JSONObject(json.toString())
        assertEquals(state, RegistrationPlacementDraft.decode(parsed, base, Long.MAX_VALUE, .75f))
    }

    @Test fun changedBaseRevisionOrScaleRefusesRecovery() {
        val json = RegistrationPlacementDraft.encode(base, 42L, 1f, state)
        assertTrue(runCatching { RegistrationPlacementDraft.decode(json, base.copy(yawDeg = 13f), 42L, 1f) }.isFailure)
        assertTrue(runCatching { RegistrationPlacementDraft.decode(json, base, 43L, 1f) }.isFailure)
        assertTrue(runCatching { RegistrationPlacementDraft.decode(json, base, 42L, 2f) }.isFailure)
    }

    @Test fun malformedOrOversizedHistoryIsRejected() {
        fun encoded() = RegistrationPlacementDraft.encode(base, 42L, 1f, state)
        fun reject(json: org.json.JSONObject) {
            assertTrue(runCatching { RegistrationPlacementDraft.decode(json, base, 42L, 1f) }.isFailure)
        }
        reject(encoded().put("move", JSONArray().put("0").put(0).put(0).put(0)))
        reject(encoded().put("move", JSONArray().put(1e100).put(0).put(0).put(0)))
        reject(encoded().put("redo", JSONArray().apply { repeat(65) { put(JSONArray(listOf(0,0,0,0))) } }))
        reject(encoded().put("version", 2))
    }
    @Test fun signedZeroDoesNotInvalidateStoredBaseAfterJsonRoundTrip() {
        val signed=base.copy(moveNorthM=-0f)
        val encoded=RegistrationPlacementDraft.encode(signed,42L,1f,state)
        assertEquals(state,RegistrationPlacementDraft.decode(
            org.json.JSONObject(encoded.toString()),signed,42L,1f))
    }
}
