"""Pose corrections for the three lower-body dumbbell clips, before WGM assembly.

All transforms are applied to the posed new hand and the named rigid assembly;
never move a weight head independently or change the lower-body motion.
"""

import numpy as np
from scipy.spatial.transform import Rotation

PAIRED = (
    "dumbbell_end",
    "dumbbell_end.001",
    "dumbbell_handle",
    "dumbbell_head",
    "dumbbell_head.001",
)
OTHER = (
    "dumbbell_end.002",
    "dumbbell_end.003",
    "dumbbell_handle.001",
    "dumbbell_head.002",
    "dumbbell_head.003",
)
HAMMER_L = ("handle", "dumbbell_head", "dumbbell_head.001")
HAMMER_R = ("handle.001", "dumbbell_head.002", "dumbbell_head.003")
SINGLE_ROW_R = (
    "contoured_chrome_grip",
    "neck",
    "neck.001",
    "rubber_hex_head",
    "rubber_hex_head.001",
)
FARMERS_L = SINGLE_ROW_R
FARMERS_R = (
    "contoured_chrome_grip.001",
    "neck.002",
    "neck.003",
    "rubber_hex_head.002",
    "rubber_hex_head.003",
)
DRC_L = (
    "drc_end",
    "drc_end.001",
    "drc_handle",
    "drc_hex_head",
    "drc_hex_head.001",
)
DRC_R = (
    "drc_end.002",
    "drc_end.003",
    "drc_handle.001",
    "drc_hex_head.002",
    "drc_hex_head.003",
)
STANDING_HAMMER = {
    "hammer_curl",
    "alternating_hammer_curl",
    "single_arm_hammer_curl",
}
STANDING_DUMBBELL_CLASH = {
    "dumbbell_curl",
    "single_arm_dumbbell_curl",
    "alternating_dumbbell_curl",
    "zottman_curl",
    "dumbbell_reverse_curl",
    "dumbbell_front_raise",
    "dumbbell_shrug",
    "farmers_carry",
    "bulgarian_split_squat",
    "upright_row_dumbbell",
}
BARBELL_THIGH_CLASH = {
    "barbell_biceps_curl",
    "ez_biceps_curl",
    "reverse_curl",
    "conventional_deadlift",
    "rack_pull",
    "romanian_deadlift_barbell",
    "barbell_shrug",
}
BARBELL_HEAD_CLASH = {
    "smith_shoulder_press",
    "push_press",
    "bradford_press",
    "thruster",
}
SINGLE_BENCH_L = (
    "dumbbell_handle",
    "dumbbell_head",
    "dumbbell_head.001",
    "dumbbell_hub",
    "dumbbell_hub.001",
)
LOWER_LEG_BONES = ("calf_l", "foot_l", "ball_l", "calf_r", "foot_r", "ball_r")
PAD_POSE_CLASH = {
    "incline_curl",
    "single_arm_dumbbell_bench_press",
    "nordic_curl",
    "decline_sit_up",
}
CLIPS = {
    "curtsy_lunge",
    "dumbbell_squat",
    "lateral_lunge",
    "incline_hammer_curl",
    "single_arm_chest_supported_dumbbell_row",
    *STANDING_HAMMER,
    *STANDING_DUMBBELL_CLASH,
    *BARBELL_THIGH_CLASH,
    *BARBELL_HEAD_CLASH,
    *PAD_POSE_CLASH,
}


def normalize(a):
    return a / np.linalg.norm(a, axis=-1, keepdims=True)


def ease(t):
    u = np.clip(t, 0, 1)
    return u * u * (3 - 2 * u)


def arm(tr, skin, side, q, t):
    from build_v5_hand_viewer_copy import rigid

    upper, lower, hand = (b + "_" + side for b in ("upperarm", "lowerarm", "hand"))
    ui, li = (tr.names.index(n) for n in (upper, lower))
    pure = tr.u[:, ui] > 0.999
    ur, ut = rigid(tr.n[pure], skin[:, pure])
    shoulder = tr.heads[upper] @ ur + ut
    elbow = tr.heads[lower] @ q[lower] + t[lower]
    wrist = tr.heads[hand] @ q[hand] + t[hand]
    fingers = [
        j
        for j, n in enumerate(tr.names)
        if n.endswith("_" + side)
        and n.split("_")[0] in ("hand", "thumb", "index", "middle", "ring", "pinky")
    ]
    return shoulder, elbow, wrist, (tr.u[:, ui], tr.u[:, li], tr.u[:, fingers].sum(1))


