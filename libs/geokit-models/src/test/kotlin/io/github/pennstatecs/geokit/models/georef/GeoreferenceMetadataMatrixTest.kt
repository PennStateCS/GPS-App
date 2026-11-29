package io.github.pennstatecs.geokit.models.georef

import io.github.pennstatecs.geokit.models.glb.GlbContainer
import io.github.pennstatecs.geokit.models.gltf.GlbMeshWriter
import io.github.pennstatecs.geokit.models.mesh.MeshPoint
import io.github.pennstatecs.geokit.models.mesh.TriangleMesh
import io.github.pennstatecs.geokit.projection.SpcsZones
import io.github.pennstatecs.geokit.projection.Utm
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.security.MessageDigest

/** CRS declaration, mapper domain and provenance matrix (§8, §11): every invalid case fails closed. */
class GeoreferenceMetadataMatrixTest {
    private fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }
    private fun ref(kind: ModelCoordinateKind = ModelCoordinateKind.UTM, frame: String = "wgs84", epoch: Double? = 2026.0, h: Double = 1.0, v: Double = 1.0,
                    height: ModelHeightReference = ModelHeightReference.ELLIPSOIDAL, datum: String? = null, zone: Int? = 18, hemi: Char? = 'N', epsg: Int? = null) =
        ModelCoordinateReference(kind, frame, epoch, h, v, height, datum, zone, hemi, epsg)
    private val origin = ModelEnuOrigin(41.0, -75.0, 100.0, "wgs84", 2026.0)
    private fun bad(block: () -> Unit) = assertThrows(IllegalArgumentException::class.java) { block() }

    @Test fun `coordinate references reject invalid zones, frames, units and height references`() {
        bad { ref(zone = 61) }; bad { ref(zone = 0) }; bad { ref(hemi = 'X') }; bad { ref(zone = null) }
        bad { ref(frame = "nad83-2011") }                                          // UTM is defined on WGS84 here
        bad { ref(frame = "unknown-frame") }
        bad { ref(h = 0.0) }; bad { ref(v = -1.0) }; bad { ref(h = Double.NaN) }; bad { ref(epoch = Double.POSITIVE_INFINITY) }
        bad { ref(kind = ModelCoordinateKind.STATE_PLANE_83, frame = "nad83-2011", zone = null, hemi = null, epsg = 32128) }   // NAD83 (1986) code
        bad { ref(kind = ModelCoordinateKind.STATE_PLANE_83, frame = "wgs84", zone = null, hemi = null, epsg = 6562) }
        bad { ref(kind = ModelCoordinateKind.GEOGRAPHIC, zone = null, hemi = null, h = 0.3048) }        // degrees are not scaled
        bad { ref(kind = ModelCoordinateKind.ECEF, zone = null, hemi = null, height = ModelHeightReference.ORTHOMETRIC, datum = "NAVD88") }
        bad { ref(kind = ModelCoordinateKind.ECEF, zone = null, hemi = null, h = 1.0, v = 0.3048) }
        bad { ref(height = ModelHeightReference.ORTHOMETRIC, datum = null) }
        bad { ref(height = ModelHeightReference.ELLIPSOIDAL, datum = "NAVD88") }
        bad { ref(kind = ModelCoordinateKind.GEOGRAPHIC, zone = 18, hemi = 'N') }
    }

    @Test fun `mapper rejects unknown heights, missing geoid, unsupported inverses and out-of-domain points`() {
        bad { ModelCoordinateMapper(ref(height = ModelHeightReference.UNKNOWN), origin, null) }
        bad { ModelCoordinateMapper(ref(height = ModelHeightReference.ORTHOMETRIC, datum = "NAVD88"), origin, null) }   // geoid required
        bad { ModelCoordinateMapper(ref(), origin, { _, _ -> 1.0 }) }                                                   // ellipsoidal + geoid
        bad { ModelCoordinateMapper(ref(), ModelEnuOrigin(41.0, -75.0, 100.0, "wgs84", 2025.0), null) }                 // epoch mismatch
        val hom = SpcsZones.all.first { it.projection !is io.github.pennstatecs.geokit.projection.Lcc2 && it.projection !is io.github.pennstatecs.geokit.projection.Tm }
        bad { ModelCoordinateMapper(ref(kind = ModelCoordinateKind.STATE_PLANE_83, frame = "nad83-2011", zone = null, hemi = null, epsg = hom.epsg),
            ModelEnuOrigin(57.0, -134.0, 0.0, "nad83-2011", 2026.0), null) }
        val m = ModelCoordinateMapper(ref(), origin, null)
        val p = Utm.projection(18, 'N').forward(41.0, -75.0)
        assertTrue(m.toEnu(MeshPoint(p.first, p.second, 100.0)).norm() < 1e-6)
        bad { m.toEnu(MeshPoint(p.first + 900_000.0, p.second, 100.0)) }                 // outside the declared zone
        bad { m.toEnu(MeshPoint(Double.NaN, p.second, 100.0)) }
        // Orthometric heights become ellipsoidal through the caller's undulation: H + N.
        val ortho = ModelCoordinateMapper(ref(height = ModelHeightReference.ORTHOMETRIC, datum = "NAVD88"), origin) { _, _ -> -33.5 }
        assertEquals(0.0, (ortho.toEnu(MeshPoint(p.first, p.second, 133.5)) - m.toEnu(MeshPoint(p.first, p.second, 100.0))).norm(), 1e-6)
        val missing = ModelCoordinateMapper(ref(height = ModelHeightReference.ORTHOMETRIC, datum = "NAVD88"), origin) { _, _ -> null }
        bad { missing.toEnu(MeshPoint(p.first, p.second, 100.0)) }
        // State Plane area-of-use envelope.
        val pa = ModelCoordinateMapper(ref(kind = ModelCoordinateKind.STATE_PLANE_83, frame = "nad83-2011", zone = null, hemi = null, epsg = 6562),
            ModelEnuOrigin(41.5, -77.5, 0.0, "nad83-2011", 2026.0), null)
        val inside = SpcsZones.byEpsg(6562)!!.projection.forward(41.5, -77.5)
        assertTrue(pa.toEnu(MeshPoint(inside.first, inside.second, 0.0)).norm() < 1e-6)
        bad { pa.toEnu(MeshPoint(inside.first, inside.second - 400_000.0, 0.0)) }
    }

    @Test fun `declaration codec is strict about versions, types and fields`() {
        val good = ModelGeoreferenceCodec.encode(ModelGeoreferenceMetadata(ref(), origin, null, null, "EAST_NORTH_HEIGHT", "WEST_UP_NORTH", null))
        assertEquals(good, ModelGeoreferenceCodec.encode(ModelGeoreferenceCodec.decode(good)))
        fun mutate(f: (JSONObject) -> Unit) = JSONObject(good).also(f).toString()
        for (text in listOf(
            mutate { it.put("version", 2) }, mutate { it.remove("origin") }, mutate { it.getJSONObject("reference").put("utmZone", "18") },
            mutate { it.getJSONObject("reference").put("frameId", "nope") }, mutate { it.getJSONObject("origin").put("latitudeDeg", 95.0) },
            mutate { it.put("outputAxes", "NORTH_EAST_DOWN") }, mutate { it.put("sourceSha256", "XYZ") },
            mutate { it.getJSONObject("reference").put("horizontalMetresPerUnit", 0) }, mutate { it.getJSONObject("reference").put("epochYear", "2026") },
            "not json", "x".repeat(70_000),
        )) bad { ModelGeoreferenceCodec.decode(text) }
    }

    private fun temp(bytes: ByteArray) = File.createTempFile("geokit", ".glb").also { it.writeBytes(bytes); it.deleteOnExit() }
    private fun utmMesh(): ByteArray {
        val pr = Utm.projection(18, 'N')
        val pts = listOf(41.0 to -75.0, 41.0 to -74.9999, 41.0001 to -75.0).map { pr.forward(it.first, it.second) }
        return GlbMeshWriter.write(TriangleMesh(pts.flatMap { listOf(it.first, it.second, 100.0) }.toDoubleArray(), intArrayOf(0, 1, 2)), 1.0, 1000)
    }

    @Test fun `declarations - absent, embedded, sidecar, conflicting, wrong fingerprint and malformed`() {
        val bytes = utmMesh(); val file = temp(bytes)
        assertTrue(ModelDeclarationReader.read(file, null) is ModelDeclaration.Absent)
        val meta = ModelGeoreferenceMetadata(ref(), origin, null, null, "EAST_NORTH_HEIGHT", "WEST_UP_NORTH", sha(bytes))
        val sidecar = File.createTempFile("geokit", ".json").also { it.writeText(ModelGeoreferenceCodec.encode(meta)); it.deleteOnExit() }
        assertTrue(ModelDeclarationReader.read(file, sidecar) is ModelDeclaration.Declared)
        val wrong = File.createTempFile("geokit", ".json").also { it.writeText(ModelGeoreferenceCodec.encode(ModelGeoreferenceMetadata(ref(), origin, null, null, "EAST_NORTH_HEIGHT", "WEST_UP_NORTH", "0".repeat(64)))); it.deleteOnExit() }
        assertTrue(ModelDeclarationReader.read(file, wrong) is ModelDeclaration.Rejected)
        val unbound = File.createTempFile("geokit", ".json").also { it.writeText(ModelGeoreferenceCodec.encode(ModelGeoreferenceMetadata(ref(), origin, null, null, "EAST_NORTH_HEIGHT", "WEST_UP_NORTH", null))); it.deleteOnExit() }
        assertTrue("sidecar must bind the bytes", ModelDeclarationReader.read(file, unbound) is ModelDeclaration.Rejected)
        val malformed = File.createTempFile("geokit", ".json").also { it.writeText("{"); it.deleteOnExit() }
        assertTrue("malformed is never absent", ModelDeclarationReader.read(file, malformed) is ModelDeclaration.Rejected)
        // Embedded declaration (no hash allowed) + a sidecar = conflicting.
        val glb = GlbContainer.parse(bytes)!!
        val j = JSONObject(glb.text(glb.json!!)); j.getJSONObject("asset").put("extras", JSONObject().put(ModelDeclarationReader.EMBEDDED_KEY,
            JSONObject(ModelGeoreferenceCodec.encode(ModelGeoreferenceMetadata(ref(), origin, null, null, "EAST_NORTH_HEIGHT", "WEST_UP_NORTH", null)))))
        val embedded = temp(glb.rewriteJson(j.toString().toByteArray()))
        assertTrue(ModelDeclarationReader.read(embedded, null) is ModelDeclaration.Declared)
        assertTrue(ModelDeclarationReader.read(embedded, sidecar) is ModelDeclaration.Rejected)
        assertTrue(ModelDeclarationReader.read(temp(bytes.copyOf(bytes.size - 8)), null) is ModelDeclaration.Rejected)
    }

    @Test fun `prepared provenance v1 and v2 is recovered and repeated preparation is refused`() {
        val bytes = utmMesh()
        val meta = ModelGeoreferenceMetadata(ref(), origin, null, null, "EAST_NORTH_HEIGHT", "WEST_UP_NORTH", sha(bytes))
        val v1 = ExplicitGlbPreparation.prepare(bytes, meta, null, 1000.0, 0.001)
        val r1 = PreparedReferenceReader.read(temp(v1))!!
        assertEquals(sha(bytes), r1.sourceSha256); assertNull(r1.transformationDescription); assertEquals("wgs84", r1.targetOrigin.frameId)
        assertNull(PreparedReferenceReader.read(temp(bytes)))
        // Repeats: explicit, legacy and declaration readers all refuse a prepared file.
        bad { ExplicitGlbPreparation.prepare(v1, meta, null, 1000.0, 0.001) }
        assertTrue(GlbGeoreferenceReprojector.reproject(v1) is GlbGeoreferenceReprojector.Result.NotGeoreferenced)
        assertTrue(ModelDeclarationReader.read(temp(v1), null) is ModelDeclaration.Rejected)
        // v2 (cross-frame) records the target origin, transformation and status.
        val gmeta = ModelGeoreferenceMetadata(ModelCoordinateReference(ModelCoordinateKind.GEOGRAPHIC, "itrf2014", 2026.0, 1.0, 1.0,
            ModelHeightReference.ELLIPSOIDAL, null, null, null, null), ModelEnuOrigin(41.0, -75.0, 100.0, "itrf2014", 2026.0), null, null,
            "LONGITUDE_LATITUDE_HEIGHT", "WEST_UP_NORTH", null)
        val src = GlbMeshWriter.write(TriangleMesh(doubleArrayOf(-75.0, 41.0, 100.0, -74.9999, 41.0, 100.0, -75.0, 41.0001, 100.0), intArrayOf(0, 1, 2)), 1.0, 1000)
        val bound = ModelGeoreferenceMetadata(gmeta.reference, gmeta.origin, null, null, gmeta.sourceAxes, gmeta.outputAxes, sha(src))
        val v2 = ExplicitGlbPreparation.prepareInFrame(src, bound, null, "nad83-2011", 2026.0, 1000.0, 0.001)
        val r2 = PreparedReferenceReader.read(temp(v2))!!
        assertEquals("nad83-2011", r2.targetOrigin.frameId); assertNotNull(r2.transformationDescription)
        // Tampered provenance throws, never reads as absent.
        val g = GlbContainer.parse(v2)!!; val j = JSONObject(g.text(g.json!!))
        j.getJSONObject("asset").getJSONObject("extras").getJSONObject(ExplicitGlbPreparation.PREPARED_KEY).put("status", "VERIFIED_BETA")
        assertThrows(Exception::class.java) { PreparedReferenceReader.read(temp(g.rewriteJson(j.toString().toByteArray()))) }
        j.getJSONObject("asset").getJSONObject("extras").getJSONObject(ExplicitGlbPreparation.PREPARED_KEY).put("status", "VERIFIED_LEGACY").put("version", 3)
        assertThrows(Exception::class.java) { PreparedReferenceReader.read(temp(g.rewriteJson(j.toString().toByteArray()))) }
    }
}
