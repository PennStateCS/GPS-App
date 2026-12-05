package app.surrealar.domain.usecase

import app.surrealar.domain.model.Coordinate
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ValidateCoordinateForSaveUseCaseTest {

    private val validate = ValidateCoordinateForSaveUseCase()

    private fun coord(
        lat: Double = 41.0,
        lon: Double = -76.0,
        alt: Double = 100.0,
        quatW: Double? = null, quatX: Double? = null, quatY: Double? = null, quatZ: Double? = null,
        adjScale: Double? = null, eusX: Double? = null, eusY: Double? = null, eusZ: Double? = null,
        verticalOffsetM: Double? = null,
    ) = Coordinate(
        id = "c1", name = "P", latitude = lat, longitude = lon, altitude = alt,
        timestamp = 1_000L, icon = "ic_pin", color = 0,
        modelQuatW = quatW, modelQuatX = quatX, modelQuatY = quatY, modelQuatZ = quatZ,
        modelAdjScale = adjScale, modelAdjEusXM = eusX, modelAdjEusYM = eusY, modelAdjEusZM = eusZ,
        modelVerticalOffsetM = verticalOffsetM,
    )

    /** An identity canonical placement, scale overridable, used to exercise the placement checks. */
    private fun withScale(scale: Double) =
        coord(quatW = 1.0, quatX = 0.0, quatY = 0.0, quatZ = 0.0, adjScale = scale, eusX = 0.0, eusY = 0.0, eusZ = 0.0)

    @Test fun validCoordinate_passes() = assertTrue(validate(coord()).isValid)

    @Test fun validCanonicalPlacement_passes() = assertTrue(validate(withScale(2.0)).isValid)

    @Test fun outOfRangeLatLon_rejected() {
        assertFalse(validate(coord(lat = 200.0)).isValid)
        assertFalse(validate(coord(lon = 999.0)).isValid)
    }

    @Test fun nullIsland_rejectedByDefault_butAllowedWhenRequested() {
        val zero = coord(lat = 0.0, lon = 0.0)
        assertFalse(validate(zero).isValid)
        val allowed = validate(zero, allowNullIsland = true)
        assertTrue(allowed.errors.none { it.contains("0,0") })
    }

    @Test fun nonFiniteAltitude_rejected() =
        assertFalse(validate(coord(alt = Double.NaN)).isValid)

    @Test fun nonPositiveCanonicalScale_rejected() {
        // Every column present but the scale is not a usable similarity → Invalid → rejected (§9/§3).
        assertFalse(validate(withScale(0.0)).isValid)
        assertFalse(validate(withScale(-1.0)).isValid)
        assertTrue(validate(withScale(2.0)).isValid)
    }

    @Test fun nonFiniteCanonicalPlacement_rejected() =
        assertFalse(validate(coord(
            quatW = 1.0, quatX = 0.0, quatY = 0.0, quatZ = 0.0,
            adjScale = 1.0, eusX = Double.POSITIVE_INFINITY, eusY = 0.0, eusZ = 0.0)).isValid)

    @Test fun tornCanonicalPlacement_rejected() =
        // A partial write (some canonical columns set, some not) is a data-integrity fault, not a placement.
        assertFalse(validate(coord(quatW = 1.0)).isValid)

    @Test fun nonFiniteAnchoringOffset_rejected() =
        assertFalse(validate(coord(verticalOffsetM = Double.NaN)).isValid)
}
