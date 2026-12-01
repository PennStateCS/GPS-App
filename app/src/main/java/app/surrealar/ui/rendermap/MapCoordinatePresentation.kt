package app.surrealar.ui.rendermap

import app.surrealar.coords.CoordinateFormat
import app.surrealar.coords.CoordinateSystemService
import app.surrealar.coords.ConvertedPosition
import app.surrealar.domain.model.Coordinate

/** A single conversion for position, height and reference; never silently substitute raw altitude. */
internal object MapCoordinatePresentation {
    fun height(p:ConvertedPosition):String =
        if(p.height!=null) CoordinateFormat.height(p)
        else p.heightUnavailableReason ?: "Height unavailable"

    fun describe(service:CoordinateSystemService,c:Coordinate,cache:MapConversionCache?=null):Pair<String,String> =
        runCatching {
            val p=cache?.details(c)?.first ?: service.convert(c)
            (CoordinateFormat.horizontal(p,7)+" · "+CoordinateFormat.systemSummary(p)) to height(p)
        }.getOrElse { "Position conversion unavailable" to "Height unavailable" }
}
