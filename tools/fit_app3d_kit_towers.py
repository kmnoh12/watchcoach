"""Put the lat pulldown's selector tower on every other pin-stack machine in the app.

  python3 tools/fit_app3d_kit_towers.py <viewer3d stage> [--only KEY ...] [--batch cable|machine]

Runs after every other fit/check step. For each pin stack (named plates + moving selector pin) it
deletes the old tower (castings, stickers, selector pin/rod, guide rods, shrouds, posts, caps, base,
glass, in-stack pulleys and the cables inside it; JSON objects and their WGM records alike, never
hidden) and places app3d_tower_kit's tower with the lat station's 380 x 310 mm castings at 39 mm
pitch, 20 numbered 5 kg plates (100 kg), on the old stack axis. The machine's mechanism, the
cable path outside the tower and the tower position stay. Cables that ended inside the old stack
are re-hung: from the old crown sheave when it sits above the new stack's reach, otherwise over a
new pair of crown sheaves on top of the housing, with the low run turned up outside a side or back
skin (never through the plates).

Window side: PIN_FACING_FINAL.md where its row asks for a definite change (FACING_CHANGES below),
otherwise the old pin's side. The lat reference, seated rows, dual pec deck and lateral raises
already have dedicated tower builders and are not converted by this pass.
"""

from __future__ import annotations

import argparse
import io
import json
from pathlib import Path
import re
import struct

import numpy as np

from app3d_tower_kit import TowerBundle, check_tower, pin_stack_tower, place_tower, segment_row, socket_top, world
from lat_stack_labels import WIDTH, DEPTH, PITCH
from selector_tower import COAT, CHARCOAL, RUBBER, cylinder, make_revolved_profile
from part_registry import MAT_FRAME, MAT_RUBBER
from app3d_tower_kit import row
from upgrade_app3d_machines import load_wgp2_human_frames

ROWS, BED = 20, .115            # 20 x 5 kg = 100 kg on every converted machine
MARGIN = .13                    # old tower parts lie within this of the old plate footprint
SKIP = {
    # the reference lat stations (lat_station kit with the atlas labels)
    "lat_pulldown~g=lat", "lat_pulldown~g=d", "lat_pulldown~g=neutral", "lat_pulldown~g=rope",
    "lat_pulldown~g=straight", "lat_pulldown~m=behind_neck", "lat_pulldown~g=mag",
    # own step (fit_app3d_seated_row_tower.py)
    "seated_row_machine", "seated_row_machine~m=single",
    # integrated by fit_app3d_pec_deck.py and fit_app3d_lateral_towers.py
    "lateral_raise_machine", "lateral_raise_machine~m=single", "pec_deck~m=fly", "pec_deck~m=reverse",
}
# PIN_FACING_FINAL.md rows that ask for a definite rotation (current model "no", no hold/provisional note).
# Every other row (matches, or 보류/잠정/미뤄/돌리지 마/유지) keeps the old pin side.
FACING_CHANGES = {
    "chest_press_variants~m=pin": "rider", "preacher_machine": "rider", "shoulder_press_machine~m=pin": "rider",
    "leg_extension": "rider", "leg_press_horizontal": "rider", "hip_abductor": "rider", "hip_adductor": "rider",
    "glute_kickback_machine": "rider", "pulldown_machine~m=pin": "rider", "dip_machine": "rider",
    "lever_pulldown~m=pin": "rider", "pec_deck~m=reverse_single": "user_right",
    # Kyungmin, 2026-12-04: the low-row selector pin must face the seated lifter, not away from the seat.
    "seated_cable_row_neutral15": "rider", "seated_cable_row~m=fix3": "rider",
}
# (outward along x, +y) moves for machines whose arms hug the old, slimmer tower
# incline_pin: +6 cm more than first fitted (2026-12-01 clash sweep): the arm counterweight blocks (x +-0.458..0.542)
# swung through the housing's inner panel and top (37 mm); the housing now starts 12 mm outside them.
MOVE = {"chest_press_variants~m=incline_pin": (.15, .15)}
# Seated cable rows: the outlet cable drops inside the pulley post to the floor, runs under the stack along the floor,
# turns to the back skin and rises there to the crown, like a real low-row tower (not up a side skin at plate height).
UNDER_STACK = {"seated_cable_row~m=fix3", "seated_cable_row_neutral15"}
FLOOR_Z, FLOOR_R = .05, .035
CABLE_KEYS_PREFIX = ("cable", "crossover", "pallof", "woodchopper", "seated_cable_row", "single_arm_cable", "reverse_grip",
                     "rope_overhead")

