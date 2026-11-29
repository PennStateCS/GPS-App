package app.surrealar.ui.openinar

import io.github.pennstatecs.geokit.ar.model.ModelMove

/** Per-edit-session constraints and bounded undo/redo; independent of Android and persistence. */
internal class PrecisionMoveEditor {
    var lockEast=false
    var lockNorth=false
    var lockUp=false
    var lockYaw=false
    var gesturesEnabled=true
    var geographicNudges=false
    var translationStepM=0.10f
    var rotationStepDeg=1f
    private val undo=ArrayDeque<ModelMove>()
    private val redo=ArrayDeque<ModelMove>()
    private var gestureStart:ModelMove?=null
    val canUndo get()=undo.isNotEmpty()
    val canRedo get()=redo.isNotEmpty()
    fun start(){undo.clear();redo.clear();gestureStart=null;lockEast=false;lockNorth=false;lockUp=false;lockYaw=false;gesturesEnabled=true}
    fun constrained(base:ModelMove,desired:ModelMove):ModelMove? {
        if(!listOf(desired.eastM,desired.northM,desired.upM,desired.yawDeg).all{it.isFinite()})return null
        return ModelMove(if(lockEast)base.eastM else desired.eastM,if(lockNorth)base.northM else desired.northM,
            if(lockUp)base.upM else desired.upM,if(lockYaw)base.yawDeg else desired.yawDeg)
    }
    /** A coupled alignment must not be partially applied when a lock blocks compensation. */
    fun coupled(base:ModelMove,delta:ModelMove):ModelMove? {
        val desired=base+delta
        val allowed=constrained(base,desired)?:return null
        return allowed.takeIf{it==desired}
    }
    private fun push(stack:ArrayDeque<ModelMove>,move:ModelMove){if(stack.size>=64)stack.removeFirst();stack.addLast(move)}
    fun record(before:ModelMove,after:ModelMove){if(before!=after){push(undo,before);redo.clear()}}
    fun beginGesture(before:ModelMove){gestureStart=before}
    fun finishGesture(after:ModelMove){gestureStart?.let{record(it,after)};gestureStart=null}
    fun undo(current:ModelMove):ModelMove?{val previous=undo.removeLastOrNull()?:return null;push(redo,current);return previous}
    fun redo(current:ModelMove):ModelMove?{val next=redo.removeLastOrNull()?:return null;push(undo,current);return next}
}
