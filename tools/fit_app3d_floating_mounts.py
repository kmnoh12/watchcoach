"""Seat fixed equipment mounts before the final exterior overlay is packed."""

import argparse
import json
from pathlib import Path

REVERSE_PEC_DECKS = ("pec_deck~m=reverse", "pec_deck~m=reverse_single")


def seat_pec_deck_panel(objects):
    panel = objects["instruction_panel"]
    mount = objects["panel_mount"]
    tower = objects["tower_side"]
    # The 460 mm backing plate laps the front corners of both uprights.
    # Move the sign and its backing together so the print stays on the face.
    panel_pose, = panel["m"]
    mount_pose, = mount["m"]
    tower_pose, = tower["m"]
    depth = tower_pose[13] - .045
    panel_pose[13] += depth - mount_pose[13]
    mount_pose[13] = depth


def apply(view):
    for key in REVERSE_PEC_DECKS:
        path = view / "data" / (key + ".json")
        raw = json.loads(path.read_text())
        parts = raw["objects"]
        objects = {part["name"]: part for part in parts}
        seat_pec_deck_panel(objects)
        path.write_text(json.dumps(raw, separators=(",", ":"), allow_nan=False))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("view", type=Path)
    apply(parser.parse_args().view)
