"""Plate-loaded machines in the lat station's finish (pipeline step after the kit towers).

  python3 tools/fit_app3d_kit_plate_machines.py <viewer stage>

The Gemini builders (fit_app3d_ga/gb/gd/pulldowns, ...) got the plate machines' mechanisms right
but leave them as flat gray JSON. This step redraws every part of each machine in TARGETS as WGM2
overlay records with the kit parts from app3d_tower_kit (restyle_part): charcoal powder-coat tubes,
chrome horns/rods, the lat cushion and roller, yellow adjust pins, lower-red lever arms, and the
app's printed bumpers for loaded and stored plates. Each record rides its part's original track
inside the part's own local box, so pivots, motion, contact faces and the human clips are untouched;
the JSON stays as it is (hands, live-plate and grip tools keep reading it).

Loaded plates become the first records (two per plate, plateOverlays order) so the viewer's live
plate load keeps working. FILL machines already carry an earlier upgrade's overlay (printed plates,
some pads); only the parts it left as flat gray JSON are appended to it, in the same finish. Stored plates the viewer already prints (stored_plate_<kg>kg_*) are left alone.
check_app3d_kit_plate_machines.py proves the result.
"""
from __future__ import annotations

import argparse
import json
from pathlib import Path
import re
import struct
import sys

import numpy as np

TOOLS = Path(__file__).resolve().parent
sys.path.insert(0, str(TOOLS))
sys.path.insert(0, str(TOOLS / "viewer3d"))

from app3d_tower_kit import record_spans, row, restyle_part, MAT_CHROME, MAT_PLATE_FACE  # noqa: E402
from part_registry import MAT_FRAME  # noqa: E402
from selector_tower import CHARCOAL, COAT  # noqa: E402
from scene_plates import fit as fit_plate  # noqa: E402
from upgrade_app3d_adjust_bench import catalog_records  # noqa: E402
from upgrade_app3d_machines import PartCatalogPacker, decompose_frames, load_wgp2_human_frames, pack_clip  # noqa: E402

# Plate-loaded machines rebuilt as plain gray JSON (no overlay of their own). Not the intended
# designs (machine_lateral_raise, single_arm_machine_lateral_raise, machine_fly) and no pin machine.
TARGETS = [
    "chest_press_variants~m=incline_plate",
    "chest_press_variants~m=lying_incline",
    "chest_press_variants~m=plate",
    "hack_squat",
    "high_row_plate",
    "high_row_plate~m=single",
    "leg_press_45",
    "lever_pulldown~m=plate",
    "lever_pulldown~m=plate_single",
    "plate_row",
    "plate_row~m=single",
    "pulldown_machine~m=plate",
    "seated_calf",
    "shoulder_press_machine",
    "tbar_row_machine",
    "viking_press",
    "smith_close_grip_bench_press",
    "smith_incline_bench_press",
    "single_leg_press",
]
# Plate machines an earlier upgrade already overlays in part (printed plates, some frame and pads):
# the parts it left as flat gray JSON are appended to that overlay in the same kit finish.
FILL = [
    "chest_press_variants~m=decline",
    "chest_press_variants~m=flat_bench",
    "chest_press_variants~m=lying_decline",
    "chest_supported_tbar",
    "hip_thrust_machine",
    "leg_press_calf",
    "meadows_row",
    "pendulum_squat",
    "pullover_machine",
    "shrug_machine",
    "tbar_row_landmine",
    "wide_pulldown_machine",
    "smith_decline_close_grip_bench_press",
    "smith_flat_bench_press",
    "smith_jm_press",
    "smith_seated_shoulder_press",
    "smith_shoulder_press",
    "smith_squat",
    "landmine_press",
    "landmine_shoulder_press",
    "single_arm_landmine_press",
]
# The older Smith machines' earlier overlay paints the whole frame in the lat's lower red; the two
# rebuilt Smith presses are charcoal and coat. Those red frame records get the kit colours here
# (header bytes only: same parts, tracks and material).
SMITH_RED_FRAMES = [k for k in FILL if k.startswith("smith_")]
FREE_PLATE = re.compile(r"^(?:plate|bumper(?:_plate)?|light_plate|weight_plate|loaded_plate(?:_-?1)?|loaded_45lb_plate|"
                        r"light_back_plate|plate_\d+kg|pendulum_loading_plate)$")
