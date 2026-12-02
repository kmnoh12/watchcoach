"""Group a real-machine tower position fixes (applied after p1/p2 deviations)."""
import argparse
import json
from pathlib import Path
import struct

import numpy as np
from scipy.spatial.transform import Rotation

from fit_app3d_clash_fixes import Catalog, Clip
from fit_app3d_deviations_p1 import add_record
from fit_app3d_deviations_p2 import (
    aim_segment,
    object_named,
    put_static_mesh,
    relocate_kit,
    rigid_object,
    world_vertices,
)
from fit_app3d_gc import make_tube_obj
from fit_app3d_structural import _part, _replace_mesh


def _cat_mesh(cat, pid):
    """Return (verts (V,3), tris (T,3), smooth) for catalog part pid."""
    rec = cat.recs[pid] if pid < len(cat.recs) else cat.extra[pid - len(cat.recs)]
    nv, nt, flags = struct.unpack_from("<HHB", rec, 0)
    mn = np.array(struct.unpack_from("<3f", rec, 8), dtype=float)
    sc = np.array(struct.unpack_from("<3f", rec, 20), dtype=float)
    v = mn + np.frombuffer(rec, "<u2", nv * 3, 32).reshape(-1, 3) * sc
    t = np.frombuffer(rec, "<u2", nt * 3, 32 + nv * 6).reshape(-1, 3).astype(np.int32)
    return v, t, bool(flags & 2)


def mirror_x_record(clip, index, obj=None):
    """Reflect a WGM2 record (and optional JSON object) across the X=0 plane."""
    off = clip.spans[index][0]
    pid, r, g, b, mat, flags, nf = struct.unpack_from("<H3BBBxH", clip.blob, off)
    b0 = np.array(struct.unpack_from("<10f", clip.blob, off + 10), dtype=float)

    v, t, smooth = _cat_mesh(clip.cat, pid)
    v_m = v * np.array([-1.0, 1.0, 1.0])
    t_m = t[:, [0, 2, 1]].ravel().tolist()
    new_pid = _part(clip, v_m, t_m, smooth)
    struct.pack_into("<H", clip.blob, off, new_pid)

    cur = off + 50
    pos = np.tile(b0[:3], (nf, 1))
    q = np.tile(b0[3:7], (nf, 1))
    pos_off = cur
    if nf > 1:
        pos[1:] += np.cumsum(np.frombuffer(clip.blob, "<i2", (nf - 1) * 3, cur).reshape(-1, 3), 0) / 1e4
        cur += (nf - 1) * 6
        q_off = cur
        if not (flags & 2):
            q[1:] += np.cumsum(np.frombuffer(clip.blob, "<i2", (nf - 1) * 4, cur).reshape(-1, 4), 0) / 32767.0
    q /= np.linalg.norm(q, axis=1, keepdims=True)

    pos_new = pos * np.array([-1.0, 1.0, 1.0])
    q_new = q * np.array([1.0, -1.0, -1.0, 1.0])
    for i in range(1, nf):
        if np.dot(q_new[i], q_new[i - 1]) < 0:
            q_new[i] = -q_new[i]

    struct.pack_into("<7f", clip.blob, off + 10, *pos_new[0], *q_new[0])
    if nf > 1:
        dpos = _pack_deltas(pos_new, 1e4).tobytes()
        clip.blob[pos_off:pos_off + len(dpos)] = dpos
        if not (flags & 2):
            dq = _pack_deltas(q_new, 32767.0).tobytes()
            clip.blob[q_off:q_off + len(dq)] = dq

    if obj is not None:
        lv = np.asarray(obj["verts"], float).reshape(-1, 3) * np.array([-1.0, 1.0, 1.0])
        lt = np.asarray(obj["tris"], int).reshape(-1, 3)[:, [0, 2, 1]]
        obj["verts"] = np.round(lv, 7).ravel().tolist()
        obj["tris"] = lt.ravel().tolist()
        S = np.diag([-1.0, 1.0, 1.0])
        for values in obj["m"]:
            m = np.array(values, float).reshape(4, 4)
            m[:3, :3] = S @ m[:3, :3] @ S
            m[3, 0] = -m[3, 0]
            values[:] = np.round(m, 7).ravel().tolist()


