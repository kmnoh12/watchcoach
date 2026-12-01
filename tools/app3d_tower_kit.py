"""Shared before-style selector tower for the app's pin machines.

The look is the lat station's tower (tools/viewer3d/selector_tower.py): charcoal folded skins,
translucent MAT_SELECTOR_WINDOW leaves, scene castings with printed 5 kg numbers, chrome guide
rods and the yellow selector pin. fit_app3d_kit_towers.py puts it on every pin machine (lat-size
castings, 20 plates); a machine step can also use it directly in four calls:

    kit, pin_z = pin_stack_tower(WIDTH, DEPTH, HEIGHT, PITCH, BED, FIXED, LIFT)
    rows, twins = place_tower(kit, axis_xyz, "+x", lift)        # window side in world axes
    rows.append(segment_row("stack_cable", top_xyz, socket_top(rows), .0048, color))
    bundle = TowerBundle(view); bundle.attach(key, raw, rows, twins, drop_regex); bundle.save()

KIT_RECIPE.md (work/seated_row_restore_20261130) walks a worker through converting a machine.

`rows` become WGM2 records (data/<key>.wgm + parts.bin + manifest machineOverlays); `twins`
are JSON boxes named selected_plate_*/rest_plate_*/selector_pin that the overlay covers, so the
viewer's stackPlate/stackPin rules find the stack and the live 5 kg plates and pin follow the set
weight. attach()/replace() delete the replaced JSON objects and WGM records (never hide them),
renumber overlay slots and record each tower under machineOverlays[key]["kitTowers"];
check_app3d_kit_towers.py proves every pin machine carries this tower, facing the right way.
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

from part_catalog import make_box  # noqa: E402
from part_registry import MAT_FRAME, MAT_RUBBER, MAT_SELECTOR_WINDOW  # noqa: E402
from scene_lat_parts import palette  # noqa: E402
from selector_tower import COAT, block, cylinder, pin_stack_tower  # noqa: E402,F401
from upgrade_app3d_adjust_bench import catalog_records  # noqa: E402
from upgrade_app3d_machines import PartCatalogPacker, load_wgp2_human_frames, pack_clip  # noqa: E402

# Facing decided from the real machine photos (table: "id" or "model key" column, "pin faces" column).
PIN_FACING_FINAL = TOOLS.parent / "work/equipment_fix_20261129/PIN_FACING_FINAL.md"
PHOTO_FACING = {"toward_user": "rider", "user": "rider", "rider": "rider",
                "+x": "+x", "-x": "-x", "+y": "+y", "-y": "-y"}


def final_facing(view: Path, key: str):
    """Photo-decided facing for `key` from PIN_FACING_FINAL.md, or None when it is not listed (yet)."""
    if not PIN_FACING_FINAL.exists():
        return None
    models = json.loads((view / "exercise_models.json").read_text())
    names = {key} | {ex for ex, keys in models.items() if key in (keys if isinstance(keys, list) else [keys])}
    column = None
    for line in PIN_FACING_FINAL.read_text().splitlines():
        cells = [c.strip().strip("`").strip() for c in line.strip().strip("|").split("|")]
        if column is None:
            column = next((i for i, c in enumerate(cells) if c.lower().startswith("pin faces")), None)
            continue
        if len(cells) > column and names & set(cells[:2]):
            value = cells[column].lower()
            if value not in PHOTO_FACING:
                raise ValueError(f"{key}: unsupported pin facing {value!r} in {PIN_FACING_FINAL.name}")
            return PHOTO_FACING[value]
    return None


# The plain Gemini tower (fit_app3d_ga/gc/gd/ge/pulldowns add_weight_stack_tower) must be gone.
GRAY_TOWER = re.compile(r"^(stack_(col|shroud|top_cap|base)\w*|guide_rod_\w+|selector_(pin_knob|rod)|st_\w+_(fl|fr|bl|br))$")
WINDOW_YAW = {"-y": 0, "+x": 90, "+y": 180, "-x": -90}  # turns the kit's local -Y window to that side
TWIN = re.compile(r"(selected|rest)_plate_\d+")


def world(obj, frame=0):
    m = np.asarray(obj["m"][frame]).reshape(4, 4)
    return np.asarray(obj["verts"]).reshape(-1, 3) @ m[:3, :3] + m[3, :3]


def matrices(positions, rotation):
    m = np.tile(np.eye(4), (len(positions), 1, 1))
    m[:, :3, :3] = rotation.as_matrix().T
    m[:, 3, :3] = positions
    return m.reshape(len(positions), 16).tolist()


def stroke(obj, n):
    """Vertical selector stroke (n, 3) of an existing JSON pin or plate, snapped to the WGM 0.1 mm grid."""
    d = np.asarray(obj["m"])[:, 12:15] - obj["m"][0][12:15]
    assert d.shape == (n, 3) and np.abs(d[:, :2]).max() < 5e-4, f"{obj['name']}: stroke is not vertical"
    lift = np.zeros((n, 3))
    lift[:, 2] = np.rint(d[:, 2] * 1e4) / 1e4
    return lift


def row(name, verts, tris, color, mat, smooth, pos, quats, sc=None):
    pos = np.asarray(pos, float).reshape(-1, 3)
    quats = np.asarray(quats, float).reshape(-1, 4)
    if len(quats) == 1 and len(pos) > 1:
        quats = np.tile(quats, (len(pos), 1))
    return dict(name=name, verts=np.asarray(verts), tris=np.asarray(tris).ravel(), smooth=smooth, mat=mat,
                color=list(color), pos=pos, quats=quats, sc=np.ones_like(pos) if sc is None else sc)


def _twin(name, verts, positions, rotation, color):
    v, t = make_box(verts.min(0), verts.max(0))
    return dict(name=name, color=list(color), verts=np.round(v, 6).ravel().tolist(),
                tris=np.asarray(t).ravel().tolist(), m=matrices(positions, rotation))


def place_tower(kit, axis, window, lift, pin_color=(.98, .61, .016)):
    """Kit at the stack axis (floor point), window toward `window`, lift parts on the (n, 3) stroke."""
    rotation = Rotation.from_euler("z", WINDOW_YAW[window], degrees=True)
    quat = rotation.as_quat()
    red = palette()["lower_red"]
    axis = np.asarray(axis, float)
    rows, twins, pin = [], [], []
    for placed in kit:
        sp = placed.part
        pos = axis + rotation.apply(placed.at) + (lift if placed.lift else np.zeros((1, 3)))
        rows.append(row(placed.name, sp.verts, sp.tris, red if placed.name == "anchor" else sp.color,
                        sp.mat_preset, sp.smooth, pos, quat))
        if TWIN.fullmatch(placed.name):
            twins.append(_twin(placed.name, sp.verts, pos, rotation, sp.color))
        elif placed.name in ("selector_knob", "selector_shank"):
            pin.append((sp.verts, np.asarray(placed.at)))
    local = np.vstack([v + at for v, at in pin])
    center = pin[0][1]
    twins.append(_twin("selector_pin", local - center, axis + rotation.apply(center) + lift, rotation, pin_color))
    return rows, twins


def measured_window(pin, plate):
    """World side ('+x'...) an existing stack faces, measured from its selector pin and a casting.

    When a machine's earlier stack already faced the right way, place the kit with this, never a default."""
    d = (world(pin).mean(0) - world(plate).mean(0))[:2]
    i = int(np.argmax(np.abs(d)))
    return ("+" if d[i] > 0 else "-") + "xy"[i]