def swing(points, origin, rotation, target):
    return (points - origin[:, None]) @ rotation.transpose(0, 2, 1) + target[:, None]


def swing_segment(a, b):
    a, b = normalize(a), normalize(b)
    return Rotation.from_quat(
        np.column_stack((np.cross(a, b), 1 + (a * b).sum(1)))
    ).as_matrix()


def reach(shoulder, elbow, wrist, target):
    """Two rigid links, preserving lengths and the original elbow bend plane."""
    upper, lower = elbow - shoulder, wrist - elbow
    aim = normalize(target - shoulder)
    pole = normalize(upper - (upper * aim).sum(1)[:, None] * aim)
    d = np.linalg.norm(target - shoulder, axis=1)
    l2 = (upper * upper).sum(1)
    axial = (d * d + l2 - (lower * lower).sum(1)) / (2 * d)
    radius2 = l2 - axial * axial
    if np.any(radius2 <= 0):
        raise ValueError("goblet support is beyond arm reach")
    joint = shoulder + aim * axial[:, None] + pole * np.sqrt(radius2)[:, None]
    return (
        joint,
        swing_segment(upper, joint - shoulder),
        swing_segment(lower, target - joint),
    )


def _correct_incline_hammer_curl(machine, acts, tr, skin, grips):
    """Restore left-right arm symmetry and open both shoulders slightly clear of seat and thighs."""
    from scipy.spatial import cKDTree
    from build_v5_hand_viewer_copy import rigid

    objects = {o["name"]: o for o in machine["objects"]}
    needed = set(HAMMER_L + HAMMER_R)
    if (
        not needed <= set(objects)
        or not np.array_equal(acts, machine["acts"])
        or any(len(objects[n]["m"]) != len(acts) for n in needed)
    ):
        raise ValueError("incline_hammer_curl: unexpected dumbbell assembly or key times")
    if {s: g["part"] for s, g in grips.items()} != {"l": HAMMER_L[0], "r": HAMMER_R[0]}:
        raise ValueError("incline_hammer_curl: expected both fitted hands")

    def arm_weight(side):
        cols = [
            j
            for j, n in enumerate(tr.names)
            if n.endswith("_" + side)
            and n.split("_")[0]
            in ("upperarm", "lowerarm", "hand", "thumb", "index", "middle", "ring", "pinky")
        ]
        return tr.u[:, cols].sum(1)

    wl, wr = arm_weight("l"), arm_weight("r")
    l_ids = np.flatnonzero(wl > 0)
    dists, r_match = cKDTree(tr.n).query(tr.n[l_ids] * np.array([-1.0, 1.0, 1.0]))
    if dists.max() > 1e-4:
        raise ValueError(f"incline_hammer_curl: asymmetric rest arm ({dists.max():.6f})")

    # The legacy source clip shifted both hammer handles by -34 mm in X, pulling the left arm
    # inward through the bench seat and thigh while leaving the right arm's motion clean.
    alpha = wl[l_ids][None, :, None]
    skin[:, l_ids] = (
        skin[:, l_ids] * (1.0 - alpha)
        + (skin[:, r_match] * np.array([-1.0, 1.0, 1.0])) * alpha
    )
    mirror_x = np.diag([-1.0, 1.0, 1.0])
    for l_name, r_name in zip(HAMMER_L, HAMMER_R):
        mats = np.asarray(objects[r_name]["m"], float).reshape(-1, 4, 4)
        mirrored = mats.copy()
        mirrored[:, 3, :3] *= np.array([-1.0, 1.0, 1.0])
        mirrored[:, :3, :3] = mirror_x @ mats[:, :3, :3] @ mirror_x
        objects[l_name]["m"] = mirrored.reshape(-1, 16).tolist()
    grips["l"]["pad_mm"] = {k: list(v) for k, v in grips["r"]["pad_mm"].items()}

    # Open both arms symmetrically around the shoulders (3 deg abduction, 1.5 deg external
    # rotation) so both dumbbells clear the seat and outer thighs throughout the curl.
    sym = skin.copy()
    for side, group, weight, sign in (
        ("l", HAMMER_L, wl, 1),
        ("r", HAMMER_R, wr, -1),
    ):
        upper = "upperarm_" + side
        pure = tr.u[:, tr.names.index(upper)] > 0.999
        ur, ut = rigid(tr.n[pure], sym[:, pure])
        shoulder = tr.heads[upper] @ ur + ut
        rot = Rotation.from_euler("yz", [-sign * 3.0, sign * 1.5], degrees=True).as_matrix()
        skin += (
            (sym - shoulder[:, None]) @ rot.T + shoulder[:, None] - sym
        ) * weight[None, :, None]
        for name in group:
            mats = np.asarray(objects[name]["m"], float).reshape(-1, 4, 4)
            mats[:, 3, :3] = (mats[:, 3, :3] - shoulder) @ rot.T + shoulder
            mats[:, :3, :3] = mats[:, :3, :3] @ rot.T
            objects[name]["m"] = mats.reshape(-1, 16).tolist()

    if not np.isfinite(skin).all() or not all(
        np.isfinite(objects[n]["m"]).all() for n in needed
    ):
        raise ValueError("incline_hammer_curl: non-finite corrected pose")
    return {}


