"""Dialogue and clown BGM over the Workbench frames.
python3 post_ep04.py <framesdir> <out.mp4>

BGM (tts/bgm_clown.*, optional) plays only while grandpa works out. It starts at song 0 when he
resumes in the last shot and wraps around to frame 1, then cuts dead when the trainer steps in."""
import subprocess
import sys
from pathlib import Path

FPS, TOTAL, CUT_IN, EXIT = 30, 548, 106, 444

src, out = Path(sys.argv[1]), Path(sys.argv[2])
tts = Path(__file__).resolve().parent / "tts"
bgm = next(iter(sorted(tts.glob("bgm_clown.*"))), None)

inputs = [str(tts / "01_trainer.mp3"), str(tts / "02_grandpa.mp3")]
chains = ["[1]adelay=3500:all=1[a]", "[2]adelay=11500:all=1[b]"]
mix = "[a][b]"
if bgm:
    tail = (TOTAL - EXIT + 1) / FPS    # song 0 .. tail sits at the end of the video
    head = (CUT_IN - 1) / FPS          # song continues from there at the start
    inputs += [str(bgm), str(bgm)]
    chains += [f"[3]atrim={tail}:{tail + head},asetpts=PTS-STARTPTS,volume=0.8[h]",
               f"[4]atrim=0:{tail},asetpts=PTS-STARTPTS,volume=0.8,adelay={round((EXIT - 1) / FPS * 1000)}:all=1[t]"]
    mix += "[h][t]"
else:
    print("no tts/bgm_clown.* yet: rendering without BGM")
chains.append(f"{mix}amix=inputs={mix.count('[')}:normalize=0,apad[m]")
cmd = ["ffmpeg", "-v", "error", "-y", "-framerate", str(FPS), "-i", str(src / "f%04d.png")]
for i in inputs:
    cmd += ["-i", i]
subprocess.run(cmd + ["-filter_complex", ";".join(chains), "-map", "0:v", "-map", "[m]",
                      "-c:v", "libx264", "-pix_fmt", "yuv420p", "-crf", "20",
                      "-c:a", "aac", "-t", str(TOTAL / FPS), str(out)], check=True)
