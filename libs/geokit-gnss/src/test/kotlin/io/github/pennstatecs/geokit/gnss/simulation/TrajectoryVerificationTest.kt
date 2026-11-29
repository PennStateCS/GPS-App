package io.github.pennstatecs.geokit.gnss.simulation

import io.github.pennstatecs.geokit.ellipsoid.Geodesic
import io.github.pennstatecs.geokit.gnss.nmea.parse.DefaultNmeaRegistry
import io.github.pennstatecs.geokit.gnss.nmea.sentence.GGA
import io.github.pennstatecs.geokit.gnss.nmea.sentence.RMC
import io.github.pennstatecs.geokit.local.LocalEnu
import java.time.Instant
import kotlin.math.*
import org.junit.Assert.*
import org.junit.Test

/** Analytic trajectory, bias, drift and outlier checks for WaypointGnss / SyntheticGnss (verification 2026-11-29). */
class TrajectoryVerificationTest {
    private val quiet=GnssNoiseModel(0.0,0.0,0.0,0.0,0.0,0.0,0.0)
    private val t0=Instant.parse("2026-11-28T12:00:00Z")
    private fun wp(ms:Long,e:Double,n:Double,u:Double)=GnssWaypoint(ms,e,n,u)
    private fun enu(frame:LocalEnu,e:SyntheticEpoch)=frame.toEnu(e.latitudeDeg!!,e.longitudeDeg!!,e.ellipsoidalHeightM!!)
    private fun sim(route:List<GnssWaypoint>,noise:GnssNoiseModel=quiet,lat:Double=41.0,lon:Double=-76.0,seed:Long=1)=
        WaypointGnss(lat,lon,100.0,seed,route,noise)

    @Test fun `stationary single waypoint is the origin with zero speed and no course`() {
        val a=sim(listOf(wp(0,0.0,0.0,0.0))).epochs(t0,5,1000,{4},{null}).toList()
        for(e in a){
            assertEquals(41.0,e.latitudeDeg!!,1e-12);assertEquals(-76.0,e.longitudeDeg!!,1e-12)
            assertEquals(100.0,e.ellipsoidalHeightM!!,1e-8);assertEquals(0.0,e.speedMps!!,0.0);assertNull(e.courseDeg)
        }
        assertEquals(t0.plusSeconds(4),a.last().time)
    }

    @Test fun `constant velocity, multiple unequal segments, sampling at, between and after waypoints`() {
        val route=listOf(wp(0,0.0,0.0,0.0),wp(1000,10.0,0.0,0.0),wp(4000,10.0,30.0,0.0),wp(5000,10.0,30.0,5.0))
        val frame=LocalEnu(41.0,-76.0,100.0)
        val a=sim(route).epochs(t0,15,500,{4},{null}).toList()
        val expected=listOf(doubleArrayOf(0.0,0.0,0.0),doubleArrayOf(5.0,0.0,0.0),doubleArrayOf(10.0,0.0,0.0),
            doubleArrayOf(10.0,5.0,0.0),doubleArrayOf(10.0,10.0,0.0),doubleArrayOf(10.0,15.0,0.0),
            doubleArrayOf(10.0,20.0,0.0),doubleArrayOf(10.0,25.0,0.0),doubleArrayOf(10.0,30.0,0.0),
            doubleArrayOf(10.0,30.0,2.5))+List(5){doubleArrayOf(10.0,30.0,5.0)}
        val speeds=listOf(10.0,10.0,10.0,10.0,10.0,10.0,10.0,10.0,0.0,0.0)+List(5){0.0}
        val courses=listOf(90.0,90.0,0.0,0.0,0.0,0.0,0.0,0.0,null,null)+List(5){null}
        a.forEachIndexed{i,e->
            assertArrayEquals("epoch $i",expected[i],enu(frame,e),1e-6)
            assertEquals("epoch $i",speeds[i],e.speedMps!!,1e-12)
            if(courses[i]==null)assertNull("epoch $i",e.courseDeg) else assertEquals("epoch $i",courses[i]!!,e.courseDeg!!,1e-12)
        }
        // At 1000 ms (exactly on a vertex) the outgoing segment's velocity is reported: an instantaneous turn.
        // Vertical motion (8, 9) has no horizontal speed and no course; after the last waypoint velocity is zero.
    }