def _correct_single_arm_row(machine, acts, tr, skin):
    """Open the pulling right arm and dumbbell 5 deg around the bench axis clear of the ribs."""
    from build_v5_hand_viewer_copy import rigid

    objects = {o["name"]: o for o in machine["objects"]}
    needed = set(SINGLE_ROW_R)
    if (
        not needed <= set(objects)
        or not np.array_equal(acts, machine["acts"])
        or any(len(objects[n]["m"]) != len(acts) for n in needed)
    ):
        raise ValueError("single_arm_chest_supported_dumbbell_row: unexpected dumbbell assembly")

    cols = [
        j
        for j, n in enumerate(tr.names)
        if n.endswith("_r")
        and n.split("_")[0]
        in ("upperarm", "lowerarm", "hand", "thumb", "index", "middle", "ring", "pinky")
    ]
    weight = tr.u[:, cols].sum(1)
    pure = tr.u[:, tr.names.index("upperarm_r")] > 0.999
    ur, ut = rigid(tr.n[pure], skin[:, pure])
    shoulder = tr.heads["upperarm_r"] @ ur + ut
    axis = np.array([0.0, 1.0, 1.0]) / np.sqrt(2.0)
    rot = Rotation.from_rotvec(axis * np.deg2rad(5.0)).as_matrix()
    before = skin.copy()
    skin += (
        (before - shoulder[:, None]) @ rot.T + shoulder[:, None] - before
    ) * weight[None, :, None]
    for name in SINGLE_ROW_R:
        mats = np.asarray(objects[name]["m"], float).reshape(-1, 4, 4)
        mats[:, 3, :3] = (mats[:, 3, :3] - shoulder) @ rot.T + shoulder
        mats[:, :3, :3] = mats[:, :3, :3] @ rot.T
        objects[name]["m"] = mats.reshape(-1, 16).tolist()

    if not np.isfinite(skin).all() or not all(
        np.isfinite(objects[n]["m"]).all() for n in needed
    ):
        raise ValueError("single_arm_chest_supported_dumbbell_row: non-finite corrected pose")
    return {}


