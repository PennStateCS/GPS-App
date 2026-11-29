package io.github.pennstatecs.geokit.gnss.link

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.Reader
import java.io.StringReader
import java.net.SocketTimeoutException

/** BoundedNmeaLines: terminators, oversized records, timeouts mid-record, bounded memory. */
class BoundedNmeaLinesTest {
    private fun all(text: String, limit: Int = 16): List<String> {
        val r = BoundedNmeaLines(StringReader(text), limit)
        return generateSequence { r.readLine() }.toList()
    }

    @Test fun `terminators - LF, CRLF, CR, mixed, partial final line, empty input and empty lines`() {
        assertEquals(emptyList<String>(), all(""))
        assertEquals(listOf("A", "B", "C", "D"), all("A\nB\r\nC\rD"))
        assertEquals(listOf("", "A", ""), all("\nA\n\n"))
        assertEquals(listOf("A", "", "B"), all("A\r\rB\n"))       // CR CR = an empty line between
        assertEquals(listOf("A", "B"), all("A\r\nB\r\n"))         // CRLF is one terminator
    }

    @Test fun `exactly the limit is kept, one more is discarded and counted, valid records follow`() {
        val r = BoundedNmeaLines(StringReader("12345678\n123456789\nOK\n" + "x".repeat(100_000) + "\nOK2\n"), 8)
        assertEquals("12345678", r.readLine())
        assertEquals("", r.readLine()); assertEquals(1L, r.discardedRecords)
        assertEquals("OK", r.readLine())
        assertEquals("", r.readLine()); assertEquals(2L, r.discardedRecords)
        assertEquals("OK2", r.readLine())
        assertNull(r.readLine())
        // A genuinely empty line is not a discarded record.
        val e = BoundedNmeaLines(StringReader("\n"), 8); assertEquals("", e.readLine()); assertEquals(0L, e.discardedRecords)
    }

    /** A reader that throws SocketTimeoutException at the given character positions (once each). */
    private class TimeoutReader(private val text: String, private val timeoutsAt: Set<Int>) : Reader() {
        private var i = 0; private val fired = HashSet<Int>()
        override fun read(cbuf: CharArray, off: Int, len: Int): Int {
            if (i in timeoutsAt && fired.add(i)) throw SocketTimeoutException()
            if (i >= text.length) return -1
            cbuf[off] = text[i++]; return 1
        }
        override fun close() {}
    }

    private fun drain(r: BoundedNmeaLines): List<String> {
        val out = ArrayList<String>()
        while (true) {
            val line = try { r.readLine() } catch (_: SocketTimeoutException) { continue } ?: return out
            out += line
        }
    }

    @Test fun `timeouts during a partial record, an oversized record and between CR and LF lose nothing`() {
        assertEquals(listOf("ABCD", "EF"), drain(BoundedNmeaLines(TimeoutReader("AB" + "CD\nEF\n", setOf(2)), 8)))
        val r = BoundedNmeaLines(TimeoutReader("x".repeat(20) + "\nOK\n", setOf(5, 12)), 8)
        assertEquals(listOf("", "OK"), drain(r)); assertEquals(1L, r.discardedRecords)
        // CR, timeout, LF: still one terminator (no phantom empty line).
        assertEquals(listOf("A", "B"), drain(BoundedNmeaLines(TimeoutReader("A\r\nB\n", setOf(2)), 8)))
    }

    @Test fun `continuous input without a terminator stays bounded`() {
        val endless = object : Reader() {
            var n = 0L
            override fun read(cbuf: CharArray, off: Int, len: Int): Int { if (n++ > 2_000_000) return -1; cbuf[off] = 'z'; return 1 }
            override fun close() {}
        }
        val r = BoundedNmeaLines(endless, 64)
        val rt = Runtime.getRuntime(); System.gc(); val before = rt.totalMemory() - rt.freeMemory()
        assertEquals("", r.readLine())                 // EOF after 2 M chars of one oversized record
        val after = rt.totalMemory() - rt.freeMemory()
        assertEquals(1L, r.discardedRecords)
        assertTrue("memory grew by ${(after - before) / 1024} KiB", after - before < 16L * 1024 * 1024)
    }

    @Test fun `non-ASCII characters pass through as characters`() {
        assertEquals(listOf("\$GPéX"), all("\$GPéX\n"))
    }

    @Test fun `default limit accommodates long proprietary sentences`() {
        assertEquals(4096, BoundedNmeaLines.MAX_RECORD_CHARS)
        val long = "\$PXXX," + "1,".repeat(1500)
        assertEquals(long, BoundedNmeaLines(StringReader("$long\n")).readLine())
    }

    /** Development throughput baseline (GEOKIT_BENCH=1 only; no timing assertion): character-at-a-time over a
     * BufferedReader, as TcpNmeaSource uses it. */
    @Test fun `throughput baseline`() {
        org.junit.Assume.assumeTrue(System.getenv("GEOKIT_BENCH") == "1")
        val line = "\$GNGGA,170000.00,4100.0000000,N,07600.0000000,W,4,20,0.7,183.000,M,-33.000,M,1.0,*5C"
        val text = (line + "\r\n").repeat(40_000)
        fun run() { val r = BoundedNmeaLines(java.io.BufferedReader(StringReader(text), 1024)); var c = 0; while (r.readLine() != null) c++ }
        run()
        val t = (1..5).map { val t0 = System.nanoTime(); run(); (System.nanoTime() - t0) / 1e9 }.sorted()[2]
        println("BENCH BoundedNmeaLines lines %10.0f ops/s (median of 5, 40000 lines of %d chars)".format(40_000 / t, line.length))
    }
}

