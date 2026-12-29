#!/usr/bin/env python3
"""Take the three cardio machines out of the gym scene for the exercise viewer.

  python3 tools/build_cardio_machines.py

Writes tools/viewer3d/cardio/machines.glb and machines_en.glb. Also there, edited by hand: the viewer's cardio scripts and hands.json
(the body's points with closed hands, same order as human_v5/base.json).
"""
import json, struct
from pathlib import Path

REPO = Path(__file__).resolve().parents[1]
OUT = REPO / "tools/viewer3d/cardio"
# The gym scene's treadmill screen shows a real maker's name; the app gets the same screen without it.
SCREENS = {"new_redon_led": REPO / "promo/parts/gym_print/treadmill_console_plain.png"}
ENGLISH_SCREENS = {
    **SCREENS,
    "step_console": REPO / "promo/parts/gym_print/step_console_en.png",
    "bike_console": REPO / "promo/parts/gym_print/bike_console_en.png",
}
MACHINES = ["P_treadmill", "Rotating stair climber", "Upright exercise cycle"]


def extract(source: Path, names: list[str], target: Path, screens: dict[str, Path]) -> None:
    raw = source.read_bytes()
    size = struct.unpack_from("<I", raw, 12)[0]
    gltf = json.loads(raw[20:20 + size])
    blob = raw[28 + size:]
    out = {k: [] for k in ("nodes", "meshes", "materials", "textures", "images", "samplers", "accessors", "bufferViews")}
    data = bytearray()
    seen: dict = {}

    def keep(kind, index, make):
        if (kind, index) not in seen:
            item = make(dict(gltf[kind][index]))
            seen[kind, index] = len(out[kind])
            out[kind].append(item)
        return seen[kind, index]

    def view(index):
        def make(v):
            while len(data) % 4:
                data.append(0)
            start = v.get("byteOffset", 0)
            v.update(byteOffset=len(data), buffer=0)
            data.extend(blob[start:start + v["byteLength"]])
            return v
        return keep("bufferViews", index, make)

    def accessor(index):
        def make(a):
            assert "sparse" not in a
            a["bufferView"] = view(a["bufferView"])
            return a
        return keep("accessors", index, make)

    def texture(index):
        def make(t):
            if "sampler" in t:
                t["sampler"] = keep("samplers", t["sampler"], lambda s: s)
            def image(i):
                swap = screens.get(i.get("name"))
                if swap is None:
                    i["bufferView"] = view(i["bufferView"])
                    return i
                data.extend(b"\0" * (-len(data) % 4))
                png = swap.read_bytes()
                out["bufferViews"].append({"buffer": 0, "byteOffset": len(data), "byteLength": len(png)})
                data.extend(png)
                i.update(name=swap.stem, bufferView=len(out["bufferViews"]) - 1)
                return i
            t["source"] = keep("images", t["source"], image)
            return t
        return keep("textures", index, make)

    def material(index):
        def make(m):
            def walk(value):
                if isinstance(value, dict):
                    return {k: ({**v, "index": texture(v["index"])} if k.endswith("Texture") else walk(v)) for k, v in value.items()}
                return value
            return walk(m)
        return keep("materials", index, make)

    def mesh(index):
        def make(m):
            m["primitives"] = [{**p, "attributes": {k: accessor(v) for k, v in p["attributes"].items()},
                                **({"indices": accessor(p["indices"])} if "indices" in p else {}),
                                **({"material": material(p["material"])} if "material" in p else {})}
                               for p in m["primitives"]]
            return m
        return keep("meshes", index, make)

    def node(index):
        def make(n):
            if "mesh" in n:
                n["mesh"] = mesh(n["mesh"])
            if "children" in n:
                n["children"] = [node(c) for c in n["children"]]
            return n
        return keep("nodes", index, make)

    roots = [node(next(i for i, n in enumerate(gltf["nodes"]) if n.get("name") == name)) for name in names]
    result = {k: v for k, v in out.items() if v}
    result.update(asset=gltf["asset"], scene=0, scenes=[{"nodes": roots}], buffers=[{"byteLength": len(data)}])
    if "extensionsUsed" in gltf:
        result["extensionsUsed"] = gltf["extensionsUsed"]
    text = json.dumps(result, separators=(",", ":")).encode()
    text += b" " * (-len(text) % 4)
    data.extend(b"\0" * (-len(data) % 4))
    body = struct.pack("<II", len(text), 0x4E4F534A) + text + struct.pack("<II", len(data), 0x004E4942) + bytes(data)
    target.write_bytes(struct.pack("<III", 0x46546C67, 2, 12 + len(body)) + body)


OUT.mkdir(parents=True, exist_ok=True)
for filename, screens in [("machines.glb", SCREENS), ("machines_en.glb", ENGLISH_SCREENS)]:
    extract(REPO / "promo/sim/public/assets/gym_world.glb", MACHINES, OUT / filename, screens)
    print(filename, (OUT / filename).stat().st_size // 1024, "KB")