PLATE = re.compile(r"^(?:(?:selected|rest|resting|unselected)_(?:plate|weight)(?:_\d+)?|mopt_(?:fixed|selected)_plate_\d+|weight(?:_plate)?|slab)$")
PIN = re.compile(r"^(?:selector(?:_pin(?:_shaft|_knob)?|_grip)?|pin)$")
CABLE = re.compile(r"cable|rope_run|wire")
PULLEY = re.compile(r"pulley|sheave|hub|axle")
TOWER_SHELL = re.compile(r"cap|top|header|shroud|panel|tower|guide|back|side|placard|instruction|stack")
SIDES = {"+x": (1, 0), "-x": (-1, 0), "+y": (0, 1), "-y": (0, -1)}


def base(name):
    return re.sub(r"\.\d+$", "", name)


def frames(o):
    m = np.asarray(o["m"]).reshape(-1, 4, 4)
    return np.asarray(o["verts"]).reshape(-1, 3) @ m[:, :3, :3] + m[:, None, 3, :3]


def read_parts(path):
    f = io.BytesIO(path.read_bytes())
    magic, count = struct.unpack("<4sI", f.read(8))
    assert magic == b"WGC2"
    out = []
    for _ in range(count):
        nv, nt, flags = struct.unpack("<HHB3x", f.read(8))
        lo, scale = np.frombuffer(f.read(24), "<f4").reshape(2, 3).astype(float)
        v = lo + np.frombuffer(f.read(nv * 6), "<u2").reshape(nv, 3) * scale
        f.read(nt * 6 + (nv * 4 if flags & 2 else 0))
        out.append(v)
    return out


def read_records(path, parts):
    """World vertices (nf, V, 3) and material of every record in a WGM2 clip."""
    from scipy.spatial.transform import Rotation
    f = io.BytesIO(path.read_bytes())
    magic, n, count = struct.unpack("<4sHH", f.read(8))
    f.read(4 * n)
    out = []
    for _ in range(count):
        pid, r, g, b, mat, flags, nf = struct.unpack("<H3BBBxH", f.read(10))
        first = np.frombuffer(f.read(40), "<f4").astype(float)

        def track(start, step, variable):
            t = np.broadcast_to(start, (nf, len(start))).copy()
            if nf > 1 and variable:
                t[1:] += np.frombuffer(f.read((nf - 1) * 2 * len(start)), "<i2").reshape(nf - 1, -1).cumsum(0) * step
            return t
        pos = track(first[:3], 1e-4, True)
        quat = track(first[3:7], 1 / 32767, not flags & 2)
        sc = track(first[7:], 1e-4, not flags & 1)
        lin = Rotation.from_quat(quat).as_matrix() * sc[:, None, :]
        out.append(dict(world=parts[pid] @ lin.transpose(0, 2, 1) + pos[:, None, :], mat=mat, rgb=(r, g, b)))
    return out


def ends(w):
    """(nf, 2, 3) end points of a cylinder-like object along its long axis."""
    c = w[0].mean(0)
    axis = np.linalg.svd(w[0] - c)[2][0]
    out = []
    for f in w:
        t = (f - f.mean(0)) @ axis
        out.append([f.mean(0) + axis * t.min(), f.mean(0) + axis * t.max()])
    return np.asarray(out)


def snap(direction):
    d = np.asarray(direction, float)[:2]
    i = int(np.argmax(np.abs(d)))
    return ("+" if d[i] > 0 else "-") + "xy"[i]


def bone_centroid(human, base_json, bone):
    w = np.asarray(base_json["weights"])
    j = np.asarray(base_json["joints"])
    dominant = j[np.arange(len(j)), np.argmax(w, axis=1)]
    return human[0][dominant == bone].mean(0)