    @Test fun `samples not aligned with waypoints and direction reversal`() {
        val frame=LocalEnu(41.0,-76.0,100.0)
        val a=sim(listOf(wp(0,0.0,0.0,0.0),wp(1000,0.0,10.0,0.0),wp(2000,0.0,0.0,0.0))).epochs(t0,8,300,{4},{null}).toList()
        val north=listOf(0.0,3.0,6.0,9.0,8.0,5.0,2.0,0.0)
        a.forEachIndexed{i,e->assertEquals(north[i],enu(frame,e)[1],1e-6)}
        assertEquals(0.0,a[3].courseDeg!!,1e-12);assertEquals(180.0,a[4].courseDeg!!,1e-12);assertNull(a[7].courseDeg)
    }

    @Test fun `courses in all quadrants are in 0 to 360`() {
        val cases=mapOf(Pair(1.0,1.0) to 45.0,Pair(1.0,-1.0) to 135.0,Pair(-1.0,-1.0) to 225.0,Pair(-1.0,1.0) to 315.0,
            Pair(-1e-300,1.0) to 0.0,Pair(0.0,-1.0) to 180.0,Pair(-1.0,0.0) to 270.0)
        for((v,c) in cases){
            val e=sim(listOf(wp(0,0.0,0.0,0.0),wp(1000,v.first,v.second,0.0))).epochs(t0,1,1000,{4},{null}).single()
            assertEquals("$v",c,e.courseDeg!!,1e-12);assertTrue(e.courseDeg!!>=0&&e.courseDeg!!<360)
        }
    }

    @Test fun `quality zero hides the position but the noise process continues`() {
        val noise=GnssNoiseModel(.3,.2,.5,4.0,.01,0.0,0.0)
        val route=listOf(wp(0,0.0,0.0,0.0),wp(10_000,20.0,0.0,0.0))
        val withOutage=sim(route,noise).epochs(t0,10,1000,{if(it in 3..5)0 else 4},{if(it in 3..5)null else 1.0}).toList()
        val noOutage=sim(route,noise).epochs(t0,10,1000,{4},{1.0}).toList()
        for(i in 0..9){
            if(i in 3..5){
                val e=withOutage[i]
                assertNull(e.latitudeDeg);assertNull(e.longitudeDeg);assertNull(e.ellipsoidalHeightM)
                assertNull(e.speedMps);assertNull(e.courseDeg);assertNull(e.correctionAgeS)
            }else assertEquals(noOutage[i].latitudeDeg!!,withOutage[i].latitudeDeg!!,0.0)
        }
        assertEquals(withOutage.map{it.time},noOutage.map{it.time})
    }

    @Test fun `UTC midnight rollover in GGA and RMC`() {
        val start=Instant.parse("2026-12-31T23:59:59.500Z")
        val reg=DefaultNmeaRegistry.create(verifyChecksum=true,requireChecksum=true)
        val a=sim(listOf(wp(0,0.0,0.0,0.0))).epochs(start,4,250,{4},{null}).toList()
        val lines=a.map{it.nmea(-33.0,12,0.8)}
        assertEquals(listOf("235959.500","235959.750","000000.000","000000.250"),lines.map{(reg.parse(it[0]) as GGA).timeRaw})
        val rmc=lines.map{reg.parse(it[1]) as RMC}
        assertEquals(listOf("311226","311226","010127","010127"),rmc.map{it.dateRaw})
        assertEquals(a.map{it.time.toEpochMilli()},rmc.map{it.epochMillis})
    }

