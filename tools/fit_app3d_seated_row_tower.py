"""Give both pin-loaded seated rows the shared before-style selector tower (app3d_tower_kit).

  python3 tools/fit_app3d_seated_row_tower.py <viewer3d stage>

Run after every overlay batch that touches seated_row_machine(~m=single). The rest of each
machine (frame, seat, chest pad, arms, pivots, handles, foot plates, pulley) stays exactly as the
pull-station and exterior batches made it. Only the old uprights, crown, stack, guides, selector
and stack cable are deleted and rebuilt with the kit. The window and pin face the rider, and
the plates and pin keep the old selector stroke.
"""

import argparse
import json
from pathlib import Path
import re

import numpy as np

from app3d_tower_kit import (
    TowerBundle, block_row, check_tower, pin_stack_tower, place_tower, segment_row, socket_top, stroke,
    final_facing, measured_window, world,
)
from lat_stack_labels import WIDTH, DEPTH, PITCH

KEYS = ("seated_row_machine", "seated_row_machine~m=single")
OLD_TOWER = re.compile(
    r"^(guide(\.001)?|mopt_tower_crown|mopt_stack_support|stack_base|tower_side(\.001)?|"
    r"selector_(pin|rod)|mopt_(fixed|selected)_plate_\d+|(selected|rest)_plate(\.\d+)?|"
    r"shroud_(back|panel|top)|cable)$")
# The stack front (window, numbers, pin) faces the rider. Same castings as every other pin machine
# (lat_stack_labels: 380 x 310 mm at 39 mm pitch, 20 plates = 100 kg); the axis sits far enough from
# the rider that the pin knob clears the foot plates.
AXIS = np.array([0.0, -1.225, 0.0])
HEIGHT, BED, FIXED, LIFT = 1.80, .115, 12, 8
FIXTURES = ("foot_plate_low", "foot_plate_low.001", "peg_arm_low", "peg_arm_low.001", "foot_plate_high",
            "foot_plate_high.001", "column", "pad_post", "chest_pad")


def window_for(view, key, raw):
    """Photo decision (PIN_FACING_FINAL.md) when present, else the before stack's measured facing."""
    by = {o["name"]: o for o in raw["objects"]}
    before = measured_window(by["selector_pin"], by.get("mopt_selected_plate_00") or by["selected_plate"])
    facing = final_facing(view, key)
    if facing in (None, "rider"):  # the before pin already pointed at the rider (+y)
        assert before == "+y", f"{key}: before stack faced {before}"
        return before
    return facing


def build(raw, window):
    by = {o["name"]: o for o in raw["objects"]}
    lift = stroke(by["selector_pin"], len(raw["acts"]))
    kit, _ = pin_stack_tower(WIDTH, DEPTH, HEIGHT, PITCH, BED, FIXED, LIFT)
    rows, twins = place_tower(kit, AXIS, window, lift)
    # Crown stubs that carry the two arm-axle links on the housing's top band.
    for link in ("axle_link", "axle_link.001"):
        w = world(by[link])
        s = np.sign(w[:, 0].mean())
        x0, x1 = sorted((s * .12, s * (np.abs(w[:, 0]).max() + .012)))
        y0 = w[:, 1].min()
        rows.append(block_row("crown_stub", [x0, y0 - .005, w[:, 2].min()], [x1, y0 + .065, w[:, 2].max()]))
    # The old unit cable (local +Y) ended on the pulley axle; drop the new one off the sheave's far rim.
    cable = np.asarray(by["cable"]["m"][0]).reshape(4, 4)
    top = cable[3, :3] + cable[1, :3] - [0, np.ptp(world(by["pulley.001"])[:, 1]) / 2, 0]
    rows.append(segment_row("stack_cable", top, socket_top(rows), .0048, by["cable"]["color"]))
    return rows, twins


def apply(view: Path):
    bundle = TowerBundle(view)
    for key in KEYS:
        raw = json.loads((view / "data" / f"{key}.json").read_text())
        window = window_for(view, key, raw)
        rows, twins = build(raw, window)
        bundle.attach(key, raw, rows, twins, OLD_TOWER, towers=[dict(
            axis=AXIS[:2].tolist(), window=window, before="+y", facing="rider", height=HEIGHT, lift_rows=LIFT)])
        check_tower(view, key, raw, rows, FIXTURES, window_top=HEIGHT - .172)
    bundle.save()


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("view", type=Path)
    apply(parser.parse_args().view)