def facing_side(view, key, axis, facing):
    human = load_wgp2_human_frames(view / "human_v5" / f"{key}.bin")
    b = json.loads((view / "human_v5/base.json").read_text())
    names = b["bone_names"]
    if facing == "rider":
        return snap(bone_centroid(human, b, names.index("pelvis")) - axis)
    right = bone_centroid(human, b, names.index("upperarm_r")) - bone_centroid(human, b, names.index("upperarm_l"))
    return snap(right)


def sheave_rows(at, radius, along):
    """A rubber sheave with charcoal cheeks whose axle runs along world `along` ('x' or 'y')."""
    from scipy.spatial.transform import Rotation
    ax = {"x": 0, "y": 1, "z": 2}[along]
    v, t = make_revolved_profile([(radius, -.016), (radius * .82, -.002), (radius * .82, .002), (radius, .016)], 16, ax)
    out = [row("crown_sheave", v, t, RUBBER, MAT_RUBBER, True, at, [0, 0, 0, 1])]
    v, t = cylinder(.017, .068, ax, 6)
    out.append(row("crown_axle", v, t, CHARCOAL, MAT_FRAME, False, at, [0, 0, 0, 1]))
    return out


def label_side(records, pw, axis, half):
    """Face carrying the old printed numbers: flat records hugging a casting face inside the stack."""
    votes = {}
    z0, z1 = pw[:, 2].min(), pw[:, 2].max()
    for rec in records:
        w = rec["world"][0]
        if not np.isfinite(w).all():
            continue
        c, size = w.mean(0), np.ptp(w, 0)
        if not z0 < c[2] < z1 or size[2] > .06:
            continue
        for k in (0, 1):
            off = c[k] - axis[k]
            if size[k] < .004 and abs(abs(off) - half[k]) < .012 and abs(c[1 - k] - axis[1 - k]) < half[1 - k]:
                side = ("+" if off > 0 else "-") + "xy"[k]
                votes[side] = votes.get(side, 0) + 1
    return max(votes, key=votes.get) if votes else None


def housing_box(axis, window, height):
    half = np.array([WIDTH / 2 + .066, DEPTH / 2 + .06])
    if window in ("+x", "-x"):
        half = half[::-1]
    return np.r_[axis[:2] - half, 0.], np.r_[axis[:2] + half, height]


def body_shift(human, axis, window, height, clear=.02):
    """Smallest move along x or y that keeps every posed body vertex out of the housing (zero when clear)."""
    lo, hi = housing_box(axis, window, height)
    pts = human.reshape(-1, 3)
    inside = pts[np.all((pts > lo - clear) & (pts < hi + clear), axis=1)]
    if not len(inside):
        return np.zeros(3)
    best = None
    for k in (0, 1):
        for sign in (1, -1):   # push the housing so the body ends up beyond its near face
            d = (inside[:, k] - (lo[k] - clear)).max() if sign > 0 else ((hi[k] + clear) - inside[:, k]).max()
            if best is None or d < best[0]:
                best = (d, k, sign)
    d, k, sign = best
    out = np.zeros(3)
    out[k] = sign * round(d + .005, 3)
    return out


def decks(objs):
    plates = [(i, o) for i, o in enumerate(objs) if PLATE.match(base(o["name"]))]
    out = []
    for i, o in plates:
        c = frames(o)[0].mean(0)
        for d in out:
            if np.hypot(*(d[0][2] - c)[:2]) < .022:
                d.append((i, o, c))
                break
        else:
            out.append([(i, o, c)])
    return [d for d in out if len(d) >= 4]