def _pack_deltas(arr, scale):
    """Error-feedback int16 cumulative deltas so base + cumsum(d)/scale tracks arr."""
    n = len(arr)
    out = np.empty((n - 1, arr.shape[1]), dtype="<i2")
    acc = arr[0].copy()
    for i in range(1, n):
        step = np.rint((arr[i] - acc) * scale)
        step = np.clip(step, -32767, 32767).astype("<i2")
        out[i - 1] = step
        acc = acc + step / scale
    return out


def rigid_transform_record(clip, index, pivot, dest, rot):
    """Rigidly move/rotate any WGM2 record (static or animated pos/quat) in-place."""
    off = clip.spans[index][0]
    pid, r, g, b, mat, flags, nf = struct.unpack_from("<H3BBBxH", clip.blob, off)
    b0 = np.array(struct.unpack_from("<10f", clip.blob, off + 10), dtype=float)
    pivot = np.asarray(pivot, float)
    dest = np.asarray(dest, float)

    cur = off + 50
    pos = np.tile(b0[:3], (nf, 1))
    q = np.tile(b0[3:7], (nf, 1))
    s = np.tile(b0[7:], (nf, 1))
    pos_off = cur
    if nf > 1:
        pos[1:] += np.cumsum(np.frombuffer(clip.blob, "<i2", (nf - 1) * 3, cur).reshape(-1, 3), 0) / 1e4
        cur += (nf - 1) * 6
        q_off = cur
        if not (flags & 2):
            q[1:] += np.cumsum(np.frombuffer(clip.blob, "<i2", (nf - 1) * 4, cur).reshape(-1, 4), 0) / 32767.0
            cur += (nf - 1) * 8

    q /= np.linalg.norm(q, axis=1, keepdims=True)
    if rot is None:
        pos_new = pos + (dest - pivot)
        q_new = q
    else:
        pos_new = rot.apply(pos - pivot) + dest
        q_new = (rot * Rotation.from_quat(q)).as_quat()
        for i in range(1, nf):
            if np.dot(q_new[i], q_new[i - 1]) < 0:
                q_new[i] = -q_new[i]

    struct.pack_into("<7f", clip.blob, off + 10, *pos_new[0], *q_new[0])
    if nf > 1:
        dpos = _pack_deltas(pos_new, 1e4).tobytes()
        clip.blob[pos_off:pos_off + len(dpos)] = dpos
        if not (flags & 2):
            dq = _pack_deltas(q_new, 32767.0).tobytes()
            clip.blob[q_off:q_off + len(dq)] = dq


def reaim_record(clip, index, new_a, new_b, obj=None):
    """Re-aim a straight static member between explicit world endpoints (closest match)."""
    v = world_vertices(clip, index)
    centre = (v.min(0) + v.max(0)) / 2
    u = np.linalg.svd(v - centre, full_matrices=False)[2][0]
    proj = (v - centre) @ u
    a, b = centre + u * proj.min(), centre + u * proj.max()
    new_a = np.asarray(new_a, float)
    new_b = np.asarray(new_b, float)
    # Pair original ends (a, b) with (new_a, new_b) by shorter total travel.
    if np.linalg.norm(a - new_b) + np.linalg.norm(b - new_a) < np.linalg.norm(a - new_a) + np.linalg.norm(b - new_b):
        new_a, new_b = new_b, new_a

    def transform(vertices):
        return aim_segment(vertices, a, b, new_a, new_b)

    put_static_mesh(clip, index, transform(v))
    if obj is not None:
        m = np.array(obj["m"][0]).reshape(4, 4)
        local = np.array(obj["verts"]).reshape(-1, 3)
        vertices = transform(local @ m[:3, :3] + m[3, :3])
        obj["verts"] = np.round((vertices - m[3, :3]) @ np.linalg.inv(m[:3, :3]), 7).ravel().tolist()


