#!/usr/bin/env python3
"""Deterministic synthetic GLB generator for geometry benchmarks.

Produces valid glTF 2.0 binary files with a requested triangle budget, so geometry
indexing, the memory budget and picking can be measured against realistic sizes.
The tablet under test holds only a 12-triangle cube, so every large-model number
depends on this.

  python make_glb.py --out DIR --tris 50000 --kind grid
  python make_glb.py --out DIR --tiers                 # the standard tier set

Reports the ACTUAL vertex/triangle counts written, not the requested ones — the
brief requires measured statistics rather than generator intent.

Kinds:
  grid      flat terrain-like grid, shared vertices, indexed          (dense, regular)
  terrain   same topology with deterministic height variation          (realistic bounds)
  scatter   many small disconnected boxes spread over an area          (sparse BVH stress)
  far       grid translated far from the local origin                  (float32 precision)
"""
from __future__ import annotations
import argparse, json, math, os, struct, sys

GLB_MAGIC = 0x46546C67
JSON_CHUNK = 0x4E4F534A
BIN_CHUNK = 0x004E4942


def _grid(n, height=None, offset=(0.0, 0.0, 0.0)):
    """(n+1)^2 vertices, 2*n^2 triangles. height(ix,iz)->y or None for flat."""
    ox, oy, oz = offset
    pos, nrm, idx = [], [], []
    for iz in range(n + 1):
        for ix in range(n + 1):
            x = ox + (ix / n) * 100.0 - 50.0
            z = oz + (iz / n) * 100.0 - 50.0
            y = oy + (height(ix, iz) if height else 0.0)
            pos.append((x, y, z))
            nrm.append((0.0, 1.0, 0.0))
    for iz in range(n):
        for ix in range(n):
            a = iz * (n + 1) + ix
            b = a + 1
            c = a + (n + 1)
            d = c + 1
            idx += [a, c, b, b, c, d]
    return pos, nrm, idx


def _scatter(count, seed=1234):
    """`count` unit boxes on a deterministic lattice; 12 triangles each."""
    state = seed
    def rnd():
        nonlocal state
        state = (1103515245 * state + 12345) & 0x7FFFFFFF
        return state / 0x7FFFFFFF
    pos, nrm, idx = [], [], []
    corners = [(0, 0, 0), (1, 0, 0), (1, 1, 0), (0, 1, 0),
               (0, 0, 1), (1, 0, 1), (1, 1, 1), (0, 1, 1)]
    faces = [(0, 1, 2), (0, 2, 3), (4, 6, 5), (4, 7, 6), (0, 4, 5), (0, 5, 1),
             (1, 5, 6), (1, 6, 2), (2, 6, 7), (2, 7, 3), (3, 7, 4), (3, 4, 0)]
    for _ in range(count):
        bx, by, bz = rnd() * 200 - 100, rnd() * 10, rnd() * 200 - 100
        base = len(pos)
        for cx, cy, cz in corners:
            pos.append((bx + cx, by + cy, bz + cz))
            nrm.append((0.0, 1.0, 0.0))
        for f in faces:
            idx += [base + f[0], base + f[1], base + f[2]]
    return pos, nrm, idx


