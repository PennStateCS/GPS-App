package io.github.pennstatecs.geokit.models.analysis

import io.github.pennstatecs.geokit.models.mesh.TriangleMesh
import kotlin.math.abs
import kotlin.math.floor

/**
 * Read-only topology and winding diagnostics for a [TriangleMesh].
 *
 * Topology is built on vertex INDICES by default. Many exporters duplicate vertices at seams (for normals or texture
 * coordinates), so a visually closed mesh can be topologically open; [coincidentVertexCount] reports how many vertices
 * share exact coordinates with another, and [weldToleranceM] (if given) treats vertices within that distance as one for
 * the analysis only. Welding never modifies the mesh. A tolerance that is too large merges distinct vertices and can
 * create degenerate faces or false non-manifold edges, so state it alongside any result.
 *
 * Closure here is TOPOLOGICAL: every edge has exactly two faces. It does not check self-intersections, so a closed
 * report does not prove a geometrically watertight solid.
 *
 * Lists of indices are truncated to [MAX_LISTED] entries; the counts are always complete.
 */
public class MeshTopologyReport internal constructor(
    public val triangleCount: Int,
    public val vertexCount: Int,
    public val weldToleranceM: Double?,
    /** Vertices with exactly the same coordinates as a lower-indexed vertex (before any welding). */
    public val coincidentVertexCount: Int,
    /** Vertices referenced by no face (after welding, representatives only). */
    public val isolatedVertexCount: Int,
    /** Faces with a repeated (welded) vertex or zero area relative to their size; excluded from edge analysis. */
    public val degenerateFaces: List<Int>,
    public val degenerateFaceCount: Int,
    /** Later faces using the same three (welded) vertices as an earlier face, in either winding. */
    public val duplicateFaces: List<Int>,
    public val duplicateFaceCount: Int,
    public val boundaryEdgeCount: Int,
    public val manifoldEdgeCount: Int,
    public val nonManifoldEdgeCount: Int,
    /** Manifold edges whose two faces traverse it in the same direction (inconsistent winding across that edge). */
    public val inconsistentEdgeCount: Int,
    /** Connected components (faces connected through shared edges; degenerate faces excluded). */
    public val componentCount: Int,
    /** False when no consistent orientation exists for some component (a Möbius-like surface); null if non-manifold. */
    public val orientable: Boolean?,
    /** Signed volume (m³ for metre meshes) when the mesh is closed and consistently wound; positive for outward normals. */
    public val signedVolume: Double?,
) {
    public val isClosed: Boolean get() = boundaryEdgeCount == 0 && nonManifoldEdgeCount == 0 && componentCount > 0
    public val isManifold: Boolean get() = nonManifoldEdgeCount == 0
    public val isConsistentlyWound: Boolean get() = inconsistentEdgeCount == 0 && nonManifoldEdgeCount == 0

    /** True when the mesh supports inside/outside classification: closed, manifold, consistently wound, no degenerate or duplicate faces. */
    public val supportsInsideOutside: Boolean get() =
        isClosed && isConsistentlyWound && degenerateFaceCount == 0 && duplicateFaceCount == 0

    public companion object {
        public const val MAX_LISTED: Int = 1000
    }
}

public object MeshTopologyAnalysis {
    /** Analyse [mesh]. [weldToleranceM] null analyses by index; otherwise vertices within that distance are merged for analysis. */
    public fun analyze(mesh: TriangleMesh, weldToleranceM: Double? = null): MeshTopologyReport =
        Analysis(mesh, weldToleranceM).report

