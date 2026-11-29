package app.surrealar.ui.openinar

import io.github.pennstatecs.geokit.models.mesh.MeshPoint
import io.github.pennstatecs.geokit.models.spatial.MeshRay
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ModelPickTest {
    private val ray = MeshRay(MeshPoint(0.0, 0.0, 0.0), MeshPoint(0.0, 0.0, -1.0))

    @Test fun `ray AABB entry distances`() {
        assertEquals(5.0, ModelPick.rayAabbEntry(ray, floatArrayOf(-1f, -1f, -7f, 1f, 1f, -5f))!!, 1e-9)
        assertEquals(0.0, ModelPick.rayAabbEntry(ray, floatArrayOf(-1f, -1f, -1f, 1f, 1f, 1f))!!, 0.0)     // inside
        assertNull(ModelPick.rayAabbEntry(ray, floatArrayOf(2f, 2f, -7f, 3f, 3f, -5f)))                    // beside
        assertNull(ModelPick.rayAabbEntry(ray, floatArrayOf(-1f, -1f, 5f, 1f, 1f, 7f)))                    // behind
    }

    /** Regression (2026-11-29): an exact hit used to win even when a model without a pick index was in front of it. */
    @Test fun `a nearer model without a pick index occludes a farther exact hit`() {
        assertEquals("front", ModelPick.choose("back" to 20.0, "front" to 4.0, "centre"))
        assertEquals("back", ModelPick.choose("back" to 20.0, "behind" to 30.0, "centre"))
        assertEquals("back", ModelPick.choose("back" to 20.0, null, "centre"))
        assertEquals("previous rule without exact hits", "centre", ModelPick.choose(null, "front" to 4.0, "centre"))
        assertNull(ModelPick.choose(null, null, null))
    }
}
