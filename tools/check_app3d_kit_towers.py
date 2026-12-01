"""Fail unless every pin-stack machine carries the shared kit tower, facing the way the photos decided.

  python3 tools/check_app3d_kit_towers.py <viewer3d stage>

For every clip with a pin stack (including the dedicated tower builders, except the lat reference
stations) it requires:
  * machineOverlays[key]["kitTowers"] and a WGM2 overlay with the translucent selector window;
  * no old gray-tower part (stack_col_*, stack_shroud_*, guide_rod_*, selector_rod ...) and no old
    plate left in the JSON besides the kit's twins;
  * per tower, 20 numbered plate twins and a selector pin, all covered by the overlay, the pin on the
    recorded window side (the angle is printed);
  * the window: the photo side (rider / rider's right, recomputed from the posed body) where
    PIN_FACING_FINAL.md asks for a definite change, otherwise the old pin side; every "no" row of
    that table that is not applied must carry a hold note.
"""
import argparse
import json
from pathlib import Path
import re
import sys

import numpy as np

from app3d_tower_kit import GRAY_TOWER, PIN_FACING_FINAL, wgm_materials, world
from fit_app3d_kit_towers import CABLE_KEYS_PREFIX, FACING_CHANGES, PLATE, ROWS, SIDES, SKIP, base, facing_side, pin_keys
from part_registry import MAT_SELECTOR_WINDOW

SEATED_ROWS = {"seated_row_machine": "rider", "seated_row_machine~m=single": "rider"}
CUSTOM = {"pec_deck~m=fly": "+x", "pec_deck~m=reverse": "user_right",
          "lateral_raise_machine": "-y", "lateral_raise_machine~m=single": "-y"}
HOLD = re.compile(r"보류|잠정|미뤄|돌리지 마|유지|확인한 뒤|필요 없어|그대로 둬")
PHOTO = {"toward_user": "rider", "user_right": "user_right", **{s: s for s in SIDES}}
TWIN = re.compile(r"(selected|rest)_plate_\d+")


def table(view):
    """(app id, model key, pin faces, matches, change note) rows of PIN_FACING_FINAL.md."""
    models = json.loads((view / "exercise_models.json").read_text())
    out = []
    for line in (PIN_FACING_FINAL.read_text().splitlines() if PIN_FACING_FINAL.exists() else []):
        c = [x.strip().strip("`") for x in line.strip().strip("|").split("|")]
        if len(c) < 9 or c[0] in ("id", "---") or set(c[0]) <= {"-"}:
            continue
        keys = [c[1]] if c[1] else models.get(c[0], [])
        for key in keys if isinstance(keys, list) else [keys]:
            out.append((c[0], key, c[5], c[7], c[8]))
    return out


def tower_errors(view, key, decisions):
    data = view / "data"
    raw = json.loads((data / f"{key}.json").read_text())
    objs = raw["objects"]
    overlay = json.loads((data / "wgm_manifest.json").read_text()).get("machineOverlays", {}).get(key) or {}
    towers = overlay.get("kitTowers")
    if not towers or not (data / f"{key}.wgm").exists():
        return ["no kit tower (old stack left)"], []
    errors = [f"old gray tower part {o['name']}" for o in objs if GRAY_TOWER.match(o["name"])]
    errors += [f"old plate {o['name']}" for o in objs if PLATE.match(base(o["name"])) and not TWIN.fullmatch(o["name"])]
    if wgm_materials(data / f"{key}.wgm").count(MAT_SELECTOR_WINDOW) < 2 * len(towers):
        errors.append("translucent selector window missing")
    covered = {int(i) for i in overlay.get("covered", {})}
    plates = [(i, o) for i, o in enumerate(objs) if TWIN.fullmatch(o["name"])]
    pins = [(i, o) for i, o in enumerate(objs) if o["name"] == "selector_pin"]
    notes = []
    for t in towers:
        axis = np.asarray(t["axis"])
        mine = [(i, o) for i, o in plates if np.hypot(*(world(o).mean(0)[:2] - axis)) < .05]
        pin = [(i, o) for i, o in pins if np.hypot(*(world(o).mean(0)[:2] - axis)) < .4]
        if len(mine) != ROWS or not pin or not {i for i, _ in mine + pin} <= covered:
            errors.append(f"tower at {t['axis']}: numbered plates/pin missing or not under the overlay")
            continue
        out = world(pin[0][1]).mean(0)[:2] - axis
        want = SIDES[t["window"]]
        angle = np.degrees(np.arccos(np.clip(np.dot(out, want) / np.linalg.norm(out), -1, 1)))
        if angle > 20:
            errors.append(f"pin {angle:.0f} deg off its {t['window']} window")
        facing = decisions.get(key, "keep")
        if facing == "keep":
            if t["window"] != t["before"]:
                errors.append(f"window {t['window']} but the old pin side {t['before']} must stay")
        elif t["window"] != (facing if facing in SIDES else facing_side(view, key, np.r_[axis, 0.], facing)):
            errors.append(f"window {t['window']} does not face the {facing}")
        notes.append(f"{t['window']} ({facing}, pin {angle:.1f} deg)")
    return errors, notes


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("view", type=Path)
    parser.add_argument("--batch", choices=("cable", "machine"), help="only this rollout batch (plus the seated rows)")
    args = parser.parse_args()
    view = args.view
    decisions = {**FACING_CHANGES, **SEATED_ROWS, **CUSTOM}
    bad = []
    for app_id, key, faces, matches, note in table(view):
        if key in SKIP - (SEATED_ROWS.keys() | CUSTOM.keys()) or args.batch and key not in SEATED_ROWS and \
                key.startswith(CABLE_KEYS_PREFIX) != (args.batch == "cable"):
            continue
        if key in decisions:
            if PHOTO.get(faces) != decisions[key]:
                bad.append(f"{app_id}: photo says {faces}, the tower uses {decisions[key]}")
        elif matches == "no" and not HOLD.search(note):
            bad.append(f"{app_id} ({key}): PIN_FACING_FINAL asks for a change that is not applied")
    keys = set(pin_keys(view)) | CUSTOM.keys()
    keys = sorted({k for k in keys if not args.batch or k.startswith(CABLE_KEYS_PREFIX) == (args.batch == "cable")} | SEATED_ROWS.keys())
    for key in keys:
        errors, notes = tower_errors(view, key, decisions)
        print(("FAIL " if errors else "OK   ") + key + (": " + "; ".join(errors) if errors else "  " + ", ".join(notes)))
        bad += [key] if errors else []
    if bad:
        sys.exit("\n".join(map(str, bad)) + f"\n{len(bad)} kit tower problem(s)")
    print(f"ALL {len(keys)} PIN MACHINES CARRY THE KIT TOWER.")


if __name__ == "__main__":
    main()
