package io.github.pennstatecs.geokit.gnss.rtcm
import org.junit.Assert.*
import org.junit.Test
import io.github.pennstatecs.geokit.gnss.ntrip.NtripSourceTableParser

class ProtocolExpansionTest {
    @Test fun standardCrcVector() {
        assertEquals(0xCDE703,Crc24Q.compute("123456789".encodeToByteArray()))
    }
    @Test fun rtcmRoundTripAndCorruption() {
        val p=byteArrayOf(0x3E,0xD0.toByte(),1,2)
        val f=Rtcm3.encode(p)
        assertEquals(1005,Rtcm3.decode(f)!!.messageType)
        assertArrayEquals(p,Rtcm3.decode(f)!!.payload())
        f[3]=(f[3].toInt() xor 1).toByte()
        assertNull(Rtcm3.decode(f))
    }
    @Test fun fragmentedAndNoisyStream() {
        val d=RtcmStreamDecoder()
        val f=Rtcm3.encode(byteArrayOf(0x43,0x20))
        assertTrue(d.feed(byteArrayOf(1,2)+f.copyOfRange(0,4)).isEmpty())
        val result=d.feed(f.copyOfRange(4,f.size)+f)
        assertEquals(2,result.size);assertEquals(1074,result[0].messageType)
        assertEquals(2L,d.validFrames);assertEquals(2L,d.discardedBytes)
        d.reset();assertEquals(0L,d.validFrames)
    }
    @Test fun recoversFromBadCrcAndMaxFrame() {
        val d=RtcmStreamDecoder()
        val bad=Rtcm3.encode(byteArrayOf(1,2)).also{it[it.lastIndex]=(it.last().toInt() xor 1).toByte()}
        val good=Rtcm3.encode(ByteArray(1023){1})
        assertEquals(1,d.feed(bad+good).size)
        assertTrue(d.invalidCandidates>=1)
        assertNull(Rtcm3.decode(good.copyOf(good.size-1)))
    }
    @Test fun sourceTable() {
        val line="STR;TEST;Station;RTCM 3.2;1005(10),1077(1);2;GPS+GLO;NET;USA;41.0;-76.0;1;0;Receiver;none;B;N;9600;misc"
        val table=NtripSourceTableParser.parse(line+"\r\nSTR;bad\r\nENDSOURCETABLE\r\n")
        assertTrue(table.terminated);assertEquals(1,table.malformedRecords)
        val s=table.mountpoints.single()
        assertEquals("TEST",s.mountpoint);assertEquals(41.0,s.latitudeDeg!!,0.0)
        assertEquals(true,s.requiresNmea);assertEquals("B",s.authentication);assertEquals(9600,s.bitrateBps)
        assertFalse(NtripSourceTableParser.parse(line).terminated)
    }
}
