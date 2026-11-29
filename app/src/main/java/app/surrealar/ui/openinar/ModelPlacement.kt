package app.surrealar.ui.openinar

import app.surrealar.data.local.entity.CoordinateEntity
import app.surrealar.data.local.entity.ModelEntity
import io.github.pennstatecs.geokit.ar.model.ModelPlacement
import io.github.pennstatecs.geokit.ar.model.ModelPlacementOrigin

typealias PlacementResolution = io.github.pennstatecs.geokit.ar.model.PlacementResolution

/**
 * Effective placement for the AR renderer ([PlacementResolution]). Returns identity when no model is linked.
 *
 * [ModelPlacement] itself lives in geokit-ar; this adapter stays in the app because it reads the database entities.
 */
fun ModelPlacement.Companion.resolve(coordinate: CoordinateEntity, model: ModelEntity?): ModelPlacement {
    if (model == null) return ModelPlacement()
    return PlacementResolution.resolve(
        scale = coordinate.modelScale, defaultScale = model.defaultScale,
        yawDeg = coordinate.modelYawDeg, defaultYawDeg = model.defaultYawDeg,
        pitchDeg = coordinate.modelPitchDeg, rollDeg = coordinate.modelRollDeg,
        verticalOffsetM = coordinate.modelVerticalOffsetM,
        originOffsetXM = coordinate.modelOriginOffsetXM, originOffsetYM = coordinate.modelOriginOffsetYM,
        originOffsetZM = coordinate.modelOriginOffsetZM,
        defaultOriginOffsetXM = model.originOffsetXM, defaultOriginOffsetYM = model.originOffsetYM,
        defaultOriginOffsetZM = model.originOffsetZM,
        placementOrigin = coordinate.modelPlacementOrigin,
        moveEastM = coordinate.modelMoveEastM, moveNorthM = coordinate.modelMoveNorthM, moveUpM = coordinate.modelMoveUpM,
    )
}
