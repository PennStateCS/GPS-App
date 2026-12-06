package app.surrealar.gnss.bluetooth

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Pure-JVM unit tests for [ByteLineFramer], the app-side bounded CR/LF line framer used by
 * [BluetoothRfcommNmeaSource] (BoundedNmeaLines is internal to geokit-gnss). Mirrors that reader's
 * semantics: LF, CRLF and lone CR terminate; oversized records are discarded and surfaced as "".
 */
class ByteLineFramerTest {

    private fun ByteLineFramer.offerString(s: String) =
        offer(s.toByteArray(Charsets.US_ASCII), s.toByteArray(Charsets.US_ASCII).size)

    private fun ByteLineFramer.drain(): List<String> {
        val out = ArrayList<String>()
        while (true) { out.add(poll() ?: break) }
        return out
    }

    @Test fun lf_terminated_lines() {
        val f = ByteLineFramer()
        f.offerString("\$GPGGA,1*11\n\$GPRMC,2*22\n")
        assertEquals(listOf("\$GPGGA,1*11", "\$GPRMC,2*22"), f.drain())
    }

    @Test fun crlf_terminated_lines_no_empty_between() {
        val f = ByteLineFramer()
        f.offerString("\$A,1*01\r\n\$B,2*02\r\n")
        assertEquals(listOf("\$A,1*01", "\$B,2*02"), f.drain())
    }

    @Test fun lone_cr_terminates() {
        val f = ByteLineFramer()
        f.offerString("\$A*01\r\$B*02\r")
        assertEquals(listOf("\$A*01", "\$B*02"), f.drain())
    }

    @Test fun partial_line_across_chunks() {
        val f = ByteLineFramer()
        f.offerString("\$GPGGA,")
        assertEquals(emptyList<String>(), f.drain())
        f.offerString("123*4C\n")
        assertEquals(listOf("\$GPGGA,123*4C"), f.drain())
    }

    @Test fun crlf_split_across_chunks_is_one_line() {
        val f = ByteLineFramer()
        f.offerString("\$A*01\r")          // CR at end of first chunk
        assertEquals(listOf("\$A*01"), f.drain())
        f.offerString("\n\$B*02\n")        // leading LF must be swallowed, not an empty line
        assertEquals(listOf("\$B*02"), f.drain())
    }

    @Test fun oversized_record_is_discarded_and_counted_then_recovers() {
        val f = ByteLineFramer(limit = 8)
        f.offerString("0123456789ABCDEF\n")   // 16 chars > limit 8 → discarded as ""
        assertEquals(listOf(""), f.drain())
        assertEquals(1L, f.discardedRecords)
        f.offerString("\$OK*01\n")             // framing recovers on the next record
        assertEquals(listOf("\$OK*01"), f.drain())
        assertEquals(1L, f.discardedRecords)
    }

    @Test fun empty_lines_between_terminators_are_preserved_as_empty() {
        val f = ByteLineFramer()
        f.offerString("\$A*01\n\n\$B*02\n")
        assertEquals(listOf("\$A*01", "", "\$B*02"), f.drain())
    }
}
