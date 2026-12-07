"""EP02 Workbench preview from the saved Blender scene and its 2D overlays."""
import json
import math
import random
import shutil
import subprocess
import sys
import wave
from array import array
from pathlib import Path

HERE = Path(__file__).resolve().parent
REPO = HERE.parents[2]
F_KO = "/System/Library/Fonts/AppleSDGothicNeo.ttc"
F_KO_WIN = "C:/Windows/Fonts/malgunbd.ttf"
FPS = 30
DIALOGUE_SHIFT = 61
WALK_TRIM = 12
MACHINE_EXTRA = 11
MACHINE_WIDE_EXTRA = 5
TRIO_INTRO_EXTRA = 36  # v7: extend spot_the_trio from 0.6s (18f) to 1.8s (54f)

# Ranges include both endpoints. Motion is sampled before post-processing.
BASE_CUTS = [
    ("lift_wrist", 1, 25, 30),
    ("rest_watch", 26, 53, 30),
    ("look_at_machines", 54, 70, 12),
    ("bottle_wide", 71, 81, 0),
    ("bottle_snap", 82, 89, 30),
    ("bottle_hold", 90, 104, 0),
    ("phone_wide", 105, 115, 0),
    ("phone_snap", 116, 123, 30),
    ("phone_hold", 124, 138, 0),
    ("headset_wide", 139, 149, 0),
    ("headset_snap", 150, 157, 30),
    ("headset_hold", 158, 172, 0),
    ("15_minutes_later", 173, 202, 0),
    ("overdue_watch", 203, 230, 30),
    ("lower_and_walk", 231, 295, 30),
    ("spot_the_trio", 296, 313, 12),
    ("aqua_asks", 314, 388, 12),
    ("trio_replies", 389, 473, 12),
    ("aqua_reacts", 474, 550, 12),
    ("show_phone", 551, 578, 30),
    ("hold_phone", 579, 628, 12),
    ("show_app", 629, 658, 12),
    ("aqua_crazy", 659, 706, 12),
]
SUBS = [
    (255, 325, "여기요… 여기 기구 언제까지 쓰세요?", (255, 255, 255)),
    (329, 410, "예에? 저희 기구 3개 슈퍼세트 하는 중인데요?", (255, 232, 120)),
    (415, 487, "아니, 누가 슈퍼세트를 3개씩 해요?", (255, 255, 255)),
    (491, 579, "워치코치에선 슈퍼세트 몇 개든 지원한다고요!", (99, 214, 222)),
    (600, 643, "미친 놈인가…", (255, 255, 255)),
]
APP_REVEAL = 629


def revised_frame(frame):
    added = sum(MACHINE_EXTRA for following_cut in (105, 139, 173) if frame >= following_cut)
    trio_added = TRIO_INTRO_EXTRA if frame >= 314 else 0
    return frame + added - (WALK_TRIM if frame >= 296 else 0) + trio_added


CUTS = []
for name, first, last, rate in BASE_CUTS:
    new_first, new_last = revised_frame(first), revised_frame(last)
    if 71 <= first < 173:
        if name.endswith("_wide"):
            new_last += MACHINE_WIDE_EXTRA
        elif name.endswith("_snap"):
            new_first += MACHINE_WIDE_EXTRA
            new_last += MACHINE_WIDE_EXTRA
        else:
            new_first += MACHINE_WIDE_EXTRA
            new_last += MACHINE_EXTRA
    if name == "lower_and_walk":
        new_last -= WALK_TRIM
    if name == "spot_the_trio":
        new_last += TRIO_INTRO_EXTRA
    CUTS.append((name, new_first, new_last, rate))

TITLE_START, TITLE_END = revised_frame(173), revised_frame(202)
FAST_MARK_START = revised_frame(231)
SNAP_STARTS = [first for name, first, _, _ in CUTS if name.endswith("_snap")]