VIEWER_STORED = re.compile(r"^stored_plate_\d+(?:\.\d+)?kg(?:_|$)")  # the viewer prints these itself
STORED = re.compile(r"^stored_plate")
base = lambda o: re.sub(r"\.\d+$", "", o["name"])  # noqa: E731


def local_dir(obj, world_vec):
    m = np.asarray(obj["m"][0]).reshape(4, 4)
    d = world_vec @ np.linalg.inv(m[:3, :3])
    return d / (np.linalg.norm(d) + 1e-12)


def world0(obj):
    m = np.asarray(obj["m"][0]).reshape(4, 4)
    return np.asarray(obj["verts"]).reshape(-1, 3) @ m[:3, :3] + m[3, :3]


def plate_rows(obj, source):
    key, pos, quats, sc = fit_plate(obj, source)
    return [dict(row(obj["name"], part["v"], part["t"], [.86, .87, .88] if slot else [1, 1, 1],
                     MAT_CHROME if slot else MAT_PLATE_FACE, True, pos, quats, sc),
                 uv=part["uv"] if slot == 0 else None)
            for slot, part in enumerate(source[key])]


def rgb8(c):
    return bytes(min(255, max(0, round(x * 255))) for x in c)


def part_extents(stock: bytes):
    """Local box size of every part in parts.bin (WGC2)."""
    _, n = struct.unpack_from("<4sI", stock)
    off, out = 8, []
    for _ in range(n):
        nv, nt, flags, *f = struct.unpack_from("<HHB3x6f", stock, off)
        off += 32
        q = np.frombuffer(stock, "<u2", nv * 3, off).reshape(nv, 3).astype(float)
        off += nv * 6 + nt * 6 + (nv * 4 if flags & 2 else 0)
        out.append(np.ptp(q, 0) * np.asarray(f[3:]))
    return out


def recolor_red_frames(blob: bytes, upto: int, extents) -> tuple[bytes, int]:
    """Kit colours for the first `upto` records' red frame paint: thin brackets charcoal, members coat
    (the plate_kit_role rule). Only rgb bytes change."""
    out, n = bytearray(blob), 0
    for k, (a, _) in enumerate(record_spans(blob)):
        if k >= upto:
            break
        pid, r, g, b, mat = struct.unpack_from("<H3BB", blob, a)
        if mat != MAT_FRAME or not (r > 100 and g < 40 and b < 40):
            continue
        sc = np.abs(struct.unpack_from("<3f", blob, a + 10 + 28))
        out[a + 2:a + 5] = rgb8(CHARCOAL if np.sort(extents[pid] * sc)[0] < .045 else COAT)
        n += 1
    return bytes(out), n


