package app.surrealar.ui.openinar

import io.github.pennstatecs.geokit.ar.model.ModelMove
import io.github.pennstatecs.geokit.ar.model.ModelPlacement
import org.json.JSONArray
import org.json.JSONObject

/** Private, versioned edit-session payload. Never interpreted as a saved calibration. */
internal object RegistrationPlacementDraft {
    data class State(val move: ModelMove, val history: PrecisionMoveEditor.History)

    private fun canonical(v:Float)=if(v==0f) 0f else v
    private fun moveValues(m: ModelMove) = listOf(m.eastM, m.northM, m.upM, m.yawDeg).map(::canonical)
    private fun placementValues(p: ModelPlacement) = listOf(
        p.scale, p.yawDeg, p.pitchDeg, p.rollDeg, p.verticalOffsetM,
        p.originOffsetXM, p.originOffsetYM, p.originOffsetZM,
        p.moveEastM, p.moveNorthM, p.moveUpM
    ).map(::canonical)

    private fun encodeValues(values: List<Float>): JSONArray = JSONArray().apply {
        values.forEach { require(it.isFinite()); put(it.toDouble()) }
    }

    private fun decodeValues(array: JSONArray, count: Int): List<Float> {
        require(array.length() == count)
        return List(count) { i ->
            val number = array.get(i) as? Number ?: throw IllegalArgumentException("Expected numeric placement")
            val value = number.toDouble()
            val result = value.toFloat()
            require(value.isFinite() && result.isFinite())
            require(result.toDouble() == value) { "Placement value is not an exact Float" }
            canonical(result)
        }
    }

    private fun decodeMove(array: JSONArray): ModelMove {
        val v = decodeValues(array, 4)
        return ModelMove(v[0], v[1], v[2], v[3])
    }

    private fun encodeStack(stack: List<ModelMove>): JSONArray = JSONArray().apply {
        require(stack.size <= 64)
        stack.forEach { put(encodeValues(moveValues(it))) }
    }

    private fun decodeStack(array: JSONArray): List<ModelMove> {
        require(array.length() <= 64)
        return List(array.length()) { decodeMove(array.getJSONArray(it)) }
    }

    fun encode(base: ModelPlacement, updatedAt: Long, globalScale: Float, state: State): JSONObject {
        require(globalScale.isFinite() && globalScale > 0f)
        return JSONObject().put("version", 1)
            .put("updatedAt", updatedAt.toString())
            .put("base", encodeValues(placementValues(base)))
            .put("origin", base.placementOrigin.name)
            .put("globalScale", globalScale.toDouble())
            .put("move", encodeValues(moveValues(state.move)))
            .put("undo", encodeStack(state.history.undo))
            .put("redo", encodeStack(state.history.redo))
    }

    /** Refuse stale or malformed placement state before installing any move or history. */
    fun decode(record: JSONObject, base: ModelPlacement, updatedAt: Long, globalScale: Float): State {
        require((record.get("version") as? Number)?.toDouble() == 1.0)
        require(record.get("updatedAt") == updatedAt.toString()) { "Stored placement revision changed" }
        require(record.get("origin") == base.placementOrigin.name)
        require(decodeValues(record.getJSONArray("base"), 11) == placementValues(base)) {
            "Stored placement changed"
        }
        require(globalScale.isFinite() && globalScale > 0f)
        require(decodeValues(JSONArray().put(record.get("globalScale")), 1).single() == globalScale) {
            "Global model scale changed"
        }
        val move = decodeMove(record.getJSONArray("move"))
        val history = PrecisionMoveEditor.History(
            decodeStack(record.getJSONArray("undo")), decodeStack(record.getJSONArray("redo"))
        )
        // Finite deltas alone do not guarantee representable effective placement.
        (listOf(move) + history.undo + history.redo).forEach {
            require(placementValues(base + it).all { v -> v.isFinite() })
        }
        return State(move, history)
    }
}
