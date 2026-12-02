"""Equipment-only real-machine deviations (group c), applied after the final equipment kit pass."""
import argparse
import json
import struct
import sys
from pathlib import Path

import numpy as np
from scipy.spatial.transform import Rotation

TOOLS = Path(__file__).resolve().parent
sys.path.insert(0, str(TOOLS))
sys.path.insert(0, str(TOOLS / "viewer3d"))

from fit_app3d_clash_fixes import Catalog, Clip  # noqa: E402
from fit_app3d_gc import make_box_obj, make_rod_obj, make_tube_obj  # noqa: E402
from fit_app3d_structural import _object, _pack, _with_track  # noqa: E402
from selector_tower import block  # noqa: E402

CHARCOAL = (18, 18, 18)
COAT = (11, 11, 11)
PAD = (28, 30, 34)
FRAME = (65, 68, 70)
GRIP = (46, 47, 49)
CHROME = (172, 176, 179)
RUBBER = (7, 7, 7)
IDENTITY = np.eye(4).ravel().tolist()


def add_record(clip, overlay, blob):
    start = len(clip.blob)
    clip.blob.extend(blob)
    clip.spans.append((start, len(clip.blob)))
    struct.pack_into("<H", clip.blob, 6, len(clip.spans))
    overlay["count"] += 1


def add_shape(clip, overlay, shape, mat, rgb, track=None, smooth=None):
    if track:
        shape = _with_track(clip, _object(clip, track), shape)
    shape["color"] = [v / 255 for v in rgb]
    is_smooth = (mat == 3) if smooth is None else smooth
    add_record(clip, overlay, _pack(clip, shape, mat, rgb, is_smooth))
    overlay.setdefault("covered", {})[str(len(clip.raw["objects"]))] = shape["name"]
    clip.raw["objects"].append(shape)


def make_chamfered_box(name, center, size, chamfer=0.004, rot=None):
    verts, tris = block(size, chamfer)
    if rot is not None:
        verts = rot.apply(verts)
    verts = verts + np.asarray(center, float)
    return {
        "name": name,
        "verts": np.round(verts, 6).ravel().tolist(),
        "tris": tris.tolist(),
        "m": [IDENTITY[:]],
    }


def smith_shoulder_press(clip, overlay):
    # Matrix G1-FW161: height-stepped bar-catch ladder on both uprights plus
    # rear-facing carriage catch hooks that stay clear of the ladder along the
    # vertical press path (and inboard of the loaded plates at |x| >= 0.769).
    posts = [("l", _object(clip, "post"), "bearing"),
             ("r", _object(clip, "post.001"), "bearing.001")]
    for side, post, bearing_name in posts:
        plo, phi = clip.obj_box(post)
        blo, bhi = clip.obj_box(_object(clip, bearing_name))
        px = float((plo[0] + phi[0]) / 2)
        post_front = float(plo[1])          # +0.041 (faces the rail at -0.210)
        bearing_back = float(bhi[1])        # -0.163
        bz = float((blo[2] + bhi[2]) / 2)   # +1.485 at frame 0

        # 11 rack teeth from z = 0.430 to 2.080 (spacing 0.165 m, below top rail_mount at 2.173)
        tooth_depth = 0.044
        tooth_front = post_front - tooth_depth  # -0.003
        for idx, z in enumerate(np.arange(0.43, 2.10, 0.165)):
            tooth = make_chamfered_box(
                f"rack_tooth_{side}_{idx}",
                center=[px, (tooth_front + post_front + 0.003) / 2, float(z)],
                size=(0.056, tooth_depth + 0.003, 0.026),
                chamfer=0.004,
            )
            add_shape(clip, overlay, tooth, 1, CHARCOAL)

        # Carriage catch arm + upturned hook tip, tracking the bearing's vertical motion
        # Clears rack tooth front (-0.003) by 17 mm (ends at y = -0.020)
        arm_y0 = bearing_back - 0.002       # seated 2 mm into bearing rear face
        arm_y1 = tooth_front - 0.017        # -0.020
        arm_z0 = bz + 0.010                 # 1.495
        arm_z1 = bz + 0.040                 # 1.525
        arm = make_chamfered_box(
            f"hook_arm_{side}",
            center=[px, (arm_y0 + arm_y1) / 2, (arm_z0 + arm_z1) / 2],
            size=(0.036, arm_y1 - arm_y0, arm_z1 - arm_z0),
            chamfer=0.004,
        )
        add_shape(clip, overlay, arm, 1, CHARCOAL, bearing_name)

        tip_depth = 0.028
        tip_h = 0.046
        tip = make_chamfered_box(
            f"hook_tip_{side}",
            center=[px, arm_y1 - tip_depth / 2, arm_z1 - 0.004 + tip_h / 2],
            size=(0.036, tip_depth, tip_h),
            chamfer=0.004,
        )
        add_shape(clip, overlay, tip, 1, CHARCOAL, bearing_name)


