"""Fit the shared kit to both lateral raises without redrawing their levers.

The old upper stack pulleys, braces that would enter the new housing and their
cables are replaced. Preserve the cam-to-return runs and every bearing, return
pulley, lever and grip record. Start the replacement cable at the original
upper endpoint and run it over the tower crown, not through the selector face.
"""
import argparse
from pathlib import Path
import re

import numpy as np
from scipy.spatial.transform import Rotation

from app3d_tower_kit import (
    TowerBundle, block_row, check_tower, pin_stack_tower, place_tower, row,
    segment_row, socket_top, stroke, world,
)
from fit_app3d_kit_finish import FINISH
from fit_app3d_kit_towers import BED, DEPTH, PITCH, ROWS, WIDTH, base, read_parts, read_records
from part_catalog import make_revolved_profile

LATERAL_KEYS = ("lateral_raise_machine", "lateral_raise_machine~m=single")
AXIS, WINDOW, HEIGHT, LIFT_ROWS = (.275, .765, 0.), "-y", 1.79, 5
OLD_STACK = {"selector", "selector_rod", "weight", "tower_back", "tower_base", "tower_cap",
             "tower_post", "stack_guide", "stack_pulley", "rear_brace.001"}


def replaced_geometry(objects, records, cable_names):
    """Match replacements to their original named objects, never to WGM offsets."""
    names = {o["name"]: o for o in objects}
    drop = {i for i, o in enumerate(objects) if o["name"] in OLD_STACK or base(o["name"]) in OLD_STACK
            or o["name"] in cable_names}
    bounds = [(r["world"][0].min(0), r["world"][0].max(0)) for r in records]
    used = set()

    def match(name, count, rule):
        v = world(names[name])
        hits = {i for i, (lo, hi) in enumerate(bounds) if rule(lo, hi, v.min(0), v.max(0))}
        assert len(hits) == count and not hits & used, f"{name}: expected {count} unique WGM records, got {hits}"
        used.update(hits)

    def close_box(lo, hi, a, b):
        return max(abs(lo-a).max(), abs(hi-b).max()) < .005

    for name in cable_names:
        match(name, 2, close_box)
    for name in names:
        if not re.fullmatch(r"weight(?:\.\d+)?", name):
            continue
        match(name, 3, lambda lo, hi, a, b: close_box(lo, hi, a, b) or
              hi[1]-lo[1] < .001 and abs(lo[1]-a[1]) < .002 and
              lo[0] > a[0] and hi[0] < b[0] and lo[2] >= a[2]-.001 and hi[2] <= b[2]+.001)
    for name in ("tower_back", "tower_base", "tower_cap", "tower_post", "tower_post.001", "rear_brace.001"):
        match(name, 1, lambda lo, hi, a, b: max(abs(lo-a).max(), abs(hi-b).max()) < .011)
    # Six records: the original wheel/rims/hub and the later spindle/cheeks.
    # The return brackets are down at z=.67 and must survive unchanged.
    match("stack_pulley", 6, lambda lo, hi, a, b: np.all(lo >= a-[.019,.004,.004]) and
          np.all(hi <= b+[.019,.004,.047]) and lo[2] < b[2] and hi[2] > a[2])
    assert len(drop) == 23 + len(cable_names), f"unexpected old lateral tower objects: {len(drop)}"
    return drop, used


def crown(feed, load):
    """A grooved sheave with an incoming tangent and a vertical exit at the socket."""
    radius, z = .052, HEIGHT + .060
    direction = load[0, :2] - feed[:2]
    direction /= np.linalg.norm(direction)
    side = np.r_[-direction[1], direction[0], 0.]
    along = np.r_[direction, 0.]
    up = np.array([0, 0, 1.])
    center = np.r_[load[0, :2] - radius*direction, z]
    # Local +Z is the axle; the sheave lies in the vertical plane of the cable.
    q = Rotation.from_matrix(np.column_stack([along, -up, side])).as_quat()
    rim = radius + .007
    v, t = make_revolved_profile([(rim,-.015), (radius-.003,-.003), (radius-.003,.003), (rim,.015)], 28)
    rubber = FINISH["rubber"][0]
    rows = [row("stack_crown_sheave", v, t, *FINISH["rubber"], True, center, q)]
    v, t = make_revolved_profile([(.013,-.044), (.013,.044)], 16)
    rows.append(row("stack_crown_axle", v, t, *FINISH["chrome"], True, center, q))
    for sign in (-1, 1):
        xy = (center + sign*.030*side)[:2]
        rows.append(block_row("stack_crown_cheek", np.r_[xy-.010, HEIGHT-.025], np.r_[xy+.010,z+.012]))
    direction_to_feed = feed - center
    angle = np.arctan2(direction_to_feed[2], direction_to_feed @ along) - np.arccos(radius/np.linalg.norm(direction_to_feed))
    sweep = np.linspace(angle % (2*np.pi), 0., 12)
    arc = center + radius * (np.cos(sweep)[:, None]*along + np.sin(sweep)[:, None]*up)
    path = np.vstack([feed, arc])
    rows += [segment_row("stack_crown_cable", a, b, .0046, rubber) for a, b in zip(path, path[1:])]
    rows.append(segment_row("stack_drop_cable", arc[-1], load, .0046, rubber))
    return rows


