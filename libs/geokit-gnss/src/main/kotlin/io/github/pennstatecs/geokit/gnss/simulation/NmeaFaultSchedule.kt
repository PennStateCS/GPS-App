package io.github.pennstatecs.geokit.gnss.simulation

/** A line scheduled at a virtual monotonic time relative to scenario start. */
public class ScheduledNmeaLine(public val elapsedMs:Long,public val line:String) {
    init { require(elapsedMs>=0&&line.isNotEmpty()&&line.none{it=='\r'||it=='\n'}) }
}

/** Deterministic per-line transport fault; duplication adds a second delivery at
 * duplicateAfterMs after the delayed original. Null duplicate delay means no duplicate.
 * Drop takes precedence. Checksum corruption changes only the final checksum digit (always to a different
 * hexadecimal digit, so a valid checksum always becomes invalid); the body is never changed. It requires a line
 * ending in `*hh` (ASCII hex) and fails otherwise.
 */
public class NmeaLineFault(public val drop:Boolean,public val delayMs:Long,
    public val duplicateAfterMs:Long?,public val corruptChecksum:Boolean) {
    init { require(delayMs>=0&&(duplicateAfterMs==null||duplicateAfterMs>=0)) }
}

/** Offline fault scheduler for finite scenario inputs. No sleeping or socket I/O; same input and callback, same
 * output. Faults act on individual sentences (lines), never on connection events.
 *
 * Output is sorted by delivery time; the sort is stable, so equal delivery times keep input order, with a duplicate
 * immediately after its original when duplicateAfterMs is 0. Input need not be time-ordered (out-of-order input is
 * sorted). Reordering follows naturally from different delays. Output contains at most twice the input line count;
 * the caller bounds scenario size. A delivery time that would overflow a Long is rejected
 * (IllegalArgumentException). The callback is invoked once per input element, in input order.
 */
public object NmeaFaultSchedule {
    @JvmStatic
    public fun apply(lines:List<ScheduledNmeaLine>,faultAt:(Int,ScheduledNmeaLine)->NmeaLineFault):List<ScheduledNmeaLine> {
        val input=lines.toList()
        val result=ArrayList<ScheduledNmeaLine>()
        input.forEachIndexed{i,line->
            val f=faultAt(i,line)
            if(!f.drop){
                val at=add(line.elapsedMs,f.delayMs)
                val payload=if(f.corruptChecksum)corrupt(line.line) else line.line
                result.add(ScheduledNmeaLine(at,payload))
                f.duplicateAfterMs?.let{result.add(ScheduledNmeaLine(add(at,it),payload))}
            }
        }
        return java.util.Collections.unmodifiableList(result.sortedBy{it.elapsedMs})
    }

    /** The same faults applied to the LINE events of a [ReceiverScenario]. [faultAt] receives the event's index in
     * [ReceiverScenario.events] and is invoked for LINE events only. Delayed and duplicated copies keep their original
     * connection generation, so a line delayed past a reconnect becomes a stale line of the old generation. CONNECT
     * and DISCONNECT events are never dropped, delayed or duplicated. Ordering as for [apply] (stable by time, input
     * order on ties).
     */
    @JvmStatic
    public fun applyToScenario(scenario:ReceiverScenario,faultAt:(Int,ReceiverScenarioEvent)->NmeaLineFault):ReceiverScenario {
        val result=ArrayList<ReceiverScenarioEvent>()
        scenario.events.forEachIndexed{i,e->
            val line=e.line
            if(e.kind!=ReceiverEventKind.LINE||line==null){result.add(e);return@forEachIndexed}
            val f=faultAt(i,e)
            if(!f.drop){
                val at=add(e.elapsedMs,f.delayMs)
                val payload=if(f.corruptChecksum)corrupt(line) else line
                result.add(ReceiverScenarioEvent(at,e.generation,ReceiverEventKind.LINE,payload))
                f.duplicateAfterMs?.let{
                    result.add(ReceiverScenarioEvent(add(at,it),e.generation,ReceiverEventKind.LINE,payload))}
            }
        }
        return ReceiverScenario(result.sortedBy{it.elapsedMs})
    }

    private fun add(a:Long,b:Long):Long {
        val s=a+b
        require(s>=a){"Delivery time overflows"}
        return s
    }
    private fun hex(c:Char)=c in '0'..'9'||c in 'A'..'F'||c in 'a'..'f'
    private fun corrupt(line:String):String {
        require(line.length>=4&&line[line.length-3]=='*'&&hex(line[line.length-2])&&hex(line.last())){
            "Checksum corruption needs a line ending in *hh"}
        return line.dropLast(1)+(if(line.last()=='0')'1' else '0')
    }
}
