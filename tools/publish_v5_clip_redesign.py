"""Rebuild selected contact fixes from the unmodified PC V5 catalog sources.

Dump the rig with build_v5_hand_viewer_copy.py's Blender `dump` command first.
This edits the desktop point caches and their matching equipment tracks. Run
update_app3d_v5_clips.py --with-equipment and the incremental hand refresh next.
"""

import argparse
import importlib
import json
from pathlib import Path
import tempfile

import numpy as np

from build_v5_hand_viewer_copy import Transfer, rigid
from fit_app3d_dumbbell_contacts import normalize, swing_segment

ROOT = Path(__file__).resolve().parents[1]
CATALOG_SOURCE = (ROOT / "design/exercise-figure/lowpoly-remake/gemini_job"
                  / "v5_arm_rebuild/catalog_trial")
CLIPS = ("snatch", "cross_body_hammer_curl", "preacher_curl_dumbbell")


class Pose:
    def __init__(self, transfer, points):
        self.transfer = transfer
        self.original = points
        self.vertices = points.copy()
        _, self.rotations, self.positions = transfer.skin(points)

    def arm(self, side):
        tr = self.transfer
        upper, lower, hand = (f"{name}_{side}" for name in ("upperarm", "lowerarm", "hand"))
        ids = tr.w[:, tr.names.index(upper)] > .999
        self.rotations[upper], self.positions[upper] = rigid(tr.r[ids], self.original[:, ids])
        return tuple(np.asarray(tr.heads[n]) @ self.rotations[n] + self.positions[n]
                     for n in (upper, lower, hand))

    def move_arm(self, side, joints, elbow, wrist, upper_rot, lower_rot, hand_rot):
        """Retarget weighted influences while retaining the original baked surface residual."""
        tr = self.transfer
        shoulder, old_elbow, old_wrist = joints
        for i, name in enumerate(tr.names):
            if not name.endswith("_" + side):
                continue
            if name.startswith("upperarm"):
                origin, target, rotation = shoulder, shoulder, upper_rot
            elif name.startswith("lowerarm"):
                origin, target, rotation = old_elbow, elbow, lower_rot
            elif name.startswith(("hand", "thumb", "index", "middle", "ring", "pinky")):
                origin, target, rotation = old_wrist, wrist, hand_rot
            else:
                continue
            ids = np.flatnonzero(tr.w[:, i] > 0)
            if not len(ids):
                continue
            original = tr.r[ids] @ self.rotations[name] + self.positions[name][:, None]
            moved = (original - origin[:, None]) @ rotation.transpose(0, 2, 1) + target[:, None]
            self.vertices[:, ids] += (moved - original) * tr.w[ids, i][None, :, None]


def matrices(part):
    return np.asarray(part["m"], float).reshape(-1, 4, 4)


def write_matrices(part, frames):
    part["m"] = frames.reshape(-1, 16).round(8).tolist()


def move_equipment(parts, origin, target, rotation):
    for part in parts:
        frames = matrices(part)
        row_rotation = rotation.transpose(0, 2, 1)
        frames[:, :3, :3] = frames[:, :3, :3] @ row_rotation
        frames[:, 3, :3] = ((frames[:, 3, :3] - origin)[:, None] @ row_rotation)[:, 0] + target
        write_matrices(part, frames)


def write_json(path, data):
    path.parent.mkdir(exist_ok=True, parents=True)
    with tempfile.NamedTemporaryFile(mode="w", dir=path.parent, delete=False) as out:
        json.dump(data, out, separators=(",", ":"))
    Path(out.name).replace(path)


def load_json(path):
    return json.loads(path.read_text())


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--viewer-root", type=Path, required=True)
    parser.add_argument("--rig", type=Path, required=True, help="V5 rig dump from Blender")
    parser.add_argument("clips", nargs="+", choices=CLIPS)
    args = parser.parse_args()
    output = args.viewer_root / "v5-catalog"
    base = load_json(CATALOG_SOURCE / "base.json")
    if base != load_json(output / "base.json"):
        raise ValueError("Desktop catalog base does not match the clip source")
    transfer = Transfer(base, load_json(args.rig))
    for key in args.clips:
        motion = load_json(CATALOG_SOURCE / (key + ".json"))
        equipment = load_json(args.viewer_root / "data" / (key + ".json"))
        if motion["machine"] != key or motion["acts"] != equipment["acts"]:
            raise ValueError(f"{key}: unmatched motion and equipment keys")
        acts = np.asarray(motion["acts"])
        points = np.asarray(motion["frames"]).reshape(len(acts), -1, 3)
        pose = Pose(transfer, points)
        module = importlib.import_module("redesign_v5_" + key)
        module.redesign(pose, equipment["objects"], acts)
        if not np.isfinite(pose.vertices).all():
            raise ValueError(f"{key}: non-finite vertex")
        motion["frames"] = pose.vertices.reshape(len(acts), -1).round(7).tolist()
        write_json(output / (key + ".json"), motion)
        write_json(output / "equipment" / (key + ".json"), equipment)
        print(f"{key}: published {len(acts)} keys and {len(equipment['objects'])} parts")


if __name__ == "__main__":
    main()
