package app.surrealar.ui.viewpoints

import app.surrealar.coords.StoredDatum
import app.surrealar.coords.storedConversionEpoch
import app.surrealar.domain.model.Coordinate
import app.surrealar.domain.model.validCoordinateEpochOrNull
import app.surrealar.settings.model.CoordinateSystemSettings
import java.util.Locale

/** Explain legacy conversion policy without changing stored measurements or conversion inputs. */
internal object CoordinateReferenceDetails {
    fun rows(c:Coordinate,s:CoordinateSystemSettings):List<CoordinateDetailFormatter.ProvenanceRow> {
        fun row(k:String,v:String)=CoordinateDetailFormatter.ProvenanceRow(k,v)
        val known=StoredDatum.knownDatum(c.crsEpsg)
        val recorded=validCoordinateEpochOrNull(c.coordinateEpoch)
        val usesRecorded=(s.usesCoordinateEpoch || StoredDatum.isItrf2020(c.crsEpsg)) && recorded!=null
        val state=when {
            known==null -> "Unknown/unsupported CRS; legacy display assumes WGS84 as ITRF2014"
            c.sourceFrame==null -> "Source frame not recorded; display uses stored CRS"
            !StoredDatum.hasConsistentFrame(c.crsEpsg,c.sourceFrame) -> "CRS/frame mismatch or unsupported frame; display uses CRS"
            recorded==null -> "CRS/frame consistent; coordinate epoch unknown"
            else -> "CRS/frame consistent (not field verification)"
        }
        val epoch=storedConversionEpoch(c.crsEpsg,c.coordinateEpoch,c.timestamp,s)
        return listOf(row("Stored CRS",c.crsEpsg?.let { "EPSG:$it" } ?: "Unknown"),
            row("Reference integrity",state),
            row("Display conversion epoch",String.format(Locale.US,"%.3f (%s)",epoch,
                if(usesRecorded)"recorded coordinate epoch" else if(recorded!=null)"capture time; legacy display policy" else "capture time fallback")))
    }
}
