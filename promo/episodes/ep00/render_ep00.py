"""Render the unique EP00 frames in EEVEE and assemble held frames at 24 fps.

Run with ep00.blend open in background Blender. This renders v3 by default
from the current scene. Pass --spot after Blender's argument separator
to render three review frames per cut where available.
Pass --v2 with the original untimed blend to reproduce the previous edit.
"""
import shutil
import subprocess
import sys
from pathlib import Path

import bpy

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))
from build_ep00 import BRACE_FIRST, BRACE_LAST, CUTS, HOLD_ADDED, retime_brace

V1_CACHE = HERE.parents[2] / "work/sol_20261203/ep00_frames_eevee_light"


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
            if modifier.type not in {"ARMATURE", "ARRAY"} and modifier.name != "EP00 Clerk joint smoothing":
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
    render_missing(scene, scratch, set(instances.values()))
    if spot:
        return
    assert list(instances) == list(range(1, 532))
    encode(instances.values(), 1)


def render_missing(scene, scratch, samples):
    changed = Path(bpy.data.filepath).stat().st_mtime
    scene.render.use_overwrite = False
    scene.render.use_placeholder = False
    scene.render.filepath = str(scratch / "image_")
    # One animation render keeps its render dependency graph across frames.
    # Empty files tell Blender where it should skip a render entirely.
    placeholders = []
    for frame in range(scene.frame_start, scene.frame_end + 1):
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


def render_v2():
    scene = bpy.context.scene
    assert scene.frame_end == 531, "--v2 requires the original, untimed scene"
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


def render_v3(spot=False):
    scene = bpy.context.scene
    assert scene.frame_start == 1 and scene.frame_end == 555
    scratch = V1_CACHE.with_name("ep00_frames_v3")
    scratch.mkdir(parents=True, exist_ok=True)
    images, samples = [], set()
    for name, first, last, stride in CUTS:
        if name == "7A":
            # The ceiling-speaker insert is the only shot without either actor.
            previous = V1_CACHE / f"image_{first:04d}.jpg"
            if not previous.is_file() or not previous.stat().st_size:
                raise FileNotFoundError(previous)
            images.extend([previous] * (last - first + 1))
            continue
        if first > BRACE_LAST:
            first += HOLD_ADDED
            last += HOLD_ADDED
        elif name == "5A":
            last += HOLD_ADDED
        shot_images = [scratch / f"image_{f:04d}.jpg" for f in range(first, last + 1, stride)]
        images.extend(shot_images[(f - first) // stride] for f in range(first, last + 1))
        if spot:
            samples.update((shot_images[0], shot_images[len(shot_images) // 2], shot_images[-1]))
        else:
            samples.update(shot_images)
    assert len(images) == 555 and len(set(images)) == 347
    prepare_preview(scene)
    scene.render.image_settings.file_format = "JPEG"
    scene.render.image_settings.quality = 93
    render_missing(scene, scratch, samples)
    if not spot:
        assert len(samples) == 346
        encode(images, 3)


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
    elif "--v3" in sys.argv or bpy.context.scene.frame_end == 555:
        render_v3(spot="--spot" in sys.argv)
    else:
        assert bpy.context.scene.frame_end == 531
        main(spot="--spot" in sys.argv)
