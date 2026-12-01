"""Equipment-only P1 reference corrections, applied after the final equipment kit pass."""
import argparse
import json
import struct
from pathlib import Path

import numpy as np
from scipy.spatial.transform import Rotation

from app3d_tower_kit import TWIN
from fit_app3d_clash_fixes import Catalog, Clip
from fit_app3d_gc import make_box_obj, make_rod_obj, make_tube_obj
from fit_app3d_structural import _object, _pack, _record, _with_track

FRAME = (65, 68, 70)
GRIP = (46, 47, 49)
CHROME = (172, 176, 179)
IDENTITY = np.eye(4).ravel().tolist()


def add_record(clip, overlay, blob):
    start = len(clip.blob)
    clip.blob.extend(blob)
    clip.spans.append((start, len(clip.blob)))
    struct.pack_into("<H", clip.blob, 6, len(clip.spans))
    overlay["count"] += 1


def add_shape(clip, overlay, shape, mat, rgb, track=None):
    if track:
        shape = _with_track(clip, _object(clip, track), shape)
    shape["color"] = [v / 255 for v in rgb]
    add_record(clip, overlay, _pack(clip, shape, mat, rgb, mat == 3))
    overlay.setdefault("covered", {})[str(len(clip.raw["objects"]))] = shape["name"]
    clip.raw["objects"].append(shape)


def rod(name, start, end, radius):
    return make_rod_obj(name, start, end, radius, [0, 0, 0])


def tower(clip, overlay):
    # The tower kit precedes the covered frame records. Duplicate its lettering
    # by translation, leaving the numerals readable and the selector facing -Y.
    kit, = overlay["kitTowers"]
    axis, y = kit["axis"]
    kit_end = _record(clip, _object(clip, "base_spine"))
    if kit_end < 10 or kit["window"] != "-y":
        raise ValueError(f"{clip.key}: unexpected tower layout")
    for i in range(kit_end):
        off, _, _, _, pose = clip.rec(i)
        # Keep frame zero for the parked stack. The final seven records before
        # the central drop are the off-axis return pulleys, brackets and rope.
        lo, hi = clip.rec_box0(i)
        center = (lo + hi) / 2
        copy = bytearray(clip.blob[off:off + 50])
        struct.pack_into("<H", copy, 8, 1)
        if center[0] < axis - .26 and center[2] > .10 and i >= kit_end - 8:
            # Route across the opposite side of the arch. Both diagonal rope
            # segments are horizontal, so this half-turn reflects their run.
            pos = pose[:3].copy()
            pos[0] = -pos[0]
            if (hi - lo)[0] > .20:
                turn = Rotation.from_rotvec([0, np.pi, 0])
                pos = turn.apply(pose[:3] - center) + center * [-1, 1, 1]
                struct.pack_into("<4f", copy, 22, *(turn * Rotation.from_quat(pose[3:7])).as_quat())
        else:
            pos = pose[:3] - [2 * axis, 0, 0]
        struct.pack_into("<3f", copy, 10, *pos)
        add_record(clip, overlay, copy)
    # Idle side of the common pivot arch has its own low sheave and drop.
    for name in ("pulley_arch_low", "pulley_arch_bracket", "cable_lever_drop"):
        obj = _object(clip, name)
        source = _record(clip, obj)
        off, _, _, _, pose = clip.rec(source)
        copy = bytearray(clip.blob[off:off + 50])
        struct.pack_into("<H", copy, 8, 1)
        struct.pack_into("<f", copy, 10, -pose[0])
        add_record(clip, overlay, copy)
    # The live weight planner groups numbered castings by XY, then keeps
    # towers without a moving leader in their baked state.
    covered = overlay["covered"]
    for i, obj in enumerate(clip.raw["objects"][:]):
        name = obj["name"]
        if str(i) not in covered or not (TWIN.fullmatch(name) or name == "selector_pin"):
            continue
        matrix = obj["m"][0][:]
        matrix[12] -= 2 * axis
        twin = dict(obj, m=[matrix])
        covered[str(len(clip.raw["objects"]))] = name
        clip.raw["objects"].append(twin)
    # Bridge the exposed end of the floor cross to the left tower plinth.
    tie = make_tube_obj("idle_stack_base_tie", [-.459, .200, .040],
                        [-axis, y, .040], .052, [0, 0, 0])
    add_shape(clip, overlay, tie, 1, FRAME)
    overlay["kitTowers"].append(dict(kit, axis=[-axis, y], lift_rows=0))


def tbar(clip, overlay):
    # Second loading station between the foot decks and the rear pivot. Both
    # sleeves weld to the moving centre beam at the same lever radius.
    for side, sign in (("l", -1), ("r", 1)):
        pts = [[sign * x, .475, .368] for x in (.032, .058, .310)]
        add_shape(clip, overlay, rod("mid_horn_stop_" + side, pts[0], pts[1], .042),
                  1, FRAME, "main_lever")
        add_shape(clip, overlay, rod("mid_load_horn_" + side, pts[1], pts[2], .024),
                  3, CHROME, "main_lever")


def viking(clip, overlay):
    for side, sign in (("l", 1), ("r", -1)):
        track = "handle_stem_" + side
        grip = rod("axial_grip_" + side, [sign * .310, .067, 1.454],
                   [sign * .490, .067, 1.454], .018)
        add_shape(clip, overlay, grip, 6, GRIP, track)


FIXES = {
    "lever_pulldown~m=pin_single": tower,
    "tbar_row_machine": tbar,
    "viking_press": viking,
}


def convert(view, keys=None):
    path = view / "data/wgm_manifest.json"
    manifest = json.loads(path.read_text())
    cat = Catalog(view / "data/parts.bin")
    for key in (FIXES if keys is None else keys):
        overlay = manifest["machineOverlays"][key]
        if overlay.get("p1ReferenceFit"):
            continue
        clip = Clip(view, key, cat)
        FIXES[key](clip, overlay)
        clip.save()
        overlay["p1ReferenceFit"] = True
        print(key, flush=True)
    cat.save()
    path.write_text(json.dumps(manifest, separators=(",", ":")))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("view", type=Path)
    parser.add_argument("--only", nargs="+", choices=list(FIXES))
    args = parser.parse_args()
    convert(args.view, args.only)
