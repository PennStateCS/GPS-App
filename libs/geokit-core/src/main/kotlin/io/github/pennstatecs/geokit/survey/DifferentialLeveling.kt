package io.github.pennstatecs.geokit.survey

import kotlin.math.*

/** One differential leveling section, backsight minus foresight is observed elevation change.
 * Length is actual leveling route length in metres (not straight-line endpoint distance).
 * For multiple setups, pass one section per setup or aggregate the BS/FS sums consistently.
 */
public class LevelSection(public val backsightM: Double, public val foresightM: Double,
    public val routeLengthM: Double) {
    init {
        require(backsightM.isFinite() && foresightM.isFinite() && routeLengthM.isFinite() && routeLengthM > 0)
        require((backsightM-foresightM).isFinite())
    }
    public val observedRiseM: Double get() = backsightM-foresightM
}

/** Leveling misclosure (observed minus known rise), with total route length. */
public class LevelClosure internal constructor(public val misclosureM: Double, public val routeLengthM: Double) {
    /** Absolute misclosure divided by square root of route kilometres, mm/sqrt(km). Inputs must be metres (convert feet first). */
    public val normalizedMisclosureMmPerSqrtKm: Double get() = abs(misclosureM)*1000/sqrt(routeLengthM/1000)
    /** Caller supplies applicable tolerance coefficient; no surveying class is inferred. */
    public fun withinTolerance(coefficientMmPerSqrtKm: Double): Boolean {
        require(coefficientMmPerSqrtKm.isFinite() && coefficientMmPerSqrtKm >= 0)
        return normalizedMisclosureMmPerSqrtKm <= coefficientMmPerSqrtKm
    }
}

/** Distance-proportional or equal-per-section correction. Equal section weights assume comparable precision. */
public enum class LevelAdjustmentMethod { DISTANCE, EQUAL_SECTIONS }

public class AdjustedLevelSection internal constructor(public val observed: LevelSection,
    public val correctionM: Double, public val elevationM: Double) {
    public val adjustedRiseM: Double get() = observed.observedRiseM+correctionM
}

public class LevelAdjustment internal constructor(public val closure: LevelClosure,
    public val method: LevelAdjustmentMethod, sections: List<AdjustedLevelSection>) {
    public val sections: List<AdjustedLevelSection> = java.util.Collections.unmodifiableList(ArrayList(sections))
}

/** Traditional differential leveling; all elevations share one vertical reference.
 * No refraction, collimation, orthometric or other physical corrections are inferred.
 */
public object DifferentialLeveling {
    public fun closure(startElevationM: Double, endElevationM: Double, sections: List<LevelSection>): LevelClosure {
        require(startElevationM.isFinite() && endElevationM.isFinite() && sections.isNotEmpty())
        val error = sections.sumOf { it.observedRiseM } - (endElevationM-startElevationM)
        val length = sections.sumOf { it.routeLengthM }
        require(error.isFinite() && length.isFinite() && length > 0)
        return LevelClosure(error,length)
    }
    public fun adjust(startElevationM: Double, endElevationM: Double, sections: List<LevelSection>,
        method: LevelAdjustmentMethod): LevelAdjustment {
        val c=closure(startElevationM,endElevationM,sections)
        var elevation=startElevationM
        val adjusted=sections.map { s ->
            val fraction=if(method==LevelAdjustmentMethod.DISTANCE) s.routeLengthM/c.routeLengthM else 1.0/sections.size
            val correction=-c.misclosureM*fraction
            elevation+=s.observedRiseM+correction
            require(elevation.isFinite())
            AdjustedLevelSection(s,correction,elevation)
        }
        return LevelAdjustment(c,method,adjusted)
    }
}
