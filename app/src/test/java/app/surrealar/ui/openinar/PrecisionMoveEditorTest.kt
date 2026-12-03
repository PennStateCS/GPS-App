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
    @Test fun recoveredHistoryPreservesStackOrderAndDetachesSnapshots() {
        val editor = PrecisionMoveEditor()
        val a = ModelMove()
        val b = ModelMove(eastM = 1f)
        val c = ModelMove(northM = 2f)
        editor.record(a, b)
        editor.record(b, c)
        assertEquals(b, editor.undo(c))
        val snapshot = editor.snapshotHistory()
        editor.start()
        editor.restoreHistory(snapshot)
        assertEquals(c, editor.redo(b))
        assertEquals(b, editor.undo(c))
        assertEquals(a, editor.undo(b))
        assertFalse(editor.canUndo)
        assertEquals(listOf(a), snapshot.undo)
        assertEquals(listOf(c), snapshot.redo)
    }

    @Test fun invalidRecoveredHistoryLeavesExistingHistoryIntact() {
        val editor = PrecisionMoveEditor()
        val a = ModelMove()
        val b = ModelMove(upM = 1f)
        editor.record(a, b)
        val original = editor.snapshotHistory()
        assertTrue(runCatching {
            editor.restoreHistory(PrecisionMoveEditor.History(emptyList(), List(65) { a }))
        }.isFailure)
        assertTrue(runCatching {
            editor.restoreHistory(PrecisionMoveEditor.History(emptyList(), listOf(ModelMove(yawDeg = Float.NaN))))
        }.isFailure)
        assertEquals(original, editor.snapshotHistory())
        assertEquals(a, editor.undo(b))
    }

    @Test fun recoveredHistoryRetainsBoundAndClearsInFlightGesture() {
        val editor = PrecisionMoveEditor()
        repeat(80) { i ->
            editor.record(ModelMove(eastM = i.toFloat()), ModelMove(eastM = (i + 1).toFloat()))
        }
        val snapshot = editor.snapshotHistory()
        assertEquals(64, snapshot.undo.size)
        assertEquals(ModelMove(eastM = 16f), snapshot.undo.first())
        editor.beginGesture(ModelMove())
        editor.restoreHistory(snapshot)
        editor.finishGesture(ModelMove(upM = 9f))
        assertEquals(snapshot, editor.snapshotHistory())
    }
    @Test fun gestureFlagTracksOnlyActiveGesture() {
        val editor=PrecisionMoveEditor()
        assertFalse(editor.gestureInProgress)
        editor.beginGesture(ModelMove())
        assertTrue(editor.gestureInProgress)
        editor.finishGesture(ModelMove(eastM=1f))
        assertFalse(editor.gestureInProgress)
        assertTrue(editor.canUndo)
    }
}