    @Test fun `southern and western hemispheres and high latitude round trip`() {
        val reg=DefaultNmeaRegistry.create(verifyChecksum=true,requireChecksum=true)
        for((lat,lon) in listOf(-33.9 to -70.6,-89.5 to 179.9,89.9 to -179.99,0.0 to 0.0)){
            val route=listOf(wp(0,0.0,0.0,0.0),wp(10_000,-50.0,-50.0,1.0))
            val a=sim(route,lat=lat,lon=lon).epochs(t0,5,2000,{4},{null}).toList()
            for(e in a){
                val g=reg.parse(e.nmea(10.0,12,0.8)[0]) as GGA
                // 7 decimal minutes: half a unit is 0.5e-7/60 degree.
                assertEquals(e.latitudeDeg!!,g.lat!!,0.5e-7/60+1e-15);assertEquals(e.longitudeDeg!!,g.lon!!,0.5e-7/60+1e-15)
                assertEquals(e.ellipsoidalHeightM!!-10.0,g.altMsl!!,0.0005+1e-12)
            }
        }
    }

    @Test fun `invalid construction and arguments are rejected`() {
        fun fails(block:()->Unit)=assertTrue(runCatching(block).exceptionOrNull() is IllegalArgumentException)
        fails{sim(emptyList())}
        fails{sim(listOf(wp(5,0.0,0.0,0.0)))}
        fails{sim(listOf(wp(0,0.0,0.0,0.0),wp(0,1.0,0.0,0.0)))}
        fails{sim(listOf(wp(0,0.0,0.0,0.0),wp(2000,1.0,0.0,0.0),wp(1000,1.0,0.0,0.0)))}
        fails{wp(0,Double.NaN,0.0,0.0)};fails{wp(0,0.0,Double.POSITIVE_INFINITY,0.0)};fails{wp(-1,0.0,0.0,0.0)}
        fails{sim(listOf(wp(0,0.0,0.0,0.0)),lat=90.0001)};fails{sim(listOf(wp(0,0.0,0.0,0.0)),lat=Double.NaN)}
        fails{sim(listOf(wp(0,0.0,0.0,0.0)),lon=-180.5)}
        fails{GnssNoiseModel(-1.0,0.0,0.0,0.0,0.0,0.0,0.0)};fails{GnssNoiseModel(0.0,0.0,0.0,Double.NaN,0.0,0.0,0.0)}
        fails{GnssNoiseModel(0.0,0.0,0.0,0.0,Double.POSITIVE_INFINITY,0.0,0.0)}
        val s=sim(listOf(wp(0,0.0,0.0,0.0)))
        fails{s.epochs(t0,-1,1000,{4},{null})};fails{s.epochs(t0,1,0,{4},{null})}
        // Timestamp overflow fails eagerly, not during iteration.
        fails{s.epochs(t0,Int.MAX_VALUE,Long.MAX_VALUE/1000,{4},{null})}
        fails{s.epochs(Instant.MAX.minusMillis(500),2,1000,{4},{null})}
        fails{SyntheticGnss(41.0,-76.0,0.0,1).epochs(Instant.MAX,2,1000,0.0,0.0,0.0,0.0,0.0,0.0,{4},{null})}
        // Callback values are checked per epoch.
        fails{s.epochs(t0,1,1000,{9},{null}).toList()};fails{s.epochs(t0,1,1000,{4},{-1.0}).toList()}
        fails{s.epochs(t0,1,1000,{4},{Double.NaN}).toList()}
        // A velocity that overflows is rejected rather than producing non-finite output.
        fails{sim(listOf(wp(0,-1e308,0.0,0.0),wp(1,1e308,0.0,0.0))).epochs(t0,1,1,{4},{null}).toList()}
        fails{s.epochsWithErrors(t0,2,1000,{4},{null},listOf(wp(0,1e308,0.0,0.0),wp(1,1e308,0.0,0.0)),null).toList()}
    }

    @Test fun `count zero and the last representable epoch`() {
        val s=sim(listOf(wp(0,0.0,0.0,0.0)))
        assertEquals(0,s.epochs(t0,0,Long.MAX_VALUE,{4},{null}).count())
        val last=s.epochs(t0,2,Long.MAX_VALUE/4,{4},{null}).toList().last()
        assertEquals(t0.plusMillis(Long.MAX_VALUE/4),last.time)
    }

