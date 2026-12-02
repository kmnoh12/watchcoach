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
from fit_app3d_deviations_p2 import aim_segment, object_named, put_static_mesh, rigid_object, rigid_record, world_vertices  # noqa: E402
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


def aim_member(clip: Clip, rec_indices: list[int], new_a: list[float], new_b: list[float],
               obj: dict | None = None, z_range: tuple[float, float] | None = None) -> None:
    """Re-aim straight static WGM record(s) (and optional JSON object) between new_a and new_b."""
    na, nb = np.asarray(new_a, float), np.asarray(new_b, float)

    def remap(v: np.ndarray) -> np.ndarray:
        centre = (v.min(0) + v.max(0)) / 2
        u = np.linalg.svd(v - centre, full_matrices=False)[2][0]
        proj = (v - centre) @ u
        a, b = centre + u * proj.min(), centre + u * proj.max()
        # Match end order to minimize flip (keep old_a -> new_a consistent by Y then X)
        if np.linalg.norm(a - na) + np.linalg.norm(b - nb) > np.linalg.norm(b - na) + np.linalg.norm(a - nb):
            a, b = b, a
        out = aim_segment(v, a, b, na, nb)
        if z_range is not None:
            z0, z1 = out[:, 2].min(), out[:, 2].max()
            if z1 - z0 > 1e-6:
                out[:, 2] = z_range[0] + (out[:, 2] - z0) * ((z_range[1] - z_range[0]) / (z1 - z0))
        return out

    for idx in rec_indices:
        put_static_mesh(clip, idx, remap(world_vertices(clip, idx)))
    if obj is not None:
        m = np.array(obj["m"][0], float).reshape(4, 4)
        local = np.array(obj["verts"], float).reshape(-1, 3)
        w = remap(local @ m[:3, :3] + m[3, :3])
        obj["verts"] = np.round((w - m[3, :3]) @ np.linalg.inv(m[:3, :3]), 7).ravel().tolist()


def hip_front_tower(clip: Clip, overlay: dict) -> None:
    """Move Welliv Pro hip adduction/abduction tower from right-front [-0.80, -0.82] to front-center [0.0, -0.82].

    Window stays +Y (toward the seated user), matching PIN_FACING_FINAL.md and REFERENCES.md.
    """
    tower, = overlay["kitTowers"]
    old_axis = np.array(tower["axis"], float)
    if not np.allclose(old_axis, [-0.80, -0.82], atol=0.002) or tower["window"] != "+y":
        raise ValueError(f"{clip.key}: unexpected hip tower layout {tower}")
    dx = np.array([0.80, 0.0, 0.0])

    kit_start, kit_end, placard = find_kit_block(clip, old_axis)
    # Include the kit's 10 low-entry sheaves/axles + 4 stack cable runs right after socket (+97..+107)
    extra_end = kit_end
    while extra_end < len(clip.spans):
        lo, hi = clip.rec_box0(extra_end)
        if hi[0] < -0.45 and hi[1] < -0.40:
            extra_end += 1
        else:
            break
    if extra_end - kit_start < 100:
        raise ValueError(f"{clip.key}: expected low-entry kit sheaves/cables after kit block")

    # Locate special re-aimed links before shifting anything
    cable_obj = object_named(clip, "cable.002")
    cable_recs = clip.records_like(*clip.obj_box(cable_obj), tol=0.02)
    tie_obj = object_named(clip, "tower_tie")
    tie_recs = [i for i in range(len(clip.spans))
                if clip.rec(i)[3] == 1 and clip.rec_box0(i)[0][0] < -0.70 and clip.rec_box0(i)[1][1] > 0.30]
    tie2_obj = object_named(clip, "tower_tie2")
    tie2_recs = [i for i in range(len(clip.spans))
                 if clip.rec(i)[3] == 1
                 and abs(clip.rec_box0(i)[0][0] - (-0.76)) < 0.06
                 and abs(clip.rec_box0(i)[1][0] - (-0.46)) < 0.06
                 and abs((clip.rec_box0(i)[0][1] + clip.rec_box0(i)[1][1]) / 2 - (-0.60)) < 0.04]
    if not cable_recs or len(tie_recs) != 1 or len(tie2_recs) != 1:
        raise ValueError(f"{clip.key}: unexpected link matches cable={cable_recs} tie={tie_recs} tie2={tie2_recs}")
    special = set(cable_recs) | set(tie_recs) | set(tie2_recs)

    # Shift kit block + sheaves/cables + placard rigidly by +0.80 in X
    shifted = set(range(kit_start, extra_end)) | set(placard)
    # Also shift pulley.001, pulley_hub.001, and old tower shell parts (cap/base/uprights/cheeks/rubber_foot.005)
    for i in range(len(clip.spans)):
        if i in shifted or i in special:
            continue
        if clip.rec(i)[3] != 1:
            continue
        lo, hi = clip.rec_box0(i)
        cx = (lo[0] + hi[0]) / 2
        if cx < -0.46 and hi[1] < -0.40:
            shifted.add(i)
    for i in sorted(shifted):
        clip.rec_shift(i, dx)

    # Move any orphaned end-cap on the old diagonal tower_tie (hip_adductor R203 near x=-0.26, y=0.40, z<0.10)
    for i in range(len(clip.spans)):
        if i in shifted or i in special or clip.rec(i)[3] != 1:
            continue
        lo, hi = clip.rec_box0(i)
        if -0.32 < lo[0] and hi[0] < -0.20 and 0.35 < lo[1] and hi[1] < 0.45 and hi[2] < 0.11:
            c = (lo + hi) / 2
            clip.rec_shift(i, np.array([0.0 - c[0], 0.52 - c[1], 0.032 - c[2]]))

    # Shift matching JSON objects (plate twins, selector_pin, pulley.001/hub, old tower shell parts)
    for o in clip.raw["objects"]:
        nm = o["name"]
        if (TOWER_TWIN_RE.fullmatch(nm)
                or nm in ("pulley.001", "pulley_hub.001", "rubber_foot.005")
                or nm.startswith(("tower_base", "tower_cap", "tower_cheek", "tower_upright"))):
            rigid_object(clip, o, np.r_[old_axis, 0.0], np.r_[0.0, old_axis[1], 0.0], None)

    # Re-aim cable.002 along X=0 from pulley.002 [0, -0.10, 0.20] to pulley.001 [0, -0.48, 0.30]
    aim_member(clip, cable_recs, [0.0, -0.10, 0.20], [0.0, -0.48, 0.30], obj=cable_obj)
    # Re-aim tower_tie into a central floor spine along X=0 (kept below footplate z_min=0.060)
    aim_member(clip, tie_recs, [0.0, 0.55, 0.032], [0.0, -0.62, 0.032], obj=tie_obj, z_range=(0.012, 0.052))
    # Re-aim tower_tie2 across the front between left/right crossfeet and the centered tower plinth
    aim_member(clip, tie2_recs, [-0.42, -0.60, 0.032], [0.42, -0.60, 0.032], obj=tie2_obj, z_range=(0.014, 0.052))

    tower["axis"] = [0.0, round(float(old_axis[1]), 4)]


