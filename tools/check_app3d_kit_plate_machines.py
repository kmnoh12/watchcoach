"""Prove fit_app3d_kit_plate_machines.py: kit finish on every plate machine, nothing moved.

  python3 tools/check_app3d_kit_plate_machines.py <viewer stage>

For each machine in TARGETS it decodes the WGM2 overlay and parts.bin and checks:
  * every JSON part (except stored plates the viewer prints itself) is replaced, no flat gray (mat 0) record;
  * the overlay matches the viewer's merge rules (count, names, loaded plates first in plateOverlays order);
  * every record keeps its part's frame count and, at the first, middle and last frame, mapped back
    through the part's own matrix, stays inside the part's local box (+1.5 mm) -- so pivots, tracks, contact faces and body clearance cannot change;
    cushions and rollers fill that box (contact face within 1.5 mm);
  * grips and adjust pins keep their exact mesh;
  * loaded plates sit on a loading sleeve's axis (the viewer's 18 mm rule) at every frame;
  * the older Smith machines keep no red frame paint from their earlier overlay (kit charcoal/coat).
"""
from __future__ import annotations

import json
from pathlib import Path
import re
import struct
import sys

import numpy as np
from scipy.spatial.transform import Rotation

TOOLS = Path(__file__).resolve().parent
sys.path.insert(0, str(TOOLS))
sys.path.insert(0, str(TOOLS / "viewer3d"))

from fit_app3d_kit_plate_machines import FILL, FREE_PLATE, SMITH_RED_FRAMES, TARGETS, VIEWER_STORED, base  # noqa: E402
from app3d_tower_kit import plate_kit_role, record_spans  # noqa: E402
from part_registry import MAT_FRAME, MAT_LEGACY, MAT_PAD, MAT_PLATE_FACE  # noqa: E402

SLEEVE = re.compile(r"^(?:sleeve|horn|loading_sleeve|load_sleeve|horn_sleeve|plate_sleeve|loading_horn(?:_-?1)?|"
                    r"load_horn|plate_horn|pendulum_loading_horn)$")


def parts_table(path: Path):
    blob = path.read_bytes()
    magic, n = struct.unpack_from("<4sI", blob)
    assert magic == b"WGC2"
    off, out = 8, []
    for _ in range(n):
        nv, nt, flags, *f = struct.unpack_from("<HHB3x6f", blob, off)
        off += 32
        q = np.frombuffer(blob, "<u2", nv * 3, off).reshape(nv, 3).astype(float)
        off += nv * 6 + nt * 6 + (nv * 4 if flags & 2 else 0)
        out.append(np.asarray(f[:3]) + q * np.asarray(f[3:]))
    assert off == len(blob), "unreadable parts.bin"
    return out


def records(path: Path):
    blob = path.read_bytes()
    _, frames, _ = struct.unpack_from("<4sHH", blob)
    out = []
    for a, _ in record_spans(blob):
        pid, r, g, b, mat, flags, nf = struct.unpack_from("<H3BBBxH", blob, a)
        f = np.asarray(struct.unpack_from("<10f", blob, a + 10))
        pos, quat, sc = np.tile(f[:3], (nf, 1)), np.tile(f[3:7], (nf, 1)), np.tile(f[7:], (nf, 1))
        off = a + 50
        if nf > 1:
            k = nf - 1
            pos[1:] += np.cumsum(np.frombuffer(blob, "<i2", 3 * k, off).reshape(k, 3), 0) / 1e4
            off += 6 * k
            if not flags & 2:
                quat[1:] += np.cumsum(np.frombuffer(blob, "<i2", 4 * k, off).reshape(k, 4), 0) / 32767
                off += 8 * k
            if not flags & 1:
                sc[1:] += np.cumsum(np.frombuffer(blob, "<i2", 3 * k, off).reshape(k, 3), 0) / 1e4
        out.append(dict(pid=pid, mat=mat, rgb=(r, g, b), pos=pos, quat=quat, sc=sc))
    return out


def json_world(obj, f):
    m = np.asarray(obj["m"][min(f, len(obj["m"]) - 1)]).reshape(4, 4)
    return np.asarray(obj["verts"]).reshape(-1, 3) @ m[:3, :3] + m[3, :3]


def rec_world(rec, verts, f):
    f = min(f, len(rec["pos"]) - 1)
    return Rotation.from_quat(rec["quat"][f]).apply(verts * rec["sc"][f]) + rec["pos"][f]


