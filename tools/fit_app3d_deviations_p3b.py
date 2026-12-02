"""Equipment-only reference corrections (group b): DRAX leg extension / seated leg curl
towers on the user's right, and Welliv Pro hip adduction / abduction towers centered in front.

Applied after fit_app3d_deviations_p2 in refresh_app3d_newhand.py.
"""
from __future__ import annotations

import argparse
import json
from pathlib import Path
import re
import struct
import sys

import numpy as np
from scipy.spatial.transform import Rotation

TOOLS = Path(__file__).resolve().parent
sys.path.insert(0, str(TOOLS))
sys.path.insert(0, str(TOOLS / "viewer3d"))

from fit_app3d_clash_fixes import Catalog, Clip  # noqa: E402
from fit_app3d_deviations_p2 import rigid_object, rigid_record  # noqa: E402
from part_registry import is_grip_locked  # noqa: E402

KIT_PLACARD_Z = (1.15, 1.45)
TOWER_TWIN_RE = re.compile(r"(rest|selected)_plate_\d+|selector_pin")


def add_mirrored_x(cat: Catalog, pid: int) -> int:
    """Append a copy of catalog part `pid` mirrored across local X with flipped triangle winding."""
    rec = cat.recs[pid] if pid < len(cat.recs) else cat.extra[pid - len(cat.recs)]
    nv, nt, flags = struct.unpack_from("<HHB", rec)
    verts = cat.verts(pid) * np.array([-1.0, 1.0, 1.0])
    mn, mx = verts.min(0), verts.max(0)
    sc = np.maximum((mx - mn) / 65535.0, 1e-9)
    q = np.rint((verts - mn) / sc).clip(0, 65535).astype("<u2")
    tri_off = 32 + nv * 6
    tris = np.frombuffer(rec, "<u2", nt * 3, tri_off).reshape(nt, 3)
    tris_flipped = np.ascontiguousarray(tris[:, [0, 2, 1]], dtype="<u2")
    tail = rec[tri_off + nt * 6:]
    new = struct.pack("<HHB3x6f", nv, nt, flags, *mn.tolist(), *sc.tolist()) + q.tobytes() + tris_flipped.tobytes() + tail
    assert len(new) == len(rec)
    cat.extra.append(new)
    return len(cat.recs) + len(cat.extra) - 1


def mirror_x_record(clip: Clip, index: int, pid_cache: dict[int, int]) -> None:
    """Mirror a WGM2 record (static or animated) across world X=0 with exact pose conjugation."""
    off, pid, _, nf, b0 = clip.rec(index)
    flags = clip.blob[off + 6]
    if pid not in pid_cache:
        pid_cache[pid] = add_mirrored_x(clip.cat, pid)
    struct.pack_into("<H", clip.blob, off, pid_cache[pid])
    # S = diag(-1, 1, 1): pos -> (-x, y, z), quat -> (qx, -qy, -qz, qw), scale unchanged.
    struct.pack_into("<f", clip.blob, off + 10, float(-b0[0]))
    struct.pack_into("<2f", clip.blob, off + 26, float(-b0[4]), float(-b0[5]))
    if nf > 1:
        p = off + 50
        dp = np.frombuffer(clip.blob, "<i2", (nf - 1) * 3, p).reshape(-1, 3).copy()
        assert np.all(dp[:, 0] > -32768), f"{clip.key} rec {index}: int16 pos delta overflow"
        dp[:, 0] = -dp[:, 0]
        clip.blob[p:p + dp.nbytes] = dp.tobytes()
        p += dp.nbytes
        if not (flags & 2):
            dq = np.frombuffer(clip.blob, "<i2", (nf - 1) * 4, p).reshape(-1, 4).copy()
            assert np.all(dq[:, 1:3] > -32768), f"{clip.key} rec {index}: int16 quat delta overflow"
            dq[:, 1:3] = -dq[:, 1:3]
            clip.blob[p:p + dq.nbytes] = dq.tobytes()


