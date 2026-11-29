package consumer;

import io.github.pennstatecs.geokit.accuracy.CartesianCovariance;
import io.github.pennstatecs.geokit.ar.calibration.CalibrationPoint;
import io.github.pennstatecs.geokit.ar.calibration.ControlPoint;
import io.github.pennstatecs.geokit.ar.calibration.RigidCalibrationDiagnostics;
import io.github.pennstatecs.geokit.ar.calibration.RigidCalibrationUncertainty;
import io.github.pennstatecs.geokit.ar.calibration.RotationObservability;
import org.junit.Test;

import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/** Full 3-D rigid calibration uncertainty from Java, through the published artifacts (static entry points, getters). */
public class RigidCalibrationJavaTest {
    private static ControlPoint cp(String id, double e, double n, double u, double de, double dn, double du) {
        return new ControlPoint(id, new CalibrationPoint(e, n, u), new CalibrationPoint(e + de, n + dn, u + du), 1.0);
    }

    @Test
    public void rigidUncertaintyFromJava() {
        List<ControlPoint> pts = Arrays.asList(
            cp("a", 0, 0, 0, 1.0, 2.0, 0.5), cp("b", 20, 0, 0, 1.01, 2.0, 0.5),
            cp("c", 0, 20, 0, 1.0, 1.99, 0.5), cp("d", 0, 0, 15, 1.0, 2.0, 0.51));
        RigidCalibrationUncertainty u = RigidCalibrationDiagnostics.uncertainty(pts, false);
        assertEquals(36, u.centredParameterCovariance().length);
        assertEquals(36, u.parameterCovariance().length);
        assertEquals(6, u.getDegreesOfFreedom());
        CartesianCovariance p = u.propagated(u.getCentroid());
        assertTrue(p.getXx() > 0.0);
        CartesianCovariance withSource = u.propagatedWithIndependentPoint(u.getCentroid(), new CartesianCovariance(1e-4, 1e-4, 1e-4, 0, 0, 0));
        assertTrue(withSource.getXx() > p.getXx());
        RotationObservability o = u.getObservability();
        assertTrue(!o.getRankDeficient());
        assertNotNull(o.getRelativeConditioning());
        assertEquals(3, o.informationEigenvaluesM2().length);
        assertEquals(3, u.rotationSigmaRad().length);
    }
}
