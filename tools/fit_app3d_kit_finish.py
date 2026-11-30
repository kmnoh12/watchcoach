"""Give every pin machine's own parts (frame, arms, pads, hardware) the shared kit finish.

  python3 tools/fit_app3d_kit_finish.py <viewer3d stage>            # convert, then check
  python3 tools/fit_app3d_kit_finish.py <viewer3d stage> --check    # check only

Why they were flat gray: the viewer draws every JSON object that no WGM2 overlay replaces with
`mat 0` (flat-shaded MeshLambert in the object's own color). The Gemini rebuilds left their frames,
arms and pads as such JSON objects (mid-gray colors), and their builders deleted the old WGM records,
so only the kit tower (WGM2) got real material presets. A few earlier upgrades also painted frame
tubes satin silver or gray (158,163,173 / 117,128,130 / 107,110,117), which reads light gray beside the black kit; those records are recolored
in place (thick tubes -> frame, thin rods -> chrome).

This step keeps every shape and motion exactly: each remaining JSON object becomes a WGM2 record with
the same vertices, triangles and per-frame transform, and the overlay marks the object as replaced
(`targets`). Only color and material preset change, from one kit palette (selector_tower.py): black
powder coat frame, charcoal hardware, chrome axles/rods/fasteners, black rubber cables/grips/feet,
yellow pop pins, dark upholstered pads; strongly red parts keep the lat station's red. Normals are split
at sharp edges, so round tubes shade smooth and boxes stay crisp.

Objects the viewer drives by name (stack plates and pin, plate horns, collars, loose plates) and parts
that ride on the selector stroke next to the pin stay as they are. Never touched: the lateral raise machines and
machine fly (not pin machines here), the plate-loaded machines (no kit tower), lat_pulldown~g=mag and
standing_calf (another worker's).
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

from app3d_tower_kit import record_spans, wgm_materials, world  # noqa: E402
from part_registry import MAT_ACCENT, MAT_CHROME, MAT_FRAME, MAT_PAD, MAT_RUBBER  # noqa: E402
from scene_lat_parts import palette  # noqa: E402
from selector_tower import CHARCOAL, COAT, RUBBER, STEEL, YELLOW  # noqa: E402
from upgrade_app3d_adjust_bench import catalog_records  # noqa: E402
from upgrade_app3d_machines import PartCatalogPacker, decompose_frames, pack_clip, strip_fake_animation  # noqa: E402

SKIP = {"lat_pulldown~g=mag", "standing_calf",
        "lateral_raise_machine", "lateral_raise_machine~m=single", "pec_deck~m=fly"}
PAD_COLOR = tuple(palette()["pad"])
RED = tuple(palette()["lower_red"])
FINISH = {  # kit role -> (color, preset)
    "frame": (COAT, MAT_FRAME), "hardware": (CHARCOAL, MAT_FRAME), "chrome": (STEEL, MAT_CHROME),
    "rubber": (RUBBER, MAT_RUBBER), "accent": (YELLOW, MAT_ACCENT), "pad": (PAD_COLOR, MAT_PAD),
    "red": (RED, MAT_FRAME),
}
KIT_COLORS = {(tuple(c), m) for c, m in FINISH.values()}

# Names the viewer's load rules read from the JSON (index.html stackPlate/stackPin/stackRod/sleeveName/
# collarName/freePlate/storedPlateWeight/hub): those objects keep their own handling.
VIEWER_NAMED = re.compile(
    r"^(?:(?:selected|rest|resting|unselected)_(?:plate|weight)(?:_\d+)?|mopt_(?:fixed|selected)_plate_\d+|weight(?:_plate)?|slab"
    r"|selector(?:_pin(?:_shaft|_knob)?|_grip)?|pin|selector_(?:rod|stem|lift_rod)|rod"
    r"|sleeve|horn|loading_sleeve|load_sleeve|horn_sleeve|plate_sleeve|loading_horn(?:_-?1)?|load_horn|plate_horn|pendulum_loading_horn"
    r"|collar|plate_collar|sleeve_collar|locking_collar|pendulum_plate_collar"
    r"|plate|bumper(?:_plate)?|light_plate|weight_plate|loaded_plate(?:_-?1)?|loaded_45lb_plate|light_back_plate|plate_\d+kg"
    r"|pendulum_loading_plate|stored_plate_\d+(?:\.\d+)?kg\w*|(?:plate_)?hub)$")

ACCENT = re.compile(r"(?:^|_)(?:pop_pin|lock_pin|adjust_pin|rom_pin|seat_pin|knob|seat_adjust)(?:_|$)")
PAD = re.compile(r"(?:^|_)(?:pad|roller|cushion|bolster|headrest|bed|backrest)(?:_[lr]|_\d+)?$|^(?:seat|back)(?:_[lr])?$")
NOT_PAD = re.compile(r"foot_pad|pad_(?:back|post|brace|sleeve|pin|pop_pin|plate)|_plate$")
CABLE = re.compile(r"cable|wrap|rope_(?:lead|bend|cord)|upper_rope|_lead$|^lead$")
RUBBER_NAME = re.compile(r"foot_pad|rubber|bumper|tread(?!_groove)|shoe|foot_deck|(?:^|_)(?:grip|grips)(?:_[lr]|_\d+)?$"
                         r"|(?:hand|handle|horizontal|vertical|neutral|idle)_grip|grip_bar|grip_[lr]$|detent|height_slot")
CHROME = re.compile(r"axle|pad_pin|shaft|guide_rail|carriage_guide|_inner$|(?:^|_)cap(?:_[lr])?$|grip_cap|collar|handle_(?:end|neck)"
                    r"|bushing|_eye$|eye_plate|lug$|clevis|clamp|cable_anchor|swivel|rope_(?:clip|neck|saddle)|seat_slide"
                    r"|handle_bar|(?:hbar|vbar)_(?:stem|arm)|selector_(?:axle|yoke)|pulley_hub|grip_socket")
WHEEL = re.compile(r"pulley|sheave")
HARDWARE = re.compile(r"hub|pillow|bearing|housing|bracket|mount|gusset|tab$|tab_|socket|sleeve|carriage|cam|disc|drum"
                      r"|counterweight|cw_|_pan|pan$|pedestal|fork|cheek|saddle|groove|knuckle|elbow|joint|stop|plate|stem"
                      r"|backer|_back$|turntable|yoke$|slot")


def base(name):
    return re.sub(r"\.\d+$", "", name).lower().removeprefix("parked_")


def kit_role(name, color, local):
    """Kit role for one JSON object from its name, its local size and (only for red arms) its color."""
    b = base(name)
    size = np.sort(local.max(0) - local.min(0))
    if ACCENT.search(b):
        return "accent"
    if CABLE.search(b) and size[1] <= .036 and not re.search(r"clamp|anchor|clevis|lug|eye|arm$", b):
        return "rubber"
    if PAD.search(b) and not NOT_PAD.search(b):
        return "pad"
    if RUBBER_NAME.search(b) and not re.search(r"grip_(?:cap|knuckle|socket|drop|crossarm|post)|fixed_grip", b):
        return "rubber"
    if CHROME.search(b) and not (re.search(r"cap(?:_[lr])?$", b) and size[2] > .07):
        return "chrome"            # chrome stays on axles, rods and small fasteners (selector_tower.py)
    if WHEEL.search(b) and size[0] < .035 and size[1] > .06 and size[1] / size[2] > .85:
        return "rubber"            # the kit's grooved sheave is black rubber
    r, g, bl = color[:3]
    if r > .5 and g < .3 and bl < .3:
        return "red"
    if HARDWARE.search(b) or size[2] < .16:
        return "hardware"
    return "frame"


def split_sharp(verts, tris, angle=38.0):
    """Duplicate vertices along edges sharper than `angle`, so smooth normals keep crisp box edges."""
    v = np.asarray(verts, float).reshape(-1, 3)
    t = np.asarray(tris, int).reshape(-1, 3)
    fn = np.cross(v[t[:, 1]] - v[t[:, 0]], v[t[:, 2]] - v[t[:, 0]])
    ln = np.linalg.norm(fn, axis=1)
    fn = fn / np.where(ln > 1e-12, ln, 1)[:, None]
    cos = np.cos(np.radians(angle))
    out_v, out_t = [], t.copy()
    incident = [[] for _ in range(len(v))]
    for f, tri in enumerate(t):
        for k, vi in enumerate(tri):
            incident[vi].append((f, k))
    for vi, faces in enumerate(incident):
        groups = []
        for f, k in faces:
            for g in groups:
                if np.dot(fn[g[0][0]], fn[f]) >= cos:
                    g.append((f, k))
                    break
            else:
                groups.append([(f, k)])
        for g in groups:
            idx = len(out_v)
            out_v.append(v[vi])
            for f, k in g:
                out_t[f, k] = idx
    return np.asarray(out_v), out_t.ravel()


def stroke_track(objs):
    plate = next((o for o in objs if o["name"] == "selected_plate_0"), None)
    if plate is None or len(plate["m"]) < 2:
        return None
    return np.asarray(plate["m"])[:, 12:15] - plate["m"][0][12:15]


def pin_center(objs):
    pin = next((o for o in objs if o["name"] == "selector_pin"), None)
    return None if pin is None else world(pin).mean(0)


def rides_pin(obj, track, pin):
    """On the selector stroke and close to the pin: the viewer's live stack may pick it as the pin."""
    if track is None or pin is None or len(obj["m"]) != len(track):
        return False
    d = np.asarray(obj["m"])[:, 12:15] - obj["m"][0][12:15]
    near = np.linalg.norm(world(obj) - pin, axis=1).min() < .15
    return near and np.abs(d[:, 2]).max() > .01 and np.abs(d - track).max() < .002