def socket_top(rows):
    """(n, 3) top of the load socket on the top selected casting: where the stack cable ends."""
    socket = next(r for r in rows if r["name"] == "load_socket")
    return socket["pos"] + [0, 0, socket["verts"][:, 2].max()]


def segment_row(name, a, b, radius, color, mat=MAT_RUBBER):
    """Round cable/rod between two points; either end may be a fixed (3,) or moving (n, 3) point."""
    a, b = np.atleast_2d(a).astype(float), np.atleast_2d(b).astype(float)
    n = max(len(a), len(b))
    a, b = np.broadcast_to(a, (n, 3)), np.broadcast_to(b, (n, 3))
    span = b - a
    aim = np.array([Rotation.align_vectors([d], [[0, 0, 1]])[0].as_quat() for d in span])
    v, t = cylinder(radius, 1.0, 2, 8)
    return row(name, v, t, color, mat, True, a + span / 2, aim,
               np.column_stack([np.ones(n), np.ones(n), np.linalg.norm(span, axis=1)]))


def block_row(name, lo, hi, color=COAT, mat=MAT_FRAME):
    lo, hi = np.asarray(lo, float), np.asarray(hi, float)
    v, t = block(hi - lo, .004)
    return row(name, v, t, color, mat, False, (lo + hi) / 2, [0, 0, 0, 1])


