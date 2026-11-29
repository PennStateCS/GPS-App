package io.github.pennstatecs.geokit.gnss.simulation

/** A line scheduled at a virtual monotonic time relative to scenario start. */
public class ScheduledNmeaLine(public val elapsedMs:Long,public val line:String) {
    init { require(elapsedMs>=0&&line.isNotEmpty()&&line.none{it=='\r'||it=='\n'}) }
}

/** Deterministic per-line transport fault; duplication adds a second delivery at
 * duplicateAfterMs after the delayed original. Null duplicate delay means no duplicate.
 * Drop takes precedence. Checksum corruption changes only the final checksum digit.
 */
public class NmeaLineFault(public val drop:Boolean,public val delayMs:Long,
    public val duplicateAfterMs:Long?,public val corruptChecksum:Boolean) {
    init { require(delayMs>=0&&(duplicateAfterMs==null||duplicateAfterMs>=0)) }
}

/** Offline fault scheduler for finite scenario inputs. Stable order for equal delivery
 * times. Reordering follows naturally from different delays. No sleeping or socket I/O.
 * Caller bounds scenario size; output contains at most twice the input line count.
 */
public object NmeaFaultSchedule {
    public fun apply(lines:List<ScheduledNmeaLine>,faultAt:(Int,ScheduledNmeaLine)->NmeaLineFault):List<ScheduledNmeaLine> {
        val result=ArrayList<ScheduledNmeaLine>()
        lines.forEachIndexed{i,line->
            val f=faultAt(i,line)
            if(!f.drop){
                val at=Math.addExact(line.elapsedMs,f.delayMs)
                val payload=if(f.corruptChecksum)corrupt(line.line) else line.line
                result.add(ScheduledNmeaLine(at,payload))
                f.duplicateAfterMs?.let{result.add(ScheduledNmeaLine(Math.addExact(at,it),payload))}
            }
        }
        return java.util.Collections.unmodifiableList(result.sortedBy{it.elapsedMs})
    }
    private fun corrupt(line:String):String {
        require(line.length>=4&&line[line.length-3]=='*'&&line.takeLast(2).all{it.digitToIntOrNull(16)!=null})
        return line.dropLast(1)+(if(line.last()=='0')'1' else '0')
    }
}
