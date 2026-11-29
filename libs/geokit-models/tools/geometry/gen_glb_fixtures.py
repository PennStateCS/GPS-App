"""Deterministic GLB fixtures for GlbMeshReader / GeometryInspector tests.

Independent of GeoKit: positions, node matrices (scipy Rotation for quaternions) and the expected
flattened triangle soup are computed here with numpy in float64 from the float32 values stored in
the BIN chunk. Run with the repository's pinned venv:

    python -I -W error libs/geokit-models/tools/geometry/gen_glb_fixtures.py

Writes libs/geokit-models/src/test/resources/geometry/*.glb and expected.json. Output is byte-for-byte
deterministic (no timestamps, sorted keys, fixed float formatting).
"""
import json
import os
import struct
import sys
import zlib

import numpy as np
from scipy.spatial.transform import Rotation

OUT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "..", "src", "test", "resources", "geometry")


def png_1x1(rgba):
    def chunk(kind, data):
        return struct.pack(">I", len(data)) + kind + data + struct.pack(">I", zlib.crc32(kind + data) & 0xFFFFFFFF)
    ihdr = struct.pack(">IIBBBBB", 1, 1, 8, 6, 0, 0, 0)
    raw = b"\x00" + bytes(rgba)
    return b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", ihdr) + chunk(b"IDAT", zlib.compress(raw, 9)) + chunk(b"IEND", b"")


class Bin:
    def __init__(self):
        self.data = bytearray()

    def add(self, payload, align=4):
        while len(self.data) % align:
            self.data.append(0)
        start = len(self.data)
        self.data.extend(payload)
        return start


def glb(doc, binary):
    text = json.dumps(doc, separators=(",", ":"), sort_keys=True).encode("utf-8")
    text += b" " * ((4 - len(text) % 4) % 4)
    b = bytes(binary) + b"\x00" * ((4 - len(binary) % 4) % 4)
    total = 12 + 8 + len(text) + (8 + len(b) if b else 0)
    out = struct.pack("<III", 0x46546C67, 2, total) + struct.pack("<II", len(text), 0x4E4F534A) + text
    if b:
        out += struct.pack("<II", len(b), 0x004E4942) + b
    return out


def node_matrix(node):
    if "matrix" in node:
        return np.array(node["matrix"], dtype=np.float64).reshape(4, 4).T  # column-major
    m = np.eye(4)
    t = node.get("translation", [0.0, 0.0, 0.0])
    q = node.get("rotation", [0.0, 0.0, 0.0, 1.0])
    s = node.get("scale", [1.0, 1.0, 1.0])
    m[:3, :3] = Rotation.from_quat(q).as_matrix() @ np.diag(s)
    m[:3, 3] = t
    return m


def flatten(doc, positions_by_accessor, indices_by_accessor):
    """Expected triangle soup, each triangle as 9 float64 world coordinates in reader winding."""
    scene = doc["scenes"][doc.get("scene", 0)]
    tris = []

    def visit(ni, parent):
        node = doc["nodes"][ni]
        world = parent @ node_matrix(node)
        if "mesh" in node:
            flip = np.linalg.det(world[:3, :3]) < 0
            for prim in doc["meshes"][node["mesh"]]["primitives"]:
                pos = positions_by_accessor[prim["attributes"]["POSITION"]].astype(np.float64)
                homo = np.hstack([pos, np.ones((len(pos), 1))])
                wpos = (world @ homo.T).T[:, :3]
                idx = indices_by_accessor[prim["indices"]] if "indices" in prim else list(range(len(pos)))
                for k in range(0, len(idx), 3):
                    a, b, c = idx[k], idx[k + 1], idx[k + 2]
                    if flip:
                        b, c = c, b
                    tris.append([float(v) for v in np.concatenate([wpos[a], wpos[b], wpos[c]])])
        for child in node.get("children", []):
            visit(child, world)

    for root in scene["nodes"]:
        visit(root, np.eye(4))
    return tris


