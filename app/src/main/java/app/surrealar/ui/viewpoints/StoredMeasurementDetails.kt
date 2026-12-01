package app.surrealar.ui.viewpoints

import app.surrealar.domain.model.Coordinate
import app.surrealar.domain.model.MeasurementSummaryCodec
import app.surrealar.gnss.status.GnssStatusInterpreter
import io.github.pennstatecs.geokit.gnss.accuracy.VerticalAccuracyValidity
import io.github.pennstatecs.geokit.gnss.accuracy.VerticalAccuracyStatus
import io.github.pennstatecs.geokit.gnss.model.MeasurementOrigin
import io.github.pennstatecs.geokit.gnss.model.RtkStatus
import java.util.Locale

/** Interpret historical observations, not live receiver health or verified field accuracy. */
internal object StoredMeasurementDetails {
    fun summary(c:Coordinate)=MeasurementSummaryCodec.decode(c.measurementSummaryJson,c.averagedSamples)
    fun horizontal(c:Coordinate)=c.horizontalAccuracyM?.takeIf { it.isFinite() && it>0 }
    fun vertical(c:Coordinate)=c.verticalAccuracyM?.takeIf { VerticalAccuracyValidity.classify(it)==VerticalAccuracyStatus.VALID }
    fun horizontalOrigin(c:Coordinate)=summary(c)?.lastHorizontalAccuracy
    fun verticalOrigin(c:Coordinate)=summary(c)?.lastVerticalAccuracy
    fun originLabel(origin:MeasurementOrigin?)=when(origin) {
        MeasurementOrigin.NMEA -> "Receiver/NMEA"
        MeasurementOrigin.PLATFORM -> "Device platform"
        MeasurementOrigin.DERIVED_MIXED -> "Derived / mixed (may be estimated)"
        else -> "Unknown"
    }
    fun status(raw:String?):RtkStatus? = when(val token=raw?.trim()?.uppercase(Locale.US)) {
        null,"" -> null
        "FIXED" -> RtkStatus.FIX
        "GPS","AUTONOMOUS" -> RtkStatus.SINGLE
        "NO FIX","NOFIX" -> RtkStatus.NONE
        else -> RtkStatus.fromPrefKey(token,RtkStatus.INVALID)
    }
    fun quality(raw:String?,accuracy:Double?,origin:MeasurementOrigin?):String? {
        val status=status(raw)
        val h=accuracy?.takeIf { it.isFinite() && it>0 }
        val reported=origin==MeasurementOrigin.NMEA || origin==MeasurementOrigin.PLATFORM
        if(status==null) return if(h==null)null else "Accuracy origin: "+originLabel(origin)
        if(status==RtkStatus.NONE || status==RtkStatus.INVALID) return "No or unknown fix"
        if(status==RtkStatus.DEAD_RECKONING) return "Dead reckoning"
        return when(GnssStatusInterpreter.quality(status,h,!reported)) {
            GnssStatusInterpreter.Quality.HIGH_ACCURACY -> "RTK Fixed · reported accuracy within target"
            GnssStatusInterpreter.Quality.FIX_UNVERIFIED -> "RTK Fixed · accuracy unverified"
            GnssStatusInterpreter.Quality.ACCURACY_BELOW_TARGET -> "RTK Fixed · accuracy below target"
            GnssStatusInterpreter.Quality.FLOAT -> "RTK Float"
            GnssStatusInterpreter.Quality.LOW_ACCURACY -> "Reported accuracy low"
            GnssStatusInterpreter.Quality.POSITION_AVAILABLE -> if(status==RtkStatus.DGPS)"DGPS" else "Single"
        }
    }
    fun quality(c:Coordinate)=quality(c.rtkStatus,horizontal(c),horizontalOrigin(c))
    fun accuracyQualifier(origin:MeasurementOrigin?)=when(origin) {
        MeasurementOrigin.NMEA,MeasurementOrigin.PLATFORM -> "reported"
        MeasurementOrigin.DERIVED_MIXED -> "derived/mixed"
        else -> "origin unknown"
    }
    fun originRows(c:Coordinate):List<CoordinateDetailFormatter.ProvenanceRow> {
        val s=summary(c) ?: return if(c.measurementSummaryJson==null)emptyList() else
            listOf(CoordinateDetailFormatter.ProvenanceRow("Measurement provenance","Unavailable or invalid"))
        fun row(label:String,value:String)=CoordinateDetailFormatter.ProvenanceRow(label,value)
        val count=c.averagedSamples!!
        val geoid=s.geoidNmea+s.geoidPlatform+s.geoidMixed+s.geoidOther
        return listOf(
            row("Ellipsoidal height origins","${s.ellipsoidalNmea} NMEA / ${s.ellipsoidalPlatform} platform / ${s.ellipsoidalOther} other (of $count)"),
            row("Geoid separation origins","${s.geoidNmea} NMEA / ${s.geoidPlatform} platform / ${s.geoidMixed} mixed / ${s.geoidOther} other / ${count-geoid} unavailable"),
            row("Final horizontal accuracy origin",originLabel(s.lastHorizontalAccuracy)),
            row("Final vertical accuracy origin",originLabel(s.lastVerticalAccuracy)),
            row("Accuracy interpretation","Final-epoch accuracy is not uncertainty of the averaged position.")
        )
    }
}
