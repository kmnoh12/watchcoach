"""걷기·빠른걸음·조깅·달리기 x 평지·오르막을 seed 3개씩 Kimodo 로 생성한다. 있는 결과는 건너뛴다."""
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[3]
sys.path.insert(0, str(ROOT / "promo" / "tools"))
import kimodo_motion as k  # noqa: E402

RAW = ROOT / "work" / "kimodo_gait" / "raw"
GAITS = {
    "walk": "walks forward at a slow relaxed pace",
    "brisk": "power walks forward very briskly, swinging the arms",
    "jog": "jogs forward slowly at a steady easy pace",
    "run": "runs forward very fast",
}
SLOPES = {
    "flat": "A person {} in a straight line.",
    "hill": "A person {} up a steep hill in a straight line, leaning forward.",
}

for seed in (1, 2, 3):
    for gait, action in GAITS.items():
        for slope, sentence in SLOPES.items():
            out = RAW / f"{gait}_{slope}_s{seed}"
            if (out / "local_rotations_xyzw.f32").exists() and (out / "prompt.txt").read_text(encoding="utf-8") == sentence.format(action):
                continue
            k.run_kmd_generate(sentence.format(action), 150, 20, seed, out)
            print("DONE", out.name, flush=True)
