"""One dual pec deck, built around the two immutable V5 motion caches.

The gantry has short floating bearing carriages because even the two sampled
shoulder axes translate. A radial carriage, a drop sleeve and a swivel take up
the remainder of the non-circular hand path. All metalwork is rigid and both
modes use the same meshes, fixed frame, two-use pad and +X stack.
"""
from __future__ import annotations

import argparse
import json
from pathlib import Path

import numpy as np
from scipy.spatial.transform import Rotation

from app3d_tower_kit import (
    COAT, MAT_FRAME, MAT_RUBBER, TowerBundle, block_row, pin_stack_tower,
    place_tower, row, segment_row, socket_top,
)
from build_v5_hand_viewer_copy import DIGITS, decode, grip_objects, handles
from fit_app3d_kit_finish import FINISH
from fit_app3d_kit_towers import BED, DEPTH, PITCH, ROWS, WIDTH
from part_catalog import make_chamfered_box, make_revolved_profile

PEC_KEYS = ("pec_deck~m=fly", "pec_deck~m=reverse")
AXIS = (0., .779, 0.)
WINDOW, HEIGHT, LIFT_ROWS = "+x", 1.82, 8
PIVOT_X = .159
BRIDGE_Z, BOOM_Z, CAM_Z, CAM_RADIUS = 1.770, 1.684, 1.833, .106
GRIP_RADIUS, GRIP_HALF, GRIP_NECK = .0215, .061, .021
# Upperarm bone heads of the rest rig used by build_v5_hand_viewer_copy.py, in viewer coordinates.
SHOULDER_X, SHOULDER_Y, SHOULDER_Z = .15523198247, -.05000001937, 1.37999975681
IDENTITY = [0, 0, 0, 1]


def read(path):
    return json.loads(path.read_text(encoding="utf-8"))


def linear(times, src, values):
    """Viewer-style linear interpolation, preserving trailing dimensions."""
    values = np.asarray(values)
    if len(values) == 1:
        return np.broadcast_to(values, (len(times), *values.shape[1:]))
    j = np.clip(np.searchsorted(src, times), 1, len(src) - 1)
    t = np.clip((times - src[j - 1]) / (src[j] - src[j - 1]), 0., 1.)
    t = t.reshape((-1,) + (1,) * (values.ndim - 1))
    return values[j - 1] * (1 - t) + values[j] * t


def weight(base, mask):
    return np.sum(mask[np.asarray(base["joints"])] * np.asarray(base["weights"]), axis=1)


def shoulder_track(base, body, side):
    """Recover the shoulder head from the fully weighted upper-arm vertices."""
    mask = weight(base, np.array([n == f"upperarm_{side}" for n in base["bone_names"]])) > .999
    rest, posed = np.asarray(base["rest"]).reshape(-1, 3)[mask], body[:, mask]
    r0, p0 = rest.mean(0), posed.mean(1)
    a, _, bt = np.linalg.svd(np.einsum("vi,fvj->fij", rest - r0, posed - p0[:, None]))
    a[:, :, -1] *= np.linalg.det(a @ bt)[:, None]
    head = np.array([SHOULDER_X if side == "l" else -SHOULDER_X, SHOULDER_Y, SHOULDER_Z])
    return (head - r0) @ (a @ bt) + p0


def grip_samples(base, side):
    """Sparse barycentric skin samples; include facet interiors, not only vertices."""
    names = base["bone_names"]
    tris = np.asarray(base["triangles"]).reshape(-1, 3)
    digits = {d: weight(base, np.array([n.startswith(d + "_") and n.endswith("_" + side) for n in names])) > .01
              for d in DIGITS}
    hand = weight(base, np.array([n == f"hand_{side}" or n.endswith("_" + side) and
                                  n.split("_")[0] in DIGITS for n in names])) > .01
    f = tris[np.all(hand[tris], axis=1)]
    facets = np.concatenate([f, f[:, [0, 0, 1]], f[:, [0, 0, 2]], f[:, [1, 1, 2]]])
    # Face centres and edge midpoints (repeated first index in the latter).
    coeff = np.broadcast_to([1/3, 1/3, 1/3], facets.shape).copy()
    coeff[len(f):] = [0., .5, .5]
    ids = np.flatnonzero(hand)

    def points(body):
        return np.concatenate([body[..., ids, :], (body[..., facets, :] * coeff[..., None]).sum(-2)], axis=-2)

    pads = {}
    for d, mask in digits.items():
        tips = weight(base, np.array([n == f"{d}_03_{side}" for n in names])) > .88
        pads[d] = (np.r_[mask[ids], np.all(mask[facets], axis=1)], tips[ids])
    return points, pads, len(ids)


