package io.github.pennstatecs.geokit.ellipsoid

/** Smallest circular longitude interval enclosing a finite set of geographic points.
 * Longitudes are canonicalized to [-180,180). West > east indicates antimeridian crossing.
 * A zero-width interval is a single meridian, not the whole globe.
 * This is a point-set envelope, not a bound on geodesic edges or polygon interiors.
 */
public data class WrappedGeographicBounds(
    val southDeg: Double, val westDeg: Double, val northDeg: Double, val eastDeg: Double
) {
    init {
        require(southDeg.isFinite() && northDeg.isFinite() && southDeg in -90.0..90.0 &&
            northDeg in -90.0..90.0 && southDeg <= northDeg)
        require(westDeg.isFinite() && eastDeg.isFinite() &&
            westDeg >= -180.0 && westDeg < 180.0 && eastDeg >= -180.0 && eastDeg < 180.0)
    }
    public val crossesAntimeridian: Boolean get() = westDeg > eastDeg
    public val widthDeg: Double get() = eastwardDistance(westDeg,eastDeg)
    public val heightDeg: Double get() = northDeg-southDeg
    public val centerLatDeg: Double get() = (southDeg+northDeg)/2
    public val centerLonDeg: Double get() = canonical(westDeg+widthDeg/2)

    public fun contains(latDeg: Double, lonDeg: Double): Boolean {
        if (!latDeg.isFinite() || !lonDeg.isFinite() || latDeg !in southDeg..northDeg ||
            lonDeg !in -180.0..180.0) return false
        val lon = canonical(lonDeg)
        return if (crossesAntimeridian) lon >= westDeg || lon <= eastDeg else lon in westDeg..eastDeg
    }

    public companion object {
        private fun canonical(lon: Double): Double {
            val r = lon % 360.0
            return when { r >= 180.0 -> r-360.0; r < -180.0 -> r+360.0; r == 0.0 -> 0.0; else -> r }
        }
        private fun eastwardDistance(west: Double,east: Double): Double {
            val d = east-west
            return if (d < 0.0) d+360.0 else d
        }

        /** Exclude the largest gap on the circle. Equal gaps choose the first in sorted order.
         * Reject invalid coordinates rather than silently dropping them. Empty input returns null.
         */
        public fun fromPoints(points: Iterable<Pair<Double,Double>>): WrappedGeographicBounds? {
            val longitudes = ArrayList<Double>()
            var south = Double.POSITIVE_INFINITY
            var north = Double.NEGATIVE_INFINITY
            for ((lat,lon) in points) {
                require(lat.isFinite() && lat in -90.0..90.0 && lon.isFinite() && lon in -180.0..180.0)
                south=minOf(south,lat); north=maxOf(north,lat)
                longitudes.add(canonical(lon))
            }
            if (longitudes.isEmpty()) return null
            longitudes.sort()
            var largest = -1.0
            var gapStart = 0
            for (i in longitudes.indices) {
                val next = if (i == longitudes.lastIndex) longitudes.first()+360.0 else longitudes[i+1]
                val gap = next-longitudes[i]
                if (gap > largest) { largest=gap; gapStart=i }
            }
            return WrappedGeographicBounds(south,longitudes[(gapStart+1)%longitudes.size],north,longitudes[gapStart])
        }
    }
}