def mirror_x_object(obj: dict) -> None:
    """Mirror a JSON object across world X=0 with flipped triangle winding and proper rotation."""
    assert not is_grip_locked(obj["name"]), f"refusing to touch locked grip {obj['name']}"
    verts = np.asarray(obj["verts"], float).reshape(-1, 3)
    verts[:, 0] = -verts[:, 0]
    obj["verts"] = np.round(verts, 7).ravel().tolist()
    if "tris" in obj and obj["tris"]:
        tris = np.asarray(obj["tris"], int).reshape(-1, 3)
        obj["tris"] = tris[:, [0, 2, 1]].ravel().tolist()
    S = np.diag([-1.0, 1.0, 1.0])
    for values in obj["m"]:
        m = np.array(values, float).reshape(4, 4)
        m[:3, :3] = S @ m[:3, :3] @ S
        m[3, 0] = -m[3, 0]
        values[:] = np.round(m, 7).ravel().tolist()


def find_kit_block(clip: Clip, axis_xy: np.ndarray) -> tuple[int, int, list[int]]:
    """Return (kit_start, kit_end, placard_indices) for a single-tower pin machine."""
    first_plate = None
    for i in range(len(clip.spans)):
        lo, hi = clip.rec_box0(i)
        if (np.linalg.norm((lo + hi)[:2] / 2 - axis_xy) < 0.004
                and abs((hi[2] - lo[2]) - 0.035) < 0.003
                and abs(lo[2] - 0.115) < 0.005):
            first_plate = i
            break
    if first_plate is None or first_plate < 32:
        raise ValueError(f"{clip.key}: cannot locate kit plate stack at {axis_xy}")
    kit_start = first_plate - 32
    for i in range(20):
        lo, hi = clip.rec_box0(first_plate + 3 * i)
        if np.linalg.norm((lo + hi)[:2] / 2 - axis_xy) > 0.004 or abs((hi[2] - lo[2]) - 0.035) > 0.003:
            raise ValueError(f"{clip.key}: unexpected kit plate ordering at plate {i}")
    # 32 housing + 60 plates/stickers/labels + 2 guide rods + 2 pin + 1 socket = 97;
    # plus 1 vertical stack_cable directly on the tower axis if present at +97.
    kit_end = kit_start + 97
    if kit_end < len(clip.spans):
        lo, hi = clip.rec_box0(kit_end)
        if np.linalg.norm((lo + hi)[:2] / 2 - axis_xy) < 0.02 and (hi[2] - lo[2]) > 0.4:
            kit_end += 1
    # Check the trailing 4 placard records
    placard = list(range(len(clip.spans) - 4, len(clip.spans)))
    for idx in placard:
        lo, hi = clip.rec_box0(idx)
        if not (KIT_PLACARD_Z[0] <= lo[2] and hi[2] <= KIT_PLACARD_Z[1]
                and np.linalg.norm((lo + hi)[:2] / 2 - axis_xy) < 0.45):
            placard = []
            break
    return kit_start, kit_end, placard


def relocate_kit_full(clip: Clip, overlay: dict, dest_xy: list[float], yaw_deg: float,
                      expected_axis: list[float]) -> set[int]:
    """Move the kit tower (including its vertical stack cable & placard) rigidly and update metadata."""
    tower, = overlay["kitTowers"]
    axis = np.r_[tower["axis"], 0.0]
    destination = np.r_[dest_xy, 0.0]
    if not np.allclose(axis[:2], expected_axis, atol=0.002):
        raise ValueError(f"{clip.key}: unexpected stock tower at {axis[:2]}")
    kit_start, kit_end, placard = find_kit_block(clip, axis[:2])
    rot = Rotation.from_euler("z", yaw_deg, degrees=True) if yaw_deg else None
    moved = set(range(kit_start, kit_end)) | set(placard)
    for i in sorted(moved):
        rigid_record(clip, i, axis, destination, rot)
    for o in clip.raw["objects"]:
        if TOWER_TWIN_RE.fullmatch(o["name"]):
            rigid_object(clip, o, axis, destination, rot)
    tower["axis"] = [round(float(dest_xy[0]), 4), round(float(dest_xy[1]), 4)]
    if yaw_deg:
        steps = int(round(yaw_deg / 90.0)) % 4
        ring = ["+x", "+y", "-x", "-y"]
        tower["window"] = ring[(ring.index(tower["window"]) + steps) % 4]
    return moved