def convert(view, key, records):
    raw = json.loads((view / "data" / f"{key}.json").read_text())
    objs = raw["objects"]
    n = len(raw["acts"])
    W = [frames(o) for o in objs]
    boxes = [(w.reshape(-1, 3).min(0), w.reshape(-1, 3).max(0)) for w in W]
    drop, rows, twins, towers, regions = set(), [], [], [], []
    human = load_wgp2_human_frames(view / "human_v5" / f"{key}.bin")
    for t_index, deck in enumerate(decks(objs)):
        idx = [i for i, _, _ in deck]
        pw = np.vstack([W[i][0] for i in idx])
        f_lo, f_hi = pw.min(0), pw.max(0)
        axis = np.array([(f_lo[0] + f_hi[0]) / 2, (f_lo[1] + f_hi[1]) / 2, 0.])
        moving = [i for i in idx if len(objs[i]["m"]) > 1]
        leader = max(moving, key=lambda i: W[i][0][:, 2].mean()) if moving else None
        lift = np.zeros((n, 3))
        if leader is not None:
            d = W[leader].mean(1) - W[leader][0].mean(0)
            assert np.abs(d[:, :2]).max() < 5e-3, f"{key}: stack stroke is not vertical"
            lift[:, 2] = np.rint(d[:, 2] * 1e4) / 1e4
        track = lift[:, 2].copy()          # relative to frame 0 (old objects' own frame-0 positions)
        lift[:, 2] -= lift[:, 2].min()     # the kit rests at the stroke's lowest point (assist stacks start raised)
        # old pin side: the pin-like part (riding the stack when it moves) furthest out of the casting
        def rides0(i):
            if leader is None:
                return len(objs[i]["m"]) == 1
            return len(objs[i]["m"]) == n and np.abs(W[i].mean(1)[:, 2] - W[i][0].mean(0)[2] - track).max() < 2e-3
        half = (f_hi[:2] - f_lo[:2]) / 2
        pins = [i for i, o in enumerate(objs) if PIN.match(base(o["name"])) and rides0(i)
                and np.all(np.abs(W[i][0].mean(0)[:2] - axis[:2]) < half + .2)]
        assert pins, f"{key}: tower {t_index} has no selector pin"
        pin = max(pins, key=lambda i: np.abs((W[i][0].mean(0) - axis)[:2] / half).max())
        before = snap((W[pin][0].mean(0) - axis)[:2] / half)
        if np.abs((W[pin][0].mean(0) - axis)[:2] / half).max() < .25:   # a through pin: the numbered face
            before = label_side(records, pw, axis, half) or before
        facing = FACING_CHANGES.get(key)
        window = facing_side(view, key, axis, facing) if facing else before
        stroke = np.ptp(track)
        lift_rows = min(max(len(moving), 1), ROWS - 1)
        r_lo, r_hi = f_lo[:2] - MARGIN, f_hi[:2] + MARGIN
        reach = pw[:, 2].max() + stroke

        def inside(i, pad=0.):
            lo, hi = boxes[i]
            return np.all(lo[:2] >= r_lo - pad) and np.all(hi[:2] <= r_hi + pad)

        def rides(i):
            if len(objs[i]["m"]) != n:
                return False
            d = W[i].mean(1)[:, 2] - W[i][0].mean(0)[2]
            return np.abs(d - track).max() < 2e-3 and np.abs(W[i].mean(1)[:, :2] - W[i][0].mean(0)[:2]).max() < 2e-3

        old_drop, frame_top, crown = [], 0., []
        for i, o in enumerate(objs):
            if i in drop or not inside(i):
                continue
            nm = base(o["name"])
            moves = len(o["m"]) > 1
            if CABLE.search(nm):
                if moves and not rides(i):
                    e = ends(W[i])
                    fixed = int(np.argmin(np.linalg.norm(e - e[:1], axis=2).max(0)))
                    old_drop.append(e[0, fixed])
                drop.add(i)
            elif PULLEY.search(nm):
                if boxes[i][0][2] < reach + .05:
                    drop.add(i)
            elif moves and not rides(i):
                continue   # mechanism that only passes by the tower
            elif boxes[i][0][2] > reach + .05 and not TOWER_SHELL.search(nm):
                crown.append(i)   # crown hardware (forks, wraps, rails) that carries a kept sheave
            else:
                drop.add(i)
                if not PULLEY.search(nm):
                    frame_top = max(frame_top, boxes[i][1][2])
        top = BED + ROWS * PITCH + stroke + .172 + .03
        height = round(max(top, min(frame_top, 2.35)), 3)
        fixed_rows = ROWS - lift_rows
        kit, pin_z = pin_stack_tower(WIDTH, DEPTH, height, PITCH, BED, fixed_rows, lift_rows)
        if key in MOVE:   # a frame built round a slimmer tower: step the housing clear of its arm and leg
            out, back = MOVE[key]
            axis = axis + [np.sign(axis[0]) * out, back, 0]
        shift = body_shift(human, axis, window, height)
        axis = axis + shift
        t_rows, t_twins = place_tower(kit, axis, window, lift)
        sock = socket_top(t_rows)
        # entries: kept cables with an end inside the old footprint
        kept_pulleys = [i for i, o in enumerate(objs) if i not in drop and PULLEY.search(base(o["name"])) and inside(i)]
        entries = []
        for i, o in enumerate(objs):
            if i in drop or not CABLE.search(base(o["name"])):
                continue
            e = ends(W[i])
            for k in (0, 1):
                p = e[0, k]
                if np.all(p[:2] > r_lo) and np.all(p[:2] < r_hi):
                    entries.append((i, k, e))
        # a cable whose far end is low (a floor/seat pulley, a handle) climbs the tower; route it up outside
        # a skin instead of letting it cross the window or the plates
        low = [(i, k, e) for i, k, e in entries if e[:, 1 - k, 2].min() < sock[:, 2].max() + .05]
        color = objs[next(iter(i for i, _, _ in entries))]["color"] if entries else RUBBER
        if not low:
            tops = [p for p in old_drop if p[2] > sock[:, 2].max() + .05]
            if not tops:  # a kept/old crown point directly above the axis
                tops = [e[0, k] for i, k, e in entries]
            if not tops:  # an unused tower: hang from its own crown sheave
                tops = [np.r_[axis[:2], boxes[i][0][2] + .05] for i in kept_pulleys]
            assert tops, f"{key}: tower {t_index} has no cable above its stack"
            top_point = max(tops, key=lambda p: p[2])
            if np.hypot(*(top_point[:2] - axis[:2])) > .03:   # the housing moved off the old crown: one more sheave
                bend = np.r_[axis[:2], top_point[2]]
                along = "x" if abs(bend[1] - top_point[1]) > abs(bend[0] - top_point[0]) else "y"
                t_rows += sheave_rows(bend - [0, 0, .05], .05, along)
                t_rows.append(segment_row("stack_cable_over", top_point, bend, .0048, color))
                top_point = bend - [0, 0, .05]
            t_rows.append(segment_row("stack_cable", top_point, sock, .0048, color))
        else:
            for i in kept_pulleys + crown:   # the old crown goes with the old routing
                drop.add(i)
            from scipy.spatial.transform import Rotation
            rot = Rotation.from_euler("z", {"-y": 0, "+x": 90, "+y": 180, "-x": -90}[window], degrees=True)
            # skins: local +-x at outer, back at +y; the window (local -y) is never used for the rise
            outer = WIDTH / 2 + .066 + .03
            back = DEPTH / 2 + .055 + .03
            faces = {"side+": rot.apply([outer, -DEPTH / 2 + .02, 0]), "side-": rot.apply([-outer, -DEPTH / 2 + .02, 0]),
                     "back": rot.apply([0, back, 0])}
            crown_z = height + .07
            r = .05
            above = axis + [0, 0, crown_z]
            t_rows += sheave_rows(above, r, "x" if abs(rot.apply([0, 1, 0])[0]) < .5 else "y")
            for i, k, e in low:
                far = e[:, 1 - k]
                if key in UNDER_STACK:
                    off = faces["back"]
                    drop_pt = np.r_[far[0, :2], FLOOR_Z]               # inside the pulley post
                    under = np.r_[axis[:2], FLOOR_Z]                    # below the stack's middle
                    foot = axis + off + [0, 0, FLOOR_Z]
                    up = axis + off + [0, 0, crown_z]
                    run = "x" if abs(under[0] - drop_pt[0]) < abs(under[1] - drop_pt[1]) else "y"
                    rise = "x" if abs(off[0]) < abs(off[1]) else "y"
                    t_rows += (sheave_rows(drop_pt + [0, 0, FLOOR_R - .015], FLOOR_R, run) +
                               sheave_rows(under, FLOOR_R, "z") + sheave_rows(foot + [0, 0, FLOOR_R - .015], FLOOR_R, rise) +
                               sheave_rows(up, r, rise))
                    c = objs[i]["color"]
                    t_rows.append(segment_row("stack_cable_drop", far, drop_pt, .0048, c))
                    t_rows.append(segment_row("stack_cable_floor", drop_pt, under, .0048, c))
                    t_rows.append(segment_row("stack_cable_run", under, foot, .0048, c))
                    t_rows.append(segment_row("stack_cable_rise", foot, up, .0048, c))
                    t_rows.append(segment_row("stack_cable_over", up + [0, 0, r], above + [0, 0, r], .0048, c))
                    drop.add(i)
                    continue
                d = (far[0] - e[0, k])[:2]
                name, off = max(faces.items(), key=lambda kv: np.dot(kv[1][:2], d) / np.linalg.norm(kv[1][:2]))
                foot = axis + off + [0, 0, far[0, 2]]
                up = axis + off + [0, 0, crown_z]
                along = "x" if abs(off[0]) < abs(off[1]) else "y"
                t_rows += sheave_rows(foot, r, along) + sheave_rows(up, r, along)
                t_rows.append(segment_row("stack_cable_run", far, foot, .0048, objs[i]["color"]))
                t_rows.append(segment_row("stack_cable_rise", foot, up, .0048, objs[i]["color"]))
                t_rows.append(segment_row("stack_cable_over", up + [0, 0, r], above + [0, 0, r], .0048, objs[i]["color"]))
                drop.add(i)
            t_rows.append(segment_row("stack_cable", above, sock, .0048, color))
        rows += t_rows
        twins += t_twins
        regions.append((r_lo, r_hi, height + .05))
        towers.append(dict(axis=axis[:2].round(4).tolist(), window=window, before=before, facing=facing or "keep",
                           height=height, lift_rows=lift_rows))
        print(f"  {key} tower {t_index}: axis {axis[:2].round(3)}{' (moved ' + str(shift[:2].round(3)) + ' off the body)' if shift.any() else ''} window {window} (before {before}"
              f"{', ' + facing if facing else ''}) height {height} lift {lift_rows} stroke {stroke * 1000:.0f} mm,"
              f" {'low entry rerouted' if low else 'drop from crown'}")
    # WGM records belonging to the deleted objects (same place at frame 0) or lying inside a tower region
    drop_rec = set()
    keep_boxes = [boxes[i] for i in range(len(objs)) if i not in drop]
    gone = [boxes[i] for i in drop]
    for j, rec in enumerate(records):
        w = rec["world"][0]
        lo, hi = w.min(0), w.max(0)
        def within(b, tol=.015):
            return np.all(lo >= b[0] - tol) and np.all(hi <= b[1] + tol)
        if any(within(b, .002) and np.ptp(w, 0).max() > .5 * (b[1] - b[0]).max() for b in keep_boxes):
            continue   # the WGM replacement of a kept object
        if any(within(b) for b in gone) or any(np.all(lo[:2] >= a - .01) and np.all(hi[:2] <= b + .01) and hi[2] < z
                                               for a, b, z in regions):
            drop_rec.add(j)
    return raw, drop, drop_rec, rows, twins, towers