def record(obj, role):
    """WGM2 row with the object's exact geometry and transforms, in the kit finish of `role`."""
    local = np.asarray(obj["verts"], float).reshape(-1, 3)
    tris = np.asarray(obj["tris"], int).reshape(-1, 3)
    m_list = strip_fake_animation(obj["m"])
    pos, quats, sc = decompose_frames(m_list)
    flip = sc[:, 0] < 0
    if flip.any():
        assert flip.all(), f"{obj['name']}: mirrored on some frames only"
        local = local * [-1, 1, 1]
        tris = tris[:, ::-1]
        sc = sc * [-1, 1, 1]
    # Exactness: rebuilding every frame from (pos, quat, scale) must give the JSON vertices back.
    ref = np.asarray(m_list, float).reshape(-1, 4, 4)
    src = np.asarray(obj["verts"], float).reshape(-1, 3)
    from scipy.spatial.transform import Rotation
    for f in range(len(m_list)):
        want = src @ ref[f, :3, :3] + ref[f, 3, :3]
        got = Rotation.from_quat(quats[f]).apply(local * sc[f]) + pos[f]
        err = np.abs(want - got).max()
        assert err < 2e-4, f"{obj['name']}: transform is not rigid+scale ({err * 1000:.2f} mm)"
    verts, tri = split_sharp(local, tris)
    color, mat = FINISH[role]
    return dict(name=obj["name"], verts=verts, tris=tri, smooth=True, mat=mat, color=list(color),
                pos=pos, quats=quats, sc=sc)


