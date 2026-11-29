package io.github.pennstatecs.geokit.gnss.nmea.parse

import org.junit.Assert.*
import org.junit.Test

class NmeaStreamStatisticsTest {
    @Test fun countsFramingAndFormattersIndependently() {
        fun sentence(body:String):String = "$"+body+"*"+body.fold(0){a,c -> a xor c.code}.toString(16).padStart(2,'0')
        val stats=NmeaStreamStatistics(setOf("GGA","ETC"))
        val lines=listOf(sentence("GNGGA,1"),sentence("GPGGA,2"),sentence("GNETC,3"),
            sentence("GNRMC,4"),"garbage",sentence("GNGGA,5").dropLast(2)+"00")
        lines.forEach { stats.add(it,it.length+1) }
        assertEquals(6L,stats.sentences)
        assertEquals(lines.sumOf { it.length+1 }.toLong(),stats.bytes)
        assertEquals(3L,stats.count("GGA"))
        assertEquals(1L,stats.count("ETC"))
        assertEquals(2L,stats.count(null))
        assertEquals(4L,stats.checksumValid)
        assertEquals(1L,stats.checksumInvalid)
        assertEquals(1L,stats.malformed)
    }
}
