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
}
