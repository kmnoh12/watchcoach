"""Seat heights matched to the seated body (2026-12-01, docs/CLASH_PROPOSALS_20261201.md section B1).

The body sat the same 25-37 mm (incline curls 47 mm) inside these seats in every frame: the seat was mounted too high
for the clip, so the seat assembly (pad, board, mounts, rail or the telescoping inner post) steps down and the fixed
post under it is cut back by the same amount. The nordic curl ankle rollers sat 62-64 mm inside the ankles: rollers
and axle go up 70 mm and the roller post grows with them. Human clips are untouched.

Each entry: drop (m, positive = down), `move` = (JSON-name regex list, world boxes) whose static records / JSON objects
move as one piece, `trim` = world boxes whose static records / JSON objects (fixed posts) have their top end cut back
(or grown, for a negative drop). Boxes are frame-0 world boxes (metres) that wholly contain the parts they select.
Applied by fit_app3d_clash_fixes.py (manifest["seatDrops"] records what was done, so a stage is never moved twice).
"""
import re

import numpy as np

SEAT_DROPS = {
    # adjustable / flat benches: pad, pad board, two mounts and the seat rail; the support post under them
    "flat_bench_press": dict(drop=.030, move=([], [((-.16, -.44, .295), (.16, -.14, .445))]),
                             trim=[((-.045, -.315, .095), (.045, -.225, .325))]),
    "incline_dumbbell_bench_press": dict(drop=.040, move=([], [((-.16, -.44, .295), (.16, -.14, .445))]),
                                         trim=[((-.045, -.315, .095), (.045, -.225, .325))]),
    "incline_barbell_bench_press": dict(drop=.040, move=([], [((-.16, -.44, .295), (.16, -.14, .445))]),
                                        trim=[((-.045, -.315, .095), (.045, -.225, .325))]),
    "smith_incline_bench_press": dict(drop=.040, move=([], [((-.16, -.44, .33), (.16, -.14, .445))]),
                                      trim=[((-.038, -.308, .08), (.038, -.232, .35))]),
    # seated cable rows (one bench): pad; both bench legs
    "seated_cable_row~m=fix3": dict(drop=.038, move=([], [((-.19, -.33, .345), (.19, .045, .455))]),
                                    trim=[((-.055, -.335, .075), (.055, .055, .395))]),
    "seated_cable_row_neutral15": dict(drop=.038, move=([], [((-.19, -.33, .345), (.19, .045, .455))]),
                                       trim=[((-.055, -.335, .075), (.055, .055, .395))]),
    # lat pulldown stations (style reference): only the pad (cushion, board) and the inner seat post
    "lat_pulldown~m=behind_neck": dict(drop=.040, move=([], [((-.205, -.865, .355), (.205, -.455, .465))]),
                                       trim=[((-.065, -.725, .045), (.065, -.595, .375))]),
    **{f"lat_pulldown~g={g}": dict(drop=.025, move=([], [((-.205, -.865, .355), (.205, -.455, .465))]),
                                   trim=[((-.065, -.725, .045), (.065, -.595, .375))])
       for g in ("lat", "mag", "neutral", "rope", "straight")},
    # the D-handle clip sits higher in the seat (13 mm at most): the same seat, set 10 mm lower
    "lat_pulldown~g=d": dict(drop=.010, move=([], [((-.205, -.865, .355), (.205, -.455, .465))]),
                             trim=[((-.065, -.725, .045), (.065, -.595, .375))]),
    # seated calf: seat plate, pad and the leg caps; both seat legs
    "seated_calf": dict(drop=.030, move=([], [((-.275, .165, .44), (.275, .575, .56))]),
                        trim=[((-.27, .35, .05), (-.21, .41, .475)), ((.21, .35, .05), (.27, .41, .475))]),
    "wide_pulldown_machine": dict(drop=.035, move=([], [((-.185, -.13, .515), (.185, .24, .61))]),
                                  trim=[((-.042, -.002, .075), (.042, .082, .565))]),
    # dip machine: pad, board and the telescoping inner post (it slides in the outer post, which stays)
    "dip_machine": dict(drop=.030, move=([], [((-.205, -.195, .275), (.205, .225, .46))]), trim=[]),
    # dumbbell shoulder press bench: seat, mounts, rail; the seat post
    "arnold_press": dict(drop=.025, move=([], [((-.155, -.305, .325), (.155, .105, .47))]),
                         trim=[((-.03, -.13, .085), (.03, -.07, .355))]),
    "dumbbell_shoulder_press": dict(drop=.020, move=([], [((-.155, -.305, .325), (.155, .105, .47))]),
                                    trim=[((-.03, -.13, .085), (.03, -.07, .355))]),
    # incline curl bench: seat, mounts, rail by name (the back hinge sits inside the seat's box); the seat post
    "incline_curl": dict(drop=.053, move=([r"seat", r"seat_mount", r"seat_rail"], []),
                         trim=[((-.042, -.15, .085), (.042, -.066, .345))]),
    "incline_hammer_curl": dict(drop=.053, move=([r"seat", r"seat_mount", r"seat_rail"], []),
                                trim=[((-.042, -.15, .085), (.042, -.066, .345))]),
    # preacher machine: seat, its trim and board, mount plate, the seat slide and its hole marks; the socket stays
    "preacher_machine": dict(drop=.040, move=([r"seat_slide"], [((-.19, .075, .34), (.19, .445, .52))]), trim=[]),
    # nordic curl: rollers and axle up, the roller post grows
    "nordic_curl": dict(drop=-.070, move=([r"ankle_roller", r"ankle_axle"], []),
                        trim=[((-.045, .11, .06), (.045, .2, .395))]),
}