def build(view: Path, key: str, source, done=frozenset()):
    """Rows for every part of `key` except the indices in `done` (already overlaid by an earlier step).
    Loaded plates lead (two rows each) only on a fresh clip; in fill mode they are already printed."""
    raw = json.loads((view / "data" / f"{key}.json").read_text())
    human = load_wgp2_human_frames(view / "human_v5" / f"{key}.bin")
    assert human is not None, f"{key}: no posed body"
    body = human[0]
    objs = raw["objects"]
    loaded = [] if done else [i for i, o in enumerate(objs) if FREE_PLATE.match(base(o)) and len(o["m"]) > 1]
    rows, spans, targets = [], [], {}
    for i in loaded:
        r = plate_rows(objs[i], source)
        rows += r
        spans.append([i, len(r)])
        targets[str(i)] = objs[i]["name"]
    roles = {}
    for i, o in enumerate(objs):
        if i in loaded or i in done or VIEWER_STORED.match(base(o)):
            continue
        if FREE_PLATE.match(base(o)) and len(o["m"]) > 1:
            raise SystemExit(f"{key}: loaded plate {o['name']} is not in the earlier plate overlay")
        if STORED.match(base(o)) or FREE_PLATE.match(base(o)):
            r, role = plate_rows(o, source), "plate"
        else:
            pos, quats, sc = decompose_frames(o["m"])
            w = world0(o)
            c = (w.min(0) + w.max(0)) / 2
            near = body[np.argmin(np.linalg.norm(body - c, axis=1))]
            toward = local_dir(o, near - c)
            # A roller's capped end is the one away from the machine's mid-plane (x = 0).
            ax = np.argmax(np.ptp(np.asarray(o["verts"]).reshape(-1, 3), axis=0))
            e = np.zeros(3)
            e[ax] = 1
            m = np.asarray(o["m"][0]).reshape(4, 4)
            outer = 1 if (e @ m[:3, :3])[0] * np.sign(c[0] or 1) >= 0 else -1
            role, r = restyle_part(o, pos, quats, sc, toward, outer)
        roles[role] = roles.get(role, 0) + 1
        rows += r
        spans.append([i, len(r)])
        targets[str(i)] = o["name"]
    plates = {str(i): objs[i]["name"] for i in loaded}
    print(f"{key}: {len(targets)}/{len(objs) - len(done)} parts -> {len(rows)} records "
          + ", ".join(f"{k} {v}" for k, v in sorted(roles.items())) + f", {len(loaded)} loaded plates")
    return raw, rows, dict(targets=targets, count=len(rows), plateKit=spans), plates


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("view", type=Path)
    parser.add_argument("--only", nargs="*", help="limit to these clip keys (development)")
    args = parser.parse_args()
    view, data = args.view, args.view / "data"
    manifest = json.loads((data / "wgm_manifest.json").read_text())
    source = json.loads((TOOLS / "viewer3d" / "scene_plate_source.json").read_text())
    stock = (data / "parts.bin").read_bytes()
    magic, count = struct.unpack_from("<4sI", stock)
    indices = {p: i for i, p in enumerate(catalog_records(stock))}
    extra, writes = [], {}
    extents = part_extents(stock)
    def pack(key, raw, rows):
        for r in rows:
            packer = PartCatalogPacker()
            packer.add(r["verts"], r["tris"], r["smooth"], uv=r.get("uv"))
            part = packer.build_bytes()[8:]
            if part not in indices:
                indices[part] = count + len(extra)
                extra.append(part)
            r["part_id"] = indices[part]
        return pack_clip(key, raw["acts"], rows)[0]

    for key in [k for k in TARGETS if not args.only or k in args.only]:
        if not (data / f"{key}.json").exists():
            raise SystemExit(f"{key}: clip missing from {view}")
        for section in ("machineOverlays", "plateOverlays"):
            if key in manifest.get(section, {}):
                raise SystemExit(f"{key}: already has {section}; this step expects the plain builder output")
        assert key not in manifest["clips"] and not (data / f"{key}.wgm").exists(), f"{key}: stale .wgm"
        raw, rows, overlay, plates = build(view, key, source)
        writes[data / f"{key}.wgm"] = pack(key, raw, rows)
        manifest.setdefault("machineOverlays", {})[key] = overlay
        if plates:
            manifest.setdefault("plateOverlays", {})[key] = plates
        manifest["clips"] = sorted(set(manifest["clips"]) | {key})
    for key in [k for k in FILL if not args.only or k in args.only]:
        old = manifest.get("machineOverlays", {}).get(key)
        assert old and "plateKit" not in old and "plateKitFill" not in old and key in manifest["clips"], \
            f"{key}: expected the earlier upgrade's overlay"
        done = frozenset(int(i) for i in [*old["targets"], *old.get("covered", {})])
        raw, rows, overlay, _ = build(view, key, source, done)
        prev = (data / f"{key}.wgm").read_bytes()
        assert struct.unpack_from("<H", prev, 6)[0] == old["count"], f"{key}: overlay out of step with its .wgm"
        if key in SMITH_RED_FRAMES:
            prev, n = recolor_red_frames(prev, old["count"], extents)
            print(f"{key}: {n} red frame records -> kit charcoal/coat")
        blob = pack(key, raw, rows)
        off = 8 + 4 * len(raw["acts"])
        assert prev[:6] == blob[:6] and prev[8:off] == blob[8:off], f"{key}: overlay timeline differs"
        writes[data / f"{key}.wgm"] = prev[:6] + struct.pack("<H", old["count"] + len(rows)) + prev[8:] + blob[off:]
        old["plateKitFill"] = [old["count"], overlay["plateKit"]]
        old["targets"].update(overlay["targets"])
        old["count"] += len(rows)
    for target, payload in writes.items():
        target.write_bytes(payload)
    (data / "parts.bin").write_bytes(struct.pack("<4sI", magic, count + len(extra)) + stock[8:] + b"".join(extra))
    (data / "wgm_manifest.json").write_text(json.dumps(manifest, separators=(",", ":")))
    print(f"plate kit: {len(writes)} machines, +{len(extra)} shared parts")


if __name__ == "__main__":
    main()
