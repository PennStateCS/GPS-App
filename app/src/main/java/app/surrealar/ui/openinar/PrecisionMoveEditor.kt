package app.surrealar.ui.openinar

import io.github.pennstatecs.geokit.ar.calibration.PrecisionAlignment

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
    data class Pivot(val eastM:Double,val northM:Double,val sessionYawDeg:Float) {
        init { require(eastM.isFinite()&&northM.isFinite()&&sessionYawDeg.isFinite()) }
        fun relativeAt(yaw:Float):Pair<Double,Double> {
            val a=Math.toRadians((yaw.toDouble()-sessionYawDeg)%360.0)
            val c=kotlin.math.cos(a);val s=kotlin.math.sin(a)
            return (c*eastM-s*northM) to (s*eastM+c*northM)
        }
    }
    var pivot:Pivot?=null
    fun turnDelta(base:ModelMove,yaw:Float):ModelMove {
        val p=pivot?:return ModelMove(yawDeg=yaw)
        val (e,n)=p.relativeAt(base.yawDeg)
        return PrecisionAlignment.pivotTurn(yaw.toDouble(),e,n)
    }
    fun turned(base:ModelMove,yaw:Float,up:Float=0f):ModelMove? {
        if(!yaw.isFinite()||!up.isFinite())return null
        return try {
            if(pivot==null){
                // Refuse rather than drop: constrained() would zero the locked yaw and return a
                // move that still carries the raise, so a locked-heading turn looked like it
                // succeeded (no null, nothing recorded) and the button appeared dead.
                if(lockYaw && yaw!=0f) return null
                constrained(base,base+ModelMove(upM=up,yawDeg=yaw))
            }
            else coupled(base,turnDelta(base,yaw)+ModelMove(upM=if(lockUp)0f else up))
        }catch(_:IllegalArgumentException){null}
    }
    private val undo=ArrayDeque<ModelMove>()
    private val redo=ArrayDeque<ModelMove>()
    private var gestureStart:ModelMove?=null
    val gestureInProgress get()=gestureStart!=null
    val canUndo get()=undo.isNotEmpty()
    val canRedo get()=redo.isNotEmpty()
    fun start(){undo.clear();redo.clear();gestureStart=null;pivot=null;lockEast=false;lockNorth=false;lockUp=false;lockYaw=false;gesturesEnabled=true}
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
    /** A detached, bounded snapshot of completed edits. An in-flight gesture is not a committed edit. */
    data class History(val undo: List<ModelMove>, val redo: List<ModelMove>)

    fun snapshotHistory(): History = History(undo.toList(), redo.toList())

    /** Validate both stacks before changing either; recovery must never install partial history. */
    fun restoreHistory(history: History) {
        val previous = history.undo.toList()
        val next = history.redo.toList()
        require(previous.size <= HISTORY_LIMIT && next.size <= HISTORY_LIMIT)
        require((previous + next).all { move ->
            move.eastM.isFinite() && move.northM.isFinite() &&
                move.upM.isFinite() && move.yawDeg.isFinite()
        })
        undo.clear()
        undo.addAll(previous)
        redo.clear()
        redo.addAll(next)
        gestureStart = null
    }

    private companion object { const val HISTORY_LIMIT = 64 }

    private fun push(stack:ArrayDeque<ModelMove>,move:ModelMove){if(stack.size>=HISTORY_LIMIT)stack.removeFirst();stack.addLast(move)}
    fun record(before:ModelMove,after:ModelMove){if(before!=after){push(undo,before);redo.clear()}}
    fun beginGesture(before:ModelMove){gestureStart=before}
    fun finishGesture(after:ModelMove){gestureStart?.let{record(it,after)};gestureStart=null}
    fun undo(current:ModelMove):ModelMove?{val previous=undo.removeLastOrNull()?:return null;push(redo,current);return previous}
    fun redo(current:ModelMove):ModelMove?{val next=redo.removeLastOrNull()?:return null;push(undo,current);return next}
}
