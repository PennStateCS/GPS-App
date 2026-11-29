package consumer;

import io.github.pennstatecs.geokit.ar.model.ModelTransform;
import io.github.pennstatecs.geokit.convert.ConvertedCoordinate;
import io.github.pennstatecs.geokit.convert.CoordinateConverter;
import io.github.pennstatecs.geokit.convert.Epochs;
import io.github.pennstatecs.geokit.ellipsoid.GeodeticPosition;
import io.github.pennstatecs.geokit.convert.GeodeticDatum;
import io.github.pennstatecs.geokit.convert.LengthUnit;
import io.github.pennstatecs.geokit.convert.OutputSystem;
import io.github.pennstatecs.geokit.convert.SourcePosition;
import io.github.pennstatecs.geokit.convert.TargetSystem;
import io.github.pennstatecs.geokit.convert.VerticalReference;
import io.github.pennstatecs.geokit.geoid.Geoid18Grid;
import io.github.pennstatecs.geokit.gnss.nmea.parse.NmeaFrameStatus;
import io.github.pennstatecs.geokit.gnss.nmea.parse.NmeaFraming;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;

/**
 * Representative GeoKit calls from Java. Kotlin `object`s are reached through INSTANCE and companion members through
 * Companion; functions taking the Kotlin value class CoordinateEpoch have mangled JVM names, so Java uses the
 * Epochs facade (plain double epochs) or CoordinateConverter / ConversionPipeline (epoch as a decimal year).
 */
public class JavaInteropTest {

    @Test
    public void conversionFromJava() {
        CoordinateConverter converter = new CoordinateConverter(Geoid18Grid.Companion.fromClasspath());
        SourcePosition source = new SourcePosition(40.7934, -77.86, 350.0, null, GeodeticDatum.WGS84_ITRF2014, 2026.886);
        ConvertedCoordinate out = converter.convert(source, new OutputSystem(
            new TargetSystem.StatePlane(6562), GeodeticDatum.NAD83_2011, LengthUnit.US_SURVEY_FOOT,
            VerticalReference.GEOID18_ORTHOMETRIC));
        assertNotNull(out.getEasting());
        assertNotNull(out.getHeight());
        assertEquals("NAVD88", out.getVerticalDatumName());
    }

    @Test
    public void objectsFromJava() {
        assertEquals(NmeaFrameStatus.MALFORMED, NmeaFraming.INSTANCE.check("not nmea"));
        assertEquals(1.0f, ModelTransform.INSTANCE.normalizationScale(10f), 0f);
    }

    @Test
    public void epochsAndDatumTransformFromJava() {
        double epoch = Epochs.decimalYearFromEpochMillis(1_795_000_000_000L);
        GeodeticPosition nad = Epochs.transform(GeodeticDatum.WGS84_ITRF2014, GeodeticDatum.NAD83_2011,
            new GeodeticPosition(40.7934, -77.86, 350.0), epoch);
        assertNotNull(nad);
        assertEquals(40.7934, nad.getLatDeg(), 1e-4);
    }
}
