package io.github.pennstatecs.geokit.gnss.simulation

/** Virtual receiver event kind. No physical connection is opened. */
public enum class ReceiverEventKind { CONNECT, DISCONNECT, LINE }

/** A virtual delivery tagged with its originating generation, including deliberately stale lines. */
public class ReceiverScenarioEvent(public val elapsedMs:Long,public val generation:Long,
    public val kind:ReceiverEventKind,public val line:String?) {
    init {
        require(elapsedMs>=0&&generation>0)
        require((kind==ReceiverEventKind.LINE)==(line!=null))
        require(line==null||line.isNotEmpty()&&line.all{it in ' '..'~'})
    }
}

/** Portable, finite, ordered virtual-time trace. LINE events may intentionally precede
 * CONNECT or follow DISCONNECT to exercise consumers' stale-generation protection.
 * No sleeping, filesystem access, or production source registration.
 */
public class ReceiverScenario(events:List<ReceiverScenarioEvent>) {
    public val events:List<ReceiverScenarioEvent> = java.util.Collections.unmodifiableList(ArrayList(events))
    init { require(this.events.zipWithNext().all{(a,b)->a.elapsedMs<=b.elapsedMs}) }
    public fun replay(consumer:(ReceiverScenarioEvent)->Unit):Unit = events.forEach(consumer)
}

/** Versioned plain-text trace codec (ASCII, tab-separated metadata, printable NMEA).
 * Invalid checksums are intentionally preserved. Caller controls maximum input size.
 */
public object ReceiverScenarioCodec {
    public fun encode(scenario:ReceiverScenario):String = buildString {
        append("GEOKIT-NMEA-TRACE-1\n")
        for(e in scenario.events){
            append(e.elapsedMs).append('\t').append(e.generation).append('\t').append(e.kind.name)
            e.line?.let{append('\t').append(it)}
            append('\n')
        }
    }
    public fun decode(text:String):ReceiverScenario {
        val lines=text.lineSequence().iterator()
        require(lines.hasNext()&&lines.next()=="GEOKIT-NMEA-TRACE-1")
        val events=ArrayList<ReceiverScenarioEvent>()
        while(lines.hasNext()){
            val row=lines.next()
            if(row.isEmpty()&&!lines.hasNext())break
            val fields=row.split('\t')
            require(fields.size in 3..4)
            events.add(ReceiverScenarioEvent(fields[0].toLong(),fields[1].toLong(),
                ReceiverEventKind.valueOf(fields[2]),fields.getOrNull(3)))
        }
        return ReceiverScenario(events)
    }
}

/** Repeatable small traces for test harnesses; callers supply actual sentence contents. */
public object ReceiverScenarios {
    /** Old-generation line delivered after reconnect; timestamps are virtual milliseconds. */
    public fun reconnectWithLateLine(before:String,late:String,after:String):ReceiverScenario =
        ReceiverScenario(listOf(
            ReceiverScenarioEvent(0,1,ReceiverEventKind.CONNECT,null),
            ReceiverScenarioEvent(10,1,ReceiverEventKind.LINE,before),
            ReceiverScenarioEvent(20,1,ReceiverEventKind.DISCONNECT,null),
            ReceiverScenarioEvent(30,2,ReceiverEventKind.CONNECT,null),
            ReceiverScenarioEvent(35,1,ReceiverEventKind.LINE,late),
            ReceiverScenarioEvent(40,2,ReceiverEventKind.LINE,after),
            ReceiverScenarioEvent(50,2,ReceiverEventKind.DISCONNECT,null)))

    /** Preserve receive timing while replacing wire UTC timestamps (e.g. receiver clock reset). */
    public fun clockDiscontinuity(before:String,after:String):ReceiverScenario =
        ReceiverScenario(listOf(ReceiverScenarioEvent(0,1,ReceiverEventKind.CONNECT,null),
            ReceiverScenarioEvent(10,1,ReceiverEventKind.LINE,before),
            ReceiverScenarioEvent(20,1,ReceiverEventKind.LINE,after)))
}
