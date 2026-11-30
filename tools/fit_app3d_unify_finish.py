"""One palette for every machine: off-palette leftovers from earlier upgrades in the lat station's kit finish.

  python3 tools/fit_app3d_unify_finish.py <viewer3d stage>            # unify, then check
  python3 tools/fit_app3d_unify_finish.py <viewer3d stage> --check    # check only

Pipeline step after fit_app3d_pin_details.py. The lat pulldown station is the style reference
(work/unify_audit_20261201/AUDIT.md lists what differed). Earlier upgrades left a few paints the kit
does not use: a lemon pop-pin yellow (242,184,10) beside the kit's amber (250,156,4), mint pins
and storage horns (76,199,158; pins -> amber, chrome horns -> kit chrome), blue-gray and mid-gray frame tubes (27,38,46 / 56,59,66 / 133,140,153) and light
satin-silver members (158,163,173 / 107,110,117). Each such record gets the kit colour and preset
in place (header bytes only: same part, same track), by the kit rule: tubes and plates thicker than
45 mm in the black coat, thinner brackets in charcoal, thin round rods chrome.

Camera: the viewer merges static records into one mesh per (preset, colour, smooth) and leaves meshes
under 8 cm tall out of the opening framing (floor mats, low rails). Recoloured records would join other
colour groups and change which meshes count, so the opening camera could move. To keep it, each old
colour group gets its own kit shade (the kit colour +-1..3 on blue, invisible) and is never merged with
untouched records; a sub-group that would turn flat inside a taller old group takes its sibling's shade.

Benches, racks and free-weight stations: every JSON part still drawn flat gray (seat posts, rails, mounts,
back pads, foot caps, j-cups, mint adjust pins, belts) becomes a WGM2 record with the same geometry and track
in the kit finish (fit_app3d_kit_finish.record + roles); the few stretched straps that cannot ride a rigid
track keep their JSON mesh in the kit colour. Converted parts get their own kit shades by the same camera rule
(moving parts alone, standing parts per colour, low parts in clusters under 8 cm).

Old tinted shroud windows (an earlier lower-tower upgrade) that still stand around a kit tower are
deleted: the kit tower replaced them.

No geometry, motion, pin facing, stack or camera changes. Never touched: the lat reference stations
(lat_pulldown~*), the lateral raise machines and machine fly (intended designs).
"""
from __future__ import annotations

import argparse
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

from app3d_tower_kit import record_spans  # noqa: E402
from fit_app3d_kit_finish import FINISH as KIT_FINISH, VIEWER_NAMED, base as kit_base, kit_role, record as kit_record  # noqa: E402
from fit_app3d_kit_plate_machines import STORED  # noqa: E402
from fit_app3d_pin_details import decode_parts  # noqa: E402
from upgrade_app3d_machines import PartCatalogPacker, pack_clip  # noqa: E402
from fit_app3d_kit_plate_machines import part_extents, rgb8  # noqa: E402
from upgrade_app3d_adjust_bench import catalog_records  # noqa: E402
from part_registry import MAT_ACCENT, MAT_CHROME, MAT_FRAME, MAT_RUBBER, MAT_SELECTOR_WINDOW  # noqa: E402
from selector_tower import CHARCOAL, COAT, RUBBER, STEEL, YELLOW  # noqa: E402

UNTOUCHED = ("lat_pulldown~", "lateral_raise_machine", "pec_deck~m=fly")
ACCENT_FROM = {(242, 184, 10), (76, 199, 158)}            # lemon and mint pins -> kit amber
FRAME_FROM = {(27, 38, 46), (56, 59, 66), (158, 163, 173), (107, 110, 117), (133, 140, 153)}
KIT_WINDOW = (94, 94, 94)


def untouched(key):
    return key.startswith(UNTOUCHED)


def header(blob, a):
    pid, r, g, b, mat = struct.unpack_from("<H3BB", blob, a)
    sc = np.abs(struct.unpack_from("<3f", blob, a + 10 + 28))
    return pid, (r, g, b), mat, sc