def pin_keys(view):
    models = json.loads((view / "exercise_models.json").read_text())
    keys = sorted({k for ks in models.values() for k in (ks if isinstance(ks, list) else [ks])})
    out = []
    for key in keys:
        p = view / "data" / f"{key}.json"
        if key in SKIP or not p.exists():
            continue
        objs = json.loads(p.read_text())["objects"]
        if decks(objs) and any(PIN.match(base(o["name"])) and len(o["m"]) > 1 for o in objs):
            out.append(key)
    return out


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("view", type=Path)
    parser.add_argument("--only", nargs="*")
    parser.add_argument("--batch", choices=("cable", "machine"))
    args = parser.parse_args()
    view = args.view
    keys = args.only or pin_keys(view)
    if args.batch:
        keys = [k for k in keys if k.startswith(CABLE_KEYS_PREFIX) == (args.batch == "cable")]
    parts = read_parts(view / "data" / "parts.bin")
    bundle = TowerBundle(view)
    for key in keys:
        wgm = view / "data" / f"{key}.wgm"
        records = read_records(wgm, parts) if wgm.exists() else []
        raw, drop, drop_rec, rows, twins, towers = convert(view, key, records)
        bundle.replace(key, raw, drop, drop_rec, rows, twins, towers)
    bundle.save()


if __name__ == "__main__":
    main()