def _static_objs_in(c, lo, hi):
    """JSON objects wholly inside the box that do not move (some clips store a static object's matrix per frame)."""
    lo, hi = np.asarray(lo, float), np.asarray(hi, float)
    return [o for o in c.raw["objects"] if o.get("verts") and np.ptp(np.asarray(o["m"], float), 0).max() < 1e-7 and
            np.all(c.obj_box(o)[0] > lo) and np.all(c.obj_box(o)[1] < hi)]


def apply(c, key):
    """Move the seat assembly of clip `c` and cut its posts. Returns a list of what changed."""
    spec = SEAT_DROPS[key]
    d = np.array([0, 0, -spec["drop"]])
    names, boxes = spec["move"]
    recs, objs = set(), {}
    for pat in names:
        found = c.member(pat)
        assert found, f"{key}: nothing named {pat}"
        for o, rs, _ in found:
            objs[id(o)] = o
            recs.update(rs)
    for lo, hi in boxes:
        recs.update(c.static_in(lo, hi))
        for o in _static_objs_in(c, lo, hi):
            objs[id(o)] = o
    assert recs, f"{key}: no seat records"
    for k in sorted(recs):
        c.rec_shift(k, d)
    for o in objs.values():
        c.obj_shift(o, d)
    moved = ", ".join(sorted({re.sub(r"(\.\d+)$", "", o["name"]) for o in objs.values()}))
    done = [f"seat {len(recs)} records / {len(objs)} objects {d[2] * 1000:+.0f} mm z ({moved})"]
    for lo, hi in spec["trim"]:
        trecs = [k for k in c.static_in(lo, hi) if k not in recs]
        tobjs = [o for o in _static_objs_in(c, lo, hi) if id(o) not in objs]
        assert trecs, f"{key}: no post records in {lo} {hi}"
        for k in trecs:
            c.rec_trim(k, 2, 1, spec["drop"])
        for o in tobjs:
            c.obj_trim(o, 2, 1, spec["drop"])
        done.append(f"post {len(trecs)} records / {len(tobjs)} objects top {d[2] * 1000:+.0f} mm "
                    f"({', '.join(o['name'] for o in tobjs)})")
    return done