def build_frame_plan():
    timeline = []
    unique = []
    for name, first, last, rate in CUTS:
        frames = [first] if rate == 0 else [
            first + (index * FPS + rate - 1) // rate
            for index in range(((last - first) * rate) // FPS + 1)
        ]
        if name == "15_minutes_later":
            frames = [0]
        else:
            unique.extend(frames)
        current = iter(frames[1:])
        following = next(current, last + 1)
        source = frames[0]
        for frame in range(first, last + 1):
            if frame == following:
                source = following
                following = next(current, last + 1)
            timeline.append((frame, source))
    return timeline, unique


def draw_anger_mark(layer, xy, frame):
    from PIL import ImageDraw

    x, y = xy
    age = frame - FAST_MARK_START
    grow = min(1.0, (age + 1) / 4)
    overshoot = 1 + 0.22 * math.exp(-((age - 5) / 3) ** 2)
    size = layer.width * 0.041 * grow * overshoot
    draw = ImageDraw.Draw(layer)
    for sx, sy in ((1, 1), (-1, 1), (-1, -1), (1, -1)):
        points = [(x + sx * size * a, y + sy * size * b)
                  for a, b in ((0.18, 1.0), (0.25, 0.25), (1.0, 0.18))]
        draw.line(points, fill=(35, 14, 17, 255), width=max(2, round(size * 0.29)), joint="curve")
        draw.line(points, fill=(255, 74, 72, 255), width=max(1, round(size * 0.17)), joint="curve")


def draw_speedlines(draw, width, height, frame):
    cx, cy = width / 2, height * 0.53
    for i in range(28):
        angle = 2 * math.pi * (i + 0.15) / 28
        inside = 0.46 + ((i * 37 + frame * 13) % 15) / 100
        x, y = math.cos(angle) * width, math.sin(angle) * height
        draw.line([(cx + x * inside, cy + y * inside), (cx + x, cy + y)],
                  fill=(255, 255, 255, 205), width=2 if i % 3 else 3)


def load_ko_font(size):
    from PIL import ImageFont

    if Path(F_KO).exists():
        return ImageFont.truetype(F_KO, size, index=7)
    if Path(F_KO_WIN).exists():
        return ImageFont.truetype(F_KO_WIN, size)
    return ImageFont.load_default()


def apply_overlays(src_path, out_path, frame, anger_xy):
    from PIL import Image, ImageDraw

    if TITLE_START <= frame <= TITLE_END:
        with Image.open(HERE / "screens/time_jump.png") as card:
            card.save(out_path, quality=92)
        return

    im = Image.open(src_path).convert("RGBA")
    width, height = im.size
    layer = Image.new("RGBA", im.size, (0, 0, 0, 0))
    draw = ImageDraw.Draw(layer)
    if any(first + 6 <= frame <= first + 14 for first in SNAP_STARTS):
        draw_speedlines(draw, width, height, frame)
    if anger_xy is not None:
        draw_anger_mark(layer, (width * anger_xy[0], height * anger_xy[1]), frame)

    for first, last, caption, color in SUBS:
        if revised_frame(first + DIALOGUE_SHIFT) <= frame <= revised_frame(last + DIALOGUE_SHIFT):
            font = load_ko_font(25)
            y = height - 145
            draw.rounded_rectangle([20, y - 32, width - 20, y + 32], radius=14, fill=(10, 12, 16, 205))
            draw.text((width // 2, y), caption, fill=(*color, 255), font=font, anchor="mm")
            break
    im.alpha_composite(layer)
    im.convert("RGB").save(out_path, quality=90)


def write_fx_track(path):
    """Build SFX mix from real Mixkit MP3s in promo/sfx (no synthetic Python beeps)."""
    sfx_dir = REPO / "promo/sfx"
    ffmpeg = shutil.which("ffmpeg") or str(Path.home() / ".hermes/node/bin/ffmpeg")
    total_sec = CUTS[-1][2] / FPS

    # (file, frame, start_sec, end_sec, volume) — trimmed around each clip's actual audio peak
    events = [
        (sfx_dir / "whoosh_03.mp3", SNAP_STARTS[0], 0.58, 1.08, 0.85),
        (sfx_dir / "whoosh_03.mp3", SNAP_STARTS[1], 0.58, 1.08, 0.85),
        (sfx_dir / "whoosh_03.mp3", SNAP_STARTS[2], 0.58, 1.08, 0.85),
        (sfx_dir / "timer_tick_single_03.mp3", revised_frame(207), 0.05, 0.80, 2.20),
        (sfx_dir / "notification_03.mp3", revised_frame(APP_REVEAL), 0.00, 0.38, 0.90),
    ]
    cmd = [ffmpeg, "-hide_banner", "-loglevel", "error", "-y",
           "-f", "lavfi", "-t", f"{total_sec:.3f}", "-i", "anullsrc=r=24000:cl=mono"]
    filters = []
    mix_inputs = ["[0:a]"]
    for idx, (clip, frame, start_s, end_s, vol) in enumerate(events, start=1):
        cmd.extend(["-i", str(clip)])
        delay_ms = max(0, round((frame - 1) * 1000 / FPS))
        dur = max(0.10, end_s - start_s)
        fade_start = max(0.04, dur - 0.06)
        filters.append(
            f"[{idx}:a]aformat=sample_rates=24000:channel_layouts=mono,"
            f"atrim=start={start_s:.2f}:end={end_s:.2f},asetpts=PTS-STARTPTS,"
            f"afade=t=out:st={fade_start:.2f}:d=0.06,"
            f"volume={vol:.2f},adelay={delay_ms}|{delay_ms}[s{idx}]"
        )
        mix_inputs.append(f"[s{idx}]")
    filters.append(f"{''.join(mix_inputs)}amix=inputs={len(mix_inputs)}:normalize=0[out]")
    cmd.extend(["-filter_complex", ";".join(filters), "-map", "[out]",
                "-t", f"{total_sec:.3f}", "-ar", "24000", "-ac", "1", str(path)])
    subprocess.run(cmd, check=True)


def main():
    import bpy
    from bpy_extras.object_utils import world_to_camera_view

    scene = bpy.context.scene
    timeline, unique = build_frame_plan()
    if scene.frame_end != timeline[-1][0] or scene.get("ep02_revision") != 8:
        raise RuntimeError("Open the revised EP02 v8 scene before running this preview")
    scene.render.engine = "BLENDER_WORKBENCH"
    scene.render.resolution_x = 540
    scene.render.resolution_y = 960
    scene.render.resolution_percentage = 100
    scene.render.use_motion_blur = False
    scene.render.use_persistent_data = True
    scene.display.shading.light = "STUDIO"
    scene.display.shading.color_type = "TEXTURE"
    scene.display.shading.show_shadows = False
    scene.display.shading.show_cavity = True
    scene.display.render_aa = "FXAA"
    scene.render.image_settings.file_format = "JPEG"
    scene.render.image_settings.quality = 90

    scratch = REPO / "work/ep02_wb_v7"
    fx_dir = scratch / "fx"
    fx_dir.mkdir(parents=True, exist_ok=True)
    anchor = bpy.data.objects["EP02_ForeheadTrack"]
    coords = {}
    print(f"EP02 v7: {len(unique)} renders, {len(timeline)} output frames", flush=True)
    for frame in unique:
        scene.frame_set(frame)
        if FAST_MARK_START <= frame <= revised_frame(388) or revised_frame(474) <= frame <= revised_frame(550):
            p = world_to_camera_view(scene, scene.camera, anchor.matrix_world.translation)
            if p.z > 0 and 0.03 < p.x < 0.97 and 0.07 < p.y < 0.94:
                coords[frame] = [p.x, 1 - p.y]
        scene.render.filepath = str(scratch / f"raw_{frame:04d}.jpg")
        bpy.ops.render.render(write_still=True)

    helper = f"""
import json, sys
from pathlib import Path
sys.path.insert(0, {str(HERE)!r})
from render_ep02 import apply_overlays, write_fx_track
scratch = Path({str(scratch)!r})
coords = json.loads({json.dumps(coords)!r})
for f, src in json.loads({json.dumps(timeline)!r}):
    apply_overlays(scratch / f'raw_{{src:04d}}.jpg' if src else None,
                   scratch / 'fx' / f'frame_{{f:04d}}.jpg', f, coords.get(str(src)))
write_fx_track(scratch / 'sfx.wav')
"""
    mac_py = Path.home() / ".venvs/pdf/bin/python"
    if mac_py.exists():
        cmd = [str(mac_py), "-I", "-c", helper]
    else:
        py_exe = shutil.which("python") or shutil.which("python3") or sys.executable
        cmd = [py_exe, "-c", helper]
    subprocess.run(cmd, check=True)

    ffmpeg = shutil.which("ffmpeg") or str(Path.home() / ".hermes/node/bin/ffmpeg")
    output = HERE / "render/ep02_workbench_v8.mp4"
    output.parent.mkdir(parents=True, exist_ok=True)
    delay = (DIALOGUE_SHIFT + 3 * MACHINE_EXTRA - WALK_TRIM + TRIO_INTRO_EXTRA) * 24000 // FPS
    crazy_delay = (revised_frame(661) - 1) * 24000 // FPS
    mix = (
        f"[1:a]adelay={delay}S:all=1,volume=0.90[dialogue];"
        f"[3:a]aresample=24000,aformat=channel_layouts=mono,adelay={crazy_delay}S:all=1,volume=0.95[crazy];"
        f"[dialogue][2:a][crazy]amix=inputs=3:normalize=0[audio]"
    )
    subprocess.run([
        ffmpeg, "-hide_banner", "-loglevel", "error", "-y",
        "-framerate", str(FPS), "-i", str(fx_dir / "frame_%04d.jpg"),
        "-i", str(HERE / "tts/ep02_master_v2.wav"), "-i", str(scratch / "sfx.wav"),
        "-i", str(HERE / "tts/05_aqua_crazy.wav"),
        "-filter_complex", mix, "-map", "0:v", "-map", "[audio]",
        "-frames:v", str(len(timeline)), "-c:v", "libx264", "-preset", "fast",
        "-crf", "20", "-pix_fmt", "yuv420p", "-c:a", "aac", "-b:a", "128k",
        "-shortest", "-movflags", "+faststart", str(output),
    ], check=True)
    print(f"ENCODED_V8_OK: {output}", flush=True)


if __name__ == "__main__":
    main()
