package io.github.pennstatecs.geokit.convert

import io.github.pennstatecs.geokit.datum.CoordinateEpoch
import io.github.pennstatecs.geokit.datum.FrameTransformationLookup
import io.github.pennstatecs.geokit.datum.FrameTransformationRegistry
import io.github.pennstatecs.geokit.datum.ReferenceFrame
import io.github.pennstatecs.geokit.ellipsoid.GeodeticPosition
import io.github.pennstatecs.geokit.geoid.Geoid2022Model
import io.github.pennstatecs.geokit.geoid.Geoid2022TimeDependent
import io.github.pennstatecs.geokit.geoid.Geoid2022VelocityResult
import io.github.pennstatecs.geokit.geoid.GeoidModelId
import io.github.pennstatecs.geokit.geoid.GeoidResult
import io.github.pennstatecs.geokit.geoid.GeoidUnavailableReason
import io.github.pennstatecs.geokit.geoid.GlobalGeoidModels
import org.junit.Assert.*
import org.junit.Test

class ModelHeightConverterTest {
    private val source = SourcePosition(41.3477, -76.0226, 390.0, 123.0, GeodeticDatum.NAD83_2011, 2026.886)
    private val converter = ModelHeightConverter()

    @Test fun `global models use WGS84 position and preserve exact subtraction`() {
        val w = (FrameTransformationRegistry.DEFAULT.find(source.datum.frame, ReferenceFrame.WGS84_AS_ITRF2014,
            CoordinateEpoch(source.epochYear)) as FrameTransformationLookup.Available)
            .apply(GeodeticPosition(source.latDeg, source.lonDeg, source.ellipsoidalHeightM!!))
        for (model in listOf(GlobalGeoidModels.egm96(), GlobalGeoidModels.egm2008())) {
            val n = model.undulation(w.latDeg, w.lonDeg) as GeoidResult.Value
            val result = converter.global(source, model.info.id) { model } as ModelHeight.Value
            assertEquals(w.heightM, result.ellipsoidalHeightM, 0.0)
            assertEquals(n.undulationM, result.undulationM, 0.0)
            assertEquals(w.heightM - n.undulationM, result.heightM, 0.0)
            assertEquals(model.info.id, result.model)
            assertEquals(n.verticalDatum, result.verticalDatum)
        }
    }

    @Test fun `geoid2022 uses transformed position and the coordinate epoch`() {
        val model = Geoid2022Model.bundled()
        val epoch = source.epochYear
        val p = (FrameTransformationRegistry.DEFAULT.find(source.datum.frame, ReferenceFrame.ITRF2020,
            CoordinateEpoch(epoch)) as FrameTransformationLookup.Available)
            .apply(GeodeticPosition(source.latDeg, source.lonDeg, source.ellipsoidalHeightM!!))
        var observedEpoch = 0.0
        val result = converter.geoid2022(source, true) {
            { lat, lon, e -> observedEpoch = e; model.undulationAt(lat, lon, 2026, 11, 20) }
        } as ModelHeight.Value
        val n = model.undulationAt(p.latDeg, p.lonDeg, 2026, 11, 20) as GeoidResult.Value
        assertEquals(epoch, observedEpoch, 0.0)
        assertEquals(p.heightM, result.ellipsoidalHeightM, 0.0)
        assertEquals(p.heightM - n.undulationM, result.heightM, 0.0)
    }

    @Test fun `missing heights do not resolve models and beta requires opt-in`() {
        val missing = source.copy(ellipsoidalHeightM = null)
        assertSame(ModelHeight.MissingEllipsoidalHeight, converter.global(missing, GeoidModelId.EGM96) { error("loaded") })
        assertSame(ModelHeight.MissingEllipsoidalHeight, converter.geoid2022(missing, true) { error("loaded") })
        assertTrue(runCatching { converter.geoid2022(missing, false) { error("loaded") } }.exceptionOrNull() is IllegalArgumentException)
        assertSame(ModelHeight.MissingModel, converter.global(source, GeoidModelId.EGM96) { null })
        assertSame(ModelHeight.MissingModel, converter.geoid2022(source, true) { null })
        assertTrue(runCatching { converter.global(source, GeoidModelId.GEOID18) { null } }.exceptionOrNull() is IllegalArgumentException)
    }

    @Test fun `geoid2022 uses epoch dependent rates and UTC day boundaries`() {
        val model = Geoid2022Model.bundled()
        val lookup = Geoid2022TimeDependent(model)
        val s = source.copy(latDeg = 61.2181, lonDeg = -149.9003,
            ellipsoidalHeightM = 30.0, datum = GeodeticDatum.ITRF2020)
        val at2020 = converter.geoid2022(s.copy(epochYear = 2020.0), true) { lookup::undulationAt } as ModelHeight.Value
        val at2030 = converter.geoid2022(s.copy(epochYear = 2030.0), true) { lookup::undulationAt } as ModelHeight.Value
        val rate = (model.velocity(s.latDeg, s.lonDeg) as Geoid2022VelocityResult.Value).metresPerYear
        val days = Geoid2022Model.modifiedJulianDay(2030, 1, 1) - Geoid2022Model.REFERENCE_MJD
        assertEquals(-rate * days / 365.25, at2030.heightM - at2020.heightM, 1e-12)
        assertEquals(model.undulationAt(s.latDeg, s.lonDeg, 2020, 1, 1), lookup.undulationAt(s.latDeg, s.lonDeg, 2020.0))
        assertTrue(runCatching { lookup.undulationAt(s.latDeg, s.lonDeg, Double.NaN) }.exceptionOrNull() is IllegalArgumentException)
    }

    @Test fun `unavailable model and missing frame are explicit without fallback`() {
        val unavailable = GeoidResult.Unavailable(GeoidUnavailableReason.DATA_LOADING, GeoidModelId.GEOID2022, "loading")
        val result = converter.geoid2022(source, true) { { _, _, _ -> unavailable } } as ModelHeight.GeoidUnavailable
        assertEquals(unavailable, result.result)
        val disconnected = ModelHeightConverter(FrameTransformationRegistry(emptyList()))
        assertTrue(disconnected.geoid2022(source, true) { { _, _, _ -> error("lookup after failed transformation") } } is ModelHeight.FrameUnavailable)
        assertTrue(runCatching {
            converter.geoid2022(source, true) { { _, _, _ -> GeoidResult.Value(1.0, GeoidModelId.EGM96, "EGM96") } }
        }.exceptionOrNull() is IllegalStateException)
    }
}