def frame_finish(size):
    """Kit finish for a recoloured member from its sorted local size (m)."""
    if size[1] < .036 and size[2] > 3 * size[1] and abs(size[0] - size[1]) < .004:
        return STEEL, MAT_CHROME                       # thin round rod
    return (CHARCOAL if size[0] < .045 else COAT), MAT_FRAME


def tower_boxes(overlay):
    out = []
    for t in overlay.get("kitTowers", []):
        x, y = t["axis"]
        out.append((np.array([x - .45, y - .45]), np.array([x + .45, y + .45])))
    return out


def stale_windows(blob, spans, extents, overlay):
    """Indices of tinted (non-kit) window records whose footprint overlaps a kit tower."""
    boxes = tower_boxes(overlay)
    out = []
    for k, (a, _) in enumerate(spans):
        pid, rgb, mat, sc = header(blob, a)
        if mat != MAT_SELECTOR_WINDOW or rgb == KIT_WINDOW or not boxes:
            continue
        pos = np.asarray(struct.unpack_from("<3f", blob, a + 10))
        half = extents[pid] * sc / 2
        r = np.linalg.norm(half[:2])
        if any(np.all(pos[:2] + r > lo) and np.all(pos[:2] - r < hi) for lo, hi in boxes):
            out.append(k)
    return out


FLAT = .08   # index.html isFlat(): a mesh under 8 cm tall is left out of the opening framing


def target(rgb, mat, size):
    """Kit (colour, preset) for an off-palette record, or None to leave it."""
    if rgb in ACCENT_FROM and mat == MAT_CHROME:   # mint chrome storage horns: plain chrome
        return STEEL, MAT_CHROME
    if rgb in ACCENT_FROM:
        return YELLOW, MAT_ACCENT
    if rgb in FRAME_FROM and mat != MAT_SELECTOR_WINDOW:
        if mat in (MAT_CHROME, MAT_RUBBER):      # keep the part's own preset, kit shade
            return (STEEL if mat == MAT_CHROME else RUBBER), mat
        return frame_finish(size)
    return None


def records(blob, spans, catalog):
    """Per record: rgb, preset, smooth, static?, z range (static only), pid, scale."""
    out = []
    for a, _ in spans:
        pid, r, g, b, mat, flags, nf = struct.unpack_from("<H3BBBxH", blob, a)
        f = np.asarray(struct.unpack_from("<10f", blob, a + 10))
        verts, smooth = catalog[pid]
        z = None
        if nf == 1:
            w = Rotation.from_quat(f[3:7]).apply(verts * f[7:]) + f[:3]
            z = (w[:, 2].min(), w[:, 2].max())
        out.append(dict(a=a, pid=pid, rgb=(r, g, b), mat=mat, smooth=smooth, static=nf == 1, z=z,
                        size=np.sort(np.ptp(verts, 0) * np.abs(f[7:]))))
    return out


def flat(group):
    zs = [r["z"] for r in group]
    return max(z[1] for z in zs) - min(z[0] for z in zs) < FLAT


def plan_colours(recs):
    """{record index: (rgb bytes, preset)} keeping the viewer's static draw groups as they were."""
    want = {i: t for i, r in enumerate(recs) if (t := target(r["rgb"], r["mat"], r["size"]))}
    if not want:
        return {}
    groups = {}
    for i in want:
        r = recs[i]
        groups.setdefault((r["mat"], r["rgb"], r["smooth"], r["static"]), []).append(i)
    for key, members in groups.items():
        if not key[3]:
            continue
        old_flat = flat([recs[i] for i in members])
        subs = {}
        for i in members:
            subs.setdefault((tuple(want[i][0]), want[i][1]), []).append(i)
        tall = [t for t, m in subs.items() if not flat([recs[i] for i in m])]
        for t, m in subs.items():
            if not old_flat and flat([recs[i] for i in m]) and t not in tall:
                for i in m:          # would drop out of the framing: ride with a taller sibling
                    want[i] = tall[0]
    used = {(r["mat"], r["rgb"], r["smooth"]) for i, r in enumerate(recs) if i not in want}
    shade, out = {}, {}
    for i in sorted(want):
        r = recs[i]
        color, preset = want[i]
        base = tuple(rgb8(color))
        gk = (r["mat"], r["rgb"], r["smooth"], r["static"], base, preset)
        if gk not in shade:
            for k in (0, 1, -1, 2, -2, 3, -3, 4, -4):
                rgb = (base[0], base[1], min(255, max(0, base[2] + k)))
                if (preset, rgb, r["smooth"]) not in used:
                    break
            else:
                raise SystemExit(f"no free kit shade for {base}")
            used.add((preset, rgb, r["smooth"]))
            shade[gk] = rgb
        out[i] = (shade[gk], preset)
    return out


