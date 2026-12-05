package app.surrealar.data.repository.mapper

import app.surrealar.domain.model.Coordinate
import io.github.pennstatecs.geokit.gnss.model.Provider
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Guards the provider round-trip so external-GNSS captures don't degrade on save/load.
 * Regression: RS2_EXTERNAL previously collapsed to RS2_TCP.
 */
class ProviderMappingTest {

    private fun coord(provider: String) = Coordinate(
        id = "1", name = "P", latitude = 41.0, longitude = -75.0, altitude = 0.0,
        timestamp = 0L, icon = "", color = 0, provider = provider
    )

    private fun roundTripProvider(domainProvider: String): Provider =
        coord(domainProvider).toEntity().provider

    @Test
    fun rs2External_survivesRoundTrip() {
        assertEquals(Provider.EXTERNAL_TCP, roundTripProvider("rs2-external"))
    }

    @Test
    fun rs2Tcp_andBt_mapDistinctly() {
        assertEquals(Provider.EXTERNAL_TCP, roundTripProvider("rs2-tcp"))
        assertEquals(Provider.EXTERNAL_BT, roundTripProvider("rs2-bt"))
    }

    @Test
    fun internal_mapsToInternal() {
        assertEquals(Provider.INTERNAL, roundTripProvider("fused"))
    }

    @Test
    fun fullRoundTrip_entityToDomainToEntity_isStable() {
        for (p in listOf("rs2-external", "rs2-tcp", "rs2-bt", "fused")) {
            val once = coord(p).toEntity()
            val twice = once.toDomain().toEntity()
            assertEquals("provider should be stable for $p", once.provider, twice.provider)
        }
    }

    @Test
    fun newFields_roundTripThroughMapper() {
        val c = coord("fused").copy(
            modelId = "m1", iconKey = null, renderEnabled = false,
            createdAt = 111L, updatedAt = 222L, modelVerticalOffsetM = 1.5,
            // Canonical placement columns (DB v19): a 45° yaw, scale 2.5, EUS east translation.
            modelQuatW = 0.9238795325112867, modelQuatX = 0.0, modelQuatY = 0.3826834323650898, modelQuatZ = 0.0,
            modelAdjScale = 2.5, modelAdjEusXM = 1.25, modelAdjEusYM = 0.0, modelAdjEusZM = 0.0,
        )
        val back = c.toEntity().toDomain()
        assertEquals("m1", back.modelId)
        assertEquals(false, back.renderEnabled)
        assertEquals(111L, back.createdAt)
        assertEquals(222L, back.updatedAt)
        assertEquals(2.5, back.modelAdjScale!!, 1e-9)
        assertEquals(0.9238795325112867, back.modelQuatW!!, 1e-12)
        assertEquals(0.3826834323650898, back.modelQuatY!!, 1e-12)
        assertEquals(1.25, back.modelAdjEusXM!!, 1e-9)
        assertEquals(1.5, back.modelVerticalOffsetM!!, 1e-9)
    }

    /**
     * One shared parser backs both readers, but they are not interchangeable. The Room column held
     * the enum `name` ("EXTERNAL_TCP") while the domain token held the lowercase hyphenated form
     * ("external-tcp"), so a few spellings only ever existed on the column side. Tokens common to
     * both must agree; column-only tokens must stay OTHER on the domain path, because
     * `ProviderTokens.isExternal` feeds CSV export, backups and the coordinate detail UI, and
     * widening it would change how already-captured points are described.
     * ProviderLegacyValuesTest documents the same asymmetry from the other direction.
     */
    @Test fun sharedProviderParserPreservesRoomAndDomainSemantics() {
        for (token in listOf(" RS2_TCP ", "external-bt", "fused", "rs2-external", "garbage")) {
            assertEquals(token, app.surrealar.data.local.db.Converters.toProvider(token), roundTripProvider(token))
        }
        assertEquals(Provider.OTHER, roundTripProvider(""))
        for (token in listOf("external", "external_gnss", "model_embedded")) {
            assertEquals(token, Provider.OTHER, roundTripProvider(token))
            org.junit.Assert.assertNotEquals(token, Provider.OTHER,
                app.surrealar.data.local.db.Converters.toProvider(token))
        }
    }
}