def flat_bench_incline(clip: Clip, overlay: dict) -> None:
    """Incline the flat_machine_bench_press back pad assembly 5 deg (head +Y higher) per IL-HBP spec.

    Pivots rigidly about (0, 0.27, 0.489) so the tilted pad clears the posed supine torso/head in every
    frame (zero body clash) and leaves the press arms and grips completely untouched.
    """
    pivot = np.array([0.0, 0.27, 0.489])
    rot = Rotation.from_euler("x", 5.0, degrees=True)

    # Identify back pad assembly WGM records: back cushion/stitch/board/welt/backing (y in [-0.21, 0.62], z in [0.39, 0.50])
    # plus back_mount, back_mount.001, back_rail (z in [0.31, 0.41], y in [-0.18, 0.59]).
    back_recs = []
    for i in range(len(clip.spans)):
        if clip.rec(i)[3] != 1:
            continue
        lo, hi = clip.rec_box0(i)
        if lo[0] > -0.16 and hi[0] < 0.16 and lo[1] > -0.21 and hi[1] < 0.62 and lo[2] > 0.30 and hi[2] < 0.50:
            back_recs.append(i)
    if len(back_recs) < 5:
        raise ValueError(f"{clip.key}: unexpected back pad record count {len(back_recs)}")
    for i in back_recs:
        rigid_record(clip, i, pivot, pivot, rot)

    for nm in ("back", "back_mount", "back_mount.001", "back_rail"):
        rigid_object(clip, object_named(clip, nm), pivot, pivot, rot)

    # Adjust the two back pad uprights (pad_upright.002 near y=-0.08, pad_upright.003 near y=+0.49)
    # vertically so their tops stay seated inside the tilted back_rail.
    rail_lo, rail_hi = clip.obj_box(object_named(clip, "back_rail"))
    tan5 = np.tan(np.radians(5.0))
    for nm, y_nom in (("pad_upright.002", -0.08), ("pad_upright.003", 0.49)):
        obj = object_named(clip, nm)
        recs = clip.records_like(*clip.obj_box(obj), tol=0.015)
        if len(recs) != 1:
            raise ValueError(f"{clip.key}: expected 1 record for {nm}, got {recs}")
        # Original rail center z=0.354, top of upright z=0.337 (17 mm below rail center).
        dz = (y_nom - pivot[1]) * tan5
        target_top = 0.337 + dz
        lo, hi = clip.rec_box0(recs[0])
        delta = hi[2] - target_top  # positive trims down, negative extends up
        clip.rec_trim(recs[0], 2, 1, delta)
        clip.obj_trim(obj, 2, 1, delta)


FIXES = {
    "leg_extension": leg_extension,
    "seated_leg_curl": seated_leg_curl,
    "hip_adductor": hip_front_tower,
    "hip_abductor": hip_front_tower,
    "chest_press_variants~m=flat_bench": flat_bench_incline,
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