def _correct_standing_hammer_curl(key, machine, acts, tr, skin, q, t, grips):
    """Abduct the shoulder 3 deg in the arm-down zone so rear dumbbell heads clear the thighs.

    Blends smoothly to 0 deg over the middle of the lift so the upper half of the curl is
    unchanged. Each rotated arm and its dumbbell share the same rigid transform around the
    shoulder, preserving elbow flexion and the fitted finger-to-handle contact exactly.
    """
    objects = {o["name"]: o for o in machine["objects"]}
    if set(objects) != set(PAIRED + OTHER) or not np.array_equal(acts, machine["acts"]):
        raise ValueError(f"{key}: unexpected dumbbell assembly or key times")
    if any(len(objects[n]["m"]) != len(acts) for n in PAIRED):
        raise ValueError(f"{key}: expected moving left dumbbell")
    other_len = len(acts) if key == "hammer_curl" else 1
    if any(len(objects[n]["m"]) != other_len for n in OTHER):
        raise ValueError(f"{key}: unexpected right dumbbell frame count")
    if {s: g["part"] for s, g in grips.items()} != {"l": PAIRED[2], "r": OTHER[2]}:
        raise ValueError(f"{key}: expected both fitted hands")

    # Curl progress u: 0 at arm-down, 1 at top of curl.
    u = 1.0 - np.abs(2.0 * acts - 1.0) if key == "alternating_hammer_curl" else acts
    # Flat 3.0 deg through the thigh-clearance zone (u <= 0.26, C1 at u=0), smoothstep to 0 by u=0.56.
    deg = 3.0 * (1.0 - ease((u - 0.26) / 0.30))

    # hammer_curl curls both arms; alternating_hammer_curl mirrors left<->right at t=0.5 in
    # index.html (ALT_MIRROR), so its resting right arm gets the matching frame-0 angle to keep
    # the mirror seam seamless and clear of the thigh; single_arm leaves the resting right arm alone.
    side_specs = [("l", PAIRED, 1, deg)]
    if key == "hammer_curl":
        side_specs.append(("r", OTHER, -1, deg))
    elif key == "alternating_hammer_curl":
        side_specs.append(("r", OTHER, -1, np.full_like(deg, deg[0])))

    before = skin.copy()
    for side, group, sign, d_arr in side_specs:
        shoulder, _, _, weights = arm(tr, before, side, q, t)
        rot = Rotation.from_euler("y", -sign * d_arr, degrees=True).as_matrix()
        skin += (swing(before, shoulder, rot, shoulder) - before) * sum(weights)[
            None, :, None
        ]
        for name in group:
            mats = np.asarray(objects[name]["m"], float).reshape(-1, 4, 4)
            r = rot[:1] if len(mats) == 1 else rot
            s = shoulder[:1] if len(mats) == 1 else shoulder
            mats[:, 3, :3] = (r @ (mats[:, 3, :3] - s)[:, :, None])[:, :, 0] + s
            mats[:, :3, :3] = mats[:, :3, :3] @ r.transpose(0, 2, 1)
            objects[name]["m"] = mats.reshape(-1, 16).tolist()

    if not np.isfinite(skin).all() or not all(
        np.isfinite(o["m"]).all() for o in objects.values()
    ):
        raise ValueError(f"{key}: non-finite corrected pose")
    return {}


def _correct_standing_dumbbell_clash(key, machine, acts, tr, skin, q, t, grips):
    """Rigidly rotate each shoulder (arm + held dumbbell) clear of thighs and torso.

    Every arm and its rigid dumbbell assembly share the exact same shoulder-centered
    rotation per frame, preserving elbow flexion and fitted finger-to-handle contact.
    """
    objects = {o["name"]: o for o in machine["objects"]}
    if key == "dumbbell_reverse_curl":
        grp_l, grp_r = DRC_L, DRC_R
    elif key == "farmers_carry":
        grp_l, grp_r = FARMERS_L, FARMERS_R
    else:
        grp_l, grp_r = PAIRED, OTHER
    needed = set(grp_l + grp_r)
    if not needed <= set(objects) or not np.array_equal(acts, machine["acts"]):
        raise ValueError(f"{key}: unexpected dumbbell assembly or key times")

    n = len(acts)
    zeros = np.zeros(n, float)
    u_alt = 1.0 - np.abs(2.0 * acts - 1.0)

    if key == "dumbbell_curl":
        abd = 9.5 * (1.0 - ease((acts - 0.22) / 0.35))
        ext = 3.5 * ease((acts - 0.55) / 0.35)
        specs = [("l", grp_l, 1, zeros, abd, ext), ("r", grp_r, -1, zeros, abd, ext)]
    elif key == "single_arm_dumbbell_curl":
        abd = 9.5 * (1.0 - ease((acts - 0.22) / 0.35))
        ext = 3.5 * ease((acts - 0.55) / 0.35)
        specs = [
            ("l", grp_l, 1, zeros, abd, ext),
            ("r", grp_r, -1, zeros, np.full(n, 9.5), zeros),
        ]
    elif key == "alternating_dumbbell_curl":
        abd = 9.5 * (1.0 - ease((u_alt - 0.22) / 0.35))
        ext = 3.5 * ease((u_alt - 0.55) / 0.35)
        specs = [
            ("l", grp_l, 1, zeros, abd, ext),
            ("r", grp_r, -1, zeros, np.full(n, abd[0]), zeros),
        ]
    elif key == "zottman_curl":
        abd = 10.5 * (1.0 - ease((u_alt - 0.22) / 0.35))
        top = ease((u_alt - 0.55) / 0.35)
        specs = [
            ("l", grp_l, 1, 9.0 * top, abd, 12.0 * top),
            ("r", grp_r, -1, 9.0 * top, abd, 12.0 * top),
        ]
    elif key == "dumbbell_reverse_curl":
        abd = 9.5 * (1.0 - ease((acts - 0.22) / 0.35))
        specs = [("l", grp_l, 1, zeros, abd, zeros), ("r", grp_r, -1, zeros, abd, zeros)]
    elif key == "dumbbell_front_raise":
        abd = 9.0 * (1.0 - ease((acts - 0.20) / 0.30))
        specs = [("l", grp_l, 1, zeros, abd, zeros), ("r", grp_r, -1, zeros, abd, zeros)]
    elif key == "dumbbell_shrug":
        abd = np.full(n, 6.5)
        specs = [("l", grp_l, 1, zeros, abd, zeros), ("r", grp_r, -1, zeros, abd, zeros)]
    elif key == "farmers_carry":
        abd = np.full(n, 6.0)
        specs = [("l", grp_l, 1, zeros, abd, zeros), ("r", grp_r, -1, zeros, abd, zeros)]
    elif key == "bulgarian_split_squat":
        abd_l = 3.5 + 7.0 * ease((acts - 0.05) / 0.80)
        abd_r = np.full(n, 2.5)
        specs = [("l", grp_l, 1, zeros, abd_l, zeros), ("r", grp_r, -1, zeros, abd_r, zeros)]
    elif key == "upright_row_dumbbell":
        flex = 4.0 + 7.0 * acts
        specs = [("l", grp_l, 1, flex, zeros, zeros), ("r", grp_r, -1, flex, zeros, zeros)]
    else:
        raise ValueError(f"{key}: unhandled standing dumbbell clash")

    before = skin.copy()
    for side, group, sign, flex_deg, abd_deg, ext_deg in specs:
        shoulder, _, _, weights = arm(tr, before, side, q, t)
        angles = np.column_stack((-flex_deg, -sign * abd_deg, sign * ext_deg))
        rot = Rotation.from_euler("xyz", angles, degrees=True).as_matrix()
        skin += (swing(before, shoulder, rot, shoulder) - before) * sum(weights)[
            None, :, None
        ]
        for name in group:
            mats = np.asarray(objects[name]["m"], float).reshape(-1, 4, 4)
            r = rot[:1] if len(mats) == 1 else rot
            s = shoulder[:1] if len(mats) == 1 else shoulder
            mats[:, 3, :3] = (r @ (mats[:, 3, :3] - s)[:, :, None])[:, :, 0] + s
            mats[:, :3, :3] = mats[:, :3, :3] @ r.transpose(0, 2, 1)
            objects[name]["m"] = mats.reshape(-1, 16).tolist()

    if not np.isfinite(skin).all() or not all(
        np.isfinite(o["m"]).all() for o in objects.values()
    ):
        raise ValueError(f"{key}: non-finite corrected pose")
    return {}