    /** Welded representative for each vertex index (identity when [weldToleranceM] is null). Exposed for signed distance. */
    internal fun representatives(mesh: TriangleMesh, weldToleranceM: Double?): IntArray {
        val n = mesh.vertexCount
        val v = mesh.vertices()
        if (weldToleranceM == null) return IntArray(n) { it }
        require(weldToleranceM.isFinite() && weldToleranceM > 0.0) { "Weld tolerance must be finite and positive" }
        val cell = weldToleranceM
        val grid = HashMap<Triple<Long, Long, Long>, MutableList<Int>>()
        val rep = IntArray(n)
        val t2 = weldToleranceM * weldToleranceM
        for (i in 0 until n) {
            val x = v[3 * i]; val y = v[3 * i + 1]; val z = v[3 * i + 2]
            val cx = floor(x / cell).toLong(); val cy = floor(y / cell).toLong(); val cz = floor(z / cell).toLong()
            var found = -1
            search@ for (dx in -1L..1L) for (dy in -1L..1L) for (dz in -1L..1L) {
                val list = grid[Triple(cx + dx, cy + dy, cz + dz)] ?: continue
                for (j in list) {
                    val ex = v[3 * j] - x; val ey = v[3 * j + 1] - y; val ez = v[3 * j + 2] - z
                    if (ex * ex + ey * ey + ez * ez <= t2) { found = j; break@search }
                }
            }
            if (found >= 0) rep[i] = rep[found] else { rep[i] = i; grid.getOrPut(Triple(cx, cy, cz)) { ArrayList(2) }.add(i) }
        }
        return rep
    }

    /** Undirected edge key for welded vertex indices. */
    internal fun edgeKey(a: Int, b: Int): Long = if (a < b) (a.toLong() shl 32) or b.toLong() else (b.toLong() shl 32) or a.toLong()

    private class Analysis(val mesh: TriangleMesh, weld: Double?) {
        val report: MeshTopologyReport

        init {
            val v = mesh.vertices(); val f = mesh.indices()
            val tCount = mesh.triangleCount; val vCount = mesh.vertexCount
            val rep = representatives(mesh, weld)
            // Exact coincident vertices (index-based analysis would treat these as separate).
            val seen = HashSet<Triple<Double, Double, Double>>()
            var coincident = 0
            for (i in 0 until vCount) if (!seen.add(Triple(v[3 * i] + 0.0, v[3 * i + 1] + 0.0, v[3 * i + 2] + 0.0))) coincident++
            val degenerate = ArrayList<Int>(); var degCount = 0
            val duplicate = ArrayList<Int>(); var dupCount = 0
            val faceKeys = HashSet<List<Int>>()
            val valid = BooleanArray(tCount)
            for (t in 0 until tCount) {
                val a = rep[f[3 * t]]; val b = rep[f[3 * t + 1]]; val c = rep[f[3 * t + 2]]
                if (a == b || b == c || a == c || zeroArea(v, a, b, c)) { degCount++; if (degenerate.size < MeshTopologyReport.MAX_LISTED) degenerate.add(t); continue }
                if (!faceKeys.add(listOf(a, b, c).sorted())) { dupCount++; if (duplicate.size < MeshTopologyReport.MAX_LISTED) duplicate.add(t); continue }
                valid[t] = true
            }
            // Edge → faces using it, with direction (+1 when the face traverses low → high).
            val edges = HashMap<Long, MutableList<Int>>()
            for (t in 0 until tCount) if (valid[t]) for (k in 0..2) {
                val a = rep[f[3 * t + k]]; val b = rep[f[3 * t + (k + 1) % 3]]
                edges.getOrPut(edgeKey(a, b)) { ArrayList(2) }.add(if (a < b) t + 1 else -(t + 1))
            }
            var boundary = 0; var manifold = 0; var nonManifold = 0; var inconsistent = 0
            val parent = IntArray(tCount) { it }
            fun find(x: Int): Int { var r = x; while (parent[r] != r) { parent[r] = parent[parent[r]]; r = parent[r] }; return r }
            // Adjacency with "same direction" flags, for orientation propagation.
            val adj = HashMap<Int, MutableList<Pair<Int, Boolean>>>()
            for (uses in edges.values) {
                when (uses.size) { 1 -> boundary++; 2 -> manifold++; else -> nonManifold++ }
                for (i in 1 until uses.size) {
                    val p = abs(uses[0]) - 1; val q = abs(uses[i]) - 1
                    val rp = find(p); val rq = find(q); if (rp != rq) parent[rp] = rq
                }
                if (uses.size == 2) {
                    val same = (uses[0] > 0) == (uses[1] > 0)
                    if (same) inconsistent++
                    val p = abs(uses[0]) - 1; val q = abs(uses[1]) - 1
                    adj.getOrPut(p) { ArrayList() }.add(q to same); adj.getOrPut(q) { ArrayList() }.add(p to same)
                }
            }
            val components = (0 until tCount).filter { valid[it] }.map { find(it) }.toSet().size
            // Orientability: try to flip faces so every manifold edge is traversed oppositely.
            val orientable: Boolean? = if (nonManifold > 0) null else {
                val flip = IntArray(tCount) { -1 }; var ok = true
                for (s in 0 until tCount) {
                    if (!valid[s] || flip[s] >= 0) continue
                    flip[s] = 0
                    val stack = ArrayDeque<Int>().apply { add(s) }
                    while (stack.isNotEmpty() && ok) {
                        val x = stack.removeLast()
                        for ((y, same) in adj[x].orEmpty()) {
                            val want = if (same) 1 - flip[x] else flip[x]
                            if (flip[y] < 0) { flip[y] = want; stack.add(y) } else if (flip[y] != want) { ok = false; break }
                        }
                    }
                    if (!ok) break
                }
                ok
            }
            val closedConsistent = boundary == 0 && nonManifold == 0 && inconsistent == 0 && components > 0 && degCount == 0 && dupCount == 0
            val volume = if (closedConsistent) signedVolume(v, f, rep, valid) else null
            val used = BooleanArray(vCount)
            for (t in 0 until tCount) for (k in 0..2) used[rep[f[3 * t + k]]] = true
            val isolated = (0 until vCount).count { rep[it] == it && !used[it] }
            report = MeshTopologyReport(tCount, vCount, weld, coincident, isolated, degenerate, degCount, duplicate, dupCount,
                boundary, manifold, nonManifold, inconsistent, components, orientable, volume)
        }