def triceps_extension(clip, overlay):
    """Move Cybex VR3 12080 tower from behind the back (-0.27, 0.79) to beside the seat (-0.60, 0.26)."""
    old_axis = np.array([-0.27, 0.79])
    new_axis = np.array([-0.60, 0.26])
    delta = np.array([new_axis[0] - old_axis[0], new_axis[1] - old_axis[1], 0.0])

    # Kit tower records 48..144 + placard (last 4 records 155..158), plus vertical stack cable rec[145].
    relocate_kit(clip, overlay, new_axis.tolist(), 0, old_axis.tolist(), 48)
    clip.rec_shift(145, delta)

    # Top pulley housing and stack/front pulleys ride with the tower.
    for idx, name in (
        (0, "pulley_housing"),
        (1, "pulley_stack"),
        (2, "pulley_stack_hub"),
        (3, "pulley_front"),
        (4, "pulley_front_hub"),
    ):
        clip.rec_shift(idx, delta)
        clip.obj_shift(object_named(clip, name), delta)

    # Cable from drive cam top to front pulley entry.
    reaim_record(
        clip,
        47,
        [-0.270, -0.210, 0.949],
        [new_axis[0], new_axis[1] - 0.301, 1.425],
        object_named(clip, "cable_cam"),
    )

    # Floor ties from seat frame into the relocated tower plinth (z = 0.052 < 0.115 plate bed).
    reaim_record(
        clip,
        5,
        [0.000, 0.230, 0.052],
        [new_axis[0] + 0.150, new_axis[1], 0.052],
        object_named(clip, "base_spine"),
    )
    reaim_record(
        clip,
        10,
        [0.180, 0.560, 0.052],
        [new_axis[0] + 0.120, new_axis[1] + 0.220, 0.052],
        object_named(clip, "base_rear_brace"),
    )

    # Backrest adjustment wrap arm: connect back_sleeve straight into the tower's rear-inner post.
    back_arm = make_tube_obj(
        "back_wrap_arm",
        [0.000, 0.560, 0.780],
        [new_axis[0] + 0.148, new_axis[1] + 0.229, 0.780],
        0.048,
        [0, 0, 0],
    )
    _replace_mesh(clip, "back_wrap_arm", back_arm)

    # Pivot boom & gusset: start on the rear face of pivot_bearing (clear of lever_arm_drive max y=-0.134).
    boom = make_tube_obj(
        "pivot_boom",
        [-0.325, -0.108, 0.864],
        [new_axis[0], new_axis[1] - 0.240, 0.875],
        0.052,
        [0, 0, 0],
    )
    _replace_mesh(clip, "pivot_boom", boom)
    reaim_record(
        clip,
        31,
        [-0.450, -0.050, 0.855],
        [new_axis[0], new_axis[1] - 0.240, 0.700],
        object_named(clip, "pivot_gusset"),
    )
    # Move pin-detail gusset mount cap (rec[148]) onto the relocated gusset-to-tower joint.
    lo148, hi148 = clip.rec_box0(148)
    c148 = (lo148 + hi148) / 2
    clip.rec_shift(148, np.array([new_axis[0], new_axis[1] - 0.240, 0.700]) - c148)