ACCENT_NAME = re.compile(r"(?:^|_)(?:angle_pin|brace_pin|locking_pin|roller_pin|pivot_adjuster)$")
RUBBER_NAME = re.compile(r"foot_cap|j_cup_(?:lip|bed)|height_hole|cradle|belt_(?:strap|band)|dip_belt|hip_belt|strap|band$")
PAD_NAME = re.compile(r"elbow_support|thigh_support|rounded_decline_back|hip_pad_wrap")
CHROME_NAME = re.compile(r"screw|bolt|buckle|chain|attachment|shackle|safety_pin|telescopic_brace|height_insert|loading_bar"
                         r"|horn_root|dumbbell_hub|plate_hub|grip_mark|belt_clevis|lever_pivot_collar")


def flat_role(name, color, local):
    """Kit role for a leftover flat-gray JSON part of a bench, rack or free-weight station."""
    b = kit_base(name)
    if ACCENT_NAME.search(b):
        return "accent"          # adjust pins were mint: the kit's amber pop pin
    if PAD_NAME.search(b):
        return "pad"
    if CHROME_NAME.search(b):
        return "chrome"
    if RUBBER_NAME.search(b):
        return "rubber"
    return kit_role(name, color, local)


def flat_parts(raw, overlay):
    hidden = {int(i) for i in [*overlay["targets"], *overlay.get("covered", {})]}
    return [i for i, o in enumerate(raw["objects"]) if i not in hidden and o["tris"]
            and not VIEWER_NAMED.match(kit_base(o["name"])) and not STORED.match(kit_base(o["name"]))]


def shades(used, base, n):
    """`n` fresh (rgb) shades of `base` (kit colour +-1..6 on green/blue) not in `used`."""
    out = []
    for dg in (0, 1, -1, 2, -2, 3, -3):
        for db in (0, 1, -1, 2, -2, 3, -3, 4, -4, 5, -5, 6, -6):
            rgb = (base[0], min(255, max(0, base[1] + dg)), min(255, max(0, base[2] + db)))
            if rgb not in used:
                out.append(rgb)
                used.add(rgb)
                if len(out) == n:
                    return out
    raise SystemExit(f"no free kit shades near {base}")


def world_z(row):
    from scipy.spatial.transform import Rotation as R
    zs = [R.from_quat(q).apply(row["verts"] * s)[:, 2] + p[2] for p, q, s in zip(row["pos"], row["quats"], row["sc"])]
    return min(z.min() for z in zs), max(z.max() for z in zs)


