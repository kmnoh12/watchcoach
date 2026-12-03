"""Render the unique EP00 frames in EEVEE and assemble held frames at 24 fps.

Run with ep00.blend open in background Blender. Pass --spot after Blender's
argument separator to render three review frames per cut where available.
Pass --v2 to extend 5A and assemble the revised cut from the v1 JPEG cache.
"""
import shutil
import subprocess
import sys
from pathlib import Path

import bpy

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))
from build_ep00 import CUTS
from wc_lib import anim_fcurves

V1_CACHE = HERE.parents[2] / "work/sol_20261203/ep00_frames_eevee_light"
HOLD_ADDED = 24
BRACE_FIRST, BRACE_LAST = next((first, last) for shot, first, last, _ in CUTS if shot == "5A")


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
    scratch = V1_CACHE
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
    encode(instances.values(), 1)


def retime_brace(scene):
    # Remap the scene in memory. Stretch both the push-in and the brace
    # within 5A, with the same endpoints and camera handoff.
    def shifted(frame):
        if frame <= BRACE_FIRST:
            return frame
        if frame >= BRACE_LAST:
            return frame + HOLD_ADDED
        progress = (frame - BRACE_FIRST) / (BRACE_LAST - BRACE_FIRST)
        return frame + progress * HOLD_ADDED

    seen = set()
    for obj in scene.objects:
        for datablock in (obj, obj.data):
            if datablock is None:
                continue
            for curve in anim_fcurves(datablock):
                if curve.as_pointer() in seen:
                    continue
                seen.add(curve.as_pointer())
                for key in curve.keyframe_points:
                    left = shifted(key.handle_left.x)
                    right = shifted(key.handle_right.x)
                    key.co.x = shifted(key.co.x)
                    key.handle_left.x = left
                    key.handle_right.x = right
                curve.update()
    for marker in scene.timeline_markers:
        marker.frame = round(shifted(marker.frame))


def render_v2():
    scene = bpy.context.scene
    scratch = V1_CACHE.with_name("ep00_frames_v2_5a")
    shots = []
    for shot, first, last, stride in CUTS:
        if shot == "5A":
            new_last = last + HOLD_ADDED
            shots.extend(scratch / f"image_{f:04d}.jpg" for f in range(first, new_last + 1))
        else:
            for frame in range(first, last + 1):
                source = first + ((frame - first) // stride) * stride
                path = V1_CACHE / f"image_{source:04d}.jpg"
                if not path.is_file() or not path.stat().st_size:
                    raise FileNotFoundError(f"Missing v1 render to reuse: {path}")
                shots.append(path)

    assert len(shots) == 555 and len(set(shots)) == 347
    scratch.mkdir(parents=True, exist_ok=True)
    prepare_preview(scene)
    retime_brace(scene)
    scene.frame_start = BRACE_FIRST
    scene.frame_end = BRACE_LAST + HOLD_ADDED
    scene.frame_step = 1
    scene.render.image_settings.file_format = "JPEG"
    scene.render.image_settings.quality = 93
    scene.render.filepath = str(scratch / "image_")
    scene.render.use_overwrite = True
    scene.frame_set(BRACE_FIRST)
    assert scene.camera.name == "EP00 5A"
    bpy.ops.render.render(animation=True)
    encode(shots, 2)


def encode(images, version):
    images = list(images)
    ffmpeg = shutil.which("ffmpeg")
    if not ffmpeg:
        raise RuntimeError("ffmpeg is needed to assemble the animatic")
    output = HERE / f"render/ep00_animatic_v{version}.mp4"
    output.parent.mkdir(exist_ok=True)
    temporary = output.with_suffix(".tmp.mp4")
    process = subprocess.Popen([ffmpeg, "-hide_banner", "-loglevel", "error", "-y",
                                "-f", "image2pipe", "-framerate", "24", "-c:v", "mjpeg", "-i", "pipe:0",
                                "-frames:v", str(len(images)), "-an", "-c:v", "libx264", "-preset", "fast",
                                "-pix_fmt", "yuv420p", "-movflags", "+faststart", str(temporary)],
                               stdin=subprocess.PIPE)
    with process.stdin:
        for image in images:
            process.stdin.write(image.read_bytes())
    if process.wait():
        raise RuntimeError("ffmpeg could not assemble the animatic")
    temporary.replace(output)
    print(f"{len(set(images))} unique images, {len(images)} output frames: {output}", flush=True)


if __name__ == "__main__":
    if "--v2" in sys.argv:
        render_v2()
    else:
        main(spot="--spot" in sys.argv)