def grip_distance(points, center, axis):
    d = points - center
    z = d @ axis
    radial = np.linalg.norm(d - z[:, None] * axis, axis=1) - GRIP_RADIUS
    axial = np.abs(z) - GRIP_HALF
    return np.minimum(np.maximum(radial, axial), 0.) + np.hypot(radial.clip(0), axial.clip(0))


def grip_track(raw, report, times, acts, side, reverse):
    """Use the converter's fitted contact axis, not the previous machine's arm joint."""
    name = report["grips"][side]["part"]
    _, source, axis, *_ = next(h for h in handles(grip_objects(raw["objects"]), acts, times) if h[0] == name)
    # The converter fits digits at the human keys, and the viewer linearly
    # interpolates them. Follow the same chords between those keys.
    centers = linear(times, acts, source)
    u = linear(times, acts, axis)
    if reverse:
        # Direction toward the supporting (outside) end of the reverse handle.
        u *= np.sign(centers[0, 0] * u[0, 0])
        centers += (.0278 + .0005 * np.clip(1 - times / .125, 0, 1))[:, None] * u
    else:
        u *= np.sign(u[0, 2])
        centers[:, 2] = .957
    u /= np.linalg.norm(u, axis=1)[:, None]
    return centers, u


def box(name, lo, hi, role="frame", at=(0, 0, 0), rot=IDENTITY):
    v, t = make_chamfered_box(np.asarray(lo), np.asarray(hi))
    color, mat = FINISH[role]
    return row(name, v, t, color, mat, False, at, rot)


def cyl(name, radius, half, at, rot=IDENTITY, role="chrome"):
    v, t = make_revolved_profile([(radius, -half), (radius, half)], 32, axis=2)
    color, mat = FINISH[role]
    return row(name, v, t, color, mat, True, at, rot)


def sleeve(name, length, half, wall, at, rot=IDENTITY):
    """A fixed-size square tube with an actual bore for its sliding insert."""
    xy = np.array([[-1, -1], [1, -1], [1, 1], [-1, 1]])
    v = np.vstack([np.c_[xy * w, np.full(4, z)] for w in (half, half - wall) for z in (-length/2, length/2)])
    t = []
    for a, b in ((0, 4), (4, 12), (12, 8), (8, 0)):
        for i in range(4):
            j = (i + 1) % 4
            t.extend(((a+i, a+j, b+j), (a+i, b+j, b+i)))
    return row(name, v, t, COAT, MAT_FRAME, False, at, rot)


def cushion(name, sections, seat=False):
    """One closed pad loft. Seat profile in Y/Z, back/chest profile in Z/-Y."""
    verts, tris = [], []
    for along, w, top, bottom in sections:
        b = min(.012, w / 4, (top - bottom) / 4)
        if not seat and 1.088 <= along <= 1.117:
            b = .021
        loop = [(-w, top-b), (-w+b, top), (w-b, top), (w, top-b),
                (w, bottom+b), (w-b, bottom), (-w+b, bottom), (-w, bottom+b)]
        verts.extend([(x, along, h) if seat else (x, -h, along) for x, h in loop])
        k = len(verts) - 8
        if k:
            for i in range(8):
                j = (i + 1) % 8
                tris.extend([(k+i, k+i-8, k+j-8), (k+i, k+j-8, k+j)])
    for i in range(1, 7):
        tris.extend([(0, i, i+1), (k, k+i+1, k+i)])
    # Both profile coordinate systems above are right handed. Orient the solid.
    v, t = np.asarray(verts), np.asarray(tris)
    a, b, c = v[t].transpose(1, 0, 2)
    if np.einsum("ij,ij->", a, np.cross(b, c)) < 0:
        t = t[:, ::-1]
    color, mat = FINISH["pad"]
    return row(name, v, t, color, mat, False, [0, 0, 0], IDENTITY)