def flat_rows(raw, picked, used_keys):
    """Kit rows for the flat JSON parts, coloured so the viewer's draw groups keep the opening framing:
    each moving part alone, standing static parts together per colour, low (<8 cm) static parts in
    clusters that stay under 8 cm. No group shares a colour with an existing record."""
    objs = raw["objects"]
    rows, sheared = [], []
    for i in picked:
        o = objs[i]
        local = np.asarray(o["verts"], float).reshape(-1, 3)
        role = flat_role(o["name"], o["color"], local)
        try:
            r = kit_record(o, role, tol=1.5e-3)   # a few sheared links: under 1.5 mm
        except AssertionError:
            # Stretched straps (shear per frame) cannot ride a rigid WGM2 track: they stay JSON in the kit colour.
            o["color"] = [*KIT_FINISH[role][0], *o["color"][3:]]
            sheared.append(i)
            continue
        r["z"] = world_z(r)
        r["moving"] = len(r["pos"]) > 1
        rows.append(r)
    groups = {}
    for k, r in enumerate(rows):
        base = tuple(rgb8(r["color"]))
        if r["moving"]:
            groups[("move", k, base, r["mat"])] = [k]
        elif r["z"][1] - r["z"][0] >= FLAT:
            groups.setdefault(("tall", base, r["mat"]), []).append(k)
        else:
            groups.setdefault(("low", base, r["mat"]), []).append(k)
    final = []
    for key, members in groups.items():
        if key[0] != "low":
            final.append((key[-2], key[-1], members))
            continue
        cluster, lo = [], None          # greedy z clusters under 8 cm
        for k in sorted(members, key=lambda k: rows[k]["z"][0]):
            z0, z1 = rows[k]["z"]
            if cluster and max(z1, hi) - lo >= FLAT:
                final.append((key[1], key[2], cluster))
                cluster = []
            if not cluster:
                lo, hi = z0, z1
            hi = max(hi, z1)
            cluster.append(k)
        if cluster:
            final.append((key[1], key[2], cluster))
    for base, mat, members in final:
        used = {rgb for m, rgb in used_keys if m == mat}
        rgb = shades(used, base, 1)[0]
        used_keys.add((mat, rgb))
        for k in members:
            rows[k]["color"] = [c / 255 for c in rgb]
    return rows, sheared


def add_flat(view, manifest, stock, key, raw, overlay, blob, extra, indices):
    """Append kit rows for the clip's flat JSON parts; returns (new blob, rows added)."""
    picked = flat_parts(raw, overlay)
    if not picked:
        return blob, 0
    spans = record_spans(blob)
    used = {(blob[a + 5], tuple(blob[a + 2:a + 5])) for a, _ in spans}
    rows, sheared = flat_rows(raw, picked, used)
    if sheared:
        (view / "data" / f"{key}.json").write_text(json.dumps(raw, separators=(",", ":")))
        overlay["unifyJsonRecolored"] = len(sheared)
        picked = [i for i in picked if i not in sheared]
    if not rows:
        return blob, 0
    count = struct.unpack_from('<4sI', stock)[1]
    for r in rows:
        packer = PartCatalogPacker()
        packer.add(r['verts'], r['tris'], r['smooth'])
        part = packer.build_bytes()[8:]
        if part not in indices:
            indices[part] = count + len(extra)
            extra.append(part)
        r['part_id'] = indices[part]
    new, _, _ = pack_clip(key, raw['acts'], rows)
    off = 8 + 4 * len(raw['acts'])
    assert len(spans) == overlay['count'] and blob[8:off] == new[8:off], f'{key}: overlay out of step'
    overlay['count'] += len(rows)
    overlay['targets'].update({str(i): raw['objects'][i]['name'] for i in picked})
    overlay['unifyFlat'] = len(rows)
    return blob[:6] + struct.pack('<H', overlay['count']) + blob[8:] + new[off:], len(rows)


