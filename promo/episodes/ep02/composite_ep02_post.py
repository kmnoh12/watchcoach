"""Standalone 1080x1920 post-edit compositor for EP02 (separate layer from Blender render).
- Supports +0.3s (+9 frames) hold on both watch close-ups (02:30 and -12:30) -> 781 frames (26.03s).
- Renders 3-tier Reels typography:
  1. Top title at Y=18% (1 line, large bold yellow #FFE135 + crisp black outline)
  2. Upper-center context/machine label at Y=33% (parenthesized white + thin black outline)
  3. Lower-center dialogue at Y=64% (white + thin black outline, no box; includes final '(미친놈인가??)')
- Automatically uses full 30fps raw PNGs when available, or falls back to nearest prior raw PNG.
"""
import argparse
import json
import shutil
import subprocess
import sys
from pathlib import Path
from PIL import Image, ImageDraw, ImageFont

HERE = Path(__file__).resolve().parent
REPO = HERE.parents[2]
sys.path.insert(0, str(HERE))
import render_ep02 as r

FPS = 30
WATCH1_HOLD = 9   # +0.30s on 02:30 watch close-up (after raw frame 53)
WATCH2_HOLD = 9   # +0.30s on -12:30 red watch close-up (after raw frame 263)

TITLE_TEXT = "헬스장 3인팟 특"

# Upper-center (Y=33%) context / machine captions on final 781-frame timeline
UPPER_CAPS = [
    (1,   79,  "(기구 자리 기다리는 중)"),
    (80,  124, "(체스트 프레스)"),
    (125, 169, "(펙덱 플라이)"),
    (170, 214, "(사레레 머신)"),
    (335, 388, "(15분째 토크중인 3인팟)"),
]

BRIGHT_AQUA = (92, 238, 255, 255)  # #5CEEFF (protagonist Aqua dialogue - bright, high contrast)
WHITE = (255, 255, 255, 255)

# Lower-center (Y=64%) dialogue captions on final 781-frame timeline (no box; Aqua=Bright Aqua, Trio=White)
LOWER_DIALOGUE = [
    (391, 461, "여기요… 여기 기구 언제까지 쓰세요?", BRIGHT_AQUA),
    (465, 546, "예에? 저희 기구 3개 슈퍼세트 하는 중인데요?", WHITE),
    (551, 623, "아니, 누가 슈퍼세트를 3개씩 해요?", BRIGHT_AQUA),
    (627, 715, "워치코치에선 슈퍼세트 몇 개든 지원한다고요!", WHITE),
    (736, 779, "(미친놈인가??)", BRIGHT_AQUA),
]


def load_font(size):
    for p, idx in (
        ("C:/Windows/Fonts/malgunbd.ttf", 0),
        ("/System/Library/Fonts/AppleSDGothicNeo.ttc", 7),
        ("C:/Windows/Fonts/malgun.ttf", 0),
    ):
        if Path(p).exists():
            return ImageFont.truetype(p, size, index=idx)
    return ImageFont.load_default()


def fit_single_line_font(draw, text, max_width, start_size, stroke_w):
    size = start_size
    while size > 28:
        font = load_font(size)
        box = draw.textbbox((0, 0), text, font=font, stroke_width=stroke_w)
        if (box[2] - box[0]) <= max_width:
            return font
        size -= 2
    return load_font(size)


def build_extended_timeline():
    """Expand base 763-frame timeline with +9 frames after raw 53 and +9 frames after raw 263 -> 781 frames."""
    base_tl, _ = r.build_frame_plan()
    ext = []
    out_f = 1
    for raw_f, src in base_tl:
        ext.append((out_f, raw_f, src))
        out_f += 1
        if raw_f == 53:
            for _ in range(WATCH1_HOLD):
                ext.append((out_f, raw_f, src))
                out_f += 1
        elif raw_f == 263:
            for _ in range(WATCH2_HOLD):
                ext.append((out_f, raw_f, src))
                out_f += 1
    return ext  # len == 781


