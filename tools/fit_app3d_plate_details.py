"""Premium detail pass on the plate-loaded machines (after fit_app3d_unify_finish.py).

  python3 tools/fit_app3d_plate_details.py <viewer3d stage>            # add details, then check
  python3 tools/fit_app3d_plate_details.py <viewer3d stage> --check    # check only
  python3 tools/fit_app3d_plate_details.py <viewer3d stage> --smith    # the Smith machines (item 4)

The same hardware the pin machines got (fit_app3d_pin_details.py, whose rules and clearance tests this
reuses): moulded end caps on open tube ends, acorn nuts on free axle and horn ends, hex bolts on the
rubber feet, welded gussets where uprights stand on base rails, range-of-motion dials on pivot hubs,
rubber flanges on free grip ends and weld bosses under pop pins. Plate machines carry the kit cushions
already, so the pin pass's welt/backer rule finds nothing here; there is no tower, so no placard.

Additive only: every detail is a new WGM2 record appended to the machine's overlay and riding on its
host part's track, so mechanisms, motion, loaded plates, hands and cameras stay as they are. Every
candidate is rejected unless it stays clear of the posed body (all frames) and of every part moving
relative to it. Counted in the overlay as `plateDetails` (check_app3d_kit_plate_machines.py skips them).
Untouched: the lateral raise machines and machine fly (intended designs), every pin machine.
"""
from __future__ import annotations

import argparse
import json
from pathlib import Path
import struct
import sys

TOOLS = Path(__file__).resolve().parent
sys.path.insert(0, str(TOOLS))
sys.path.insert(0, str(TOOLS / "viewer3d"))

import fit_app3d_pin_details as pin  # noqa: E402
from app3d_tower_kit import record_spans  # noqa: E402
from fit_app3d_kit_plate_machines import FILL, TARGETS  # noqa: E402
from upgrade_app3d_adjust_bench import catalog_records  # noqa: E402
from upgrade_app3d_machines import PartCatalogPacker, pack_clip  # noqa: E402

# The landmine stations are a bare pivot and sleeve (the one axle nut found moved the single-arm camera).
PLATE = tuple(k for k in TARGETS + FILL if not k.startswith("smith_") and k not in ("landmine_press", "landmine_shoulder_press", "single_arm_landmine_press"))
SMITH = tuple(k for k in TARGETS + FILL if k.startswith("smith_"))
# Detail kinds left off a machine (the viewer's opening camera must not move; see pin.DROP).
DROP: dict[str, set] = {"shrug_machine": {"grip_flange"}, "lever_pulldown~m=plate_single": {"grip_flange"}}


def convert(view, keys):
    data = view / "data"
    manifest = json.loads((data / "wgm_manifest.json").read_text())
    stock = (data / "parts.bin").read_bytes()
    magic, count = struct.unpack_from("<4sI", stock)
    catalog = pin.decode_parts(stock)
    indices = {p: i for i, p in enumerate(catalog_records(stock))}
    extra, writes, total = [], {}, 0
    for key in keys:
        overlay = manifest["machineOverlays"][key]
        if overlay.get("plateDetails"):
            print(f"{key}: details already added")
            continue
        pin.DROP[key] = DROP.get(key, set())
        m, kept = pin.plan(view, key, catalog)
        rows = [d.row() for d in kept]
        if not rows:
            continue
        for r in rows:
            packer = PartCatalogPacker()
            packer.add(r["verts"], r["tris"], r["smooth"])
            part = packer.build_bytes()[8:]
            if part not in indices:
                indices[part] = count + len(extra)
                extra.append(part)
            r["part_id"] = indices[part]
        blob, tris, _ = pack_clip(key, m.raw["acts"], rows)
        off = 8 + 4 * m.n
        prev = m.blob
        assert len(record_spans(prev)) == overlay["count"] and prev[8:off] == blob[8:off], f"{key}: overlay out of step"
        writes[data / f"{key}.wgm"] = prev[:6] + struct.pack("<H", overlay["count"] + len(rows)) + prev[8:] + blob[off:]
        overlay["count"] += len(rows)
        overlay["plateDetails"] = len(rows)
        tally = {}
        for d in kept:
            tally[d.name] = tally.get(d.name, 0) + 1
        total += len(rows)
        print(f"{key}: +{len(rows)} detail records ({tris} tris) {tally}")
    for target, payload in writes.items():
        target.write_bytes(payload)
    (data / "parts.bin").write_bytes(struct.pack("<4sI", magic, count + len(extra)) + stock[8:] + b"".join(extra))
    (data / "wgm_manifest.json").write_text(json.dumps(manifest, separators=(",", ":")))
    print(f"plate details: {total} records on {len(writes)} machines, +{len(extra)} catalog parts")


def check(view, keys):
    """Each machine carries its details as the overlay's last records, clear of the body at every frame."""
    data = view / "data"
    manifest = json.loads((data / "wgm_manifest.json").read_text())
    catalog = pin.decode_parts((data / "parts.bin").read_bytes())
    bad = []
    for key in keys:
        overlay = manifest["machineOverlays"][key]
        n_det = overlay.get("plateDetails", 0)
        if not n_det:
            bad.append(f"{key}: no detail records")
            continue
        m = pin.Machine(view, key, catalog)
        assert len(m.parts) == overlay["count"], f"{key}: overlay count out of step"
        hits = 0
        for d in m.parts[-n_det:]:
            for hf, f in enumerate(m.hframe):
                if d.inside(f, m.human[hf], -.001).any() and d.ext.min() > .004:
                    hits += 1
                    break
        if hits:
            bad.append(f"{key}: {hits} detail record(s) touch the body")
    for line in bad:
        print("FAIL", line)
    if bad:
        raise SystemExit(f"plate detail check failed on {len(bad)} issue(s)")
    print(f"plate detail check: {len(keys)} machines carry their detail records, body clear")


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("view", type=Path)
    ap.add_argument("--check", action="store_true")
    ap.add_argument("--smith", action="store_true", help="the Smith machines instead of the other plate machines")
    ap.add_argument("--only", nargs="*")
    args = ap.parse_args()
    keys = [k for k in (SMITH if args.smith else PLATE) if not args.only or k in args.only]
    if not args.check:
        convert(args.view, keys)
    check(args.view, keys)


if __name__ == "__main__":
    main()