def add_lateral_raise_footplates(clip, overlay):
    # Gymleco 334 Standing Side Lateral: elevated left/right height-stepped
    # footplates flanking the low central standing deck (|x| <= 0.180 for the
    # user's feet), clearing rail_socket (y >= 0.217) and keeping the arm look
    # and kit tower untouched.
    deck_y0, deck_y1 = -0.470, 0.185
    deck_z0, deck_z1 = 0.155, 0.185
    tread_ys = np.linspace(-0.40, 0.12, 5)
    for side, sign in (("l", -1.0), ("r", 1.0)):
        cx = sign * 0.320
        deck = make_chamfered_box(
            f"step_footplate_{side}",
            center=[cx, (deck_y0 + deck_y1) / 2, (deck_z0 + deck_z1) / 2],
            size=(0.180, deck_y1 - deck_y0, deck_z1 - deck_z0),
            chamfer=0.005,
        )
        add_shape(clip, overlay, deck, 2, CHARCOAL)
        for ti, ty in enumerate(tread_ys):
            tread = make_chamfered_box(
                f"step_tread_{side}_{ti}",
                center=[cx, float(ty), deck_z1 + 0.001],
                size=(0.156, 0.026, 0.006),
                chamfer=0.0015,
            )
            add_shape(clip, overlay, tread, 6, (4, 4, 5))
        # Front and rear risers plus under-deck beam aligned over base_rail (|x| = 0.300)
        rx = sign * 0.300
        for tag, ry in (("front", -0.410), ("rear", 0.125)):
            riser = make_chamfered_box(
                f"step_riser_{side}_{tag}",
                center=[rx, ry, (0.078 + deck_z0 + 0.002) / 2],
                size=(0.044, 0.044, deck_z0 + 0.002 - 0.078),
                chamfer=0.004,
            )
            add_shape(clip, overlay, riser, 1, COAT)
        rail = make_chamfered_box(
            f"step_beam_{side}",
            center=[rx, (-0.410 + 0.125) / 2, (0.127 + deck_z0 + 0.002) / 2],
            size=(0.040, 0.125 - (-0.410), deck_z0 + 0.002 - 0.127),
            chamfer=0.003,
        )
        add_shape(clip, overlay, rail, 1, COAT)


def lateral_raise_dual(clip, overlay):
    add_lateral_raise_footplates(clip, overlay)


