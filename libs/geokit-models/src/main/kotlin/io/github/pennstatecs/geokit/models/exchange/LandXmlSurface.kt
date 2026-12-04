package io.github.pennstatecs.geokit.models.exchange

import io.github.pennstatecs.geokit.models.mesh.TriangleMesh

/**
 * A LandXML TIN surface (`Surface/Definition[@surfType="TIN"]`) as a [TriangleMesh].
 *
 * Mesh coordinates are (east, north, elevation) in metres: LandXML writes `P` as "N E Z", and the reader swaps to
 * x = east, y = north so the mesh is in the same right-handed frame as every other GeoKit mesh. Faces are oriented
 * counter-clockwise in plan (normals up) whatever the file's winding; [flippedFaceCount] says how many were reversed.
 * [pointIds] gives the file's `P/@id` for each mesh vertex, so results can be reported against the source.
 *
 * Faces marked invisible (`F/@i="1"`, holes and outside-boundary triangles), degenerate faces (a repeated vertex or zero
 * plan area) and duplicate faces are excluded from [mesh] and counted. Coordinates are not reprojected or rebased:
 * values are as written, converted to metres, in the document's coordinate system.
 */
public class LandXmlSurface internal constructor(
    public val name: String,
    public val mesh: TriangleMesh,
    pointIds: IntArray,
    public val validation: TinValidation,
) {
    private val ids = pointIds.copyOf()
    public fun pointIds(): IntArray = ids.copyOf()
    public val flippedFaceCount: Int get() = validation.flippedFaces
}

/**
 * What the reader found and did while building a TIN. Counts refer to the file's faces; [isUsableAsTerrain] is false
 * when the remaining mesh cannot be treated as a single-valued (2.5-D) surface.
 */
public class TinValidation internal constructor(
    public val pointCount: Int,
    public val faceCount: Int,
    public val invisibleFaces: Int,
    public val degenerateFaces: Int,
    public val duplicateFaces: Int,
    public val flippedFaces: Int,
    /** Points that no kept face uses. */
    public val unreferencedPoints: Int,
    /** Edges shared by more than two kept faces. */
    public val nonManifoldEdges: Int,
    /** Edges with only one kept face: the surface boundary (and hole boundaries). */
    public val boundaryEdges: Int,
    /**
     * Interior edges whose two faces lie on the same side of the edge in plan after orientation (a fold): the surface is
     * not single-valued there.
     */
    public val foldedEdges: Int,
    warnings: List<String>,
) {
    public val warnings: List<String> = java.util.Collections.unmodifiableList(ArrayList(warnings))
    public val keptFaces: Int get() = faceCount - invisibleFaces - degenerateFaces - duplicateFaces
    public val isUsableAsTerrain: Boolean get() = nonManifoldEdges == 0 && foldedEdges == 0 && keptFaces > 0
    override fun toString(): String = "TinValidation(points=$pointCount, faces=$faceCount, kept=$keptFaces, invisible=$invisibleFaces, " +
        "degenerate=$degenerateFaces, duplicate=$duplicateFaces, flipped=$flippedFaces, nonManifold=$nonManifoldEdges, folded=$foldedEdges)"
}

