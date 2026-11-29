package io.github.pennstatecs.geokit.gnss.simulation

import io.github.pennstatecs.geokit.gnss.nmea.NmeaWriter
import io.github.pennstatecs.geokit.gnss.nmea.parse.DefaultNmeaRegistry
import io.github.pennstatecs.geokit.gnss.nmea.parse.NmeaFrameStatus
import io.github.pennstatecs.geokit.gnss.nmea.parse.NmeaFraming
import java.time.Instant
import org.junit.Assert.*
import org.junit.Test

/** NmeaFaultSchedule and ReceiverScenarioCodec edge cases (verification 2026-11-29). */
class FaultAndCodecVerificationTest {
    private val reg=DefaultNmeaRegistry.create(verifyChecksum=true,requireChecksum=true)
    private fun fails(block:()->Unit)=assertTrue(runCatching(block).exceptionOrNull() is IllegalArgumentException)
    private fun line(i:Int)=NmeaWriter.gga(Instant.EPOCH.plusMillis(i*10L),1.0,2.0,4,i%100,null,null,null,null)
    private val none=NmeaLineFault(false,0,null,false)

    @Test fun `checksum corruption always changes a valid checksum and never the body`() {
        // Bodies covering every final checksum digit and both letter cases.
        val lines=(0 until 400).map{NmeaWriter.frame("GPTXT,01,01,02,$it")}
        assertEquals(16,lines.map{it.last()}.toSet().size)
        val all=lines+lines.map{it.dropLast(2)+it.takeLast(2).lowercase()}
        val out=NmeaFaultSchedule.apply(all.map{ScheduledNmeaLine(0,it)}){_,_->NmeaLineFault(false,0,null,true)}
        out.forEachIndexed{i,o->
            val original=all[i]
            assertEquals(original.dropLast(1),o.line.dropLast(1))
            assertNotEquals(original,o.line)
            assertEquals(NmeaFrameStatus.CHECKSUM_MISMATCH,NmeaFraming.check(o.line))
            assertNull(reg.parse(o.line))
        }
        fails{NmeaFaultSchedule.apply(listOf(ScheduledNmeaLine(0,"\$GPTXT,no checksum"))){_,_->NmeaLineFault(false,0,null,true)}}
        fails{NmeaFaultSchedule.apply(listOf(ScheduledNmeaLine(0,"\$GPTXT,x*G1"))){_,_->NmeaLineFault(false,0,null,true)}}
        fails{NmeaFaultSchedule.apply(listOf(ScheduledNmeaLine(0,"\$GPTXT,x*１２"))){_,_->NmeaLineFault(false,0,null,true)}}
    }

    @Test fun `drop, delay, duplicate and corrupt together with stable ordering`() {
        val input=(0 until 6).map{ScheduledNmeaLine(if(it<3)0 else 100,line(it))}
        val calls=ArrayList<Int>()
        val out=NmeaFaultSchedule.apply(input){i,_->
            calls.add(i)
            when(i){
                0->NmeaLineFault(false,100,0,true)    // delayed onto the later group, duplicated at the same time
                1->NmeaLineFault(true,500,5,true)     // drop wins over everything else
                4->NmeaLineFault(false,0,0,false)
                else->none
            }
        }
        assertEquals((0 until 6).toList(),calls)
        val c0=line(0).dropLast(1)+(if(line(0).last()=='0')'1' else '0')
        assertEquals(listOf(0L,100L,100L,100L,100L,100L,100L),out.map{it.elapsedMs})
        assertEquals(listOf(line(2),c0,c0,line(3),line(4),line(4),line(5)),out.map{it.line})
        assertEquals(emptyList<ScheduledNmeaLine>(),NmeaFaultSchedule.apply(emptyList()){_,_->none})
        assertTrue(NmeaFaultSchedule.apply(input){_,_->NmeaLineFault(true,0,null,false)}.isEmpty())
    }

