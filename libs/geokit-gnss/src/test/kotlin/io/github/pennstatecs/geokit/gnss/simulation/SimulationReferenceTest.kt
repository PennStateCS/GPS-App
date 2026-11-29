package io.github.pennstatecs.geokit.gnss.simulation

import io.github.pennstatecs.geokit.accuracy.CartesianCovariance
import io.github.pennstatecs.geokit.local.LocalEnu
import java.time.Instant
import java.util.SplittableRandom
import kotlin.math.*
import org.junit.Assert.*
import org.junit.Test

/**
 * The simulation noise against the independent NumPy / SciPy references in `src/test/resources/simulation/`, written
 * by `libs/geokit-gnss/tools/simulation/gen_simulation_vectors.py` (methods, formulas and tolerances documented there).
 */
class SimulationReferenceTest {
    private class Case(val name:String,val values:Map<String,List<String>>) {
        fun d(k:String)=values.getValue(k).single().toDouble()
        fun ds(k:String)=values.getValue(k).map(String::toDouble)
        fun s(k:String)=values.getValue(k).single()
        fun has(k:String)=k in values
    }
    private fun read(file:String):List<Case> {
        val text=javaClass.getResourceAsStream("/simulation/$file")!!.bufferedReader(Charsets.UTF_8).readText()
        val out=ArrayList<Case>();var name:String?=null;var map=LinkedHashMap<String,List<String>>()
        for(line in text.lines()){
            if(line.isBlank()||line.startsWith("#"))continue
            val parts=line.split(' ')
            when(parts[0]){
                "case"->{name=parts[1];map=LinkedHashMap()}
                "end"->{out.add(Case(name!!,map));name=null}
                else->map[parts[0]]=parts.drop(1)
            }
        }
        return out
    }
    private fun cov(v:List<Double>)=CartesianCovariance(v[0],v[1],v[2],v[3],v[4],v[5])

    @Test fun `alpha and innovation match 60-digit references, without cancellation for long tau`() {
        val cases=read("gm_coefficients.txt")
        assertEquals(20,cases.size)
        for(c in cases){
            val spec=GaussMarkovProcess.Spec(GnssNoiseModel(0.0,0.0,0.0,c.d("tau_s"),0.0,0.0,0.0),null,c.s("interval_ms").toLong())
            // The reference uses the exact binary dt and tau; GeoKit first rounds x = dt/tau (relative error ≤ 2^-53),
            // which exp(-x) amplifies by x (and sqrt(1-exp(-2x)) by at most 1/2): allow that plus 4 ulps.
            val x=c.s("interval_ms").toLong()/1000.0/c.d("tau_s")
            fun tol(v:Double,condition:Double)=4*Math.ulp(v)+condition*1.12e-16*abs(v)
            assertEquals(c.name,c.d("alpha"),spec.alpha,tol(c.d("alpha"),x+1))
            assertEquals(c.name,c.d("innovation"),spec.innovation,tol(c.d("innovation"),1.0))
            assertTrue(c.name,spec.innovation>0)
        }
    }

    @Test fun `covariance factor reconstructs every PSD case and rejects materially indefinite ones`() {
        val cases=read("covariance_factor.txt")
        var accepted=0;var rejected=0;var worst=0.0
        for(c in cases){
            val v=c.ds("cov");val m=cov(v)
            if(c.s("expect")=="reject"){
                assertTrue(c.name,runCatching{gaussianFactor(m)}.exceptionOrNull() is IllegalArgumentException)
                rejected++;continue
            }
            val f=gaussianFactor(m);accepted++
            val requested=m.matrix();val sd=DoubleArray(3){sqrt(requested[4*it])}
            for(i in 0..2){
                if(sd[i]==0.0){for(k in 0..2)assertEquals(c.name,0.0,f[3*i+k],0.0);continue}
                for(j in 0..2){
                    if(sd[j]==0.0)continue
                    val r=(0..2).sumOf{k->f[3*i+k]*f[3*j+k]}
                    val err=abs(r-requested[3*i+j])/sd[i]/sd[j]
                    worst=max(worst,err)
                    // 1e-12: residuals the factor treats as zero; 1e-12 more for floating-point rounding.
                    assertTrue("${c.name} [$i,$j] $err",err<=2e-12)
                }
            }
        }
        println("FACTOR accepted=$accepted rejected=$rejected maxNormalizedReconstructionError=$worst")
        assertEquals(414,accepted);assertEquals(40,rejected)
    }

