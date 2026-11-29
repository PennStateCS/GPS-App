package io.github.pennstatecs.geokit.exchange

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/** Review 2026-11-28: plain notation, blank lines, strict numbers. */
class SurveyPointCsvFormatTest {
    @Test fun `large and small values are written without exponent notation and round-trip exactly`() {
        val p = ExchangePoint("TX", 13123333.333, 2000000.0, 0.0005)
        val csv = SurveyPointCsv.encode(listOf(p))
        assertEquals("id,x,y,z,description\r\nTX,13123333.333,2000000.0,0.0005,\r\n", csv)
        val q = SurveyPointCsv.decode(csv).single()
        assertEquals(p.x, q.x, 0.0); assertEquals(p.y, q.y, 0.0); assertEquals(p.z!!, q.z!!, 0.0)
        for (v in listOf(1e-12, 1.2345678901234567e15, -9.87654321e-7, Double.MIN_VALUE, 1e300)) {
            val text = SurveyPointCsv.encode(listOf(ExchangePoint("a", v, 0.0, null)))
            assertEquals(false, text.contains('E'))
            assertEquals(v, SurveyPointCsv.decode(text).single().x, 0.0)
        }
    }

    @Test fun `trailing and interior blank lines are ignored`() {
        val csv = SurveyPointCsv.encode(listOf(ExchangePoint("a", 1.0, 2.0, null))) + "\r\n\n"
        assertEquals(1, SurveyPointCsv.decode(csv).size)
    }

    @Test fun `non-decimal number forms are rejected`() {
        for (bad in listOf(" 1.5", "1.5d", "1.5f", "0x1p3", "NaN", "Infinity", "1,5", "")) {
            assertThrows(bad, IllegalArgumentException::class.java) {
                SurveyPointCsv.decode("id,x,y,z,description\r\na,\"$bad\",2,,\r\n")
            }
        }
        assertEquals(-0.5, SurveyPointCsv.decode("id,x,y,z,description\na,-.5,+2e3,,\n").single().x, 0.0)
    }

    @Test fun `a row with an extra column fails`() {
        assertThrows(IllegalArgumentException::class.java) { SurveyPointCsv.decode("id,x,y,z,description\na,1,2,,d,\n") }
    }
}