def assisted_dip(clip, overlay):
    """Center GymKing GK-8220 tower on the kneeling-pad midline (0.57, -1.69) -> (0.0, -1.69)."""
    old_axis = np.array([0.57, -1.69])
    new_axis = np.array([0.00, -1.69])
    delta = np.array([new_axis[0] - old_axis[0], new_axis[1] - old_axis[1], 0.0])

    # 1. Move kit tower (rec[49..145] + placard rec[202..205]) and vertical stack cable rec[146].
    relocate_kit(clip, overlay, new_axis.tolist(), 0, old_axis.tolist(), 49)
    clip.rec_shift(146, delta)

    # 2. Align the upper pulley plane (originally angled -40.65 deg from +Y) straight along +Y at X=0.
    c0 = np.mean(clip.rec_box0(0), axis=0)
    c1 = np.mean(clip.rec_box0(3), axis=0)
    d_p = c1[:2] - c0[:2]
    yaw = np.arctan2(d_p[0], d_p[1])  # ~ -40.65 deg: rotates d_p onto +Y
    rot = Rotation.from_euler("z", yaw)

    old_stack_piv = np.array([0.57, -1.69, 0.0])
    new_stack_piv = np.array([0.00, -1.69, 0.0])
    # Pulley 0 assembly (rec[0..2], sheave_cheek_0_0/1 rec[173..174], saddle rec[175], wrap rec[177..184]).
    for idx in [0, 1, 2, 173, 174, 175, *range(177, 185)]:
        rigid_transform_record(clip, idx, old_stack_piv, new_stack_piv, rot)
    for name in (
        "pulley", "pulley_hub",
        "sheave_cheek_0_0", "sheave_cheek_0_1", "sheave_saddle_0",
        *(f"sheave_wrap_0_{i}" for i in range(8)),
    ):
        rigid_object(clip, object_named(clip, name), old_stack_piv, new_stack_piv, rot)

    old_c2_piv = np.array([0.175, -1.230, 0.0])
    new_c2_piv = np.array([0.000, -1.230, 0.0])
    # Pulley 1 assembly (rec[3..6], sheave_cheek_1_0/1 rec[185..186], saddle rec[187], wrap rec[189..196]).
    for idx in [3, 4, 5, 6, 185, 186, 187, *range(189, 197)]:
        rigid_transform_record(clip, idx, old_c2_piv, new_c2_piv, rot)
    for name in (
        "pulley.001", "pulley_hub.001",
        "sheave_cheek_1_0", "sheave_cheek_1_1", "sheave_saddle_1",
        *(f"sheave_wrap_1_{i}" for i in range(8)),
    ):
        rigid_object(clip, object_named(clip, name), old_c2_piv, new_c2_piv, rot)

    # Vertical moving cable.002 (rec[12..13]) and carriage_eye (rec[172]) translate straight onto X=0.
    c2_shift = new_c2_piv - old_c2_piv
    for idx in (12, 13, 172):
        clip.rec_shift(idx, c2_shift)
    for name in ("cable.002", "carriage_eye"):
        clip.obj_shift(object_named(clip, name), c2_shift)

    # Horizontal top cable.001 (rec[10..11]) meets the two top sheave wraps cleanly without cutting the pulley rims.
    new_c0 = np.mean(clip.rec_box0(0), axis=0)
    new_c1 = np.mean(clip.rec_box0(3), axis=0)
    reaim_record(
        clip, 10, [0.0, new_c0[1] + 0.010, 2.1452], [0.0, new_c1[1] - 0.010, 2.1452],
        object_named(clip, "cable.001"),
    )
    reaim_record(clip, 11, [0.0, new_c0[1] + 0.010, 2.1452], [0.0, new_c1[1] - 0.010, 2.1452])

    # Re-aim sheave support arms horizontally below the pulleys (z < 2.017) into the tower's front-left upright.
    s0 = np.mean(clip.rec_box0(175), axis=0)
    s1 = np.mean(clip.rec_box0(187), axis=0)
    anchor = np.array([0.220, -1.542, 1.950])
    reaim_record(clip, 176, s0, anchor, object_named(clip, "sheave_arm_0"))
    reaim_record(clip, 188, s1, anchor, object_named(clip, "sheave_arm_1"))
    c197 = np.mean(clip.rec_box0(197), axis=0)
    clip.rec_shift(197, anchor - c197)

    # Trim base_cross (+X overhang 0.65..0.90) so the floor crossrail is symmetric [-0.65, +0.65].
    clip.rec_trim(9, 0, 1, 0.25)
    clip.obj_trim(object_named(clip, "base_cross"), 0, 1, 0.25)

    # Mirror rear_shoe_0 (rec[154] at X=-0.65) onto the newly exposed rear end of foot.001 (X=+0.65).
    off154, _, _, _, pose154 = clip.rec(154)
    shoe = bytearray(clip.blob[off154:off154 + 50])
    struct.pack_into("<f", shoe, 10, -pose154[0])
    add_record(clip, overlay, shoe)