def single_arm_lateral_raise(clip, overlay):
    # Gymleco 334 keeps both left and right handles/levers on the frame even
    # when used single-arm. Append the parked (-x) handle/lever/cam/bearing
    # assembly from the dual lateral_raise_machine as new static records without
    # modifying the active (+x) arm, mechanism, or kit tower.
    dual = Clip(clip.view, "lateral_raise_machine", clip.cat)
    parts = [
        ("bearing", 0.012),          # clear the user's left shoulder/chest (y <= 0.197)
        ("bearing_axle", 0.008),     # keep rear seated inside bearing_backbar (y <= 0.530)
        ("bearing_support", 0.0),
        ("drive_cam", 0.0),
        ("lever", 0.0),
        ("lever.001", 0.0),
        ("handle_link", 0.0),
        ("grip", 0.0),
        ("grip_end", 0.0),
    ]
    for name, dy in parts:
        obj = _object(dual, name)
        lo, hi = dual.obj_box(obj)
        recs = dual.records_like(lo, hi, tol=0.015)
        if not recs:
            raise ValueError(f"{clip.key}: missing dual record for {name}")
        for idx in recs:
            off, _, _, _, pose = dual.rec(idx)
            copy = bytearray(dual.blob[off:off + 50])
            struct.pack_into("<H", copy, 8, 1)
            if dy:
                struct.pack_into("<f", copy, 14, float(pose[1] + dy))
            add_record(clip, overlay, copy)
        twin = dict(obj, name=f"idle_{name}", m=[obj["m"][0][:]])
        if dy:
            twin["m"][0][13] = round(twin["m"][0][13] + dy, 6)
        overlay.setdefault("covered", {})[str(len(clip.raw["objects"]))] = twin["name"]
        clip.raw["objects"].append(twin)
    add_lateral_raise_footplates(clip, overlay)


def pulldown_front_plate(clip, overlay):
    # Life Fitness Plate Loaded Pulldown (SPLPD): add the leaning chest pad and
    # its front support column rising from the thigh-roller post, staying clear
    # of the torso (min_y >= -0.170 for |x| <= 0.115, z in [0.85, 1.18]) and
    # moving lever grips (|x| >= 0.212) across all frames.
    tilt = Rotation.from_euler("x", 10.0, degrees=True)
    pad_center = np.array([0.0, -0.235, 1.020])
    pad_size = (0.210, 0.062, 0.300)
    pad = make_chamfered_box("chest_pad", pad_center, pad_size, chamfer=0.016, rot=tilt)
    add_shape(clip, overlay, pad, 4, (5, 5, 6), smooth=True)

    # Matching upholstered inner panel (same two-tone kit cushion look as seat_pad)
    inner_offset = tilt.apply([0.0, 0.004, 0.0])
    inner = make_chamfered_box("chest_pad_face", pad_center + inner_offset,
                               (0.194, 0.056, 0.282), chamfer=0.014, rot=tilt)
    add_shape(clip, overlay, inner, 4, (31, 26, 22), smooth=True)

    # Steel backing plate behind the cushion
    backer_offset = tilt.apply([0.0, -0.036, 0.0])
    backer = make_chamfered_box("chest_pad_backer", pad_center + backer_offset,
                                (0.176, 0.014, 0.256), chamfer=0.003, rot=tilt)
    add_shape(clip, overlay, backer, 1, CHARCOAL)

    # Support column rising from the top of thigh_post_inner (y = -0.440, z = 0.766)
    # and horizontal bridge back into chest_pad_backer
    post_y = -0.440
    arm_z = 1.025
    upright = make_chamfered_box(
        "chest_pad_post",
        center=[0.0, post_y, (0.760 + arm_z + 0.022) / 2],
        size=(0.044, 0.044, arm_z + 0.022 - 0.760),
        chamfer=0.004,
    )
    add_shape(clip, overlay, upright, 1, COAT)

    arm_y1 = float((pad_center + backer_offset)[1]) + 0.002
    arm = make_chamfered_box(
        "chest_pad_arm",
        center=[0.0, (post_y + arm_y1) / 2, arm_z],
        size=(0.042, arm_y1 - post_y, 0.042),
        chamfer=0.004,
    )
    add_shape(clip, overlay, arm, 1, COAT)

    # Diagonal brace under the chest-pad arm for structural stiffness (SPLPD arch feel)
    brace = make_tube_obj("chest_pad_brace", [0.0, post_y, 0.875],
                          [0.0, arm_y1 - 0.030, arm_z - 0.010], 0.032, [0, 0, 0])
    add_shape(clip, overlay, brace, 1, COAT)