    @Test fun `out-of-order input is sorted, overflow and invalid faults are rejected`() {
        val out=NmeaFaultSchedule.apply(listOf(ScheduledNmeaLine(30,"a*00"),ScheduledNmeaLine(10,"b*00"),ScheduledNmeaLine(30,"c*00"))){_,_->none}
        assertEquals(listOf("b*00","a*00","c*00"),out.map{it.line})
        fails{NmeaFaultSchedule.apply(listOf(ScheduledNmeaLine(Long.MAX_VALUE-5,"a*00"))){_,_->NmeaLineFault(false,10,null,false)}}
        fails{NmeaFaultSchedule.apply(listOf(ScheduledNmeaLine(Long.MAX_VALUE-5,"a*00"))){_,_->NmeaLineFault(false,5,1,false)}}
        fails{NmeaLineFault(false,-1,null,false)};fails{NmeaLineFault(false,0,-1,false)}
        fails{ScheduledNmeaLine(-1,"a")};fails{ScheduledNmeaLine(0,"")};fails{ScheduledNmeaLine(0,"a\r\n")}
        val result=NmeaFaultSchedule.apply(listOf(ScheduledNmeaLine(0,"a*00"))){_,_->none}
        assertTrue(runCatching{(result as MutableList<ScheduledNmeaLine>).add(ScheduledNmeaLine(1,"b"))}.isFailure)
    }

    @Test fun `large input is deterministic`() {
        val input=(0 until 100_000).map{ScheduledNmeaLine(it.toLong(),"\$GPTXT,$it*00")}
        val fault={i:Int,_:ScheduledNmeaLine->NmeaLineFault(i%7==0,(i%13).toLong()*3,if(i%5==0)2L else null,i%11==0)}
        val a=NmeaFaultSchedule.apply(input,fault);val b=NmeaFaultSchedule.apply(input,fault)
        assertEquals(a.map{it.elapsedMs to it.line},b.map{it.elapsedMs to it.line})
        assertTrue(a.zipWithNext().all{(x,y)->x.elapsedMs<=y.elapsedMs})
        assertTrue(a.size<=2*input.size)
    }

    @Test fun `scenario faults keep the original generation and leave connection events alone`() {
        val s=ReceiverScenarios.reconnectWithLateLine(line(1),line(2),line(3))
        val seen=ArrayList<Int>()
        val out=NmeaFaultSchedule.applyToScenario(s){i,e->
            seen.add(i);assertEquals(ReceiverEventKind.LINE,e.kind)
            if(i==1)NmeaLineFault(false,25,10,false) else none   // generation-1 line delayed past the reconnect
        }
        assertEquals(listOf(1,4,5),seen)
        val desc=out.events.map{Triple(it.elapsedMs,it.generation,it.kind)}
        assertEquals(listOf(Triple(0L,1L,ReceiverEventKind.CONNECT),Triple(20L,1L,ReceiverEventKind.DISCONNECT),
            Triple(30L,2L,ReceiverEventKind.CONNECT),Triple(35L,1L,ReceiverEventKind.LINE),Triple(35L,1L,ReceiverEventKind.LINE),
            Triple(40L,2L,ReceiverEventKind.LINE),Triple(45L,1L,ReceiverEventKind.LINE),Triple(50L,2L,ReceiverEventKind.DISCONNECT)),desc)
        assertEquals(listOf(line(1),line(2),line(3),line(1)),out.events.mapNotNull{it.line})
    }

    private fun ev(t:Long,g:Long,k:ReceiverEventKind,l:String?=null)=ReceiverScenarioEvent(t,g,k,l)

