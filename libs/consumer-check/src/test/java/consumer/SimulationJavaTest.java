package consumer;

import io.github.pennstatecs.geokit.accuracy.CartesianCovariance;
import io.github.pennstatecs.geokit.gnss.nmea.NmeaWriter;
import io.github.pennstatecs.geokit.gnss.simulation.GnssNoiseModel;
import io.github.pennstatecs.geokit.gnss.simulation.GnssWaypoint;
import io.github.pennstatecs.geokit.gnss.simulation.NmeaFaultSchedule;
import io.github.pennstatecs.geokit.gnss.simulation.NmeaLineFault;
import io.github.pennstatecs.geokit.gnss.simulation.ReceiverScenario;
import io.github.pennstatecs.geokit.gnss.simulation.ReceiverScenarioCodec;
import io.github.pennstatecs.geokit.gnss.simulation.ReceiverScenarios;
import io.github.pennstatecs.geokit.gnss.simulation.ScheduledNmeaLine;
import io.github.pennstatecs.geokit.gnss.simulation.SyntheticEpoch;
import io.github.pennstatecs.geokit.gnss.simulation.SyntheticGnss;
import io.github.pennstatecs.geokit.gnss.simulation.WaypointGnss;
import io.github.pennstatecs.geokit.receiver.emlid.nmea.EtcNotification;
import io.github.pennstatecs.geokit.receiver.emlid.nmea.EtcStateCode;
import io.github.pennstatecs.geokit.receiver.emlid.simulation.EmlidEtcWriter;
import io.github.pennstatecs.geokit.receiver.emlid.simulation.SyntheticEtc;
import io.github.pennstatecs.geokit.receiver.emlid.simulation.SyntheticPole;
import org.junit.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/** The simulation APIs from Java through the published artifacts: static entry points, List results, lambdas. */
public class SimulationJavaTest {
    private static final Instant START = Instant.parse("2026-11-29T12:00:00Z");

    @Test
    public void waypointScenarioAsList() {
        WaypointGnss sim = new WaypointGnss(41.0, -76.0, 100.0, 7L,
            Arrays.asList(new GnssWaypoint(0, 0, 0, 0), new GnssWaypoint(1000, 10, 0, 0)),
            new GnssNoiseModel(0.01, 0.01, 0.02, 2.0, 0, 0, 0));
        List<SyntheticEpoch> epochs = sim.epochList(START, 4, 500, i -> i == 1 ? 0 : 4, i -> i == 1 ? null : 1.0);
        assertEquals(4, epochs.size());
        assertNull(epochs.get(1).getLatitudeDeg());
        assertEquals(90.0, epochs.get(0).getCourseDeg(), 0.0);
        assertEquals(2, epochs.get(0).nmea(-33.0, 12, 0.8).size());

        CartesianCovariance cov = new CartesianCovariance(1e-4, 1e-4, 4e-4, 5e-5, 0, 0);
        List<SyntheticEpoch> withErrors = sim.epochList(START, 3, 1000, i -> 4, i -> null,
            Collections.singletonList(new GnssWaypoint(1000, 0, 0, 0.5)), cov);
        assertEquals(3, withErrors.size());
        List<SyntheticEpoch> outlier = sim.epochList(START, 3, 1000, i -> 4, i -> null,
            Collections.emptyList(), null, Collections.singletonList(new GnssWaypoint(2000, 1, 0, 0)));
        assertEquals(3, outlier.size());

        List<SyntheticEpoch> constant = new SyntheticGnss(41.0, -76.0, 0.0, 1L)
            .epochList(START, 2, 1000, 0, 1, 0, 0, 0, 0, i -> 1, i -> null);
        assertEquals(0.0, constant.get(1).getCourseDeg(), 0.0);
    }

    @Test
    public void writerFaultsAndTraces() {
        String gga = NmeaWriter.gga(START, 41.0, -76.0, 4, 12, 0.8, 100.0, -33.0, 1.0);
        String gst = NmeaWriter.gstFromCovariance(START, null, 0.0004, 0.0009, 0.0, 0.02);
        assertTrue(gga.length() <= NmeaWriter.MAX_LINE_LENGTH);
        List<ScheduledNmeaLine> lines = Arrays.asList(new ScheduledNmeaLine(0, gga), new ScheduledNmeaLine(10, gst));
        List<ScheduledNmeaLine> faulted = NmeaFaultSchedule.apply(lines,
            (i, line) -> new NmeaLineFault(false, i == 0 ? 20 : 0, null, i == 1));
        assertEquals(gga, faulted.get(1).getLine());
        assertEquals(10L, faulted.get(0).getElapsedMs());

        ReceiverScenario trace = ReceiverScenarios.reconnectWithLateLine(gga, gst, gga);
        String text = ReceiverScenarioCodec.encode(trace);
        assertEquals(text, ReceiverScenarioCodec.encode(ReceiverScenarioCodec.decode(text)));
        assertEquals(7, ReceiverScenarioCodec.decode(text, 100_000, 7).getEvents().size());
        ReceiverScenario late = NmeaFaultSchedule.applyToScenario(trace, (i, e) -> new NmeaLineFault(false, 30, null, false));
        List<Long> generations = new ArrayList<>();
        late.getEvents().forEach(e -> generations.add(e.getGeneration()));
        assertEquals(7, generations.size());
    }

    @Test
    public void emlidEtcAndPole() {
        SyntheticEtc etc = new SyntheticEtc(EtcStateCode.COMPENSATING, EtcNotification.NONE,
            172.543, 5.621, 2.344, 1.013, 0.993, 1.021);
        assertEquals("$GNETC,193828.80,30,00,172.543,5.621,2.344,1.013,0.993,1.021*5E",
            EmlidEtcWriter.etc(Instant.parse("2026-11-28T19:38:28.80Z"), etc));
        double[] tip = new SyntheticPole(2.0, 90.0, 90.0).reportedEnuM(0, 0, 0, false);
        assertEquals(2.0, tip[0], 1e-15);
    }
}