        /** Zero area relative to the triangle's own edge lengths (|e₁ × e₂| ≤ 10⁻¹² · |e₁|·|e₂|). */
        private fun zeroArea(v: DoubleArray, a: Int, b: Int, c: Int): Boolean {
            val ux = v[3 * b] - v[3 * a]; val uy = v[3 * b + 1] - v[3 * a + 1]; val uz = v[3 * b + 2] - v[3 * a + 2]
            val wx = v[3 * c] - v[3 * a]; val wy = v[3 * c + 1] - v[3 * a + 1]; val wz = v[3 * c + 2] - v[3 * a + 2]
            val nx = uy * wz - uz * wy; val ny = uz * wx - ux * wz; val nz = ux * wy - uy * wx
            val n2 = nx * nx + ny * ny + nz * nz
            val l2 = (ux * ux + uy * uy + uz * uz) * (wx * wx + wy * wy + wz * wz)
            return n2 <= 1e-24 * l2
        }

        /** Σ (a − o)·((b − o) × (c − o)) / 6 about the vertex centroid o, so large coordinates do not cancel. */
        private fun signedVolume(v: DoubleArray, f: IntArray, rep: IntArray, valid: BooleanArray): Double {
            val n = v.size / 3
            var ox = 0.0; var oy = 0.0; var oz = 0.0
            for (i in 0 until n) { ox += v[3 * i]; oy += v[3 * i + 1]; oz += v[3 * i + 2] }
            ox /= n; oy /= n; oz /= n
            var vol = 0.0
            for (t in valid.indices) if (valid[t]) {
                val a = rep[f[3 * t]]; val b = rep[f[3 * t + 1]]; val c = rep[f[3 * t + 2]]
                val ax = v[3 * a] - ox; val ay = v[3 * a + 1] - oy; val az = v[3 * a + 2] - oz
                val bx = v[3 * b] - ox; val by = v[3 * b + 1] - oy; val bz = v[3 * b + 2] - oz
                val cx = v[3 * c] - ox; val cy = v[3 * c + 1] - oy; val cz = v[3 * c + 2] - oz
                vol += ax * (by * cz - bz * cy) - ay * (bx * cz - bz * cx) + az * (bx * cy - by * cx)
            }
            return vol / 6
        }
    }
}