def rich_fixture():
    """Two meshes, interleaved attributes, shared accessors, three index widths, non-indexed
    primitive, embedded texture, two materials, node hierarchy (TRS, matrix, reflection, instancing),
    a camera node and a second, non-default scene."""
    b = Bin()
    # Interleaved vertex block: POSITION(12) NORMAL(12) TEXCOORD_0(8) TANGENT(16) COLOR_0(4 x u8 norm) = 52.
    quad = np.array([[0, 0, 0], [2, 0, 0], [2, 1, 0], [0, 1, 0.5]], dtype=np.float32)
    stride = 52
    inter = bytearray()
    for i, p in enumerate(quad):
        inter += struct.pack("<3f", *p) + struct.pack("<3f", 0, 0, 1) + struct.pack("<2f", i * 0.25, 1 - i * 0.25)
        inter += struct.pack("<4f", 1, 0, 0, 1) + bytes([255, 128 + i, 0, 255])
    pad_before = 8  # bufferView starts after 8 unrelated bytes
    b.add(b"\xAA" * pad_before)
    v_inter = b.add(inter)
    idx16 = struct.pack("<6H", 0, 1, 2, 0, 2, 3)
    v_i16 = b.add(b"\x00\x00" + idx16)  # accessor byteOffset 2 inside the view
    idx8 = bytes([0, 2, 1])
    v_i8 = b.add(idx8)
    idx32 = struct.pack("<3I", 3, 2, 1)
    v_i32 = b.add(idx32)
    tri = np.array([[0, 0, 0], [0, 0, 1], [1, 0, 0], [5, 5, 5], [6, 5, 5], [5, 6, 5]], dtype=np.float32)
    v_tri = b.add(tri.tobytes())
    png = png_1x1([10, 200, 30, 255])
    v_png = b.add(png)
    views = [
        {"buffer": 0, "byteOffset": v_inter, "byteLength": len(inter), "byteStride": stride, "target": 34962},
        {"buffer": 0, "byteOffset": v_i16, "byteLength": 2 + len(idx16), "target": 34963},
        {"buffer": 0, "byteOffset": v_i8, "byteLength": len(idx8), "target": 34963},
        {"buffer": 0, "byteOffset": v_i32, "byteLength": len(idx32), "target": 34963},
        {"buffer": 0, "byteOffset": v_tri, "byteLength": tri.nbytes, "target": 34962},
        {"buffer": 0, "byteOffset": v_png, "byteLength": len(png)},
    ]
    accessors = [
        {"bufferView": 0, "byteOffset": 0, "componentType": 5126, "count": 4, "type": "VEC3",
         "min": [0, 0, 0], "max": [2, 1, 0.5]},
        {"bufferView": 0, "byteOffset": 12, "componentType": 5126, "count": 4, "type": "VEC3"},
        {"bufferView": 0, "byteOffset": 24, "componentType": 5126, "count": 4, "type": "VEC2"},
        {"bufferView": 0, "byteOffset": 32, "componentType": 5126, "count": 4, "type": "VEC4"},
        {"bufferView": 0, "byteOffset": 48, "componentType": 5121, "normalized": True, "count": 4, "type": "VEC4"},
        {"bufferView": 1, "byteOffset": 2, "componentType": 5123, "count": 6, "type": "SCALAR"},
        {"bufferView": 2, "componentType": 5121, "count": 3, "type": "SCALAR"},
        {"bufferView": 3, "componentType": 5125, "count": 3, "type": "SCALAR"},
        {"bufferView": 4, "componentType": 5126, "count": 6, "type": "VEC3", "min": [0, 0, 0], "max": [6, 6, 5]},
    ]
    attrs = {"POSITION": 0, "NORMAL": 1, "TEXCOORD_0": 2, "TANGENT": 3, "COLOR_0": 4}
    doc = {
        "asset": {"version": "2.0", "generator": "geokit gen_glb_fixtures.py"},
        "buffers": [{"byteLength": len(b.data)}],
        "bufferViews": views,
        "accessors": accessors,
        "images": [{"bufferView": 5, "mimeType": "image/png"}],
        "samplers": [{}],
        "textures": [{"source": 0, "sampler": 0}],
        "materials": [
            {"pbrMetallicRoughness": {"baseColorTexture": {"index": 0}}},
            {"pbrMetallicRoughness": {"baseColorFactor": [1, 0, 0, 1]}, "doubleSided": True},
        ],
        "meshes": [
            {"primitives": [
                {"attributes": attrs, "indices": 5, "material": 0},
                {"attributes": attrs, "indices": 6, "material": 1},  # shares the POSITION accessor
                {"attributes": attrs, "indices": 7},
            ]},
            {"primitives": [{"attributes": {"POSITION": 8}, "material": 1}]},  # non-indexed
        ],
        "cameras": [{"type": "perspective", "perspective": {"yfov": 0.8, "znear": 0.1}}],
        "nodes": [
            {"name": "root", "translation": [1000.5, -20.25, 3.0], "rotation": [0, 0.7071067811865476, 0, 0.7071067811865476],
             "children": [1, 2, 3]},
            {"name": "quad", "mesh": 0, "scale": [2.0, 0.5, 1.5]},
            {"name": "mirrored", "mesh": 0, "scale": [-1.0, 1.0, 1.0], "translation": [0, 10, 0], "children": [4]},
            {"name": "camera", "camera": 0, "translation": [0, 0, 10]},
            {"name": "matrix", "mesh": 1,
             "matrix": [0, 1, 0, 0, -1, 0, 0, 0, 0, 0, 1, 0, 7, 8, 9, 1]},
            {"name": "otherSceneOnly", "mesh": 1, "translation": [-500, 0, 0]},
        ],
        "scenes": [{"nodes": [5]}, {"nodes": [0]}],
        "scene": 1,
    }
    pos_quad = quad
    expected = flatten(doc, {0: pos_quad, 8: tri},
                       {5: [0, 1, 2, 0, 2, 3], 6: [0, 2, 1], 7: [3, 2, 1]})
    return glb(doc, b.data), expected


