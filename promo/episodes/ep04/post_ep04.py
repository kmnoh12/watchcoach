"""Title card, gloom lines and dialogue audio over the Workbench frames.
python3 post_ep04.py <framesdir> <out.mp4>"""
import json
import subprocess
import sys
from pathlib import Path

from PIL import Image, ImageDraw, ImageFont

src, out = Path(sys.argv[1]), Path(sys.argv[2])
tts = Path(__file__).resolve().parent / "tts"
final = src / "final"
final.mkdir(exist_ok=True)
heads = {int(k): v for k, v in json.loads((src / "heads.json").read_text()).items()}
MAC_FONT = Path("/System/Library/Fonts/AppleSDGothicNeo.ttc")
font = (ImageFont.truetype(str(MAC_FONT), 72, index=6) if MAC_FONT.exists()
        else ImageFont.truetype("C:/Windows/Fonts/malgunbd.ttf", 72))
for f in range(1, 607):
    if 442 <= f < 472:
        im = Image.new("RGB", (540, 960), "black")
        ImageDraw.Draw(im).text((270, 480), "5초 후", font=font, fill="white", anchor="mm")
    else:
        im = Image.open(src / f"f{f:04d}.png").convert("RGB")
        if f >= 566:
            # manga gloom lines sliding down over the trainer's face
            grow = min(1.0, (f - 566) / 16)
            x, y = heads[f][0] * 540, heads[f][1] * 960
            layer = Image.new("RGBA", im.size, (0, 0, 0, 0))
            d = ImageDraw.Draw(layer)
            for i, dx in enumerate(range(-45, 46, 10)):
                length = (70 + (i * 37) % 45) * grow
                for step in range(int(length)):
                    alpha = int(235 * (1 - step / max(length, 1)) ** 0.5)
                    d.line([(x + dx, y - 18 + step), (x + dx + 4, y - 18 + step)], fill=(35, 55, 150, alpha))
            im = Image.alpha_composite(im.convert("RGBA"), layer).convert("RGB")
    im.save(final / f"{f:04d}.png")
subprocess.run([
    "ffmpeg", "-v", "error", "-y", "-framerate", "30", "-i", str(final / "%04d.png"),
    "-i", str(tts / "01_trainer.mp3"), "-i", str(tts / "02_grandpa.mp3"),
    "-filter_complex",
    "[1]adelay=3500:all=1[a];[2]adelay=11500:all=1[b];[a][b]amix=inputs=2:normalize=0,apad[m]",
    "-map", "0:v", "-map", "[m]", "-c:v", "libx264", "-pix_fmt", "yuv420p", "-crf", "20",
    "-c:a", "aac", "-t", "20.2", str(out),
], check=True)