def _correct_barbell_thigh_clash(key, machine, acts, tr, skin, q, t):
    """Flex both shoulders forward with the held bar so barbell/EZ shafts clear the thighs.

    Both arms and every moving bar object share the same X-axis rotation around the
    midpoint of the shoulders, keeping both fitted grips locked to the shaft.
    """
    if not np.array_equal(acts, machine["acts"]):
        raise ValueError(f"{key}: unexpected key times")
    n = len(acts)
    if key == "barbell_biceps_curl":
        flex = 4.5 * (1.0 - ease((acts - 0.08) / 0.25))
    elif key == "ez_biceps_curl":
        flex = 7.5 * (1.0 - ease((acts - 0.12) / 0.28))
    elif key == "reverse_curl":
        flex = 8.5 * (1.0 - ease((acts - 0.12) / 0.28))
    elif key == "conventional_deadlift":
        flex = 3.0 * ease((acts - 0.65) / 0.25)
    elif key == "rack_pull":
        flex = 1.8 + 3.2 * ease((acts - 0.15) / 0.65)
    elif key == "romanian_deadlift_barbell":
        flex = 9.0 * (1.0 - ease((acts - 0.12) / 0.38))
    elif key == "barbell_shrug":
        flex = np.full(n, 14.5)
    else:
        raise ValueError(f"{key}: unhandled barbell thigh clash")

    before = skin.copy()
    sh_l, _, _, w_l = arm(tr, before, "l", q, t)
    sh_r, _, _, w_r = arm(tr, before, "r", q, t)
    pivot = 0.5 * (sh_l + sh_r)
    rot = Rotation.from_euler("x", -flex, degrees=True).as_matrix()
    w_both = sum(w_l) + sum(w_r)
    skin += (swing(before, pivot, rot, pivot) - before) * w_both[None, :, None]

    for obj in machine["objects"]:
        if len(obj["m"]) != n:
            continue
        mats = np.asarray(obj["m"], float).reshape(-1, 4, 4)
        mats[:, 3, :3] = (rot @ (mats[:, 3, :3] - pivot)[:, :, None])[:, :, 0] + pivot
        mats[:, :3, :3] = mats[:, :3, :3] @ rot.transpose(0, 2, 1)
        obj["m"] = mats.reshape(-1, 16).tolist()

    if not np.isfinite(skin).all() or not all(
        np.isfinite(o["m"]).all() for o in machine["objects"]
    ):
        raise ValueError(f"{key}: non-finite corrected pose")
    return {}