def glute_kickback(clip, overlay):
    """Move Impulse IF9326 tower and kickback drive from user's left (+X) to right (-X), pin facing user (+x)."""
    # 1. Relocate kit tower (rec[0..96] + placard rec[153..156]) from (+0.78, -0.18) to (-0.78, -0.18)
    #    with 180 deg Z rotation so window flips -x -> +x (facing the user).
    relocate_kit(clip, overlay, [-0.78, -0.18], 180, [0.78, -0.18], 0)

    # Crown pulley, hub, vertical stack cable at x=+0.78 -> x=-0.78; top horizontal cable [0.52,0.78] -> [-0.78,-0.52].
    for idx in (97, 98, 100):
        clip.rec_shift(idx, np.array([-1.56, 0.0, 0.0]))
    clip.rec_shift(99, np.array([-1.30, 0.0, 0.0]))

    # 2. Mirror base frame rectangle [-0.36, +0.78] -> [-0.78, +0.36] (keep standing_platform & base_spine untouched).
    base_shifts = [
        (101, "base_left", +0.72),
        (102, "base_right", -1.56),
        (103, "base_front", -0.42),
        (104, "base_rear", -0.42),
        (105, "base_mid_cross", -0.42),
        (107, "foot_pad_fl", +0.72),
        (108, "foot_pad_rl", +0.72),
        (109, "foot_pad_fr", -1.56),
        (110, "foot_pad_rr", -1.56),
    ]
    for idx, name, dx in base_shifts:
        d = np.array([dx, 0.0, 0.0])
        clip.rec_shift(idx, d)
        clip.obj_shift(object_named(clip, name), d)
    # Floor anchor bolts matching the four foot pads.
    for idx, dx in ((146, +0.72), (147, +0.72), (148, -1.56), (149, -1.56)):
        clip.rec_shift(idx, np.array([dx, 0.0, 0.0]))

    # 3. Mirror pivot column, overhead pulley bridge/arm, and kickback arm to the right side (-X).
    arm_shifts = [
        (126, "pivot_column", -1.04),
        (127, "pivot_housing", -1.04),
        (128, "pivot_axle", -1.00),
        (129, "pulley_bridge", -1.04),
        (130, "pulley_top_arm", -1.30),
        (131, "pulley_piv_top", -1.04),
        (132, "pulley_stack_top", -1.56),
        (133, "lever_hub", -0.88),
        (135, "kick_arm_upper", -0.88),
        (136, "kick_arm_mid", -0.88),
        (137, "kick_arm_lower", -0.88),
        (138, "kick_arm_gusset", -0.88),
    ]
    for idx, name, dx in arm_shifts:
        d = np.array([dx, 0.0, 0.0])
        clip.rec_shift(idx, d)
        clip.obj_shift(object_named(clip, name), d)

    # Outer axle cap (rec[145]): rotate 180 deg around Z through (0, -0.179, 1.4) so it sits on x=-0.60..-0.647.
    rigid_transform_record(
        clip, 145, [0.0, -0.179, 1.4], [0.0, -0.179, 1.4], Rotation.from_euler("z", 180, degrees=True),
    )

    # cable_cam_arm (rec[134]) angles outward from lever_hub (0.44) to pivot plane (0.52): mirror cleanly across X=0.
    mirror_x_record(clip, 134, object_named(clip, "cable_cam_arm"))

    # 4. Extend roller_axle (rec[139]) along its local Z (= world +X) from [-0.06, +0.44] to [-0.44, +0.255]
    #    so it bridges the right-side kick_arm_lower (-0.44) cleanly through the untouched sole_roller [-0.055, +0.255].
    off139, pid139, _, _, _ = clip.rec(139)
    v139 = clip.cat.verts(pid139).copy()
    zlo, zhi = v139[:, 2].min(), v139[:, 2].max()
    v139[:, 2] = -0.380 + (v139[:, 2] - zlo) / (zhi - zlo) * 0.695
    struct.pack_into("<H", clip.blob, off139, clip.cat.add_like(pid139, v139))
    obj139 = object_named(clip, "roller_axle")
    lv = np.asarray(obj139["verts"], float).reshape(-1, 3)
    lz0, lz1 = lv[:, 2].min(), lv[:, 2].max()
    lv[:, 2] = -0.380 + (lv[:, 2] - lz0) / (lz1 - lz0) * 0.695
    obj139["verts"] = np.round(lv, 7).ravel().tolist()


FIXES = {
    "machine_triceps_extension": triceps_extension,
    "assisted_dip": assisted_dip,
    "glute_kickback_machine": glute_kickback,
}


def apply(view, only=None):
    view = Path(view)
    manifest_file = view / "data/wgm_manifest.json"
    manifest = json.loads(manifest_file.read_text())
    catalog = Catalog(view / "data/parts.bin")
    for key in only or FIXES:
        overlay = manifest["machineOverlays"][key]
        if overlay.get("referenceFitP3a"):
            continue
        clip = Clip(view, key, catalog)
        FIXES[key](clip, overlay)
        clip.save()
        overlay["referenceFitP3a"] = True
        print(key, flush=True)
    catalog.save()
    manifest_file.write_text(json.dumps(manifest, separators=(",", ":")))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("view", type=Path)
    parser.add_argument("--only", nargs="+", choices=list(FIXES))
    args = parser.parse_args()
    apply(args.view, args.only)
