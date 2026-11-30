package app.surrealar.data.repository.mapper

import app.surrealar.coords.StoredDatum
import app.surrealar.data.local.entity.CoordinateEntity
import io.github.pennstatecs.geokit.ellipsoid.Geodesic
import io.github.pennstatecs.geokit.ellipsoid.WrappedGeographicBounds
import io.github.pennstatecs.geokit.validation.LatLonValidation
import io.github.pennstatecs.geokit.ellipsoid.GeodeticPosition

/** WGS84 visualization queries, not common-epoch survey certification. Unknown CRS codes
 * (non-null unsupported codes) and contradictory explicit frame metadata are excluded.
 * A null CRS with no explicit frame uses the historical WGS84 display fallback only;
 * no survey provenance is inferred and no stored record is rewritten.
 */
internal object CoordinateSpatialQueries {
    private fun position(row: CoordinateEntity): GeodeticPosition? {
        if (row.crsEpsg != null && StoredDatum.knownDatum(row.crsEpsg) == null) return null
        if (row.sourceFrame != null && !StoredDatum.hasConsistentFrame(row.crsEpsg,row.sourceFrame)) return null
        if (!LatLonValidation.isValidLatitude(row.latitude) ||
            !LatLonValidation.isValidLongitude(row.longitude)) return null
        return try {
            StoredDatum.plot(row).takeIf {
                LatLonValidation.isValidLatitude(it.latDeg) && LatLonValidation.isValidLongitude(it.lonDeg)
            }
        } catch (e: java.util.concurrent.CancellationException) { throw e }
        catch (_: IllegalArgumentException) { null }
    }

    fun nearest(rows: List<CoordinateEntity>, lat: Double, lon: Double, limit: Int): List<CoordinateEntity> {
        require(LatLonValidation.isValidLatitude(lat) && LatLonValidation.isValidLongitude(lon))
        require(limit >= 0)
        if (limit == 0) return emptyList()
        return rows.mapNotNull { row ->
            position(row)?.let { row to Geodesic.distanceM(lat,lon,it.latDeg,it.lonDeg) }
        }.filter { it.second.isFinite() }.sortedWith(compareBy<Pair<CoordinateEntity,Double>> { it.second }
            .thenBy { it.first.id }).take(limit).map { it.first }
    }

    fun within(rows: List<CoordinateEntity>, minLat: Double, minLon: Double,
        maxLat: Double, maxLon: Double): List<CoordinateEntity> {
        require(LatLonValidation.isValidLatitude(minLat) && LatLonValidation.isValidLatitude(maxLat) && minLat <= maxLat)
        require(LatLonValidation.isValidLongitude(minLon) && LatLonValidation.isValidLongitude(maxLon))
        val global = minLon == -180.0 && maxLon == 180.0
        fun canonical(lon: Double) = if (lon == 180.0) -180.0 else lon
        val bounds = if (global) null else WrappedGeographicBounds(
            minLat, canonical(minLon), maxLat, canonical(maxLon))
        return rows.filter { row -> position(row)?.let {
            bounds?.contains(it.latDeg, it.lonDeg) ?: (it.latDeg in minLat..maxLat)
        } == true }
    }
}
