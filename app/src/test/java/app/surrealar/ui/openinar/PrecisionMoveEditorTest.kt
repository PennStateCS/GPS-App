package app.surrealar.ui.openinar

import io.github.pennstatecs.geokit.ar.model.ModelMove
import org.junit.Assert.*
import org.junit.Test

class PrecisionMoveEditorTest {
    @Test fun locksAndFiniteValues(){
        val e=PrecisionMoveEditor();e.lockEast=true;e.lockYaw=true
        assertEquals(ModelMove(1f,5f,6f,4f),e.constrained(ModelMove(1f,2f,3f,4f),ModelMove(9f,5f,6f,8f)))
        assertNull(e.constrained(ModelMove(),ModelMove(upM=Float.NaN)))
    }
    @Test fun historyAndGesture(){
        val e=PrecisionMoveEditor();val a=ModelMove();val b=ModelMove(eastM=.01f);val c=ModelMove(eastM=.02f)
        e.record(a,b);e.beginGesture(b);e.finishGesture(c)
        assertEquals(b,e.undo(c));assertEquals(a,e.undo(b));assertEquals(b,e.redo(a))
        e.record(b,c);assertFalse(e.canRedo)
        e.start();assertFalse(e.canUndo)
    }

    /**
     * A locked heading must REFUSE a turn, not silently drop it. Dropping it returned a move equal
     * to the base (so the caller's null-check never fired, nothing was recorded, and the turn
     * button looked dead) or applied the raise while discarding the rotation.
     */
    @Test fun lockedYawRefusesTurnInsteadOfDroppingIt() {
        val e=PrecisionMoveEditor()
        e.lockYaw=true
        assertNull(e.turned(ModelMove(),5f))
        assertNull(e.turned(ModelMove(),5f,up=0.2f))
        // A pure raise with no rotation requested is still allowed.
        assertEquals(ModelMove(upM=0.2f),e.turned(ModelMove(),0f,up=0.2f))
        e.lockYaw=false
        assertEquals(ModelMove(yawDeg=5f),e.turned(ModelMove(),5f))
    }
}