# 3D pad/backrest/bench shifts (2026-12-02, docs/CLASH_PROPOSALS_20261201.md B1-B3).
# Each entry: shift=(dx, dy, dz) in metres, move=(regex list, world boxes),
# optional trim=[(box, axis, end, delta), ...], optional reaim=[(box, axis, end, vec), ...].
PAD_SHIFTS = {
    "flat_bench_press": dict(
        shift=(0.0, 0.0, -0.020),
        move=([], [((-0.145, -0.145, 0.290), (0.145, 0.640, 0.450))]),
        trim=[(((-0.045, 0.435, 0.095), (0.045, 0.525, 0.325)), 2, 1, 0.020)],
    ),
    "incline_dumbbell_bench_press": dict(
        shift=(0.0, 0.0, -0.025),
        move=([], [((-0.145, -0.140, 0.355), (0.145, 0.575, 0.850))]),
        trim=[(((-0.045, 0.435, 0.095), (0.045, 0.525, 0.720)), 2, 1, 0.025)],
        reaim=[(((-0.035, 0.120, 0.105), (0.035, 0.520, 0.735)), 2, 1, (0.0, 0.0, -0.025))],
    ),
    "incline_barbell_bench_press": dict(
        shift=(0.0, 0.0, -0.027),
        move=([], [((-0.145, -0.140, 0.355), (0.145, 0.575, 0.850))]),
        trim=[(((-0.045, 0.435, 0.095), (0.045, 0.525, 0.720)), 2, 1, 0.027)],
        reaim=[(((-0.035, 0.120, 0.105), (0.035, 0.520, 0.735)), 2, 1, (0.0, 0.0, -0.027))],
    ),
    "smith_incline_bench_press": dict(
        shift=(0.0, 0.0, -0.025),
        move=([], [((-0.145, -0.140, 0.375), (0.145, 0.560, 0.855))]),
        trim=[(((-0.036, 0.445, 0.080), (0.036, 0.515, 0.710)), 2, 1, 0.025)],
        reaim=[(((-0.030, 0.095, 0.070), (0.030, 0.505, 0.700)), 2, 1, (0.0, 0.0, -0.025))],
    ),
    "decline_barbell_bench_press": dict(
        shift=(0.0, 0.0, -0.025),
        move=([r"back_pad_mount", r"back_pad_rail"], [((-0.140, -0.445, 0.104), (0.140, 0.590, 0.510))]),
        trim=[(((-0.045, -0.315, 0.095), (0.045, -0.225, 0.325)), 2, 1, 0.025)],
    ),
    "arnold_press": dict(
        shift=(0.0, 0.068, 0.0),
        move=([r"back", r"back_mount", r"back_rail"], []),
        reaim=[(((-0.035, 0.065, 0.085), (0.035, 0.575, 0.870)), 2, 1, (0.0, 0.068, 0.0))],
    ),
    "dumbbell_shoulder_press": dict(
        shift=(0.0, 0.069, 0.0),
        move=([r"back", r"back_mount", r"back_rail"], []),
        reaim=[(((-0.035, 0.065, 0.085), (0.035, 0.575, 0.870)), 2, 1, (0.0, 0.069, 0.0))],
    ),
    "hip_thrust_barbell": dict(
        shift=(0.0, 0.125, 0.0),
        move=([], [((-0.500, -0.100, -0.005), (0.500, 0.460, 0.460))]),
    ),
    "hip_adductor": dict(
        shift=(0.0, 0.0, -0.046),
        move=([r"seat"], [((-0.195, -0.185, 0.428), (0.195, 0.265, 0.525))]),
    ),
    # Batch 4 complex pad/bench geometry fixes (paired with pose fixes where needed).
    "incline_curl": [
        dict(
            shift=(0.0, 0.012, -0.010),
            move=([r"back", r"back_mount", r"back_rail"], []),
            reaim=[
                (((-0.035, 0.380, 0.110), (0.035, 0.470, 0.725)), 2, 1, (0.0, 0.012, -0.010)),
                (((-0.025, -0.012, 0.400), (0.025, 0.172, 0.485)), 1, 1, (0.0, 0.012, -0.010)),
            ],
        ),
        dict(
            shift=(0.0, 0.0, 0.0),
            move=([r"back"], []),
            self_trim=[(0, 1, 0.016), (0, -1, 0.016)],
        ),
    ],
    "single_arm_dumbbell_bench_press": dict(
        shift=(0.0, 0.0, -0.022),
        move=([], [((-0.145, -0.145, 0.290), (0.145, 0.640, 0.450))]),
        trim=[(((-0.045, 0.435, 0.095), (0.045, 0.525, 0.325)), 2, 1, 0.022)],
    ),
    "rdf_incline": dict(
        shift=(0.0, 0.0, -0.115),
        move=([r"seat", r"seat_mount", r"seat_rail"], []),
        trim=[(((-0.030, -0.120, 0.085), (0.030, -0.060, 0.348)), 2, 1, 0.115)],
    ),
    "nordic_curl": dict(
        shift=(0.0, 0.0, -0.032),
        move=([], [((-0.265, -0.560, 0.175), (0.265, 0.075, 0.275))]),
    ),
    "decline_sit_up": dict(
        shift=(0.0, 0.0, -0.036),
        move=([r"rounded_decline_back", r"pad_pan", r"board_spine", r"board_pivot", r"angle_pin"], []),
        trim=[
            (((-0.042, -0.460, 0.085), (0.042, -0.210, 0.660)), 2, 1, 0.036),
            (((-0.035, 0.575, 0.075), (0.035, 0.695, 0.265)), 2, 1, 0.036),
        ],
    ),
    "single_arm_cable_seated_row": [
        dict(
            shift=(0.0, 0.0, -0.022),
            move=([r"bench_spine"], [((-0.190, -1.425, 0.355), (0.190, -0.740, 0.450))]),
            trim=[
                (((-0.045, -1.425, 0.040), (0.045, -1.335, 0.330)), 2, 1, 0.022),
                (((-0.045, -1.025, 0.040), (0.045, -0.935, 0.330)), 2, 1, 0.022),
            ],
            reaim=[(((-0.045, -0.670, 0.030), (0.045, 0.070, 0.355)), 1, -1, (0.0, 0.0, -0.022))],
        ),
        dict(
            shift=(0.0, 0.0, 0.0),
            move=([], [((-0.190, -1.425, 0.330), (0.190, -0.740, 0.425))]),
            self_trim=[(1, 1, 0.205)],
        ),
    ],
    "seated_leg_curl": [
        dict(
            shift=(0.0, 0.020, 0.0),
            move=([r"back"], [((-0.155, 0.220, 0.745), (0.155, 0.565, 1.595))]),
        ),
        dict(
            shift=(0.0, 0.0, -0.020),
            move=([r"seat"], []),
            self_trim=[(1, -1, 0.110)],
            trim=[(((-0.045, -0.005, 0.135), (0.045, 0.085, 0.650)), 2, 1, 0.020)],
        ),
        dict(
            shift=(0.0, 0.0, 0.0),
            move=([r"knee_axle"], []),
            self_trim=[(0, 1, 0.620)],
        ),
    ],
    "hyperextension": [
        dict(
            shift=(0.0, 0.0, -0.011),
            move=([r"hip_pad", r"hip_pad_wrap", r"pad_arm", r"pad_bracket", r"pad_crossbar", r"locking_pin"], []),
        ),
        dict(
            shift=(0.0, 0.0, 0.0),
            move=([r"hip_pad", r"hip_pad_wrap"], []),
            self_trim=[((0.0, -0.7071, 0.7071), 1, 0.085)],
        ),
    ],
}


