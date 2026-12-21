"""Blender -b --factory-startup -P head_v2_rollout.py -- <staging-directory>."""

import sys
from pathlib import Path

import bpy
import numpy as np

sys.path.insert(0, str(Path(__file__).resolve().parent))
import head_v2 as H
import hero_gear as gear


def snapshot(body):
    rig = body.find_armature()
    return (
        H.topology(body),
        [e.vertices[:] for e in body.data.edges],
        [m.name for m in body.data.materials],
        [p.material_index for p in body.data.polygons],
        [
            (p.name, p.parent and p.parent.name, np.array(p.matrix_basis))
            for p in rig.pose.bones
        ],
        [[(g.group, g.weight) for g in v.groups] for v in body.data.vertices],
    )


def rollout(src, dest):
    bpy.ops.wm.open_mainfile(filepath=str(src), use_scripts=False)
    expected = {}
    for body in [
        o for o in bpy.data.objects if o.type == "MESH" and o.vertex_groups.get("head")
    ]:
        if body.data.users != 1:
            raise ValueError("Shared body mesh")
        arm = body.find_armature()
        if arm.name == "Hero_Rookie":
            H.normalize_rookie(body)
        signature = snapshot(body)
        old = H.points(body)
        mapping = H.apply(body)
        new = H.points(body)
        H.apply(body)
        assert np.array_equal(new, H.points(body))
        fixed = sorted(set(range(len(old))) - set(map(int, mapping["depth"])))
        assert np.array_equal(new[fixed], old[fixed])
        for child in arm.children:
            if child.name.endswith("_Hair"):
                H.refit_hair(body, child, old)
                H.seat_hair(body, child)
        roots = gear.get_gear_roots(arm)
        if all(roots.values()) and not roots["cap"].get("reels_fit"):
            result = gear.attach_gear(
                arm,
                body,
                show_cap=not roots["cap"].hide_render,
                show_headset=not roots["headset"].hide_render,
            )
            result["cap_root"]["reels_fit"] = H.MASTER["version"]
        expected[body.name] = signature, new
    assert len(expected) == (6 if src.stem == "cast_library" else 1)
    bpy.context.preferences.filepaths.save_version = 0
    bpy.ops.wm.save_as_mainfile(
        filepath=str(dest), copy=True, compress=True, relative_remap=False
    )
    bpy.ops.wm.open_mainfile(filepath=str(dest), use_scripts=False)
    for name, (before, coords) in expected.items():
        obj = bpy.data.objects[name]
        after = snapshot(obj)
        assert np.array_equal(coords, H.points(obj))
        assert before[:4] == after[:4] and before[5] == after[5]
        for b, c in zip(before[4], after[4], strict=True):
            assert b[:2] == c[:2] and np.allclose(b[2], c[2], atol=1e-6)
        print("Verified", name, flush=True)


if __name__ == "__main__":
    stage = Path(sys.argv[sys.argv.index("--") + 1]).resolve()
    stage.mkdir(parents=True, exist_ok=True)
    for name in [
        "v6",
        "cast_library",
        "extra_female",
        "extra_grandpa",
        "extra_grandma",
        "extra_ajumma",
        "hero_rookie",
    ]:
        src = (
            H.ROOT
            / ("cast" if name == "cast_library" else "models")
            / (name + ".blend")
        )
        dest = stage / ("v6_reel.blend" if name == "v6" else src.name)
        if dest == src:
            raise ValueError("Use a separate staging directory")
        rollout(src, dest)
