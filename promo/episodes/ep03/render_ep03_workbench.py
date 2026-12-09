"""Render WatchCoach EP03 full 30fps Workbench preview video in parallel (4 workers, no subtitles).

Usage:
  python promo/episodes/ep03/render_ep03_workbench.py --workers 4
  (automatically spawns 4 Blender processes for frame chunks and encodes MP4 via ffmpeg)
"""
import argparse
import os
import subprocess
import sys
from pathlib import Path

REPO = Path(__file__).resolve().parents[3]
SCENE_BLEND = REPO / "promo" / "scenes" / "reels" / "ep03_gym_hacks.blend"
FRAMES_DIR = REPO / "work" / "ep03_wb_frames"
OUT_MP4 = REPO / "work" / "ep03_workbench_preview.mp4"
BLENDER_EXE = Path(r"C:\Program Files\Blender Foundation\Blender 5.2\blender.exe")


def render_chunk_in_blender(f_start, f_end):
    import bpy

    bpy.ops.wm.open_mainfile(filepath=str(SCENE_BLEND))
    scene = bpy.context.scene

    for o in bpy.data.objects:
        if "Water_Fill_Cutter" in o.name:
            if o.animation_data and o.animation_data.action:
                act = o.animation_data.action
                if hasattr(act, "layers"):
                    for l in act.layers:
                        for st in l.strips:
                            for cb in st.channelbags:
                                for fc in list(cb.fcurves):
                                    if fc.data_path in ("hide_viewport", "hide_render"):
                                        cb.fcurves.remove(fc)
                elif hasattr(act, "fcurves"):
                    for fc in list(act.fcurves):
                        if fc.data_path in ("hide_viewport", "hide_render"):
                            act.fcurves.remove(fc)
            o.hide_viewport = True
            o.hide_render = True

    scene.render.engine = 'BLENDER_WORKBENCH'
    scene.display.shading.light = 'STUDIO'
    scene.display.shading.studio_light = 'studio.sl'
    scene.display.shading.color_type = 'MATERIAL'
    scene.display.shading.show_shadows = True
    scene.display.shading.shadow_intensity = 0.35
    scene.display.shading.show_cavity = True
    scene.display.shading.cavity_type = 'BOTH'
    scene.view_settings.view_transform = 'Standard'
    scene.view_settings.exposure = 0.0

    scene.render.resolution_x = 540
    scene.render.resolution_y = 960
    scene.render.resolution_percentage = 100
    scene.render.image_settings.file_format = 'PNG'
    scene.render.image_settings.color_mode = 'RGB'
    scene.render.image_settings.compression = 15

    scene.frame_start = f_start
    scene.frame_end = f_end
    FRAMES_DIR.mkdir(parents=True, exist_ok=True)
    scene.render.filepath = str(FRAMES_DIR / "f")
    scene.render.use_file_extension = True
    print(f"[EP03 WB Worker] Rendering F{f_start}..F{f_end} ...", flush=True)
    bpy.ops.render.render(animation=True)
    print(f"[EP03 WB Worker] Done F{f_start}..F{f_end}", flush=True)


def run_parallel_orchestrator(workers, total_frames):
    FRAMES_DIR.mkdir(parents=True, exist_ok=True)
    for old in FRAMES_DIR.glob("f*.png"):
        old.unlink()

    chunk = (total_frames + workers - 1) // workers
    procs = []
    for i in range(workers):
        s = i * chunk + 1
        e = min(total_frames, (i + 1) * chunk)
        if s > total_frames:
            break
        cmd = [
            str(BLENDER_EXE), "-b", "--factory-startup", "--python-exit-code", "1",
            "-P", str(Path(__file__).resolve()), "--",
            "--start", str(s), "--end", str(e),
        ]
        print(f"[EP03 WB] Spawning worker {i+1}/{workers}: F{s}..F{e}", flush=True)
        procs.append(subprocess.Popen(cmd))

    for idx, p in enumerate(procs):
        rc = p.wait()
        if rc != 0:
            raise RuntimeError(f"Workbench worker {idx+1} failed with code {rc}")

    print("[EP03 WB] All workers done! Encoding MP4 via ffmpeg ...", flush=True)
    cmd = [
        "ffmpeg", "-y",
        "-framerate", "30",
        "-i", str(FRAMES_DIR / "f%04d.png"),
        "-c:v", "libx264",
        "-pix_fmt", "yuv420p",
        "-crf", "20",
        "-movflags", "+faststart",
        str(OUT_MP4),
    ]
    subprocess.run(cmd, check=True)
    print(f"[EP03 WB] Done: {OUT_MP4}", flush=True)


def main():
    argv = sys.argv
    if "--" in argv:
        argv = argv[argv.index("--") + 1:]
    else:
        argv = argv[1:]
    ap = argparse.ArgumentParser()
    ap.add_argument("--workers", type=int, default=4)
    ap.add_argument("--total-frames", type=int, default=735)
    ap.add_argument("--start", type=int, default=None)
    ap.add_argument("--end", type=int, default=None)
    args = ap.parse_args(argv)

    try:
        import bpy  # noqa: F401
        in_blender = True
    except ImportError:
        in_blender = False

    if in_blender:
        render_chunk_in_blender(args.start or 1, args.end or args.total_frames)
    else:
        run_parallel_orchestrator(args.workers, args.total_frames)


if __name__ == "__main__":
    main()