def frame():
    """The actual common frame. It is not re-fitted or translated per mode."""
    rows = [
        box("base_spine", [-.038, -.64, .020], [.038, AXIS[1], .081]),
        box("front_crossfoot", [-.321, -.588, .013], [.321, -.528, .058]),
        box("tower_crossfoot", [-.335, .887, .014], [.335, .953, .071]),
        box("seat_post", [-.036, -.393, .066], [.036, -.325, .365]),
        box("seat_post_inner", [-.021, -.380, .337], [.021, -.338, .457], "chrome"),
        box("seat_pan", [-.108, -.434, .438], [.108, -.226, .452], "hardware"),
        cyl("seat_pin", .016, .014, [.044, -.359, .322], Rotation.from_euler("y", 90, degrees=True).as_quat(), "accent"),
        cushion("seat_pad", [(-.535,.102,.474,.450), (-.521,.133,.489,.439), (-.449,.150,.503,.441),
                             (-.389,.151,.520,.445), (-.375,.151,.521,.445), (-.353,.151,.505,.446),
                             (-.329,.151,.499,.445), (-.306,.150,.492,.441), (-.271,.145,.481,.438),
                             (-.218,.137,.476,.431), (-.171,.129,.467,.426), (-.155,.112,.457,.435)], seat=True),
        box("torso_post", [-.033, -.005, .074], [.033, .063, 1.204]),
        box("torso_backer", [-.085, -.055, .732], [.085, .019, 1.128], "hardware"),
        box("torso_post_tie", [-.029, .026, 1.166], [.029, .574, 1.218]),
        # Broad sternum support in reverse; its raised, tapered crown meets the
        # fly lifter's upper back without obstructing the reverse lifter's shoulders.
        cushion("torso_pad", [(.710,.078,.078,.035), (.730,.096,.113,.029), (.800,.100,.130,.027),
                              (.898,.100,.112,.027), (.921,.098,.109,.028), (.955,.097,.110,.028),
                              (1.039,.093,.113,.029), (1.055,.087,.114,.030), (1.072,.071,.127,.032),
                              (1.088,.056,.143,.035), (1.095,.044,.152,.036), (1.107,.034,.1595,.037), (1.117,.041,.156,.039),
                              (1.132,.039,.161,.049), (1.138,.034,.161,.061)]),
        box("overhead_cross", [-.238, -.329, BRIDGE_Z-.026], [.238, -.299, BRIDGE_Z+.026]),
        box("bridge_tower_yoke", [-.214, .538, 1.742], [.214, .564, 1.802]),
        box("sheave_bracket", [-.074,.550,1.787], [.074,.683,1.815], "hardware"),
    ]
    for sign in (-1, 1):
        tag = "neg" if sign < 0 else "pos"
        for y in (-.556, .92):
            rows.append(block_row(f"foot_{tag}", [sign*.30-.042, y-.047, 0.], [sign*.30+.042, y+.047, .028],
                                  FINISH["rubber"][0], MAT_RUBBER))
        p = sign * PIVOT_X
        rows += [
            box(f"bridge_rail_{tag}", [p-.030, -.161, BRIDGE_Z-.027], [p+.030, .554, BRIDGE_Z+.027]),
            box(f"guide_end_{tag}", [p-.078,-.173,BRIDGE_Z-.026], [p+.078,-.142,BRIDGE_Z+.026]),
            cyl(f"return_idler_{tag}", .037, .015, [sign*.055,.646,CAM_Z], role="rubber"),
            cyl(f"return_axle_{tag}", .014, .017, [sign*.055,.646,1.815]),
        ]
        for dx in (-.061, .061):
            rows.append(box(f"pivot_guide_{tag}", [p+dx-.010,-.311,BRIDGE_Z-.013],
                            [p+dx+.010,-.157,BRIDGE_Z+.013], "chrome"))
    # Two cam lines meet above the shell; the centre cable drops onto the load socket.
    crown = np.array([0., AXIS[1]-.042, HEIGHT+.041])
    rows.append(cyl("load_sheave", .042, .017, crown, Rotation.from_euler("y", 90, degrees=True).as_quat(), "rubber"))
    for s in (-1, 1):
        x = s*.028
        rows.append(box("load_sheave_cheek", [x-.007,crown[1]-.018,HEIGHT-.023],
                        [x+.007,crown[1]+.018,crown[2]+.014], "hardware"))
    rows.append(box("load_sheave_mount", [-.041,.680,HEIGHT-.031], [.041,crown[1]+.020,HEIGHT-.009], "hardware"))
    for s in (-1, 1):
        rows.append(segment_row("crown_cable", [s*.055, .646, CAM_Z], [0., crown[1], crown[2]+.039],
                                .0044, FINISH["rubber"][0]))
    wrap = crown + .042 * np.column_stack([np.zeros(10), np.sin(np.linspace(0, np.pi/2, 10)),
                                           np.cos(np.linspace(0, np.pi/2, 10))])
    for a, b in zip(wrap, wrap[1:]):
        rows.append(segment_row("crown_wrap", a, b, .0044, FINISH["rubber"][0]))
    return rows, wrap[-1]