SILVER = {(158, 163, 173), (117, 128, 130), (107, 110, 117)}   # earlier upgraders' satin-silver/gray paint


def recolor_silver(blob, parts):
    """Earlier upgrade records in the old satin-silver paint get the kit finish in place:
    tubes thicker than 35 mm -> black frame, thinner rods -> chrome. Geometry and motion stay byte-equal."""
    out, n = bytearray(blob), 0
    for a, _ in record_spans(blob):
        pid, r, g, b, mat = struct.unpack_from("<H3BB", blob, a)
        if (r, g, b) not in SILVER or mat not in (MAT_FRAME, 2):
            continue
        scale = np.abs(struct.unpack_from("<10f", blob, a + 10)[7:])
        size = np.sort(np.asarray(struct.unpack_from("<6f", parts[pid], 8)[3:]) * 65535 * scale)
        color, preset = FINISH["frame" if size[1] > .035 else "chrome"]
        struct.pack_into("<3BB", out, a + 2, *[round(c * 255) for c in color], preset)
        n += 1
    return bytes(out), n


def pin_machines(view):
    overlays = json.loads((view / "data/wgm_manifest.json").read_text()).get("machineOverlays", {})
    return sorted(k for k, o in overlays.items() if o.get("kitTowers") and k not in SKIP)


