"""Open the intended EP02 scene in Blender and run this file to replace and save.
CLI: blender -b <target.blend> --python-exit-code 1 -P apply_tumbler.py
The open file is the only save target. For a rehearsal, open a disposable copy.
"""
from math import atan2, cos, pi, sin
from pathlib import Path

import bpy
from mathutils import Vector


OLD = "EP02_SeatBottle_Dgym_life_Shaker_chestpress"
ROOT = "EP02_UpgradedTumbler"
ASSET = Path(__file__).resolve().parent / "props" / "tumbler_upgraded.blend"


def seat_height(seat, x, y, start_z):
    """Find the top of the evaluated seat directly under a world-space point."""
    matrix = seat.matrix_world
    inverse = matrix.inverted()
    origin = inverse @ Vector((x, y, start_z))
    down = inverse.to_3x3() @ Vector((0, 0, -1))
    hit, position, normal, _ = seat.ray_cast(origin, down.normalized())
    world_normal = (inverse.to_3x3().transposed() @ normal).normalized()
    if not hit or world_normal.z < 0.9999:
        raise RuntimeError("Expected an upward-facing, level chest press seat.")
    return (matrix @ position).z


def replace():
    scene = bpy.context.scene
    if not bpy.data.filepath:
        raise RuntimeError("Open a saved EP02 scene first.")
    old = scene.objects.get(OLD)
    if old is None and scene.objects.get(ROOT):
        print("The upgraded tumbler is already installed.")
        return
    if old is None or bpy.data.objects.get(ROOT) or bpy.data.collections.get(ROOT):
        raise RuntimeError("Could not identify an unmodified EP02 bottle setup.")

    seat = scene.objects["seat.005"].evaluated_get(bpy.context.evaluated_depsgraph_get())
    x, y, z = old.matrix_world.translation
    surface = seat_height(seat, x, y, z + 0.3)
    for i in range(32):
        a = 2 * pi * i / 32
        rim = seat_height(seat, x + .040 * cos(a), y + .040 * sin(a), z + .3)
        if abs(rim - surface) > 1e-6:
            raise RuntimeError("The bottle footprint does not fit the level seat.")

    frame, subframe = scene.frame_current, scene.frame_subframe
    try:
        scene.frame_set(71)
        camera = scene.objects["Cam_4A_Bottle"].matrix_world.translation
        yaw = atan2(camera.x - x, y - camera.y)
    finally:
        scene.frame_set(frame, subframe=subframe)

    with bpy.data.libraries.load(str(ASSET), link=False) as (source, loaded):
        if ROOT not in source.collections:
            raise RuntimeError("The asset has no tumbler collection.")
        loaded.collections = [ROOT]
    collection = loaded.collections[0]
    root = collection.objects[ROOT]
    if root.type != "EMPTY" or not root.children:
        raise RuntimeError("Invalid tumbler hierarchy.")
    for parent in old.users_collection:
        parent.children.link(collection)
    root.location = (x, y, surface)
    root.rotation_euler.z = yaw
    bpy.context.view_layer.update()
    # Preserve object references (including camera focus targets) if present.
    for parent in list(old.users_collection):
        parent.objects.unlink(old)
    old.user_remap(root)
    bpy.data.objects.remove(old, do_unlink=True)
    result = bpy.ops.wm.save_as_mainfile(filepath=bpy.data.filepath)
    if result != {"FINISHED"}:
        raise RuntimeError("Saving the replacement failed.")
    print(f"Installed {ROOT} on the seat at Z={surface:.8f} m.")


if __name__ == "__main__":
    replace()