internal object LandXmlTin {
    /** Builds one surface; [m] converts file units to metres; [numbers] parses strict decimals. */
    fun read(surface: XmlElement, k: Int, m: Double, numbers: (String, String) -> DoubleArray, warnings: MutableList<String>): LandXmlSurface? {
        val name = surface.attribute("name") ?: "#$k"
        val def = surface.child("Definition") ?: run { warnings += "Surface $name has no Definition; skipped"; return null }
        val type = def.attribute("surfType")
        if (type != null && type != "TIN") { warnings += "Surface $name is surfType=$type; only TIN is supported; skipped"; return null }
        val local = ArrayList<String>()
        val pnts = def.child("Pnts")?.children("P").orEmpty()
        require(pnts.isNotEmpty()) { "Surface $name has no points" }
        val idToIndex = HashMap<Int, Int>(pnts.size * 2)
        val xyz = DoubleArray(pnts.size * 3)
        val ids = IntArray(pnts.size)
        for ((i, p) in pnts.withIndex()) {
            val idText = p.attribute("id") ?: throw IllegalArgumentException("Surface $name: point #$i has no id")
            val id = idText.trim().toIntOrNull()
            require(id != null && id > 0) { "Surface $name: point id \"$idText\" is not a positive integer" }
            require(idToIndex.put(id, i) == null) { "Surface $name: duplicate point id $id" }
            val c = numbers(p.text, "Surface $name point $id")
            require(c.size == 3) { "Surface $name point $id needs N E Z (got ${c.size} values)" }
            xyz[3 * i] = c[1] * m; xyz[3 * i + 1] = c[0] * m; xyz[3 * i + 2] = c[2] * m
            ids[i] = id
        }
        val fs = def.child("Faces")?.children("F").orEmpty()
        require(fs.isNotEmpty()) { "Surface $name has no faces" }
        var invisible = 0; var degenerate = 0; var duplicate = 0; var flipped = 0
        val kept = IntArray(fs.size * 3); var n = 0
        val seen = FaceSet(pnts.size, fs.size)
        for ((j, f) in fs.withIndex()) {
            if (f.attribute("i")?.trim() == "1") { invisible++; continue }
            val v = f.text.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
            require(v.size == 3) { "Surface $name face #$j needs three point ids (got ${v.size})" }
            val idx = IntArray(3) { t ->
                val id = v[t].toIntOrNull() ?: throw IllegalArgumentException("Surface $name face #$j: \"${v[t]}\" is not a point id")
                idToIndex[id] ?: throw IllegalArgumentException("Surface $name face #$j references missing point $id")
            }
            if (idx[0] == idx[1] || idx[1] == idx[2] || idx[0] == idx[2]) { degenerate++; continue }
            val a = idx[0]; val b = idx[1]; val c = idx[2]
            val cross = (xyz[3 * b] - xyz[3 * a]) * (xyz[3 * c + 1] - xyz[3 * a + 1]) - (xyz[3 * b + 1] - xyz[3 * a + 1]) * (xyz[3 * c] - xyz[3 * a])
            // Plan area relative to the edge lengths: below 1e-12 the triangle has no usable plan extent (vertical or sliver).
            val scale = maxOf(sq(xyz, a, b), sq(xyz, b, c), sq(xyz, a, c))
            if (!(kotlin.math.abs(cross) > 1e-12 * scale)) { degenerate++; continue }
            if (!seen.add(a, b, c)) { duplicate++; continue }
            if (cross < 0) { kept[n++] = a; kept[n++] = c; kept[n++] = b; flipped++ } else { kept[n++] = a; kept[n++] = b; kept[n++] = c }
        }
        val faces = kept.copyOf(n)
        val used = BooleanArray(pnts.size); for (x in faces) used[x] = true
        val unreferenced = used.count { !it }
        // Edge usage: key → (count, first face's third vertex side information via directed edge).
        val directed = HashMap<Long, Int>(faces.size * 2)
        val undirected = HashMap<Long, Int>(faces.size * 2)
        for (t in 0 until faces.size / 3) for (e in 0..2) {
            val p = faces[3 * t + e]; val q = faces[3 * t + (e + 1) % 3]
            undirected.merge(edgeKey(minOf(p, q), maxOf(p, q)), 1, Int::plus)
            directed.merge(edgeKey(p, q), 1, Int::plus)
        }
        var nonManifold = 0; var boundary = 0; var folded = 0
        for ((key, count) in undirected) {
            when {
                count > 2 -> nonManifold++
                count == 1 -> boundary++
                else -> {
                    // Both faces counter-clockwise in plan: a consistent pair traverses the edge in opposite directions.
                    val p = (key ushr 32).toInt(); val q = (key and 0xffffffffL).toInt()
                    if ((directed[edgeKey(p, q)] ?: 0) == 2 || (directed[edgeKey(q, p)] ?: 0) == 2) folded++
                }
            }
        }
        if (invisible > 0) local += "Surface $name: $invisible invisible face(s) excluded"
        if (degenerate > 0) local += "Surface $name: $degenerate degenerate face(s) excluded"
        if (duplicate > 0) local += "Surface $name: $duplicate duplicate face(s) excluded"
        if (nonManifold > 0) local += "Surface $name: $nonManifold edge(s) shared by more than two faces"
        if (folded > 0) local += "Surface $name: $folded folded edge(s); the surface is not single-valued there"
        require(faces.isNotEmpty()) { "Surface $name has no usable faces" }
        warnings += local
        val validation = TinValidation(pnts.size, fs.size, invisible, degenerate, duplicate, flipped, unreferenced, nonManifold, boundary, folded, local)
        return LandXmlSurface(name, TriangleMesh(xyz, faces), ids, validation)
    }

    private fun sq(x: DoubleArray, a: Int, b: Int): Double {
        val dx = x[3 * a] - x[3 * b]; val dy = x[3 * a + 1] - x[3 * b + 1]; return dx * dx + dy * dy
    }
    private fun edgeKey(p: Int, q: Int): Long = (p.toLong() shl 32) or (q.toLong() and 0xffffffffL)
}

/** Exact set of unordered vertex triples: packed into one Long when indices fit in 21 bits, else a boxed key. */
internal class FaceSet(pointCount: Int, capacity: Int) {
    private val packed = pointCount <= (1 shl 21)
    private val longs = if (packed) HashSet<Long>(capacity * 2) else null
    private val triples = if (packed) null else HashSet<Triple<Int, Int, Int>>(capacity * 2)
    fun add(a: Int, b: Int, c: Int): Boolean {
        val lo = minOf(a, b, c); val hi = maxOf(a, b, c); val mid = a + b + c - lo - hi
        return if (packed) longs!!.add((lo.toLong() shl 42) or (mid.toLong() shl 21) or hi.toLong()) else triples!!.add(Triple(lo, mid, hi))
    }
}
