"""1080x1920 EEVEE production renderer for EP02 v8 (optimized shadows, per-cut mirror, resumable)."""
import argparse
import json
import shutil
import subprocess
import sys
import time
from pathlib import Path
import bpy
from bpy_extras.object_utils import world_to_camera_view
from mathutils import Vector

HERE = Path(__file__).resolve().parent
REPO = HERE.parents[2]
sys.path.insert(0, str(HERE))
import render_ep02 as r

# Cuts where the gym mirror wall (y=4.95) is visible in frame
MIRROR_FRAMES = set(range(1, 71)) | set(range(264, 317)) | set(range(531, 608)) | set(range(716, 764))
BOTTLE_FRAMES = set(range(71, 116))  # bottle_wide, bottle_snap, bottle_hold


def set_hierarchy_hidden(root, hidden):
    root.hide_render = hidden
    for c in root.children_recursive:
        if c.name == "HeroS25_S25U_Display_Screen.002":
            c.hide_render = True
        else:
            c.hide_render = hidden


def optimize_scene_for_ep02(scene):
    # 1. Cull deep off-screen rooms (y < -9.5 preserves the restroom doorway behind Red!)
    culled = 0
    for o in bpy.data.objects:
        if o.type in ("CAMERA", "ARMATURE"):
            continue
        if o.name.startswith(("EP02_", "Aqua_", "Extra_", "HeroS25_", "SeatPhone_", "MirrorProbe")):
            continue
        loc = o.matrix_world.translation
        if loc.y < -9.5 or loc.x < -7.5:
            o.hide_render = True
            culled += 1

    # 2. Hide lights in sealed off-screen rooms (prevents light bleed through walls!)
    #    Keep shadows ON for the 4 primary high-energy gym lights (StripArea_*, Window daylight)
    #    plus the 4 nearest ceiling lights — NEVER turn off shadows on 1250W+ area lights!
    focus_pts = [Vector((6.9, 1.5, 2.8)), Vector((5.0, -5.0, 2.8))]
    main_lights = []
    always_shadow_names = {"StripArea_Back", "StripArea_Front", "StripArea_Locker", "Window daylight"}
    for l in bpy.data.objects:
        if l.type != "LIGHT":
            continue
        loc = l.matrix_world.translation
        if loc.y < -7.0 or loc.x < -6.5:
            l.hide_render = True
            l.data.use_shadow = False
        else:
            l.hide_render = False
            dist = min((loc - p).length for p in focus_pts)
            main_lights.append((dist, l))
    main_lights.sort(key=lambda x: x[0])
    shadow_on = {id(l) for _, l in main_lights if l.name in always_shadow_names}
    for _, l in main_lights:
        if len(shadow_on) >= 8:
            break
        shadow_on.add(id(l))
    for _, l in main_lights:
        if id(l) in shadow_on:
            l.data.use_shadow = True
        else:
            # Reduce energy on shadowless secondary fill lights so they don't wash out characters
            if l.data.use_shadow:
                l.data.energy *= 0.45
            l.data.use_shadow = False

    # Balanced AgX exposure so bright characters, white walls, and silver AirPods Max never blow out
    scene.view_settings.exposure = -0.45

    # 3. Disable all 22 off-screen light probes; keep ONLY MirrorProbe (toggled per batch!)
    for o in bpy.data.objects:
        if o.type == "LIGHT_PROBE":
            o.hide_render = (o.name != "MirrorProbe")

    # 4. EEVEE 1080x1920 optimized settings
    scene.render.engine = "BLENDER_EEVEE"
    scene.render.resolution_x = 1080
    scene.render.resolution_y = 1920
    scene.render.resolution_percentage = 100
    scene.render.use_motion_blur = False
    scene.render.use_persistent_data = True
    scene.render.use_simplify = True
    scene.eevee.taa_render_samples = 16
    if hasattr(scene.eevee, "shadow_resolution_scale"):
        scene.eevee.shadow_resolution_scale = 0.5
    if hasattr(scene.eevee, "shadow_pool_size"):
        scene.eevee.shadow_pool_size = "512"
    scene.render.image_settings.file_format = "PNG"
    scene.render.image_settings.compression = 15
    print(f"EEVEE_OPT: culled={culled}, main_lights={len(main_lights)}, shadow_lights=8, samples=16", flush=True)


def set_mirror_mode(scene, use_mirror):
    probe = bpy.data.objects.get("MirrorProbe")
    if probe:
        probe.hide_render = not use_mirror
    if hasattr(scene.eevee, "use_raytracing"):
        scene.eevee.use_raytracing = use_mirror


