package app.surrealar.gnss.source

import app.surrealar.domain.model.ExternalConnectionType
import app.surrealar.domain.model.LocationSourceType
import app.surrealar.gnss.source.SourceRoutingDecisions.MismatchKind
import app.surrealar.gnss.source.SourceSettings.ProviderChoice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-logic tests for [SourceRoutingDecisions] — the selected-vs-active source routing decisions
 * behind [GnssSourceCoordinator]. These guard against the app silently treating an unconfigured /
 * unavailable external receiver as the active source (a real user-reported `selected=EXTERNAL
 * active=INTERNAL` mismatch).
 */
class SourceRoutingDecisionsTest {

    // ── externalConfigUsable ────────────────────────────────────────────────────────────────────

    @Test fun `external config usable only with non-blank host and non-null port`() {
        assertTrue(SourceRoutingDecisions.externalConfigUsable("192.168.2.174", 9001))
        assertFalse("null host", SourceRoutingDecisions.externalConfigUsable(null, 9001))
        assertFalse("blank host", SourceRoutingDecisions.externalConfigUsable("   ", 9001))
        assertFalse("null port", SourceRoutingDecisions.externalConfigUsable("192.168.2.174", null))
        assertFalse("both missing", SourceRoutingDecisions.externalConfigUsable(null, null))
    }

    // ── externalBtConfigUsable ──────────────────────────────────────────────────────────────────

    @Test fun `bt config usable only with a non-blank address`() {
        assertTrue(SourceRoutingDecisions.externalBtConfigUsable("AA:BB:CC:DD:EE:FF"))
        assertFalse("null address", SourceRoutingDecisions.externalBtConfigUsable(null))
        assertFalse("blank address", SourceRoutingDecisions.externalBtConfigUsable("   "))
    }

    @Test fun `externalConfigUsableFor dispatches on transport`() {
        assertTrue(
            "TCP uses host+port",
            SourceRoutingDecisions.externalConfigUsableFor(ExternalConnectionType.TCP, "10.0.0.5", 9001, null)
        )
        assertFalse(
            "TCP ignores a BT address",
            SourceRoutingDecisions.externalConfigUsableFor(ExternalConnectionType.TCP, null, null, "AA:BB:CC:DD:EE:FF")
        )
        assertTrue(
            "BT uses the address",
            SourceRoutingDecisions.externalConfigUsableFor(ExternalConnectionType.BT, null, null, "AA:BB:CC:DD:EE:FF")
        )
        assertFalse(
            "BT ignores a TCP host+port",
            SourceRoutingDecisions.externalConfigUsableFor(ExternalConnectionType.BT, "10.0.0.5", 9001, null)
        )
    }

    // ── resolveStartupProvider ──────────────────────────────────────────────────────────────────

    private fun resolve(
        selected: LocationSourceType,
        connType: ExternalConnectionType = ExternalConnectionType.TCP,
        host: String? = null,
        port: Int? = null,
        btAddress: String? = null,
    ) = SourceRoutingDecisions.resolveStartupProvider(selected, connType, host, port, btAddress)

    @Test fun `internal selected resolves to internal`() {
        val r = resolve(LocationSourceType.INTERNAL)
        assertEquals(ProviderChoice.INTERNAL, r.provider)
        assertEquals("startup-restore-internal", r.reason)
    }

    @Test fun `simulator selected resolves to internal (not external)`() {
        val r = resolve(LocationSourceType.SIMULATOR, host = "h", port = 9001)
        assertEquals(ProviderChoice.INTERNAL, r.provider)
        assertEquals("startup-restore-internal", r.reason)
    }

    @Test fun `external TCP selected with valid config resolves to external TCP`() {
        val r = resolve(LocationSourceType.EXTERNAL, ExternalConnectionType.TCP, host = "10.0.0.5", port = 9000)
        assertEquals(ProviderChoice.EXTERNAL_TCP, r.provider)
        assertEquals("startup-restore", r.reason)
    }

    @Test fun `external TCP selected but unconfigured resolves to internal with no-host reason`() {
        listOf(
            resolve(LocationSourceType.EXTERNAL, ExternalConnectionType.TCP, host = null, port = 9001),
            resolve(LocationSourceType.EXTERNAL, ExternalConnectionType.TCP, host = "  ", port = 9001),
            resolve(LocationSourceType.EXTERNAL, ExternalConnectionType.TCP, host = "10.0.0.5", port = null),
        ).forEach {
            assertEquals(ProviderChoice.INTERNAL, it.provider)   // never pretends external is active
            assertEquals("startup-restore-no-host", it.reason)
        }
    }