    /** Documented approximation: course from the origin's north vs the geodesic bearing at the current position. */
    @Test fun `course approximation stays within the documented meridian-convergence bound`() {
        val diffs=HashMap<Double,List<Double>>()
        for(lat in listOf(0.0,45.0,80.0)){
            val route=listOf(wp(0,0.0,0.0,0.0),wp(1_000_000,1000.0,0.0,0.0))
            val a=sim(route,lat=lat).epochs(t0,11,100_000,{4},{null}).toList()
            val d=ArrayList<Double>()
            for(i in 0 until a.lastIndex){
                val p=a[i];val q=a[i+1]
                val bearing=Geodesic.initialBearingDeg(p.latitudeDeg!!,p.longitudeDeg!!,q.latitudeDeg!!,q.longitudeDeg!!)
                // First-order meridian convergence at p (where the bearing is taken): Δλ·sin φ.
                val predicted=(p.longitudeDeg!!+76.0)*sin(Math.toRadians(lat))
                val diff=bearing-90.0  // east of the origin (north) the frame's east points south of local east
                assertEquals("lat $lat segment $i",predicted,diff,0.15*abs(predicted)+2e-6)
                assertEquals(90.0,p.courseDeg!!,0.0)
                d.add(diff)
            }
            diffs[lat]=d
        }
        // 0.005° (RMC resolution) is reached at about 550 m / tan(latitude): ≈ 98 m at 80°, ≈ 556 m at 45°.
        assertTrue(abs(diffs.getValue(80.0)[0])<0.005&&diffs.getValue(80.0)[2]>0.005)   // 0 m and 200 m
        assertTrue(diffs.getValue(45.0)[4]<0.005&&diffs.getValue(45.0)[6]>0.005)       // 400 m and 600 m
        assertTrue(diffs.getValue(0.0).all{abs(it)<1e-6})
    }

    @Test fun `drift, bias steps and jumps do not change truth speed or course`() {
        val frame=LocalEnu(41.0,-76.0,100.0)
        val noise=GnssNoiseModel(0.0,0.0,0.0,0.0,0.01,-0.02,0.005)
        val route=listOf(wp(0,0.0,0.0,0.0),wp(4000,4.0,0.0,0.0))
        val steps=listOf(wp(0,1.0,0.0,0.0),wp(1500,0.0,2.0,0.0),wp(3000,0.0,0.0,-3.0),wp(5000,-1.0,-2.0,3.0),wp(6000,1e6,0.0,0.0),wp(6500,-1e6,0.0,0.0))
        val a=sim(route,noise).epochsWithErrors(t0,8,1000,{if(it==3)0 else 4},{null},steps,null).toList()
        val bias=listOf(doubleArrayOf(1.0,0.0,0.0),doubleArrayOf(1.0,0.0,0.0),doubleArrayOf(1.0,2.0,0.0),doubleArrayOf(1.0,2.0,-3.0),
            doubleArrayOf(1.0,2.0,-3.0),doubleArrayOf(0.0,0.0,0.0),doubleArrayOf(1e6,0.0,0.0),doubleArrayOf(0.0,0.0,0.0))
        for(i in 0..7){
            if(i==3){assertNull(a[i].latitudeDeg);continue}
            val t=i.toDouble();val truthE=min(t,4.0)
            val expected=doubleArrayOf(truthE+0.01*t+bias[i][0],-0.02*t+bias[i][1],0.005*t+bias[i][2])
            assertArrayEquals("epoch $i",expected,enu(frame,a[i]),if(i==6)1e-4 else 1e-6)
            assertEquals(if(i<4)1.0 else 0.0,a[i].speedMps!!,0.0)
            if(i<4)assertEquals(90.0,a[i].courseDeg!!,0.0) else assertNull(a[i].courseDeg)
        }
        assertTrue(runCatching{sim(route).epochsWithErrors(t0,2,1000,{4},{null},listOf(wp(1000,1.0,0.0,0.0),wp(1000,1.0,0.0,0.0)),null)}.isFailure)
    }

