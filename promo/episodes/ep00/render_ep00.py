"""Render the unique EP00 frames in EEVEE and assemble held frames at 24 fps.

Run with ep00.blend open in background Blender. This renders v4 by default
from the current scene. Pass --spot after Blender's argument separator
to render three review frames per cut where available.
Use --batch START END to render a frame range, then --assemble when complete.
Pass --v2 with the original untimed blend to reproduce the previous edit.
"""
import argparse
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
    scene.render.engine = "BLENDER_EEVEE"
    scene.render.resolution_x = 1080
    scene.render.resolution_y = 1920
    scene.render.resolution_percentage = 50
    scene.render.use_motion_blur = False
    scene.render.use_persistent_data = True
    scene.render.use_simplify = True
    scene.render.simplify_subdivision_render = 0
    scene.eevee.use_raytracing = False
    scene.eevee.taa_render_samples = 1
    scene.eevee.shadow_resolution_scale = 0.0625
    scene.eevee.shadow_pool_size = "512"
    scene.eevee.gi_cubemap_resolution = "128"
    if scene.world:
        scene.world.probe_resolution = "128"
    # Kyungmin: previews stay light; the final EEVEE render happens on his desktop.
    # Keep every gym object, but drop shadows for speed.
    for light in bpy.data.lights:
        light.use_shadow = False
    shadow_lights = sum(obj.type == "LIGHT" and obj.data.use_shadow for obj in scene.objects)
    print(f"EP00 full set: {len(scene.objects)} objects, {shadow_lights} shadow-enabled lights", flush=True)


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


FINAL_SHADOW_LIGHTS = {
    "StripArea_Back",
    "StripArea_Front",
    "RecessedSpot.011",
    "RecessedSpot.024",
    "RecessedSpot",
    "Dgym_ceiling_LEDFrame0_0",
}


def prepare_final(scene):
    scene.render.engine = "BLENDER_EEVEE"
    scene.render.resolution_x = 1080
    scene.render.resolution_y = 1920
    scene.render.resolution_percentage = 100
    scene.render.use_motion_blur = False
    scene.render.use_persistent_data = True
    scene.render.use_simplify = True
    scene.render.simplify_subdivision_render = 0
    scene.eevee.use_raytracing = False
    scene.eevee.taa_render_samples = 8
    scene.eevee.shadow_resolution_scale = 0.5
    scene.eevee.shadow_pool_size = "512"
    # Keep all 193 lights shining, but only rasterize shadows for the 6 key lights
    # covering the squat rack and info desk (avoids 104 shadow maps per frame).
    for obj in scene.objects:
        if obj.type == "LIGHT":
            obj.data.use_shadow = obj.name in FINAL_SHADOW_LIGHTS
    shadow_lights = sum(obj.type == "LIGHT" and obj.data.use_shadow for obj in scene.objects)
    print(f"EP00 final 1080p: {len(scene.objects)} objects, {shadow_lights} shadow-enabled lights, TAA={scene.eevee.taa_render_samples}", flush=True)


def render_v4(spot=False, batch=None, assemble=False, final=False):
    scene = bpy.context.scene
    assert scene.frame_start == 1 and scene.frame_end == 555
    scratch = (HERE.parents[2] / "work/ep00_frames_final_1080p") if final else V1_CACHE.with_name("ep00_frames_v4")
    scratch.mkdir(parents=True, exist_ok=True)
    images, samples = [], set()
    for name, first, last, stride in CUTS:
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
    assert len(images) == 555
    if batch:
        scene.frame_start, scene.frame_end = batch
        samples = {p for p in samples if batch[0] <= int(p.stem[-4:]) <= batch[1]}
    if not assemble:
        if final:
            prepare_final(scene)
            scene.render.image_settings.file_format = "JPEG"
            scene.render.image_settings.quality = 98
        else:
            prepare_preview(scene)
            scene.render.image_settings.file_format = "JPEG"
            scene.render.image_settings.quality = 93
        render_missing(scene, scratch, samples)
    if not spot and not batch:
        changed = Path(bpy.data.filepath).stat().st_mtime
        for path in samples:
            if not path.is_file() or not path.stat().st_size or path.stat().st_mtime < changed:
                raise FileNotFoundError(f"Missing current render: {path}")
        encode(images, "final_1080p" if final else 5, final=final)


def encode(images, version, final=False):
    images = list(images)
    ffmpeg = shutil.which("ffmpeg") or str(Path.home() / ".hermes/node/bin/ffmpeg")
    if not Path(ffmpeg).is_file():
        raise RuntimeError("ffmpeg is needed to assemble the animatic")
    output = HERE / (f"render/ep00_{version}.mp4" if final else f"render/ep00_animatic_v{version}.mp4")
    output.parent.mkdir(exist_ok=True)
    temporary = output.with_suffix(".tmp.mp4")
    encode_args = (["-crf", "16", "-preset", "medium"] if final else ["-preset", "fast"])
    process = subprocess.Popen([ffmpeg, "-hide_banner", "-loglevel", "error", "-y",
                                "-f", "image2pipe", "-framerate", "24", "-c:v", "mjpeg", "-i", "pipe:0",
                                "-frames:v", str(len(images)), "-an", "-c:v", "libx264", *encode_args,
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
    parser = argparse.ArgumentParser(description=__doc__)
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--spot", action="store_true")
    mode.add_argument("--batch", nargs=2, type=int, metavar=("START", "END"))
    mode.add_argument("--assemble", action="store_true")
    mode.add_argument("--v2", action="store_true")
    parser.add_argument("--final", action="store_true", help="Render 1080x1920 100% high-res EEVEE (desktop GPU)")
    argv = sys.argv[sys.argv.index("--") + 1:] if "--" in sys.argv else []
    args = parser.parse_args(argv)
    if args.batch and not (1 <= args.batch[0] <= args.batch[1] <= 555):
        parser.error("--batch must be within F001–F555")
    if args.v2:
        render_v2()
    elif bpy.context.scene.frame_end == 555:
        render_v4(spot=args.spot, batch=args.batch, assemble=args.assemble, final=args.final)
    elif not (args.batch or args.assemble):
        assert bpy.context.scene.frame_end == 531
        main(spot=args.spot)
    else:
        parser.error("--batch and --assemble require the current EP00 scene")