def arm(center, axis, shoulder, sign):
    """Identical physical arm per side/mode; rigid carriers translate within bores."""
    pivot = np.c_[shoulder[:, :2], np.full(len(shoulder), BOOM_Z)]
    # Chrome neck beyond the grip end is also the swivel's hinge centre.
    neck_at = center + (GRIP_HALF + GRIP_NECK) * axis
    across = neck_at[:, :2] - pivot[:, :2]
    ang = np.unwrap(np.arctan2(across[:, 1], across[:, 0]))
    rot = Rotation.from_euler("z", ang)
    q = rot.as_quat()
    aimed = (rot * Rotation.from_euler("y", 90, degrees=True)).as_quat()
    grip_q = Rotation.align_vectors  # local +Z points toward the supporting end
    gq = np.array([grip_q([a], [[0, 0, 1]])[0].as_quat() for a in axis])
    cam = pivot + [0, 0, CAM_Z - BOOM_Z]
    at_z = lambda z: np.c_[neck_at[:, :2], np.broadcast_to(z, len(ang))]
    spin = lambda xyz: pivot + rot.apply(xyz)
    # The stationary frame guides the fore/aft traveller. Its cross slide
    # allows the few mm of lateral compliance without tilting the vertical shaft.
    bearing = pivot + [0, 0, BRIDGE_Z - BOOM_Z]
    runner = bearing.copy()
    runner[:, 0] = sign*PIVOT_X
    idler = np.array([sign*.055, .646, CAM_Z])
    delta = idler - cam
    tangent = np.arctan2(delta[:, 1], delta[:, 0]) - sign*np.arccos(CAM_RADIUS / np.linalg.norm(delta, axis=1))
    cam_exit = cam + CAM_RADIUS*np.c_[np.cos(tangent), np.sin(tangent), np.zeros(len(tangent))]
    rows = [
        box("pivot_carriage", [-.072,-.025,-.018], [.072,.025,.022], "hardware", runner),
        box("pivot_cross_slide", [-.049,-.023,-.010], [.049,.023,.015], "chrome", bearing + [0,0,-.019]),
        cyl("pivot_housing", .044, .029, bearing + [0,0,-.027], role="hardware"),
        cyl("pivot_shaft", .022, .088, pivot + [0,0,.080]),
        cyl("cam_disc", CAM_RADIUS, .015, cam, q, "hardware"),
        segment_row("cam_cable", cam_exit, idler, .0044, FINISH["rubber"][0]),
        cyl("rom_pin", .011, .019, spin([.067,0,CAM_Z-BOOM_Z-.014]), q, "accent"),
        cyl("arm_hub", .041, .044, pivot, q, "hardware"),
        sleeve("arm_outer_boom", .467, .027, .005, spin([.2685,0,0]), aimed),
        box("arm_radial_slider", [-.138,-.020,-.020], [.138,.020,.020], "chrome",
            at_z(BOOM_Z) - rot.apply([.130,0,0]), q),
        box("arm_elbow", [-.032,-.031,-.032], [.032,.031,.032], "hardware", at_z(BOOM_Z), q),
        sleeve("arm_drop_sleeve", .431, .025, .005, at_z(1.4505), q),
        box("arm_drop_slider", [-.018,-.018,0.], [.018,.018,.277], "chrome", neck_at, q),
        cyl("handle_swivel", .023, .017, neck_at, q, "hardware"),
        cyl("handle_neck", .012, .018, center + (GRIP_HALF+.007)*axis, gq),
        cyl("grip", GRIP_RADIUS, GRIP_HALF, center, gq, "rubber"),
    ]
    tag = "neg" if sign < 0 else "pos"
    for r in rows:
        r["name"] += "_" + tag
    return rows, ang


