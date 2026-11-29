package io.github.pennstatecs.geokit.gnss.simulation

/** Virtual receiver event kind. No physical connection is opened. */
public enum class ReceiverEventKind { CONNECT, DISCONNECT, LINE }

/** A virtual delivery tagged with its originating generation (> 0), including deliberately stale lines.
 * LINE events carry a non-empty printable-ASCII line (no CR, LF, tab or other control characters; the checksum is
 * not checked, so bad checksums are kept verbatim); CONNECT and DISCONNECT carry none.
 */
public class ReceiverScenarioEvent(public val elapsedMs:Long,public val generation:Long,
    public val kind:ReceiverEventKind,public val line:String?) {
    init {
        require(elapsedMs>=0&&generation>0)
        require((kind==ReceiverEventKind.LINE)==(line!=null))
        require(line==null||line.isNotEmpty()&&line.all{it in ' '..'~'})
    }
}

/** Portable, finite, ordered virtual-time trace: an event trace, not an executable scenario. Times are
 * non-decreasing; equal times keep the given order. LINE events may intentionally precede
 * CONNECT or follow DISCONNECT to exercise consumers' stale-generation protection; generations are not required to
 * be monotonic. The event list is copied (later changes to the caller's list have no effect) and unmodifiable.
 * No sleeping, filesystem access, or production source registration.
 */
public class ReceiverScenario(events:List<ReceiverScenarioEvent>) {
    public val events:List<ReceiverScenarioEvent> = java.util.Collections.unmodifiableList(ArrayList(events))
    init { require(this.events.zipWithNext().all{(a,b)->a.elapsedMs<=b.elapsedMs}) }
    public fun replay(consumer:(ReceiverScenarioEvent)->Unit):Unit = events.forEach(consumer)
}

/** Versioned plain-text trace codec.
 *
 * Format `GEOKIT-NMEA-TRACE-1`: the header line, then one line per event in order:
 * `elapsedMs<TAB>generation<TAB>KIND[<TAB>line]`, numbers in canonical decimal (ASCII digits, no sign, no leading
 * zeros). Lines end in LF ([encode] writes LF, including after the last event); [decode] also accepts CRLF and a
 * missing final newline, and rejects empty lines, BOMs, unknown versions or kinds, missing or extra fields,
 * non-canonical numbers, generation 0, decreasing times and non-printable line content. Text is ASCII (any charset
 * that is ASCII-compatible reads it identically). Invalid checksums are intentionally preserved.
 * Encoding is deterministic: equal scenarios give identical text, and decode(encode(s)) re-encodes byte for byte.
 * For untrusted input, [decode] enforces a character and an event limit (defaults [DEFAULT_MAX_CHARS],
 * [DEFAULT_MAX_EVENTS]), checked before any event is built. [encode] has no limit; the caller bounds scenario size.
 */
public object ReceiverScenarioCodec {
    /** Format header (version 1). */
    public const val HEADER: String = "GEOKIT-NMEA-TRACE-1"
    /** Default maximum input length for [decode], in characters (16 MiB of ASCII). */
    public const val DEFAULT_MAX_CHARS: Int = 16 * 1024 * 1024
    /** Default maximum number of events for [decode]. */
    public const val DEFAULT_MAX_EVENTS: Int = 1_000_000

    @JvmStatic
    public fun encode(scenario:ReceiverScenario):String = buildString {
        append(HEADER).append('\n')
        for(e in scenario.events){
            append(e.elapsedMs).append('\t').append(e.generation).append('\t').append(e.kind.name)
            e.line?.let{append('\t').append(it)}
            append('\n')
        }
    }

    /** Parses [text]; throws IllegalArgumentException (or its NumberFormatException subclass) when it is not a valid
     * trace or exceeds [maxChars] characters or [maxEvents] events. */
    @JvmStatic
    @JvmOverloads
    public fun decode(text:String,maxChars:Int=DEFAULT_MAX_CHARS,maxEvents:Int=DEFAULT_MAX_EVENTS):ReceiverScenario {
        require(maxChars>0&&maxEvents>=0)
        require(text.length<=maxChars){"Trace longer than $maxChars characters"}
        val rows=text.split('\n').let{if(it.last().isEmpty())it.dropLast(1) else it}
            .map{it.removeSuffix("\r")}
        require(rows.isNotEmpty()&&rows[0]==HEADER){"Not a $HEADER trace"}
        require(rows.size-1<=maxEvents){"Trace has more than $maxEvents events"}
        val events=ArrayList<ReceiverScenarioEvent>(rows.size-1)
        for(r in 1 until rows.size){
            val fields=rows[r].split('\t')
            require(fields.size in 3..4){"Row $r: expected 3 or 4 tab-separated fields"}
            val kind=ReceiverEventKind.entries.firstOrNull{it.name==fields[2]}
            require(kind!=null){"Row $r: unknown event kind"}
            events.add(ReceiverScenarioEvent(canonical(fields[0],r),canonical(fields[1],r),kind,fields.getOrNull(3)))
        }
        return ReceiverScenario(events)
    }

    private fun canonical(s:String,row:Int):Long {
        require(s.isNotEmpty()&&s.length<=19&&s.all{it in '0'..'9'}&&(s=="0"||s[0]!='0')){
            "Row $row: '$s' is not a canonical non-negative decimal"}
        return s.toLong()
    }
}

/** Repeatable small traces for test harnesses; callers supply actual sentence contents. */
public object ReceiverScenarios {
    /** Old-generation line delivered after reconnect; timestamps are virtual milliseconds. */
    @JvmStatic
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
    @JvmStatic
    public fun clockDiscontinuity(before:String,after:String):ReceiverScenario =
        ReceiverScenario(listOf(ReceiverScenarioEvent(0,1,ReceiverEventKind.CONNECT,null),
            ReceiverScenarioEvent(10,1,ReceiverEventKind.LINE,before),
            ReceiverScenarioEvent(20,1,ReceiverEventKind.LINE,after)))
}
