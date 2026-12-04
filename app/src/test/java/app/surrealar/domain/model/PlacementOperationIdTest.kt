package app.surrealar.domain.model

import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

class PlacementOperationIdTest {
    @Test fun newOperationCannotBeRebound() {
        val old=UUID.randomUUID().toString()
        val current=UUID.randomUUID().toString()
        val operation=PlacementOperationId.create(old)
        assertEquals(old,PlacementOperationId.generationOf(operation))
        PlacementOperationId.requireBound(operation,old)
        assertTrue(runCatching { PlacementOperationId.requireBound(operation,current) }.isFailure)
    }
    @Test fun legacyUuidIsReadableButCannotCommit() {
        val legacy=UUID.randomUUID().toString()
        assertTrue(PlacementOperationId.isReadable(legacy))
        assertNull(PlacementOperationId.generationOf(legacy))
        assertTrue(runCatching { PlacementOperationId.requireBound(legacy,legacy) }.isFailure)
        assertFalse(PlacementOperationId.isReadable("../"+legacy))
    }
}