def convert(view):
    data = view / "data"
    manifest = json.loads((data / "wgm_manifest.json").read_text())
    stock = (data / "parts.bin").read_bytes()
    magic, count = struct.unpack_from("<4sI", stock)
    indices = {p: i for i, p in enumerate(catalog_records(stock))}
    catalog = list(catalog_records(stock))
    extra, writes, total = [], {}, 0
    for key in pin_machines(view):
        overlay = manifest["machineOverlays"][key]
        wgm = data / f"{key}.wgm"
        prev, silver = recolor_silver(wgm.read_bytes(), catalog)
        if silver:
            writes[wgm] = prev
            overlay["kitFinishRecolored"] = silver
            print(f"{key}: {silver} silver records in the kit finish")
        raw = json.loads((data / f"{key}.json").read_text())
        objs = raw["objects"]
        hidden = {int(i) for i in [*overlay["targets"], *overlay.get("covered", {})]}
        track, pin = stroke_track(objs), pin_center(objs)
        rows, picked = [], []
        for i, o in enumerate(objs):
            if i in hidden or VIEWER_NAMED.match(base(o["name"])) or rides_pin(o, track, pin) or not o["tris"]:
                continue
            local = np.asarray(o["verts"], float).reshape(-1, 3)
            rows.append(record(o, kit_role(o["name"], o["color"], local)))
            picked.append(i)
        if not rows:
            continue
        for r in rows:
            packer = PartCatalogPacker()
            packer.add(r["verts"], r["tris"], r["smooth"])
            part = packer.build_bytes()[8:]
            if part not in indices:
                indices[part] = count + len(extra)
                extra.append(part)
            r["part_id"] = indices[part]
        blob, _, _ = pack_clip(key, raw["acts"], rows)
        off = 8 + 4 * len(raw["acts"])
        assert len(record_spans(prev)) == overlay["count"] and prev[8:off] == blob[8:off], f"{key}: overlay out of step"
        writes[wgm] = prev[:6] + struct.pack("<H", overlay["count"] + len(rows)) + prev[8:] + blob[off:]
        overlay["count"] += len(rows)
        overlay["targets"].update({str(i): objs[i]["name"] for i in picked})
        overlay["kitFinish"] = len(rows)
        total += len(rows)
        print(f"{key}: {len(rows)} parts in the kit finish")
    for target, payload in writes.items():
        target.write_bytes(payload)
    (data / "parts.bin").write_bytes(struct.pack("<4sI", magic, count + len(extra)) + stock[8:] + b"".join(extra))
    (data / "wgm_manifest.json").write_text(json.dumps(manifest, separators=(",", ":")))
    print(f"kit finish: {total} parts on {len(writes)} machines, +{len(extra)} catalog parts")


def check(view):
    """Every drawn part of every pin machine is a WGM2 record (no flat mat-0 JSON part left) and every
    record added here carries a kit color+preset."""
    data = view / "data"
    manifest = json.loads((data / "wgm_manifest.json").read_text())
    keys = pin_machines(view)
    bad = []
    for key in keys:
        overlay = manifest["machineOverlays"][key]
        objs = json.loads((data / f"{key}.json").read_text())["objects"]
        hidden = {int(i) for i in [*overlay["targets"], *overlay.get("covered", {})]}
        track, pin = stroke_track(objs), pin_center(objs)
        flat = [o["name"] for i, o in enumerate(objs) if i not in hidden and o["tris"]
                and not VIEWER_NAMED.match(base(o["name"])) and not rides_pin(o, track, pin)]
        if flat:
            bad.append(f"{key}: still flat gray JSON {flat[:6]}")
        blob = (data / f"{key}.wgm").read_bytes()
        spans = record_spans(blob)
        assert len(spans) == overlay["count"], f"{key}: overlay count {overlay['count']} != {len(spans)} records"
        mats = wgm_materials(data / f"{key}.wgm")
        if 0 in mats:
            bad.append(f"{key}: a WGM record uses the legacy flat material")
        if any(struct.unpack_from("<3B", blob, a + 2) in SILVER and blob[a + 5] in (MAT_FRAME, 2) for a, _ in spans):
            bad.append(f"{key}: old satin-silver frame record left")
        n = overlay.get("kitFinish", 0)
        end = len(spans) - overlay.get("pinDetails", 0)   # fit_app3d_pin_details.py appends after the finish
        for a, _ in spans[end - n:end]:
            r, g, b, mat = struct.unpack_from("<3BB", blob, a + 2)
            if not any((round(c[0] * 255), round(c[1] * 255), round(c[2] * 255)) == (r, g, b) and m == mat
                       for c, m in KIT_COLORS):
                bad.append(f"{key}: record outside the kit palette ({r},{g},{b}) mat {mat}")
                break
    for line in bad:
        print("FAIL", line)
    if bad:
        raise SystemExit(f"kit finish check failed on {len(bad)} issue(s)")
    print(f"kit finish check: {len(keys)} pin machines, every drawn part on a kit material")


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("view", type=Path)
    ap.add_argument("--check", action="store_true")
    args = ap.parse_args()
    if not args.check:
        convert(args.view)
    check(args.view)


if __name__ == "__main__":
    main()
