"""Fit reference-machine tower positions and equipment linkages in a built viewer stage."""
import argparse
import json
from pathlib import Path
import re
import struct

import numpy as np
from scipy.spatial.transform import Rotation

from fit_app3d_clash_fixes import Catalog, Clip


def object_named(clip, name):
    return next(o for o in clip.raw["objects"] if o["name"] == name)


def world_vertices(clip, index):
    _, pid, _, _, pose = clip.rec(index)
    return Rotation.from_quat(pose[3:7]).apply(clip.cat.verts(pid) * pose[7:]) + pose[:3]


def put_static_mesh(clip, index, vertices):
    off, pid, _, nf, pose = clip.rec(index)
    if nf != 1:
        raise ValueError(f"{clip.key} moving link {index}")
    local = Rotation.from_quat(pose[3:7]).inv().apply(vertices - pose[:3]) / pose[7:]
    struct.pack_into("<H", clip.blob, off, clip.cat.add_like(pid, local))


def aim_segment(vertices, at, end, new_at, new_end):
    """Rotate a straight member between new attachment points and resize its axial dimension only."""
    direction = end - at
    target = new_end - new_at
    unit = direction / np.linalg.norm(direction)
    v = vertices - at
    along = (v @ unit)[:, None]
    rotation, _ = Rotation.align_vectors([target / np.linalg.norm(target)], [unit])
    return new_at + rotation.apply(v - along * unit) + along * target / np.linalg.norm(direction)


def static_link(clip, index, mapping, obj=None):
    v = world_vertices(clip, index)
    centre = (v.min(0) + v.max(0)) / 2
    u = np.linalg.svd(v - centre, full_matrices=False)[2][0]
    proj = (v - centre) @ u
    a, b = centre + u * proj.min(), centre + u * proj.max()
    def transform(vertices):
        return aim_segment(vertices, a, b, mapping(a), mapping(b))
    put_static_mesh(clip, index, transform(v))
    if obj is not None:
        m = np.array(obj["m"][0]).reshape(4, 4)
        local = np.array(obj["verts"]).reshape(-1, 3)
        vertices = transform(local @ m[:3, :3] + m[3, :3])
        obj["verts"] = np.round((vertices - m[3, :3]) @ np.linalg.inv(m[:3, :3]), 7).ravel().tolist()


def rigid_record(clip, index, axis, destination, rotation):
    off, _, _, nf, pose = clip.rec(index)
    if rotation is None:
        clip.rec_shift(index, destination - axis)
        return
    # Stock tower tracks translate only in Z, leaving their packed deltas unchanged on a yaw.
    if nf > 1:
        flags = clip.blob[off + 6]
        delta = np.frombuffer(clip.blob, "<i2", (nf-1)*3, off+50).reshape(-1, 3)
        if not flags & 2 or np.any(delta[:, :2]):
            raise ValueError(f"{clip.key} nonvertical tower record {index}")
    xyz = destination + rotation.apply(pose[:3] - axis)
    quat = (rotation * Rotation.from_quat(pose[3:7])).as_quat()
    struct.pack_into("<7f", clip.blob, off+10, *xyz, *quat)


def rigid_object(clip, obj, axis, destination, rotation):
    if rotation is None:
        clip.obj_shift(obj, destination - axis)
        return
    for values in obj["m"]:
        m = np.array(values).reshape(4, 4)
        m[3, :3] = rotation.apply(m[3, :3] - axis) + destination
        m[:3, :3] = m[:3, :3] @ rotation.as_matrix().T
        values[:] = np.round(m, 7).ravel().tolist()


def relocate_kit(clip, overlay, dest, yaw, expected_axis, first):
    tower, = overlay["kitTowers"]
    axis = np.r_[tower["axis"], 0.]
    destination = np.r_[dest, 0.]
    if not np.allclose(axis[:2], expected_axis):
        raise ValueError(f"{clip.key}: unexpected stock tower at {axis}")
    rot = Rotation.from_euler("z", yaw, degrees=True) if yaw else None
    # Current unification pass emits the 20 castings, in triples with their labels, after
    # 32 housing records. Check every one before addressing the kit as an assembly.
    for i in range(20):
        lo, hi = clip.rec_box0(first+32+3*i)
        if np.linalg.norm((hi+lo)[:2]/2 - axis[:2]) > .002 or abs(hi[2]-lo[2]-.035) > .002:
            raise ValueError(f"{clip.key}: unexpected tower kit ordering")
    for i in [*range(first, first+97), *range(len(clip.spans)-4, len(clip.spans))]:
        rigid_record(clip, i, axis, destination, rot)
    for o in clip.raw["objects"]:
        if re.fullmatch(r"(rest|selected)_plate_\d+|selector_pin", o["name"]):
            rigid_object(clip, o, axis, destination, rot)
    tower["axis"] = list(dest)
    if yaw:
        tower["window"] = {"+x":"-x", "-x":"+x", "+y":"-y", "-y":"+y"}[tower["window"]]


def opposite_x(point):
    return point * [-1, 1, 1]


def pulldown(clip, overlay):
    front = clip.key == "pulldown_machine~m=pin"
    x, y = (-.74, .42) if front else (.76, .22)
    relocate_kit(clip, overlay, [-x, y], 180 if front else 0, [x, y], 0)
    # The two lowest feed sheaves and the crown move across the same sagittal plane.
    for i in [97, 98, 99, 100, 101, 102, 104, 106, 152]:
        centre = np.mean(clip.rec_box0(i), axis=0)
        clip.rec_shift(i, opposite_x(centre) - centre)
    for i in (103, 105):
        static_link(clip, i, opposite_x)
    for i, name in [(108, "base_arch_cross"), (116, "base_stack_tie")]:
        static_link(clip, i, opposite_x, object_named(clip, name))


FIXES = {
    "lever_pulldown~m=pin": pulldown,
    "pulldown_machine~m=pin": pulldown,
}


def apply(view, only=None):
    view = Path(view)
    manifest_file = view / "data/wgm_manifest.json"
    manifest = json.loads(manifest_file.read_text())
    catalog = Catalog(view / "data/parts.bin")
    for key in only or FIXES:
        overlay = manifest["machineOverlays"][key]
        if overlay.get("referenceFitP2"):
            continue
        clip = Clip(view, key, catalog)
        FIXES[key](clip, overlay)
        clip.save()
        overlay["referenceFitP2"] = True
    catalog.save()
    manifest_file.write_text(json.dumps(manifest, separators=(",", ":")))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("view", type=Path)
    parser.add_argument("--only", nargs="+", choices=FIXES)
    args = parser.parse_args()
    apply(args.view, args.only)
