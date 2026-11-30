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

Old tinted shroud windows (an earlier lower-tower upgrade) that still stand around a kit tower are
deleted: the kit tower replaced them.

No geometry, motion, pin facing, stack or camera changes. Never touched: the lat reference stations
(lat_pulldown~*), the lateral raise machines and machine fly (intended designs).
"""
from __future__ import annotations

import argparse
import json
from pathlib import Path
import struct
import sys

import numpy as np
from scipy.spatial.transform import Rotation

TOOLS = Path(__file__).resolve().parent
sys.path.insert(0, str(TOOLS))
sys.path.insert(0, str(TOOLS / "viewer3d"))

from app3d_tower_kit import record_spans  # noqa: E402
from fit_app3d_pin_details import decode_parts  # noqa: E402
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


def unify(view):
    data = view / "data"
    manifest = json.loads((data / "wgm_manifest.json").read_text())
    stock = (data / "parts.bin").read_bytes()
    extents = part_extents(stock)
    catalog = [(v, bool(struct.unpack_from("<HHB", rec)[2] & 1))
               for v, rec in zip(decode_parts(stock), catalog_records(stock))]
    overlays = manifest["machineOverlays"]
    total = {"accent": 0, "frame": 0, "window": 0}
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
        if n["accent"] or n["frame"] or drop:
            path.write_bytes(bytes(out))
            if key in overlays and (n["accent"] or n["frame"]):
                overlays[key]["unifyRecolored"] = n["accent"] + n["frame"]
            total["accent"] += n["accent"]
            total["frame"] += n["frame"]
            print(f"{key}: {n['accent']} pins, {n['frame']} members in the kit finish"
                  + (f", {len(drop)} stale tower windows deleted" if drop else ""))
    (data / "wgm_manifest.json").write_text(json.dumps(manifest, separators=(",", ":")))
    print(f"unify: {total['accent']} pin records, {total['frame']} member records recoloured, "
          f"{total['window']} stale windows deleted")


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
