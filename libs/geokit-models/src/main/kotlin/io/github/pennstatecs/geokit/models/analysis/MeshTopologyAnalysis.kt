package io.github.pennstatecs.geokit.models.analysis

import io.github.pennstatecs.geokit.models.mesh.TriangleMesh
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
    /**
     * Analyse [mesh]. [weldToleranceM] null analyses by index; otherwise vertices within that distance are merged for
     * analysis. Index analysis uses primitive arrays only (about 60 bytes per triangle); welding adds a hash grid.
     */
    public fun analyze(mesh: TriangleMesh, weldToleranceM: Double? = null): MeshTopologyReport =
        Analysis(mesh, weldToleranceM).report

    /** Full analysis including the per-face-edge neighbour table, for [PseudoNormalSignedDistance]. */
    internal fun analysis(mesh: TriangleMesh, weldToleranceM: Double?): Analysis = Analysis(mesh, weldToleranceM)

    /** Welded representative for each vertex index (identity when [weldToleranceM] is null). */
    internal fun representatives(mesh: TriangleMesh, weldToleranceM: Double?): IntArray {
        val n = mesh.vertexCount
        if (weldToleranceM == null) return IntArray(n) { it }
        require(weldToleranceM.isFinite() && weldToleranceM > 0.0) { "Weld tolerance must be finite and positive" }
        val v = mesh.vertices()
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

    internal class Analysis(mesh: TriangleMesh, weld: Double?) {
        val report: MeshTopologyReport
        /** Welded representative per vertex. */
        val rep: IntArray
        /** Face indices (a private copy, so per-query users need not copy). */
        val faces: IntArray
        /** False for degenerate and duplicate faces, which are excluded from edge analysis. */
        val valid: BooleanArray
        /** neighbour[3t + k]: the face across edge k (vertex k → k + 1) of face t on a manifold edge, else −1. */
        val neighbour: IntArray

        init {
            val v = mesh.vertices(); val f = mesh.indices(); faces = f
            val tCount = mesh.triangleCount; val vCount = mesh.vertexCount
            rep = representatives(mesh, weld)
            val coincident = coincidentCount(v, vCount)
            valid = BooleanArray(tCount)
            val degenerate = ArrayList<Int>(); var degCount = 0
            for (t in 0 until tCount) {
                val a = rep[f[3 * t]]; val b = rep[f[3 * t + 1]]; val c = rep[f[3 * t + 2]]
                if (a == b || b == c || a == c || zeroArea(v, a, b, c)) { degCount++; if (degenerate.size < MeshTopologyReport.MAX_LISTED) degenerate.add(t) }
                else valid[t] = true
            }
            val duplicate = ArrayList<Int>()
            val dupCount = markDuplicates(f, rep, valid, vCount, duplicate)
            // Half-edges bucketed by their lower vertex (CSR): code = (3t + k) * 2 + (1 when traversed low → high).
            val start = IntArray(vCount + 1)
            for (t in 0 until tCount) if (valid[t]) for (k in 0..2) start[minOf(rep[f[3 * t + k]], rep[f[3 * t + (k + 1) % 3]]) + 1]++
            for (i in 0 until vCount) start[i + 1] += start[i]
            val fill = start.copyOf(vCount)
            val other = IntArray(start[vCount]); val code = IntArray(start[vCount])
            for (t in 0 until tCount) if (valid[t]) for (k in 0..2) {
                val a = rep[f[3 * t + k]]; val b = rep[f[3 * t + (k + 1) % 3]]
                val lo = minOf(a, b); val slot = fill[lo]++
                other[slot] = maxOf(a, b); code[slot] = (3 * t + k) * 2 + (if (a < b) 1 else 0)
            }
            neighbour = IntArray(3 * tCount) { -1 }
            val sameDir = BooleanArray(3 * tCount)
            val parent = IntArray(tCount) { it }
            fun find(x: Int): Int { var r = x; while (parent[r] != r) { parent[r] = parent[parent[r]]; r = parent[r] }; return r }
            var boundary = 0; var manifold = 0; var nonManifold = 0; var inconsistent = 0
            for (lo in 0 until vCount) {
                val s0 = start[lo]; val s1 = start[lo + 1]
                // Insertion sort by the other vertex (buckets hold a vertex's few incident edges).
                for (i in s0 + 1 until s1) {
                    val o = other[i]; val c = code[i]; var j = i - 1
                    while (j >= s0 && other[j] > o) { other[j + 1] = other[j]; code[j + 1] = code[j]; j-- }
                    other[j + 1] = o; code[j + 1] = c
                }
                var i = s0
                while (i < s1) {
                    var j = i + 1
                    while (j < s1 && other[j] == other[i]) j++
                    when (j - i) { 1 -> boundary++; 2 -> manifold++; else -> nonManifold++ }
                    val t0 = code[i] / 6
                    for (u in i + 1 until j) { val ra = find(t0); val rb = find(code[u] / 6); if (ra != rb) parent[ra] = rb }
                    if (j - i == 2) {
                        val p = code[i] / 2; val q = code[i + 1] / 2
                        val same = (code[i] and 1) == (code[i + 1] and 1)
                        if (same) inconsistent++
                        neighbour[p] = q / 3; neighbour[q] = p / 3; sameDir[p] = same; sameDir[q] = same
                    }
                    i = j
                }
            }
            val roots = BooleanArray(tCount)
            var components = 0
            for (t in 0 until tCount) if (valid[t]) { val r = find(t); if (!roots[r]) { roots[r] = true; components++ } }
            val orientable: Boolean? = if (nonManifold > 0) null else orientable(tCount, valid, neighbour, sameDir)
            val closedConsistent = boundary == 0 && nonManifold == 0 && inconsistent == 0 && components > 0 && degCount == 0 && dupCount == 0
            val volume = if (closedConsistent) signedVolume(v, f, rep, valid) else null
            val used = BooleanArray(vCount)
            for (t in 0 until tCount) for (k in 0..2) used[rep[f[3 * t + k]]] = true
            var isolated = 0
            for (i in 0 until vCount) if (rep[i] == i && !used[i]) isolated++
            report = MeshTopologyReport(tCount, vCount, weld, coincident, isolated, degenerate, degCount, duplicate, dupCount,
                boundary, manifold, nonManifold, inconsistent, components, orientable, volume)
        }

        /** Flip propagation over manifold edges: false when some component admits no consistent orientation. */
        private fun orientable(tCount: Int, valid: BooleanArray, nb: IntArray, same: BooleanArray): Boolean {
            val flip = ByteArray(tCount) { -1 }
            val stack = IntArray(tCount)
            for (s in 0 until tCount) {
                if (!valid[s] || flip[s] >= 0) continue
                flip[s] = 0; var top = 0; stack[top++] = s
                while (top > 0) {
                    val x = stack[--top]
                    for (k in 0..2) {
                        val y = nb[3 * x + k]; if (y < 0) continue
                        val want = (if (same[3 * x + k]) 1 - flip[x] else flip[x].toInt()).toByte()
                        if (flip[y] < 0) { flip[y] = want; stack[top++] = y } else if (flip[y] != want) return false
                    }
                }
            }
            return true
        }

        /** Vertices whose coordinates exactly equal a lower-indexed vertex's (−0.0 equals +0.0). */
        private fun coincidentCount(v: DoubleArray, n: Int): Int {
            if (n < 2) return 0
            val order = (0 until n).sortedWith { a, b ->
                var c = (v[3 * a] + 0.0).compareTo(v[3 * b] + 0.0)
                if (c == 0) c = (v[3 * a + 1] + 0.0).compareTo(v[3 * b + 1] + 0.0)
                if (c == 0) c = (v[3 * a + 2] + 0.0).compareTo(v[3 * b + 2] + 0.0)
                c
            }
            var count = 0
            for (i in 1 until n) {
                val a = order[i - 1]; val b = order[i]
                if (v[3 * a] + 0.0 == v[3 * b] + 0.0 && v[3 * a + 1] + 0.0 == v[3 * b + 1] + 0.0 && v[3 * a + 2] + 0.0 == v[3 * b + 2] + 0.0) count++
            }
            return count
        }

        /** Marks later faces with the same (welded) vertex set as an earlier valid face invalid; returns their count. */
        private fun markDuplicates(f: IntArray, rep: IntArray, valid: BooleanArray, vCount: Int, listed: MutableList<Int>): Int {
            val tCount = valid.size
            val start = IntArray(vCount + 1)
            fun sorted(t: Int): IntArray { val x = intArrayOf(rep[f[3 * t]], rep[f[3 * t + 1]], rep[f[3 * t + 2]]); x.sort(); return x }
            for (t in 0 until tCount) if (valid[t]) start[sorted(t)[0] + 1]++
            for (i in 0 until vCount) start[i + 1] += start[i]
            val fill = start.copyOf(vCount); val byMin = IntArray(start[vCount])
            for (t in 0 until tCount) if (valid[t]) byMin[fill[sorted(t)[0]]++] = t   // ascending t within each bucket
            var count = 0
            for (lo in 0 until vCount) for (i in start[lo] until start[lo + 1]) {
                val t = byMin[i]; if (!valid[t]) continue
                val a = sorted(t)
                for (j in start[lo] until i) {
                    val u = byMin[j]; if (!valid[u]) continue
                    val b = sorted(u)
                    if (a[1] == b[1] && a[2] == b[2]) { valid[t] = false; count++; if (listed.size < MeshTopologyReport.MAX_LISTED) listed.add(t); break }
                }
            }
            listed.sort()
            return count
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