    @Test fun `Gauss-Markov moments agree with theory`() {
        for(c in read("gauss_markov.txt")){
            val interval=c.s("interval_ms").toLong();val tau=c.d("tau_s")
            val lags=c.values.getValue("lags").map(String::toInt);val rho=c.ds("rho")
            val r=c.s("realizations").toInt();val zMax=c.d("z_max")
            val sigma:DoubleArray;val spec:GaussMarkovProcess.Spec
            if(c.has("sigma")){
                val s=c.ds("sigma")
                sigma=DoubleArray(9){if(it%4==0)s[it/4]*s[it/4] else 0.0}
                spec=GaussMarkovProcess.Spec(GnssNoiseModel(s[0],s[1],s[2],tau,0.0,0.0,0.0),null,interval)
            }else{
                val m=cov(c.ds("cov"));sigma=m.matrix()
                spec=GaussMarkovProcess.Spec(GnssNoiseModel(0.0,0.0,0.0,tau,0.0,0.0,0.0),m,interval)
            }
            val kMax=lags.max()
            val keep=listOf(0)+lags
            val samples=HashMap<Int,Array<DoubleArray>>()
            for(k in keep)samples[k]=Array(r){DoubleArray(3)}
            val seeds=SplittableRandom(c.s("seed").toLong())
            for(n in 0 until r){
                val p=GaussMarkovProcess(spec,seeds.nextLong())
                for(k in 0..kMax){val e=p.next();samples[k]?.let{it[n]=e}}
            }
            if(sigma.all{it==0.0}){
                for(k in keep)for(row in samples.getValue(k))assertArrayEquals(c.name,DoubleArray(3),row,0.0)
                println("GM ${c.name}: all errors exactly zero");continue
            }
            for(a in 0..2)if(sigma[4*a]==0.0)for(k in keep)for(row in samples.getValue(k))assertEquals(c.name,0.0,row[a],0.0)
            val z=ArrayList<Double>()
            fun mean(x:Array<DoubleArray>,a:Int)=x.sumOf{it[a]}/x.size
            fun covariance(x:Array<DoubleArray>,a:Int,y:Array<DoubleArray>,b:Int):Double {
                val mx=mean(x,a);val my=mean(y,b)
                return x.indices.sumOf{(x[it][a]-mx)*(y[it][b]-my)}/(x.size-1)
            }
            var maxCovErr=0.0
            for(k in listOf(0,kMax)){
                val x=samples.getValue(k)
                for(i in 0..2){
                    for(j in i..2){
                        val se=sqrt((sigma[4*i]*sigma[4*j]+sigma[3*i+j]*sigma[3*i+j])/(r-1))
                        if(se>0){val s=covariance(x,i,x,j);z.add((s-sigma[3*i+j])/se);maxCovErr=max(maxCovErr,abs(s-sigma[3*i+j]))}
                    }
                    if(sigma[4*i]>0)z.add(mean(x,i)/sqrt(sigma[4*i]/r))
                }
            }
            val autocorr=StringBuilder()
            lags.forEachIndexed{idx,k->
                val x=samples.getValue(0);val y=samples.getValue(k)
                for(a in 0..2){
                    if(sigma[4*a]==0.0)continue
                    val cr=covariance(x,a,y,a)/sqrt(covariance(x,a,x,a)*covariance(y,a,y,a))
                    if(abs(rho[idx])<1-1e-12)z.add((atanh(cr)-atanh(rho[idx]))*sqrt(r-3.0))
                    if(a==0||sigma[0]==0.0&&a==1)autocorr.append(" lag$k r=${"%.5f".format(java.util.Locale.ROOT,cr)}/${"%.5f".format(java.util.Locale.ROOT,rho[idx])}")
                    for(b in 0..2){
                        if(b==a||sigma[4*b]==0.0)continue
                        val expected=rho[idx]*sigma[3*a+b]
                        val se=sqrt((sigma[4*a]*sigma[4*b]+expected*expected)/(r-1))
                        z.add((covariance(x,a,y,b)-expected)/se)
                    }
                }
            }
            val worst=z.maxOf{abs(it)}
            println("GM ${c.name}: seed=${c.s("seed")} R=$r checks=${z.size} max|z|=${"%.3f".format(java.util.Locale.ROOT,worst)} " +
                "(bound ${"%.3f".format(java.util.Locale.ROOT,zMax)}; numpy ${c.s("numpy_correct")}) maxAbsCovErr=$maxCovErr$autocorr")
            assertTrue("${c.name} max|z| $worst",worst<zMax)
        }
    }

    /** The public scenario output is truth + exactly this process (recovered through LocalEnu, 1e-6 m). */
    @Test fun `waypoint epochs carry the reference process`() {
        val m=cov(listOf(1.0,4.0,9.0,1.2,0.9,3.0))
        val noise=GnssNoiseModel(0.0,0.0,0.0,5.0,0.0,0.0,0.0)
        val sim=WaypointGnss(41.0,-76.0,100.0,77,listOf(GnssWaypoint(0,0.0,0.0,0.0)),noise)
        val frame=LocalEnu(41.0,-76.0,100.0)
        val epochs=sim.epochsWithErrors(Instant.EPOCH,40,1000,{4},{null},emptyList(),m).toList()
        val p=GaussMarkovProcess(GaussMarkovProcess.Spec(noise,m,1000),77)
        for(e in epochs){
            val enu=frame.toEnu(e.latitudeDeg!!,e.longitudeDeg!!,e.ellipsoidalHeightM!!)
            assertArrayEquals(p.next(),enu,1e-6)
        }
    }
}