def parse_args():
    argv = sys.argv[sys.argv.index("--") + 1:] if "--" in sys.argv else []
    p = argparse.ArgumentParser()
    p.add_argument("--skip-bottle", action="store_true")
    p.add_argument("--only-bottle", action="store_true")
    p.add_argument("--shard", default=None, help="e.g. 0/3, 1/3, 2/3")
    p.add_argument("--encode", action="store_true")
    return p.parse_args(argv)


def main():
    args = parse_args()
    scene = bpy.context.scene
    timeline, unique = r.build_frame_plan()
    if scene.frame_end != timeline[-1][0] or scene.get("ep02_revision") != 8:
        raise RuntimeError(f"Expected EP02 v8 (frame_end={timeline[-1][0]}), got rev={scene.get('ep02_revision')} end={scene.frame_end}")

    optimize_scene_for_ep02(scene)

    scratch = REPO / "work/ep02_eevee_v8"
    raw_dir = scratch / "raw"
    fx_dir = scratch / "fx"
    raw_dir.mkdir(parents=True, exist_ok=True)
    fx_dir.mkdir(parents=True, exist_ok=True)

    phone_root = bpy.data.objects["EP02_HeroS25Root"]
    anchor = bpy.data.objects["EP02_ForeheadTrack"]

    coords_path = scratch / "anger_coords.json"
    coords = json.loads(coords_path.read_text()) if coords_path.exists() else {}

    if args.only_bottle:
        todo = [f for f in unique if f in BOTTLE_FRAMES]
    elif args.skip_bottle:
        todo = [f for f in unique if f not in BOTTLE_FRAMES]
    else:
        todo = list(unique)

    # Group mirror-ON frames first, then mirror-OFF frames so shaders only compile ONCE per mode!
    mirror_batch = [f for f in todo if f in MIRROR_FRAMES and not (raw_dir / f"raw_{f:04d}.png").exists()]
    nomirror_batch = [f for f in todo if f not in MIRROR_FRAMES and not (raw_dir / f"raw_{f:04d}.png").exists()]
    if args.shard:
        idx, total = map(int, args.shard.split("/"))
        mirror_batch = [f for i, f in enumerate(mirror_batch) if i % total == idx]
        nomirror_batch = [f for i, f in enumerate(nomirror_batch) if i % total == idx]
    batches = [(True, mirror_batch), (False, nomirror_batch)]

    total_to_render = len(mirror_batch) + len(nomirror_batch)
    print(f"EEVEE_PLAN shard={args.shard}: to_render={total_to_render} (mirror={len(mirror_batch)}, nomirror={len(nomirror_batch)})", flush=True)

    done_count = 0
    t_start = time.perf_counter()
    for use_mirror, batch in batches:
        if not batch:
            continue
        set_mirror_mode(scene, use_mirror)
        print(f"--- BATCH mirror={use_mirror} ({len(batch)} frames) ---", flush=True)
        for f in batch:
            out_png = raw_dir / f"raw_{f:04d}.png"
            # Always record anger coords if needed
            scene.frame_set(f)
            if r.FAST_MARK_START <= f <= r.revised_frame(388) or r.revised_frame(474) <= f <= r.revised_frame(550):
                p = world_to_camera_view(scene, scene.camera, anchor.matrix_world.translation)
                if p.z > 0 and 0.03 < p.x < 0.97 and 0.07 < p.y < 0.94:
                    coords[str(f)] = [p.x, 1 - p.y]
            if out_png.exists():
                continue
            # Hide S25 Ultra phone outside frames 608..715 so it never floats during earlier cuts!
            set_hierarchy_hidden(phone_root, not (608 <= f <= 715))
            t0 = time.perf_counter()
            scene.render.filepath = str(out_png)
            bpy.ops.render.render(write_still=True)
            dt = time.perf_counter() - t0
            done_count += 1
            if done_count <= 5 or done_count % 20 == 0 or done_count == total_to_render:
                elapsed = time.perf_counter() - t_start
                print(f"EEVEE_PROG {done_count}/{total_to_render} f={f:04d} ({dt:.2f}s, elapsed={elapsed/60:.1f}m)", flush=True)

    coords_path.write_text(json.dumps(coords))
    print(f"EEVEE_RENDER_DONE rendered={done_count} elapsed={(time.perf_counter()-t_start)/60:.1f}m", flush=True)


if __name__ == "__main__":
    main()