def rebuild(view):
    bundle = TowerBundle(view)
    base = read(view / "human_v5/base.json")
    hand_report = read(view / "hand_fit_report.json")
    kit, _ = pin_stack_tower(WIDTH, DEPTH, HEIGHT, PITCH, BED, ROWS - LIFT_ROWS, LIFT_ROWS)
    fixed, crown = frame()
    for key in PEC_KEYS:
        raw = read(bundle.data / f"{key}.json")
        times = np.asarray(raw["acts"])
        acts, body = decode((view / "human_v5" / f"{key}.bin").read_bytes())
        posed = linear(times, acts, body)
        arms, angles = {}, []
        reverse = key.endswith("=reverse")
        for side in "lr":
            center, axis = grip_track(raw, hand_report[key], times, acts, side, reverse)
            shoulder = shoulder_track(base, posed, side)
            sign = int(np.sign(center[0, 0]))
            assert sign == int(np.sign(shoulder[0, 0])) and sign not in arms, f"{key}: ambiguous {side} arm side"
            arms[sign], ang = arm(center, axis, shoulder, sign)
            angles.append(abs(ang - ang[0]))
        lift = np.zeros((len(times), 3))
        lift[:, 2] = np.rint(1e4 * CAM_RADIUS * np.mean(angles, axis=0)) / 1e4
        tower, twins = place_tower(kit, AXIS, WINDOW, lift)
        tower.append(segment_row("stack_cable", crown, socket_top(tower), .0048, FINISH["rubber"][0]))
        # The former clip's geometry and overlay targets do not belong to this machine.
        # Keep the JSON load twins only; visible hardware is the WGM machine above.
        legacy = bundle.manifest.get("machineOverlays", {}).get(key, {})
        all_rows = tower + fixed + arms[-1] + arms[1]
        raw["faces"] = sum(len(r["tris"]) // 3 for r in all_rows)
        if key in bundle.manifest.get("plateOverlays", {}):
            bundle.manifest["plateOverlays"].pop(key)
        wgm = bundle.data / f"{key}.wgm"
        if wgm.exists() and not legacy:
            from app3d_tower_kit import record_spans
            legacy = {"count": len(record_spans(wgm.read_bytes()))}
        bundle.replace(key, raw, set(range(len(raw["objects"]))), set(range(legacy.get("count", 0))),
                       all_rows, twins, [dict(axis=list(AXIS[:2]), window=WINDOW, before=WINDOW, facing=WINDOW,
                                               height=HEIGHT, lift_rows=LIFT_ROWS)])
        overlay = bundle.manifest["machineOverlays"][key]
        overlay["pecDeckParts"] = [r["name"] for r in all_rows]
        overlay.pop("kitFinish", None)
        overlay.pop("pinDetails", None)
    bundle.save()


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("view", type=Path)
    rebuild(parser.parse_args().view)