def part_world(r, frame):
    i = min(frame, len(r["pos"]) - 1)
    return Rotation.from_quat(r["quats"][min(i, len(r["quats"]) - 1)]).apply(r["verts"] * r["sc"][i]) + r["pos"][i]


def check_tower(view, key, raw, rows, fixtures=(), window_top=None):
    """Stack rises with the pin, the body never enters the tower, and named fixtures stay outside it."""
    n = len(raw["acts"])
    by = {o["name"]: o for o in raw["objects"]}
    rise = np.asarray(by["selected_plate_0"]["m"])[:, 14] - by["selected_plate_0"]["m"][0][14]
    pin = np.asarray(by["selector_pin"]["m"])[:, 14] - by["selector_pin"]["m"][0][14]
    assert rise.max() > .03 and np.allclose(rise, pin), f"{key}: stack and pin do not rise together"
    assert len(by["rest_plate_0"]["m"]) == 1, f"{key}: resting plates move"
    tower = [r for r in rows if r["mat"] != MAT_RUBBER or r["name"].endswith("_label")]
    human = load_wgp2_human_frames(view / "human_v5" / f"{key}.bin")
    # Compare every body key against both tower extremes. The two caches need
    # not have the same key count (the viewer interpolates them independently).
    assert human is not None and len(human) > 0, f"{key}: no posed body"
    boxes = [(w.min(0) + .001, w.max(0) - .001) for w in
             (part_world(r, f) for r in tower if not r["name"].startswith("crown") for f in {0, len(r["pos"]) - 1})]
    for a, b in boxes:
        assert not np.all((human > a - .01) & (human < b + .01), axis=2).any(), f"{key}: body enters the tower"
    for name in fixtures:
        w = world(by[name])
        assert not any(np.all((w > a) & (w < b), axis=1).any() for a, b in boxes), f"{key}: {name} runs into the tower"
    if window_top is not None:
        assert socket_top(rows)[:, 2].max() + .01 < window_top, f"{key}: top plate rises above the window"
    lo = np.min([a for a, _ in boxes], axis=0)
    hi = np.max([b for _, b in boxes], axis=0)
    print(f"  {key}: tower x {lo[0]:+.3f}..{hi[0]:+.3f} y {lo[1]:+.3f}..{hi[1]:+.3f} z ..{hi[2]:.3f}, "
          f"body clear, stroke {rise.max() * 1000:.0f} mm")