def build(kind: str, tris: int):
    if kind in ("grid", "terrain", "far"):
        n = max(1, math.ceil(math.sqrt(tris / 2)))
        h = None
        if kind == "terrain":
            h = lambda ix, iz: 8.0 * math.sin(ix * 0.07) * math.cos(iz * 0.05)
        off = (500000.0, 0.0, 500000.0) if kind == "far" else (0.0, 0.0, 0.0)
        return _grid(n, h, off)
    if kind == "scatter":
        return _scatter(max(1, tris // 12))
    raise SystemExit(f"unknown kind {kind}")


def write_glb(path, pos, nrm, idx):
    vcount, icount = len(pos), len(idx)
    u32 = vcount > 65535
    ifmt, icomp, isize = ("<I", 5125, 4) if u32 else ("<H", 5123, 2)

    pos_b = b"".join(struct.pack("<3f", *p) for p in pos)
    nrm_b = b"".join(struct.pack("<3f", *n) for n in nrm)
    idx_b = b"".join(struct.pack(ifmt, i) for i in idx)
    def pad4(b, fill=b"\x00"):
        return b + fill * ((4 - len(b) % 4) % 4)
    pos_b, nrm_b, idx_b = pad4(pos_b), pad4(nrm_b), pad4(idx_b)
    bin_blob = pos_b + nrm_b + idx_b

    xs = [p[0] for p in pos]; ys = [p[1] for p in pos]; zs = [p[2] for p in pos]
    gltf = {
        "asset": {"version": "2.0", "generator": "surrealar-bench make_glb.py"},
        "scene": 0, "scenes": [{"nodes": [0]}], "nodes": [{"mesh": 0}],
        "meshes": [{"primitives": [{"attributes": {"POSITION": 0, "NORMAL": 1},
                                    "indices": 2, "material": 0, "mode": 4}]}],
        "materials": [{"pbrMetallicRoughness": {
            "baseColorFactor": [0.7, 0.7, 0.72, 1.0],
            "metallicFactor": 0.0, "roughnessFactor": 0.9}}],
        "buffers": [{"byteLength": len(bin_blob)}],
        "bufferViews": [
            {"buffer": 0, "byteOffset": 0, "byteLength": len(pos_b), "target": 34962},
            {"buffer": 0, "byteOffset": len(pos_b), "byteLength": len(nrm_b), "target": 34962},
            {"buffer": 0, "byteOffset": len(pos_b) + len(nrm_b), "byteLength": len(idx_b),
             "target": 34963},
        ],
        "accessors": [
            {"bufferView": 0, "componentType": 5126, "count": vcount, "type": "VEC3",
             "min": [min(xs), min(ys), min(zs)], "max": [max(xs), max(ys), max(zs)]},
            {"bufferView": 1, "componentType": 5126, "count": vcount, "type": "VEC3"},
            {"bufferView": 2, "componentType": icomp, "count": icount, "type": "SCALAR"},
        ],
    }
    json_b = pad4(json.dumps(gltf, separators=(",", ":")).encode("utf-8"), b" ")
    total = 12 + 8 + len(json_b) + 8 + len(bin_blob)
    with open(path, "wb") as fh:
        fh.write(struct.pack("<III", GLB_MAGIC, 2, total))
        fh.write(struct.pack("<II", len(json_b), JSON_CHUNK)); fh.write(json_b)
        fh.write(struct.pack("<II", len(bin_blob), BIN_CHUNK)); fh.write(bin_blob)
    return {"path": path, "vertices": vcount, "triangles": icount // 3,
            "indices": icount, "index_bits": 32 if u32 else 16,
            "bytes": total, "bin_bytes": len(bin_blob)}


def verify(path):
    """Re-read the header and chunks so a malformed file is caught before use."""
    with open(path, "rb") as fh:
        magic, ver, total = struct.unpack("<III", fh.read(12))
        assert magic == GLB_MAGIC and ver == 2, "bad GLB header"
        assert total == os.path.getsize(path), "length mismatch"
        jlen, jtype = struct.unpack("<II", fh.read(8))
        assert jtype == JSON_CHUNK, "first chunk is not JSON"
        g = json.loads(fh.read(jlen))
        blen, btype = struct.unpack("<II", fh.read(8))
        assert btype == BIN_CHUNK, "second chunk is not BIN"
        assert blen == g["buffers"][0]["byteLength"], "buffer length mismatch"
        for a in g["accessors"]:
            bv = g["bufferViews"][a["bufferView"]]
            comp = {5126: 12, 5125: 4, 5123: 2}[a["componentType"]]
            assert a["count"] * comp <= bv["byteLength"] + 3, "accessor overruns view"
    return True


TIERS = [("tiny", 12), ("small", 1_000), ("small_medium", 10_000), ("medium", 50_000),
         ("medium_large", 100_000), ("budget_a", 150_000), ("budget_b", 175_000),
         ("large", 200_000), ("very_large", 300_000), ("extreme_a", 500_000),
         ("extreme_b", 1_000_000)]


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--out", required=True)
    ap.add_argument("--tris", type=int)
    ap.add_argument("--kind", default="grid")
    ap.add_argument("--tiers", action="store_true")
    a = ap.parse_args()
    os.makedirs(a.out, exist_ok=True)
    jobs = [(f"bench_{n}_{t}", "grid", t) for n, t in TIERS] if a.tiers else \
           [(f"bench_{a.kind}_{a.tris}", a.kind, a.tris)]
    if a.tiers:
        jobs += [("bench_terrain_100000", "terrain", 100_000),
                 ("bench_scatter_60000", "scatter", 60_000),
                 ("bench_far_100000", "far", 100_000)]
    rows = []
    for name, kind, tris in jobs:
        pos, nrm, idx = build(kind, tris)
        info = write_glb(os.path.join(a.out, name + ".glb"), pos, nrm, idx)
        verify(info["path"])
        info["name"], info["kind"], info["requested_tris"] = name, kind, tris
        rows.append(info)
        print(f"  {name:<28} {info['triangles']:>9,} tris  {info['vertices']:>9,} verts  "
              f"{info['bytes']/1048576:7.2f} MiB  idx{info['index_bits']}")
    with open(os.path.join(a.out, "models.json"), "w", encoding="utf-8") as fh:
        json.dump(rows, fh, indent=2)
    print(f"wrote {len(rows)} models + models.json")


if __name__ == "__main__":
    main()
