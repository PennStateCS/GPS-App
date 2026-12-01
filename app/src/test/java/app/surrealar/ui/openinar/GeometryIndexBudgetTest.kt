package app.surrealar.ui.openinar

import org.junit.Assert.*
import org.junit.Test

class GeometryIndexBudgetTest {
    @Test fun heapBudgetIsBoundedAndExtractionLimitsFit() {
        val mib = GeometryIndexBudget.MIB
        assertEquals(32 * mib, GeometryIndexBudget.capacity(256 * mib))
        assertEquals(64 * mib, GeometryIndexBudget.capacity(1024 * mib))
        for (heap in listOf(128L, 256L, 512L, 1024L)) {
            val capacity = GeometryIndexBudget.capacity(heap * mib)
            val (v, t) = GeometryIndexBudget.limits(capacity)
            assertTrue(v in 1..ModelGeometryAvailability.MAX_VERTICES)
            assertTrue(t in 1..ModelGeometryAvailability.MAX_TRIANGLES)
            assertTrue(GeometryIndexBudget.estimate(v, t) <= capacity)
        }
    }

    @Test fun evictsLeastRecentlyUsedAndPreservesProtectedIndex() {
        val entries = listOf(
            GeometryIndexBudget.Entry("selected", 40, 0, true),
            GeometryIndexBudget.Entry("older", 20, 1, false),
            GeometryIndexBudget.Entry("newer", 20, 2, false))
        assertEquals(emptyList<String>(), GeometryIndexBudget.evictionPlan(100, 20, entries))
        assertEquals(listOf("older"), GeometryIndexBudget.evictionPlan(100, 40, entries))
        assertEquals(listOf("older", "newer"), GeometryIndexBudget.evictionPlan(100, 60, entries))
        assertNull(GeometryIndexBudget.evictionPlan(100, 61, entries))
        assertNull(GeometryIndexBudget.evictionPlan(100, 101, emptyList()))
    }

    @Test fun equalRecencyUsesDeterministicKeyOrder() {
        val entries = listOf(
            GeometryIndexBudget.Entry("b", 10, 1, false),
            GeometryIndexBudget.Entry("a", 10, 1, false))
        assertEquals(listOf("a"), GeometryIndexBudget.evictionPlan(20, 10, entries))
    }

    @org.junit.Test fun onDemandBuildFitsWithoutEvictingExistingIndex() {
        for (heapMiB in listOf(96L,128L,192L,256L,268L,281L,512L,1024L)) {
            val capacity=GeometryIndexBudget.capacity(heapMiB*GeometryIndexBudget.MIB)
            val existing=GeometryIndexBudget.Entry("existing",GeometryIndexBudget.MIB,0L,false)
            val (v,t)=GeometryIndexBudget.buildLimits(capacity-existing.bytes)
            org.junit.Assert.assertTrue(v>0 && t>0)
            val reserve=GeometryIndexBudget.buildEstimate(v,t)
            org.junit.Assert.assertEquals(emptyList<String>(),GeometryIndexBudget.evictionPlan(capacity,reserve,listOf(existing)))
        }
        org.junit.Assert.assertEquals(0 to 0,GeometryIndexBudget.buildLimits(0))
        org.junit.Assert.assertEquals(0 to 0,GeometryIndexBudget.buildLimits(GeometryIndexBudget.MIB))
    }

    @Test fun onDemandLimitsReflectTheCurrentlyFreeBudget() {
        val smallFreeBudget = 8L * GeometryIndexBudget.MIB
        val largeFreeBudget = 48L * GeometryIndexBudget.MIB
        val small = GeometryIndexBudget.buildLimits(smallFreeBudget)
        val large = GeometryIndexBudget.buildLimits(largeFreeBudget)

        assertTrue(small.first > 0 && small.second > 0)
        assertTrue(large.first > small.first)
        assertTrue(large.second > small.second)
        assertTrue(small.first < ModelGeometryAvailability.MAX_VERTICES)
        assertTrue(small.second < ModelGeometryAvailability.MAX_TRIANGLES)
        assertTrue(GeometryIndexBudget.buildEstimate(small.first, small.second) <= smallFreeBudget)
        assertTrue(GeometryIndexBudget.buildEstimate(large.first, large.second) <= largeFreeBudget)
    }
}
