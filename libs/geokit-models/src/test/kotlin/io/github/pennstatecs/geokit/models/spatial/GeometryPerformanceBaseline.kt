package io.github.pennstatecs.geokit.models.spatial

import io.github.pennstatecs.geokit.models.gltf.GeometryInspector
import io.github.pennstatecs.geokit.models.gltf.GlbMeshReader
import io.github.pennstatecs.geokit.models.gltf.GlbMeshWriter
import io.github.pennstatecs.geokit.models.mesh.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.Random

/**
 * Development performance baseline. Runs only with GEOKIT_BENCH=1 (never in CI; no timing assertions):
 *   $env:GEOKIT_BENCH=1; .\gradlew.bat -p libs :geokit-models:test --tests "*GeometryPerformanceBaseline*" -i
 * Prints the median of 5 timed repetitions after 2 warm-ups for BVH build, first-hit / nearest queries,
 * GLB mesh read and GeometryInspector on generated grid meshes (small / medium / large).
 */
class GeometryPerformanceBaseline {
    private fun median(reps:Int=5,warm:Int=2,block:()->Unit):Double{
        repeat(warm){block()}
        return List(reps){val t=System.nanoTime();block();(System.nanoTime()-t)/1e6}.sorted()[reps/2]
    }
    @Test fun baseline(){
        assumeTrue(System.getenv("GEOKIT_BENCH")=="1")
        val rt=Runtime.getRuntime()
        println("BENCH jvm=${System.getProperty("java.vm.name")} ${System.getProperty("java.version")} os=${System.getProperty("os.name")} " +
            "arch=${System.getProperty("os.arch")} cpus=${rt.availableProcessors()} maxHeapMB=${rt.maxMemory()/1048576} " +
            "cpu=${System.getenv("PROCESSOR_IDENTIFIER")?:"unknown"}")
        for((label,n) in listOf("small" to 32,"medium" to 224,"large" to 708)){
            val mesh=GeometryFixtures.grid(n,0.0,0.0,1)
            val tris=mesh.triangleCount
            val build=median{MeshSpatialIndex(mesh,8)}
            val index=MeshSpatialIndex(mesh,8)
            val r=Random(2)
            val rays=List(10_000){MeshRay(MeshPoint(r.nextDouble()*n,r.nextDouble()*n,200.0),MeshPoint(r.nextGaussian()*0.2,r.nextGaussian()*0.2,-1.0))}
            val points=List(10_000){MeshPoint(r.nextDouble()*n,r.nextDouble()*n,90+r.nextDouble()*20)}
            val hit=median{for(ray in rays)index.firstHit(ray,Double.POSITIVE_INFINITY)}
            val near=median{for(p in points)index.nearestPoint(p,Double.POSITIVE_INFINITY)}
            val linear=if(tris<=200_000)median(3,1){for(ray in rays.take(100))MeshQueries.firstHit(mesh,ray,Double.POSITIVE_INFINITY)}/100 else Double.NaN
            val glb=GlbMeshWriter.write(MeshFrames.rebase(MeshPoint(0.0,0.0,100.0)).transform(mesh),1e-3,Int.MAX_VALUE-8)
            val read=median{GlbMeshReader.read(glb,2_000_000,2_000_000)}
            val f=File.createTempFile("bench",".glb");f.deleteOnExit();f.writeBytes(glb)
            val inspect=median(3,1){GeometryInspector.inspect(f,Int.MAX_VALUE,2_000_000,2_000_000,1e-3)}
            println("BENCH $label triangles=$tris glbBytes=${glb.size} bvhBuildMs=%.1f firstHitUs=%.2f nearestUs=%.2f linearFirstHitUs=%.1f glbReadMs=%.1f inspectMs=%.1f"
                .format(build,hit*1000/rays.size,near*1000/points.size,linear*1000,read,inspect))
        }
    }
}
