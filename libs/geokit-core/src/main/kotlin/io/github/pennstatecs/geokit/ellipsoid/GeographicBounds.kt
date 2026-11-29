package io.github.pennstatecs.geokit.ellipsoid

/** Ordinary min/max latitude and longitude extent in degrees.
 * This representation deliberately does not wrap across the antimeridian.
 * It preserves the conventional persisted min/max footprint semantics.
 */
public data class GeographicBounds(
    val minLat: Double, val maxLat: Double, val minLon: Double, val maxLon: Double
) {
    public fun getCenterLat(): Double = (minLat + maxLat) / 2.0
    public fun getCenterLon(): Double = (minLon + maxLon) / 2.0
    public fun getWidth(): Double = maxLon - minLon
    public fun getHeight(): Double = maxLat - minLat

    public companion object {
        /** Empty input has no extent. Values are not filtered or normalized. */
        public fun fromPoints(points: Iterable<Pair<Double, Double>>): GeographicBounds? {
            val iterator = points.iterator()
            if (!iterator.hasNext()) return null
            val first = iterator.next()
            var minLat = first.first; var maxLat = first.first
            var minLon = first.second; var maxLon = first.second
            while (iterator.hasNext()) {
                val (lat,lon) = iterator.next()
                minLat = minOf(minLat,lat); maxLat = maxOf(maxLat,lat)
                minLon = minOf(minLon,lon); maxLon = maxOf(maxLon,lon)
            }
            return GeographicBounds(minLat,maxLat,minLon,maxLon)
        }
    }
}
