package io.github.pennstatecs.geokit.smoke

import io.github.pennstatecs.geokit.convert.*
import io.github.pennstatecs.geokit.crs.CrsLookup
import io.github.pennstatecs.geokit.crs.CrsRegistry
import io.github.pennstatecs.geokit.datum.FrameTransformationRegistry
import io.github.pennstatecs.geokit.geoid.Geoid18Grid
import io.github.pennstatecs.geokit.geoid.Geoid2022Model
import io.github.pennstatecs.geokit.geoid.Geoid2022TimeDependent
import org.junit.Assert.*
import org.junit.Test

class CoreJvmSmokeTest {
    @Test fun `standalone JVM converts SPCS2022 and GEOID2022 at a coordinate epoch`() {
        val frames = FrameTransformationRegistry.NSRS2022_BETA
        val zone = (CrsRegistry(frameRegistry = frames).byId("spcs2022:421001") as CrsLookup.Found).definition
        val model = Geoid2022TimeDependent(Geoid2022Model.bundled())
        val converter = ConversionPipeline(GeoidLookup.of(Geoid18Grid.fromClasspath()),
            betaFrames = frames, geoid2022Model = { model })
        val source = SourcePosition(40.7934, -77.86, 350.0, null, GeodeticDatum.WGS84_ITRF2014, 2026.886)
        val result = converter.convert(source, ConversionRequest(
            HorizontalOutput.Beta(BetaTarget.StatePlane(zone)), HeightOutput.Geoid2022, allowBeta = true))
        assertNotNull(result.eastingM)
        assertNotNull(result.northingM)
        assertTrue(result.modelHeight is ModelHeight.Value)
        assertNotNull(result.heightM)
        assertEquals(source.epochYear, result.epochYear, 0.0)
    }
}