class TowerBundle:
    """Collects tower overlays for one viewer stage and writes them only after every check passed."""

    def __init__(self, view: Path):
        self.view, self.data = view, view / "data"
        self.manifest = json.loads((self.data / "wgm_manifest.json").read_text())
        self.stock = (self.data / "parts.bin").read_bytes()
        self.magic, self.count = struct.unpack_from("<4sI", self.stock)
        self.indices = {p: i for i, p in enumerate(catalog_records(self.stock))}
        self.extra, self.writes = [], {}

    def attach(self, key, raw, rows, twins, drop=None, towers=None):
        """Delete JSON objects whose names match `drop` (if any), add the twins, append `rows` to the overlay.

        A builder that never made the old tower passes drop=None; a later step that replaces one passes a regex.
        """
        names = [o["name"] for o in raw["objects"]]
        if "selected_plate_0" in names:
            raise SystemExit(f"{key}: tower already rebuilt")
        overlays = self.manifest.setdefault("machineOverlays", {})
        overlay = overlays.get(key, {"targets": {}, "count": 0})
        old = {i for i, nm in enumerate(names) if drop and drop.match(nm)}
        assert old or drop is None, f"{key}: nothing to replace"
        assert not old & {int(i) for i in [*overlay["targets"], *overlay.get("covered", {})]}, \
            f"{key}: an overlay batch still targets a replaced object"
        keep = [i for i in range(len(names)) if i not in old]
        renum = {o: k for k, o in enumerate(keep)}
        raw["objects"] = [raw["objects"][i] for i in keep] + twins
        overlay["targets"] = {str(renum[int(i)]): nm for i, nm in overlay["targets"].items()}
        covered = {str(renum[int(i)]): nm for i, nm in overlay.get("covered", {}).items()}
        covered.update({str(len(keep) + j): t["name"] for j, t in enumerate(twins)})
        overlay["covered"] = covered
        assert all(raw["objects"][int(i)]["name"] == nm for i, nm in {**overlay["targets"], **covered}.items())
        for r in rows:
            packer = PartCatalogPacker()
            packer.add(r["verts"], r["tris"], r["smooth"])
            part = packer.build_bytes()[8:]
            if part not in self.indices:
                self.indices[part] = self.count + len(self.extra)
                self.extra.append(part)
            r["part_id"] = self.indices[part]
        blob, tris, _ = pack_clip(key, raw["acts"], rows)
        wgm = self.data / f"{key}.wgm"
        if overlay["count"]:
            prev = wgm.read_bytes()
            off = 8 + 4 * len(raw["acts"])
            assert struct.unpack_from("<H", prev, 6)[0] == overlay["count"] and prev[:6] == blob[:6] \
                and prev[8:off] == blob[8:off], f"{key}: overlay out of step with its .wgm"
            blob = prev[:6] + struct.pack("<H", overlay["count"] + len(rows)) + prev[8:] + blob[off:]
        overlay["count"] += len(rows)
        if towers is not None:
            overlay["kitTowers"] = towers
        overlays[key] = overlay
        self.manifest["clips"] = sorted(set(self.manifest["clips"]) | {key})
        self.writes[wgm] = blob
        self.writes[self.data / f"{key}.json"] = json.dumps(raw, separators=(",", ":")).encode()
        print(f"{key}: removed {len(old)} objects, +{len(rows)} tower records ({tris} tris)")

    def replace(self, key, raw, drop, records, rows, twins, towers):
        """Swap whole old towers: delete JSON objects `drop` (indices) and WGM records `records` (indices
        into the clip's record list), then add the kit `rows`/`twins`. `towers` (axis, window, facing,
        before per tower) is stored on the overlay so check_app3d_kit_towers can prove each one."""
        names = [o["name"] for o in raw["objects"]]
        overlays = self.manifest.setdefault("machineOverlays", {})
        overlay = overlays.get(key, {"targets": {}, "count": 0})
        wgm = self.data / f"{key}.wgm"
        if key not in overlays and key in self.manifest["clips"] and wgm.exists():
            # A whole-machine WGM clip (no JSON drawn): keep it as an overlay that replaces every JSON object.
            overlay = {"targets": {str(i): nm for i, nm in enumerate(names)}, "count": len(record_spans(wgm.read_bytes()))}
        keep = [i for i in range(len(names)) if i not in drop]
        renum = {o: k for k, o in enumerate(keep)}
        raw["objects"] = [raw["objects"][i] for i in keep] + twins
        overlay["targets"] = {str(renum[int(i)]): nm for i, nm in overlay["targets"].items() if int(i) in renum}
        covered = {str(renum[int(i)]): nm for i, nm in overlay.get("covered", {}).items() if int(i) in renum}
        covered.update({str(len(keep) + j): t["name"] for j, t in enumerate(twins)})
        overlay["covered"] = covered
        assert all(raw["objects"][int(i)]["name"] == nm for i, nm in {**overlay["targets"], **covered}.items())
        for r in rows:
            packer = PartCatalogPacker()
            packer.add(r["verts"], r["tris"], r["smooth"])
            part = packer.build_bytes()[8:]
            if part not in self.indices:
                self.indices[part] = self.count + len(self.extra)
                self.extra.append(part)
            r["part_id"] = self.indices[part]
        blob, tris, _ = pack_clip(key, raw["acts"], rows)
        off = 8 + 4 * len(raw["acts"])
        kept = b""
        if overlay["count"]:
            prev = wgm.read_bytes()
            spans = record_spans(prev)
            assert len(spans) == overlay["count"] and prev[8:off] == blob[8:off], f"{key}: overlay out of step"
            kept = b"".join(prev[a:b] for i, (a, b) in enumerate(spans) if i not in records)
            overlay["count"] -= len(records)
        else:
            assert not records
        blob = blob[:6] + struct.pack("<H", overlay["count"] + len(rows)) + blob[8:off] + kept + blob[off:]
        overlay["count"] += len(rows)
        overlay["kitTowers"] = towers
        overlays[key] = overlay
        self.manifest["clips"] = sorted(set(self.manifest["clips"]) | {key})
        self.writes[wgm] = blob
        self.writes[self.data / f"{key}.json"] = json.dumps(raw, separators=(",", ":")).encode()
        print(f"{key}: removed {len(drop)} objects + {len(records)} records, +{len(rows)} tower records ({tris} tris)")

    def save(self):
        for target, payload in self.writes.items():
            target.write_bytes(payload)
        (self.data / "parts.bin").write_bytes(
            struct.pack("<4sI", self.magic, self.count + len(self.extra)) + self.stock[8:] + b"".join(self.extra))
        (self.data / "wgm_manifest.json").write_text(json.dumps(self.manifest, separators=(",", ":")))


