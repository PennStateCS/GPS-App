package io.github.pennstatecs.geokit.gnss.nmea.parse

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime

/**
 * Edge cases of the ZDA and RMC date/time fields, called directly on field lists. Expected epochs are
 * independent constants (Unix epoch milliseconds computed with Python's datetime, UTC), not java.time.
 */
class TimeSentenceEdgeCaseTest {

    private val zda = ZdaParser()
    private val rmc = RmcParser()

    private fun z(vararg f: String) = zda.parse("GP", listOf("GPZDA") + f)
    private fun r(time: String, date: String, status: String = "A", lat: String = "4807.038", latH: String = "N",
                  lon: String = "01131.000", lonH: String = "E") =
        rmc.parse("GN", listOf("GNRMC", time, status, lat, latH, lon, lonH, "0.5", "12.0", date))!!

    @Test
    fun `ZDA epoch matches independent references`() {
        assertEquals(1757421296000L, z("123456", "09", "09", "2025")!!.epochMillis)
        assertEquals(1709164800000L, z("000000.000", "29", "02", "2024")!!.epochMillis)
        assertEquals(1757421296123L, z("123456.1234", "09", "09", "2025")!!.epochMillis)   // fraction truncated to ns
    }

    @Test
    fun `ZDA two-digit years pivot at 80`() {
        val a = z("000000", "01", "01", "79")!!
        assertEquals(2079, a.year)
        assertEquals(3439756800000L, a.epochMillis)
        val b = z("235959", "30", "06", "80")!!
        assertEquals(1980, b.year)
        assertEquals(331257599000L, b.epochMillis)
        assertEquals(1999, z("000000", "01", "01", "99")!!.year)
        assertEquals(2000, z("000000", "01", "01", "00")!!.year)
    }

    @Test
    fun `ZDA negative year and out-of-range day or month give no date`() {
        val neg = z("120000", "01", "01", "-5")!!
        assertNull(neg.year)
        assertNull(neg.epochMillis)
        assertNull(z("120000", "32", "01", "2025")!!.day)
        assertNull(z("120000", "00", "01", "2025")!!.day)
        assertNull(z("120000", "01", "13", "2025")!!.month)
        assertNull(z("120000", "01", "00", "2025")!!.month)
        assertNull(z("120000", "x", "01", "2025")!!.day)
        assertNull(z("120000", " ", "01", "2025")!!.day)
    }

    @Test
    fun `ZDA impossible calendar day gives no epoch but keeps the fields`() {
        val feb30 = z("120000", "30", "02", "2025")!!
        assertEquals(30, feb30.day)
        assertNull(feb30.epochMillis)
    }

    @Test
    fun `ZDA malformed times give no epoch`() {
        for (t in listOf("12345", "1a3456", "12b456", "1234.5", "1234cc", "1234ab.5", "123456.x", "243000", "126000", "120061", "120060")) {
            assertNull("time $t", z(t, "09", "09", "2025")!!.epochMillis)
        }
        assertNull(z("", "09", "09", "2025")!!.timeRaw)
        assertNull(z(" ", "09", "09", "2025")!!.epochMillis)
    }

    @Test
    fun `ZDA with only the tag or nothing`() {
        val bare = zda.parse("GP", listOf("GPZDA"))!!
        assertNull(bare.timeRaw)
        assertNull(bare.epochMillis)
        assertNull(zda.parse("GP", emptyList()))
    }

    @Test
    fun `RMC date pivots at 68 and builds the epoch`() {
        val a = r("120000", "311268")
        assertEquals(LocalDate.of(2068, 12, 31), a.date)
        assertEquals(3124180800000L, a.epochMillis)
        val b = r("000000", "010169")
        assertEquals(LocalDate.of(1969, 1, 1), b.date)
        assertEquals(-31536000000L, b.epochMillis)
        assertEquals(946684799000L, r("235959", "311299").epochMillis)
    }

    @Test
    fun `RMC fractional seconds and malformed time or date`() {
        assertEquals(LocalTime.of(12, 0, 0, 500_000_000), r("120000.5", "150326").time)
        assertEquals(LocalTime.of(12, 0, 0), r("120000.", "150326").time)
        assertEquals(LocalTime.of(12, 0, 0), r("120000.xx", "150326").time)   // unreadable fraction -> 0
        for (t in listOf("12000", "1200aa", "250000", "126000")) {
            val s = r(t, "150326")
            assertNull("time $t", s.time)
            assertNull(s.epochMillis)
        }
        for (d in listOf("15032", "1503260", "3002xx", "300226", "150026")) {
            val s = r("120000", d)
            assertNull("date $d", s.date)
            assertNull(s.epochMillis)
        }
    }

    @Test
    fun `RMC position only when status is active, hemispheres are case-insensitive`() {
        val v = r("120000", "150326", status = "V")
        assertNull(v.lat)
        assertNull(v.lon)
        val lower = r("120000", "150326", status = "a", latH = "s", lonH = "w")
        assertEquals(-(48.0 + 7.038 / 60.0), lower.lat!!, 1e-9)
        assertEquals(-(11.0 + 31.0 / 60.0), lower.lon!!, 1e-9)
        val blank = r("120000", "150326", lat = "", lon = "")
        assertNull(blank.lat)
        assertNull(blank.lon)
        val noStatus = r("120000", "150326", status = "")
        assertNull(noStatus.lat)
    }

    @Test
    fun `RMC with only the tag and an empty list`() {
        val bare = rmc.parse("GN", listOf("GNRMC"))!!
        assertNull(bare.timeRaw)
        assertNull(bare.dateRaw)
        assertNull(bare.speedKnots)
        assertNull(rmc.parse("GN", emptyList()))
    }
}