def apply_pad_shift(c, key):
    """Apply one or more 3D pad/backrest/bench shifts, trims, and support re-aims."""
    specs = PAD_SHIFTS[key]
    if isinstance(specs, dict):
        specs = [specs]
    done = []
    for spec in specs:
        d = np.asarray(spec["shift"], float)
        names, boxes = spec["move"]
        recs, objs = set(), {}
        for pat in names:
            found = c.member(pat)
            assert found, f"{key}: nothing named {pat}"
            for o, rs, _ in found:
                objs[id(o)] = o
                recs.update(rs)
        for lo, hi in boxes:
            recs.update(c.static_in(lo, hi))
            for o in _static_objs_in(c, lo, hi):
                objs[id(o)] = o
        assert recs, f"{key}: no pad records"
        if np.any(d != 0.0):
            for k in sorted(recs):
                c.rec_shift(k, d)
            for o in objs.values():
                c.obj_shift(o, d)
            moved = ", ".join(sorted({re.sub(r"(\.\d+)$", "", o["name"]) for o in objs.values()}))
            done.append(f"pad {len(recs)} records / {len(objs)} objects shift {np.round(d * 1000, 1).tolist()} mm ({moved})")
        for axis, end, delta in spec.get("self_trim", []):
            for k in sorted(recs):
                c.rec_trim(k, axis, end, delta)
            for o in objs.values():
                c.obj_trim(o, axis, end, delta)
            done.append(f"self_trim {len(recs)} records / {len(objs)} objects axis={axis} end={end} -{delta * 1000:.0f} mm")
        for (lo, hi), axis, end, delta in spec.get("trim", []):
            trecs = [k for k in c.static_in(lo, hi) if k not in recs]
            tobjs = [o for o in _static_objs_in(c, lo, hi) if id(o) not in objs]
            assert trecs, f"{key}: no trim records in {lo} {hi}"
            for k in trecs:
                c.rec_trim(k, axis, end, delta)
            for o in tobjs:
                c.obj_trim(o, axis, end, delta)
            done.append(f"trim {len(trecs)} records / {len(tobjs)} objects ({', '.join(o['name'] for o in tobjs)})")
        for (lo, hi), axis, end, vec in spec.get("reaim", []):
            rrecs = [k for k in c.static_in(lo, hi) if k not in recs]
            robjs = [o for o in _static_objs_in(c, lo, hi) if id(o) not in objs]
            assert rrecs, f"{key}: no reaim records in {lo} {hi}"
            for k in rrecs:
                c.rec_reaim(k, axis, end, vec)
            for o in robjs:
                c.obj_reaim(o, axis, end, vec)
            done.append(f"reaim {len(rrecs)} records / {len(robjs)} objects ({', '.join(o['name'] for o in robjs)})")
    return done