def belt_squat(clip, overlay):
    # Newtech Torture Belt Squat (NT-T-BSQ): add the second pair of working
    # load horns (shorter lever arm along outside_yoke for a second resistance
    # ratio, clearing the loaded plates at y >= -0.335 by 90 mm) plus rear
    # counterweight tail extensions and counterweight horns behind lever_axle
    # (starting behind lever_axle at y = -0.738 so static axle never clashes).
    horn_chrome = (194, 201, 214)
    yoke_dark = (6, 6, 7)
    for side, sign, track in (("l", -1.0, "outside_yoke"), ("r", 1.0, "outside_yoke.001")):
        # Second working load horn pair at y = -0.450, z = 0.245
        y_mid = -0.450
        stop_mid = make_rod_obj(f"mid_horn_stop_{side}",
                                [sign * 0.562, y_mid, 0.245],
                                [sign * 0.584, y_mid, 0.245], 0.042, [0, 0, 0])
        add_shape(clip, overlay, stop_mid, 1, CHARCOAL, track)
        horn_mid = make_rod_obj(f"mid_load_horn_{side}",
                                [sign * 0.584, y_mid, 0.245],
                                [sign * 0.850, y_mid, 0.245], 0.025, [0, 0, 0])
        add_shape(clip, overlay, horn_mid, 3, horn_chrome, track)

        # Rear counterweight tail extension behind lever_pivot_collar (y = -0.742)
        # Clear of static lever_axle (y >= -0.732) and floor/rail_shoe across all 17 frames
        tail = make_chamfered_box(
            f"cw_tail_{side}",
            center=[sign * 0.540, (-0.885 + (-0.738)) / 2, 0.245],
            size=(0.054, -0.738 - (-0.885), 0.054),
            chamfer=0.004,
        )
        add_shape(clip, overlay, tail, 2, yoke_dark, track)

        y_cw = -0.850
        stop_cw = make_rod_obj(f"cw_horn_stop_{side}",
                               [sign * 0.562, y_cw, 0.245],
                               [sign * 0.584, y_cw, 0.245], 0.042, [0, 0, 0])
        add_shape(clip, overlay, stop_cw, 1, CHARCOAL, track)
        horn_cw = make_rod_obj(f"cw_load_horn_{side}",
                               [sign * 0.584, y_cw, 0.245],
                               [sign * 0.815, y_cw, 0.245], 0.025, [0, 0, 0])
        add_shape(clip, overlay, horn_cw, 3, horn_chrome, track)


FIXES = {
    "smith_shoulder_press": smith_shoulder_press,
    "lateral_raise_machine": lateral_raise_dual,
    "lateral_raise_machine~m=single": single_arm_lateral_raise,
    "pulldown_machine~m=plate": pulldown_front_plate,
    "belt_squat": belt_squat,
}


def apply(view, only=None):
    view = Path(view)
    manifest_path = view / "data/wgm_manifest.json"
    manifest = json.loads(manifest_path.read_text())
    cat = Catalog(view / "data/parts.bin")
    for key in (FIXES if only is None else only):
        overlay = manifest["machineOverlays"][key]
        if overlay.get("p3cReferenceFit"):
            continue
        clip = Clip(view, key, cat)
        FIXES[key](clip, overlay)
        clip.save()
        overlay["p3cReferenceFit"] = True
        print(key, flush=True)
    cat.save()
    manifest_path.write_text(json.dumps(manifest, separators=(",", ":")))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("view", type=Path)
    parser.add_argument("--only", nargs="+", choices=list(FIXES))
    args = parser.parse_args()
    apply(args.view, args.only)