def _correct_barbell_head_clash(key, machine, acts, tr, skin, q, t):
    """Clear overhead/front-rack bars from face and neck via natural head tilt and/or bar IK.

    Head extension rotates neck_01+head weighted vertices backward around the neck_01 base.
    Bar forward arc translates the bar and both hands rigidly by the same offset while solving
    two-link arm IK (reach) so shoulders stay fixed and finger-to-shaft contact stays exact.
    """
    from build_v5_hand_viewer_copy import rigid

    if not np.array_equal(acts, machine["acts"]):
        raise ValueError(f"{key}: unexpected key times")
    n = len(acts)
    zeros = np.zeros(n, float)

    if key == "smith_shoulder_press":
        tilt = 15.0 * ease(acts / 0.07) * (1.0 - ease((acts - 0.41) / 0.18))
        bar_fwd = zeros
    elif key == "push_press":
        w = ease((acts - 0.16) / 0.12) * (1.0 - ease((acts - 0.52) / 0.16))
        tilt = 16.0 * w
        bar_fwd = 0.025 * w
    elif key == "bradford_press":
        w = 1.0 - ease((acts - 0.26) / 0.18)
        tilt = 16.0 * w
        bar_fwd = 0.030 * w
    elif key == "thruster":
        w_bar = 1.0 - ease((acts - 0.57) / 0.18)
        w_head = ease((acts - 0.40) / 0.10) * (1.0 - ease((acts - 0.57) / 0.15))
        tilt = 10.0 * w_head
        bar_fwd = 0.060 * w_bar
    else:
        raise ValueError(f"{key}: unhandled barbell head clash")

    before = skin.copy()
    if np.any(tilt != 0.0):
        hi = tr.names.index("head")
        ni = tr.names.index("neck_01")
        pure_head = tr.u[:, hi] > 0.99
        hr, ht = rigid(tr.n[pure_head], before[:, pure_head])
        neck_pivot = tr.heads["neck_01"] @ hr + ht
        rot_h = Rotation.from_euler("x", -tilt, degrees=True).as_matrix()
        w_hn = tr.u[:, ni] + tr.u[:, hi]
        skin += (swing(before, neck_pivot, rot_h, neck_pivot) - before) * w_hn[
            None, :, None
        ]

    if np.any(bar_fwd != 0.0):
        delta = np.zeros((n, 3), float)
        delta[:, 1] = -bar_fwd
        for side in ("l", "r"):
            shoulder, elbow, wrist, weights = arm(tr, before, side, q, t)
            target = wrist + delta
            joint, ru, rl = reach(shoulder, elbow, wrist, target)
            for posed, w in zip(
                (
                    swing(before, shoulder, ru, shoulder),
                    swing(before, elbow, rl, joint),
                    before + delta[:, None, :],
                ),
                weights,
            ):
                skin += (posed - before) * w[None, :, None]
        for obj in machine["objects"]:
            if len(obj["m"]) != n:
                continue
            mats = np.asarray(obj["m"], float).reshape(-1, 4, 4)
            mats[:, 3, :3] += delta
            obj["m"] = mats.reshape(-1, 16).tolist()

    if not np.isfinite(skin).all() or not all(
        np.isfinite(o["m"]).all() for o in machine["objects"]
    ):
        raise ValueError(f"{key}: non-finite corrected pose")
    return {}