def simple_doc(extra_accessor=None, extra_view=None, prim=None, nodes=None, top=None, binary=None):
    pos = np.array([[0, 0, 0], [1, 0, 0], [0, 1, 0]], dtype=np.float32).tobytes()
    data = bytearray(binary if binary is not None else pos + struct.pack("<3H", 0, 1, 2) + b"\x00\x00")
    doc = {
        "asset": {"version": "2.0"},
        "buffers": [{"byteLength": len(data)}],
        "bufferViews": [{"buffer": 0, "byteOffset": 0, "byteLength": 36, "target": 34962},
                        {"buffer": 0, "byteOffset": 36, "byteLength": 6, "target": 34963}],
        "accessors": [{"bufferView": 0, "componentType": 5126, "count": 3, "type": "VEC3",
                       "min": [0, 0, 0], "max": [1, 1, 0]},
                      {"bufferView": 1, "componentType": 5123, "count": 3, "type": "SCALAR"}],
        "meshes": [{"primitives": [prim or {"attributes": {"POSITION": 0}, "indices": 1}]}],
        "nodes": nodes or [{"mesh": 0}],
        "scenes": [{"nodes": [0]}],
        "scene": 0,
    }
    if extra_view:
        doc["bufferViews"].append(extra_view)
    if extra_accessor:
        doc["accessors"].append(extra_accessor)
    if top:
        for k, v in top.items():
            if v is None:
                doc.pop(k, None)
            else:
                doc[k] = v
    return doc, data