def record_spans(blob: bytes):
    """Byte span of every record in a WGM2 clip."""
    magic, frames, count = struct.unpack_from("<4sHH", blob)
    assert magic == b"WGM2"
    off, spans = 8 + 4 * frames, []
    for _ in range(count):
        _, _, _, _, mat, flags, nf = struct.unpack_from("<H3BBBxH", blob, off)
        end = off + 10 + 40
        if nf > 1:
            end += (nf - 1) * (6 + (0 if flags & 2 else 8) + (0 if flags & 1 else 6))
        spans.append((off, end))
        off = end
    assert off == len(blob), "unreadable WGM2"
    return spans


def wgm_materials(path: Path):
    """Material preset of every record in a WGM2 clip."""
    blob = path.read_bytes()
    magic, frames, count = struct.unpack_from("<4sHH", blob)
    assert magic == b"WGM2"
    off, mats = 8 + 4 * frames, []
    for _ in range(count):
        _, _, _, _, mat, flags, nf = struct.unpack_from("<H3BBBxH", blob, off)
        off += 10 + 40
        if nf > 1:
            off += (nf - 1) * (6 + (0 if flags & 2 else 8) + (0 if flags & 1 else 6))
        mats.append(mat)
    assert off == len(blob), f"{path.name}: unreadable WGM2"
    return mats


# ---------------------------------------------------------------------------------------------
# Plate-loaded machine parts: the same finish as the tower above (charcoal powder coat, chrome,
# the lat station's stitched cushion and roller, yellow adjust pins, the lat's lower red for
# lever arms), fitted INSIDE each original part's own local box so pivots, tracks and contact
# faces never move. fit_app3d_kit_plate_machines.py applies them; restyle_part() picks one.
# ---------------------------------------------------------------------------------------------
from part_registry import MAT_ACCENT, MAT_CHROME, MAT_PAD, MAT_PLATE_FACE, MAT_SILVER, is_grip_locked  # noqa: E402
from selector_tower import CHARCOAL, RUBBER, STEEL, YELLOW  # noqa: E402
from part_catalog import make_revolved_profile  # noqa: E402

PLATE_KIT_SATIN = (.30, .31, .32)


def local_box(obj):
    v = np.asarray(obj["verts"]).reshape(-1, 3)
    return v.min(0), v.max(0)


def round_axis(obj):
    """Axis (0/1/2) of a turned part (tube, hub, horn), or None for a box-section part."""
    v = np.asarray(obj["verts"]).reshape(-1, 3)
    lo, hi = local_box(obj)
    ext, c = hi - lo, (lo + hi) / 2
    for k in np.argsort(-np.abs(ext - np.median(ext))):
        a, b = [i for i in range(3) if i != k]
        if abs(ext[a] - ext[b]) > .03 * max(ext[a], ext[b]):
            continue
        r = np.hypot(v[:, a] - c[a], v[:, b] - c[b])
        r = r[r > .5 * r.max()]
        if (r.max() - r.min()) < .04 * r.max():
            return int(k)
    return None