def _correct_pad_pose_clash(key, machine, acts, tr, skin, q, t):
    """Minimal pose adjustments paired with pad/bench geometry fixes in fit_app3d_seats.py."""
    if not np.array_equal(acts, machine["acts"]):
        raise ValueError(f"{key}: unexpected key times")
    n = len(acts)
    objects = {o["name"]: o for o in machine["objects"]}
    before = skin.copy()

    if key == "incline_curl":
        needed = set(HAMMER_L + HAMMER_R)
        if not needed <= set(objects):
            raise ValueError("incline_curl: unexpected dumbbell assembly")
        u = ease((acts - 0.15) / 0.85)
        flex = 14.0 * u
        abd = 5.0 + 8.0 * u
        ext = np.full(n, 2.0)
        for side, group, sign in (("l", HAMMER_L, 1), ("r", HAMMER_R, -1)):
            shoulder, _, _, weights = arm(tr, before, side, q, t)
            angles = np.column_stack((-flex, -sign * abd, sign * ext))
            rot = Rotation.from_euler("xyz", angles, degrees=True).as_matrix()
            skin += (swing(before, shoulder, rot, shoulder) - before) * sum(weights)[
                None, :, None
            ]
            for name in group:
                mats = np.asarray(objects[name]["m"], float).reshape(-1, 4, 4)
                mats[:, 3, :3] = (rot @ (mats[:, 3, :3] - shoulder)[:, :, None])[:, :, 0] + shoulder
                mats[:, :3, :3] = mats[:, :3, :3] @ rot.transpose(0, 2, 1)
                objects[name]["m"] = mats.reshape(-1, 16).tolist()
    elif key == "single_arm_dumbbell_bench_press":
        needed = set(SINGLE_BENCH_L)
        if not needed <= set(objects):
            raise ValueError("single_arm_dumbbell_bench_press: unexpected dumbbell assembly")
        _, _, _, weights = arm(tr, before, "l", q, t)
        dz = 0.015 * (1.0 - ease(acts / 0.35))
        skin[:, :, 2] += dz[:, None] * sum(weights)[None, :]
        for name in SINGLE_BENCH_L:
            mats = np.asarray(objects[name]["m"], float).reshape(-1, 4, 4)
            mats[:, 3, 2] += dz
            objects[name]["m"] = mats.reshape(-1, 16).tolist()
    elif key == "nordic_curl":
        # Lift thigh+pelvis+upper body smoothly as knees dip during lowering; shins/feet stay locked under rollers.
        lower_cols = [tr.names.index(b) for b in LOWER_LEG_BONES if b in tr.names]
        w_above = np.clip(1.0 - tr.u[:, lower_cols].sum(1), 0.0, 1.0)
        dz = 0.025 * ease((acts - 0.25) / 0.75)
        skin[:, :, 2] += dz[:, None] * w_above[None, :]
    elif key == "decline_sit_up":
        # Lift pelvis+upper body+thighs smoothly along bench normal as torso curls up; shins/feet stay locked in rollers.
        lower_cols = [tr.names.index(b) for b in LOWER_LEG_BONES if b in tr.names]
        w_above = np.clip(1.0 - tr.u[:, lower_cols].sum(1), 0.0, 1.0)
        d = 0.036 * ease(acts / 0.85)
        normal = np.array([0.0, 0.39, 0.92])
        skin += (d[:, None] * normal[None, :])[:, None, :] * w_above[None, :, None]
    else:
        raise ValueError(f"{key}: unhandled pad pose clash")

    if not np.isfinite(skin).all() or not all(
        np.isfinite(o["m"]).all() for o in machine["objects"]
    ):
        raise ValueError(f"{key}: non-finite corrected pose")
    return {}


