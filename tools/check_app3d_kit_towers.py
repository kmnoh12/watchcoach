"""Fail when a clip converted to the shared tower kit lost it (or still carries the old gray tower).

  python3 tools/check_app3d_kit_towers.py <viewer3d stage>

Every key in app3d_tower_kit.KIT_TOWERS must have: no Gemini gray tower parts
(stack_col_*, stack_shroud_*, stack_top_cap, guide_rod_*, selector_rod ...), a WGM2 overlay with
the translucent selector window, numbered stack twins covered by that overlay, and a selector pin
whose outward axis is within FACING_TOLERANCE_DEG of the required facing (the error angle is printed).
The required facing comes from work/equipment_fix_20261129/PIN_FACING_FINAL.md (photo decision) when it
lists the clip, else from KIT_TOWERS/FACING.
"""
import argparse
from pathlib import Path
import sys

import json

from app3d_tower_kit import KIT_TOWERS, expected_facing, facing_error, kit_tower_errors

parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
parser.add_argument("view", type=Path)
view = parser.parse_args().view
bad = 0
for key, window in KIT_TOWERS.items():
    errors = kit_tower_errors(view, key, window)
    bad += bool(errors)
    raw = json.loads((view / "data" / f"{key}.json").read_text())
    want = expected_facing(view, key)
    angle = facing_error(view, key, raw, want)
    facing = f"pin {angle:.1f} deg off {want}" if angle is not None else "no pin"
    print(("FAIL " if errors else "OK   ") + key + (": " + "; ".join(errors) if errors else f" ({facing})"))
if bad:
    sys.exit(f"{bad} kit tower clip(s) failed")
print(f"ALL {len(KIT_TOWERS)} KIT TOWERS OK.")
