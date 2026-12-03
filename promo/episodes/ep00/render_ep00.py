"""Render the unique EP00 frames in EEVEE and assemble held frames at 24 fps.

Run with ep00.blend open in background Blender. Pass --spot after Blender's
argument separator to render three review frames per cut where available.
"""
import shutil
import subprocess
import sys
from pathlib import Path

import bpy

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))
from build_ep00 import CUTS


def prepare_preview(scene):
    # Keep the actual set pieces the cameras use. The saved episode retains the
    # entire gym, including the annex meshes, mirror probes and shop interiors.
    roots = ("P_power_rack", "P_barbell", "Gym_InfoDesk", "EP00 Aqua", "EP00 Clerk",
             "P_flat_bench", "P_plate_tree", "P_shoulder_press_machine")
    keep = set()
    for name in roots:
        root = scene.objects[name]
        keep.update((root, *root.children_recursive))
    for name in ("EP00", "DETAIL_gym_wall_graphics"):
        keep.update(bpy.data.collections[name].all_objects)
    structure = ("FloorBacking", "RubberFloorTiles", "Wall_Back", "Wall_Front",
                 "Wall_Left", "Wall_Right", "Platform_", "Wainscot_", "Mirror",
                 "CeilingStrip_", "Dgym_ceiling_Speaker", "Dgym_ceiling_Devices", "Dgym_ceiling_LED")
    lighting = ("StripArea_", "StripWash_", "InfoLogo_MainSign_LEDWash", "Daylight room fill")
    for obj in scene.objects:
        if obj.name == "Ceiling" or obj.name.startswith(structure + lighting):
            if obj.type != "LIGHT_PROBE":
                keep.add(obj)
    bpy.data.batch_remove(set(scene.objects) - keep)
    print(f"EP00 EEVEE preview: {len(keep)} gym/cast objects", flush=True)

    for light in bpy.data.lights:
        light.use_shadow = False
    for obj in scene.objects:
        for modifier in obj.modifiers:
            if modifier.type not in {"ARMATURE", "ARRAY"}:
                modifier.show_render = False
                modifier.show_viewport = False
    scene.render.use_persistent_data = True
    scene.render.use_simplify = True
    scene.render.simplify_subdivision = 0
    scene.eevee.taa_render_samples = 1


def main(spot=False):
    scene = bpy.context.scene
    scratch = HERE.parents[2] / "work/sol_20261203/ep00_frames_eevee_light"
    scratch.mkdir(parents=True, exist_ok=True)
    prepare_preview(scene)
    scene.render.image_settings.file_format = "JPEG"
    scene.render.image_settings.quality = 93
    scene.render.filepath = str(scratch)
    instances = {}
    unique = []
    for _, first, last, stride in CUTS:
        new_images = list(range(first, last+1, stride))
        unique.extend(new_images)
        if spot:
            new_images = sorted({new_images[0], new_images[len(new_images)//2], new_images[-1]})
            for frame in new_images:
                instances[frame] = scratch / f"image_{frame:04d}.jpg"
        else:
            for frame in range(first, last+1):
                instances[frame] = scratch / f"image_{first + ((frame-first)//stride)*stride:04d}.jpg"
    assert len(unique) == 323
    samples = set(instances.values())
    changed = Path(bpy.data.filepath).stat().st_mtime
    scene.render.use_overwrite = False
    scene.render.use_placeholder = False
    scene.render.filepath = str(scratch / "image_")
    # One animation render keeps its render dependency graph across frames.
    # Empty files tell Blender where it should skip a render entirely.
    placeholders = []
    for frame in range(1, 532):
        path = scratch / f"image_{frame:04d}.jpg"
        if path.exists() and (path.stat().st_size == 0 or path.stat().st_mtime < changed):
            path.unlink()
        if path not in samples and not path.exists():
            path.touch()
            placeholders.append(path)
    try:
        bpy.ops.render.render(animation=True)
    finally:
        for path in placeholders:
            path.unlink(missing_ok=True)
    assert all(p.is_file() and p.stat().st_size for p in samples)
    if spot:
        return
    assert list(instances) == list(range(1, 532))
    ffmpeg = shutil.which("ffmpeg")
    if not ffmpeg:
        raise RuntimeError("ffmpeg is needed to assemble the animatic")
    output = HERE / "render/ep00_animatic_v1.mp4"
    output.parent.mkdir(exist_ok=True)
    temporary = output.with_suffix(".tmp.mp4")
    process = subprocess.Popen([ffmpeg, "-hide_banner", "-loglevel", "error", "-y",
                                "-f", "image2pipe", "-framerate", "24", "-c:v", "mjpeg", "-i", "pipe:0",
                                "-frames:v", "531", "-an", "-c:v", "libx264", "-preset", "fast",
                                "-pix_fmt", "yuv420p", "-movflags", "+faststart", str(temporary)],
                               stdin=subprocess.PIPE)
    with process.stdin:
        for image in instances.values():
            process.stdin.write(image.read_bytes())
    if process.wait():
        raise RuntimeError("ffmpeg could not assemble the animatic")
    temporary.replace(output)
    print(f"{len(unique)} unique images, {len(instances)} output frames: {output}", flush=True)


if __name__ == "__main__":
    main(spot="--spot" in sys.argv)
