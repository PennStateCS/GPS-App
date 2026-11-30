package app.surrealar.coords

import app.surrealar.settings.model.CoordinateSystemSettings
import app.surrealar.settings.model.VerticalReference
import io.github.pennstatecs.geokit.convert.HeightUnavailableReason
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** GeoKit rejects NaN heights (2026-11-28); the app maps a legacy NaN altitude to "unknown" before converting. */
class CoordinateInputValidationTest {
    private val converter = CoordinateConverter({ _, _ -> 30.0 }) { null }

    @Test fun `a NaN stored altitude converts as an unknown height`() {
        val c = app.surrealar.domain.model.Coordinate(id="legacy",name="legacy",latitude=41.0,longitude=-76.0,
            altitude=Double.NaN,altitudeMsl=Double.NaN,timestamp=1767225600000L,icon="",color=0)
        val src = storedGeoSourcePosition(c,CoordinateSystemSettings())
        for (v in listOf(VerticalReference.ELLIPSOIDAL, VerticalReference.NAVD88_GEOID18)) {
            val p = converter.convert(src, CoordinateSystemSettings(vertical = v))
            assertNull("$v", p.height)
            assertEquals("$v", HeightUnavailableReason.NO_ELLIPSOIDAL_HEIGHT.description, p.heightUnavailableReason)
        }
        assertNull(converter.convert(src, CoordinateSystemSettings(vertical = VerticalReference.RECEIVER_MSL)).height)
    }
}