def check(view: Path):
    data = view / "data"
    manifest = json.loads((data / "wgm_manifest.json").read_text())
    table = parts_table(data / "parts.bin")
    errors, tol = [], .0015
    for key in TARGETS + FILL:
        raw = json.loads((data / f"{key}.json").read_text())
        objs = raw["objects"]
        overlay = manifest.get("machineOverlays", {}).get(key)
        fill = key in FILL
        if not overlay or ("plateKitFill" if fill else "plateKit") not in overlay or key not in manifest["clips"]:
            errors.append(f"{key}: no plate-kit overlay")
            continue
        recs = records(data / f"{key}.wgm")
        targets = {**overlay["targets"], **overlay.get("covered", {})}
        start, spans = overlay["plateKitFill"] if fill else (0, overlay["plateKit"])
        recs = recs[:len(recs) - overlay.get("plateDetails", 0)]   # fit_app3d_plate_details.py appends after the kit
        if overlay["count"] - overlay.get("plateDetails", 0) != len(recs) or start + sum(n for _, n in spans) != len(recs):
            errors.append(f"{key}: overlay count {overlay['count']} != {len(recs)} records")
            continue
        missing = [o["name"] for i, o in enumerate(objs) if str(i) not in targets and not VIEWER_STORED.match(base(o))]
        if missing:
            errors.append(f"{key}: parts still flat gray: {missing}")
        if any(objs[int(i)]["name"] != nm for i, nm in targets.items()):
            errors.append(f"{key}: target names out of step")
        plates = manifest.get("plateOverlays", {}).get(key, {})
        order = sorted(plates, key=int)
        if not fill and [str(i) for i, _ in spans[:len(order)]] != order or \
                any(r["mat"] != MAT_PLATE_FACE for r in recs[:2 * len(order):2]):
            errors.append(f"{key}: loaded plates are not the overlay's leading pairs")
        if any(r["mat"] == MAT_LEGACY for r in recs[start:]):
            errors.append(f"{key}: flat gray record")
        if key in SMITH_RED_FRAMES:
            red = sum(r["mat"] == MAT_FRAME and r["rgb"][0] > 100 and r["rgb"][1] < 40 for r in recs)
            if red:
                errors.append(f"{key}: {red} red frame records left")
        sleeves = [o for o in objs if SLEEVE.match(base(o))]
        at = start
        for i, count in spans:
            obj, mine = objs[i], recs[at:at + count]
            at += count
            frames = len(obj["m"])
            if any(len(r["pos"]) != frames for r in mine):
                errors.append(f"{key}: {obj['name']} track length changed")
                continue
            role = "plate" if str(i) in plates or mine[0]["mat"] == MAT_PLATE_FACE else plate_kit_role(obj)[0]
            for f in sorted({0, frames // 2, frames - 1}):
                w = json_world(obj, f)
                lo, hi = w.min(0), w.max(0)
                pts = np.vstack([rec_world(r, table[r["pid"]], f) for r in mine])
                if role == "plate":
                    c = (pts.min(0) + pts.max(0)) / 2
                    if np.linalg.norm(c - (lo + hi) / 2) > .002:
                        errors.append(f"{key}: plate {obj['name']} moved at frame {f}")
                    continue
                # Back into the part's own frame at this frame: the record must ride the same track
                # and stay inside the part's local box (a tilted box's world AABB would hide that).
                m = np.asarray(obj["m"][f]).reshape(4, 4)
                pts = (pts - m[3, :3]) @ np.linalg.inv(m[:3, :3])
                v = np.asarray(obj["verts"]).reshape(-1, 3)
                lo, hi = v.min(0), v.max(0)
                if (pts.min(0) < lo - tol).any() or (pts.max(0) > hi + tol).any():
                    errors.append(f"{key}: {obj['name']} grows out of its box at frame {f} "
                                  f"by {1000 * max((lo - pts.min(0)).max(), (pts.max(0) - hi).max()):.1f} mm")
                if any(r["mat"] == MAT_PAD for r in mine) and \
                        (np.abs(pts.min(0) - lo).max() > tol or np.abs(pts.max(0) - hi).max() > tol):
                    errors.append(f"{key}: cushion {obj['name']} does not fill its contact box")
            if role in ("grip", "pin"):
                v = np.asarray(obj["verts"]).reshape(-1, 3)
                got = table[mine[0]["pid"]]
                if len(mine) != 1 or got.shape != v.shape or np.abs(got - v).max() > 5e-4:
                    errors.append(f"{key}: {role} {obj['name']} mesh changed")
        live = [i for i in order if FREE_PLATE.match(base(objs[int(i)])) and len(objs[int(i)]["m"]) > 1]
        for i in live:
            plate = objs[int(i)]
            for f in range(len(plate["m"])):
                c = json_world(plate, f)
                pc = (c.min(0) + c.max(0)) / 2
                ok = False
                for s in sleeves:
                    w = json_world(s, min(f, len(s["m"]) - 1))
                    sc = (w.min(0) + w.max(0)) / 2
                    ext = np.ptp(w, 0)
                    axis = np.zeros(3)
                    axis[np.argmax(ext)] = 1
                    m = np.asarray(s["m"][min(f, len(s["m"]) - 1)]).reshape(4, 4)
                    lv = np.ptp(np.asarray(s["verts"]).reshape(-1, 3), 0)
                    e = np.zeros(3)
                    e[np.argmax(lv)] = 1
                    axis = e @ m[:3, :3]
                    axis /= np.linalg.norm(axis)
                    d = pc - sc
                    along = d @ axis
                    if np.linalg.norm(d - along * axis) < .018 and abs(along) < lv.max() / 2 + .025:
                        ok = True
                if not ok:
                    errors.append(f"{key}: loaded plate {plate['name']} off its sleeve at frame {f}")
                    break
        print(f"  {key}: {len(spans)} parts in kit finish ({len(recs) - start} records), "
              f"{len(live)} loaded plates on sleeves")
    if errors:
        print("\n".join(errors))
        raise SystemExit(f"plate kit check failed ({len(errors)})")
    print(f"plate kit check OK: {len(TARGETS)} machines + {len(FILL)} filled in")


if __name__ == "__main__":
    check(Path(sys.argv[1]))