def unify(view):
    data = view / "data"
    manifest = json.loads((data / "wgm_manifest.json").read_text())
    stock = (data / "parts.bin").read_bytes()
    extents = part_extents(stock)
    catalog = [(v, bool(struct.unpack_from("<HHB", rec)[2] & 1))
               for v, rec in zip(decode_parts(stock), catalog_records(stock))]
    overlays = manifest["machineOverlays"]
    magic, count = struct.unpack_from("<4sI", stock)
    indices = {p: i for i, p in enumerate(catalog_records(stock))}
    extra = []
    total = {"accent": 0, "frame": 0, "window": 0, "flat": 0}
    for key in sorted(manifest["clips"]):
        if untouched(key):
            continue
        path = data / f"{key}.wgm"
        blob = path.read_bytes()
        spans = record_spans(blob)
        recs = records(blob, spans, catalog)
        out, n = bytearray(blob), {"accent": 0, "frame": 0}
        for i, (rgb, preset) in plan_colours(recs).items():
            a = recs[i]["a"]
            out[a + 2:a + 5] = bytes(rgb)
            out[a + 5] = preset
            n["accent" if preset == MAT_ACCENT else "frame"] += 1
        drop = stale_windows(blob, spans, extents, overlays.get(key, {})) if key in overlays else []
        if drop:
            keep = [s for k, s in enumerate(spans) if k not in drop]
            body = b"".join(bytes(out[a:b]) for a, b in keep)
            head = bytes(out[:spans[0][0]])
            out = bytearray(head[:6] + struct.pack("<H", len(keep)) + head[8:] + body)
            overlays[key]["count"] -= len(drop)
            overlays[key]["unifyDroppedWindows"] = len(drop)
            total["window"] += len(drop)
        added = 0
        if key in overlays and not overlays[key].get("kitTowers"):   # pin machines: fit_app3d_kit_finish.py
            raw = json.loads((data / f"{key}.json").read_text())
            out, added = add_flat(view, manifest, stock, key, raw, overlays[key], bytes(out), extra, indices)
            out = bytearray(out)
            total["flat"] += added
        if n["accent"] or n["frame"] or drop or added:
            path.write_bytes(bytes(out))
            if key in overlays and (n["accent"] or n["frame"]):
                overlays[key]["unifyRecolored"] = n["accent"] + n["frame"]
            total["accent"] += n["accent"]
            total["frame"] += n["frame"]
            print(f"{key}: {n['accent']} pins, {n['frame']} members in the kit finish"
                  + (f", {len(drop)} stale tower windows deleted" if drop else "")
                  + (f", {added} flat gray parts in the kit finish" if added else ""))
    (data / "parts.bin").write_bytes(struct.pack("<4sI", magic, count + len(extra)) + stock[8:] + b"".join(extra))
    (data / "wgm_manifest.json").write_text(json.dumps(manifest, separators=(",", ":")))
    print(f"unify: {total['accent']} pin records, {total['frame']} member records recoloured, "
          f"{total['window']} stale windows deleted, {total['flat']} flat gray parts converted")


def check(view):
    data = view / "data"
    manifest = json.loads((data / "wgm_manifest.json").read_text())
    extents = part_extents((data / "parts.bin").read_bytes())
    overlays = manifest["machineOverlays"]
    bad = []
    for key in sorted(manifest["clips"]):
        if untouched(key):
            continue
        blob = (data / f"{key}.wgm").read_bytes()
        spans = record_spans(blob)
        if key in overlays and overlays[key]["count"] != len(spans):
            bad.append(f"{key}: overlay count {overlays[key]['count']} != {len(spans)} records")
        left = [header(blob, a)[1] for a, _ in spans if header(blob, a)[1] in ACCENT_FROM | FRAME_FROM
                and header(blob, a)[2] != MAT_SELECTOR_WINDOW]
        if left:
            bad.append(f"{key}: {len(left)} off-palette records left {sorted(set(left))}")
        if key in overlays and not overlays[key].get("kitTowers"):
            raw = json.loads((data / f"{key}.json").read_text())
            kit = {tuple(rgb8(c)) for c, _ in KIT_FINISH.values()}
            left = [i for i in flat_parts(raw, overlays[key]) if tuple(rgb8(raw["objects"][i]["color"][:3])) not in kit]
            if left:
                bad.append(f"{key}: {len(left)} flat gray JSON parts left")
        if key in overlays and stale_windows(blob, spans, extents, overlays[key]):
            bad.append(f"{key}: a tinted old window still stands around the kit tower")
    for line in bad:
        print("FAIL", line)
    if bad:
        raise SystemExit(f"unify check failed on {len(bad)} issue(s)")
    print(f"unify check: {len(manifest['clips'])} clips on the kit palette (lat references and intended designs untouched)")


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("view", type=Path)
    ap.add_argument("--check", action="store_true")
    args = ap.parse_args()
    if not args.check:
        unify(args.view)
    check(args.view)


if __name__ == "__main__":
    main()