def correct(key, machine, acts, tr, skin, q, t, grips):
    """Mutate only the selected pose and equipment tracks. Return separate support metadata."""
    if key == "incline_hammer_curl":
        return _correct_incline_hammer_curl(machine, acts, tr, skin, grips)
    if key == "single_arm_chest_supported_dumbbell_row":
        return _correct_single_arm_row(machine, acts, tr, skin)
    if key in STANDING_HAMMER:
        return _correct_standing_hammer_curl(key, machine, acts, tr, skin, q, t, grips)
    if key in STANDING_DUMBBELL_CLASH:
        return _correct_standing_dumbbell_clash(key, machine, acts, tr, skin, q, t, grips)
    if key in BARBELL_THIGH_CLASH:
        return _correct_barbell_thigh_clash(key, machine, acts, tr, skin, q, t)
    if key in BARBELL_HEAD_CLASH:
        return _correct_barbell_head_clash(key, machine, acts, tr, skin, q, t)
    if key in PAD_POSE_CLASH:
        return _correct_pad_pose_clash(key, machine, acts, tr, skin, q, t)
    goblet = key == "lateral_lunge"
    objects = {o["name"]: o for o in machine["objects"]}
    if (
        set(objects) != set(PAIRED if goblet else PAIRED + OTHER)
        or not np.array_equal(acts, machine["acts"])
        or any(len(o["m"]) != len(acts) for o in objects.values())
    ):
        raise ValueError(f"{key}: unexpected dumbbell assembly or key times")
    if {s: g["part"] for s, g in grips.items()} != {
        "l": PAIRED[2],
        "r": PAIRED[2] if goblet else OTHER[2],
    }:
        raise ValueError(f"{key}: expected both fitted hands")
    before = skin.copy()
    support = {}
    if goblet:
        # At the first key the bell is upright. Keep a fixed rest grasp on
        # opposite sides of its shaft, just below the flat face of the upper head.
        def rest_points(name):
            o = objects[name]
            m = np.asarray(o["m"][0]).reshape(4, 4)
            return np.asarray(o["verts"]).reshape(-1, 3) @ m[:3, :3] + m[3, :3]

        shaft = rest_points(PAIRED[2])
        top = rest_points(PAIRED[3])
        bottom = rest_points(PAIRED[4])
        if (
            top[:, 2].min() <= shaft[:, 2].mean()
            or bottom[:, 2].max() >= shaft[:, 2].mean()
        ):
            raise ValueError("expected upright goblet rest frame")
        gm = np.asarray(objects[PAIRED[2]]["m"]).reshape(-1, 4, 4)
        rel = Rotation.from_matrix(gm[:, :3, :3].transpose(0, 2, 1))
        follow = (rel * rel[0].inv()).as_matrix()
        origin = gm[:, 3, :3].copy()
        # Lift the complete weight in its own frame; do not stretch the grip.
        lift = follow @ [0, 0, 0.050]
        for obj in objects.values():
            mats = np.asarray(obj["m"]).reshape(-1, 4, 4)
            mats[:, 3, :3] += lift
            obj["m"] = mats.reshape(-1, 16).tolist()
    for side, group, sign in [("l", PAIRED, 1), ("r", OTHER, -1)]:
        if key == "curtsy_lunge" and side == "r":
            continue  # Only the left bell crosses the trailing right thigh.
        shoulder, elbow, wrist, weights = arm(tr, before, side, q, t)
        if not goblet:
            deg = (
                7.5 * ease((acts - 0.50) / 0.48)
                if key == "curtsy_lunge"
                else 4 + 4 * ease((acts - 0.32) / 0.48)
            )
            rot = Rotation.from_euler("y", -sign * deg, degrees=True).as_matrix()
            skin += (swing(before, shoulder, rot, shoulder) - before) * sum(weights)[
                None, :, None
            ]
            for name in group:
                mats = np.asarray(objects[name]["m"]).reshape(-1, 4, 4)
                mats[:, 3, :3] = (rot @ (mats[:, 3, :3] - shoulder)[:, :, None])[
                    :, :, 0
                ] + shoulder
                mats[:, :3, :3] = mats[:, :3, :3] @ rot.transpose(0, 2, 1)
                objects[name]["m"] = mats.reshape(-1, 16).tolist()
            continue
        # Cup the rim instead of closing both hands through the same shaft.
        turn = Rotation.from_euler("y", sign * 46, degrees=True).as_matrix()
        palm = (before[0] - wrist[0]) @ turn.T + wrist[0]
        hand = weights[2] > 0.5
        offset = np.zeros(3)
        offset[0] = sign * (
            (sign * shaft[:, 0]).max() + 0.0008 - (sign * palm[hand, 0]).min()
        )
        # The finished head is recessed ~1.44 mm inside its flat source
        # envelope here. Seat each hand on that face, leaving packing tolerance.
        offset[2] = top[:, 2].min() + lift[0, 2] + 0.00125 - palm[hand, 2].max()

        def carry(rest):
            return (rest - origin[0]) @ follow.transpose(0, 2, 1) + origin[:, None]

        grasp = carry(palm + offset)
        target = carry(wrist[0, None] + offset)[:, 0]
        joint, ru, rl = reach(shoulder, elbow, wrist, target)
        for posed, w in zip(
            (
                swing(before, shoulder, ru, shoulder),
                swing(before, elbow, rl, joint),
                grasp,
            ),
            weights,
        ):
            skin += (posed - before) * w[None, :, None]
        support[side] = {"part": PAIRED[3], "contact": "underside"}
    if goblet:
        grips.clear()  # Shaft pad measurements were for the seed pose, not the final support grip.
    if not np.isfinite(skin).all() or not all(
        np.isfinite(o["m"]).all() for o in objects.values()
    ):
        raise ValueError(f"{key}: non-finite corrected pose")
    return support
