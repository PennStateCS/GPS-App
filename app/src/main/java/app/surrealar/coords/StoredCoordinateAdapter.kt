package app.surrealar.coords

import app.surrealar.data.local.entity.CoordinateEntity
import app.surrealar.domain.model.Coordinate
import app.surrealar.settings.model.CoordinateSystemSettings
import io.github.pennstatecs.geokit.convert.SourcePosition

/** Preserve legacy display epoch policy; precision operations use explicit provenance separately. */
internal fun storedConversionEpoch(epsg: Int?, epoch: Double?, timestamp: Long,
    settings: CoordinateSystemSettings): Double =
    StoredDatum.resolvedEpoch(
        if (settings.usesCoordinateEpoch || StoredDatum.isItrf2020(epsg)) epoch else null,
        timestamp).decimalYear

private fun nativeSource(lat: Double, lon: Double, height: Double, msl: Double?,
    epsg: Int?, epoch: Double?, timestamp: Long, settings: CoordinateSystemSettings): SourcePosition =
    SourcePosition(lat,lon,height.takeIf { it.isFinite() },msl?.takeIf { it.isFinite() },
        StoredDatum.geodeticDatum(epsg),storedConversionEpoch(epsg,epoch,timestamp,settings))

internal fun storedGeoSourcePosition(c: Coordinate, s: CoordinateSystemSettings): SourcePosition =
    nativeSource(c.latitude,c.longitude,c.altitude,c.altitudeMsl,c.crsEpsg,c.coordinateEpoch,c.timestamp,s)

internal fun storedGeoSourcePosition(c: CoordinateEntity, s: CoordinateSystemSettings): SourcePosition =
    nativeSource(c.latitude,c.longitude,c.altitude,c.altitudeMsl,c.crsEpsg,c.coordinateEpoch,c.timestamp,s)