    @Test fun `codec round trip, deterministic bytes, ordering and stale lines`() {
        assertEquals("GEOKIT-NMEA-TRACE-1\n",ReceiverScenarioCodec.encode(ReceiverScenario(emptyList())))
        assertTrue(ReceiverScenarioCodec.decode("GEOKIT-NMEA-TRACE-1").events.isEmpty())
        val events=arrayListOf(ev(0,1,ReceiverEventKind.LINE,"\$GPGGA,early*00"),ev(0,1,ReceiverEventKind.CONNECT),
            ev(5,1,ReceiverEventKind.LINE,"\$GNGGA,bad checksum*FF"),ev(5,1,ReceiverEventKind.DISCONNECT),
            ev(5,7,ReceiverEventKind.CONNECT),ev(5,1,ReceiverEventKind.LINE,"\$GNGGA,stale~!*00"),ev(9,3,ReceiverEventKind.CONNECT))
        val s=ReceiverScenario(events)
        events.clear()
        assertEquals(7,s.events.size)
        assertTrue(runCatching{(s.events as MutableList<ReceiverScenarioEvent>).clear()}.isFailure)
        val text=ReceiverScenarioCodec.encode(s)
        assertEquals(text,ReceiverScenarioCodec.encode(s))
        val d=ReceiverScenarioCodec.decode(text)
        assertEquals(text,ReceiverScenarioCodec.encode(d))
        assertEquals(s.events.map{listOf(it.elapsedMs,it.generation,it.kind,it.line)},d.events.map{listOf(it.elapsedMs,it.generation,it.kind,it.line)})
        assertEquals(text,ReceiverScenarioCodec.encode(ReceiverScenarioCodec.decode(text.replace("\n","\r\n"))))
        assertEquals(text,ReceiverScenarioCodec.encode(ReceiverScenarioCodec.decode(text.dropLast(1))))
        assertEquals("GEOKIT-NMEA-TRACE-1\n0\t1\tLINE\t\$GPGGA,early*00\n",
            ReceiverScenarioCodec.encode(ReceiverScenario(listOf(ev(0,1,ReceiverEventKind.LINE,"\$GPGGA,early*00")))))
    }

    @Test fun `codec rejects malformed traces`() {
        val h="GEOKIT-NMEA-TRACE-1\n"
        val bad=listOf("","GEOKIT-NMEA-TRACE-2\n","﻿$h","geokit-nmea-trace-1\n",h+"\n",h+"0\t1\tCONNECT\n\n",
            h+"0\t1\tLINEX\tx\n",h+"0\t1\tline\tx\n",h+"0\t1\n",h+"0\t1\tLINE\n",h+"0\t1\tLINE\t\n",h+"0\t1\tCONNECT\tx\n",
            h+"0\t1\tLINE\ta\tb\n",h+"0\t0\tCONNECT\n",h+"-1\t1\tCONNECT\n",h+"+1\t1\tCONNECT\n",h+"01\t1\tCONNECT\n",
            h+"0\t01\tCONNECT\n",h+"١\t1\tCONNECT\n",h+"1 \t1\tCONNECT\n",h+"5\t1\tCONNECT\n4\t1\tCONNECT\n",
            h+"0\t1\tLINE\ta\u0001b\n",h+"0\t1\tLINE\ta\u007Fb\n",h+"0\t1\tLINE\té\n",h+"0\t1\tLINE\ta\rb\n",
            h+"9223372036854775808\t1\tCONNECT\n",h+"0\t12345678901234567890\tCONNECT\n",h+"0\t1\tCONNECT\r\r\n")
        for(b in bad)assertTrue(b,runCatching{ReceiverScenarioCodec.decode(b)}.exceptionOrNull() is IllegalArgumentException)
        assertEquals(Long.MAX_VALUE,ReceiverScenarioCodec.decode(h+"9223372036854775807\t1\tCONNECT\n").events.single().elapsedMs)
    }

    @Test fun `codec limits for untrusted input`() {
        val s=ReceiverScenario((0 until 200_000).map{ev(it.toLong(),1,ReceiverEventKind.LINE,"\$GPTXT,$it*00")})
        val text=ReceiverScenarioCodec.encode(s)
        assertEquals(200_000,ReceiverScenarioCodec.decode(text).events.size)
        assertEquals(200_000,ReceiverScenarioCodec.decode(text,text.length,200_000).events.size)
        fails{ReceiverScenarioCodec.decode(text,text.length-1,200_000)}
        fails{ReceiverScenarioCodec.decode(text,text.length,199_999)}
        fails{ReceiverScenarioCodec.decode(text,0,1)}
        fails{ReceiverScenarioCodec.decode("GEOKIT-NMEA-TRACE-1\n"+"0\t1\tCONNECT\n".repeat(3),100,2)}
    }
}