def invalid_fixtures():
    """Each must be rejected with IllegalArgumentException (never a partial mesh). The shared base
    document is itself valid (written as valid-base.glb); each case changes one thing that is either
    invalid glTF or valid glTF outside the static reader's supported subset."""
    cases = {}

    def add(name, **kw):
        doc, data = simple_doc(**kw)
        cases[name] = glb(doc, data)

    add("sparse_accessor", prim={"attributes": {"POSITION": 2}, "indices": 1},
        extra_accessor={"bufferView": 0, "componentType": 5126, "count": 3, "type": "VEC3",
                        "sparse": {"count": 1, "indices": {"bufferView": 1, "componentType": 5123},
                                   "values": {"bufferView": 0}}})
    add("draco_required", top={"extensionsUsed": ["KHR_draco_mesh_compression"],
                               "extensionsRequired": ["KHR_draco_mesh_compression"]})
    add("quantized_positions", prim={"attributes": {"POSITION": 2}, "indices": 1},
        extra_accessor={"bufferView": 1, "componentType": 5123, "count": 1, "type": "VEC3"})
    add("external_buffer", top={"buffers": [{"byteLength": 44, "uri": "geometry.bin"}]})
    add("lines_mode", prim={"attributes": {"POSITION": 0}, "indices": 1, "mode": 1})
    add("index_out_of_range", binary=np.array([[0, 0, 0], [1, 0, 0], [0, 1, 0]], dtype=np.float32).tobytes()
        + struct.pack("<3H", 0, 1, 3) + b"\x00\x00")
    add("accessor_past_view", prim={"attributes": {"POSITION": 2}, "indices": 1},
        extra_accessor={"bufferView": 0, "byteOffset": 4, "componentType": 5126, "count": 3, "type": "VEC3"})
    add("misaligned_stride", prim={"attributes": {"POSITION": 2}},
        extra_view={"buffer": 0, "byteOffset": 0, "byteLength": 36, "byteStride": 13},
        extra_accessor={"bufferView": 2, "componentType": 5126, "count": 2, "type": "VEC3"})
    add("index_view_with_stride", prim={"attributes": {"POSITION": 0}, "indices": 2},
        extra_view={"buffer": 0, "byteOffset": 36, "byteLength": 6, "byteStride": 2},
        extra_accessor={"bufferView": 2, "componentType": 5123, "count": 3, "type": "SCALAR"})
    add("node_cycle", nodes=[{"mesh": 0, "children": [1]}, {"children": [0]}])
    add("bad_scene_node", top={"scenes": [{"nodes": [7]}]})
    add("bad_default_scene", top={"scene": 3})
    add("morph_targets", prim={"attributes": {"POSITION": 0}, "indices": 1, "targets": [{"POSITION": 0}]})
    add("skinned_node", nodes=[{"mesh": 0, "skin": 0}], top={"skins": [{"joints": [0]}]})
    add("non_unit_quaternion", nodes=[{"mesh": 0, "rotation": [0, 0, 0, 2]}])
    add("projective_matrix", nodes=[{"mesh": 0, "matrix": [1, 0, 0, 0.5, 0, 1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1]}])
    add("string_count", prim={"attributes": {"POSITION": 2}, "indices": 1},
        extra_accessor={"bufferView": 0, "componentType": 5126, "count": "3", "type": "VEC3"})
    add("buffer_longer_than_bin", top={"buffers": [{"byteLength": 4096}]})
    add("missing_asset_version", top={"asset": {"generator": "x"}})
    add("version_1", top={"asset": {"version": "1.0"}})
    add("animation_present", top={"animations": [{"channels": [], "samplers": []}]})
    add("not_multiple_of_three", binary=np.array([[0, 0, 0], [1, 0, 0], [0, 1, 0]], dtype=np.float32).tobytes()
        + struct.pack("<3H", 0, 1, 2) + b"\x00\x00",
        prim={"attributes": {"POSITION": 2}},
        extra_accessor={"bufferView": 0, "componentType": 5126, "count": 2, "type": "VEC3"})
    add("missing_position", prim={"attributes": {"NORMAL": 0}, "indices": 1})
    add("missing_buffers", top={"buffers": None})
    nan = bytearray(np.array([[0, 0, 0], [1, 0, 0], [0, 1, 0]], dtype=np.float32).tobytes())
    nan[0:4] = struct.pack("<I", 0x7FC00000)
    add("nan_position", binary=bytes(nan) + struct.pack("<3H", 0, 1, 2) + b"\x00\x00")
    return cases


def main():
    if sys.version_info < (3, 10):
        raise SystemExit("python 3.10+ required")
    os.makedirs(OUT, exist_ok=True)
    data, tris = rich_fixture()
    with open(os.path.join(OUT, "rich-scene.glb"), "wb") as f:
        f.write(data)
    invalid = invalid_fixtures()
    base_doc, base_data = simple_doc()
    with open(os.path.join(OUT, "valid-base.glb"), "wb") as f:
        f.write(glb(base_doc, base_data))
    for name, blob in sorted(invalid.items()):
        with open(os.path.join(OUT, "invalid-" + name.replace("_", "-") + ".glb"), "wb") as f:
            f.write(blob)
    expected = {
        "generator": "gen_glb_fixtures.py",
        "numpy": np.__version__,
        "richScene": {"file": "rich-scene.glb", "triangles": [[repr(v) for v in t] for t in tris]},
        "invalid": sorted("invalid-" + n.replace("_", "-") + ".glb" for n in invalid),
    }
    with open(os.path.join(OUT, "expected.json"), "w", encoding="utf-8", newline="\n") as f:
        json.dump(expected, f, indent=1, sort_keys=True)
        f.write("\n")
    print("wrote", len(invalid) + 1, "GLBs,", len(tris), "expected triangles")


if __name__ == "__main__":
    main()
