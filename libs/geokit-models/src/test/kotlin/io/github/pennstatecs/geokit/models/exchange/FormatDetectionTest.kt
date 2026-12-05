package io.github.pennstatecs.geokit.models.exchange

import io.github.pennstatecs.geokit.models.generate.MeshGeneration
import io.github.pennstatecs.geokit.models.gltf.GlbMeshWriter
import io.github.pennstatecs.geokit.models.mesh.MeshBox
import io.github.pennstatecs.geokit.models.mesh.MeshPoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class FormatDetectionTest {
    private fun d(bytes: ByteArray, name: String? = null) = FormatDetection.detect(bytes.copyOf(minOf(bytes.size, FormatDetection.SNIFF_BYTES)), bytes.size.toLong(), name)
    private fun d(text: String, name: String? = null) = d(text.toByteArray(), name)

    private fun binaryStl(triangles: Int, header: String): ByteArray {
        val b = ByteBuffer.allocate(84 + 50 * triangles).order(ByteOrder.LITTLE_ENDIAN)
        b.put(header.toByteArray().copyOf(80)); b.putInt(80, triangles)
        return b.array()
    }

    @Test fun recognisesEachFormatBySignatureOrStructure() {
        val glb = GlbMeshWriter.write(MeshGeneration.box(MeshBox(MeshPoint(0.0, 0.0, 0.0), MeshPoint(1.0, 1.0, 1.0))), 1e-6, 1_000_000)
        assertEquals(DetectedFormat.GLB, d(glb).format); assertEquals(DetectionConfidence.CERTAIN, d(glb).confidence)
        // A GLB cut short no longer matches its declared length.
        assertEquals(DetectionConfidence.PROBABLE, d(glb.copyOf(glb.size - 4)).confidence)
        assertEquals(DetectedFormat.LANDXML, d("""<?xml version="1.0"?><!-- c --><LandXML xmlns="http://www.landxml.org/schema/LandXML-1.2"/>""").format)
        assertEquals(DetectedFormat.LANDXML, d("﻿<lx:LandXML xmlns:lx=\"x\"/>").format)
        assertEquals(DetectedFormat.GEOJSON, d("""{ "type" : "FeatureCollection", "features": [] }""").format)
        assertEquals(DetectedFormat.GLTF_JSON, d("""{"asset":{"version":"2.0"},"meshes":[]}""").format)
        assertEquals(DetectedFormat.OBJ, d("# obj\nmtllib a.mtl\nv 0 0 0\nv 1 0 0\nv 0 1 0\nf 1 2 3\n").format)
        assertEquals(DetectedFormat.ASCII_STL, d("solid x\n facet normal 0 0 1\n outer loop\n").format)
        assertEquals(DetectedFormat.PLY, d("ply\nformat ascii 1.0\n").format)
        assertEquals(DetectedFormat.IFC_STEP, d("ISO-10303-21;\nHEADER;\nFILE_SCHEMA(('IFC4X3_ADD2'));\nENDSEC;").format)
        assertEquals(DetectedFormat.UNKNOWN, d("ISO-10303-21;\nHEADER;\nFILE_SCHEMA(('AP214'));").format)
        assertEquals(DetectedFormat.E57, d("ASTM-E57".toByteArray() + ByteArray(40)).format)
        val las = "LASF".toByteArray() + ByteArray(200); assertEquals(DetectedFormat.LAS, d(las).format)
        las[104] = (0x80 or 3).toByte(); assertEquals(DetectedFormat.LAZ, d(las).format)
    }

    @Test fun binaryStlWhoseHeaderSaysSolidIsStillBinary() {
        val stl = binaryStl(3, "solid exported by some CAD tool")
        val r = d(stl, "part.stl")
        assertEquals(DetectedFormat.BINARY_STL, r.format); assertEquals(DetectionConfidence.CERTAIN, r.confidence); assertFalse(r.extensionMismatch)
        // Off-by-one length: not binary STL, and the NUL-filled body is not text either.
        assertEquals(DetectedFormat.UNKNOWN, d(stl + byteArrayOf(0)).format)
    }

    @Test fun contentWinsOverTheExtensionWhichOnlyWarns() {
        val r = d("""{"type":"Point","coordinates":[0,0]}""", "survey.xml")
        assertEquals(DetectedFormat.GEOJSON, r.format); assertTrue(r.extensionMismatch)
        assertFalse(d("""{"type":"Point","coordinates":[0,0]}""", "a.geojson").extensionMismatch)
        assertFalse(d("hello", "a.xml").extensionMismatch)   // unknown content: nothing to contradict
    }

    @Test fun unrecognisedInputIsUnknown() {
        for (t in listOf("", "hello world", "<html><body/></html>", """{"a":1}""", "v1 v2\nnot obj")) assertEquals(t, DetectedFormat.UNKNOWN, d(t).format)
        assertEquals(DetectedFormat.UNKNOWN, d(ByteArray(100) { (it * 37).toByte() }).format)
    }
}