def build_extended_sfx(path, total_frames):
    sfx_dir = REPO / "promo/sfx"
    ffmpeg = shutil.which("ffmpeg") or str(Path.home() / ".hermes/node/bin/ffmpeg")
    total_sec = total_frames / FPS

    # Shifted by WATCH1_HOLD (+9) for snaps & watch tick, and WATCH1_HOLD + WATCH2_HOLD (+18) for app pop!
    events = [
        (sfx_dir / "whoosh_03.mp3", r.SNAP_STARTS[0] + WATCH1_HOLD, 0.58, 1.08, 0.85),
        (sfx_dir / "whoosh_03.mp3", r.SNAP_STARTS[1] + WATCH1_HOLD, 0.58, 1.08, 0.85),
        (sfx_dir / "whoosh_03.mp3", r.SNAP_STARTS[2] + WATCH1_HOLD, 0.58, 1.08, 0.85),
        (sfx_dir / "timer_tick_single_03.mp3", r.revised_frame(207) + WATCH1_HOLD, 0.05, 0.80, 2.20),
        (sfx_dir / "notification_03.mp3", r.revised_frame(r.APP_REVEAL) + WATCH1_HOLD + WATCH2_HOLD, 0.00, 0.38, 0.90),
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


def draw_outlined_centered(draw, x, y, text, font, fill, stroke_w):
    draw.text((x, y), text, font=font, fill=fill, anchor="mm",
              stroke_width=stroke_w, stroke_fill=(0, 0, 0, 255))


def main():
    p = argparse.ArgumentParser()
    p.add_argument("--out", default=str(HERE / "render/ep02_eevee_1080p_subbed.mp4"))
    p.add_argument("--no-text", action="store_true")
    p.add_argument("--bgm", default=None, help="Optional BGM audio file to process through gym-speaker filter")
    p.add_argument("--bgm-start", type=float, default=0.0, help="Start offset (seconds) inside BGM file")
    p.add_argument("--bgm-vol", type=float, default=0.22, help="Gym-speaker BGM volume")
    p.add_argument("--remux-audio", action="store_true", help="Keep existing video stream (-c:v copy) and only rebuild audio")
    args = p.parse_args()

    scratch = REPO / "work/ep02_eevee_v8"
    raw_dir = scratch / "raw"
    post_dir = scratch / ("post_clean" if args.no_text else "post_subbed")
    post_dir.mkdir(parents=True, exist_ok=True)

    # Index available raw PNGs so partial 30fps runs fall back smoothly to nearest prior rendered frame
    avail = sorted(int(fp.stem.split("_")[1]) for fp in raw_dir.glob("raw_*.png"))
    assert avail, "No raw PNGs found!"
    avail_set = set(avail)

    def resolve_raw(src):
        if src in avail_set:
            return src
        prior = [f for f in avail if f <= src]
        return prior[-1] if prior else avail[0]

    coords_path = scratch / "anger_coords.json"
    if not coords_path.exists():
        coords_path = REPO / "work/ep02_wb_v7/anger_coords.json"
    coords = json.loads(coords_path.read_text()) if coords_path.exists() else {}

    def resolve_anger(src):
        if str(src) in coords:
            return coords[str(src)]
        keys = [int(k) for k in coords if abs(int(k) - src) <= 4]
        if keys:
            best = min(keys, key=lambda k: abs(k - src))
            return coords[str(best)]
        return None

    ext_tl = build_extended_timeline()

    if not args.remux_audio:
        card_1080 = Image.open(HERE / "screens/time_jump.png").convert("RGB").resize((1080, 1920), Image.Resampling.LANCZOS)
        # Pre-fit fonts once for 1080x1920
        dummy = ImageDraw.Draw(Image.new("RGBA", (1080, 1920)))
        title_font = fit_single_line_font(dummy, TITLE_TEXT, max_width=980, start_size=80, stroke_w=5)
        upper_font = load_font(58)
        lower_font = load_font(52)

        for out_f, raw_f, src in ext_tl:
            out_jpg = post_dir / f"frame_{out_f:04d}.jpg"
            is_title_card = (r.TITLE_START <= raw_f <= r.TITLE_END)
            if is_title_card:
                im = card_1080.convert("RGBA")
            else:
                use_src = resolve_raw(src)
                im = Image.open(raw_dir / f"raw_{use_src:04d}.png").convert("RGBA")

            width, height = im.size
            layer = Image.new("RGBA", im.size, (0, 0, 0, 0))
            draw = ImageDraw.Draw(layer)

            if not is_title_card:
                if any(first + 6 <= raw_f <= first + 14 for first in r.SNAP_STARTS):
                    r.draw_speedlines(draw, width, height, raw_f)
                anger_xy = resolve_anger(src)
                if anger_xy is not None:
                    r.draw_anger_mark(layer, (width * anger_xy[0], height * anger_xy[1]), raw_f)

            if not args.no_text:
                # 1. Top 1-line yellow title at Y=18% ONLY before the "15분 후" title card (hidden from 15분 후 onward)
                if raw_f < r.TITLE_START:
                    draw_outlined_centered(draw, width // 2, int(height * 0.18), TITLE_TEXT,
                                           title_font, (255, 225, 53, 255), stroke_w=5)
                # 2. Upper-center context/machine caption at Y=33%
                for a, b, txt in UPPER_CAPS:
                    if a <= out_f <= b:
                        draw_outlined_centered(draw, width // 2, int(height * 0.33), txt,
                                               upper_font, (255, 255, 255, 255), stroke_w=3)
                        break
                # 3. Lower-center dialogue at Y=64% (Aqua=Bright Aqua, Trio=White + thin black outline, no box)
                for a, b, txt, col in LOWER_DIALOGUE:
                    if a <= out_f <= b:
                        fnt = fit_single_line_font(draw, txt, max_width=980, start_size=52, stroke_w=4)
                        draw_outlined_centered(draw, width // 2, int(height * 0.64), txt,
                                               fnt, col, stroke_w=4)
                        break

            im.alpha_composite(layer)
            im.convert("RGB").save(out_jpg, quality=94)

    sfx_path = scratch / "sfx_v8_ext.wav"
    build_extended_sfx(sfx_path, len(ext_tl))

    ffmpeg = shutil.which("ffmpeg")
    output = Path(args.out)
    output.parent.mkdir(parents=True, exist_ok=True)
    delay = (r.DIALOGUE_SHIFT + 3 * r.MACHINE_EXTRA - r.WALK_TRIM + r.TRIO_INTRO_EXTRA + WATCH1_HOLD + WATCH2_HOLD) * 24000 // FPS
    crazy_delay = (r.revised_frame(661) + WATCH1_HOLD + WATCH2_HOLD - 1) * 24000 // FPS

    total_sec = len(ext_tl) / FPS
    inputs = (
        ["-i", str(output)] if args.remux_audio
        else ["-framerate", str(FPS), "-i", str(post_dir / "frame_%04d.jpg")]
    )
    inputs += ["-i", str(HERE / "tts/ep02_master_v2.wav"), "-i", str(sfx_path), "-i", str(HERE / "tts/05_aqua_crazy.wav")]
    if args.bgm:
        card_out = [o for o, rf, _ in ext_tl if r.TITLE_START <= rf <= r.TITLE_END]
        card_start_s = (card_out[0] - 1) / FPS   # 7.133s
        card_end_s = card_out[-1] / FPS          # 8.133s
        card_end_ms = round(card_end_s * 1000)
        post_bgm_start = args.bgm_start + card_start_s + 15.0  # skip +15s ahead in the song after "15분 후..."
        post_dur = max(0.5, total_sec - card_end_s)
        gym_fx = "aresample=24000,pan=mono|c0=0.5*c0+0.5*c1,highpass=f=220,lowpass=f=3800,equalizer=f=1500:t=q:w=1.2:g=3,aecho=0.8:0.75:35|75:0.35|0.22"
        inputs += [
            "-ss", f"{args.bgm_start:.3f}", "-t", f"{card_start_s:.3f}", "-i", str(args.bgm),
            "-ss", f"{post_bgm_start:.3f}", "-t", f"{post_dur:.3f}", "-i", str(args.bgm),
        ]
        mix = (
            f"[1:a]adelay={delay}S:all=1,volume=0.90[dialogue];"
            f"[3:a]aresample=24000,aformat=channel_layouts=mono,adelay={crazy_delay}S:all=1,volume=0.95[crazy];"
            f"[4:a]{gym_fx},afade=t=in:st=0:d=0.35,afade=t=out:st={max(0.1, card_start_s-0.08):.3f}:d=0.08,"
            f"volume={args.bgm_vol:.3f}[bgm_pre];"
            f"[5:a]{gym_fx},afade=t=in:st=0:d=0.08,afade=t=out:st={max(0.1, post_dur-0.8):.3f}:d=0.8,"
            f"adelay={card_end_ms}|{card_end_ms},"
            f"volume='{args.bgm_vol:.3f}*if(between(t,12.8,24.2),0.55,1.0)':eval=frame[bgm_post];"
            f"[dialogue][2:a][crazy][bgm_pre][bgm_post]amix=inputs=5:normalize=0[audio]"
        )
    else:
        mix = (
            f"[1:a]adelay={delay}S:all=1,volume=0.90[dialogue];"
            f"[3:a]aresample=24000,aformat=channel_layouts=mono,adelay={crazy_delay}S:all=1,volume=0.95[crazy];"
            f"[dialogue][2:a][crazy]amix=inputs=3:normalize=0[audio]"
        )

    tmp_out = output.with_suffix(".tmp.mp4") if args.remux_audio else output
    vcodec = ["-c:v", "copy"] if args.remux_audio else ["-frames:v", str(len(ext_tl)), "-c:v", "libx264", "-preset", "fast", "-crf", "18", "-pix_fmt", "yuv420p"]
    subprocess.run([
        ffmpeg, "-hide_banner", "-loglevel", "error", "-y",
        *inputs,
        "-filter_complex", mix, "-map", "0:v", "-map", "[audio]",
        *vcodec, "-c:a", "aac", "-ar", "48000", "-ac", "2", "-b:a", "192k",
        "-shortest", "-movflags", "+faststart", str(tmp_out),
    ], check=True)
    if args.remux_audio:
        shutil.move(str(tmp_out), str(output))
    print(f"POST_COMPOSITE_OK: {output} frames={len(ext_tl)} avail_raw={len(avail)} size={output.stat().st_size}")


if __name__ == "__main__":
    main()