def mirror_side_assembly(clip: Clip, overlay: dict, expected_axis: list[float], yaw_deg: float) -> None:
    """Move a side-tower + drive assembly from user's left (+X) to user's right (-X).

    The kit tower moves rigidly (translation + optional 180° Z rotation) so weight numerals stay
    readable; all asymmetric non-kit drive/pulley/cable/brace/restraint parts mirror cleanly across X=0.
    Symmetric chassis parts and locked grips are left untouched.
    """
    dest = [-expected_axis[0], expected_axis[1]]
    moved = relocate_kit_full(clip, overlay, dest, yaw_deg, expected_axis)

    # Identify asymmetric non-kit WGM records (skipping center seat-stem pin/holes within |x| < 0.08).
    boxes = [clip.rec_box0(i) for i in range(len(clip.spans))]
    mats = [clip.rec(i)[2] for i in range(len(clip.spans))]
    to_mirror = []
    for i in range(len(clip.spans)):
        if i in moved:
            continue
        lo, hi = boxes[i]
        if abs(lo[0] + hi[0]) < 0.005 or max(abs(lo[0]), abs(hi[0])) < 0.08:
            continue
        has_twin = False
        for j in range(len(clip.spans)):
            if j == i or j in moved or mats[j] != mats[i]:
                continue
            lo2, hi2 = boxes[j]
            if (abs(lo[0] + hi2[0]) < 0.005 and abs(hi[0] + lo2[0]) < 0.005
                    and np.allclose(lo[1:], lo2[1:], atol=0.005)
                    and np.allclose(hi[1:], hi2[1:], atol=0.005)):
                has_twin = True
                break
        if not has_twin:
            to_mirror.append(i)

    pid_cache: dict[int, int] = {}
    for i in to_mirror:
        mirror_x_record(clip, i, pid_cache)

    # Mirror matching asymmetric non-covered JSON objects so JSON and WGM stay in sync.
    covered = set(overlay.get("covered", {}).keys())
    objs = clip.raw["objects"]
    obj_boxes = [clip.obj_box(o) for o in objs]
    for i, o in enumerate(objs):
        if str(i) in covered:
            continue
        lo, hi = obj_boxes[i]
        if abs(lo[0] + hi[0]) < 0.005 or max(abs(lo[0]), abs(hi[0])) < 0.08:
            continue
        has_twin = False
        for j, o2 in enumerate(objs):
            if j == i or str(j) in covered:
                continue
            lo2, hi2 = obj_boxes[j]
            if (abs(lo[0] + hi2[0]) < 0.005 and abs(hi[0] + lo2[0]) < 0.005
                    and np.allclose(lo[1:], lo2[1:], atol=0.005)
                    and np.allclose(hi[1:], hi2[1:], atol=0.005)):
                has_twin = True
                break
        if not has_twin:
            mirror_x_object(o)


def leg_extension(clip: Clip, overlay: dict) -> None:
    # DRAX Welliv Pro Leg Extension: tower on user's right (-X), selector window facing seat (+X).
    mirror_side_assembly(clip, overlay, [0.90, 0.42], yaw_deg=180.0)


def seated_leg_curl(clip: Clip, overlay: dict) -> None:
    # DRAX Welliv Seated Leg Curl: tower on user's right (-X); keep pin facing (-Y) per PIN_FACING_FINAL hold.
    mirror_side_assembly(clip, overlay, [0.78, 0.42], yaw_deg=0.0)


FIXES = {
    "leg_extension": leg_extension,
    "seated_leg_curl": seated_leg_curl,
}


def apply(view: Path, only: list[str] | None = None) -> None:
    view = Path(view)
    manifest_file = view / "data/wgm_manifest.json"
    manifest = json.loads(manifest_file.read_text())
    catalog = Catalog(view / "data/parts.bin")
    for key in (only or FIXES):
        overlay = manifest["machineOverlays"][key]
        if overlay.get("referenceFitP3b"):
            continue
        clip = Clip(view, key, catalog)
        FIXES[key](clip, overlay)
        clip.save()
        overlay["referenceFitP3b"] = True
        print(key, flush=True)
    catalog.save()
    manifest_file.write_text(json.dumps(manifest, separators=(",", ":")))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("view", type=Path)
    parser.add_argument("--only", nargs="+", choices=list(FIXES))
    args = parser.parse_args()
    apply(args.view, args.only)