def kit_tube(lo, hi):
    """Box-section frame member with the tower's long rolled highlight edges."""
    size = np.asarray(hi) - np.asarray(lo)
    cross = np.sort(size)[:2].min()
    return block(size, float(np.clip(.12 * cross, .002, .008)), (np.asarray(lo) + hi) / 2)


def kit_turned(lo, hi, axis, segments=20):
    """Turned part (rod, sleeve, hub, axle) with small chamfers so smooth shading stays crisp."""
    lo, hi = np.asarray(lo, float), np.asarray(hi, float)
    c, ext = (lo + hi) / 2, hi - lo
    r = min(ext[i] for i in range(3) if i != axis) / 2
    h = ext[axis] / 2
    k = min(.12 * r, .25 * h, .004)
    v, t = make_revolved_profile([(r - k, -h), (r, -h + k), (r, h - k), (r - k, h)], segments, axis)
    return v + c, t


def kit_pad_parts(lo, hi, top_axis, top_sign):
    """The lat station's stitched cushion (cushion + stitch) filling lo..hi, its top toward top_sign*axis.

    Returns [(verts, tris, color)], or None when the box is too thin for the cushion's seams."""
    from scene_lat_parts import build_seat

    lo, hi = np.asarray(lo, float), np.asarray(hi, float)
    a, b = [i for i in range(3) if i != top_axis]
    ext = hi - lo
    basis = np.zeros((3, 3))
    basis[0, a], basis[1, b], basis[2, top_axis] = 1, 1, top_sign
    flip = np.linalg.det(basis) < 0
    if flip:
        basis[1, b] = -1
    half = np.array([ext[a], ext[b], ext[top_axis]]) / 2
    try:
        parts = build_seat(-half, half)
    except ValueError:
        return None
    out = []
    for p in parts:
        v = np.asarray(p.verts) @ basis + (lo + hi) / 2
        out.append((v, np.asarray(p.tris).reshape(-1, 3), p.color))
    return out


def kit_roller_parts(lo, hi, axis, outer_sign):
    """The lat station's foam roller with rubber caps filling lo..hi; outer_sign picks the capped end."""
    from scene_lat_parts import build_roller

    lo, hi = np.asarray(lo, float), np.asarray(hi, float)
    a, b = [i for i in range(3) if i != axis]
    basis = np.zeros((3, 3))
    basis[0, a], basis[1, b], basis[2, axis] = 1, 1, 1
    if np.linalg.det(basis) < 0:
        basis[1, b] = -1
    half = np.array([(hi - lo)[a], (hi - lo)[b], (hi - lo)[axis]]) / 2
    try:
        parts = build_roller(-half, half, outer_sign)
    except ValueError:
        return None
    return [(np.asarray(p.verts) @ basis + (lo + hi) / 2, np.asarray(p.tris).reshape(-1, 3), p.color, p.mat_preset)
            for p in parts]


PLATE_KIT_PAD = re.compile(r"(?:^|_)(?:pad|roller)(?:_|$)")
PLATE_KIT_NOT_PAD = re.compile(r"foot_pad|rubber_pad|roller_(?:arm|axle)|pad_(?:carrier|arm|cross)")
PLATE_KIT_FLANGE = re.compile(r"flange")
PLATE_KIT_CHROME = re.compile(r"(?:^|_)(?:sleeve|horn|axle|spindle|pin|rod|collar|inner|slide|guide)(?:_|$)")
PLATE_KIT_HARDWARE = re.compile(r"bearing|flange|hub|swivel|mount|bracket|clevis|link|stem|yoke|catch|release|socket")


