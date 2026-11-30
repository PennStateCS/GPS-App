package app.surrealar.ui.openinar

import io.github.pennstatecs.geokit.ar.calibration.PrecisionAlignment

import io.github.pennstatecs.geokit.ar.model.ModelMove
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.*

class PrecisionAlignmentTest {
    @Test fun eastPivotStaysFixedAfterPositiveYaw(){
        val move=PrecisionAlignment.pivotTurn(90.0,10.0,0.0)
        assertEquals(10f,move.eastM,1e-6f)
        assertEquals(-10f,move.northM,1e-6f)
        assertEquals(90f,move.yawDeg,0f)
    }
    @Test fun pivotInvarianceAcrossAngles(){
        for(e in listOf(-100.0,0.0,12.3))for(n in listOf(-7.0,0.0,33.0))
            for(deg in listOf(-180.0,-33.0,.1,90.0,180.0)){
                val m=PrecisionAlignment.pivotTurn(deg,e,n)
                val a=Math.toRadians(deg)
                assertEquals(e,cos(a)*e-sin(a)*n+m.eastM,1e-5)
                assertEquals(n,sin(a)*e+cos(a)*n+m.northM,1e-5)
            }
    }
    @Test fun directedHeadingPreservesScaleAndReportsLengthDifference(){
        val r=PrecisionAlignment.alignHeading(10.0,0.0,0.0,12.0,10.0,0.0,.5)
        assertEquals(90f,r.move.yawDeg,1e-6f)
        assertEquals(2.0,r.endpointResidualM,1e-12)
        assertEquals(10f,r.move.eastM,1e-6f)
        assertEquals(-10f,r.move.northM,1e-6f)
    }
    @Test fun shortOrNonfiniteBaselineRejected(){
        assertTrue(runCatching{PrecisionAlignment.alignHeading(0.0,0.0,1.0,0.0,0.0,0.0,.1)}.isFailure)
        assertTrue(runCatching{PrecisionAlignment.pivotTurn(Double.NaN,1.0,1.0)}.isFailure)
    }
    @Test fun repeatedTurnsUseRotatedPivotVector(){
        val editor=PrecisionMoveEditor()
        editor.pivot=PrecisionMoveEditor.Pivot(10.0,0.0,0f)
        val first=editor.turned(ModelMove(),90f)!!
        val second=editor.turned(first,90f)!!
        assertEquals(20f,second.eastM,1e-5f)
        assertEquals(0f,second.northM,1e-5f)
        assertEquals(180f,second.yawDeg,0f)
        editor.lockEast=true
        assertNull(editor.turned(second,90f))
        editor.start()
        assertNull(editor.pivot)
    }
    @Test fun lockedAxisRejectsCoupledEditAndUndoRestoresWholeMove(){
        val editor=PrecisionMoveEditor();val base=ModelMove()
        val delta=PrecisionAlignment.pivotTurn(90.0,10.0,0.0)
        editor.lockEast=true
        assertNull(editor.coupled(base,delta))
        editor.lockEast=false
        val applied=editor.coupled(base,delta)!!
        editor.record(base,applied)
        assertEquals(base,editor.undo(applied))
        assertEquals(applied,editor.redo(base))
    }
}
