"""Group a real-machine tower position fixes (applied after p1/p2 deviations)."""
import argparse
import json
from pathlib import Path
import struct

import numpy as np

from fit_app3d_clash_fixes import Catalog, Clip
from fit_app3d_deviations_p2 import (
    aim_segment,
    object_named,
    put_static_mesh,
    relocate_kit,
    world_vertices,
)
from fit_app3d_gc import make_tube_obj
from fit_app3d_structural import _replace_mesh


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


FIXES = {
    "machine_triceps_extension": triceps_extension,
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