    @Test fun `external BT selected with a saved address resolves to external BT`() {
        val r = resolve(LocationSourceType.EXTERNAL, ExternalConnectionType.BT, btAddress = "AA:BB:CC:DD:EE:FF")
        assertEquals(ProviderChoice.EXTERNAL_BT, r.provider)
        assertEquals("startup-restore-bt", r.reason)
    }

    @Test fun `external BT selected without an address resolves to internal with no-bt-address reason`() {
        listOf(
            resolve(LocationSourceType.EXTERNAL, ExternalConnectionType.BT, btAddress = null),
            resolve(LocationSourceType.EXTERNAL, ExternalConnectionType.BT, btAddress = "   "),
        ).forEach {
            assertEquals(ProviderChoice.INTERNAL, it.provider)   // never substitutes device GNSS silently
            assertEquals("startup-restore-no-bt-address", it.reason)
        }
    }

    @Test fun `external BT selected never falls back to a stale saved TCP endpoint`() {
        // Saved transport is BT but with no BT address, while a stale TCP host/port is still present.
        val r = resolve(
            LocationSourceType.EXTERNAL, ExternalConnectionType.BT,
            host = "10.0.0.5", port = 9001, btAddress = null
        )
        assertEquals("must not resurrect the old TCP endpoint", ProviderChoice.INTERNAL, r.provider)
        assertEquals("startup-restore-no-bt-address", r.reason)
    }

    @Test fun `external BT selected ignores stale TCP config when its address is present`() {
        val r = resolve(
            LocationSourceType.EXTERNAL, ExternalConnectionType.BT,
            host = "10.0.0.5", port = 9001, btAddress = "AA:BB:CC:DD:EE:FF"
        )
        assertEquals(ProviderChoice.EXTERNAL_BT, r.provider)
        assertEquals("startup-restore-bt", r.reason)
    }

    // ── classifySelectedActiveMismatch ──────────────────────────────────────────────────────────

    @Test fun `aligned states are not a mismatch`() {
        val internalOk = SourceRoutingDecisions.classifySelectedActiveMismatch(
            LocationSourceType.INTERNAL, ProviderChoice.INTERNAL, externalConfigured = false)
        assertEquals(MismatchKind.NONE, internalOk.kind)
        assertNull(internalOk.reason)
        assertFalse(internalOk.isMismatch)

        val externalOk = SourceRoutingDecisions.classifySelectedActiveMismatch(
            LocationSourceType.EXTERNAL, ProviderChoice.EXTERNAL_TCP, externalConfigured = true)
        assertFalse(externalOk.isMismatch)
    }

    @Test fun `external selected but internal active with no config reports external_not_configured`() {
        val m = SourceRoutingDecisions.classifySelectedActiveMismatch(
            LocationSourceType.EXTERNAL, ProviderChoice.INTERNAL, externalConfigured = false)
        assertEquals(MismatchKind.EXTERNAL_SELECTED_INTERNAL_ACTIVE, m.kind)
        assertEquals("external_not_configured", m.reason)
        assertTrue(m.isMismatch)
    }

    @Test fun `external selected but internal active with config reports unavailable_or_connecting`() {
        val m = SourceRoutingDecisions.classifySelectedActiveMismatch(
            LocationSourceType.EXTERNAL, ProviderChoice.INTERNAL, externalConfigured = true)
        assertEquals(MismatchKind.EXTERNAL_SELECTED_INTERNAL_ACTIVE, m.kind)
        assertEquals("external_unavailable_or_connecting", m.reason)
    }

    @Test fun `internal selected but external active is flagged`() {
        val m = SourceRoutingDecisions.classifySelectedActiveMismatch(
            LocationSourceType.INTERNAL, ProviderChoice.EXTERNAL_TCP, externalConfigured = true)
        assertEquals(MismatchKind.INTERNAL_SELECTED_EXTERNAL_ACTIVE, m.kind)
        assertEquals("active_external_while_internal_selected", m.reason)
    }

    @Test fun `simulator selected but external active is flagged`() {
        val m = SourceRoutingDecisions.classifySelectedActiveMismatch(
            LocationSourceType.SIMULATOR, ProviderChoice.EXTERNAL_TCP, externalConfigured = true)
        assertEquals(MismatchKind.INTERNAL_SELECTED_EXTERNAL_ACTIVE, m.kind)
        assertEquals("active_external_while_simulator_selected", m.reason)
    }

    @Test fun `internal selected but external bluetooth active is flagged`() {
        val m = SourceRoutingDecisions.classifySelectedActiveMismatch(
            LocationSourceType.INTERNAL, ProviderChoice.EXTERNAL_BT, externalConfigured = true)
        assertEquals(MismatchKind.INTERNAL_SELECTED_EXTERNAL_ACTIVE, m.kind)
        assertEquals("active_external_while_internal_selected", m.reason)
    }
}