def replace_towers(view):
    bundle = TowerBundle(view)
    parts = read_parts(bundle.data / "parts.bin")
    kit, _ = pin_stack_tower(WIDTH, DEPTH, HEIGHT, PITCH, BED, ROWS-LIFT_ROWS, LIFT_ROWS)
    for key in LATERAL_KEYS:
        import json
        raw = json.loads((bundle.data / f"{key}.json").read_text())
        objects = {o["name"]: o for o in raw["objects"]}
        feeds = ("cable.003", "cable.008") if key == LATERAL_KEYS[0] else ("cable.003",)
        cables = {"cable", "cable.001", "cable.002"} | ({"cable.005", "cable.006", "cable.007"} if len(feeds) == 2 else set())
        drop, discard = replaced_geometry(raw["objects"], read_records(bundle.data / f"{key}.wgm", parts), cables)
        lift = stroke(objects["selector"], len(raw["acts"]))
        assert abs(np.ptp(lift[:, 2]) - .1095) < .0003, f"{key}: original stroke changed"
        rows, twins = place_tower(kit, AXIS, WINDOW, lift)
        # Connect the untouched return bracket and rear bearing ends to the floor
        # rails. Stay forward of the housing; nothing runs across the selector slot.
        rows += [
            block_row("return_tie", [-.316,.470,.021], [.506,.511,.073]),
            block_row("return_upright", [-.122,.480,.055], [-.078,.524,1.495]),
            block_row("return_upright", [.458,.480,.055], [.502,.524,1.495]),
            block_row("bearing_backbar", [-.175,.491,1.449], [.502,.530,1.489]),
            block_row("tower_foot_tie", [.451,.499,.026], [.508,.592,.079]),
            # A split crown mount, clear of the vertical cable and the chrome rods.
            block_row("crown_front_mount", [.132,.587,1.752], [.408,.620,1.777]),
            block_row("crown_left_mount", [.161,.608,1.751], [.185,.795,1.777]),
            block_row("crown_right_mount", [.361,.608,1.751], [.385,.795,1.777]),
            block_row("crown_sheave_mount", [.167,.698,1.747], [.382,.747,1.772]),
        ]
        load = socket_top(rows)
        if len(feeds) == 2:
            yoke = block_row("load_yoke", [-.070,-.015,-.003], [.070,.015,.023], *FINISH["hardware"])
            yoke["pos"] = load + yoke["pos"][0]
            yoke["quats"] = np.broadcast_to(yoke["quats"], (len(load), 4))
            yoke["sc"] = np.ones_like(load)
            rows.append(yoke)
        for name, x in zip(feeds, (-.052,.052) if len(feeds) == 2 else (0.,)):
            # Reconstruct the original end-cap centre, not the extremal vertex of the tilted cap.
            v = world(objects[name])
            top = v[v[:, 2] > v[:, 2].max()-.006]
            feed = (top.max(0)+top.min(0))/2
            assert abs(abs(feed[0])-.1534)<.001 and abs(feed[1]-.420)<.002, f"{key}: cable joint moved"
            rows += crown(feed, load + [x,0,.023 if len(feeds)==2 else 0.])
        keep = [o for i, o in enumerate(raw["objects"]) if i not in drop]
        raw["faces"] = sum(len(o["tris"])//3 for o in keep + twins)
        check_tower(view, key, dict(raw, objects=twins), rows[:len(kit)], window_top=HEIGHT-.172)
        bundle.replace(key, raw, drop, discard, rows, twins,
                       [dict(axis=list(AXIS[:2]), window=WINDOW, before=WINDOW, facing=WINDOW,
                             height=HEIGHT, lift_rows=LIFT_ROWS)])
    bundle.save()


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("view", type=Path)
    replace_towers(parser.parse_args().view)
