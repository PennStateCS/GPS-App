package app.surrealar.ui.openinar

import io.github.pennstatecs.geokit.models.mesh.MeshPoint
import io.github.pennstatecs.geokit.models.mesh.TriangleMesh
import io.github.pennstatecs.geokit.models.spatial.MeshRay
import io.github.pennstatecs.geokit.models.spatial.MeshSnapping

/** App compatibility adapter; spatial indexing and snapping are owned by GeoKit. */
internal class ModelCorrespondenceGeometry(val mesh:TriangleMesh) {
    private val geometry = MeshSnapping(mesh)
    enum class Snap { SURFACE, VERTEX, EDGE, EDGE_MIDPOINT }
    data class Selection(val local:MeshPoint,val world:MeshPoint,val triangleIndex:Int,
        val rayDistanceM:Double,val snapDisplacementM:Double,val snap:Snap)

    fun distance(matrix:FloatArray,ray:MeshRay):Double = geometry.distance(matrix,ray)

    fun select(matrix:FloatArray,ray:MeshRay,snap:Snap,maxSnapM:Double):Selection? =
        geometry.select(matrix,ray,MeshSnapping.Snap.valueOf(snap.name),maxSnapM)?.let {
            Selection(it.local,it.world,it.triangleIndex,it.rayDistanceM,it.snapDisplacementM,snap)
        }
}