def plate_kit_role(obj):
    """(role, color, mat) for a plate-machine part, read from its name and the builder's colour code."""
    name = re.sub(r"\.\d+$", "", obj["name"])
    r, g, b = obj["color"][:3]
    lum = .299 * r + .587 * g + .114 * b
    if PLATE_KIT_PAD.search(name) and not PLATE_KIT_NOT_PAD.search(name) and lum < .3:
        return ("roller" if "roller" in name else "pad"), palette()["pad"], MAT_PAD
    if re.search(r"pin|knob", name) and r > .6 and b < .3:  # red pop pins, yellow knob: the selector yellow
        return "pin", YELLOW, MAT_ACCENT
    if r > .5 and g < .25:  # Gemini lever arms (.72, .14, .15): the lat's lower red powder coat
        return "lever", palette()["lower_red"], MAT_FRAME
    if is_grip_locked(name) and lum < .3:
        return "grip", palette()["grip"], MAT_RUBBER
    if lum > .65:
        return "chrome", STEEL, MAT_CHROME
    if lum > .45:
        # Earlier builders painted frames, sleeves and bearings alike in light satin gray. In the kit,
        # chrome is for turned rods, sleeves and pins; links and bearings are charcoal; members are coat.
        if PLATE_KIT_CHROME.search(name) and not PLATE_KIT_HARDWARE.search(name):
            return "chrome", STEEL, MAT_CHROME
    if PLATE_KIT_FLANGE.search(name):
        return "frame", CHARCOAL, MAT_FRAME
    if lum < .115:
        return "rubber", RUBBER, MAT_RUBBER
    # Structural members in the tower's black coat; links, bearings and small brackets in charcoal.
    if PLATE_KIT_HARDWARE.search(name) or np.sort(np.ptp(np.asarray(obj["verts"]).reshape(-1, 3), 0))[0] < .045:
        return "frame", CHARCOAL, MAT_FRAME
    return "frame", COAT, MAT_FRAME


def restyle_part(obj, pos, quats, sc, toward=None, outer=None):
    """WGM rows that redraw one JSON part in the kit finish on its own track (pos/quats/sc).

    The new mesh stays inside the part's local box. `toward` (local unit vector) points at the
    rider for cushions so the stitched top faces the body; `outer` (+1/-1) is a roller's capped
    end along its local axle. Grips, pins, scaled links and odd
    shapes keep their exact mesh and only take the kit material."""
    role, color, mat = plate_kit_role(obj)
    name = obj["name"]
    v0 = np.asarray(obj["verts"]).reshape(-1, 3)
    t0 = np.asarray(obj["tris"]).reshape(-1, 3)
    lo, hi = local_box(obj)
    unscaled = np.abs(np.asarray(sc) - 1).max() < 1e-3
    axis = round_axis(obj)
    keep = [row(name, v0, t0, color, mat, role in ("grip", "pin"), pos, quats, sc)]
    if not unscaled or role in ("grip", "pin"):
        return role, keep
    if role in ("pad", "roller"):
        if role == "roller" and axis is not None:
            parts = kit_roller_parts(lo, hi, axis, outer or 1)
            if parts:
                return role, [row(name, v, t, c, m, True, pos, quats, sc) for v, t, c, m in parts]
        thin = int(np.argmin(hi - lo))
        sign = 1 if toward is None or toward[thin] >= 0 else -1
        parts = kit_pad_parts(lo, hi, thin, sign)
        if parts:
            return "pad", [row(name, v, t, c, MAT_PAD, True, pos, quats, sc) for v, t, c in parts]
        return "pad", [row(name, *kit_tube(lo, hi), color, MAT_PAD, False, pos, quats, sc)]
    ext = hi - lo
    if axis is not None:
        return role, [row(name, *kit_turned(lo, hi, axis), color, mat, True, pos, quats, sc)]
    if role == "chrome":  # polished chrome is for turned rods and sleeves; flat racks/slides are satin steel
        role, color, mat = "satin", PLATE_KIT_SATIN, MAT_SILVER
        keep = [row(name, v0, t0, color, mat, False, pos, quats, sc)]
    # Box-section member: only when the original really fills its box (rounded-rect prisms do).
    tv = v0[t0]
    vol = abs(np.einsum("ij,ij->i", tv[:, 0], np.cross(tv[:, 1], tv[:, 2])).sum()) / 6
    if vol > .8 * np.prod(ext):
        return role, [row(name, *kit_tube(lo, hi), color, mat, False, pos, quats, sc)]
    return role, keep
