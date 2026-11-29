package io.github.pennstatecs.geokit.models.georef

import io.github.pennstatecs.geokit.models.glb.GlbContainer
import io.github.pennstatecs.geokit.models.gltf.GlbMeshWriter
import io.github.pennstatecs.geokit.models.mesh.TriangleMesh
import io.github.pennstatecs.geokit.projection.Utm
import io.github.pennstatecs.geokit.status.ProductStatus
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.security.MessageDigest

/** Prepared-model placement compatibility (target frame / epoch) and complete, strict provenance recovery. */
class PreparedProvenanceTest {
    private fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }
    private fun temp(b: ByteArray) = File.createTempFile("prov", ".glb").also { it.writeBytes(b); it.deleteOnExit() }
    private fun read(b: ByteArray) = PreparedReferenceReader.read(temp(b))!!

    private fun geo(frame: String, epoch: Double?, axes: String = "WEST_UP_NORTH", height: ModelHeightReference = ModelHeightReference.ELLIPSOIDAL,
                    datum: String? = null, geoid: String? = null, geoidVersion: String? = null, bytes: ByteArray) =
        ModelGeoreferenceMetadata(ModelCoordinateReference(ModelCoordinateKind.GEOGRAPHIC, frame, epoch, 1.0, 1.0, height, datum, null, null, null),
            ModelEnuOrigin(41.0, -75.0, 100.0, frame, epoch), geoid, geoidVersion, "LONGITUDE_LATITUDE_HEIGHT", axes, sha(bytes))

    private val tri = GlbMeshWriter.write(TriangleMesh(doubleArrayOf(-75.0, 41.0, 100.0, -74.9999, 41.0, 101.0, -75.0, 41.0001, 99.0), intArrayOf(0, 1, 2)), 1.0, 1000)
    private fun sameFrame(frame: String, epoch: Double? = 2026.0, axes: String = "WEST_UP_NORTH") =
        ExplicitGlbPreparation.prepare(tri, geo(frame, epoch, axes, bytes = tri), null, 2000.0, 0.01)
    private val crossFrame by lazy { ExplicitGlbPreparation.prepareInFrame(tri, geo("itrf2014", 2026.0, bytes = tri), null, "nad83-2011", 2026.0, 2000.0, 0.01) }

    // ---------------------------------------------------------------- Priority 3: placement compatibility

    @Test fun `1 same-frame preparation is compatible with its frame and epoch`() {
        val utm = Utm.projection(18, 'N'); val p = listOf(41.0 to -75.0, 41.0 to -74.9999, 41.0001 to -75.0).map { utm.forward(it.first, it.second) }
        val mesh = GlbMeshWriter.write(TriangleMesh(p.flatMap { listOf(it.first, it.second, 100.0) }.toDoubleArray(), intArrayOf(0, 1, 2)), 1.0, 1000)
        val meta = ModelGeoreferenceMetadata(ModelCoordinateReference(ModelCoordinateKind.UTM, "wgs84", 2026.0, 1.0, 1.0, ModelHeightReference.ELLIPSOIDAL,
            null, 18, 'N', null), ModelEnuOrigin(41.0, -75.0, 100.0, "wgs84", 2026.0), null, null, "EAST_NORTH_HEIGHT", "WEST_UP_NORTH", sha(mesh))
        assertTrue(read(ExplicitGlbPreparation.prepare(mesh, meta, null, 2000.0, 0.01)).placementCompatible("wgs84", 2026.0))
    }

    @Test fun `2 and 3 cross-frame preparation is compatible with the TARGET frame only`() {
        val r = read(crossFrame)
        assertTrue(r.placementCompatible("nad83-2011", 2026.0))
        assertFalse("source frame only", r.placementCompatible("itrf2014", 2026.0))
        // The source-declaration check answers a different question (and would say yes here).
        assertTrue(ExplicitGlbPreparation.placementCompatible(r.metadata, "itrf2014", 2026.0))
    }

    @Test fun `4 to 7 epochs and axes`() {
        val r = read(crossFrame)
        assertFalse("wrong epoch", r.placementCompatible("nad83-2011", 2025.0))
        assertFalse("unknown requested epoch", r.placementCompatible("nad83-2011", null))
        assertFalse("non-finite requested epoch", r.placementCompatible("nad83-2011", Double.NaN))
        val unknownEpoch = read(sameFrame("wgs84", epoch = null))
        assertNull(unknownEpoch.epochYear)
        assertFalse("unknown prepared epoch", unknownEpoch.placementCompatible("wgs84", 2026.0))
        assertFalse("unknown both", unknownEpoch.placementCompatible("wgs84", null))
        assertFalse("output axes not the renderer's", read(sameFrame("wgs84", axes = "ENU")).placementCompatible("wgs84", 2026.0))
        assertFalse(read(sameFrame("wgs84", axes = "EAST_UP_SOUTH")).placementCompatible("wgs84", 2026.0))
    }

    @Test fun `8 unsupported frame identifiers`() {
        val r = read(crossFrame)
        for (f in listOf("bogus", "", "NAD83-2011", "natrf2022", "itrf2020", "wgs84")) assertFalse(f, r.placementCompatible(f, 2026.0))
    }

    @Test fun `9 only the declared labelling alias is equivalent`() {
        val alias = read(sameFrame("wgs84-as-itrf2014"))
        assertTrue(alias.placementCompatible("wgs84-as-itrf2014", 2026.0))
        assertTrue("same ITRF2014 coordinate numbers", alias.placementCompatible("itrf2014", 2026.0))
        assertFalse("ensemble WGS 84 is not ITRF2014", alias.placementCompatible("wgs84", 2026.0))
        assertFalse(alias.placementCompatible("wgs84-g2139", 2026.0))
        assertFalse(alias.placementCompatible("itrf2014", 2025.0))
        val itrf = read(sameFrame("itrf2014"))
        assertTrue(itrf.placementCompatible("wgs84-as-itrf2014", 2026.0))
        assertFalse(itrf.placementCompatible("wgs84", 2026.0))
        assertFalse("wgs84 prepared is not ITRF", read(sameFrame("wgs84")).placementCompatible("itrf2014", 2026.0))
    }

    // ---------------------------------------------------------------- Priority 4: provenance recovery

    @Test fun `version 1 recovers every recorded field and nothing invented`() {
        val bytes = tri
        val meta = geo("wgs84", 2026.0, height = ModelHeightReference.ORTHOMETRIC, datum = "NAVD88", geoid = "GEOID18", geoidVersion = "2019-03", bytes = bytes)
        val r = read(ExplicitGlbPreparation.prepare(bytes, meta, { _, _ -> -33.0 }, 2000.0, 0.01))
        assertEquals(1, r.schemaVersion); assertEquals(PreparationOperation.SAME_FRAME_VERTEX_REPROJECTION, r.operation)
        assertEquals(ModelGeoreferenceCodec.encode(meta), ModelGeoreferenceCodec.encode(r.metadata))
        assertEquals(sha(bytes), r.sourceSha256); assertEquals(2000.0, r.maxRadiusM, 0.0); assertEquals(0.01, r.maxRoundingM, 0.0)
        assertEquals("wgs84", r.sourceFrameId); assertEquals("wgs84", r.targetFrameId); assertEquals(2026.0, r.epochYear!!, 0.0)
        assertEquals(41.0, r.sourceOrigin.latitudeDeg, 0.0); assertEquals(r.sourceOrigin.latitudeDeg, r.targetOrigin.latitudeDeg, 0.0)
        assertEquals("LONGITUDE_LATITUDE_HEIGHT", r.sourceAxes); assertEquals("WEST_UP_NORTH", r.outputAxes)
        assertEquals(ModelHeightReference.ORTHOMETRIC, r.heightReference); assertEquals("NAVD88", r.verticalDatum)
        assertEquals("GEOID18", r.geoidModelId); assertEquals("2019-03", r.geoidDataVersion)
        assertFalse(r.referenceAssumed)
        assertNull(r.transformationDescription); assertNull(r.transformationStatus); assertNull(r.transformationDatasetVersions)
        assertTrue(r.matchesCurrentRegistry())
    }

    @Test fun `version 2 recovers the transformation, status, datasets and target origin`() {
        val r = read(crossFrame)
        assertEquals(2, r.schemaVersion); assertEquals(PreparationOperation.CROSS_FRAME_VERTEX_REPROJECTION, r.operation)
        assertEquals("itrf2014", r.sourceFrameId); assertEquals("nad83-2011", r.targetFrameId); assertEquals(2026.0, r.epochYear!!, 0.0)
        assertEquals(ProductStatus.VERIFIED_LEGACY, r.transformationStatus)
        assertTrue(r.transformationDescription!!.isNotBlank()); assertNotNull(r.transformationDatasetVersions)
        assertTrue(r.targetOrigin.latitudeDeg != r.sourceOrigin.latitudeDeg || r.targetOrigin.longitudeDeg != r.sourceOrigin.longitudeDeg)
        assertTrue(r.matchesCurrentRegistry())
    }

    private fun mutated(base: ByteArray, edit: (JSONObject, JSONObject) -> Unit): ByteArray {
        val c = GlbContainer.parse(base)!!; val j = JSONObject(c.text(c.json!!))
        val extras = j.getJSONObject("asset").getJSONObject("extras")
        edit(extras, extras.getJSONObject(ExplicitGlbPreparation.PREPARED_KEY))
        return c.rewriteJson(j.toString().toByteArray())
    }

    @Test fun `version 2 without dataset versions (older writer) reads them as absent`() {
        val r = read(mutated(crossFrame) { _, p -> p.remove("datasetVersions") })
        assertNull(r.transformationDatasetVersions); assertTrue(r.matchesCurrentRegistry())
    }

    @Test fun `a recorded transformation the registry no longer offers is detected`() {
        assertFalse(read(mutated(crossFrame) { _, p -> p.put("transformation", "something else") }).matchesCurrentRegistry())
    }

    @Test fun `malformed, inconsistent and conflicting provenance throws IllegalArgumentException`() {
        val v1 = sameFrame("wgs84")
        val cases: List<Pair<String, ByteArray>> = listOf(
            "version 3" to mutated(crossFrame) { _, p -> p.put("version", 3) },
            "version string" to mutated(crossFrame) { _, p -> p.put("version", "2") },
            "version 1.5" to mutated(crossFrame) { _, p -> p.put("version", 1.5) },
            "unknown field" to mutated(crossFrame) { _, p -> p.put("extra", 1) },
            "v1 with v2 field" to mutated(v1) { _, p -> p.put("transformation", "x") },
            "v1 with target origin" to mutated(v1) { _, p -> p.put("targetOrigin", JSONObject()) },
            "operation mismatch" to mutated(crossFrame) { _, p -> p.put("operation", "same-frame-vertex-reprojection") },
            "unknown operation" to mutated(v1) { _, p -> p.put("operation", "magic") },
            "beta status" to mutated(crossFrame) { _, p -> p.put("status", "VERIFIED_BETA") },
            "status type" to mutated(crossFrame) { _, p -> p.put("status", 5) },
            "blank transformation" to mutated(crossFrame) { _, p -> p.put("transformation", " ") },
            "dataset type" to mutated(crossFrame) { _, p -> p.put("datasetVersions", "x") },
            "dataset element type" to mutated(crossFrame) { _, p -> p.put("datasetVersions", JSONArray().put(1)) },
            "target epoch mismatch" to mutated(crossFrame) { _, p -> p.getJSONObject("targetOrigin").put("epochYear", 2025.0) },
            "target epoch missing" to mutated(crossFrame) { _, p -> p.getJSONObject("targetOrigin").remove("epochYear") },
            "target same frame" to mutated(crossFrame) { _, p -> p.getJSONObject("targetOrigin").put("frameId", "itrf2014") },
            "target unknown frame" to mutated(crossFrame) { _, p -> p.getJSONObject("targetOrigin").put("frameId", "bogus") },
            "target latitude" to mutated(crossFrame) { _, p -> p.getJSONObject("targetOrigin").put("latitudeDeg", 95.0) },
            "target extra field" to mutated(crossFrame) { _, p -> p.getJSONObject("targetOrigin").put("x", 1) },
            "target not object" to mutated(crossFrame) { _, p -> p.put("targetOrigin", "here") },
            "radius zero" to mutated(v1) { _, p -> p.put("maxRadiusM", 0) },
            "rounding negative" to mutated(v1) { _, p -> p.put("maxRoundingM", -0.1) },
            "radius string" to mutated(v1) { _, p -> p.put("maxRadiusM", "1") },
            "reference assumed" to mutated(v1) { _, p -> p.put("referenceAssumed", true) },
            "assumed type" to mutated(v1) { _, p -> p.put("referenceAssumed", "false") },
            "fingerprint case" to mutated(v1) { _, p -> p.put("sourceSha256", sha(tri).uppercase()) },
            "fingerprint short" to mutated(v1) { _, p -> p.put("sourceSha256", "ab") },
            "fingerprint disagrees" to mutated(v1) { _, p -> p.put("sourceSha256", "0".repeat(64)) },
            "declaration not object" to mutated(v1) { _, p -> p.put("declaration", "x") },
            "declaration missing" to mutated(v1) { _, p -> p.remove("declaration") },
            "declaration malformed" to mutated(v1) { _, p -> p.getJSONObject("declaration").put("version", 2) },
            "provenance not object" to mutated(v1) { e, _ -> e.put(ExplicitGlbPreparation.PREPARED_KEY, "x") },
            "conflicting embedded declaration" to mutated(v1) { e, p -> e.put(ModelDeclarationReader.EMBEDDED_KEY, p.getJSONObject("declaration")) },
            "conflicting legacy marker" to mutated(v1) { e, _ -> e.put(GlbGeoreferenceReprojector.REPROJECTION_MARKER_KEY, GlbGeoreferenceReprojector.REPROJECTION_MARKER_VALUE) },
            "duplicate provenance key" to GlbContainer.parse(v1)!!.let { c ->
                val t = c.text(c.json!!).trimEnd(' ', '\u0000')
                c.rewriteJson(t.replace("\"${ExplicitGlbPreparation.PREPARED_KEY}\":", "\"${ExplicitGlbPreparation.PREPARED_KEY}\":{},\"${ExplicitGlbPreparation.PREPARED_KEY}\":").toByteArray())
            },
            "truncated file" to v1.copyOf(30),
        )
        for ((label, bytes) in cases) assertThrows(label, IllegalArgumentException::class.java) { PreparedReferenceReader.read(temp(bytes)) }
        assertNull("absent marker", PreparedReferenceReader.read(temp(tri)))
    }
}
