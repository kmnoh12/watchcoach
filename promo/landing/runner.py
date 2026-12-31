"""홍보 페이지 유산소 장면: 앱 뷰어의 러닝머신 코드를 그대로 묶어 web/run/에 넣는다.

저장소 맨 위에서: python promo/landing/runner.py <esbuild 실행 파일>
앱 원본(tools/viewer3d)은 읽기만 한다. 러닝머신이나 몸이 바뀌면 다시 돌린다.
"""
import json
import re
import shutil
import struct
import subprocess
import sys
from pathlib import Path

REPO = Path(__file__).resolve().parents[2]
SRC, OUT, TMP = REPO / "tools/viewer3d", REPO / "web/run", REPO / "work/landing/runner"
read = lambda p: p.read_text(encoding="utf-8")


def cut(text, start, end):
    a = text.index(start)
    return text[a:text.index(end, a)]


def treadmill_only(source, target):
    """앱 기구 묶음에서 러닝머신만 남긴다."""
    data = source.read_bytes()
    n = struct.unpack("<I", data[12:16])[0]
    j, blob = json.loads(data[20:20 + n]), data[28 + n:]
    root = next(i for i in j["scenes"][0]["nodes"] if j["nodes"][i]["name"] == "P_treadmill")

    def keep(old, table):
        return table.setdefault(old, len(table))
    nodes, meshes, mats, texs, imgs, accs, views = ({} for _ in range(7))
    order = [root]
    for i in order:
        keep(i, nodes)
        order += j["nodes"][i].get("children", [])
    new = {"asset": j["asset"], "scene": 0, "scenes": [{"nodes": [0]}], "samplers": j.get("samplers", [])}
    new["nodes"] = [{**j["nodes"][i], **({"children": [nodes[c] for c in j["nodes"][i]["children"]]} if "children" in j["nodes"][i] else {}),
                     **({"mesh": keep(j["nodes"][i]["mesh"], meshes)} if "mesh" in j["nodes"][i] else {})} for i in nodes]
    new["meshes"] = []
    for m in list(meshes):
        mesh = json.loads(json.dumps(j["meshes"][m]))
        for p in mesh["primitives"]:
            p["attributes"] = {k: keep(v, accs) for k, v in p["attributes"].items()}
            p["indices"] = keep(p["indices"], accs)
            p["material"] = keep(p["material"], mats)
        new["meshes"].append(mesh)

    def textures(o):
        for k, v in o.items():
            if isinstance(v, dict):
                if k.lower().endswith("texture"):
                    v["index"] = keep(v["index"], texs)
                textures(v)
    new["materials"] = [json.loads(json.dumps(j["materials"][m])) for m in mats]
    for m in new["materials"]:
        textures(m)
    new["textures"] = [{**j["textures"][t], "source": keep(j["textures"][t]["source"], imgs)} for t in texs]
    new["images"] = [{**j["images"][i], "bufferView": keep(j["images"][i]["bufferView"], views)} for i in imgs]
    new["accessors"] = [{**j["accessors"][a], "bufferView": keep(j["accessors"][a]["bufferView"], views)} for a in accs]
    body, new["bufferViews"] = b"", []
    for v in views:
        old = j["bufferViews"][v]
        at = old.get("byteOffset", 0)
        new["bufferViews"].append({**old, "byteOffset": len(body)})
        body += blob[at:at + old["byteLength"]]
        body += b"\0" * (-len(body) % 4)
    new["buffers"] = [{"byteLength": len(body)}]
    if j.get("extensionsUsed"):
        new["extensionsUsed"] = j["extensionsUsed"]
    head = json.dumps(new, separators=(",", ":")).encode()
    head += b" " * (-len(head) % 4)
    target.write_bytes(struct.pack("<4sII", b"glTF", 2, 28 + len(head) + len(body)) + struct.pack("<I4s", len(head), b"JSON") + head
                       + struct.pack("<I4s", len(body), b"BIN\0") + body)


page = read(SRC / "index.html")
muscles = json.loads(re.search(r'<script type="application/json" id="muscle-faces">([\s\S]*?)</script>', read(SRC / "human_stats.html"))[1])
body = json.loads(read(SRC / "body_v7.json"))
watch = json.loads(read(SRC / "watch_v5.json"))
OUT.mkdir(exist_ok=True)
TMP.mkdir(parents=True, exist_ok=True)
(OUT / "body.json").write_text(json.dumps({
    "base": {k: body[k] for k in ("rest", "triangles", "bone_names", "joints", "weights")},
    "watch": watch, "muscles": muscles}, separators=(",", ":"), ensure_ascii=False), encoding="utf-8")
for name in ("cycles.json", "hands.json"):
    (OUT / name).write_text(json.dumps(json.loads(read(SRC / "cardio" / name)), separators=(",", ":")), encoding="utf-8")
for name in ("machines.glb", "machines_en.glb"):
    treadmill_only(SRC / "cardio" / name, OUT / name)

# 앱 뷰어 페이지에서 필요한 부분만 그대로 옮긴다
parts = "\n".join([
    cut(page, "const BODY_GREY", "let musclePromise"),
    cut(page, "function fetchMuscles()", "// ---------- left-wrist watch").replace('fetch("muscle_targets.json").then(r => r.ok ? r.json() : {})', "({})")
        .replace('fetch("human_stats.html").then(r => r.ok ? r.text() : "")', "store.muscles")
        .replace("const block = page.match(/<script type=\"application\\/json\" id=\"muscle-faces\">([\\s\\S]*?)<\\/script>/);", "")
        .replace("if (!block) return null;", "").replace("const data = JSON.parse(block[1]), P", "const data = page, P"),
    cut(page, "function fetchWatch()", "const wa =").replace('fetch("human_v5/watch.json").then(r => r.ok ? r.json() : null)', "Promise.resolve(store.watch)"),
    cut(page, "function anchorBasis(", "function placeWatch("),
    cut(page, "function projectExtent(", "function exerciseView("),
    cut(page, "const transitionBind = {", "const morphRigs"),
])
assert "human_stats" not in parts and "block" not in parts
TEMPLATE = read(REPO / "promo/landing/runner.js")
entry = TMP / "entry.js"
entry.write_text(TEMPLATE.replace("/*VIEWER*/", parts), encoding="utf-8")
subprocess.run(["node", sys.argv[1], str(entry), "--bundle", "--minify", "--format=esm", "--target=es2022", "--legal-comments=inline",
                f"--alias:three={(SRC / 'three/three.module.min.js').as_posix()}", f"--alias:cardio={(SRC / 'cardio/cardio.js').as_posix()}",
                # 앱 뷰어는 주소의 lang으로 기계 글씨를 고른다. 페이지는 lang.js가 정한 언어를 넘긴다
                "--define:location.search=RUN_LANG", f"--outfile={OUT / 'run.js'}"], check=True)
# 루틴 장면의 폰 두 대. 폰 모델(phone.glb)은 phone_glb.py로 뽑는다
subprocess.run(["node", sys.argv[1], str(REPO / "promo/landing/phones.js"), "--bundle", "--minify", "--format=esm", "--target=es2022", "--legal-comments=inline",
                f"--alias:three={(SRC / 'three/three.module.min.js').as_posix()}", f"--alias:gltf-loader={(SRC / 'cardio/loaders/GLTFLoader.js').as_posix()}",
                f"--outfile={OUT / 'phones.js'}"], check=True)
for f in sorted(OUT.iterdir()):
    print(f.name, f.stat().st_size // 1024, "KB")
