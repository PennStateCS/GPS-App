#!/usr/bin/env python3
"""Generate deliberately malformed GLB files for failure-injection testing.

A surveying app must reject a broken model cleanly: no crash, no hang, no unbounded allocation,
and no partially-built mesh presented as valid. These fixtures exercise that.

  python make_corrupt_glb.py --source good.glb --out DIR

Each output is named for the specific corruption so a failure report names the cause.
"""
from __future__ import annotations
import argparse, json, os, struct

def chunks(data):
    magic, ver, total = struct.unpack("<III", data[:12])
    off = 12
    out = []
    while off < len(data):
        clen, ctype = struct.unpack("<II", data[off:off + 8])
        out.append((ctype, data[off + 8: off + 8 + clen]))
        off += 8 + clen
    return magic, ver, total, out

def rebuild(magic, ver, parts):
    body = b""
    for ctype, payload in parts:
        body += struct.pack("<II", len(payload), ctype) + payload
    return struct.pack("<III", magic, ver, 12 + len(body)) + body

def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--source", required=True)
    ap.add_argument("--out", required=True)
    a = ap.parse_args()
    os.makedirs(a.out, exist_ok=True)
    data = open(a.source, "rb").read()
    magic, ver, total, parts = chunks(data)
    jtype, jbytes = parts[0]
    btype, bbytes = parts[1]
    gltf = json.loads(jbytes)

    cases = {}

    # Header-level damage
    cases["bad_magic"] = b"XXXX" + data[4:]
    cases["bad_version"] = struct.pack("<III", magic, 99, total) + data[12:]
    cases["length_too_large"] = struct.pack("<III", magic, ver, total * 4) + data[12:]
    cases["length_too_small"] = struct.pack("<III", magic, ver, 20) + data[12:]
    cases["truncated_header"] = data[:8]
    cases["truncated_mid_json"] = data[: 12 + 8 + max(1, len(jbytes) // 2)]
    cases["truncated_mid_bin"] = data[: 12 + 8 + len(jbytes) + 8 + max(1, len(bbytes) // 2)]
    cases["empty_file"] = b""
    cases["json_only"] = rebuild(magic, ver, [(jtype, jbytes)])

    # JSON-level damage
    def with_gltf(mutate, name):
        g = json.loads(json.dumps(gltf))
        mutate(g)
        j = json.dumps(g, separators=(",", ":")).encode()
        j += b" " * ((4 - len(j) % 4) % 4)
        cases[name] = rebuild(magic, ver, [(jtype, j), (btype, bbytes)])

    with_gltf(lambda g: g["accessors"][0].__setitem__("count", 10 ** 9), "accessor_count_absurd")
    with_gltf(lambda g: g["accessors"][2].__setitem__("count", g["accessors"][2]["count"] * 10),
              "indices_overrun_view")
    with_gltf(lambda g: g["bufferViews"][0].__setitem__("byteOffset", len(bbytes) - 4),
              "view_offset_past_end")
    with_gltf(lambda g: g["bufferViews"][0].__setitem__("byteLength", 10 ** 9), "view_length_absurd")
    with_gltf(lambda g: g["buffers"][0].__setitem__("byteLength", 10 ** 9), "buffer_length_absurd")
    with_gltf(lambda g: g["meshes"][0]["primitives"][0]["attributes"].pop("POSITION"),
              "missing_position")
    with_gltf(lambda g: g["meshes"][0]["primitives"][0].__setitem__("indices", 99), "indices_index_oob")
    with_gltf(lambda g: g["accessors"][0].__setitem__("componentType", 9999), "bad_component_type")
    with_gltf(lambda g: g["accessors"][0].__setitem__("type", "MAT9"), "bad_accessor_type")
    with_gltf(lambda g: g.__setitem__("meshes", []), "no_meshes")
    with_gltf(lambda g: g["meshes"][0].__setitem__("primitives", []), "no_primitives")
    with_gltf(lambda g: g["meshes"][0]["primitives"][0].__setitem__("mode", 1), "mode_lines")

    # Raw JSON that is not JSON at all
    bad = b"{ this is not json" + b" " * 2
    cases["json_not_json"] = rebuild(magic, ver, [(jtype, bad), (btype, bbytes)])

    for name, blob in cases.items():
        p = os.path.join(a.out, f"corrupt_{name}.glb")
        with open(p, "wb") as fh:
            fh.write(blob)
    print(f"wrote {len(cases)} corrupt fixtures to {a.out}")
    for n in sorted(cases):
        print(f"  corrupt_{n}.glb  {len(cases[n])} bytes")

if __name__ == "__main__":
    main()