    @Test fun `transient outliers affect exactly one epoch`() {
        val frame=LocalEnu(41.0,-76.0,100.0)
        val s=sim(listOf(wp(0,0.0,0.0,0.0)))
        val a=s.epochsWithErrors(t0,6,500,{if(it==4)0 else 4},{null},emptyList(),null,
            listOf(wp(1000,5.0,-5.0,10.0),wp(2000,7.0,0.0,0.0))).toList()
        a.forEachIndexed{i,e->
            when(i){
                2->assertArrayEquals(doubleArrayOf(5.0,-5.0,10.0),enu(frame,e),1e-6)
                4->assertNull(e.latitudeDeg)  // outlier at a no-fix epoch is not visible and does not persist
                else->assertArrayEquals("epoch $i",DoubleArray(3),enu(frame,e),1e-6)
            }
            assertEquals(0.0,e.speedMps?:0.0,0.0)
        }
        fun fails(list:List<GnssWaypoint>)=assertTrue(runCatching{s.epochsWithErrors(t0,6,500,{4},{null},emptyList(),null,list)}.isFailure)
        fails(listOf(wp(750,1.0,0.0,0.0)))       // between epochs
        fails(listOf(wp(3000,1.0,0.0,0.0)))      // after the last epoch
        fails(listOf(wp(500,1.0,0.0,0.0),wp(500,1.0,0.0,0.0)))
    }

    @Test fun `caller-owned collections do not alter an existing scenario`() {
        val route=arrayListOf(wp(0,0.0,0.0,0.0),wp(1000,10.0,0.0,0.0))
        val steps=arrayListOf(wp(0,1.0,0.0,0.0))
        val outliers=arrayListOf(wp(1000,0.0,3.0,0.0))
        val s=sim(route,GnssNoiseModel(.1,.1,.1,2.0,0.0,0.0,0.0))
        val seq=s.epochsWithErrors(t0,3,1000,{4},{null},steps,null,outliers)
        val before=seq.map{it.nmea(0.0,10,1.0)}.toList()
        route.add(wp(2000,-50.0,0.0,0.0));route[0]=wp(0,9.0,9.0,9.0);steps.add(wp(1,5.0,5.0,5.0));outliers.clear()
        assertEquals(before,seq.map{it.nmea(0.0,10,1.0)}.toList())
        assertEquals(before,s.epochList(t0,3,1000,{4},{null},listOf(wp(0,1.0,0.0,0.0)),null,listOf(wp(1000,0.0,3.0,0.0))).map{it.nmea(0.0,10,1.0)})
    }

    @Test fun `original stationary and constant-velocity SyntheticGnss behaviour is unchanged`() {
        // Pinned before the 2026-11-29 changes (same seed, same arguments).
        val a=SyntheticGnss(41.0,-76.0,100.0,42L).epochs(Instant.parse("2026-11-28T23:59:59Z"),3,1000,1.0,0.0,0.0,.01,.01,.02,{4},{1.0}).toList()
        val frame=LocalEnu(41.0,-76.0,100.0)
        val rng=java.util.Random(42L)
        a.forEachIndexed{i,e->
            val expected=doubleArrayOf(i+rng.nextGaussian()*.01,rng.nextGaussian()*.01,rng.nextGaussian()*.02)
            assertArrayEquals(expected,enu(frame,e),1e-7)
            assertEquals(1.0,e.speedMps!!,0.0);assertEquals(90.0,e.courseDeg!!,0.0)
        }
    }

    @Test fun `waypoint noise with zero correlation time consumes three Gaussians per epoch`() {
        val frame=LocalEnu(41.0,-76.0,100.0)
        val a=sim(listOf(wp(0,0.0,0.0,0.0)),GnssNoiseModel(.1,.2,.3,0.0,0.0,0.0,0.0),seed=9).epochs(t0,4,1000,{4},{null}).toList()
        val rng=java.util.Random(9)
        for(e in a)assertArrayEquals(doubleArrayOf(rng.nextGaussian()*.1,rng.nextGaussian()*.2,rng.nextGaussian()*.3),enu(frame,e),1e-7)
    }
}
