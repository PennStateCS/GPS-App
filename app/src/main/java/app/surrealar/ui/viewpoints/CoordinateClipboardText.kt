package app.surrealar.ui.viewpoints

import app.surrealar.coords.CoordinateFormat
import app.surrealar.coords.ConvertedPosition
import java.util.Locale

/** Clipboard output describes the exact displayed result, including a labelled fallback. */
internal object CoordinateClipboardText {
    fun geographic(p:ConvertedPosition):String =
        String.format(Locale.US,"%.8f, %.8f (%s)",p.latDeg,p.lonDeg,CoordinateFormat.datumLabel(p))+
            (p.systemNote?.let { "; $it" } ?: "")
    fun grid(p:ConvertedPosition):String? =
        if(p.easting==null || p.northing==null)null else
            CoordinateFormat.copyText(p)+(if(p.outsideZone)"; outside zone" else "")+
                (p.systemNote?.let { "; $it" } ?: "")
    fun complete(p:ConvertedPosition):String =
        (grid(p) ?: geographic(p))+"; "+(p.height?.let { CoordinateFormat.height(p).replace(",","") }
            ?: ("Height unavailable: "+(p.heightUnavailableReason ?: p.verticalLabel)))+
            "; "+CoordinateFormat.systemSummary(p)
}
