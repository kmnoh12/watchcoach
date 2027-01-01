"""Clips whose exercise was performed wrongly, corrected on the skeleton and on the machine together.

Each correction takes the clip's skeleton as read back and returns it corrected: bones keep their length, hands stay on
their handle, and any machine part that has to follow is moved in the clip's own records. What an exercise is stays.
"""
import numpy as np

from app3d_body_v7 import about, aim_leg, joint, leg_to, nrm, place_arm, rodrigues, swing


def play(P, acts, u):
    """body frames at clip positions u"""
    x = np.interp(np.clip(u, 0, 1), acts, np.arange(len(acts)))
    i = np.minimum(x.astype(int), len(P) - 2)
    f = (x - i)[:, None, None]
    return P[i] * (1 - f) + P[i + 1] * f


def end_early(k):
    """the same path, stopped at the share k of the old travel"""
    def fix(rig, c, acts, P, S, info):
        P = play(P, acts, k * acts)
        c.resample(k * c.acts)
        return (P, *rig.skeleton(P))
    return fix


def start_late(k):
    """the same path without its first share k"""
    def fix(rig, c, acts, P, S, info):
        P = play(P, acts, k + (1 - k) * acts)
        c.resample(k + (1 - k) * c.acts)
        return (P, *rig.skeleton(P))
    return fix


def snatch_past_knees(rig, c, acts, P, S, info):
    """the bar swings a little further out while it passes the knees, and the turnover elbow angle stays smooth"""
    out = lambda u: np.outer(np.exp(-((np.asarray(u, float) - SNATCH_KNEE) / .045) ** 2), [0, -.018, 0])
    for s in "lr":
        place_arm(rig, S, info, s, wrist=joint(rig, S, "hand_" + s) + out(acts))
        # Smooth the sudden elbow-pole flip during the snatch turnover (around frames 33-35) without moving the hands.
        sp, el, wr = (joint(rig, S, k + s) for k in ("upperarm_", "lowerarm_", "hand_"))
        ax = nrm(wr - sp)
        v = el - sp
        v = nrm(v - ax * (v * ax).sum(1)[:, None])
        # Build a continuous orthogonal frame along the shoulder-wrist axis and smooth the elbow azimuth.
        u = np.zeros_like(ax)
        u[0] = v[0]
        for f in range(1, len(ax)):
            prev = u[f - 1] - ax[f] * np.dot(u[f - 1], ax[f])
            u[f] = prev / max(np.linalg.norm(prev), 1e-8)
        w = np.cross(ax, u)
        ang = np.unwrap(np.arctan2((v * w).sum(1), (v * u).sum(1)))
        # Gaussian-smooth the elbow angle with sigma=3.5 frames, keeping start and end fixed.
        idx = np.arange(len(ang))
        ker = np.exp(-0.5 * ((idx[:, None] - idx[None, :]) / 3.5) ** 2)
        ker /= ker.sum(1, keepdims=True)
        smooth = ker @ ang
        fade = np.minimum(1.0, np.minimum(idx, len(ang) - 1 - idx) / 3.0)
        place_arm(rig, S, info, s, turn=(smooth - ang) * fade)
    moving = [i for i, r in enumerate(c.recs) if len(r["pos"]) > 1]
    c.rigid(moving, [i for i, x in enumerate(c.objs) if len(x[2]) > 1], np.eye(3), out(c.acts))
    return P, S, info


def cable_crunch_rope_clear(rig, c, acts, P, S, info):
    """shift the kneeling cable-crunch rope and hands forward and slightly up so the rope cords clear the head"""
    d = np.array([0., .065, .035])
    for s in "lr":
        place_arm(rig, S, info, s, wrist=joint(rig, S, "hand_" + s) + d)
    named = c.named()
    rope_prefixes = ("rope_ball", "rope_block", "rope_cord", "rope_grip", "carabiner")
    recs = [i for i, n in named.items() if n.split(".")[0] in rope_prefixes]
    objs = [i for i, (o, _, _) in enumerate(c.objs) if o["name"].split(".")[0] in rope_prefixes]
    c.rigid(recs, objs, np.eye(3), d)
    for i, n in named.items():
        if n == "cable.003" and len(c.recs[i]["pos"]) > 1:
            run = ends_over_time(c, i)
            k = int(np.ptp(run[:, 1], 0).sum() > np.ptp(run[:, 0], 0).sum())
            pulley, tip = run[0, 1 - k], run[:, k] + d
            c.hold(i)
            c.aim(i, tip, near=pulley)
    return P, S, info


def hip_foot_bracket_clear(rig, c, acts, P, S, info):
    """shift each hip abductor/adductor foot bracket inward 2.2 cm and widen both feet 3.2 cm on their footplates"""
    for name, dx in (("foot_bracket", .022), ("foot_bracket.001", -.022)):
        recs = c.pick(name)
        objs = c.objects(name)
        if recs or objs:
            c.rigid(recs, objs, np.eye(3), np.array([dx, 0., 0.]))
    for s, dx in (("l", .032), ("r", -.032)):
        leg_to(rig, S, s, joint(rig, S, "foot_" + s) + np.array([dx, 0., 0.]))
    return P, S, info


SNATCH_KNEE = 6 / 64


def sagittal(deg, F):
    a = np.radians(np.broadcast_to(deg, (F,)))
    return np.stack([np.zeros(F), -np.cos(a), np.sin(a)], 1)


def bicycle(rig, c, acts, P, S, info):
    """low pedalling: shins stay near level while the legs pass, instead of both legs swinging up straight"""
    F = len(S)
    for s, e in (("l", acts), ("r", 1 - acts)):
        aim_leg(rig, S, s, sagittal(118 - 96 * e, F), sagittal(4 + 8 * e - 28 * 4 * e * (1 - e), F))
    return P, S, info


def lying_tbar(rig, c, acts, P, S, info):
    """legs in line with the trunk: the foot deck goes lower and further back"""
    d = np.array([0, .145, -.165])
    for s in "lr":
        leg_to(rig, S, s, joint(rig, S, "foot_" + s) + d)
    names = ("deck_bracket", "deck_bracket.001", "deck_crossmember", "deck_crossmember.001", "foot_deck", "foot_deck.003")
    recs = c.pick(*names, lo=(-.45, .53, .30), hi=(.45, .90, .78))
    c.rigid(recs, c.objects(*names), np.eye(3), d)
    for i in c.pick("deck_post", "deck_post.001"):
        a, b = c.ends(i)
        c.aim(i, (b if b[2] > a[2] else a) + d)
    return P, S, info


def seated_calf(rig, c, acts, P, S, info):
    """side handles at seat height, so the arms hang down to them instead of folding behind the back"""
    drop, slide = np.array([0, 0, -.20]), np.array([0, -.075, 0])
    for s in "lr":
        place_arm(rig, S, info, s, wrist=joint(rig, S, "hand_" + s) + drop + slide)
    names = ("grip_l", "grip_r", "grip_cap_l", "grip_cap_r")
    recs = c.pick(*names, lo=(-.42, -.01, .765), hi=(.42, .43, .84))
    c.rigid(recs, c.objects(*names), np.eye(3), drop)
    for i in c.pick("grip_upright_l", "grip_upright_r"):
        a, b = c.ends(i)
        c.aim(i, (b if b[2] > a[2] else a) + drop)
    return P, S, info


def side_plank(rig, c, acts, P, S, info):
    """forearm and foot down on the mat, elbow under the shoulder"""
    mat = .012
    ni = rig.ni
    arm = [ni["lowerarm_r"], *[j for j in rig.hand if rig.names[j].endswith("_r")]]
    fore = np.flatnonzero(rig.VW[:, arm].sum(1) > .6)
    foot = np.flatnonzero(rig.VW[:, [ni["foot_r"], ni["ball_r"]]].sum(1) > .6)
    L1 = np.linalg.norm(rig.P[ni["lowerarm_r"]] - rig.P[ni["upperarm_r"]])
    for _ in range(4):
        Q = rig.pose(P[:1], S[:1], cut(info, 1))[0]
        sh, el = joint(rig, S[:1], "upperarm_r")[0], info["r"]["elbow"][0]
        down = mat - Q[fore, 2].min()                                      # forearm onto the mat
        dz_sh = (el[2] + down + .998 * L1) - sh[2]                          # shoulder right above it
        ft = Q[foot][Q[foot, 2].argmin()]
        dz_ft = mat - ft[2]
        a = np.arctan2(dz_ft - dz_sh, ft[1] - sh[1])
        R = about(np.broadcast_to(np.array([[1, 0, 0], [0, np.cos(a), -np.sin(a)], [0, np.sin(a), np.cos(a)]]), (len(S), 3, 3)), np.broadcast_to(sh, (len(S), 3)))
        R[:, 2, 3] += dz_sh
        w = joint(rig, S, "hand_r") + np.array([sh[0] - el[0], sh[1] - el[1], down])
        hand = {j: S[:, j].copy() for j in arm[1:]}
        S[:] = R[:, None] @ S
        for s in "lr":
            info[s]["elbow"] = (R[:, :3, :3] @ info[s]["elbow"][..., None])[..., 0] + R[:, :3, 3]
            info[s]["axis"] = (R[:, :3, :3] @ info[s]["axis"][..., None])[..., 0]
        w0 = joint(rig, S, "hand_r")
        for j, m in hand.items():                                          # the lower hand lies as it did
            S[:, j] = m
            S[:, j, :3, 3] += w0 - joint_of(rig, m, "hand_r")
        place_arm(rig, S, info, "r", wrist=w)
    return P, S, info


def joint_of(rig, m, name):
    return m[:, :3, :3] @ rig.P[rig.ni[name]] + m[:, :3, 3]


def cut(info, n):
    return {k: ({a: (b[:n] if isinstance(b, np.ndarray) else b) for a, b in v.items()} if isinstance(v, dict) else v[:n] if isinstance(v, np.ndarray) else v) for k, v in info.items()}


def leg_extension(rig, c, acts, P, S, info):
    """the lever goes on until the knee is nearly straight, and the thigh pad comes down onto the thigh"""
    k = 1.24
    dirs = nrm(joint(rig, S, "foot_l") - joint(rig, S, "calf_l"))
    ang = np.unwrap(np.arctan2(dirs[:, 2], -dirs[:, 1]))
    rate = (ang[-1] - ang[-4]) / (acts[-1] - acts[-4])
    u = k * acts
    P = play(P, acts, u)
    S, info = rig.skeleton(P)
    extra = np.maximum(u - 1, 0) * rate
    for s in "lr":
        hip, knee, ank = (joint(rig, S, n + s) for n in ("thigh_", "calf_", "foot_"))
        co, si = np.cos(-extra), np.sin(-extra)
        R = np.zeros((len(S), 3, 3))
        R[:, 0, 0], R[:, 1, 1], R[:, 1, 2], R[:, 2, 1], R[:, 2, 2] = 1, co, -si, si, co
        aim_leg(rig, S, s, knee - hip, (R @ (ank - knee)[..., None])[..., 0])
    c.resample(k * c.acts)
    bx = c.boxes()
    pad = c.pick("knee_pad")
    lo, hi = np.min([bx[i][0] for i in pad], 0), np.max([bx[i][1] for i in pad], 0)
    Q = rig.pose(P, S, info)
    top = max(q[(q[:, :2] > lo[:2]).all(1) & (q[:, :2] < hi[:2]).all(1), 2].max() for q in Q)
    recs = sorted({*pad, *c.pick(lo=(-.34, -.33, .60), hi=(-.20, -.22, .86)), *c.pick(lo=(.20, -.33, .60), hi=(.34, -.22, .86))})
    c.rigid(recs, c.objects("knee_pad"), np.eye(3), [0, 0, top + .001 - lo[2]])
    return P, S, info


def torso_rotation(rig, c, acts, P, S, info):
    """both handles turn on one yoke; the left one used to be bolted to the floor"""
    from scipy.spatial.transform import Rotation
    g = c.recs[c.pick("rotating_handgrip_r")[0]]
    q = Rotation.from_quat(g["q"])
    rel = (q * q[0].inv()).as_rotvec()
    w = np.linalg.norm(rel[-1])
    ax = rel[-1] / w
    R1 = Rotation.from_rotvec(rel[-1]).as_matrix()
    piv = np.linalg.pinv(np.eye(3) - R1, rcond=1e-6) @ (g["pos"][-1] - R1 @ g["pos"][0])
    turn = rel @ ax

    def yoke(t):
        R = Rotation.from_rotvec(np.outer(t, ax)).as_matrix()
        return R, piv - R @ piv
    R, t = yoke(turn)
    grip = c.pick("fixed_handgrip_l")
    lo = np.min([c.boxes()[i][0] for i in grip], 0)
    hi = np.max([c.boxes()[i][1] for i in grip], 0)
    foot = np.array([(lo[0] + hi[0]) / 2, (lo[1] + hi[1]) / 2, lo[2] + .004])
    cross = c.boxes()[c.pick("grip_crossarm")[0]]
    z = (cross[0][2] + cross[1][2]) / 2
    bar, post = c.pick("left_handle_arm"), c.pick("fixed_grip_post")
    near = c.pick(lo=foot * [1, 1, 0] + [.10, -.12, .0], hi=foot * [1, 1, 0] + [.26, .12, .92])   # caps and bolts of the old floor post
    for i in post:
        c.stand(i, [foot[0], foot[1], z], foot)
    a = np.array([cross[1][0] - .02, (c.boxes()[c.pick("grip_socket")[0]][0][1] + c.boxes()[c.pick("grip_socket")[0]][1][1]) / 2, z])
    for i in bar:
        c.stand(i, a, [foot[0], foot[1], z])
    c.hide([i for i in near if i not in (*bar, *post, *grip)])
    c.rigid([*grip, *bar, *post], c.objects("fixed_handgrip_l"), R, t)
    c.hide([], c.objects("left_handle_arm", "fixed_grip_post"))
    Rh, th = yoke(np.interp(acts, c.acts, turn))
    D = np.tile(np.eye(4), (len(S), 1, 1))
    D[:, :3, :3], D[:, :3, 3] = Rh, th
    w1 = (Rh @ joint(rig, S, "hand_l")[..., None])[..., 0] + th
    info["l"]["elbow"] = (Rh @ info["l"]["elbow"][..., None])[..., 0] + th
    turn_hand(rig, S, "l", Rh)
    place_arm(rig, S, info, "l", wrist=w1)
    return P, S, info


def turn_hand(rig, S, s, R):
    """turn hand and fingers by R (f,3,3) about the wrist"""
    D = about(R, joint(rig, S, "hand_" + s))
    for j in rig.hand:
        if rig.names[j].endswith("_" + s):
            S[:, j] = D @ S[:, j]


def front_pulldown_plate(rig, c, acts, P, S, info):
    """the pull ends at the upper chest; the floor cross-bar leaves the feet, the handle forks leave the fingers"""
    P, S, info = end_early(.74)(rig, c, acts, P, S, info)
    names = ("base_seat_cross", "foot_pad_seat_l", "foot_pad_seat_r")
    c.rigid(c.pick(*names, lo=(-.40, -.62, -.01), hi=(.40, -.42, .085)), c.objects(*names), np.eye(3), [0, .33, 0])
    for s, n in ((-1, "handle_clevis_l"), (1, "handle_clevis_r")):
        c.rigid(c.pick(n), c.objects(n), np.eye(3), [.040 * s, 0, 0])
    return P, S, info


def cable_kickback(rig, c, acts, P, S, info):
    """the upper arm stays put along the trunk and only the elbow opens, 90 to 173 degrees; handle, cable and stack follow"""
    from scipy.spatial.transform import Rotation
    F = len(S)
    b = np.radians(22)
    sh, w0 = joint(rig, S, "upperarm_r")[:1], joint(rig, S, "hand_r")
    el0 = info["r"]["elbow"][:1].copy()
    L1, L2 = (np.linalg.norm(rig.P[rig.ni[y]] - rig.P[rig.ni[x]]) for x, y in (("upperarm_r", "lowerarm_r"), ("lowerarm_r", "hand_r")))
    U = nrm(np.array([.40, -np.cos(b), -np.sin(b)]))
    N = np.array([0, np.sin(b), -np.cos(b)])
    bend = np.radians(90 - 83 * acts)[:, None]
    fore = nrm(np.cos(bend) * nrm(U * [.4, 1, 1]) + np.sin(bend) * N)
    elbow = np.repeat(sh + L1 * U, F, 0)
    wrist = elbow + L2 * fore
    # the hand keeps the wrist it had at the start of the old clip
    hand = [j for j in rig.hand if rig.names[j].endswith("_r")]
    f0 = np.repeat(nrm(w0[:1] - el0), F, 0)
    T = swing(f0, fore, np.broadcast_to([1., 0, 0], f0.shape))
    H0 = S[:1, hand].copy()
    D = about(T, np.repeat(w0[:1], F, 0))
    D[:, :3, 3] += wrist - w0[:1]
    for i, j in enumerate(hand):
        S[:, j] = D @ H0[:, i]
    P = np.repeat(P[:1], F, 0)                                             # fingers of the same frame
    info["hand0"][:, 1] = info["hand0"][:1, 1]
    S[:, rig.ni["upperarm_r"]] = S[:1, rig.ni["upperarm_r"]]
    info["r"]["elbow"] = elbow
    place_arm(rig, S, info, "r", shoulder=np.repeat(sh, F, 0), wrist=wrist)
    # handle: carried by the fist, free to turn about its own grip so the ring looks at the pulley
    g, l1, l2 = c.pick("grip.011"), c.pick("handle_link.004"), c.pick("handle_link.005")
    e = c.ends(g[0])
    grip, axis = e.mean(0), nrm(e[1] - e[0])
    rope = c.pick("cable.025")
    pulley, ring = sorted(c.ends(rope[0]), key=lambda x: -x[1])
    idx = np.interp(c.acts, acts, np.arange(F)).round().astype(int)
    G = np.einsum("fij,j->fi", D[idx, :3, :3], grip) + D[idx, :3, 3]
    ax = np.einsum("fij,j->fi", D[idx, :3, :3], axis)

    def frame(a, d):
        d = nrm(d - a * (d * a).sum(-1, keepdims=True))
        return np.stack([a, d, np.cross(a, d)], -1)
    R = frame(ax, pulley - G) @ frame(axis, ring - grip).T
    recs = [*g, *l1, *l2]
    names = ("grip.011", "handle_link.004", "handle_link.005")
    for i in recs:
        c.hold(i)
    for i in c.objects(*names, "cable.025"):
        c.objs[i] = (*c.objs[i][:2], c.objs[i][2][:1])
    t = G - np.einsum("fij,j->fi", R, grip)
    c.rigid(recs, c.objects(*names), R, t)
    end = np.einsum("fij,j->fi", R, ring) + t
    for i in rope:
        c.hold(i)
        c.aim(i, end, near=pulley)
    stack_follows(c, np.linalg.norm(end - pulley, axis=1))
    return P, S, info


def stack_follows(c, run, side=None):
    """the selected plates and their down cable rise by what the cable pays out, run = pulley-to-handle length per clip frame;
    side (+1/-1) picks the tower at +x or -x where both towers work"""
    rise = np.outer(run - run[0], [0, 0, 1])
    bx = c.boxes()
    here = lambda x: side is None or x * side > 0
    on = {i for i, (lo, hi) in enumerate(bx) if here(lo[0] + hi[0])}
    lift = c.recs[next(i for i in c.pick("selected_plate_0") if i in on)]["pos"]
    lift = lift - lift[0]
    stack = [i for i, r in enumerate(c.recs) if i in on and len(r["pos"]) == len(lift) and np.abs(r["pos"] - r["pos"][0] - lift).max() < 2e-3]
    down = [i for i, r in enumerate(c.recs) if i in on and len(r["pos"]) == len(lift) and i not in stack and np.abs(r["pos"] - r["pos"][0] - lift / 2).max() < 2e-3 and np.ptp(r["s"], 0).max() > .1]
    for i in stack:
        c.hold(i)
    plates = [i for i, (o, v, M) in enumerate(c.objs) if o["name"].startswith(("selected_plate", "selector_pin")) and len(M) > 1
              and here((v @ M[0, :3, :3] + M[0, 3, :3])[:, 0].mean())]
    for i in plates:
        c.objs[i] = (*c.objs[i][:2], c.objs[i][2][:1])
    c.rigid(stack, plates, np.eye(3), rise)
    assert len(stack) >= 5 and down, "weight stack parts not found"
    for i in down:
        top, low = sorted(c.ends(i), key=lambda x: -x[2])
        c.hold(i)
        c.aim(i, low + rise, near=top)


def kneeling_foot(rig, c, acts, P, S, info):
    """the foot of the kneeling leg lies back along the shin; it used to be folded the other way, toes to the ceiling"""
    f, b = rig.ni["foot_l"], rig.ni["ball_l"]
    ank = joint(rig, S, "foot_l")
    shin = nrm(ank - joint(rig, S, "calf_l"))
    R = S[:, rig.ni["calf_l"], :3, :3]
    toe = nrm(R @ (rig.P[b] - rig.P[f]))
    T = swing(toe, nrm(.75 * shin + .65 * toe), np.broadcast_to([1., 0, 0], toe.shape)) @ R
    S[:, f] = S[:, b] = np.eye(4)
    for j in (f, b):
        S[:, j, :3, :3], S[:, j, :3, 3] = T, ank - T @ rig.P[f]
    return P, S, info


def spider_legs(rig, c, acts, P, S, info):
    """legs nearly straight behind the bench on the balls of the feet; the knees used to bend backwards like a bird's"""
    F, a = len(S), np.radians(35)
    pitch = np.array([[1, 0, 0], [0, np.cos(a), -np.sin(a)], [0, np.sin(a), np.cos(a)]])    # heel up, toes stay down
    for s in "lr":
        f, b = rig.ni["foot_" + s], rig.ni["ball_" + s]
        hip, knee, ank, ball = (joint(rig, S, n + s) for n in ("thigh_", "calf_", "foot_", "ball_"))
        foot, toes = S[:, f].copy(), S[:, b].copy()
        L1, L2 = np.linalg.norm(knee - hip, axis=1), np.linalg.norm(ank - knee, axis=1)
        off = (ball - ank) @ pitch.T
        d = .985 * (L1 + L2)
        new = ank.copy()
        new[:, 2] = ball[:, 2] - off[:, 2] + .012
        new[:, 1] = hip[:, 1] + np.sqrt(d ** 2 - (hip[:, 2] - new[:, 2]) ** 2 - (hip[:, 0] - new[:, 0]) ** 2)
        x = (new - hip) / d[:, None]
        u = (L1 ** 2 - L2 ** 2 + d ** 2) / (2 * d)
        front = np.broadcast_to([0., -1, -.5], x.shape)
        front = nrm(front - x * (front * x).sum(1)[:, None])
        k = hip + x * u[:, None] + front * np.sqrt(np.maximum(L1 ** 2 - u ** 2, 0))[:, None]
        aim_leg(rig, S, s, k - hip, new - k)
        D = about(np.broadcast_to(pitch, (F, 3, 3)), ank)
        D[:, :3, 3] += new - ank
        S[:, f] = D @ foot
        toes[:, :3, 3] += new + off - ball
        S[:, b] = toes
    names = ("seat", "seat_mount", "seat_mount.001", "seat_rail")          # the seat slid back and down, under the thighs
    c.rigid(c.pick(*names), c.objects(*names), np.eye(3), [0, .14, -.115])
    return P, S, info


def tate_press(rig, c, acts, P, S, info):
    """elbows out to the sides, dumbbells from the upper chest to straight arms; the elbows used to stay at 85 degrees

    The forearm's rise a sets everything: the upper arm opens just enough that the two dumbbells pass each other.
    """
    F = len(S)
    L1, L2 = (np.linalg.norm(rig.P[rig.ni[y]] - rig.P[rig.ni[x]]) for x, y in (("upperarm_l", "lowerarm_l"), ("lowerarm_l", "hand_l")))
    shoulder = {s: joint(rig, S, "upperarm_" + s)[-1].copy() for s in "lr"}
    w0 = {s: joint(rig, S, "hand_" + s)[0].copy() for s in "lr"}
    hand0 = S[:1].copy()
    S[:] = S[-1:]                                                          # shoulders as at the old end: elbows out
    P = np.repeat(P[:1], F, 0)
    info["hand0"][:] = info["hand0"][:1]
    bx = c.boxes()
    kind = c.named()
    parts = {s: [i for i, r in enumerate(c.recs) if len(r["pos"]) > 1 and (bx[i][0][0] + bx[i][1][0] > 0) == (s == "l")] for s in "lr"}
    objs = {s: [i for i, (_, v, M) in enumerate(c.objs) if len(M) > 1 and ((v @ M[0, :3, :3] + M[0, 3, :3])[:, 0].mean() > 0) == (s == "l")] for s in "lr"}
    chest = rig.pose(P[:1], S[:1], cut(info, 1))[0]
    torso = rig.VW[:, [rig.ni[n] for n in rig.names if n.startswith(("spine", "clavicle"))]].sum(1) > .8
    for s, m in (("l", 1), ("r", -1)):
        grip = next(i for i in parts[s] if kind.get(i, "").startswith("dumbbell_handle"))
        e = c.ends(grip)
        centre, axis = e.mean(0), nrm(e[1] - e[0])
        axis = axis * (1 if axis[2] < 0 else -1)                           # thumb side: down in the old start
        reach = centre - w0[s]
        reach = reach - axis * (reach @ axis)
        heads = [bx[i] for i in parts[s] if kind.get(i, "").startswith("dumbbell_head")]
        half = max(np.abs(b[:, 2] - centre[2]).max() for b in map(np.asarray, heads))
        rad = max(np.ptp(np.asarray(b), 0)[:2].max() for b in heads) / 2
        d = np.linalg.norm(reach)
        old = np.stack([nrm(reach), axis, np.cross(nrm(reach), axis)], -1)
        near = chest[torso & (np.abs(chest[:, 0]) < .20) & (np.abs(chest[:, 1] - shoulder[s][1] + .07) < .06), 2].max()

        def at(a, gap):
            """a: forearm rise in radians; gap: free space between a dumbbell and the middle"""
            f = np.stack([-m * np.cos(a), 0 * a, np.sin(a)], -1)
            thumb = np.stack([-m * np.sin(a), 0 * a, -np.cos(a)], -1)
            x = (L2 + d) * np.cos(a) + half * np.sin(a) + rad * np.abs(np.cos(a)) + gap
            out = np.clip((x - m * shoulder[s][0]) / L1, -.2, .97)
            tuck = .22 * out
            up = np.sqrt(np.maximum(1 - out ** 2 - tuck ** 2, 0))
            el = shoulder[s] + L1 * np.stack([m * out, -tuck, up], -1)
            wr = el + L2 * f
            R = np.stack([f, thumb, np.cross(f, thumb)], -1) @ old.T
            low = (wr + d * f)[..., 2] - half * np.cos(a) - rad * np.sin(a)
            return el, wr, R, low
        rise = np.radians(np.linspace(25, 60, 200))
        a0 = rise[np.argmax(at(rise, np.full(200, .010))[3] > near + .004)]     # the lower head just reaches the chest

        def pose(u):
            return at(a0 + (np.radians(91) - a0) * u, .010 + .035 * u)
        elbow, wrist, R, _ = pose(np.asarray(acts, float))
        D = about(R, np.broadcast_to(w0[s], (F, 3)))
        D[:, :3, 3] += wrist - w0[s]
        for j in rig.hand:
            if rig.names[j].endswith("_" + s):
                S[:, j] = D @ hand0[:, j]
        info[s]["elbow"] = elbow
        place_arm(rig, S, info, s, shoulder=np.repeat(shoulder[s][None], F, 0), wrist=wrist)
        _, wr, Rc, _ = pose(np.asarray(c.acts, float))
        for i in parts[s]:
            c.hold(i)
        for i in objs[s]:
            c.objs[i] = (*c.objs[i][:2], c.objs[i][2][:1])
        c.rigid(parts[s], objs[s], Rc, wr - np.einsum("fij,j->fi", Rc, w0[s]))
    return P, S, info


def stand_foot(rig, S, s, ankle, R):
    """put a foot at `ankle` (f,3), its bones turned from rest by R (f,3,3); hip-knee solved for it"""
    leg_to(rig, S, s, ankle)
    for n in ("foot_", "ball_"):
        j = rig.ni[n + s]
        S[:, j] = np.eye(4)
        S[:, j, :3, :3], S[:, j, :3, 3] = R, ankle - R @ rig.P[rig.ni["foot_" + s]]


def idle_foot_down(rig, c, acts, P, S, info):
    """the resting leg of the one-leg press stands on the floor; its foot used to hang where the sled had left it"""
    F = len(S)
    stand_foot(rig, S, "r", np.tile([-.31, -.13, rig.P[rig.ni["foot_r"]][2]], (F, 1)), np.tile(np.eye(3), (F, 1, 1)))
    return P, S, info


def feet_on_plates(rig, c, acts, P, S, info):
    """flip the backwards-sloped footrests (+20 deg toward toes) and rest both soles flat on them"""
    theta = np.radians(-40.0)
    Rx = np.array([[1., 0., 0.], [0., np.cos(theta), -np.sin(theta)], [0., np.sin(theta), np.cos(theta)]])
    n = nrm(np.array([0., np.sin(np.radians(20.0)), np.cos(np.radians(20.0))]))
    tang = np.array([0., np.cos(np.radians(20.0)), -np.sin(np.radians(20.0))])
    bx = c.boxes()
    top_d = None
    for name in ("footrest_l", "footrest_r"):
        recs = c.pick(name)
        objs = c.objects(name)
        if not recs:
            continue
        lo, hi = np.min([bx[i][0] for i in recs], 0), np.max([bx[i][1] for i in recs], 0)
        mid = (lo + hi) / 2
        c.rigid(recs, objs, Rx, mid - Rx @ mid)
        w = c.part(recs[0]).world(0)
        d_top = float((w @ n).max())
        top_d = d_top if top_d is None else max(top_d, d_top)
    assert top_d is not None, "footrests not found"
    for s in "lr":
        f, b = rig.ni["foot_" + s], rig.ni["ball_" + s]
        ids = np.flatnonzero(rig.VW[:, [f, b]].sum(1) > .9)
        ids = ids[(rig.V[ids, 0] > 0) == (s == "l")]
        R = S[:, f, :3, :3]
        R = swing(R[:, :, 2], np.broadcast_to(n, (len(S), 3)), np.broadcast_to([1., 0, 0], (len(S), 3))) @ R
        ankle = joint(rig, S, "foot_" + s) + 0.03 * tang
        sole = np.einsum("fij,vj->fvi", R, rig.V[ids] - rig.P[f]) + ankle[:, None]
        low = (sole @ n).min(1) - top_d
        stand_foot(rig, S, s, ankle - n * (low - .002)[:, None], R)
    return P, S, info


def toes_tucked(rig, c, acts, P, S, info):
    """toes on the mat with the heel above them; the ankles used to fold far past the shin"""
    for s in "lr":
        f, b = rig.ni["foot_" + s], rig.ni["ball_" + s]
        ankle, ball = joint(rig, S, "foot_" + s), joint(rig, S, "ball_" + s)
        L = np.linalg.norm(ball - ankle, axis=1)[:, None]
        u = nrm(np.array([(ball - ankle)[0, 0] / L[0, 0], -.20, -.98]))
        new = ankle.copy()
        new[:, 2] = ball[:, 2] + .004 - u[2] * L[:, 0]
        foot, toes = S[:, f].copy(), S[:, b].copy()
        turn = swing(ball - ankle, np.broadcast_to(u, ankle.shape), np.broadcast_to([1., 0, 0], ankle.shape))
        leg_to(rig, S, s, new)
        D = about(turn, ankle)
        D[:, :3, 3] += new - ankle
        S[:, f] = D @ foot
        toes[:, :3, 3] += new + u * L - ball                              # the toes stay flat on the mat
        S[:, b] = toes
    return P, S, info


def level_on_mat(rig, c, acts, P, S, info):
    """Pitch the whole pose about the front contact, keeping elbow and ankle angles intact."""
    from app3d_body_v7 import rodrigues

    Q = rig.pose(P, S, info)
    def lowest(names):
        pts = Q[:, np.isin(rig.VW.argmax(1), names)]
        return pts[np.arange(len(Q)), pts[:, :, 2].argmin(1)]

    front = lowest([*rig.hand, rig.ni["lowerarm_l"], rig.ni["lowerarm_r"]])
    toes = lowest([rig.ni["ball_l"], rig.ni["ball_r"]])
    angle = np.arctan2(front[:, 2] - toes[:, 2], toes[:, 1] - front[:, 1])
    R = rodrigues(np.outer(angle, [1., 0, 0]))
    D = about(R, front)
    # Pitch can move the lowest point to a fingertip. Limit compression anywhere to 4 mm.
    low = (Q @ R[:, 2, :, None]).min(axis=1)[:, 0] + D[:, 2, 3]
    D[:, 2, 3] += np.maximum(.009 - front[:, 2], .008 - low)
    S[:] = D[:, None] @ S
    for side in "lr":
        arm = info[side]
        arm["elbow"] = (R @ arm["elbow"][..., None])[..., 0] + D[:, :3, 3]
        arm["axis"] = (R @ arm["axis"][..., None])[..., 0]
    return P, S, info


def decline_on_mat(rig, c, acts, P, S, info):
    """Rest decline push-up hands cleanly on top of the 12 mm rubber mat while keeping the toes flush on the bench."""
    from app3d_body_v7 import rodrigues

    Q = rig.pose(P, S, info)
    hand_ids = np.isin(rig.VW.argmax(1), [*rig.hand, rig.ni["lowerarm_l"], rig.ni["lowerarm_r"]])
    foot_ids = np.isin(rig.VW.argmax(1), [rig.ni["foot_l"], rig.ni["foot_r"], rig.ni["ball_l"], rig.ni["ball_r"]])
    h_pts = Q[:, hand_ids]
    f_pts = Q[:, foot_ids]
    front = h_pts[np.arange(len(Q)), h_pts[:, :, 2].argmin(1)]
    toes = f_pts[np.arange(len(Q)), f_pts[:, :, 2].argmin(1)]

    # Exact top surfaces of the rubber mat (z=12 mm) and bench pad (z=450 mm).
    mat_recs = c.pick("rubber_mat")
    top_recs = c.pick("top")
    def rec_top_z(recs, default):
        if not recs:
            return default
        r = c.recs[recs[0]]
        A, pos = c.rec_affine(r)
        v, _ = c.cat[r["pid"]]
        return float((v @ A[0] + pos[0])[:, 2].max())

    mat_z = rec_top_z(mat_recs, .012)
    bench_z = rec_top_z(top_recs, .450)
    # Pivot gently around the bench toe contact to lift hands onto the mat surface without distorting the plank.
    # Negative X-rotation raises -Y (hands) when pivoting around +Y (toes): dz_hand = +(y_hand - y_toe) * angle.
    dy = toes[:, 1] - front[:, 1]  # positive (~1.39 m)
    need_hand = np.maximum(0.0, (mat_z + .0008) - front[:, 2])
    need_foot = np.maximum(0.0, (bench_z + .0008) - toes[:, 2])
    angle = -np.arctan2(need_hand - need_foot, np.maximum(dy, .1))
    R = rodrigues(np.outer(angle, [1., 0, 0]))
    D = about(R, toes)
    D[:, 2, 3] += need_foot
    # Re-check after tiny pitch so no hand vertex dips into the mat.
    h_rot = np.einsum("fij,fnj->fni", R, h_pts) + D[:, None, :3, 3]
    extra = np.maximum(0.0, (mat_z + .0005) - h_rot[:, :, 2].min(1))
    D[:, 2, 3] += extra

    S[:] = D[:, None] @ S
    for side in "lr":
        arm = info[side]
        arm["elbow"] = (R @ arm["elbow"][..., None])[..., 0] + D[:, :3, 3]
        arm["axis"] = (R @ arm["axis"][..., None])[..., 0]
    return P, S, info


def hands_back(dy):
    """the hands on the floor under the chest (dy towards the feet), so the forearms stand up at the bottom"""
    def fix(rig, c, acts, P, S, info):
        for s in "lr":
            place_arm(rig, S, info, s, wrist=joint(rig, S, "hand_" + s) + [0, dy, 0])
        return P, S, info
    return fix


def both(*fixes):
    def fix(rig, c, acts, P, S, info):
        for one in fixes:
            P, S, info = one(rig, c, acts, P, S, info)
        return P, S, info
    return fix


def carry(c, acts, step):
    """move the moving weights with the hands: step[s] (f,3) at the body frames"""
    bx, n = c.boxes(), c.n
    at = {s: np.stack([np.interp(c.acts, acts, v[:, k]) for k in range(3)], 1) for s, v in step.items()}
    recs = {s: [i for i, r in enumerate(c.recs) if len(r["pos"]) > 1 and (bx[i][0][0] + bx[i][1][0] >= 0) == (s == "l")] for s in "lr"}
    objs = {s: [i for i, (_, v, M) in enumerate(c.objs) if len(M) > 1 and ((v @ M[0, :3, :3] + M[0, 3, :3])[:, 0].mean() >= 0) == (s == "l")] for s in "lr"}
    for s in "lr":
        assert len(at[s]) == n
        c.rigid(recs[s], objs[s], np.eye(3), at[s])


def arm_clear_of_flank(s, d):
    """the working hand passes d metres further out with its dumbbell; it used to drag the arm through the flank"""
    def fix(rig, c, acts, P, S, info):
        out = nrm(joint(rig, S, "upperarm_" + s) - joint(rig, S, "upperarm_" + ("r" if s == "l" else "l"))) * d
        place_arm(rig, S, info, s, wrist=joint(rig, S, "hand_" + s) + out)
        at = np.stack([np.interp(c.acts, acts, out[:, k]) for k in range(3)], 1)
        c.rigid([i for i, r in enumerate(c.recs) if len(r["pos"]) > 1], [i for i, x in enumerate(c.objs) if len(x[2]) > 1], np.eye(3), at)
        return P, S, info
    return fix


def neutral_grip(s):
    """the palm faces the body through the whole rep and the weight turns with the hand; a crosswise dumbbell ran into the thigh"""
    def fix(rig, c, acts, P, S, info):
        h, mid, index, pinky = (rig.P[rig.ni[n + s]] for n in ("hand_", "middle_01_", "index_01_", "pinky_01_"))
        side = 1 if s == "l" else -1
        n0 = nrm(np.cross(mid - h, pinky - index))
        n0 = n0 * (1 if n0[0] * side < 0 else -1)
        w = joint(rig, S, "hand_" + s)
        ax = nrm(w - info[s]["elbow"])
        palm = S[:, rig.ni["hand_" + s], :3, :3] @ n0
        palm = nrm(palm - ax * (palm * ax).sum(1)[:, None])
        goal = np.array([-side, 0., 0])
        goal = nrm(goal - ax * (ax @ goal)[:, None])
        turn = np.unwrap(np.arctan2((ax * np.cross(palm, goal)).sum(1), (palm * goal).sum(1)))
        turn_hand(rig, S, s, rodrigues(ax * turn[:, None]))
        place_arm(rig, S, info, s)
        at = lambda x: np.stack([np.interp(c.acts, acts, x[:, k]) for k in range(x.shape[1])], 1)
        R, o = rodrigues(nrm(at(ax)) * np.interp(c.acts, acts, turn)[:, None]), at(w)
        c.rigid([i for i, r in enumerate(c.recs) if len(r["pos"]) > 1], [i for i, x in enumerate(c.objs) if len(x[2]) > 1],
                R, o - np.einsum("fij,fj->fi", R, o))
        return P, S, info
    return fix


def bench_rear_foot(rig, c, acts, P, S, info):
    """the bench's rear cross foot sits 13 cm further in; the standing foot was inside it"""
    step = np.array([0, -.13, 0])
    rear = c.pick(lo=(-.31, .24, -.01), hi=(.31, .36, .09))                    # cross foot and its two caps
    assert len(rear) == 3
    c.rigid(rear, c.objects("crossfoot.001", "foot_cap.002", "foot_cap.003"), np.eye(3), step)
    base = next(i for i, n in c.named().items() if n == "base")
    near, far = sorted(c.ends(base), key=lambda x: x[1])
    c.aim(base, far + step, near=near)
    return P, S, info


def dumbbells_clear_of_thighs(rig, c, acts, P, S, info):
    """both hands pass further out so the inner dumbbell heads stay clear of the V7 thighs"""
    out = nrm(joint(rig, S, "upperarm_l") - joint(rig, S, "upperarm_r"))
    step = {s: out * (.055 if s == "l" else -.055) for s in "lr"}
    for s in "lr":
        place_arm(rig, S, info, s, wrist=joint(rig, S, "hand_" + s) + step[s])
    carry(c, acts, step)
    return P, S, info


def cable_stays_on_handle(rig, c, acts, P, S, info):
    """the recorded cable jumped about in the upper third, off its handle and through the thigh: run it from the pulley to the handle"""
    from scipy.spatial.transform import Rotation
    named = c.named()
    cable = [i for i, n in named.items() if n == "cable_out_main"]
    bridge = c.recs[next(i for i, n in named.items() if n == "handle_main_bridge")]
    R = Rotation.from_quat(bridge["q"]).as_matrix()
    pos = np.broadcast_to(bridge["pos"], (len(R), 3))
    for i in cable:
        pulley, tip = c.ends(i)                                            # both right in the first frame
        end = R @ (R[0].T @ (tip - pos[0])) + pos
        c.hold(i)
        c.aim(i, end, near=pulley)
    return P, S, info


def one_arm_cable_lateral(rig, c, acts, P, S, info):
    """Start the working right hand cleanly in front of the body and raise to shoulder height with taut pulley-to-handle cable."""
    from retarget_app3d_cable_hands import span

    F = len(S)
    t = np.asarray(acts, float)
    P = P.copy()

    # Save reference pre-fitted right hand and D-handle from mid-rep (f=32) so grip contact stays 100% rigid.
    ref = F // 2
    ref_c = int(round(np.interp(acts[ref], c.acts, np.arange(c.n))))
    w_ref = joint(rig, S, "hand_r")[ref].copy()
    el_ref = info["r"]["elbow"][ref].copy()
    f_ref = nrm(w_ref - el_ref)
    h0, mid0, idx0, pky0 = (rig.P[rig.ni[n + "r"]] for n in ("hand_", "middle_01_", "index_01_", "pinky_01_"))
    fwd_loc = nrm(mid0 - h0)
    palm_loc = nrm(np.cross(fwd_loc, pky0 - idx0))
    if palm_loc[0] * (-1.0) > 0:
        palm_loc = -palm_loc
    Rh_ref = S[ref, rig.ni["hand_r"], :3, :3].copy()
    palm_ref = Rh_ref @ palm_loc

    hand_bones = [j for j in rig.hand if rig.names[j].endswith("_r")]
    H_ref = S[ref:ref + 1, hand_bones].copy()
    ids_r = rig.OW[:, hand_bones].sum(1) > .3
    P_r_ref = P[ref:ref + 1, ids_r].copy()
    hand0_r_ref = info["hand0"][ref:ref + 1, 1].copy()

    # Working right-arm arc: start in front of pelvis midline (+16 deg across), end at shoulder height (-90 deg) in scapular plane.
    sh_r = joint(rig, S, "upperarm_r")
    upper_r, lower_r, hand_r = (rig.P[rig.ni[n + "r"]] for n in ("upperarm_", "lowerarm_", "hand_"))
    Lu, Lf = np.linalg.norm(lower_r - upper_r), np.linalg.norm(hand_r - lower_r)
    reach = .972 * (Lu + Lf)  # natural ~15 deg soft elbow bend throughout the raise

    ang = np.radians(10.0 - 102.0 * t)  # +10 deg (in front of body midline) -> -92 deg (hand at shoulder height)
    wy = -.325 + .045 * t               # 11.7..7.2 cm in front of thighs (y_min=-0.208), slight scapular plane
    dy = wy - sh_r[:, 1]
    xz_reach = np.sqrt(np.maximum(1e-6, reach ** 2 - dy ** 2))
    wrist = sh_r + np.stack([xz_reach * np.sin(ang), dy, -xz_reach * np.cos(ang)], 1)

    # Exact 2-bone elbow: clears ribs outward-forward at start, transitions smoothly to slight back-upward bend at top.
    chord = wrist - sh_r
    d = np.linalg.norm(chord, axis=1)
    u = chord / np.maximum(d, 1e-6)[:, None]
    along = (Lu ** 2 + d ** 2 - Lf ** 2) / (2.0 * d)
    out = np.sqrt(np.maximum(0.0, Lu ** 2 - along ** 2))
    hint_start = np.array([-.85, -.50, -.15])
    hint_end = np.array([-.15, .85, .50])
    hint = nrm((1.0 - t)[:, None] * hint_start + t[:, None] * hint_end)
    perp = nrm(hint - (hint * u).sum(1)[:, None] * u)
    elbow = sh_r + along[:, None] * u + out[:, None] * perp
    fore = nrm(wrist - elbow)

    # Build continuous hand frame: forearm follows fore, palm faces inward/downward perpendicular to the raise plane.
    def frame(a, b):
        a = nrm(a)
        b = nrm(b - a * (b * a).sum(-1, keepdims=True))
        return np.stack([a, b, np.cross(a, b)], -1)

    palm_goal = np.stack([np.cos(ang), np.zeros(F), np.sin(ang)], 1)  # +X at start -> -Z at shoulder height
    R_hand = frame(fore, palm_goal) @ frame(f_ref, palm_ref).T
    D = about(R_hand, np.repeat(w_ref[None], F, 0))
    D[:, :3, 3] += wrist - w_ref

    for i, j in enumerate(hand_bones):
        S[:, j] = D @ H_ref[:, i]
    P[:, ids_r] = P_r_ref
    info["hand0"][:, 1] = hand0_r_ref
    info["r"]["elbow"] = elbow
    place_arm(rig, S, info, "r", shoulder=sh_r, wrist=wrist)

    # Carry the D-handle + carabiner rigidly from ref_c and swivel about the grip bar so the ring aims at the pulley.
    named = c.named()
    grip_recs = [i for i, n in named.items() if n == "grip_main"]
    cable_recs = [i for i, n in named.items() if n == "cable_out_main"]
    handle_prefixes = ("grip_main", "handle_main_", "carabiner_main_")
    handle_recs = [
        i for i, r in enumerate(c.recs)
        if len(r["pos"]) > 1 and i not in cable_recs
        and (named.get(i, "").startswith(handle_prefixes) or (i < 42 and r["pos"][0, 0] < -.5))
    ]
    handle_objs = [i for i, (o, _, M) in enumerate(c.objs) if len(M) > 1 and o["name"].startswith(handle_prefixes)]

    grip_e0 = ends_over_time(c, grip_recs[0])[ref_c]
    grip_ctr0 = grip_e0.mean(0)
    grip_ax0 = nrm(grip_e0[1] - grip_e0[0])
    cable_e0 = ends_over_time(c, cable_recs[0])[ref_c]
    tip0 = cable_e0[1] if np.linalg.norm(cable_e0[1] - grip_ctr0) < np.linalg.norm(cable_e0[0] - grip_ctr0) else cable_e0[0]

    # Actual low-pulley front groove exit ([0, -0.17, 0.60] wheel, radius 0.065 -> front edge y=-0.228).
    pulley = np.array([0.0, -.228, .600])

    idx_c = np.interp(c.acts, acts, np.arange(F)).round().astype(int)
    Dc = D[idx_c]
    G = np.einsum("fij,j->fi", Dc[:, :3, :3], grip_ctr0) + Dc[:, :3, 3]
    gax = nrm(np.einsum("fij,j->fi", Dc[:, :3, :3], grip_ax0))
    tip_carried = np.einsum("fij,j->fi", Dc[:, :3, :3], tip0) + Dc[:, :3, 3]

    # Swivel the handle rigidly around gax so its carabiner tip points straight toward the low pulley.
    old_dir = nrm((tip_carried - G) - gax * ((tip_carried - G) * gax).sum(1)[:, None])
    new_dir = nrm((pulley - G) - gax * ((pulley - G) * gax).sum(1)[:, None])
    swivel = np.unwrap(np.arctan2((gax * np.cross(old_dir, new_dir)).sum(1), (old_dir * new_dir).sum(1)))
    R_swiv = rodrigues(gax * swivel[:, None])
    R_tot = R_swiv @ Dc[:, :3, :3]
    t_tot = G - np.einsum("fij,j->fi", R_tot, grip_ctr0)

    # Freeze handle records and JSON matrices to ref_c before applying the exact rigid transform.
    for i in handle_recs:
        c.recs[i]["pos"] = np.repeat(c.recs[i]["pos"][ref_c:ref_c + 1], c.n, 0)
        c.recs[i]["q"] = np.repeat(c.recs[i]["q"][ref_c:ref_c + 1], c.n, 0)
        c.recs[i]["s"] = np.repeat(c.recs[i]["s"][ref_c:ref_c + 1], c.n, 0)
        c.recs[i]["edited"] = True
    for i in handle_objs:
        o, v, m = c.objs[i]
        c.objs[i] = (o, v, np.repeat(m[ref_c:ref_c + 1], c.n, 0))
    c.rigid(handle_recs, handle_objs, R_tot, t_tot)

    # Aim outgoing cable cleanly from the low pulley groove to the carabiner tip in both WGM and JSON.
    tip_final = np.einsum("fij,j->fi", R_tot, tip0) + t_tot
    for ci in cable_recs:
        c.stand(ci, pulley, tip_final)
    for oi in c.objects("cable_out_main"):
        obj, verts, matrices = c.objs[oi]
        span(obj, np.broadcast_to(pulley, tip_final.shape), tip_final, axis=1, radial=np.linalg.norm(matrices[0, 0, :3]))
        c.objs[oi] = (obj, verts, np.asarray(obj["m"]).reshape(-1, 4, 4))

    stack_follows(c, np.linalg.norm(tip_final - pulley, axis=1))

    # Rest the free left hand cleanly on the outside of the left hip instead of intersecting the waist (~61 mm).
    M_sp = S[:, rig.ni["spine_01"]]
    at_sp = lambda p: M_sp[:, :3, :3] @ np.asarray(p, float) + M_sp[:, :3, 3]
    way_sp = lambda v: M_sp[:, :3, :3] @ np.asarray(v, float)
    set_hand(rig, S, info, "l",
             at_sp([.182, -.020, 1.015]),
             at_sp([.350, .065, 1.125]),
             way_sp([-.22, -.91, -.35]),
             way_sp([-.93, .24, -.26]))
    return P, S, info


def shin_brace_low(rig, c, acts, P, S, info):
    """the preacher frame's cross brace ran through both shins: it goes lower, still between the two uprights"""
    brace = next(i for i, n in c.named().items() if n == "bearing_cross_brace")
    upright = next(i for i, n in c.named().items() if n == "bearing_upright_l")
    lo, hi = sorted(c.ends(upright), key=lambda x: x[2])
    mid = c.ends(brace).mean(0)
    step = (hi - lo) * ((.20 - mid[2]) / (hi - lo)[2])                        # along the uprights
    recs = c.pick(lo=(-.44, mid[1] - .04, mid[2] - .04), hi=(.44, mid[1] + .04, mid[2] + .04))
    assert brace in recs
    c.rigid(recs, c.objects("bearing_cross_brace"), np.eye(3), step)
    return P, S, info


def front_cross_past_toes(rig, c, acts, P, S, info):
    """the floor's front cross bar, its pads and caps go 9 cm further forward; the toes stood inside it"""
    step = np.array([0, -.09, 0])
    named = c.named()
    spine = next(i for i, n in named.items() if n == "base_spine")
    front = c.pick(lo=(-.5, -.62, -.01), hi=(.5, -.40, .08))
    assert spine not in front and any(named.get(i) == "base_front_cross" for i in front)
    c.rigid(front, [i for i, (_, v, M) in enumerate(c.objs) if (v @ M[0, :3, :3] + M[0, 3, :3])[:, 1].max() < -.40
                    and (v @ M[0, :3, :3] + M[0, 3, :3])[:, 2].max() < .08], np.eye(3), step)
    near, far = sorted(c.ends(spine), key=lambda x: -x[1])
    c.aim(spine, far + step, near=near)
    return P, S, info


def ends_over_time(c, i):
    """(frames,2,3): the two end points of a long part"""
    r = c.recs[i]
    v = c.cat[r["pid"]][0]
    k = int((np.ptp(v, 0) * np.abs(r["s"][0])).argmax())
    e = np.tile((v.max(0) + v.min(0)) / 2, (2, 1))
    e[0, k], e[1, k] = v[:, k].min(), v[:, k].max()
    A, t = c.rec_affine(r)
    return np.einsum("ej,fjk->fek", e, A) + t[:, None]


def handle_faces_pulley(rig, c, acts, P, S, info):
    """the stirrup turns about its own grip so its ring looks at the pulley; the ring stood above the fist and the
    cable ran up to it through the forearm"""
    named = c.named()
    of = lambda name: [i for i, n in named.items() if n.split(".")[0] == name]
    grip, links, eye, car = of("grip"), of("handle_link"), of("handle_eye_bar"), of("carabiner")
    cables = [i for i in of("cable") if len(c.recs[i]["pos"]) > 1]
    bar = ends_over_time(c, grip[0])
    G = bar.mean(1)
    # Pick all moving cable records whose moving end meets the handle grip (some clips store duplicate sheaths).
    cdist = {i: min(np.linalg.norm(ends_over_time(c, i)[0, j] - G[0]) for j in (0, 1)) for i in cables}
    cable_i = min(cables, key=cdist.get)
    out_cables = [i for i in cables if cdist[i] <= cdist[cable_i] + .02]
    run = ends_over_time(c, cable_i)
    k = int(np.ptp(run[:, 1], 0).sum() > np.ptp(run[:, 0], 0).sum())          # the end that moves is on the handle
    pulley, ring = run[0, 1 - k], run[:, k]
    ax = nrm(bar[:, 1] - bar[:, 0])
    flat = lambda d: nrm(d - ax * (d * ax).sum(1)[:, None])
    old, new = flat(ring - G), flat(pulley - G)
    turn = np.unwrap(np.arctan2((ax * np.cross(old, new)).sum(1), (old * new).sum(1)))
    R = rodrigues(ax * turn[:, None])
    t = G - np.einsum("fij,fj->fi", R, G)
    parts = ("grip", "handle_link", "handle_eye_bar", "carabiner")
    moving = [i for i, (o, _, M) in enumerate(c.objs) if len(M) > 1 and o["name"].split(".")[0] in parts]
    c.rigid([*grip, *links, *eye, *car], moving, R, t)
    end = np.einsum("fij,fj->fi", R, ring) + t
    for ci in out_cables:
        c.hold(ci)
        c.aim(ci, end, near=pulley)
    try:
        stack_follows(c, np.linalg.norm(end - pulley, axis=1))
    except AssertionError:
        pass
    return P, S, info


def hand_on_upright_grip(rig, c, acts, P, S, info):
    """one-arm reverse fly: the working hand turned palm up beside the upright handle; it now holds it, thumb on top"""
    s = "r"                                                                 # the arm that moves
    j = rig.ni["hand_" + s]
    # the grip's middle and its line through the fist, in the resting hand (measured on the two-arm clip's handle)
    centre, line = np.array([.058, -.042, -.071]), np.array([.876, .25, -.413])
    if (rig.P[rig.ni["thumb_01_" + s]] - rig.P[j]) @ line < 0:
        line = -line
    w = joint(rig, S, "hand_" + s)
    thumb = (joint(rig, S, "thumb_01_" + s) - w)
    M = S[:, j, :3, :3].copy()
    axis = M @ line
    axis *= np.sign((axis * thumb).sum(1))[:, None]
    ax = nrm(w - info[s]["elbow"])
    flat = lambda v: nrm(v - ax * (v * ax).sum(1)[:, None])
    old, new = flat(axis), flat(np.broadcast_to([0., 0, 1], w.shape))
    R = rodrigues(ax * np.arctan2((ax * np.cross(old, new)).sum(1), (old * new).sum(1))[:, None])
    bar = ends_over_time(c, next(i for i, n in c.named().items() if n == "vertical_grip")).mean(1)
    bar = np.stack([np.interp(acts, c.acts, bar[:, k]) for k in range(3)], 1)
    goal = np.stack([bar[:, 0], bar[:, 1], np.full(len(S), .94)], 1)           # the fist ends just under the handle's hub
    step = goal - w - np.einsum("fij,fj->fi", R, M @ centre)
    turn_hand(rig, S, s, R)
    place_arm(rig, S, info, s, wrist=w + step)
    assert info[s]["short_mm"] < 1, "the working arm cannot reach the handle"
    return P, S, info


def grip_to_shoulder(rig, c, acts, P, S, info):
    """one-arm pulldown: the handle comes down in front of the working shoulder; it ended under the chin, the arm in the chest"""
    s = "l"
    hand, sh = joint(rig, S, "hand_" + s), joint(rig, S, "upperarm_" + s)
    out = nrm(sh - joint(rig, S, "upperarm_r"))
    down = .3 + .7 * (hand[:1, 2] - hand[:, 2]) / (hand[0, 2] - hand[-1, 2])       # already beside the head at the top
    step = (((sh - hand) * out).sum(1) * down)[:, None] * out * [1, 1, 0]
    place_arm(rig, S, info, s, wrist=hand + step)
    at = np.stack([np.interp(c.acts, acts, step[:, k]) for k in range(3)], 1)
    named, bx = c.named(), c.boxes()
    cable = next(i for i, n in named.items() if n == "cable_out_main")
    held = [i for i, r in enumerate(c.recs) if i != cable and len(r["pos"]) > 1 and bx[i][1][1] < 0]
    end = c.recs[cable]["pos"] - [[0, 0, 1]] * c.recs[cable]["s"]
    c.rigid(held, [i for i, (o, v, M) in enumerate(c.objs) if len(M) > 1 and M[0, 3, 1] < 0 and o["name"] != "cable_out_main"], np.eye(3), at)
    c.hold(cable)
    c.aim(cable, end + at, near=c.recs[cable]["pos"][0])
    return P, S, info


def forearms_stay(rig, c, acts, P, S, info):
    """wrist curls move the hand only: the wrists stay where they start, the forearms used to lift off the thighs"""
    step = {}
    for s in "lr":
        w = joint(rig, S, "hand_" + s)
        goal = np.repeat(w[:1], len(S), 0)
        step[s] = goal - w
        place_arm(rig, S, info, s, wrist=goal)
    moving = [i for i, r in enumerate(c.recs) if len(r["pos"]) > 1]        # one bar held by both hands
    at = np.stack([np.interp(c.acts, acts, ((step["l"] + step["r"]) / 2)[:, k]) for k in range(3)], 1)
    c.rigid(moving, [i for i, x in enumerate(c.objs) if len(x[2]) > 1], np.eye(3), at)
    return P, S, info


def single_arm_preacher_curl(rig, c, acts, P, S, info):
    """Seat the torso close and angled onto the preacher pad so the entire right upper arm rests flush down to near the bottom edge."""
    F = len(S)
    t = np.asarray(acts, float)
    P = P.copy()

    # Save reference right-hand + forearm pose from the unfitted clip so the hand-dumbbell grip stays 100% rigid.
    ref = F // 2
    w_ref = joint(rig, S, "hand_r")[ref].copy()
    el_ref = info["r"]["elbow"][ref].copy()
    f_ref = nrm(w_ref - el_ref)
    hand_r_bones = [j for j in rig.hand if rig.names[j].endswith("_r")]
    H_ref = S[ref:ref + 1, hand_r_bones].copy()
    ids_r = rig.OW[:, hand_r_bones].sum(1) > .3
    P_r_ref = P[ref:ref + 1, ids_r].copy()
    hand0_r_ref = info["hand0"][ref:ref + 1, 1].copy()

    # 1. Nudge arm_pad forward/slightly up (-3.6 cm Y, +0.8 cm Z) so chest, thighs, and upper-triceps clear
    #    cleanly while the entire right upper arm lies flush along the pad down toward its lower half;
    #    move pad_post along base and extend it up to stay solidly bolted to arm_pad.
    pad_shift = np.array([0.0, -.036, .008])
    c.rigid(c.pick("arm_pad"), c.objects("arm_pad"), np.eye(3), pad_shift)
    post_recs = c.pick("pad_post")
    post_objs = c.objects("pad_post")
    c.rigid(post_recs, post_objs, np.eye(3), np.array([0.0, pad_shift[1], 0.0]))
    for pi in post_recs:
        a, b = c.ends(pi)
        top, bot = (b, a) if b[2] > a[2] else (a, b)
        c.aim(pi, top + np.array([0.0, 0.0, pad_shift[2]]), near=bot)
    for idx in post_objs:
        o, v, M = c.objs[idx]
        M = M.copy()
        cur_h = np.ptp(v[:, 2]) * np.linalg.norm(M[:, 2, :3], axis=1)
        M[:, 2, :3] *= ((cur_h + pad_shift[2]) / np.maximum(cur_h, 1e-6))[:, None]
        c.objs[idx] = (o, v, M)

    # 1b. Raise seat (+1.22 cm) so glutes and upper thighs sit flush on the cushion (gap +0.75 mm, zero
    #     penetration so finish_pads keeps full thickness); extend seat_post straight up from base to seat.
    seat_shift = np.array([0.0, 0.0, .0122])
    c.rigid(c.pick("seat"), c.objects("seat"), np.eye(3), seat_shift)
    sp_recs = c.pick("seat_post")
    sp_objs = c.objects("seat_post")
    c.rigid(sp_recs, sp_objs, np.eye(3), np.array([0.0, seat_shift[1], 0.0]))
    for si in sp_recs:
        a, b = c.ends(si)
        top, bot = (b, a) if b[2] > a[2] else (a, b)
        c.aim(si, top + np.array([0.0, 0.0, seat_shift[2]]), near=bot)
    for idx in sp_objs:
        o, v, M = c.objs[idx]
        M = M.copy()
        cur_h = np.ptp(v[:, 2]) * np.linalg.norm(M[:, 2, :3], axis=1)
        M[:, 2, :3] *= ((cur_h + seat_shift[2]) / np.maximum(cur_h, 1e-6))[:, None]
        c.objs[idx] = (o, v, M)

    # Read updated arm_pad top-surface plane (normal pointing up-forward, slope pointing down-forward).
    from app3d_body_v7_contacts import pad_groups
    pad_g = next(g for g in pad_groups(c) if g["name"] == "arm_pad")
    pad_w = pad_g["w"]
    n_up = -pad_g["n0"] if pad_g["n0"][2] < 0 else pad_g["n0"]
    t_dn = nrm(np.cross(np.array([1.0, 0.0, 0.0]), n_up))
    if t_dn[2] > 0:
        t_dn = -t_dn
    top_d = float((pad_w @ n_up).max())

    # 2. Scoot pelvis slightly forward on the seat (-4.4 cm in Y, feet staying planted on the floor) and angle
    #    the upper body gently forward + turned toward the working right side so the right armpit hooks over
    #    the pad ridge while the chest stays cleanly behind the pad.
    ank_keep = {s: joint(rig, S, "foot_" + s).copy() for s in "lr"}
    hip_shift = np.array([0.0, -.044, 0.0])
    S[:, :, :3, 3] += hip_shift
    for s in "lr":
        info[s]["elbow"] = info[s]["elbow"] + hip_shift
        leg_to(rig, S, s, ank_keep[s])

    def rotate_chain(pivot_name, axis_vec, deg, bone_names):
        piv = joint(rig, S, pivot_name)
        R = rodrigues(np.broadcast_to(np.radians(deg) * np.asarray(axis_vec, float), (F, 3)))
        D = about(R, piv)
        for bn in bone_names:
            j = rig.ni[bn]
            S[:, j] = D @ S[:, j]

    upper_all = ["spine_01", "spine_02", "spine_03", "neck_01", "head",
                 "clavicle_l", "clavicle_r", "upperarm_l", "upperarm_r", "lowerarm_l", "lowerarm_r"]
    rotate_chain("pelvis", [1, 0, 0], 1.5, upper_all)
    rotate_chain("spine_01", [1, 0, 0], 1.5, upper_all[1:])
    rotate_chain("spine_02", [1, 0, 0], 2.0, upper_all[2:])
    rotate_chain("spine_01", [0, 0, 1], 8.0, upper_all[1:])
    rotate_chain("spine_02", [0, 0, 1], 8.0, upper_all[2:])
    rotate_chain("spine_03", [0, 0, 1], 8.0, upper_all[3:])
    rotate_chain("neck_01", [1, 0, 0], -3.0, ["neck_01", "head"])
    rotate_chain("neck_01", [0, 0, 1], -16.0, ["neck_01", "head"])
    rotate_chain("clavicle_r", [0, 0, 1], 20.0, ["clavicle_r", "upperarm_r"])

    # 3. Place working right upper arm flush along the sloped arm_pad from armpit down toward the lower edge.
    # Lock upperarm_r base rotation to frame 0 so the upper arm never twists around its bone axis during the curl.
    S[:, rig.ni["upperarm_r"]] = S[:1, rig.ni["upperarm_r"]]
    sh_r = joint(rig, S, "upperarm_r")
    upper_r, lower_r, hand_r = (rig.P[rig.ni[n + "r"]] for n in ("upperarm_", "lowerarm_", "hand_"))
    Lu, Lf = np.linalg.norm(lower_r - upper_r), np.linalg.norm(hand_r - lower_r)
    elbow_clear = .052
    sh_h = (sh_r @ n_up) - top_d
    dn_comp = np.clip((elbow_clear - sh_h) / Lu, -.35, .35)
    sl_comp = np.sqrt(np.maximum(1e-6, 1.0 - dn_comp ** 2))
    u_dir = sl_comp[:, None] * t_dn[None, :] + dn_comp[:, None] * n_up[None, :]
    elbow_r = sh_r + Lu * u_dir

    # Forearm curls smoothly in the YZ plane around the planted elbow:
    # start at -20 deg (soft protective bend above the 38 deg pad slope, clear of rack/cradle) -> end at +74 deg.
    phi = np.radians(-20.0 + 94.0 * t)
    fore_r = np.stack([np.zeros(F), -np.cos(phi), np.sin(phi)], 1)
    wrist_r = elbow_r + Lf * fore_r

    # Carry the pre-fitted supinated right hand + dumbbell rigidly from the unfitted reference pose.
    T = swing(np.repeat(f_ref[None], F, 0), fore_r, np.broadcast_to([1.0, 0.0, 0.0], fore_r.shape))
    D_r = about(T, np.repeat(w_ref[None], F, 0))
    D_r[:, :3, 3] += wrist_r - w_ref
    for i, j in enumerate(hand_r_bones):
        S[:, j] = D_r @ H_ref[:, i]
    P[:, ids_r] = P_r_ref
    info["hand0"][:, 1] = hand0_r_ref
    info["r"]["elbow"] = elbow_r
    place_arm(rig, S, info, "r", shoulder=sh_r, wrist=wrist_r)
    # Keep upperarm_r completely stationary (zero axial roll drift across the curl).
    S[:, rig.ni["upperarm_r"]] = S[:1, rig.ni["upperarm_r"]]

    # Apply the exact same rigid transform to the moving dumbbell parts.
    ref_c = int(round(np.interp(acts[ref], c.acts, np.arange(c.n))))
    idx = np.interp(c.acts, acts, np.arange(F)).round().astype(int)
    Dc = D_r[idx]
    moving_recs = [i for i, r in enumerate(c.recs) if len(r["pos"]) > 1]
    moving_objs = [i for i, (_, _, m) in enumerate(c.objs) if len(m) > 1]
    for i in moving_recs:
        c.recs[i]["pos"] = np.repeat(c.recs[i]["pos"][ref_c:ref_c + 1], c.n, 0)
        c.recs[i]["q"] = np.repeat(c.recs[i]["q"][ref_c:ref_c + 1], c.n, 0)
        c.recs[i]["s"] = np.repeat(c.recs[i]["s"][ref_c:ref_c + 1], c.n, 0)
        c.recs[i]["edited"] = True
    for i in moving_objs:
        o, v, m = c.objs[i]
        c.objs[i] = (o, v, np.repeat(m[ref_c:ref_c + 1], c.n, 0))
    c.rigid(moving_recs, moving_objs, Dc[:, :3, :3], Dc[:, :3, 3])

    # 4. Resting left arm: open hand resting lightly on the upper-left surface of arm_pad, forearm clearing the pad corner.
    hand_l_bones = [j for j in rig.hand if rig.names[j].endswith("_l")]
    ids_l = rig.OW[:, hand_l_bones].sum(1) > .3
    orig_l = info["hand0"][:, 0]
    P[:, ids_l] = np.einsum("fij,vj->fvi", orig_l[:, :3, :3], rig.O[ids_l]) + orig_l[:, None, :3, 3]
    top_face = (pad_w @ n_up) > (top_d - .005)
    p_ref = pad_w[top_face][np.argmin(pad_w[top_face] @ t_dn)].copy()
    p_ref[0] = .19
    wrist_l = np.broadcast_to(p_ref + .05 * t_dn + .034 * n_up, (F, 3)).copy()
    sh_l = joint(rig, S, "upperarm_l")
    elbow_l_hint = sh_l + np.array([.18, -.12, -.02])
    fingers_l = np.broadcast_to(nrm(t_dn + np.array([-.35, 0.0, 0.0])), (F, 3))
    palm_l = np.broadcast_to(-n_up, (F, 3))
    set_hand(rig, S, info, "l", wrist_l, elbow_l_hint, fingers_l, palm_l)
    return P, S, info


def preacher_arms(rig, c, acts, P, S, info):
    """the upper arms stay on the pad through the whole curl; seat meets the glutes/thighs cleanly"""
    step = {}
    for s in "lr":
        sh, w = joint(rig, S, "upperarm_" + s), joint(rig, S, "hand_" + s)
        old = info[s]["elbow"].copy()
        L1 = np.linalg.norm(old[0] - sh[0])
        new = sh + L1 * nrm(old[-1] + [0, 0, .008] - sh)
        step[s] = new - old
        info[s]["elbow"] = new
        place_arm(rig, S, info, s, wrist=w + step[s])
    carry(c, acts, step)
    seat_shift = np.array([0.0, 0.0, .0118])
    c.rigid(c.pick("seat"), c.objects("seat"), np.eye(3), seat_shift)
    sp_recs = c.pick("seat_post")
    sp_objs = c.objects("seat_post")
    c.rigid(sp_recs, sp_objs, np.eye(3), np.array([0.0, seat_shift[1], 0.0]))
    for si in sp_recs:
        a, b = c.ends(si)
        top, bot = (b, a) if b[2] > a[2] else (a, b)
        c.aim(si, top + np.array([0.0, 0.0, seat_shift[2]]), near=bot)
    for idx in sp_objs:
        o, v, M = c.objs[idx]
        M = M.copy()
        cur_h = np.ptp(v[:, 2]) * np.linalg.norm(M[:, 2, :3], axis=1)
        M[:, 2, :3] *= ((cur_h + seat_shift[2]) / np.maximum(cur_h, 1e-6))[:, None]
        c.objs[idx] = (o, v, M)
    return P, S, info


def ankle_cuff(rig, c, acts, P, S, info):
    """Replace the triangular hand grip with a cuff on the moving shin and a short two-point cable link."""
    from scipy.spatial.transform import Rotation

    ankle = joint(rig, S, "foot_r")
    z = nrm(joint(rig, S, "calf_r") - ankle)
    x = nrm(np.cross(z, [1., 0, 0]))
    y = np.cross(z, x)
    centre = ankle + .085 * z + .014 * y
    # Reuse the catalogue's oval belt mesh. Locate it by dimensions since part IDs change on rebuild.
    band = next(i for i, (v, _) in enumerate(c.cat) if len(v) == 384 and
                np.allclose(np.ptp(v, 0), [.36, .24, .12], atol=1e-4))
    grip, cap = c.pick("grip")
    c.hide([cap])
    c.recs[grip].update(pid=band, pos=centre, q=Rotation.from_matrix(np.stack([x, y, z], -1)).as_quat(),
                        s=np.tile([.049 / .18, .042 / .12, .045 / .12], (c.n, 1)), edited=True)
    eye = centre - .092 * y
    for name, sign in (("handle_link", 1), ("handle_link.001", -1)):
        anchor = centre - .035 * y + sign * .026 * x
        for i in c.pick(name):
            start = c.ends(i)[0]
            c.aim(i, start + eye - anchor, near=start)
            c.rigid([i], [], np.eye(3), anchor - start)
    for i in c.pick("cable.004"):
        c.aim(i, eye)
    return P, S, info


def standing_kickback_cuff(rig, c, acts, P, S, info):
    """Keep the starting kicking foot above the floor and replace the penetrating bar grip with a fitted ankle cuff."""
    from scipy.spatial.transform import Rotation

    # Lift the kicking right ankle smoothly near t=0 so the toes never dip below the floor (-28.1 mm -> >0 mm).
    t = np.asarray(acts, float)
    u = np.clip(1.0 - t / 0.46, 0.0, 1.0)
    lift = 0.065 * (u ** 1.35)
    ankle0 = joint(rig, S, "foot_r").copy()
    target = ankle0.copy()
    target[:, 2] += lift
    # Pull slightly backward (-Y) when lifting so the straight leg bends naturally forward at the knee.
    target[:, 1] -= 0.018 * (u ** 1.35)
    leg_to(rig, S, "r", target)

    # Fit the oval ankle cuff cleanly around the slim lower ankle and aim links straight toward the low pulley.
    ankle = joint(rig, S, "foot_r")
    z = nrm(joint(rig, S, "calf_r") - ankle)
    x_anat = nrm(np.cross(z, [1., 0, 0]))
    y_anat = np.cross(z, x_anat)
    centre = ankle + .082 * z + .004 * x_anat

    cab_recs = c.pick("cable.004")
    e0 = c.ends(cab_recs[0])
    pulley = e0[0] if e0[0, 1] > e0[1, 1] else e0[1]
    to_p = pulley - centre
    pull_dir = nrm(to_p - (to_p * z).sum(1)[:, None] * z)
    side_dir = nrm(np.cross(z, pull_dir))

    band = next(i for i, (v, _) in enumerate(c.cat) if len(v) == 384 and
                np.allclose(np.ptp(v, 0), [.36, .24, .12], atol=1e-4))
    grip, cap = c.pick("grip")
    c.hide([cap])
    c.recs[grip].update(pid=band, pos=centre, q=Rotation.from_matrix(np.stack([x_anat, y_anat, z], -1)).as_quat(),
                        s=np.tile([.058 / .18, .052 / .12, .045 / .12], (c.n, 1)), edited=True)
    eye = centre + .110 * pull_dir
    for name, sign in (("handle_link", 1), ("handle_link.001", -1)):
        anchor = centre + .050 * pull_dir + sign * .022 * side_dir
        for i in c.pick(name):
            start = c.ends(i)[0]
            c.aim(i, start + eye - anchor, near=start)
            c.rigid([i], [], np.eye(3), anchor - start)
    for i in cab_recs:
        c.aim(i, eye)
    return P, S, info


def hands_clear_track(rig, c, acts, P, S, info):
    """nudge both bracing hands off the adjustment track and column flanks (slightly lower so wrists stay clear of the head)"""
    for s, dx in (("l", -.012), ("r", .012)):
        place_arm(rig, S, info, s, wrist=joint(rig, S, "hand_" + s) + np.array([dx, -.022, -.040]))
    return P, S, info


def press_up_plate(rig, c, acts, P, S, info):
    """Slide both soles up the 45-degree plate beyond the lower crossbar and sit flush on top of the anti-slip ribs."""
    n = nrm(np.array([0., 1., -1.]))
    step = np.array([0., .055, .055]) + .008 * n
    for side in "lr":
        leg_to(rig, S, side, joint(rig, S, "foot_" + side) + step)
    return P, S, info


def bench_under_hips(rig, c, acts, P, S, info):
    """the bench moves 22 cm towards the feet so it carries the hips as well as the head"""
    c.rigid([i for i, r in enumerate(c.recs) if len(r["pos"]) == 1], [i for i, x in enumerate(c.objs) if len(x[2]) == 1], np.eye(3), [0, -.22, 0])
    # Lower the pelvis into the cushion, tapering the drop up the lumbar spine.
    for name, drop in (("pelvis", .034), ("spine_01", .020), ("spine_02", .006)):
        S[:, rig.ni[name], 2, 3] -= drop
    boxes = c.boxes()
    for side in "lr":
        hip = joint(rig, S, "thigh_" + side) - [0, 0, .034]
        leg_to(rig, S, side, joint(rig, S, "foot_" + side), hip=hip)
        # Keep the knuckles in line with the forearm; rotate the entire grip about the wrist.
        w = joint(rig, S, "hand_" + side)
        R = swing(joint(rig, S, "middle_01_" + side) - w, w - info[side]["elbow"], w)
        D = about(R, w)
        for j in rig.hand:
            if rig.names[j].endswith("_" + side):
                S[:, j] = D @ S[:, j]
        recs = [i for i, (lo, hi) in enumerate(boxes) if len(c.recs[i]["pos"]) > 1 and ((lo + hi)[0] > 0) == (side == "l")]
        objs = [i for i, (_, v, M) in enumerate(c.objs) if len(M) > 1 and
                ((v.mean(0) @ M[0, :3, :3] + M[0, 3, :3])[0] > 0) == (side == "l")]
        c.rigid(recs, objs, R, D[:, :3, 3])
    return P, S, info


def set_hand(rig, S, info, s, wrist, elbow, fingers, palm):
    """place an arm with its hand turned so the fingers point along `fingers` and the palm faces `palm` (f,3)"""
    h, mid, index, pinky = (rig.P[rig.ni[n + s]] for n in ("hand_", "middle_01_", "index_01_", "pinky_01_"))

    def frame(d, n):
        d = nrm(d)
        n = nrm(n - d * (n * d).sum(-1, keepdims=True))
        return np.stack([d, n, np.cross(d, n)], -1)
    n0 = np.cross(mid - h, pinky - index)
    n0 = n0 * (1 if n0[0] * (1 if s == "l" else -1) < 0 else -1)          # at rest the palms face the body
    R = frame(fingers, palm) @ frame(mid - h, n0).T
    D = np.tile(np.eye(4), (len(S), 1, 1))
    D[:, :3, :3], D[:, :3, 3] = R, wrist - R @ h
    for j in rig.hand:
        if rig.names[j].endswith("_" + s):
            S[:, j] = D
    info[s]["elbow"] = elbow
    place_arm(rig, S, info, s, wrist=wrist)


def arms_crossed(rig, c, acts, P, S, info):
    """arms folded on the chest, carried by the trunk; they used to stick out and pass through the handles and pad"""
    return fold(rig, S, P, info, {
        s: ([-.045 * m, -.25 - up * .6, 1.38 + up], [.21 * m, -.20 - up * .6, 1.33 + up * .5], [-m, .12, .55], [0, 1, 0])
        for s, m, up in (("l", 1, 0), ("r", -1, .055))})


def hands_on_chest(rig, c, acts, P, S, info):
    """crunches: both palms lie on the chest, the right arm over the left; the arms used to lie inside the chest"""
    return fold(rig, S, P, info, {
        "l": ([-0.018, -0.193, 1.379], [0.25, -0.289, 1.1], [-1.095, 1.0, 0.578], [0.493, 1.0, -0.424]),
        "r": ([-0.068, -0.279, 1.344], [-0.166, -0.35, 1.247], [0.283, 0.665, 0.586], [0.328, 1.0, -0.668]),
    })


def fold(rig, S, P, info, arms):
    """arms carried by the trunk; per side wrist, elbow hint, finger and palm direction on the resting body"""
    M = S[:, rig.ni["spine_03"]]
    at = lambda p: M[:, :3, :3] @ np.asarray(p, float) + M[:, :3, 3]
    way = lambda v: M[:, :3, :3] @ np.asarray(v, float)
    for s, (wrist, elbow, fingers, palm) in arms.items():
        set_hand(rig, S, info, s, at(wrist), at(elbow), way(fingers), way(palm))
    return P, S, info


def free_hand_on_thigh(rig, c, acts, P, S, info):
    """the hand that is not working braces on its thigh instead of hanging in the air"""
    front = nrm(S[:, rig.ni["spine_03"], :3, :3] @ np.array([0, -1., 0]))
    hip, knee = joint(rig, S, "thigh_l"), joint(rig, S, "calf_l")
    down = nrm(knee - hip)
    front = nrm(front - down * (front * down).sum(1)[:, None])
    out = S[:, rig.ni["spine_03"], :3, :3] @ np.array([1., 0, 0])            # the body's own left
    wrist = hip + .55 * (knee - hip) + .12 * front + .08 * out
    elbow = (joint(rig, S, "upperarm_l") + wrist) / 2 + .5 * out + .2 * front
    set_hand(rig, S, info, "l", wrist, elbow, down, -front)
    return P, S, info


RELAXED = dict(elbow=[-.028, -.020, -.323], wrist=[-.128, -.013, -.592], fingers=[-.344, -.268, -.900], palm=[.930, .033, -.365])


def relaxed_free_arm(rig, c, acts, P, S, info):
    """one-arm lifts: the resting hand is empty and open, hanging as in the one-arm lateral raise; it used to hold a dumbbell"""
    m0 = info["hand0"][:, 1]                                               # the hand points are copied: open them first
    w = np.clip((rig.OW[:, rig.hand][:, [rig.names[j].endswith("_r") for j in rig.hand]].sum(1) - .3) / .4, 0, 1)
    ids = np.flatnonzero(w)
    P = P.copy()
    rest = np.einsum("fij,vj->fvi", m0[:, :3, :3], rig.O[ids]) + m0[:, None, :3, 3]
    P[:, ids] += w[ids, None] * (rest - P[:, ids])
    sh = np.repeat(joint(rig, S, "upperarm_r")[:1], len(S), 0)
    at = lambda k: np.tile(RELAXED[k], (len(S), 1))
    set_hand(rig, S, info, "r", sh + at("wrist"), sh + at("elbow"), at("fingers"), at("palm"))
    bx = c.boxes()
    c.hide([i for i, (lo, hi) in enumerate(bx) if lo[0] + hi[0] < 0],
           [i for i, (_, v, M) in enumerate(c.objs) if (v @ M[0, :3, :3] + M[0, 3, :3])[:, 0].mean() < 0])
    return P, S, info


def pulley_at_shoulder(rig, c, acts, P, S, info):
    """reverse fly: the carriage stood at the top of the tower; four pin holes down the pulley is level with the hand"""
    drop = np.array([0, 0, -.72])
    lo, hi = np.array([-.25, -1.30, 1.90]), np.array([.10, -1.00, 2.15])
    named = c.named()
    inside = lambda a, b: (a > lo).all() and (b < hi).all()
    recs = [i for i, (a, b) in enumerate(c.boxes()) if inside(a, b) and named.get(i) != "height_detent"]
    objs = [i for i, (o, v, M) in enumerate(c.objs) if not o["name"].startswith("height_detent")
            and inside((v @ M[0, :3, :3] + M[0, 3, :3]).min(0), (v @ M[0, :3, :3] + M[0, 3, :3]).max(0))]
    cable = [i for i, n in named.items() if n == "elbow_fixed_outgoing"]
    pulley, handle = [], []
    for i in cable:                                                        # its two ends at every clip frame
        r = c.recs[i]
        v = c.cat[r["pid"]][0]
        A, t = c.rec_affine(r)
        k = int((np.ptp(v, 0) * np.abs(r["s"][0])).argmax())
        e = np.tile((v.max(0) + v.min(0)) / 2, (2, 1))
        e[0, k], e[1, k] = v[:, k].min(), v[:, k].max()
        w = np.einsum("ej,fjk->fek", e, A) + t[:, None]
        if np.ptp(w[:, 0], 0).max() > np.ptp(w[:, 1], 0).max():
            w = w[:, ::-1]
        pulley, handle = w[0, 0], w[:, 1]
    low = pulley + drop
    for i in cable:
        c.hold(i)
        c.rigid([i], [], np.eye(3), drop)
        c.aim(i, handle, near=low)
    for i, n in named.items():                                             # the run down from the top pulley grows with it
        if n == "cable.003":
            c.aim(i, low, near=low + [0, 0, .95])
    c.rigid(recs, objs, np.eye(3), drop)
    stack_follows(c, np.linalg.norm(handle - low, axis=1))
    return P, S, info


def crunch_rope_clear(dy, dz):
    """shift standing/seated cable-crunch rope and hands forward and slightly up so rope_block and cords clear the head"""
    def fix(rig, c, acts, P, S, info):
        d = np.array([0., dy, dz])
        for s in "lr":
            place_arm(rig, S, info, s, wrist=joint(rig, S, "hand_" + s) + d)
        named = c.named()
        rope_prefixes = ("rope_ball", "rope_block", "rope_cord", "rope_grip", "carabiner")
        recs = [i for i, n in named.items() if n.split(".")[0] in rope_prefixes]
        objs = [i for i, (o, _, _) in enumerate(c.objs) if o["name"].split(".")[0] in rope_prefixes]
        c.rigid(recs, objs, np.eye(3), d)
        for i, n in named.items():
            if n in ("cable", "cable.003") and len(c.recs[i]["pos"]) > 1:
                run = ends_over_time(c, i)
                k = int(np.ptp(run[:, 1], 0).sum() > np.ptp(run[:, 0], 0).sum())
                pulley, tip = run[0, 1 - k], run[:, k] + d
                c.hold(i)
                c.aim(i, tip, near=pulley)
        return P, S, info
    return fix


def dumbbell_triceps_extension(rig, c, acts, P, S, info):
    """Hold one rigid vertical dumbbell behind the head with both palms cupping the underside of the top hex plate."""
    from scipy.spatial.transform import Rotation

    F = len(S)
    t = np.asarray(acts, float)
    P = P.copy()

    # Rigid dumbbell dimensions (frame-0 handle & hex heads, constant across all frames).
    handle_len, handle_dia = .185, .040
    head_dia, head_th, head_off = .1632, .080, .1175
    face_z_off = head_off - head_th / 2.0  # +0.0775 m above dumbbell center (underside of top plate)

    # Elbows stay tucked beside the head; forearms swing deep behind the neck/upper back (-64 deg) to overhead (+76 deg).
    upper_l, lower_l, hand_l = (rig.P[rig.ni[n + "l"]] for n in ("upperarm_", "lowerarm_", "hand_"))
    Lu, Lf = np.linalg.norm(lower_l - upper_l), np.linalg.norm(hand_l - lower_l)
    elbow_x = .158
    wrist_x = .088
    u_pitch = np.radians(1.0)
    phi = np.radians(-64.0 + 140.0 * t)  # -64 deg (deep behind neck/upper back) -> +76 deg (soft overhead lockout)
    inward_yaw = np.radians(18.0)

    wrists = {}
    for side, sign in (("l", 1.0), ("r", -1.0)):
        sh = joint(rig, S, "upperarm_" + side)
        dx_u = sign * elbow_x - sh[:, 0]
        u_yz = np.sqrt(np.maximum(1e-6, Lu ** 2 - dx_u ** 2))
        elbow = sh + np.stack([dx_u, -u_yz * np.sin(u_pitch), u_yz * np.cos(u_pitch)], 1)

        dx_f = sign * wrist_x - elbow[:, 0]
        f_yz = np.sqrt(np.maximum(1e-6, Lf ** 2 - dx_f ** 2))
        wrist = elbow + np.stack([dx_f, f_yz * np.cos(phi), f_yz * np.sin(phi)], 1)
        wrists[side] = wrist

        # Sculpt open rest hand: flat palm under top plate, thumb tucked slightly forward-inward in front of the
        # handle without crossing midline, distal fingertips gently cupping up toward the top hex plate rim.
        h, mid, index, pinky = (rig.P[rig.ni[n + side]] for n in ("hand_", "middle_01_", "index_01_", "pinky_01_"))
        fwd0 = nrm(mid - h)
        palm0 = nrm(np.cross(fwd0, pinky - index))
        if palm0[0] * sign > 0:
            palm0 = -palm0
        ax0 = np.cross(fwd0, palm0)  # ax0 x fwd0 == +palm0 on both sides

        pts = rig.O.copy()
        # Keep thumbs cleanly in front of the handle (y < -0.020) and clear of the midline (x_l > 0, x_r < 0).
        th_piv = rig.P[rig.ni["thumb_01_" + side]]
        th_w = rig.OW[:, [rig.ni[f"thumb_0{k}_{side}"] for k in (1, 2, 3)]].sum(1)
        r_th = rodrigues(np.radians(-20.0) * sign * palm0) @ rodrigues(np.radians(-8.0) * ax0)
        pts = pts + th_w[:, None] * ((pts - th_piv) @ r_th.T - (pts - th_piv))
        # Keep proximal phalanges flat beneath the top plate; gently cup distal fingertips (+ax0 -> +palm0) around the rim.
        for digit in ("index", "middle", "ring", "pinky"):
            for k_idx, deg in ((2, 10.0), (3, 18.0)):
                piv = rig.P[rig.ni[f"{digit}_0{k_idx}_{side}"]]
                w = rig.OW[:, [rig.ni[f"{digit}_0{j}_{side}"] for j in range(k_idx, 4)]].sum(1)
                rc = rodrigues(np.radians(deg) * ax0)
                pts = pts + w[:, None] * ((pts - piv) @ rc.T - (pts - piv))

        hand_bones = [j for j in rig.hand if rig.names[j].endswith("_" + side)]
        ids = rig.OW[:, hand_bones].sum(1) > .3
        orig = info["hand0"][:, 0 if side == "l" else 1]
        P[:, ids] = np.einsum("fij,vj->fvi", orig[:, :3, :3], pts[ids]) + orig[:, None, :3, 3]

        # Orient palm upward (+Z) with fingers pointing back (+Y) and slightly inward toward the midline.
        fingers = np.broadcast_to(np.array([-sign * np.sin(inward_yaw), np.cos(inward_yaw), 0.0]), (F, 3))
        palm = np.broadcast_to(np.array([0.0, 0.0, 1.0]), (F, 3))
        ax_w = np.cross(fingers, palm)
        R_hand = np.stack([fingers, palm, ax_w], -1) @ np.stack([fwd0, palm0, ax0])
        D_hand = np.tile(np.eye(4), (F, 1, 1))
        D_hand[:, :3, :3] = R_hand
        D_hand[:, :3, 3] = wrist - np.einsum("fij,j->fi", R_hand, h)
        for j in hand_bones:
            S[:, j] = D_hand
        info[side]["elbow"] = elbow
        place_arm(rig, S, info, side, wrist=wrist)

    # Rigid vertical dumbbell carried directly on top of the palms.
    w_mid = (wrists["l"] + wrists["r"]) / 2.0
    w_mid_c = play(w_mid[:, None], acts, c.acts)[:, 0]
    db_center = np.stack([np.zeros(c.n), w_mid_c[:, 1] + .108, w_mid_c[:, 2] + .0185 - face_z_off], 1)
    q_vert = np.tile(Rotation.identity().as_quat(), (c.n, 1))

    part_specs = {
        "handle": (db_center, np.tile([handle_dia, handle_dia, handle_len], (c.n, 1)), .020, handle_len),
        "dumbbell_head_-1": (db_center + [0.0, 0.0, -head_off], np.tile([head_dia, head_dia, head_th], (c.n, 1)), .095, head_th),
        "dumbbell_head_1": (db_center + [0.0, 0.0, +head_off], np.tile([head_dia, head_dia, head_th], (c.n, 1)), .095, head_th),
    }
    named = c.named()
    for i, name in named.items():
        if name in part_specs:
            pos, scale, _, _ = part_specs[name]
            c.recs[i].update(pos=pos.copy(), q=q_vert.copy(), s=scale.copy(), edited=True)
    for idx, (o, v, M) in enumerate(c.objs):
        name = o["name"]
        if name in part_specs:
            pos, _, rad, hz = part_specs[name]
            Mn = np.tile(np.eye(4), (c.n, 1, 1))
            Mn[:, 0, 0] = rad
            Mn[:, 1, 1] = rad
            Mn[:, 2, 2] = hz
            Mn[:, 3, :3] = pos - np.array([0.0, 0.0, hz / 2.0])
            c.objs[idx] = (o, v, Mn)
    c.dirty = True
    return P, S, info


def barbell_clear_back(dist=.032):
    """lift a back-loaded barbell and both hands along the upper-back outward normal so the shaft clears V7 traps/upperarms"""
    def fix(rig, c, acts, P, S, info):
        back = nrm(S[:, rig.ni["spine_03"], :3, :3] @ np.array([0., 1., .25]))
        step = back * dist
        for s in "lr":
            place_arm(rig, S, info, s, wrist=joint(rig, S, "hand_" + s) + step)
        at = np.stack([np.interp(c.acts, acts, step[:, k]) for k in range(3)], 1)
        moving = [i for i, r in enumerate(c.recs) if len(r["pos"]) > 1]
        mobjs = [i for i, x in enumerate(c.objs) if len(x[2]) > 1]
        c.rigid(moving, mobjs, np.eye(3), at)
        return P, S, info
    return fix


def goblet_clear_chest(rig, c, acts, P, S, info):
    """Hold the vertical dumbbell close in front of the chest with both palms cupping the underside of the top hex head and elbows tucked."""
    F = len(S)
    P = P.copy()

    # Keep the 5-part vertical dumbbell rigid and shift it cleanly close in front of the upper chest (no chest clash).
    d_db = np.array([0.0, -.048, -.085])
    moving = [i for i, r in enumerate(c.recs) if len(r["pos"]) > 1]
    mobjs = [i for i, x in enumerate(c.objs) if len(x[2]) > 1]
    c.rigid(moving, mobjs, np.eye(3), d_db)

    # Read moved top-head underside center per body frame.
    named = c.named()
    top_i = max([i for i, n in named.items() if n == "rubber_hex_head"], key=lambda i: c.recs[i]["pos"][0, 2])
    top_pos_c = c.recs[top_i]["pos"]
    top_pos = play(top_pos_c[:, None], acts, acts)[:, 0] if len(top_pos_c) == F else np.stack(
        [np.interp(acts, c.acts, top_pos_c[:, k]) for k in range(3)], 1
    )
    # Underside of top hex head (thickness 0.096 m -> half = 0.048 m).
    face_c = top_pos - np.array([0.0, 0.0, .048])

    upper_l, lower_l, hand_l = (rig.P[rig.ni[n + "l"]] for n in ("upperarm_", "lowerarm_", "hand_"))
    Lu, Lf = np.linalg.norm(lower_l - upper_l), np.linalg.norm(hand_l - lower_l)

    for side, sign in (("l", 1.0), ("r", -1.0)):
        sh = joint(rig, S, "upperarm_" + side)
        # Wrists sit symmetrically beside/behind the handle just below the underside of the top hex head.
        wrist = face_c + np.array([sign * .083, .058, -.027])

        # Solve exact 2-bone elbow pointing straight down and tucked near the ribs (not flared out to the sides).
        chord = wrist - sh
        d = np.linalg.norm(chord, axis=1)
        u = chord / np.maximum(d, 1e-6)[:, None]
        dd = np.clip(d, abs(Lu - Lf) + 1e-4, Lu + Lf - 1e-4)
        along = (Lu ** 2 + dd ** 2 - Lf ** 2) / (2.0 * dd)
        out = np.sqrt(np.maximum(0.0, Lu ** 2 - along ** 2))
        hint = np.broadcast_to(nrm(np.array([sign * .14, -.12, -1.0])), (F, 3))
        perp = nrm(hint - (hint * u).sum(1)[:, None] * u)
        elbow = sh + along[:, None] * u + out[:, None] * perp

        # Sculpt open rest hand cupping gently upward around the top hex head bevel.
        h, mid, index, pinky = (rig.P[rig.ni[n + side]] for n in ("hand_", "middle_01_", "index_01_", "pinky_01_"))
        fwd0 = nrm(mid - h)
        palm0 = nrm(np.cross(fwd0, pinky - index))
        if palm0[0] * sign > 0:
            palm0 = -palm0
        ax0 = np.cross(fwd0, palm0)  # ax0 x fwd0 == +palm0 on both sides

        pts = rig.O.copy()
        for digit in ("index", "middle", "ring", "pinky"):
            for k_idx, deg in ((2, 16.0), (3, 24.0)):
                piv = rig.P[rig.ni[f"{digit}_0{k_idx}_{side}"]]
                w = rig.OW[:, [rig.ni[f"{digit}_0{j}_{side}"] for j in range(k_idx, 4)]].sum(1)
                rc = rodrigues(np.radians(deg) * ax0)
                pts = pts + w[:, None] * ((pts - piv) @ rc.T - (pts - piv))
        th_piv = rig.P[rig.ni["thumb_01_" + side]]
        th_w = rig.OW[:, [rig.ni[f"thumb_0{k}_{side}"] for k in (1, 2, 3)]].sum(1)
        r_th = rodrigues(np.radians(-14.0) * sign * palm0) @ rodrigues(np.radians(10.0) * ax0)
        pts = pts + th_w[:, None] * ((pts - th_piv) @ r_th.T - (pts - th_piv))

        hand_bones = [j for j in rig.hand if rig.names[j].endswith("_" + side)]
        ids = rig.OW[:, hand_bones].sum(1) > .3
        orig = info["hand0"][:, 0 if side == "l" else 1]
        P[:, ids] = np.einsum("fij,vj->fvi", orig[:, :3, :3], pts[ids]) + orig[:, None, :3, 3]

        # Palms cup upward and slightly inward against the underside/side of the top hex head; fingers point forward.
        fingers = np.broadcast_to(nrm(np.array([-sign * .04, -.96, .26])), (F, 3))
        palm_raw = np.broadcast_to(nrm(np.array([-sign * .46, 0.0, .89])), (F, 3))
        palm = nrm(palm_raw - (palm_raw * fingers).sum(1)[:, None] * fingers)
        ax_w = np.cross(fingers, palm)
        R_hand = np.stack([fingers, palm, ax_w], -1) @ np.stack([fwd0, palm0, ax0])
        D_hand = np.tile(np.eye(4), (F, 1, 1))
        D_hand[:, :3, :3] = R_hand
        D_hand[:, :3, 3] = wrist - np.einsum("fij,j->fi", R_hand, h)
        for j in hand_bones:
            S[:, j] = D_hand
        info[side]["elbow"] = elbow
        place_arm(rig, S, info, side, wrist=wrist)

    return P, S, info


def feet_on_platform(z_top, sides="lr"):
    """raise foot soles cleanly onto a horizontal platform or step surface at height z_top"""
    def fix(rig, c, acts, P, S, info):
        Q = rig.pose(P, S, info)
        for s in sides:
            fi, bi = rig.ni["foot_" + s], rig.ni["ball_" + s]
            ids = np.flatnonzero(rig.VW[:, [fi, bi]].sum(1) > .8)
            ids = ids[(rig.V[ids, 0] > 0) == (s == "l")]
            dz = np.maximum(0., (z_top + .003) - Q[:, ids, 2].min(1))
            if dz.max() > 1e-4:
                step = np.zeros((len(S), 3))
                step[:, 2] = dz
                leg_to(rig, S, s, joint(rig, S, "foot_" + s) + step)
        return P, S, info
    return fix


def bench_hinge_clear(rig, c, acts, P, S, info):
    """tuck the incline bench's steel hinge and top of hinge_post 3.2 cm down beneath the cushion seam"""
    drop = np.array([0., 0., -.032])
    named = c.named()
    h_recs = [i for i, n in named.items() if n == "hinge"]
    h_objs = [i for i, (o, _, _) in enumerate(c.objs) if o["name"].split(".")[0] == "hinge"]
    if h_recs or h_objs:
        c.rigid(h_recs, h_objs, np.eye(3), drop)
    for i, n in named.items():
        if n == "hinge_post":
            a, b = c.ends(i)
            top, bot = (b, a) if b[2] > a[2] else (a, b)
            c.aim(i, top + drop, near=bot)
    return P, S, info


def step_up_clear_box(rig, c, acts, P, S, info):
    """lift the step-up body and held dumbbells 2.0 cm so soles sit flush on both floor and plyo box top_panel"""
    dz = .020
    S[:, :, 2, 3] += dz
    for s in "lr":
        info[s]["elbow"][:, 2] += dz
    moving = [i for i, r in enumerate(c.recs) if len(r["pos"]) > 1]
    mobjs = [i for i, x in enumerate(c.objs) if len(x[2]) > 1]
    c.rigid(moving, mobjs, np.eye(3), np.array([0., 0., dz]))
    return P, S, info


def feet_clear_crossfoot(rig, c, acts, P, S, info):
    """slide both seated feet 7.5 cm forward so heels plant on the floor clear of the bench front crossfoot"""
    for s in "lr":
        leg_to(rig, S, s, joint(rig, S, "foot_" + s) + np.array([0., -.075, 0.]))
    return P, S, info


def pallof_align_and_face(dx=-1.15):
    """align the Pallof press stance with the pulley so the cable pulls perpendicular in front of the chest, clearing arm and torso"""
    def fix(rig, c, acts, P, S, info):
        d = np.array([dx, 0., 0.])
        S[:, :, 0, 3] += dx
        for s in "lr":
            info[s]["elbow"][:, 0] += dx
        # Tuck the left elbow slightly down so the left forearm passes cleanly below the stirrup links while holding the grip.
        sh_l, wr_l, el_l = joint(rig, S, "upperarm_l"), joint(rig, S, "hand_l"), info["l"]["elbow"]
        ax_l = nrm(wr_l - sh_l)
        v_l = nrm(el_l - sh_l - ax_l * ((el_l - sh_l) * ax_l).sum(1)[:, None])
        sign_l = -1. if np.cross(ax_l, v_l)[:, 2].mean() >= 0 else 1.
        place_arm(rig, S, info, "l", wrist=wr_l + np.array([0., -.022, -.028]), turn=np.full(len(S), sign_l * np.radians(24.)))
        named = c.named()
        of = lambda name: [i for i, n in named.items() if n.split(".")[0] == name]
        grip, links, eye, car = of("grip"), of("handle_link"), of("handle_eye_bar"), of("carabiner")
        cables = [i for i in of("cable") if len(c.recs[i]["pos"]) > 1]
        bar0 = ends_over_time(c, grip[0])
        G0 = bar0.mean(1)
        cdist = {i: min(np.linalg.norm(ends_over_time(c, i)[0, j] - G0[0]) for j in (0, 1)) for i in cables}
        cable_i = min(cables, key=cdist.get)
        out_cables = [i for i in cables if cdist[i] <= cdist[cable_i] + .02]
        run = ends_over_time(c, cable_i)
        k = int(np.ptp(run[:, 1], 0).sum() > np.ptp(run[:, 0], 0).sum())
        pulley, ring0 = run[0, 1 - k], run[:, k]
        G = G0 + d
        ax = nrm(bar0[:, 1] - bar0[:, 0])
        flat = lambda v: nrm(v - ax * (v * ax).sum(1)[:, None])
        old, new = flat(ring0 - G0), flat(pulley - G)
        turn = np.unwrap(np.arctan2((ax * np.cross(old, new)).sum(1), (old * new).sum(1)))
        R = rodrigues(ax * turn[:, None])
        t = G - np.einsum("fij,fj->fi", R, G0)
        parts = ("grip", "handle_link", "handle_eye_bar", "carabiner")
        moving = [i for i, (o, _, M) in enumerate(c.objs) if len(M) > 1 and o["name"].split(".")[0] in parts]
        c.rigid([*grip, *links, *eye, *car], moving, R, t)
        end = np.einsum("fij,fj->fi", R, ring0) + t
        for ci in out_cables:
            c.hold(ci)
            c.aim(ci, end, near=pulley)
        try:
            stack_follows(c, np.linalg.norm(end - pulley, axis=1))
        except AssertionError:
            pass
        return P, S, info
    return fix


def zercher_barbell_clear(rig, c, acts, P, S, info):
    """seat the Zercher barbell cleanly on the front of the elbow crook and clear of the thighs at the bottom"""
    step = S[:, rig.ni["spine_03"], :3, :3] @ np.array([0., -.062, .072])
    at = np.stack([np.interp(c.acts, acts, step[:, k]) for k in range(3)], 1)
    moving = [i for i, r in enumerate(c.recs) if len(r["pos"]) > 1]
    mobjs = [i for i, x in enumerate(c.objs) if len(x[2]) > 1]
    c.rigid(moving, mobjs, np.eye(3), at)
    return P, S, info


def clean_front_rack(ramp_in, ramp_out, d_rack, el_dz=-.012, hand_tilt_deg=0.0):
    """Catch the barbell on the anterior delts (collarbone height) with nearly horizontal forward upper arms."""
    def smoothstep(x):
        x = np.clip(x, 0.0, 1.0)
        return x * x * (3.0 - 2.0 * x)

    def env(u):
        w = smoothstep((u - ramp_in[0]) / max(ramp_in[1] - ramp_in[0], 1e-6))
        if ramp_out is not None:
            w = w * (1.0 - smoothstep((u - ramp_out[0]) / max(ramp_out[1] - ramp_out[0], 1e-6)))
        return w

    def fix(rig, c, acts, P, S, info):
        F = len(S)
        w = env(np.asarray(acts, float))
        # Lift and whip elbows forward first, then tuck (+Y) onto the collarbone so the bar clears chest/forearms during turnover.
        w_vec = np.stack([w, w * w, w], 1)
        step_body = w_vec * np.asarray(d_rack, float)
        wr_mid0 = 0.5 * (joint(rig, S, "hand_l") + joint(rig, S, "hand_r"))
        wr_mid = wr_mid0 + step_body

        # Optional rigid pitch around X through the wrists so the bar seats on the collarbone while keeping grip locked.
        wc = env(np.asarray(c.acts, float))
        wc_vec = np.stack([wc, wc * wc, wc], 1)
        step_c = wc_vec * np.asarray(d_rack, float)
        moving_recs = [i for i, r in enumerate(c.recs) if len(r["pos"]) > 1]
        moving_objs = [i for i, (_, _, m) in enumerate(c.objs) if len(m) > 1]
        if abs(hand_tilt_deg) > 1e-3:
            ang_b = w * np.radians(hand_tilt_deg)
            R_b = rodrigues(np.outer(ang_b, [1.0, 0.0, 0.0]))
            ang_c = wc * np.radians(hand_tilt_deg)
            R_c = rodrigues(np.outer(ang_c, [1.0, 0.0, 0.0]))
            piv_c = np.stack([np.interp(c.acts, acts, wr_mid[:, k]) for k in range(3)], 1)
            piv0_c = np.stack([np.interp(c.acts, acts, wr_mid0[:, k]) for k in range(3)], 1)
            # x_new = R_c @ (x + step_c - piv_c) + piv_c = R_c @ (x - piv0_c) + piv_c
            t_c = piv_c - np.einsum("fij,fj->fi", R_c, piv0_c)
            c.rigid(moving_recs, moving_objs, R_c, t_c)
            for side in "lr":
                turn_hand(rig, S, side, R_b)
        else:
            c.rigid(moving_recs, moving_objs, np.eye(3), step_c)

        Lu = np.linalg.norm(rig.P[rig.ni["lowerarm_l"]] - rig.P[rig.ni["upperarm_l"]])
        Lf = np.linalg.norm(rig.P[rig.ni["hand_l"]] - rig.P[rig.ni["lowerarm_l"]])

        for side, sign in (("l", 1.0), ("r", -1.0)):
            sh = joint(rig, S, "upperarm_" + side)
            wr = joint(rig, S, "hand_" + side) + step_body
            old_el = info[side]["elbow"].copy()

            # Exact 2-bone IK elbow circle: solve closed-form for forward (-Y) upper arm at height sh_z + el_dz.
            chord = wr - sh
            d = np.linalg.norm(chord, axis=1)
            u = chord / np.maximum(d, 1e-6)[:, None]
            dd = np.clip(d, abs(Lu - Lf) + 1e-4, Lu + Lf - 1e-4)
            along = (Lu ** 2 + dd ** 2 - Lf ** 2) / (2.0 * dd)
            r_ring = np.sqrt(np.maximum(0.0, Lu ** 2 - along ** 2))
            c_ring = sh + along[:, None] * u

            # Orthonormal basis on the elbow circle: e1 is horizontal pointing forward (-Y), e2 points upward (+Z).
            e1 = np.cross(u, np.broadcast_to([0.0, 0.0, 1.0], u.shape))
            e1_n = np.linalg.norm(e1, axis=1, keepdims=True)
            e1 = np.where(e1_n > 1e-6, e1 / np.maximum(e1_n, 1e-6), np.array([0.0, -1.0, 0.0]))
            e1 = np.where(e1[:, 1:2] > 0.0, -e1, e1)
            e2 = nrm(np.cross(u, e1))
            e2 = np.where(e2[:, 2:3] < 0.0, -e2, e2)
            sin_th = np.clip((sh[:, 2] + el_dz - c_ring[:, 2]) / np.maximum(r_ring * e2[:, 2], 1e-6), -.98, .98)
            cos_th = np.sqrt(np.maximum(0.0, 1.0 - sin_th ** 2))
            p_goal = cos_th[:, None] * e1 + sin_th[:, None] * e2

            p_old = old_el - sh
            p_old = nrm(p_old - (p_old * u).sum(1)[:, None] * u)

            # Rotate smoothly along the circle (always whipping underneath/forward, never over the top of the bar).
            q_old = np.cross(u, p_old)
            ang = np.arctan2((q_old * p_goal).sum(1), (p_old * p_goal).sum(1))
            mid_dir = np.cos(ang / 2)[:, None] * p_old + np.sin(ang / 2)[:, None] * q_old
            flip = mid_dir[:, 2] > .35
            ang = np.where(flip, ang - np.sign(ang) * 2.0 * np.pi, ang)

            p_blend = np.cos(w * ang)[:, None] * p_old + np.sin(w * ang)[:, None] * q_old
            # Move wrist first so x0 == x, then set the exact target elbow on the 2-bone circle.
            place_arm(rig, S, info, side, wrist=wr)
            info[side]["elbow"] = c_ring + r_ring[:, None] * p_blend
            place_arm(rig, S, info, side)

        return P, S, info
    return fix


def barbell_clear_front(dy=-.042, dz=.042):
    """shift a front-racked barbell forward/up onto the anterior delts while wrists stay tucked underneath so shaft clears torso, delts, and forearms"""
    def fix(rig, c, acts, P, S, info):
        step = S[:, rig.ni["spine_03"], :3, :3] @ np.array([0., dy, dz])
        at = np.stack([np.interp(c.acts, acts, step[:, k]) for k in range(3)], 1)
        moving = [i for i, r in enumerate(c.recs) if len(r["pos"]) > 1]
        mobjs = [i for i, x in enumerate(c.objs) if len(x[2]) > 1]
        c.rigid(moving, mobjs, np.eye(3), at)
        return P, S, info
    return fix


def upright_row_db_clear(rig, c, acts, P, S, info):
    """raise both elbows slightly along the shoulder-wrist axis and shift dumbbells slightly forward so outer hex heads clear the forearms"""
    for s in "lr":
        sh = joint(rig, S, "upperarm_" + s)
        wr = joint(rig, S, "hand_" + s)
        el = info[s]["elbow"]
        ax = nrm(wr - sh)
        # Positive turn raises the elbow (+Z) for whichever side we're on
        v = nrm(el - sh - ax * ((el - sh) * ax).sum(1)[:, None])
        w = np.cross(ax, v)
        sign = 1. if w[:, 2].mean() >= 0 else -1.
        place_arm(rig, S, info, s, turn=np.full(len(S), sign * np.radians(22.)))
    return P, S, info


def leg_press_calf_clear(rig, c, acts, P, S, info):
    """lift both feet along the 45-degree sled plate normal so the balls of the feet rest flush on top of the plate and ribs"""
    n = nrm(np.array([0., 1., -1.]))
    step = .020 * n
    for s in "lr":
        leg_to(rig, S, s, joint(rig, S, "foot_" + s) + step)
    return P, S, info


def russian_twist_arms_clear(rig, c, acts, P, S, info):
    """hold both hands slightly forward and up so elbows/forearms clear the thighs and ribs through the twist"""
    d = np.array([0., .05, .12])
    for s, sign in (("l", 1), ("r", -1)):
        turn = np.full(len(S), np.radians(20 * sign))
        place_arm(rig, S, info, s, wrist=joint(rig, S, "hand_" + s) + d, turn=turn)
    return P, S, info


def cable_front_raise_away(cx=0., cy=-.54, widen=.08, hand_dx=0., hand_dy=0., hand_dz=0., elbow_turn=0.):
    """face away from the low cable tower and straddle the cable cleanly between the legs so the bar/hand clears the post"""
    def fix(rig, c, acts, P, S, info):
        pelv0 = joint(rig, S, "pelvis")[0]
        Rz = np.diag([-1., -1., 1.])
        t = np.array([cx, cy, 0.]) - Rz @ np.array([pelv0[0], pelv0[1], 0.])
        P = P @ Rz.T + t
        S, info = rig.skeleton(P)
        for s in "lr":
            f = joint(rig, S, "foot_" + s)
            out_s = 1. if f[0, 0] > cx else -1.
            leg_to(rig, S, s, f + np.array([out_s * widen, 0., 0.]))
        hand_d = np.array([hand_dx, hand_dy, hand_dz])
        if hand_dx or hand_dy or hand_dz or elbow_turn:
            place_arm(rig, S, info, "l", wrist=joint(rig, S, "hand_l") + hand_d,
                      turn=(np.full(len(S), np.radians(elbow_turn)) if elbow_turn else None))
        named = c.named()
        of = lambda *names: [i for i, n in named.items() if n.split(".")[0] in names]
        grip_recs = of("bar", "grip")
        link_recs = of("handle_stem", "handle_link")
        grip_objs = [i for i, (o, _, _) in enumerate(c.objs) if o["name"].split(".")[0] in ("bar", "grip")]
        link_objs = [i for i, (o, _, _) in enumerate(c.objs) if o["name"].split(".")[0] in ("handle_stem", "handle_link")]
        cables = [i for i in of("cable") if len(c.recs[i]["pos"]) > 1]
        run0 = ends_over_time(c, cables[0])
        k = int(np.ptp(run0[:, 1], 0).sum() > np.ptp(run0[:, 0], 0).sum())
        pulley, eye0 = run0[0, 1 - k], run0[:, k]
        bar0 = ends_over_time(c, grip_recs[0])
        G0, ax0 = bar0.mean(1), nrm(bar0[:, 1] - bar0[:, 0])
        t_h = t + hand_d
        c.rigid([*grip_recs, *link_recs], [*grip_objs, *link_objs], Rz, t_h)
        G, ax, eye_rot = G0 @ Rz.T + t_h, ax0 @ Rz.T, eye0 @ Rz.T + t_h
        flat = lambda v: nrm(v - ax * (v * ax).sum(1)[:, None])
        old_dir, new_dir = flat(eye_rot - G), flat(pulley - G)
        turn = np.unwrap(np.arctan2((ax * np.cross(old_dir, new_dir)).sum(1), (old_dir * new_dir).sum(1)))
        R_turn = rodrigues(ax * turn[:, None])
        t_turn = G - np.einsum("fij,fj->fi", R_turn, G)
        c.rigid(link_recs, link_objs, R_turn, t_turn)
        eye = np.einsum("fij,fj->fi", R_turn, eye_rot) + t_turn
        for ci in cables:
            c.hold(ci)
            c.aim(ci, eye, near=pulley)
        stack_follows(c, np.linalg.norm(eye - pulley, axis=1))
        return P, S, info
    return fix


def grasp(rig, P, S, info, side, wrist, fingers, palm, radius, offset, curl=False):
    """Fit one closed hand to the shaft in wrist coordinates and carry that grip through the rep."""
    from types import SimpleNamespace
    from build_v5_hand_viewer_copy import fit_hand

    sign = 1 if side == "l" else -1
    h, mid, index, pinky = (rig.P[rig.ni[n + side]] for n in ("hand_", "middle_01_", "index_01_", "pinky_01_"))
    forward = nrm(mid - h)
    normal = nrm(np.cross(forward, pinky - index))
    normal *= -np.sign(normal[0] * sign)
    axis = np.cross(forward, normal)
    centre = h + offset[0] * forward + offset[1] * normal + .010 * sign * axis
    bone = info["hand0"][0, "lr".index(side)]
    rotation = bone[None, :3, :3].transpose(0, 2, 1)
    translation = bone[None, :3, 3]
    q = dict.fromkeys(rig.names, rotation)
    t = dict.fromkeys(rig.names, translation)
    handle = ("grip", centre @ rotation + translation, axis @ rotation,
              [radius], [-.15], [.15])
    hand = SimpleNamespace(u=rig.OW, n=rig.O, names=rig.names, heads=dict(zip(rig.names, rig.P)),
                           tris=rig.source_triangles)
    if curl:
        pts = rig.O.copy()
        for digit in ("index", "middle", "ring", "pinky"):
            for k_idx, deg in ((2, 65), (3, 45)):
                piv = rig.P[rig.ni[f"{digit}_0{k_idx}_{side}"]]
                w = rig.OW[:, [rig.ni[f"{digit}_0{j}_{side}"] for j in range(k_idx, 4)]].sum(1)
                rc = rodrigues(np.radians(deg) * axis)
                pts = pts + w[:, None] * ((pts - piv) @ rc.T - (pts - piv))
        fitted = (pts @ rotation[0] + translation[0])[None].copy()
    else:
        fitted = P[:1].copy()
    fit_hand(hand, fitted, q, t, side, handle)
    ids = rig.OW[:, [j for j in rig.hand if rig.names[j].endswith(side)]].sum(1) > .3
    local = (fitted[0, ids] - bone[:3, 3]) @ bone[:3, :3]
    original = info["hand0"][:, "lr".index(side)]
    P[:, ids] = local @ original[:, :3, :3].transpose(0, 2, 1) + original[:, None, :3, 3]
    R = np.stack([fingers, palm, np.cross(fingers, palm)], -1) @ np.stack([forward, normal, axis])
    S[:, rig.ni["hand_" + side], :3, :3] = R
    S[:, rig.ni["hand_" + side], :3, 3] = wrist - R @ h
    place_arm(rig, S, info, side, wrist=wrist)
    return wrist + R @ (centre - h)


def cable_span(c, name, start, end, axis=2):
    """Keep the two packed surfaces and the source mesh on the same moving end planes."""
    from retarget_app3d_cable_hands import span
    for i in c.pick(name):
        c.hold(i)
        a = c.ends(i)[0]
        c.rigid([i], [], np.eye(3), start[0] - a)
        c.aim(i, start[0] + end - start, near=start[0])
        c.rigid([i], [], np.eye(3), start - start[0])
    for i in c.objects(name):
        obj, verts, matrices = c.objs[i]
        span(obj, start, end, axis=axis, radial=np.linalg.norm(matrices[0, 0, :3]))
        c.objs[i] = (obj, verts, np.asarray(obj["m"]).reshape(-1, 4, 4))


def pushdown(rig, c, acts, P, S, info):
    """Bend about the elbows, keeping the overhand grip on the bar."""
    P = np.repeat(P[:1], len(acts), 0) + [0, -.07, 0]
    S, info = rig.skeleton(P)
    angle = np.radians(32 - 109 * acts)
    fingers = np.stack([np.zeros_like(acts), np.cos(angle), np.sin(angle)], 1)
    palm = np.stack([np.zeros_like(acts), np.sin(angle), -np.cos(angle)], 1)
    grips = []
    for side, sign in zip("lr", (-1, 1)):
        shoulder = joint(rig, S, "upperarm_" + side)
        upper, lower, hand = (rig.P[rig.ni[n + side]] for n in ("upperarm_", "lowerarm_", "hand_"))
        elbow = shoulder + nrm(np.array([.17 * sign, .25, -1])) * np.linalg.norm(lower - upper)
        wrist = elbow + fingers * np.linalg.norm(hand - lower)
        info[side]["elbow"] = elbow
        grips.append(grasp(rig, P, S, info, side, wrist, fingers, palm, .020, (.070, .031)))
    centre = play(((grips[0] + grips[1]) / 2)[:, None], acts, c.acts)[:, 0]
    cable = "cable.025"
    pulley = max(c.ends(c.pick(cable)[0]), key=lambda p: p[2])
    eye = centre + .090 * nrm(pulley - centre)
    cable_span(c, "bar.005", centre - [.27, 0, 0], centre + [.27, 0, 0])
    cable_span(c, "handle_stem", centre, eye)
    cable_span(c, cable, np.broadcast_to(pulley, eye.shape), eye, axis=1)
    stack_follows(c, np.linalg.norm(pulley - eye, axis=1))
    return P, S, info


def pull_rope(c, acts, grips, directions, lead, bend_len=.085, stop_len=.036):
    """The rope sides meet at a swivel. The stops sit against the little fingers."""
    cable = "cable.025"
    pulley = max(c.ends(c.pick(cable)[0]), key=lambda p: p[2])
    track = lambda points: play(points[:, None], acts, c.acts)[:, 0]
    starts = [track(g - .066 * d) for g, d in zip(grips, directions)]
    tips = [track(g + .045 * d) for g, d in zip(grips, directions)]
    middle = np.mean(starts, axis=0)
    across = nrm(starts[1] - starts[0])
    toward = nrm(pulley - middle)
    has_upper = bool(c.pick("upper_rope_lead_l") and c.pick("upper_rope_bend_l"))
    if has_upper:
        # Estimate swivel height from total upper cord length, then ease the
        # bend segment from the thumb exit toward the swivel root.
        half = np.linalg.norm(starts[1] - starts[0], axis=1) / 2 - .016
        approx = middle + toward * np.sqrt(np.maximum(.01, (lead + bend_len) ** 2 - half ** 2))[:, None]
        bends = []
        for i in range(2):
            root0 = approx + (2 * i - 1) * .016 * across
            to_root = nrm(root0 - starts[i])
            out_dir = -nrm(tips[i] - starts[i])
            bends.append(starts[i] + bend_len * nrm(1.6 * to_root + 1.0 * out_dir))
        offset = bends[0] + .016 * across - middle
        along = (offset * toward).sum(1)
        width = np.linalg.norm(offset - along[:, None] * toward, axis=1)
        shoulder = middle + toward * (along + np.sqrt(np.maximum(.01, lead ** 2 - width ** 2)))[:, None]
    else:
        grips_c = [track(g) for g in grips]
        middle = np.mean(grips_c, axis=0)
        across = nrm(grips_c[1] - grips_c[0])
        toward = nrm(pulley - middle)
        half = np.linalg.norm(grips_c[1] - grips_c[0], axis=1) / 2 - .016
        shoulder = middle + toward * np.sqrt(np.maximum(.01, lead ** 2 - half ** 2))[:, None]
    eye = shoulder + .060 * toward
    cable_span(c, "rope_block", shoulder, eye)
    for i, side in enumerate("lr"):
        root = shoulder + (2 * i - 1) * .016 * across
        if has_upper:
            start, tip, bend = starts[i], tips[i], bends[i]
            cable_span(c, "upper_rope_lead_" + side, root, bend)
            cable_span(c, "upper_rope_bend_" + side, bend, start)
            cable_span(c, "rope.00" + str(i + 2), start, tip)
            stop_dir = nrm(tip - start)
        else:
            stop_dir = nrm(grips_c[i] - root)
            tip = grips_c[i] + .045 * stop_dir
            cable_span(c, "rope.00" + str(i + 2), root, tip)
        cable_span(c, ("rope_stop", "rope_stop.001")[i], tip, tip + stop_len * stop_dir)
    cable_span(c, cable, np.broadcast_to(pulley, eye.shape), eye, axis=1)
    stack_follows(c, np.linalg.norm(pulley - eye, axis=1))


def face_pull(rig, c, acts, P, S, info):
    """Pull the rope toward the forehead while flaring elbows high and hands wide."""
    pulley = max(c.ends(c.pick("cable.025")[0]), key=lambda p: p[2])
    lead = .42
    t = acts
    wrists, forearms, grips0 = {}, {}, {}
    for side, sign in zip("lr", (-1, 1)):
        shoulder = joint(rig, S, "upperarm_" + side)
        upper, lower, hand = (rig.P[rig.ni[n + side]] for n in ("upperarm_", "lowerarm_", "hand_"))
        elbow_dir = nrm(np.stack([sign * (.24 + .74 * t), .95 - 1.05 * t, .18 - .20 * t], 1))
        elbow = shoulder + elbow_dir * np.linalg.norm(lower - upper)
        forearm = nrm(np.stack([sign * (-.28 - .14 * t), .95 - .45 * t, .14 + .52 * t], 1))
        wrist = elbow + forearm * np.linalg.norm(hand - lower)
        info[side]["elbow"] = elbow
        wrists[side], forearms[side] = wrist, forearm
        grips0[side] = wrist + .070 * forearm

    def rope_axes(g_pair):
        middle = (g_pair[0] + g_pair[1]) / 2
        across = nrm(g_pair[1] - g_pair[0])
        toward = nrm(pulley - middle)
        half = np.linalg.norm(g_pair[1] - g_pair[0], axis=1) / 2 - .016
        swivel = middle + toward * np.sqrt(np.maximum(.01, lead ** 2 - half ** 2))[:, None]
        return [nrm(g_pair[i] - (swivel + (2 * i - 1) * .016 * across)) for i in range(2)]

    # Fixed-point refinement aligns the fitted grip centres directly on the straight rope segments.
    g_est = [grips0["l"], grips0["r"]]
    for _ in range(4):
        dirs = rope_axes(g_est)
        next_g = []
        for i, (side, sign) in enumerate(zip("lr", (-1, 1))):
            d = dirs[i]
            f = nrm(forearms[side] - (forearms[side] * d).sum(1)[:, None] * d)
            p = nrm(sign * np.cross(f, d))
            next_g.append(wrists[side] + .069 * f + .031 * p + .010 * d)
        g_est = next_g

    dirs = rope_axes(g_est)
    grips = []
    for i, (side, sign) in enumerate(zip("lr", (-1, 1))):
        d = dirs[i]
        fingers = nrm(forearms[side] - (forearms[side] * d).sum(1)[:, None] * d)
        palm = nrm(sign * np.cross(fingers, d))
        grips.append(grasp(rig, P, S, info, side, wrists[side], fingers, palm, .017, (.069, .031)))
    pull_rope(c, acts, grips, rope_axes(grips), lead, stop_len=.058)
    return P, S, info


def rope_extension(rig, c, acts, P, S, info):
    """Keep the elbows beside the torso and turn the rope ends out at extension."""
    P = np.repeat(P[:1], len(acts), 0) + [0, -.18, 0]
    S, info = rig.skeleton(P)
    angle = np.radians(24 - 101 * acts)
    grips, directions = [], []
    for side, sign in zip("lr", (-1, 1)):
        shoulder = joint(rig, S, "upperarm_" + side)
        upper, lower, hand = (rig.P[rig.ni[n + side]] for n in ("upperarm_", "lowerarm_", "hand_"))
        elbow = shoulder + nrm(np.array([.17 * sign, .25, -1])) * np.linalg.norm(lower - upper)
        fingers = nrm(np.stack([sign * (-.22 + .46 * acts), np.cos(angle), np.sin(angle)], 1))
        wrist = elbow + fingers * np.linalg.norm(hand - lower)
        palm = nrm([-sign, 0, 0] + sign * fingers[:, :1] * fingers)
        info[side]["elbow"] = elbow
        grips.append(grasp(rig, P, S, info, side, wrist, fingers, palm, .014, (.069, .028)))
        directions.append(-sign * np.cross(fingers, palm))
    pull_rope(c, acts, grips, directions, .30)
    return P, S, info


def straight_arm_pulldown(rig, c, acts, P, S, info):
    """Step back cleanly from the tower, hinge athletically at the hips, and sweep nearly straight arms from eye-level to the thighs."""
    F = len(S)
    # Step back one full step from the tower so the bar clears the top pulley with plenty of taut cable.
    step_back = np.array([0.0, -.36, 0.0])
    P = np.repeat(P[:1], F, 0) + step_back
    S, info = rig.skeleton(P)
    # Keep feet planted on the floor, push hips slightly back/down with soft knees, and hinge the straight torso forward (~38 deg).
    feet = {s: S[:, [rig.ni["foot_" + s], rig.ni["ball_" + s]]].copy() for s in "lr"}
    ankle = {s: joint(rig, S, "foot_" + s) for s in "lr"}
    pel0 = joint(rig, S, "pelvis")[0].copy()
    hip_shift = np.array([0.0, -.09, -.035])
    # Facing +Y: leaning forward toward the tower is a negative rotation around +X.
    lean_add = np.radians(-10.0)
    R_lean = rodrigues(np.broadcast_to([lean_add, 0.0, 0.0], (F, 3)))
    D_torso = about(R_lean, np.broadcast_to(pel0, (F, 3)))
    D_torso[:, :3, 3] += hip_shift
    leg_bones = {rig.ni[n + s] for s in "lr" for n in ("thigh_", "calf_", "foot_", "ball_")}
    for j in range(len(rig.names)):
        if j not in leg_bones:
            S[:, j] = D_torso @ S[:, j]
    # Keep the head neutral with the hinged spine.
    D_head = about(rodrigues(np.broadcast_to([np.radians(6.0), 0.0, 0.0], (F, 3))), joint(rig, S, "neck_01"))
    for n in ("neck_01", "head"):
        S[:, rig.ni[n]] = D_head @ S[:, rig.ni[n]]
    for s, sg in (("l", -1.0), ("r", 1.0)):  # facing +Y -> left is -X, right is +X
        h = joint(rig, S, "thigh_" + s)
        k = straight_limb(rig, [n + s for n in ("thigh_", "calf_", "foot_")], h, ankle[s], np.tile([.12 * sg, 1.0, 0.0], (F, 1)))
        aim_leg(rig, S, s, k - h, ankle[s] - k)
        S[:, [rig.ni["foot_" + s], rig.ni["ball_" + s]]] = feet[s]

    # Sweep the already-fitted overhand grip in a wide straight-arm arc around the shoulders:
    # start -18 deg lower than original overhead (clear of the pulley, eye/forehead level) -> down 96 deg to front of thighs.
    bar = c.pick("bar.005")
    stem = c.pick("handle_stem")
    cable_name = "cable.024"
    cables = c.pick(cable_name)
    pulley, eye = sorted(c.ends(cables[0]), key=lambda p: -p[2])
    centre0 = c.ends(bar[0]).mean(0)
    # Apply the same torso transform to the initial bar centre so it stays locked to the hands.
    bar_start = (R_lean[0] @ (centre0 + step_back - pel0)) + pel0 + hip_shift
    pivot = "upperarm_"
    axis = (joint(rig, S, pivot + "l")[0] + joint(rig, S, pivot + "r")[0]) / 2
    # Sweep from -14 deg (eye/forehead level, well clear of pulley) down to -108 deg (just in front of thighs).
    angle = np.radians(-14.0 - 94.0 * acts)
    R = rodrigues(np.outer(angle, [1.0, 0.0, 0.0]))
    for side in "lr":
        origin = joint(rig, S, pivot + side)
        wrist0 = joint(rig, S, "hand_" + side)
        elbow0 = (D_torso[:, :3, :3] @ info[side]["elbow"][..., None])[..., 0] + D_torso[:, :3, 3]
        turn_hand(rig, S, side, R)
        info[side]["elbow"] = origin + np.einsum("fij,fj->fi", R, elbow0 - origin)
        place_arm(rig, S, info, side, shoulder=origin, wrist=origin + np.einsum("fij,fj->fi", R, wrist0 - origin))

    # The stem swivels around the bar so its eye always points at the top pulley.
    rotation = rodrigues(np.outer(np.interp(c.acts, acts, angle), [1.0, 0.0, 0.0]))
    target = axis + np.einsum("fij,j->fi", rotation, bar_start - axis)
    direction = nrm(pulley - target)
    tip = target + np.linalg.norm(eye - centre0) * direction
    swivel = rodrigues(np.outer(np.arctan2(-direction[:, 1], direction[:, 2]), [1.0, 0.0, 0.0]))
    for i in bar + stem + cables:
        c.hold(i)
    for i in c.objects("bar.005", "handle_stem"):
        c.objs[i] = (*c.objs[i][:2], c.objs[i][2][:1])
    c.rigid(bar, c.objects("bar.005"), np.eye(3), target - centre0)
    c.rigid(stem, c.objects("handle_stem"), swivel, target - np.einsum("fij,j->fi", swivel, centre0))
    for i in cables:
        c.aim(i, tip, near=pulley)
    from retarget_app3d_cable_hands import span
    for i in c.objects(cable_name):
        obj, verts, matrices = c.objs[i]
        radius = np.linalg.norm(matrices[0, 0, :3])
        span(obj, np.broadcast_to(pulley, tip.shape), tip, radial=radius)
        c.objs[i] = (obj, verts, np.asarray(obj["m"]).reshape(-1, 4, 4))
    stack_follows(c, np.linalg.norm(tip - pulley, axis=1))
    return P, S, info


def standing_leg_curl(rig, c, acts, P, S, info):
    """Seat the roller against the back of the ankle throughout the curl."""
    P, S, info = feet_on_platform(.193, sides="r")(rig, c, acts, P, S, info)
    # The roller, axle and pin rotate together around the knee. Move them
    # along the lever's local frame, keeping the lever's pivot in place.
    pivot = c.ends(c.pick("shin_lever")[0])[0]
    # A 6.3 degree adjustment on the 37 cm lever closes the 41 mm gap.
    rotation = rodrigues(np.array([-np.radians(6.3), 0, 0]))
    names = ("ankle_roller", "roller_axle", "roller_pin", "shin_lever")
    c.rigid(c.pick(*names), c.objects(*names), rotation, pivot - rotation @ pivot)
    return P, S, info


def hip_thrust_barbell(rig, c, acts, P, S, info):
    """Keep the padded shaft resting on the hip crease as the pelvis rises."""
    pad = c.pick("hip_bar_pad")[0]
    centre = ends_over_time(c, pad).mean(1)
    radius = c.part(pad).ext[1] / 2
    # Find the highest contact with the cylindrical pad, excluding the hands.
    body = rig.pose(P, S, info)
    bones = [rig.ni[n] for n in ("pelvis", "spine_01", "thigh_l", "thigh_r")]
    hips = body[:, rig.VW[:, bones].sum(1) > .1]
    dy = hips[:, :, 1] - centre[:, None, 1]
    top = hips[:, :, 2] + np.sqrt(np.maximum(0, radius ** 2 - dy ** 2))
    height = np.where(abs(dy) < radius, top, -np.inf).max(1)
    if not np.isfinite(height).all():
        raise ValueError("Hip thrust pad is outside the hip crease")
    delta = np.outer(height - centre[:, 2], [0, 0, 1])
    moving = [i for i, r in enumerate(c.recs) if len(r["pos"]) > 1]
    c.rigid(moving, [i for i, (_, _, m) in enumerate(c.objs) if len(m) > 1], np.eye(3), delta)
    for side in "lr":
        place_arm(rig, S, info, side, wrist=joint(rig, S, "hand_" + side) + delta)
    return P, S, info


def ez_lying_extension(rig, c, acts, P, S, info):
    """Wrap both hands around the angled EZ-bar grips and rotate the bar with the forearms."""
    t = acts
    angle = np.radians(-12 + 95 * t)  # 0: behind head (-12 deg from +Y), 1: locked out (+83 deg)
    bar_rot = rodrigues(np.outer(angle - np.radians(90), [1, 0, 0]))
    axis_l_local = nrm(np.array([.130, -.130, 0.0]))
    axis_r_local = nrm(np.array([.130, .130, 0.0]))

    grips = []
    for side, sign, ax_loc in zip("lr", (1, -1), (axis_l_local, axis_r_local)):
        shoulder = joint(rig, S, "upperarm_" + side)
        upper, lower, hand = (rig.P[rig.ni[n + side]] for n in ("upperarm_", "lowerarm_", "hand_"))
        Lu, Lf = np.linalg.norm(lower - upper), np.linalg.norm(hand - lower)
        elbow = shoulder + nrm(np.array([-.02 * sign, .12, 1.0])) * Lu
        ax = bar_rot @ ax_loc
        base_f = np.stack([np.zeros_like(t), np.cos(angle), np.sin(angle)], 1)
        fingers = nrm(base_f - (base_f * ax).sum(1)[:, None] * ax)
        palm = nrm(np.cross(ax, fingers))
        # Solve forearm lateral tilt so the fitted grip centre lands exactly on x = ±0.215.
        wx = sign * .215 - (.070 * fingers[:, 0] + .031 * palm[:, 0] + .010 * sign * ax[:, 0])
        fx = np.clip((wx - elbow[:, 0]) / Lf, -.9, .9)
        fyz = np.sqrt(1 - fx ** 2)
        forearm = np.stack([fx, fyz * np.cos(angle), fyz * np.sin(angle)], 1)
        wrist = elbow + forearm * Lf
        info[side]["elbow"] = elbow
        grips.append(grasp(rig, P, S, info, side, wrist, fingers, palm, .016, (.070, .031), curl=True))

    centre = (grips[0] + grips[1]) / 2
    centre_c = play(centre[:, None], acts, c.acts)[:, 0]
    R_c = rodrigues(np.outer(np.interp(c.acts, acts, angle) - np.radians(90), [1, 0, 0]))
    shaft_i = c.objects("continuous_bent_shaft")[0]
    orig_loc = c.objs[shaft_i][2][:, 3, :3]
    pivot_local = np.array([0.0, 0.0, .040])
    moving_recs = [i for i, r in enumerate(c.recs) if len(r["pos"]) > 1]
    moving_objs = [i for i, (_, _, m) in enumerate(c.objs) if len(m) > 1]
    target_loc = centre_c - np.einsum("fij,j->fi", R_c, pivot_local)
    t_delta = target_loc - np.einsum("fij,fj->fi", R_c, orig_loc)
    c.rigid(moving_recs, moving_objs, R_c, t_delta)
    return P, S, info


def plate_front_raise(rig, c, acts, P, S, info):
    """Raise the plate on a front-raise arc with nearly straight arms instead of curling the elbows."""
    t = acts
    theta = np.radians(42 + 50 * t)  # 0: clear of thighs (42 deg forward), 1: shoulder height (92 deg)
    # Direction along the arm raise arc in YZ (character faces -Y).
    arm_dir = np.stack([np.zeros_like(t), -np.sin(theta), -np.cos(theta)], 1)
    # Normal to the arc pointing downward/forward-outward for a subtle ~15 deg soft elbow bend.
    bend_dir = np.stack([np.zeros_like(t), np.cos(theta), -np.sin(theta)], 1)

    grips = []
    for side, sign in zip("lr", (1, -1)):
        shoulder = joint(rig, S, "upperarm_" + side)
        upper, lower, hand = (rig.P[rig.ni[n + side]] for n in ("upperarm_", "lowerarm_", "hand_"))
        Lu, Lf = np.linalg.norm(lower - upper), np.linalg.norm(hand - lower)
        # Keep a slight soft bend (~16 deg) so arms look natural and straight rather than curled.
        reach = .98 * (Lu + Lf)
        wx = sign * (.205 + .031)
        dx = wx - shoulder[:, 0]
        yz_reach = np.sqrt(np.maximum(.04, reach ** 2 - dx ** 2))
        wrist = shoulder + np.stack([dx, np.zeros_like(t), np.zeros_like(t)], 1) + yz_reach[:, None] * arm_dir
        # Solve exact elbow position with subtle outward+downward bend.
        chord = wrist - shoulder
        d = np.linalg.norm(chord, axis=1)
        u = chord / d[:, None]
        along = (Lu ** 2 + d ** 2 - Lf ** 2) / (2 * d)
        out = np.sqrt(np.maximum(0.0, Lu ** 2 - along ** 2))
        hint = nrm(np.stack([sign * .55 * np.ones_like(t), np.zeros_like(t), np.zeros_like(t)], 1) + .85 * bend_dir)
        perp = nrm(hint - (hint * u).sum(1)[:, None] * u)
        elbow = shoulder + along[:, None] * u + out[:, None] * perp
        info[side]["elbow"] = elbow
        fingers = arm_dir
        palm = np.broadcast_to(np.array([-sign, 0.0, 0.0]), arm_dir.shape).copy()
        grips.append(grasp(rig, P, S, info, side, wrist, fingers, palm, .019, (.070, .031), curl=True))

    centre = (grips[0] + grips[1]) / 2
    centre_c = play(centre[:, None], acts, c.acts)[:, 0]
    alpha_c = np.radians(90) - np.interp(c.acts, acts, theta)
    R_c = rodrigues(np.outer(alpha_c, [1, 0, 0]))
    face_i = c.objects("plate_face")[0]
    orig_loc = c.objs[face_i][2][:, 3, :3]
    moving_recs = [i for i, r in enumerate(c.recs) if len(r["pos"]) > 1]
    moving_objs = [i for i, (_, _, m) in enumerate(c.objs) if len(m) > 1]
    t_delta = centre_c - np.einsum("fij,fj->fi", R_c, orig_loc)
    c.rigid(moving_recs, moving_objs, R_c, t_delta)
    return P, S, info


def kickback_cable(rig, c, acts, P, S, info):
    """Fix the working upper arm beside the torso, hinge purely at the elbow, and close the hand on the D-handle facing the pulley."""
    F = len(S)
    t = acts
    side = "r"
    shoulder = joint(rig, S, "upperarm_" + side)
    upper, lower, hand = (rig.P[rig.ni[n + side]] for n in ("upperarm_", "lowerarm_", "hand_"))
    Lu, Lf = np.linalg.norm(lower - upper), np.linalg.norm(hand - lower)
    # Keep the upper arm locked high and parallel to the bent-over torso, cleanly outside the hip and thigh.
    u_arm = nrm(np.array([.28, -.94, -.20]))
    down_perp = nrm(np.array([.18, .20, -.96]))
    down_perp = nrm(down_perp - (down_perp @ u_arm) * u_arm)
    elbow = shoulder + u_arm * Lu
    phi = np.radians(92 - 84 * t)  # 92 deg bent start -> 8 deg full triceps lockout
    forearm = np.cos(phi)[:, None] * u_arm + np.sin(phi)[:, None] * down_perp
    # Palm faces forward/downward toward the low pulley so the D-handle exits cleanly from the palm side without crossing the forearm.
    palm = -np.sin(phi)[:, None] * u_arm + np.cos(phi)[:, None] * down_perp
    wrist = elbow + forearm * Lf
    info[side]["elbow"] = elbow
    grip = grasp(rig, P, S, info, side, wrist, forearm, palm, .022, (.070, .033), curl=True)
    # Lock the elbow strictly onto `elbow` (grasp's internal place_arm uses the old wrist-shoulder chord as pole reference).
    x = nrm(wrist - shoulder)
    a = nrm(info[side]["elbow"] - shoulder - ((info[side]["elbow"] - shoulder) * x).sum(1)[:, None] * x)
    b = nrm(elbow - shoulder - ((elbow - shoulder) * x).sum(1)[:, None] * x)
    place_arm(rig, S, info, side, turn=np.arctan2((x * np.cross(a, b)).sum(1), (a * b).sum(1)))
    grip_ax = nrm(np.cross(forearm, palm))

    # Carry the D-handle rigidly with the closed fist, free to swivel around its grip bar so the ring points at the low pulley.
    G = play(grip[:, None], acts, c.acts)[:, 0]
    ax = nrm(play(grip_ax[:, None], acts, c.acts)[:, 0])
    g_recs, l1_recs, l2_recs = c.pick("grip.011"), c.pick("handle_link.004"), c.pick("handle_link.005")
    e0 = c.ends(g_recs[0])
    grip0, axis0 = e0.mean(0), nrm(e0[1] - e0[0])
    rope_recs = c.pick("cable.025")
    pulley, ring0 = sorted(c.ends(rope_recs[0]), key=lambda p: -p[1])

    def frame(a_v, d_v):
        d_v = nrm(d_v - a_v * (d_v * a_v).sum(-1, keepdims=True))
        return np.stack([a_v, d_v, np.cross(a_v, d_v)], -1)

    R = frame(ax, pulley - G) @ frame(axis0, ring0 - grip0).T
    recs = [*g_recs, *l1_recs, *l2_recs]
    names = ("grip.011", "handle_link.004", "handle_link.005")
    for i in recs:
        c.hold(i)
    for i in c.objects(*names, "cable.025"):
        c.objs[i] = (*c.objs[i][:2], c.objs[i][2][:1])
    t_h = G - np.einsum("fij,j->fi", R, grip0)
    c.rigid(recs, c.objects(*names), R, t_h)
    ring = np.einsum("fij,j->fi", R, ring0) + t_h
    for ci in rope_recs:
        c.hold(ci)
        c.aim(ci, ring, near=pulley)
    from retarget_app3d_cable_hands import span
    for i in c.objects("cable.025"):
        obj, verts, matrices = c.objs[i]
        span(obj, np.broadcast_to(pulley, ring.shape), ring, axis=1, radial=np.linalg.norm(matrices[0, 0, :3]))
        c.objs[i] = (obj, verts, np.asarray(obj["m"]).reshape(-1, 4, 4))
    stack_follows(c, np.linalg.norm(ring - pulley, axis=1))
    return P, S, info


def concentration_curl(rig, c, acts, P, S, info):
    """Lean the trunk forward slightly so the working upper arm braces flush against the inner right thigh, and curl cleanly without hitting shin or chin."""
    F = len(S)
    t = acts
    # Lean the trunk +13 deg forward around the pelvis so the right shoulder sits over the inner right thigh.
    # Character faces -Y, so forward pitch is a positive rotation around +X.
    pel = joint(rig, S, "pelvis")
    R_lean = rodrigues(np.broadcast_to([np.radians(13.0), 0.0, 0.0], (F, 3)))
    D_lean = about(R_lean, pel)
    upper_bones = ("spine_01", "spine_02", "spine_03", "neck_01", "head",
                   "clavicle_l", "clavicle_r", "upperarm_l", "lowerarm_l", "upperarm_r", "lowerarm_r")
    hand_l_bones = [j for j in rig.hand if rig.names[j].endswith("_l")]
    wr_l_orig = joint(rig, S, "hand_l").copy()
    H_l_orig = S[:, hand_l_bones].copy()
    for n in upper_bones:
        S[:, rig.ni[n]] = D_lean @ S[:, rig.ni[n]]
    # Keep the head neutral (looking toward the working arm instead of dropping too low).
    D_head = about(rodrigues(np.broadcast_to([np.radians(-10.0), 0.0, 0.0], (F, 3))), joint(rig, S, "neck_01"))
    for n in ("neck_01", "head"):
        S[:, rig.ni[n]] = D_head @ S[:, rig.ni[n]]
    # Keep the resting left hand planted cleanly on the left knee/thigh and elbow clear of the chest.
    for i, j in enumerate(hand_l_bones):
        S[:, j] = H_l_orig[:, i]
    sh_l = joint(rig, S, "upperarm_l")
    info["l"]["elbow"] = sh_l + np.linalg.norm(rig.P[rig.ni["lowerarm_l"]] - rig.P[rig.ni["upperarm_l"]]) * nrm(np.array([.58, -.28, -.76]))
    place_arm(rig, S, info, "l", shoulder=sh_l, wrist=wr_l_orig + np.array([.015, -.020, -.010]))

    # Brace the working right upper arm flush against the inner right thigh near the knee (clear of the chest).
    sh = joint(rig, S, "upperarm_r")
    upper, lower, hand = (rig.P[rig.ni[n + "r"]] for n in ("upperarm_", "lowerarm_", "hand_"))
    Lu, Lf = np.linalg.norm(lower - upper), np.linalg.norm(hand - lower)
    u_arm = nrm(np.array([-.12, -.42, -.90]))
    elbow = sh + u_arm * Lu
    # Curl smoothly from hanging cleanly between the shins to peak flexion toward the right shoulder (clear of shin and chin).
    phi = np.radians(-78 + 114 * t)  # -78 deg (between shins) -> +36 deg (~50 deg elbow flexion, clear of chin)
    fore = nrm(np.stack([.34 - .34 * t, -.44 * np.cos(phi) - .14 * (1 - t), np.sin(phi)], 1))
    wrist = elbow + fore * Lf

    # Carry the mid-rep fitted hand + dumbbell rigidly with the forearm rotation.
    ref = F // 2
    w_ref = joint(rig, S, "hand_r")[ref]
    el_ref = info["r"]["elbow"][ref]
    f_ref = nrm(w_ref - el_ref)
    T = swing(np.repeat(f_ref[None], F, 0), fore, np.broadcast_to([1., 0., 0.], fore.shape))
    D = about(T, np.repeat(w_ref[None], F, 0))
    D[:, :3, 3] += wrist - w_ref
    hand_bones = [j for j in rig.hand if rig.names[j].endswith("_r")]
    H_ref = S[ref:ref + 1, hand_bones].copy()
    for i, j in enumerate(hand_bones):
        S[:, j] = D @ H_ref[:, i]
    ids = rig.OW[:, hand_bones].sum(1) > .3
    P[:, ids] = P[ref:ref + 1, ids]
    info["hand0"][:, 1] = info["hand0"][ref:ref + 1, 1]
    info["r"]["elbow"] = elbow
    place_arm(rig, S, info, "r", shoulder=sh, wrist=wrist)

    # Apply the same rigid hand transform to the moving dumbbell parts.
    ref_c = int(round(np.interp(acts[ref], c.acts, np.arange(c.n))))
    idx = np.interp(c.acts, acts, np.arange(F)).round().astype(int)
    Dc = D[idx]
    moving_recs = [i for i, r in enumerate(c.recs) if len(r["pos"]) > 1]
    moving_objs = [i for i, (_, _, m) in enumerate(c.objs) if len(m) > 1]
    for i in moving_recs:
        c.recs[i]["pos"] = np.repeat(c.recs[i]["pos"][ref_c:ref_c + 1], c.n, 0)
        c.recs[i]["q"] = np.repeat(c.recs[i]["q"][ref_c:ref_c + 1], c.n, 0)
        c.recs[i]["s"] = np.repeat(c.recs[i]["s"][ref_c:ref_c + 1], c.n, 0)
        c.recs[i]["edited"] = True
    for i in moving_objs:
        o, v, m = c.objs[i]
        c.objs[i] = (o, v, np.repeat(m[ref_c:ref_c + 1], c.n, 0))
    c.rigid(moving_recs, moving_objs, Dc[:, :3, :3], Dc[:, :3, 3])
    return P, S, info


def sissy_squat(rig, c, acts, P, S, info):
    """keep the balls of the feet flat on the floor while heels lift, and rest both hands naturally on the hips"""
    # Keep the toe/ball bones flat on the floor (frame-0 orientation) while heels lift and knees drive forward.
    for s in "lr":
        b = rig.ni["ball_" + s]
        ball = joint(rig, S, "ball_" + s)
        R0 = S[0, b, :3, :3]
        S[:, b, :3, :3] = R0
        S[:, b, :3, 3] = ball - R0 @ rig.P[b]
        dz = ball[0, 2] - ball[:, 2]
        if np.abs(dz).max() > 1e-4:
            S[:, b, 2, 3] += dz
    # Lift the posed skeleton slightly where the foot-to-ball skin blend dips below the frame-0 floor level.
    Q0 = rig.pose(P, S, info)
    floor_z = Q0[0, :, 2].min()
    lift = np.maximum(0.0, floor_z - Q0[:, :, 2].min(1))
    if lift.max() > 1e-4:
        S[:, :, 2, 3] += lift[:, None]
        for s in "lr":
            info[s]["elbow"][:, 2] += lift
    # Place both hands naturally on the waist/hips in the pelvis/spine_01 frame (replacing the floating arms).
    M = S[:, rig.ni["spine_01"]]
    at = lambda p: M[:, :3, :3] @ np.asarray(p, float) + M[:, :3, 3]
    way = lambda v: M[:, :3, :3] @ np.asarray(v, float)
    for s, sg in (("l", 1), ("r", -1)):
        set_hand(rig, S, info, s,
                 at([.196 * sg, -.020, 1.015]),
                 at([.360 * sg, .070, 1.125]),
                 way([-.22 * sg, -.91, -.35]),
                 way([-.93 * sg, .24, -.26]))
    return P, S, info


def inverted_row(rig, c, acts, P, S, info):
    """start from straight hanging arms at the bottom while keeping hands on the bar and heels on the floor"""
    P, S, info = end_early(.78)(rig, c, acts, P, S, info)
    F = len(S)
    u, l, h = (rig.ni[n + "l"] for n in ("upperarm_", "lowerarm_", "hand_"))
    Lu = np.linalg.norm(rig.P[l] - rig.P[u])
    Lf = np.linalg.norm(rig.P[h] - rig.P[l])
    target_d = .996 * (Lu + Lf)  # ~170-173 deg straight hanging arms at act=0

    # Pivot the whole plank (body + legs) downward around the heel contact at act=0, fading to 0 at act=1.
    heel = (joint(rig, S, "foot_l")[0] + joint(rig, S, "foot_r")[0]) / 2
    heel = np.array([0.0, heel[1], heel[2]])
    sh0 = joint(rig, S, "upperarm_l")[0]
    wr0 = joint(rig, S, "hand_l")[0]

    # Solve exact X-axis pitch angle alpha0 so shoulder-to-wrist distance at f=0 reaches target_d.
    lo_a, hi_a = 0.0, np.radians(15.0)
    for _ in range(30):
        mid = 0.5 * (lo_a + hi_a)
        R = rodrigues(np.array([mid, 0.0, 0.0]))
        sh_new = R @ (sh0 - heel) + heel
        if np.linalg.norm(wr0 - sh_new) < target_d:
            lo_a = mid
        else:
            hi_a = mid
    alpha = 0.5 * (lo_a + hi_a) * (1.0 - acts)

    # Rotate core/leg bones around the heel line while keeping both hands locked on the bar.
    R = rodrigues(np.outer(alpha, [1.0, 0.0, 0.0]))
    D = about(R, np.broadcast_to(heel, (F, 3)))
    hand_set = set(rig.hand)
    wr_keep = {s: joint(rig, S, "hand_" + s).copy() for s in "lr"}
    el_keep = {s: info[s]["elbow"].copy() for s in "lr"}
    for j in range(len(rig.names)):
        if j not in hand_set:
            S[:, j] = D @ S[:, j]
    # Rotate each hand slightly around the bar center so the wrist aligns smoothly with the straighter forearm.
    bar_c = c.ends(c.pick("row_bar")[0]).mean(0)
    bar_yz = np.array([0.0, bar_c[1], bar_c[2]])
    for s in "lr":
        sh_new = joint(rig, S, "upperarm_" + s)
        # Keep hands wrapped around the bar at the exact same radius; slight roll around bar X-axis follows forearm.
        old_vec = wr_keep[s] - el_keep[s]
        new_vec = wr_keep[s] - sh_new
        a_old = np.arctan2(old_vec[:, 2], old_vec[:, 1])
        a_new = np.arctan2(new_vec[:, 2], new_vec[:, 1])
        # Apply a gentle fraction of the angle change at the bottom so wrists stay neutral without over-twisting.
        beta = (a_new - a_old) * (1.0 - acts) * 0.55
        Rh = rodrigues(np.outer(-beta, [1.0, 0.0, 0.0]))
        piv = np.stack([wr_keep[s][:, 0], np.full(F, bar_yz[1]), np.full(F, bar_yz[2])], 1)
        Dh = about(Rh, piv)
        for j in rig.hand:
            if rig.names[j].endswith("_" + s):
                S[:, j] = Dh @ S[:, j]
        wr_new = joint(rig, S, "hand_" + s)
        info[s]["elbow"] = (D[:, :3, :3] @ el_keep[s][..., None])[..., 0] + D[:, :3, 3]
        place_arm(rig, S, info, s, shoulder=sh_new, wrist=wr_new)
    return P, S, info


def spider_arms(rig, c, acts, P, S, info):
    """keep both upper arms hanging nearly vertically and curl purely at the elbows"""
    F = len(S)
    t = acts
    ref = F // 2
    ref_c = int(round(np.interp(acts[ref], c.acts, np.arange(c.n))))
    idx = np.interp(c.acts, acts, np.arange(F)).round().astype(int)
    bx = c.boxes()

    for s, sg in (("l", 1.0), ("r", -1.0)):
        sh = joint(rig, S, "upperarm_" + s)
        u, l, h = (rig.ni[n + s] for n in ("upperarm_", "lowerarm_", "hand_"))
        Lu = np.linalg.norm(rig.P[l] - rig.P[u])
        Lf = np.linalg.norm(rig.P[h] - rig.P[l])
        # Lock upper arm nearly straight down, just clear of the incline bench pad (|x| <= 0.135).
        u_arm = nrm(np.array([.20 * sg, -.05, -.98]))
        elbow = sh + u_arm * Lu
        # Pure elbow curl from hanging straight down (-80 deg) to peak flexion (+48 deg) in front of the bench.
        phi = np.radians(-80.0 + 128.0 * t)
        # Keep wrist slightly wider than elbow so inner dumbbell heads clear the bench pad throughout the curl.
        fx = np.full(F, .29 * sg)
        fyz = np.sqrt(1.0 - fx ** 2)
        fore = np.stack([fx, -fyz * np.cos(phi), fyz * np.sin(phi)], 1)
        wrist = elbow + fore * Lf

        # Carry the mid-rep fitted hand + dumbbell rigidly with the forearm rotation.
        w_ref = joint(rig, S, "hand_" + s)[ref]
        el_ref = info[s]["elbow"][ref]
        f_ref = nrm(w_ref - el_ref)
        # Align forearm axis and keep palm facing upward/toward the curl direction (supinated).
        T = swing(np.repeat(f_ref[None], F, 0), fore, np.broadcast_to([sg, 0., 0.], fore.shape))
        D = about(T, np.repeat(w_ref[None], F, 0))
        D[:, :3, 3] += wrist - w_ref
        hand_bones = [j for j in rig.hand if rig.names[j].endswith("_" + s)]
        H_ref = S[ref:ref + 1, hand_bones].copy()
        for i, j in enumerate(hand_bones):
            S[:, j] = D @ H_ref[:, i]
        ids = rig.OW[:, hand_bones].sum(1) > .3
        P[:, ids] = P[ref:ref + 1, ids]
        info["hand0"][:, 0 if s == "l" else 1] = info["hand0"][ref:ref + 1, 0 if s == "l" else 1]
        info[s]["elbow"] = elbow
        place_arm(rig, S, info, s, wrist=wrist)

        # Apply the same rigid transform to this side's moving dumbbell parts.
        Dc = D[idx]
        side_recs = [i for i, r in enumerate(c.recs) if len(r["pos"]) > 1 and ((bx[i][0][0] + bx[i][1][0]) * sg > 0)]
        side_objs = [i for i, (_, v, m) in enumerate(c.objs) if len(m) > 1 and
                     ((v @ m[0, :3, :3] + m[0, 3, :3])[:, 0].mean() * sg > 0)]
        for i in side_recs:
            c.recs[i]["pos"] = np.repeat(c.recs[i]["pos"][ref_c:ref_c + 1], c.n, 0)
            c.recs[i]["q"] = np.repeat(c.recs[i]["q"][ref_c:ref_c + 1], c.n, 0)
            c.recs[i]["s"] = np.repeat(c.recs[i]["s"][ref_c:ref_c + 1], c.n, 0)
            c.recs[i]["edited"] = True
        for i in side_objs:
            o, v, m = c.objs[i]
            c.objs[i] = (o, v, np.repeat(m[ref_c:ref_c + 1], c.n, 0))
        c.rigid(side_recs, side_objs, Dc[:, :3, :3], Dc[:, :3, 3])
    return P, S, info


def shrug_machine(rig, c, acts, P, S, info):
    """lower the shrug levers slightly around their rear bearings so the arms hang straight (~172 deg) throughout the shrug"""
    F = len(S)
    u, l, h = (rig.ni[n + "l"] for n in ("upperarm_", "lowerarm_", "hand_"))
    Lu = np.linalg.norm(rig.P[l] - rig.P[u])
    Lf = np.linalg.norm(rig.P[h] - rig.P[l])
    target_d = .996 * (Lu + Lf)  # ~171-173 deg straight hanging arms

    # Pivot is the rear bearing axis (shared YZ for both sides).
    b_box = c.boxes()[c.pick("bearing")[0]]
    piv_yz = np.array([0.0, (b_box[0][1] + b_box[1][1]) / 2, (b_box[0][2] + b_box[1][2]) / 2])

    # Solve exact downward lever angle alpha0 (positive X rotation lowers front grip where y < piv_y) for f=0.
    sh0 = joint(rig, S, "upperarm_l")[0]
    wr0 = joint(rig, S, "hand_l")[0]
    lo_a, hi_a = 0.0, np.radians(10.0)
    for _ in range(30):
        mid = 0.5 * (lo_a + hi_a)
        R = rodrigues(np.array([mid, 0.0, 0.0]))
        wr_new = R @ (wr0 - piv_yz) + piv_yz
        if np.linalg.norm(wr_new - sh0) < target_d:
            lo_a = mid
        else:
            hi_a = mid
    alpha = 0.5 * (lo_a + hi_a)
    R_drop = rodrigues(np.array([alpha, 0.0, 0.0]))
    t_drop = piv_yz - R_drop @ piv_yz

    # Rotate all moving lever/grip/plate records & objects rigidly around the bearing axis.
    moving_recs = [i for i, r in enumerate(c.recs) if len(r["pos"]) > 1]
    moving_objs = [i for i, (_, _, m) in enumerate(c.objs) if len(m) > 1]
    c.rigid(moving_recs, moving_objs, R_drop, t_drop)

    # Lower the rest stops to stay flush under the lowered levers, and shorten the stop posts to match.
    stops = c.pick("rest_stop", "rest_stop.001")
    if stops:
        sb = c.boxes()[stops[0]]
        stop_pt = np.array([0.0, (sb[0][1] + sb[1][1]) / 2, sb[1][2]])
        stop_dz = (R_drop @ (stop_pt - piv_yz) + piv_yz)[2] - stop_pt[2]
        c.rigid(stops, c.objects("rest_stop", "rest_stop.001"), np.eye(3), np.array([0.0, 0.0, stop_dz]))
        for pi in c.pick("stop_post", "stop_post.001"):
            a, b = c.ends(pi)
            hi_end = b if b[2] > a[2] else a
            c.aim(pi, hi_end + np.array([0.0, 0.0, stop_dz]))

    # Carry both hands rigidly with the lowered grips and re-solve straight arms (keeping shoulder shrug intact).
    D = about(np.broadcast_to(R_drop, (F, 3, 3)), np.broadcast_to(piv_yz, (F, 3)))
    for s in "lr":
        for j in rig.hand:
            if rig.names[j].endswith("_" + s):
                S[:, j] = D @ S[:, j]
        wr_new = joint(rig, S, "hand_" + s)
        place_arm(rig, S, info, s, wrist=wr_new)
    return P, S, info


def cable_overhead_extension(rig, c, acts, P, S, info):
    """split stance leaning forward away from the low cable tower so the cable clears the head and back cleanly"""
    F = len(S)
    t = acts
    # Start from the neutral standing frame 0 for the whole body, then build the split-stance forward lean cleanly.
    P = np.repeat(P[:1], F, 0)
    S, info = rig.skeleton(P)

    # Shift pelvis slightly forward (-Y) and down (-Z) for an athletic split stance.
    pelv0 = joint(rig, S, "pelvis")[0]
    pelv_shift = np.array([0.0, -.12, -.045])
    pelv1 = pelv0 + pelv_shift
    # Rotate upper body (pelvis + spine + neck + head + clavicles + arms) forward by +25 deg around +X at pelvis1.
    lean = np.radians(25.0)
    R_lean = rodrigues(np.array([lean, 0.0, 0.0]))
    D_upper = np.tile(np.eye(4), (F, 1, 1))
    D_upper[:, :3, :3] = R_lean
    D_upper[:, :3, 3] = pelv1 - R_lean @ pelv0

    leg_bones = {rig.ni[n + s] for s in "lr" for n in ("thigh_", "calf_", "foot_", "ball_")}
    for j in range(len(rig.names)):
        if j in leg_bones:
            S[:, j, :3, 3] += pelv_shift
        else:
            S[:, j] = D_upper @ S[:, j]
    for s in "lr":
        info[s]["elbow"] = (D_upper[:, :3, :3] @ info[s]["elbow"][..., None])[..., 0] + D_upper[:, :3, 3]

    # Place split stance feet flat on the floor: left foot forward, right foot back.
    ft_l0 = joint(rig, S, "foot_l")[0]
    ft_r0 = joint(rig, S, "foot_r")[0]
    # Keep foot z at original floor height (~0.092) while shifting pelvis down by 0.045 gave ft z = 0.047 -> restore to 0.092.
    foot_z = ft_l0[2] - pelv_shift[2]
    ft_l_target = np.broadcast_to(np.array([.17, pelv1[1] - .21, foot_z]), (F, 3))
    ft_r_target = np.broadcast_to(np.array([-.17, pelv1[1] + .23, foot_z]), (F, 3))
    leg_to(rig, S, "l", ft_l_target)
    leg_to(rig, S, "r", ft_r_target)

    # Fix upper arms pointing forward-and-upward, elbows right beside the head, extending the bar up & forward.
    u, l, h = (rig.ni[n + "l"] for n in ("upperarm_", "lowerarm_", "hand_"))
    Lu = np.linalg.norm(rig.P[l] - rig.P[u])
    Lf = np.linalg.norm(rig.P[h] - rig.P[l])
    # Upper arms angled 16 deg forward of vertical, slightly narrower than shoulders for classic overhead triceps form.
    u_dir_l = nrm(np.array([-.02, -np.sin(np.radians(16.0)), np.cos(np.radians(16.0))]))
    u_dir_r = nrm(np.array([.02, -np.sin(np.radians(16.0)), np.cos(np.radians(16.0))]))
    # Forearm sweeps from behind head (+16 deg above +Y, elb ~58 deg) to overhead forward lockout (108 deg, elb ~168 deg).
    phi = np.radians(16.0 + 92.0 * t)
    fore = np.stack([np.zeros(F), np.cos(phi), np.sin(phi)], 1)
    # Use grasp() so both closed hands wrap cleanly around the horizontal bar shaft throughout the arc.
    grips = []
    for s, sg, u_dir in (("l", 1, u_dir_l), ("r", -1, u_dir_r)):
        sh = joint(rig, S, "upperarm_" + s)
        el = sh + u_dir * Lu
        wr = el + fore * Lf
        # Palm faces away from head/up-forward (cross of bar axis +X and forearm).
        fingers = fore
        palm = np.stack([np.zeros(F), -np.sin(phi), np.cos(phi)], 1)
        info[s]["elbow"] = el
        grips.append(grasp(rig, P, S, info, s, wr, fingers, palm, .022, (.070, .033), curl=True))

    # Position the straight bar, swivel collar/stem, carabiner, active cable and weight stack cleanly.
    bar_c = play(((grips[0] + grips[1]) / 2)[:, None], acts, c.acts)[:, 0]
    named = c.named()
    cables = [i for i, n in named.items() if n == "cable_out_main"]
    pulley = min(c.ends(cables[0]), key=lambda p: p[2])
    to_pulley = nrm(pulley - bar_c)

    # Rigidly move bar_main + swivel_main_collar (centered on bar_c).
    bar_recs = [i for i, n in named.items() if n in ("bar_main", "swivel_main_collar")]
    bar_objs = [i for i, (o, _, _) in enumerate(c.objs) if o["name"] in ("bar_main", "swivel_main_collar")]
    b0 = c.part(bar_recs[0]).box(0)
    bar_orig = (b0[0] + b0[1]) / 2
    for i in bar_recs:
        c.hold(i)
    for i in bar_objs:
        c.objs[i] = (*c.objs[i][:2], c.objs[i][2][:1])
    c.rigid(bar_recs, bar_objs, np.eye(3), bar_c - bar_orig)

    # Swivel stem + carabiner hang from bar_c toward the low pulley.
    swivel_recs = [i for i in range(len(c.recs)) if len(c.recs[i]["pos"]) > 1
                   and i not in bar_recs and i not in cables
                   and (named.get(i, "").startswith(("swivel_main_stem", "carabiner")) or i in (28, 29))]
    swivel_objs = [i for i, (o, _, _) in enumerate(c.objs)
                   if o["name"] == "swivel_main_stem" or o["name"].startswith("carabiner_main_")]
    # Frame-0 direction from bar_orig to frame-0 active cable upper end.
    eye0 = max(c.ends(cables[0]), key=lambda p: p[2])
    dir0 = nrm(eye0 - bar_orig)
    R_sw = swing(np.broadcast_to(dir0, to_pulley.shape), to_pulley, np.broadcast_to([1.0, 0.0, 0.0], to_pulley.shape))
    t_sw = bar_c - np.einsum("fij,j->fi", R_sw, bar_orig)
    for i in swivel_recs:
        c.hold(i)
    for i in swivel_objs:
        c.objs[i] = (*c.objs[i][:2], c.objs[i][2][:1])
    c.rigid(swivel_recs, swivel_objs, R_sw, t_sw)

    # Active cable from low pulley to rotated carabiner eye, and weight stack follows cable payout.
    eye = np.einsum("fij,j->fi", R_sw, eye0) + t_sw
    for ci in cables:
        c.hold(ci)
        c.aim(ci, eye, near=pulley)
    from retarget_app3d_cable_hands import span
    for i in c.objects("cable_out_main"):
        obj, verts, matrices = c.objs[i]
        span(obj, np.broadcast_to(pulley, eye.shape), eye, axis=1, radial=np.linalg.norm(matrices[0, 0, :3]))
        c.objs[i] = (obj, verts, np.asarray(obj["m"]).reshape(-1, 4, 4))
    stack_follows(c, np.linalg.norm(eye - pulley, axis=1))
    return P, S, info


DECLINE_ROLLERS = (
    "thigh_yoke", "instep_yoke", "thigh_yoke_stay",
    "thigh_axle", "thigh_roller_r", "thigh_roller_l",
    "instep_axle", "instep_roller_r", "instep_roller_l",
)


def decline_bench_rollers(rig, c, acts, P, S, info):
    """add the decline bench thigh/instep roller assembly (matching smith decline) and hook both ankles behind the lower rollers"""
    from app3d_body_v7_contacts import Clip
    donor = Clip(c.jp.parent, "smith_decline_close_grip_bench_press", c.cat)
    # Match the yoke frame color/material to this bench's own base beam (red frame).
    base_recs = c.pick("base")
    recolor = {}
    if base_recs:
        br = c.recs[base_recs[0]]
        for nm in ("thigh_yoke", "instep_yoke", "thigh_yoke_stay"):
            recolor[nm] = (br["rgb"], br["mat"])
    c.copy_parts_from(donor, DECLINE_ROLLERS, recolor=recolor)
    # Tuck both ankles slightly back (+Y) so the front of the ankles hook cleanly behind the instep rollers
    # while the back of the knees drape over the thigh rollers with 0 mm penetration and feet stay on the floor.
    for s in "lr":
        leg_to(rig, S, s, joint(rig, S, "foot_" + s) + np.array([0.0, .052, 0.0]))
    return P, S, info


def cuban_press(rig, c, acts, P, S, info):
    """Full 3-phase Cuban press: start with arms hanging down -> upright row -> 180 deg external rotation -> overhead press."""
    F = len(S)
    t = np.asarray(acts, float)
    P = P.copy()
    # Freeze the torso/legs at the neutral standing frame 0 so the press stays grounded and symmetric.
    P[:] = P[:1]
    S, info = rig.skeleton(P)
    # Grab reference fitted hand + dumbbell from frame 0 of the original pre-V7 clip (forearm ~horizontal forward).
    _, P_orig = None, None
    w_ref = {s: joint(rig, S, "hand_" + s)[0].copy() for s in "lr"}
    el_ref = {s: info[s]["elbow"][0].copy() for s in "lr"}
    f_ref = {s: nrm(w_ref[s] - el_ref[s]) for s in "lr"}
    hand_bones = {s: [j for j in rig.hand if rig.names[j].endswith("_" + s)] for s in "lr"}
    H_ref = {s: S[:1, hand_bones[s]].copy() for s in "lr"}

    smooth = lambda u: (lambda x: x * x * (3.0 - 2.0 * x))(np.clip(u, 0.0, 1.0))
    u1 = smooth(t / 0.30)                  # 0.00 -> 0.30: upright row (arms down -> elbows at shoulder height, forearms down)
    u2 = smooth((t - 0.30) / 0.35)         # 0.30 -> 0.65: external rotation (forearms down -> up, elbows fixed at shoulder height)
    u3 = smooth((t - 0.65) / 0.35)         # 0.65 -> 1.00: overhead press (goalpost -> overhead lockout)

    bx = c.boxes()
    idx_c = np.interp(c.acts, acts, np.arange(F)).round().astype(int)

    for s, sg in (("l", 1.0), ("r", -1.0)):
        sh = joint(rig, S, "upperarm_" + s)
        u, l, h = (rig.ni[n + s] for n in ("upperarm_", "lowerarm_", "hand_"))
        Lu = np.linalg.norm(rig.P[l] - rig.P[u])
        Lf = np.linalg.norm(rig.P[h] - rig.P[l])

        # Upper-arm unit direction across the 3 phases.
        d_start = nrm(np.array([.28 * sg, -.42, -.86]))      # hanging down & slightly forward/out so dumbbells clear thighs
        d_row = nrm(np.array([.96 * sg, -.20, -.06]))        # abducted to shoulder height, forearms hanging down
        d_goal = nrm(np.array([.94 * sg, -.32, .03]))        # abducted at shoulder height, top of external rotation
        d_top = nrm(np.array([.24 * sg, -.10, .965]))        # overhead press lockout

        u_dir = np.empty((F, 3))
        for f in range(F):
            if t[f] <= 0.30:
                v = (1.0 - u1[f]) * d_start + u1[f] * d_row
            elif t[f] <= 0.65:
                v = (1.0 - u2[f]) * d_row + u2[f] * d_goal
            else:
                v = (1.0 - u3[f]) * d_goal + u3[f] * d_top
            u_dir[f] = nrm(v)

        elbow = sh + u_dir * Lu

        # Forearm pitch angle theta in YZ plane: -90 deg = straight down (-Z), 0 deg = forward (-Y), +90 deg = straight up (+Z).
        theta = np.empty(F)
        fx = np.empty(F)
        for f in range(F):
            if t[f] <= 0.30:
                theta[f] = np.radians(-78.0 - 4.0 * u1[f])
                fx[f] = sg * (0.04 * (1.0 - u1[f]) + 0.06 * u1[f])
            elif t[f] <= 0.65:
                theta[f] = np.radians(-82.0 + 174.0 * u2[f])
                fx[f] = sg * (0.06 + 0.04 * u2[f])
            else:
                theta[f] = np.radians(92.0 - 2.0 * u3[f])
                fx[f] = sg * (0.10 * (1.0 - u3[f]) - 0.04 * u3[f])

        fyz = np.sqrt(np.maximum(1e-6, 1.0 - fx ** 2))
        fore = np.stack([fx, -fyz * np.cos(theta), fyz * np.sin(theta)], 1)
        wrist = elbow + fore * Lf

        # Rigid hand + dumbbell orientation: pure pitch around X to match theta (reference f=0 has fore ~ -Y, theta ~ +15 deg).
        # Build exact orthonormal frame with X kept horizontal (dumbbell shaft along X) and forearm axis aligned to `fore`.
        def hand_frame(f_vec):
            x_ax = np.broadcast_to(np.array([1.0, 0.0, 0.0]), f_vec.shape)
            f_orth = nrm(f_vec - x_ax * (f_vec * x_ax).sum(-1, keepdims=True))
            p_ax = np.cross(x_ax, f_orth)
            return np.stack([x_ax, f_orth, p_ax], -1)

        R_hand = hand_frame(fore) @ hand_frame(f_ref[s][None])[0].T
        D = about(R_hand, np.repeat(w_ref[s][None], F, 0))
        D[:, :3, 3] += wrist - w_ref[s]

        for i, j in enumerate(hand_bones[s]):
            S[:, j] = D @ H_ref[s][:, i]
        info[s]["elbow"] = elbow
        place_arm(rig, S, info, s, shoulder=sh, wrist=wrist)

        # Carry this side's dumbbell parts rigidly from frame 0 with D.
        side_recs = [i for i, r in enumerate(c.recs) if len(r["pos"]) > 1 and ((bx[i][0][0] + bx[i][1][0]) * sg > 0)]
        side_objs = [i for i, (_, v, m) in enumerate(c.objs) if len(m) > 1 and
                     ((v @ m[0, :3, :3] + m[0, 3, :3])[:, 0].mean() * sg > 0)]
        for i in side_recs:
            c.hold(i)
        for i in side_objs:
            c.objs[i] = (*c.objs[i][:2], c.objs[i][2][:1])
        Dc = D[idx_c]
        c.rigid(side_recs, side_objs, Dc[:, :3, :3], Dc[:, :3, 3])
    return P, S, info


def dip_motion(weighted=False):
    """Controlled chest dip (~26 deg forward lean at bottom, ~88 deg elbow flexion) keeping shoulders/elbows clear of VKR pads."""
    def fix(rig, c, acts, P, S, info):
        F = len(S)
        t = np.asarray(acts, float)
        # Start from the clean straight-body frame 0 so the spine never collapses into a horizontal hunch.
        P = np.repeat(P[:1], F, 0)
        S, info = rig.skeleton(P)
        pel0 = joint(rig, S, "pelvis")[0].copy()
        sh0 = {s: joint(rig, S, "upperarm_" + s)[0].copy() for s in "lr"}
        wr0 = {s: joint(rig, S, "hand_" + s)[0].copy() for s in "lr"}
        hand_bones = {s: [j for j in rig.hand if rig.names[j].endswith("_" + s)] for s in "lr"}
        H0 = {s: S[:, hand_bones[s]].copy() for s in "lr"}

        # Smooth ease-in-out curve for the descent (0 = lockout top, 1 = deep dip bottom).
        e = t * t * (3.0 - 2.0 * t)
        # Forward lean toward +Y (rotation around -X): 6 deg (original top) + 20 deg = 26 deg athletic chest-dip lean.
        lean_add = np.radians(20.0) * e
        R_body = rodrigues(np.outer(-lean_add, [1.0, 0.0, 0.0]))
        # Pelvis descends 255 mm and shifts slightly back (-Y) so shoulders stay well clear of VKR grips/forearm pads.
        pel_new = pel0 + np.stack([np.zeros(F), -.045 * e, -.255 * e], 1)
        D_body = np.tile(np.eye(4), (F, 1, 1))
        D_body[:, :3, :3] = R_body
        D_body[:, :3, 3] = pel_new - np.einsum("fij,j->fi", R_body, pel0)

        hand_set = set(rig.hand)
        for j in range(len(rig.names)):
            if j not in hand_set:
                S[:, j] = D_body @ S[:, j]
        # Keep hands locked on the dip handles and steer elbows cleanly back-outward above/behind the handles.
        u, l, h = (rig.ni[n + "l"] for n in ("upperarm_", "lowerarm_", "hand_"))
        Lu = np.linalg.norm(rig.P[l] - rig.P[u])
        Lf = np.linalg.norm(rig.P[h] - rig.P[l])
        for s, sg in (("l", -1.0), ("r", 1.0)):   # facing +Y -> left is -X, right is +X
            for i, j in enumerate(hand_bones[s]):
                S[:, j] = H0[s][:, i]
            sh = joint(rig, S, "upperarm_" + s)
            wr = np.repeat(wr0[s][None], F, 0)
            chord = wr - sh
            d = np.linalg.norm(chord, axis=1)
            ux = chord / np.maximum(d, 1e-6)[:, None]
            along = (Lu ** 2 + d ** 2 - Lf ** 2) / (2.0 * d)
            out = np.sqrt(np.maximum(0.0, Lu ** 2 - along ** 2))
            # Natural dip elbow flare: pointing back (-Y) and slightly outward along handle line, away from VKR pads.
            hint = nrm(np.broadcast_to(np.array([.45 * sg, -.89, .05]), (F, 3)))
            perp = nrm(hint - (hint * ux).sum(1)[:, None] * ux)
            info[s]["elbow"] = sh + along[:, None] * ux + out[:, None] * perp
            place_arm(rig, S, info, s, shoulder=sh, wrist=wr)

        if weighted:
            named = c.named()
            idx_c = np.interp(c.acts, acts, np.arange(F)).round().astype(int)
            Dc = D_body[idx_c]
            belt_names = ("dip_belt_band", "dip_belt_strap", "dip_buckle", "dip_attachment")
            hang_names = ("dip_chain", "dip_plate_hub", "dip_20kg_plate")
            belt_recs = [i for i, n in named.items() if n in belt_names]
            belt_objs = [i for i, (o, _, _) in enumerate(c.objs) if o["name"].split(".")[0] in belt_names]
            hang_recs = [i for i, r in enumerate(c.recs) if len(r["pos"]) > 1 and i not in belt_recs]
            hang_objs = [i for i, (o, _, _) in enumerate(c.objs) if o["name"].split(".")[0] in hang_names]

            att_i = next(i for i, n in named.items() if n == "dip_attachment")
            att0 = c.part(att_i).box(0)
            att_pt0 = (att0[0] + att0[1]) / 2
            att_new = np.einsum("fij,j->fi", Dc[:, :3, :3], att_pt0) + Dc[:, :3, 3]
            hang_shift = att_new - att_pt0

            for i in belt_recs + hang_recs:
                c.hold(i)
            for i in belt_objs + hang_objs:
                c.objs[i] = (*c.objs[i][:2], c.objs[i][2][:1])
            c.rigid(belt_recs, belt_objs, Dc[:, :3, :3], Dc[:, :3, 3])
            c.rigid(hang_recs, hang_objs, np.eye(3), hang_shift)
        return P, S, info
    return fix


def _overhead_split_stance(rig, P, S, info):
    """Shared athletic split-stance + 25 deg forward lean matching cable_overhead_extension (commit 8f96af82)."""
    F = len(S)
    P = np.repeat(P[:1], F, 0)
    S, info = rig.skeleton(P)
    pelv0 = joint(rig, S, "pelvis")[0]
    pelv_shift = np.array([0.0, -.12, -.045])
    pelv1 = pelv0 + pelv_shift
    R_lean = rodrigues(np.array([np.radians(25.0), 0.0, 0.0]))
    D_upper = np.tile(np.eye(4), (F, 1, 1))
    D_upper[:, :3, :3] = R_lean
    D_upper[:, :3, 3] = pelv1 - R_lean @ pelv0
    leg_bones = {rig.ni[n + s] for s in "lr" for n in ("thigh_", "calf_", "foot_", "ball_")}
    for j in range(len(rig.names)):
        if j in leg_bones:
            S[:, j, :3, 3] += pelv_shift
        else:
            S[:, j] = D_upper @ S[:, j]
    for s in "lr":
        info[s]["elbow"] = (D_upper[:, :3, :3] @ info[s]["elbow"][..., None])[..., 0] + D_upper[:, :3, 3]
    foot_z = joint(rig, S, "foot_l")[0, 2] - pelv_shift[2]
    leg_to(rig, S, "l", np.broadcast_to(np.array([.17, pelv1[1] - .21, foot_z]), (F, 3)))
    leg_to(rig, S, "r", np.broadcast_to(np.array([-.17, pelv1[1] + .23, foot_z]), (F, 3)))
    return P, S, info


def single_arm_cable_overhead_extension(rig, c, acts, P, S, info):
    """Match cable_overhead_extension split-stance + 25 deg lean, single working left arm overhead, resting right arm relaxed down."""
    from retarget_app3d_cable_hands import span

    F = len(S)
    t = np.asarray(acts, float)
    P, S, info = _overhead_split_stance(rig, P, S, info)

    # Relaxed resting right arm hanging naturally down by the right hip/thigh.
    u_r, l_r, h_r = (rig.ni[n + "r"] for n in ("upperarm_", "lowerarm_", "hand_"))
    Lu_r = np.linalg.norm(rig.P[l_r] - rig.P[u_r])
    Lf_r = np.linalg.norm(rig.P[h_r] - rig.P[l_r])
    sh_r = joint(rig, S, "upperarm_r")
    el_r = sh_r + Lu_r * nrm(np.array([-.20, .08, -.976]))
    wr_r = el_r + Lf_r * nrm(np.array([-.04, -.16, -.986]))
    set_hand(rig, S, info, "r", wr_r, el_r,
             np.broadcast_to(nrm(np.array([-.04, -.16, -.986])), (F, 3)),
             np.broadcast_to(nrm(np.array([.98, -.10, -.12])), (F, 3)))

    # Working left arm overhead extension matching cable_overhead_extension's elbow/forearm arc.
    u_l, l_l, h_l = (rig.ni[n + "l"] for n in ("upperarm_", "lowerarm_", "hand_"))
    Lu_l = np.linalg.norm(rig.P[l_l] - rig.P[u_l])
    Lf_l = np.linalg.norm(rig.P[h_l] - rig.P[l_l])
    sh_l = joint(rig, S, "upperarm_l")
    u_dir_l = nrm(np.array([.11, -np.sin(np.radians(18.0)), np.cos(np.radians(18.0))]))
    el_l = sh_l + u_dir_l * Lu_l
    phi = np.radians(16.0 + 82.0 * t)
    fore_l = np.stack([np.zeros(F), np.cos(phi), np.sin(phi)], 1)
    wr_l = el_l + fore_l * Lf_l
    palm_l = np.stack([np.zeros(F), -np.sin(phi), np.cos(phi)], 1)
    info["l"]["elbow"] = el_l
    grip_l = grasp(rig, P, S, info, "l", wr_l, fore_l, palm_l, .020, (.070, .033), curl=True)

    # Couple D-handle + carabiner rigidly to grip_l, swiveling around the horizontal grip bar toward the low pulley.
    named = c.named()
    grip_recs = [i for i, n in named.items() if n == "grip_main"]
    cables = [i for i, n in named.items() if n == "cable_out_main"]
    handle_prefixes = ("grip_main", "handle_main_", "carabiner_main_")
    handle_recs = [
        i for i, r in enumerate(c.recs)
        if len(r["pos"]) > 1 and i not in cables
        and (named.get(i, "").startswith(handle_prefixes) or i == 38)
    ]
    handle_objs = [i for i, (o, _, _) in enumerate(c.objs) if o["name"].startswith(handle_prefixes)]

    grip_e0 = c.ends(grip_recs[0])
    grip_ctr0 = grip_e0.mean(0)
    grip_ax0 = nrm(grip_e0[1] - grip_e0[0])
    if grip_ax0[0] < 0:
        grip_ax0 = -grip_ax0
    tip0 = max(c.ends(cables[0]), key=lambda p: p[2])
    pulley = np.array([0.0, -.222, .386])

    G = play(grip_l[:, None], acts, c.acts)[:, 0]
    gax = np.broadcast_to(np.array([1.0, 0.0, 0.0]), G.shape)

    def frame(a, d):
        a = nrm(a)
        d = nrm(d - a * (d * a).sum(-1, keepdims=True))
        return np.stack([a, d, np.cross(a, d)], -1)

    R_tot = frame(gax, pulley - G) @ frame(grip_ax0, tip0 - grip_ctr0).T
    t_tot = G - np.einsum("fij,j->fi", R_tot, grip_ctr0)

    for i in handle_recs:
        c.hold(i)
    for i in handle_objs:
        c.objs[i] = (*c.objs[i][:2], c.objs[i][2][:1])
    c.rigid(handle_recs, handle_objs, R_tot, t_tot)

    tip_final = np.einsum("fij,j->fi", R_tot, tip0) + t_tot
    for ci in cables:
        c.stand(ci, pulley, tip_final)
    for oi in c.objects("cable_out_main"):
        obj, verts, matrices = c.objs[oi]
        span(obj, np.broadcast_to(pulley, tip_final.shape), tip_final, axis=1, radial=np.linalg.norm(matrices[0, 0, :3]))
        c.objs[oi] = (obj, verts, np.asarray(obj["m"]).reshape(-1, 4, 4))
    stack_follows(c, np.linalg.norm(tip_final - pulley, axis=1))
    return P, S, info


def rope_overhead_extension(rig, c, acts, P, S, info):
    """Match cable_overhead_extension split-stance + 25 deg lean with neutral-grip rope extension clearing head and back."""
    from retarget_app3d_cable_hands import span

    F = len(S)
    t = np.asarray(acts, float)
    P, S, info = _overhead_split_stance(rig, P, S, info)

    u_l, l_l, h_l = (rig.ni[n + "l"] for n in ("upperarm_", "lowerarm_", "hand_"))
    Lu = np.linalg.norm(rig.P[l_l] - rig.P[u_l])
    Lf = np.linalg.norm(rig.P[h_l] - rig.P[l_l])

    # Forearms sweep from behind head (24 deg) to overhead lockout (98 deg), spreading slightly apart at top.
    phi = np.radians(24.0 + 74.0 * t)
    grips = []
    hand_axes = []
    for s, sg in (("l", 1.0), ("r", -1.0)):
        sh = joint(rig, S, "upperarm_" + s)
        u_dir = nrm(np.array([.04 * sg, -np.sin(np.radians(18.0)), np.cos(np.radians(18.0))]))
        el = sh + u_dir * Lu
        fx = sg * (-.26 + .20 * t)   # hands start close behind head, flare slightly outward at lockout
        fyz = np.sqrt(1.0 - fx ** 2)
        fore = np.stack([fx, fyz * np.cos(phi), fyz * np.sin(phi)], 1)
        wr = el + fore * Lf
        # Neutral rope grip: palms face inward toward each other and slightly forward/upward; axis runs thumb->pinky along rope.
        palm = nrm(np.stack([-sg * np.full(F, .92), -.22 * np.sin(phi), .22 * np.cos(phi)], 1))
        palm = nrm(palm - fore * (palm * fore).sum(1)[:, None])
        info[s]["elbow"] = el
        g = grasp(rig, P, S, info, s, wr, fore, palm, .016, (.070, .030), curl=True)
        grips.append(g)
        # Rope runs along the hand's thumb->pinky axis (axis = cross(fingers, palm) * sg points from saddle toward stopper).
        hand_axes.append(nrm(np.cross(fore, palm) * (-sg)))

    named = c.named()
    cables = [i for i, n in named.items() if n == "cable_out_main"]
    pulley = np.array([0.0, -.222, .386])
    g_c = [play(g[:, None], acts, c.acts)[:, 0] for g in grips]
    mid_g = (g_c[0] + g_c[1]) / 2
    toward = nrm(pulley - mid_g)
    half_span = np.linalg.norm(g_c[0] - g_c[1], axis=1) / 2
    strand_len = 0.365
    d_sad = np.sqrt(np.maximum(0.05, strand_len ** 2 - np.maximum(0.0, half_span - 0.022) ** 2))
    saddle_c = mid_g + toward * d_sad[:, None]

    # Hardware hub (rope_saddle, rope_neck, rope_clip) oriented so saddle bar is along +X and neck->clip aims at pulley.
    hub_names = ("rope_saddle", "rope_neck", "rope_clip")
    hub_recs = [i for i, n in named.items() if n in hub_names]
    hub_objs = [i for i, (o, _, _) in enumerate(c.objs) if o["name"] in hub_names]
    sad0_b = c.part(next(i for i, n in named.items() if n == "rope_saddle")).box(0)
    sad0 = (sad0_b[0] + sad0_b[1]) / 2
    clip_tip0 = min(c.ends(next(i for i, n in named.items() if n == "rope_clip")), key=lambda p: p[2])
    hub_dir0 = nrm(clip_tip0 - sad0)

    def orth_frame(x_in, y_in):
        x = nrm(x_in)
        y = nrm(y_in - x * (y_in * x).sum(-1, keepdims=True))
        return np.stack([x, y, np.cross(x, y)], -1)

    x_world = np.broadcast_to(np.array([1.0, 0.0, 0.0]), toward.shape)
    R_hub = orth_frame(x_world, toward) @ orth_frame(np.array([1.0, 0.0, 0.0]), hub_dir0).T
    t_hub = saddle_c - np.einsum("fij,j->fi", R_hub, sad0)
    for i in hub_recs:
        c.hold(i)
    for i in hub_objs:
        c.objs[i] = (*c.objs[i][:2], c.objs[i][2][:1])
    c.rigid(hub_recs, hub_objs, R_hub, t_hub)

    # Active cable from low pulley to rotated clip tip.
    clip_tip = np.einsum("fij,j->fi", R_hub, clip_tip0) + t_hub
    for ci in cables:
        c.stand(ci, pulley, clip_tip)
    for oi in c.objects("cable_out_main"):
        obj, verts, matrices = c.objs[oi]
        span(obj, np.broadcast_to(pulley, clip_tip.shape), clip_tip, axis=1, radial=np.linalg.norm(matrices[0, 0, :3]))
        c.objs[oi] = (obj, verts, np.asarray(obj["m"]).reshape(-1, 4, 4))

    # Place each side's rope ferrule, 9 links, grip, tails and stopper tautly along root -> grip_c[k] without scaling.
    for k, (s, sg) in enumerate((("l", 1.0), ("r", -1.0))):
        root = saddle_c + np.array([.022 * sg, 0.0, 0.0])
        gpos = g_c[k]
        d_s = nrm(gpos - root)
        # Grip + tail0 + tail1 + stop move as one rigid unit aligned with d_s centered on gpos.
        grip_group = (f"rope_grip_{s}", f"rope_tail0_{s}", f"rope_tail1_{s}", f"rope_stop_{s}")
        g_recs = [i for i, n in named.items() if n in grip_group]
        g_objs = [i for i, (o, _, _) in enumerate(c.objs) if o["name"] in grip_group]
        gi0 = next(i for i, n in named.items() if n == f"rope_grip_{s}")
        e_g0 = c.ends(gi0)
        if e_g0[1, 2] < e_g0[0, 2]:
            e_g0 = e_g0[::-1]
        g_mid0 = e_g0.mean(0)
        g_dir0 = nrm(e_g0[1] - e_g0[0])
        R_g = swing(np.broadcast_to(g_dir0, d_s.shape), d_s, np.broadcast_to([1.0, 0.0, 0.0], d_s.shape))
        t_g = gpos - np.einsum("fij,j->fi", R_g, g_mid0)
        for i in g_recs:
            c.hold(i)
        for i in g_objs:
            c.objs[i] = (*c.objs[i][:2], c.objs[i][2][:1])
        c.rigid(g_recs, g_objs, R_g, t_g)

        # Ferrule at root pointing along d_s.
        fer_name = f"rope_ferrule_{s}"
        fer_recs = [i for i, n in named.items() if n == fer_name]
        fer_objs = [i for i, (o, _, _) in enumerate(c.objs) if o["name"] == fer_name]
        e_f0 = c.ends(fer_recs[0])
        if e_f0[1, 2] < e_f0[0, 2]:
            e_f0 = e_f0[::-1]
        f_mid0 = e_f0.mean(0)
        f_dir0 = nrm(e_f0[1] - e_f0[0])
        R_f = swing(np.broadcast_to(f_dir0, d_s.shape), d_s, np.broadcast_to([1.0, 0.0, 0.0], d_s.shape))
        t_f = (root + .022 * d_s) - np.einsum("fij,j->fi", R_f, f_mid0)
        for i in fer_recs:
            c.hold(i)
        for i in fer_objs:
            c.objs[i] = (*c.objs[i][:2], c.objs[i][2][:1])
        c.rigid(fer_recs, fer_objs, R_f, t_f)

        # 9 braided rope links evenly distributed along the taut strand from root + 0.036 to gpos - 0.072.
        p_start = root + .036 * d_s
        p_end = gpos - .072 * d_s
        for idx_l in range(9):
            ln = f"rope_link{idx_l}_{s}"
            l_recs = [i for i, n in named.items() if n == ln]
            l_objs = [i for i, (o, _, _) in enumerate(c.objs) if o["name"] == ln]
            e_l0 = c.ends(l_recs[0])
            if e_l0[1, 2] < e_l0[0, 2]:
                e_l0 = e_l0[::-1]
            l_mid0 = e_l0.mean(0)
            l_dir0 = nrm(e_l0[1] - e_l0[0])
            frac = idx_l / 8.0
            l_pos = (1.0 - frac) * p_start + frac * p_end
            R_l = swing(np.broadcast_to(l_dir0, d_s.shape), d_s, np.broadcast_to([1.0, 0.0, 0.0], d_s.shape))
            t_l = l_pos - np.einsum("fij,j->fi", R_l, l_mid0)
            for i in l_recs:
                c.hold(i)
            for i in l_objs:
                c.objs[i] = (*c.objs[i][:2], c.objs[i][2][:1])
            c.rigid(l_recs, l_objs, R_l, t_l)

    stack_follows(c, np.linalg.norm(clip_tip - pulley, axis=1))
    return P, S, info


D_HANDLE_PARTS = (
    "grip_main", "handle_main_-1a", "handle_main_-1b",
    "handle_main_1a", "handle_main_1b", "handle_main_bridge",
    *(f"carabiner_main_{k}" for k in range(12)),
)


def single_arm_cable_external_rotation(rig, c, acts, P, S, info):
    """Stand sideways beside the +X tower so the cable pulls perpendicularly across in front of the abdomen, gripping a D-handle."""
    from app3d_body_v7_contacts import Clip
    from retarget_app3d_cable_hands import span

    F = len(S)
    t = np.asarray(acts, float)
    # Start from neutral standing frame 0 and move the body beside the +X tower (pulley at [1.40, -0.85, 1.029]).
    P = np.repeat(P[:1], F, 0)
    S, info = rig.skeleton(P)
    body_shift = np.array([.40, -1.00, 0.0])
    S[:, :, :3, 3] += body_shift
    for s in "lr":
        info[s]["elbow"] = info[s]["elbow"] + body_shift

    # Left resting arm hangs naturally at the left side, well behind the cable plane.
    u_l, l_l, h_l = (rig.ni[n + "l"] for n in ("upperarm_", "lowerarm_", "hand_"))
    Lu_l = np.linalg.norm(rig.P[l_l] - rig.P[u_l])
    Lf_l = np.linalg.norm(rig.P[h_l] - rig.P[l_l])
    sh_l = joint(rig, S, "upperarm_l")
    el_l = sh_l + Lu_l * nrm(np.array([.18, .05, -.982]))
    wr_l = el_l + Lf_l * nrm(np.array([.04, -.10, -.994]))
    set_hand(rig, S, info, "l", wr_l, el_l,
             np.broadcast_to(nrm(np.array([.04, -.10, -.994])), (F, 3)),
             np.broadcast_to(nrm(np.array([-.98, -.10, -.12])), (F, 3)))

    # Working right arm: upper arm tucked by the right ribs, elbow at ~90 deg, forearm sweeps horizontally +38 -> -58 deg.
    u_r, l_r, h_r = (rig.ni[n + "r"] for n in ("upperarm_", "lowerarm_", "hand_"))
    Lu_r = np.linalg.norm(rig.P[l_r] - rig.P[u_r])
    Lf_r = np.linalg.norm(rig.P[h_r] - rig.P[l_r])
    sh_r = joint(rig, S, "upperarm_r")
    # Place elbow slightly outward (-X) so it clears the ribs AND satisfies ELBOWS_STILL (0.05).
    el_r = sh_r + Lu_r * nrm(np.array([-.20, -.04, -.979]))
    e = t * t * (3.0 - 2.0 * t)
    ang = np.radians(38.0 - 96.0 * e)   # +38 deg across belly -> -58 deg externally rotated out to the right
    fore_r = np.stack([np.sin(ang), -np.cos(ang), np.zeros(F)], 1)
    wr_r = el_r + fore_r * Lf_r
    # Neutral grip: thumb up (+Z), palm faces inward toward belly/left = cross(+Z, fore_r) = [cos(ang), sin(ang), 0].
    palm_r = np.stack([np.cos(ang), np.sin(ang), np.zeros(F)], 1)
    info["r"]["elbow"] = el_r
    grip_r = grasp(rig, P, S, info, "r", wr_r, fore_r, palm_r, .018, (.070, .031), curl=True)

    # Copy the kit D-handle from the low-cable D-handle donor clip and hide the orphaned ER_end_ferrule.
    donor = Clip(c.jp.parent, "cable_tower~h=low~g=d~p=overhead_ext", c.cat)
    n_recs_before = len(c.recs)
    n_objs_before = len(c.objs)
    c.copy_parts_from(donor, D_HANDLE_PARTS)
    handle_recs = list(range(n_recs_before, len(c.recs)))
    handle_objs = list(range(n_objs_before, len(c.objs)))

    named = c.named()
    ferrule_recs = [i for i, n in named.items() if n == "ER_end_ferrule"]
    c.hide(ferrule_recs, c.objects("ER_end_ferrule"))

    # Donor frame-0 grip bar center/axis and bridge/carabiner tip direction.
    d_named = donor.named()
    d_grip_i = next(i for i, n in d_named.items() if n == "grip_main")
    d_cab_i = next(i for i, n in d_named.items() if n == "cable_out_main")
    grip_e0 = donor.ends(d_grip_i)
    grip_ctr0 = grip_e0.mean(0)
    grip_ax0 = nrm(grip_e0[1] - grip_e0[0])
    tip0 = max(donor.ends(d_cab_i), key=lambda p: p[2])

    # Align grip bar vertically (+Z) in the fist, swiveling the stirrup+carabiner straight toward the +X pulley.
    pulley = np.array([1.400, -.850, 1.0288])
    G = play(grip_r[:, None], acts, c.acts)[:, 0]
    gax = np.broadcast_to(np.array([0.0, 0.0, 1.0]), G.shape)

    def orth_frame(a, d):
        a = nrm(a)
        d = nrm(d - a * (d * a).sum(-1, keepdims=True))
        return np.stack([a, d, np.cross(a, d)], -1)

    R_tot = orth_frame(gax, pulley - G) @ orth_frame(grip_ax0, tip0 - grip_ctr0).T
    t_tot = G - np.einsum("fij,j->fi", R_tot, grip_ctr0)
    for i in handle_recs:
        c.hold(i)
    for i in handle_objs:
        c.objs[i] = (*c.objs[i][:2], c.objs[i][2][:1])
    c.rigid(handle_recs, handle_objs, R_tot, t_tot)

    # Span active outgoing cable cleanly from +X pulley to carabiner tip, and lift the +X weight stack to match.
    tip_final = np.einsum("fij,j->fi", R_tot, tip0) + t_tot
    cables = [i for i, n in named.items() if n == "cable" and len(c.recs[i]["pos"]) > 1]
    for ci in cables:
        c.stand(ci, pulley, tip_final)
    for oi in c.objects("cable"):
        obj, verts, matrices = c.objs[oi]
        span(obj, np.broadcast_to(pulley, tip_final.shape), tip_final, axis=1, radial=np.linalg.norm(matrices[0, 0, :3]))
        c.objs[oi] = (obj, verts, np.asarray(obj["m"]).reshape(-1, 4, 4))
    stack_follows(c, np.linalg.norm(tip_final - pulley, axis=1))
    return P, S, info


def hanging_windshield_wiper(rig, c, acts, P, S, info):
    """Keep straight legs raised high together and sweep evenly left-to-right (-58..+58 deg) without drooping in the middle."""
    F = len(S)
    t = np.asarray(acts, float)
    # Start from symmetric center frame 0 so arms/hands stay locked cleanly on the pullup bar and legs stay straight.
    P = np.repeat(P[:1], F, 0)
    S, info = rig.skeleton(P)

    # Gently lean the hanging upper body backward (+Y) around the pullup bar (+X rotation swings -Z toward +Y).
    bar_piv = np.array([0.0, -.100, 2.300])
    R_back = rodrigues(np.array([np.radians(14.0), 0.0, 0.0]))
    D_back = about(np.broadcast_to(R_back, (F, 3, 3)), np.broadcast_to(bar_piv, (F, 3)))
    hand_set = set(rig.hand)
    wr_keep = {s: joint(rig, S, "hand_" + s).copy() for s in "lr"}
    for j in range(len(rig.names)):
        if j not in hand_set:
            S[:, j] = D_back @ S[:, j]
    for s in "lr":
        info[s]["elbow"] = (D_back[:, :3, :3] @ info[s]["elbow"][..., None])[..., 0] + D_back[:, :3, 3]
        place_arm(rig, S, info, s, wrist=wr_keep[s])

    def apply_chain(bone_names, pivot_pos, R_seq):
        D = about(R_seq, pivot_pos)
        for nm in bone_names:
            j = rig.ni[nm]
            S[:, j] = D @ S[:, j]

    leg_all = [n + s for s in "lr" for n in ("thigh_", "calf_", "foot_", "ball_")]
    # Curl lower spine smoothly forward-up (-X rotation curls -Z toward -Y and lifts pelvis/legs higher).
    curl_8 = np.broadcast_to(rodrigues(np.array([np.radians(-8.0), 0.0, 0.0])), (F, 3, 3))
    apply_chain(["spine_02", "spine_01", "pelvis", *leg_all], joint(rig, S, "spine_03"), curl_8)
    apply_chain(["spine_01", "pelvis", *leg_all], joint(rig, S, "spine_02"), curl_8)
    apply_chain(["pelvis", *leg_all], joint(rig, S, "spine_01"), curl_8)

    # Pitch both straight legs rigidly upward around the hip axis (+22 deg more -> ~74 deg high center elevation).
    hip_mid = (joint(rig, S, "thigh_l") + joint(rig, S, "thigh_r")) / 2
    pitch_up = np.broadcast_to(rodrigues(np.array([np.radians(-22.0), 0.0, 0.0])), (F, 3, 3))
    apply_chain(leg_all, hip_mid, pitch_up)

    # Compute the actual center leg axis so the wiper axis is strictly orthogonal to it (pure flat wiper plane, no middle droop).
    ft_mid = (joint(rig, S, "foot_l")[0] + joint(rig, S, "foot_r")[0]) / 2
    leg_dir = nrm(ft_mid - hip_mid[0])
    wiper_ax = nrm(np.cross(np.array([1.0, 0.0, 0.0]), leg_dir))   # orthogonal to leg_dir in YZ plane -> pure windshield-wiper sweep

    # Sweep evenly from -58 deg (right) through 0 deg (straight up center, peak height) to +58 deg (left).
    phi = np.radians(58.0) * (2.0 * t - 1.0)
    apply_chain(["spine_02", "spine_01", "pelvis", *leg_all], joint(rig, S, "spine_02"), rodrigues(np.outer(0.15 * phi, wiper_ax)))
    apply_chain(["spine_01", "pelvis", *leg_all], joint(rig, S, "spine_01"), rodrigues(np.outer(0.35 * phi, wiper_ax)))
    apply_chain(["pelvis", *leg_all], joint(rig, S, "pelvis"), rodrigues(np.outer(0.50 * phi, wiper_ax)))
    return P, S, info


def decline_dumbbell_pad_level(rig, c, acts, P, S, info):
    """lower the decline dumbbell back pad assembly 25 mm to match decline barbell so the back rests on the pad instead of sinking 22-26 mm"""
    drop = np.array([0.0, 0.0, -.025])
    pad_names = ("back_pad", "back_pad_rail", "back_pad_mount", "back_pad_mount.001")
    # Include the unnamed backing plate (rec 2) tucked directly under back_pad.
    recs = sorted({*c.pick(*pad_names), *c.pick(lo=(-.14, -.45, .08), hi=(.14, .59, .51))} - set(c.pick("support", "support.001", "base")))
    c.rigid(recs, c.objects(*pad_names), np.eye(3), drop)
    for si in c.pick("support"):
        a, b = c.ends(si)
        if max(a[2], b[2]) > .20:
            c.aim(si, (b if b[2] > a[2] else a) + drop)
    return P, S, info


def single_arm_bayesian_curl(rig, c, acts, P, S, info):
    """Align the working right arm in the low-pulley cable plane with elbows tucked behind the torso, relaxed left arm, and taut D-handle/cable."""
    from retarget_app3d_cable_hands import span

    F = len(S)
    t = np.asarray(acts, float)
    # Start from frame 0 upright standing pose and shift cleanly into the pulley plane (pulley x=0, y=-0.228, z=0.400).
    P = np.repeat(P[:1], F, 0)
    S, info = rig.skeleton(P)
    # Plant feet flush on floor (original clip hovered +4.5 mm above z=0) and step forward to y=-1.02 (matching bayesian_curl)
    # so the cable enters cleanly below the forearm across the full curl with 0 mm clash.
    pel0 = joint(rig, S, "pelvis")[0].copy()
    body_shift = np.array([.24 - pel0[0], -1.02 - pel0[1], -.005])
    S[:, :, :3, 3] += body_shift
    for s in "lr":
        info[s]["elbow"] = info[s]["elbow"] + body_shift

    # Slight athletic 10 deg forward lean matching bayesian_curl, with right foot forward and left foot back so cable clears the right leg cleanly.
    pel1 = joint(rig, S, "pelvis")[0].copy()
    pel_drop = np.array([0.0, 0.0, -.025])
    pel2 = pel1 + pel_drop
    R_lean = rodrigues(np.array([np.radians(10.0), 0.0, 0.0]))
    D_upper = np.tile(np.eye(4), (F, 1, 1))
    D_upper[:, :3, :3] = R_lean
    D_upper[:, :3, 3] = pel2 - R_lean @ pel1
    leg_bones = {rig.ni[n + s] for s in "lr" for n in ("thigh_", "calf_", "foot_", "ball_")}
    for j in range(len(rig.names)):
        if j in leg_bones:
            S[:, j, :3, 3] += pel_drop
        else:
            S[:, j] = D_upper @ S[:, j]
    for s in "lr":
        info[s]["elbow"] = (D_upper[:, :3, :3] @ info[s]["elbow"][..., None])[..., 0] + D_upper[:, :3, 3]
    foot_z = joint(rig, S, "foot_r")[0, 2] - pel_drop[2]
    leg_to(rig, S, "r", np.broadcast_to(np.array([pel2[0] - .09, pel2[1] - .17, foot_z]), (F, 3)))
    leg_to(rig, S, "l", np.broadcast_to(np.array([pel2[0] + .12, pel2[1] + .20, foot_z]), (F, 3)))

    # Relaxed resting left arm hanging naturally beside the left hip/thigh (clears V7 lats with 0 mm torso clash).
    u_l, l_l, h_l = (rig.ni[n + "l"] for n in ("upperarm_", "lowerarm_", "hand_"))
    Lu_l = np.linalg.norm(rig.P[l_l] - rig.P[u_l])
    Lf_l = np.linalg.norm(rig.P[h_l] - rig.P[l_l])
    sh_l = joint(rig, S, "upperarm_l")
    el_l = sh_l + Lu_l * nrm(np.array([.28, .08, -.957]))
    wr_l = el_l + Lf_l * nrm(np.array([.06, -.12, -.991]))
    set_hand(rig, S, info, "l", wr_l, el_l,
             np.broadcast_to(nrm(np.array([.06, -.12, -.991])), (F, 3)),
             np.broadcast_to(nrm(np.array([-.98, -.10, -.12])), (F, 3)))

    # Working right arm: upper arm pinned behind torso directly in the pulley plane (clears torso cleanly, ~14 deg natural hang).
    u_r, l_r, h_r = (rig.ni[n + "r"] for n in ("upperarm_", "lowerarm_", "hand_"))
    Lu_r = np.linalg.norm(rig.P[l_r] - rig.P[u_r])
    Lf_r = np.linalg.norm(rig.P[h_r] - rig.P[l_r])
    sh_r = joint(rig, S, "upperarm_r")
    e = t * t * (3.0 - 2.0 * t)
    # Shoulder extended behind torso (+Y) in the cable plane x ~ 0; stays firmly behind shoulder line throughout the curl.
    u_dir_r = nrm(np.stack([np.full(F, -.24), .48 - .04 * e, np.full(F, -.843)], 1))
    el_r = sh_r + Lu_r * u_dir_r

    # Forearm curls cleanly in the sagittal/cable plane: -102 deg -> +14 deg with slight natural inward curl toward shoulder
    # so the cable passes strictly clear below/outside the forearm (0 mm penetration).
    theta = np.radians(-102.0 + 116.0 * e)
    fx = .14 * e
    fyz = np.sqrt(1.0 - fx ** 2)
    fore_r = np.stack([fx, -fyz * np.cos(theta), fyz * np.sin(theta)], 1)
    palm_r = nrm(np.stack([np.zeros(F), np.sin(theta), np.cos(theta)], 1) - fore_r * (np.sin(theta) * (-fyz * np.cos(theta)) + np.cos(theta) * (fyz * np.sin(theta)))[:, None])
    wr_r = el_r + Lf_r * fore_r
    info["r"]["elbow"] = el_r
    grip_r = grasp(rig, P, S, info, "r", wr_r, fore_r, palm_r, .018, (.070, .031), curl=True)

    # Couple D-handle rigidly to grip_r, swiveling around horizontal grip bar toward the low pulley [0, -0.228, 0.400].
    named = c.named()
    grip_recs = [i for i, n in named.items() if n == "grip"]
    handle_recs = [i for i, n in named.items() if n in ("grip", "handle_link")]
    handle_objs = [i for i, (o, _, _) in enumerate(c.objs) if o["name"].split(".")[0] in ("grip", "handle_link")]
    cables = [i for i, n in named.items() if n == "cable" and len(c.recs[i]["pos"]) > 1]

    grip_e0 = c.ends(grip_recs[0])
    grip_ctr0 = grip_e0.mean(0)
    grip_ax0 = nrm(grip_e0[1] - grip_e0[0])
    if grip_ax0[0] < 0:
        grip_ax0 = -grip_ax0
    tip0 = max(c.ends(cables[0]), key=lambda p: p[2])
    pulley = np.array([0.0, -.228, .400])

    G = play(grip_r[:, None], acts, c.acts)[:, 0]
    gax = np.broadcast_to(np.array([1.0, 0.0, 0.0]), G.shape)

    def orth_frame(a, d):
        a = nrm(a)
        d = nrm(d - a * (d * a).sum(-1, keepdims=True))
        return np.stack([a, d, np.cross(a, d)], -1)

    R_tot = orth_frame(gax, pulley - G) @ orth_frame(grip_ax0, tip0 - grip_ctr0).T
    t_tot = G - np.einsum("fij,j->fi", R_tot, grip_ctr0)
    for i in handle_recs:
        c.hold(i)
    for i in handle_objs:
        c.objs[i] = (*c.objs[i][:2], c.objs[i][2][:1])
    c.rigid(handle_recs, handle_objs, R_tot, t_tot)

    tip_final = np.einsum("fij,j->fi", R_tot, tip0) + t_tot
    for ci in cables:
        c.stand(ci, pulley, tip_final)
    for oi in c.objects("cable.025"):
        obj, verts, matrices = c.objs[oi]
        span(obj, np.broadcast_to(pulley, tip_final.shape), tip_final, axis=1, radial=np.linalg.norm(matrices[0, 0, :3]))
        c.objs[oi] = (obj, verts, np.asarray(obj["m"]).reshape(-1, 4, 4))
    stack_follows(c, np.linalg.norm(tip_final - pulley, axis=1))
    return P, S, info


def incline_curl(rig, c, acts, P, S, info):
    """Hang both upper arms vertically beside the incline bench (no W-curl flare or forward elbow drift) and curl smoothly with natural bottom-neutral to top-supinated rotation."""
    F = len(S)
    t = np.asarray(acts, float)
    # Keep the clean seated frame-0 trunk/legs; rebuild both arms and rigidly carry both pre-fitted dumbbells from frame 0.
    P = np.repeat(P[:1], F, 0)
    S, info = rig.skeleton(P)
    w_ref = {s: joint(rig, S, "hand_" + s)[0].copy() for s in "lr"}
    el_ref = {s: info[s]["elbow"][0].copy() for s in "lr"}
    f_ref = {s: nrm(w_ref[s] - el_ref[s]) for s in "lr"}
    hand_bones = {s: [j for j in rig.hand if rig.names[j].endswith("_" + s)] for s in "lr"}
    H_ref = {s: S[:1, hand_bones[s]].copy() for s in "lr"}

    named = c.named()
    bx = c.boxes()
    idx_c = np.interp(c.acts, acts, np.arange(F)).round().astype(int)
    e = t * t * (3.0 - 2.0 * t)
    # Stay neutral beside the seat/thighs until the forearm rises clearly above thigh height (e~0.64), then supinate cleanly into palm-up.
    sup = (lambda x: x * x * (3.0 - 2.0 * x))(np.clip((e - 0.64) / 0.30, 0.0, 1.0))

    def orth_frame(a, b):
        a = nrm(a)
        b = nrm(b - a * (b * a).sum(-1, keepdims=True))
        return np.stack([a, b, np.cross(a, b)], -1)

    for s, sg in (("l", 1.0), ("r", -1.0)):
        sh = joint(rig, S, "upperarm_" + s)
        u, l, h = (rig.ni[n + s] for n in ("upperarm_", "lowerarm_", "hand_"))
        Lu = np.linalg.norm(rig.P[l] - rig.P[u])
        Lf = np.linalg.norm(rig.P[h] - rig.P[l])

        # Vertical hanging upper arm pinned beside the torso/bench (~15 deg natural outward clearance, virtually zero forward drift).
        u_dir = nrm(np.stack([np.full(F, .26 * sg), -.02 - .04 * e, np.full(F, -.965)], 1))
        elbow = sh + u_dir * Lu

        # Forearm sweeps cleanly in the sagittal plane from -76 deg (hanging down with soft elbow) to +54 deg (peak supinated curl).
        theta = np.radians(-76.0 + 130.0 * e)
        fx = sg * (.16 + .06 * sup)
        fyz = np.sqrt(1.0 - fx ** 2)
        fore = np.stack([fx, -fyz * np.cos(theta), fyz * np.sin(theta)], 1)
        wrist = elbow + fore * Lf

        # Reference frame-0 dumbbell shaft axis oriented toward +X (left) / -X (right) -> thumb-to-pinky alignment.
        side_recs = [i for i, r in enumerate(c.recs) if len(r["pos"]) > 1 and ((bx[i][0][0] + bx[i][1][0]) * sg > 0)]
        side_objs = [i for i, (_, v, m) in enumerate(c.objs) if len(m) > 1 and
                     ((v @ m[0, :3, :3] + m[0, 3, :3])[:, 0].mean() * sg > 0)]
        h_rec = next(i for i in side_recs if named.get(i) == "handle")
        he0 = c.ends(h_rec)
        ax_ref = nrm(he0[1] - he0[0])
        if ax_ref[0] * sg < 0:
            ax_ref = -ax_ref

        p_up = np.stack([np.zeros(F), np.sin(theta), np.cos(theta)], 1)
        x_out = np.broadcast_to(np.array([sg, 0.0, 0.0]), (F, 3))
        roll = np.radians(80.0) * sup[:, None]
        ax_goal = nrm(np.cos(roll) * p_up + np.sin(roll) * x_out)

        R_hand = orth_frame(fore, ax_goal) @ orth_frame(f_ref[s][None], ax_ref[None])[0].T
        D = about(R_hand, np.repeat(w_ref[s][None], F, 0))
        D[:, :3, 3] += wrist - w_ref[s]

        for i, j in enumerate(hand_bones[s]):
            S[:, j] = D @ H_ref[s][:, i]
        info[s]["elbow"] = elbow
        place_arm(rig, S, info, s, shoulder=sh, wrist=wrist)

        for i in side_recs:
            c.hold(i)
        for i in side_objs:
            c.objs[i] = (*c.objs[i][:2], c.objs[i][2][:1])
        Dc = D[idx_c]
        c.rigid(side_recs, side_objs, Dc[:, :3, :3], Dc[:, :3, 3])
    return P, S, info


def machine_dip_upright(rig, c, acts, P, S, info):
    """Straighten the slumped thoracic spine and drooping head segment-by-segment so the whole back rests flush against the vertical backrest pad, keeping hands locked on the dip handles."""
    F = len(S)
    wr_keep = {s: joint(rig, S, "hand_" + s).copy() for s in "lr"}
    el_orig = {s: info[s]["elbow"].copy() for s in "lr"}
    hand_bones = {s: [j for j in rig.hand if rig.names[j].endswith("_" + s)] for s in "lr"}
    H_keep = {s: S[:, hand_bones[s]].copy() for s in "lr"}

    def rot_chain(bones, piv_name, deg):
        piv = joint(rig, S, piv_name)
        R = np.broadcast_to(rodrigues(np.array([np.radians(deg), 0.0, 0.0])), (F, 3, 3))
        D = about(R, piv)
        for nm in bones:
            j = rig.ni[nm]
            S[:, j] = D @ S[:, j]

    upper = ["spine_03", "neck_01", "head", "clavicle_l", "clavicle_r", "upperarm_l", "upperarm_r"]
    # Straighten progressively up the spine so pelvis..spine_03 all sit flush along the original vertical back_pad (y=0.165) without over-compressing the cushion.
    rot_chain(["spine_02", *upper], "spine_01", -1.5)
    rot_chain(upper, "spine_02", -6.0)
    rot_chain(["neck_01", "head"], "spine_03", -6.0)
    rot_chain(["head"], "neck_01", -17.0)

    # Keep hands locked on the machine dip handles and keep elbows slightly higher/outside so forearms stay 0 mm clear of dip_arm_front.
    u, l, h = (rig.ni[n + "l"] for n in ("upperarm_", "lowerarm_", "hand_"))
    Lu = np.linalg.norm(rig.P[l] - rig.P[u])
    Lf = np.linalg.norm(rig.P[h] - rig.P[l])
    for s, sg in (("l", 1.0), ("r", -1.0)):
        for i, j in enumerate(hand_bones[s]):
            S[:, j] = H_keep[s][:, i]
        sh = joint(rig, S, "upperarm_" + s)
        wr = wr_keep[s]
        chord = wr - sh
        d = np.linalg.norm(chord, axis=1)
        ux = chord / np.maximum(d, 1e-6)[:, None]
        along = np.clip((Lu ** 2 + d ** 2 - Lf ** 2) / (2.0 * d), -Lu, Lu)
        out = np.sqrt(np.maximum(0.0, Lu ** 2 - along ** 2))
        hint = nrm(el_orig[s] - sh + np.array([.06 * sg, -.04, .12]))
        perp = nrm(hint - (hint * ux).sum(1)[:, None] * ux)
        info[s]["elbow"] = sh + along[:, None] * ux + out[:, None] * perp
        place_arm(rig, S, info, s, shoulder=sh, wrist=wr)
    return P, S, info


def conventional_deadlift_setup(rig, c, acts, P, S, info):
    """Wedge the hips slightly lower, extend the upper thoracic spine, and lift the drooping head at the start of conventional deadlift (fading smoothly to 0 at lockout) while keeping feet planted and hands locked on the bar."""
    F = len(S)
    t = np.asarray(acts, float)
    # Smoothly fade the setup adjustment from 1.0 at bottom (f=0) to 0.0 at lockout (f=64).
    w = (1.0 - t) ** 1.6
    wr_keep = {s: joint(rig, S, "hand_" + s).copy() for s in "lr"}
    hand_bones = {s: [j for j in rig.hand if rig.names[j].endswith("_" + s)] for s in "lr"}
    H_keep = {s: S[:, hand_bones[s]].copy() for s in "lr"}
    ft_keep = {s: joint(rig, S, "foot_" + s).copy() for s in "lr"}
    ft_bones = {s: (S[:, rig.ni["foot_" + s]].copy(), S[:, rig.ni["ball_" + s]].copy()) for s in "lr"}

    # Pivot pelvis..head around the shoulder midpoint by -10 deg (-X) at bottom so hips wedge down ~65 mm and back rises from 64 deg to ~54 deg while shoulders stay directly above the bar.
    sh_mid = (joint(rig, S, "upperarm_l") + joint(rig, S, "upperarm_r")) / 2
    R_wedge = rodrigues(np.outer(np.radians(-10.0) * w, [1.0, 0.0, 0.0]))
    D_wedge = about(R_wedge, sh_mid)
    body_bones = [
        "pelvis", "spine_01", "spine_02", "spine_03", "neck_01", "head",
        "clavicle_l", "clavicle_r", "upperarm_l", "upperarm_r", "thigh_l", "thigh_r",
    ]
    for nm in body_bones:
        j = rig.ni[nm]
        S[:, j] = D_wedge @ S[:, j]

    # Open the chest (thoracic extension) and bring the drooping head to neutral in line with the spine.
    def rot_chain(bones, piv_name, deg):
        piv = joint(rig, S, piv_name)
        R = rodrigues(np.outer(np.radians(deg) * w, [1.0, 0.0, 0.0]))
        D = about(R, piv)
        for nm in bones:
            j = rig.ni[nm]
            S[:, j] = D @ S[:, j]

    rot_chain(["spine_03", "neck_01", "head", "clavicle_l", "clavicle_r", "upperarm_l", "upperarm_r"], "spine_02", -5.5)
    rot_chain(["neck_01", "head"], "spine_03", -6.0)
    rot_chain(["head"], "neck_01", -14.0)

    # Re-plant both legs cleanly onto the original floor-fixed feet and keep hands locked on the barbell with straight arms.
    for s in "lr":
        leg_to(rig, S, s, ft_keep[s])
        S[:, rig.ni["foot_" + s]] = ft_bones[s][0]
        S[:, rig.ni["ball_" + s]] = ft_bones[s][1]
        for i, j in enumerate(hand_bones[s]):
            S[:, j] = H_keep[s][:, i]
        sh = joint(rig, S, "upperarm_" + s)
        wr = wr_keep[s]
        # Keep arms straight/slightly soft behind the bar line.
        info[s]["elbow"] = (sh + wr) / 2 + np.array([.02 if s == "l" else -.02, .025, 0.0])
        place_arm(rig, S, info, s, shoulder=sh, wrist=wr)
    return P, S, info


def sumo_deadlift_stance(rig, c, acts, P, S, info):
    """Narrow the overly wide 963 mm sumo deadlift stance to an athletic 690 mm (~2.2x shoulder width), lifting lockout height naturally and keeping knees tracking outward over toes with 0 mm bar/torso clash."""
    F = len(S)
    t = np.asarray(acts, float)
    # Move each foot inward from +/-481 mm to +/-345 mm (690 mm stance) while preserving exact floor contact and turned-out sumo foot angle.
    foot_target_x = 0.345
    ft0 = {s: joint(rig, S, "foot_" + s).copy() for s in "lr"}
    foot_dx = {s: (foot_target_x if s == "l" else -foot_target_x) - ft0[s][:, 0] for s in "lr"}
    foot_save = {s: (S[:, rig.ni["foot_" + s]].copy(), S[:, rig.ni["ball_" + s]].copy()) for s in "lr"}

    # With a narrower stance, the straight-leg lockout stands ~50 mm taller; smoothly lift upper body + barbell from 0 mm at floor (f=0) to +50 mm at lockout (f=64).
    # Keep barbell slightly forward (-48 mm in Y) so the shaft clears shins and V7 thighs with 0 mm clash and plates rest flush on floor (z=0.0 mm) at f=0.
    lift_z = 0.050 * t
    bar_shift = np.stack([np.zeros(F), np.full(F, -.048), lift_z], 1)
    # Shift pelvis slightly back (+22 mm at bottom fading to 0 at lockout) so knees stay strictly behind the barbell plane.
    body_shift = np.stack([np.zeros(F), .022 * (1.0 - t), lift_z], 1)

    foot_bones = {rig.ni[n + s] for s in "lr" for n in ("foot_", "ball_")}
    hand_set = set(rig.hand)

    for j in range(len(rig.names)):
        if j in foot_bones:
            continue
        elif j in hand_set:
            S[:, j, :3, 3] += bar_shift
        else:
            S[:, j, :3, 3] += body_shift

    for s, sg in (("l", 1.0), ("r", -1.0)):
        ft_new = ft0[s].copy()
        ft_new[:, 0] += foot_dx[s]
        hip = joint(rig, S, "thigh_" + s)
        u_leg = rig.ni["thigh_" + s]
        k_leg = rig.ni["calf_" + s]
        f_leg = rig.ni["foot_" + s]
        L1 = np.linalg.norm(rig.P[k_leg] - rig.P[u_leg])
        L2 = np.linalg.norm(rig.P[f_leg] - rig.P[k_leg])
        chord = ft_new - hip
        d = np.linalg.norm(chord, axis=1)
        d_clamped = np.minimum(d, 0.999 * (L1 + L2))
        ux = chord / np.maximum(d, 1e-6)[:, None]
        along = np.clip((L1 ** 2 + d_clamped ** 2 - L2 ** 2) / (2.0 * d_clamped), -L1, L1)
        out = np.sqrt(np.maximum(0.0, L1 ** 2 - along ** 2))
        # Direct knees outward along the sumo foot line ([0.88*sg, -0.47, 0.05]) so shins stay vertical and behind the barbell.
        knee_hint = nrm(np.broadcast_to(np.array([.88 * sg, -.47, .05]), (F, 3)))
        perp = nrm(knee_hint - (knee_hint * ux).sum(1)[:, None] * ux)
        knee = hip + along[:, None] * ux + out[:, None] * perp
        aim_leg(rig, S, s, knee - hip, ft_new - knee)
        # Restore flat floor-planted foot & ball translated strictly along X by foot_dx.
        f_j, b_j = rig.ni["foot_" + s], rig.ni["ball_" + s]
        S[:, f_j] = foot_save[s][0]
        S[:, b_j] = foot_save[s][1]
        S[:, f_j, 0, 3] += foot_dx[s]
        S[:, b_j, 0, 3] += foot_dx[s]

        # Keep straight arms gripping the barbell with slight outward/forward elbow clearance so arms never clip V7 ribs/lats.
        sh = joint(rig, S, "upperarm_" + s)
        wr = joint(rig, S, "hand_" + s)
        info[s]["elbow"] = (sh + wr) / 2 + np.array([.075 * sg, -.045, 0.0])
        place_arm(rig, S, info, s, shoulder=sh, wrist=wr)

    # Carry the entire barbell assembly rigidly by bar_shift (plates stay at z=0.0 mm at f=0, rise +50 mm at lockout).
    idx_c = np.interp(c.acts, acts, np.arange(F)).round().astype(int)
    moving_recs = [i for i, r in enumerate(c.recs) if len(r["pos"]) > 1]
    moving_objs = [i for i, (_, _, M) in enumerate(c.objs) if len(M) > 1]
    c.rigid(moving_recs, moving_objs, np.eye(3), bar_shift[idx_c])
    return P, S, info


def single_arm_landmine_grip(rig, c, acts, P, S, info):
    """Wrap the working right hand firmly around the 50 mm Olympic loading sleeve end (using grasp with curl=True) and relax the resting left arm clear of the V7 torso."""
    F = len(S)
    P = P.copy()
    named = c.named()
    slv_i = next(i for i, n in named.items() if n == "loading_sleeve")
    et_c = ends_over_time(c, slv_i)
    # Order each frame's sleeve ends so e0 is lower (collar side) and e1 is upper (sleeve tip).
    e0_c = np.where((et_c[:, 1, 2] < et_c[:, 0, 2])[:, None], et_c[:, 1], et_c[:, 0])
    e1_c = np.where((et_c[:, 1, 2] < et_c[:, 0, 2])[:, None], et_c[:, 0], et_c[:, 1])
    e0 = play(e0_c[:, None], c.acts, acts)[:, 0]
    e1 = play(e1_c[:, None], c.acts, acts)[:, 0]
    ax = nrm(e1 - e0)  # points along sleeve toward tip/shoulder

    # Place the fist center 55 mm down from the sleeve end cap (squarely on the bare 50 mm sleeve tip above the collar).
    grip_target = e1 - 0.055 * ax
    # Orthonormal basis perpendicular to sleeve axis `ax`: x_in = +X (inward toward chest), u_up = cross(+X, ax) (forward-up).
    x_in = np.broadcast_to(np.array([1.0, 0.0, 0.0]), (F, 3))
    u_up = nrm(np.cross(x_in, ax))
    # Clean neutral-press grip: palm faces inward (+X) pressing into the sleeve, fingers curl forward-up (+u_up), thumb along +ax toward tip.
    # Wrist sits cleanly outside the 25 mm-radius sleeve so forearm never intersects the sleeve at the bottom of the press.
    a = np.radians(-6.0)
    palm_r = nrm(np.cos(a) * x_in + np.sin(a) * u_up)
    fingers_r = nrm(np.cross(palm_r, ax))  # guarantees cross(fingers_r, palm_r) == +ax

    # Solve exact wrist position so grasp()'s fitted grip center lands squarely on grip_target (radius = 0.025 m for 50 mm Olympic sleeve).
    h_r, mid_r, idx_r, pky_r = (rig.P[rig.ni[n + "r"]] for n in ("hand_", "middle_01_", "index_01_", "pinky_01_"))
    fwd0 = nrm(mid_r - h_r)
    nrm0 = nrm(np.cross(fwd0, pky_r - idx_r))
    nrm0 *= -np.sign(nrm0[0] * (-1.0))
    ax0 = np.cross(fwd0, nrm0)
    off_local = 0.070 * fwd0 + 0.038 * nrm0 - 0.010 * ax0
    R_r = np.stack([fingers_r, palm_r, np.cross(fingers_r, palm_r)], -1) @ np.stack([fwd0, nrm0, ax0])
    wr_r = grip_target - np.einsum("fij,j->fi", R_r, off_local)

    # Keep natural elbow trajectory outside-below the sleeve so forearm clears the 50 mm sleeve cleanly (0 mm clash).
    sh_r = joint(rig, S, "upperarm_r")
    u_j, l_j, h_j = (rig.ni[n + "r"] for n in ("upperarm_", "lowerarm_", "hand_"))
    Lu = np.linalg.norm(rig.P[l_j] - rig.P[u_j])
    Lf = np.linalg.norm(rig.P[h_j] - rig.P[l_j])
    chord = wr_r - sh_r
    d = np.linalg.norm(chord, axis=1)
    d_clamped = np.minimum(d, 0.996 * (Lu + Lf))
    ux = chord / np.maximum(d, 1e-6)[:, None]
    along = np.clip((Lu ** 2 + d_clamped ** 2 - Lf ** 2) / (2.0 * d_clamped), -Lu, Lu)
    out = np.sqrt(np.maximum(0.0, Lu ** 2 - along ** 2))
    el_hint = nrm(np.broadcast_to(np.array([-.48, -.10, -.87]), (F, 3)))
    perp = nrm(el_hint - (el_hint * ux).sum(1)[:, None] * ux)
    info["r"]["elbow"] = sh_r + along[:, None] * ux + out[:, None] * perp
    grasp(rig, P, S, info, "r", wr_r, fingers_r, palm_r, .025, (.070, .038), curl=True)

    # Relax the resting left arm slightly outward (+35 mm) so it clears the V7 torso cleanly (0 mm chest/lat penetration).
    sh_l = joint(rig, S, "upperarm_l")
    u_l, l_l, h_l = (rig.ni[n + "l"] for n in ("upperarm_", "lowerarm_", "hand_"))
    Lu_l = np.linalg.norm(rig.P[l_l] - rig.P[u_l])
    Lf_l = np.linalg.norm(rig.P[h_l] - rig.P[l_l])
    el_l = sh_l + Lu_l * nrm(np.array([.26, .06, -.964]))
    wr_l = el_l + Lf_l * nrm(np.array([.06, -.12, -.991]))
    set_hand(rig, S, info, "l", wr_l, el_l,
             np.broadcast_to(nrm(np.array([.06, -.12, -.991])), (F, 3)),
             np.broadcast_to(nrm(np.array([-.98, -.10, -.12])), (F, 3)))
    return P, S, info


def assisted_dip_motion(rig, c, acts, P, S, info):
    """Match chest_dip's controlled ~26 deg forward lean at the bottom while keeping knees flush on the moving knee pad and hands locked on the dip grips."""
    F = len(S)
    # Use the knee pad's exact vertical travel so knees stay locked to the pad across all frames without moving any machine parts.
    kp = c.pick("knee_pad")[0]
    kp_z_c = c.recs[kp]["pos"][:, 2]
    dz_c = kp_z_c - kp_z_c[0]
    dz = np.interp(acts, c.acts, dz_c)
    e = dz / min(dz.min(), -1e-6)  # 0 at top lockout -> 1 at bottom dip, locked to pad motion

    # Start from the clean upright frame 0 so the spine stays straight instead of collapsing to 45-52 deg.
    P = np.repeat(P[:1], F, 0)
    S, info = rig.skeleton(P)
    pel0 = joint(rig, S, "pelvis")[0].copy()
    wr0 = {s: joint(rig, S, "hand_" + s)[0].copy() for s in "lr"}
    hand_bones = {s: [j for j in rig.hand if rig.names[j].endswith("_" + s)] for s in "lr"}
    H0 = {s: S[:, hand_bones[s]].copy() for s in "lr"}

    # Assisted dip faces -Y, so forward lean is a positive rotation around +X (+20 deg added to f=0's ~6 deg -> ~26 deg athletic dip lean).
    lean_add = np.radians(20.0) * e
    R_upper = rodrigues(np.outer(lean_add, [1.0, 0.0, 0.0]))
    pel_shift = np.stack([np.zeros(F), np.zeros(F), dz], 1)
    pel_new = pel0 + pel_shift
    D_upper = np.tile(np.eye(4), (F, 1, 1))
    D_upper[:, :3, :3] = R_upper
    D_upper[:, :3, 3] = pel_new - np.einsum("fij,j->fi", R_upper, pel0)

    leg_bones = {rig.ni[n + s] for s in "lr" for n in ("thigh_", "calf_", "foot_", "ball_")}
    hand_set = set(rig.hand)
    for j in range(len(rig.names)):
        if j in hand_set:
            continue
        elif j in leg_bones:
            # Translate kneeling legs strictly vertically with the knee pad so knee-pad contact never drifts or slides.
            S[:, j, :3, 3] += pel_shift
        else:
            S[:, j] = D_upper @ S[:, j]

    # Keep both hands locked on the dip grips and aim elbows cleanly back (+Y) and slightly outward (±X) clear of the torso.
    u, l, h = (rig.ni[n + "l"] for n in ("upperarm_", "lowerarm_", "hand_"))
    Lu = np.linalg.norm(rig.P[l] - rig.P[u])
    Lf = np.linalg.norm(rig.P[h] - rig.P[l])
    for s, sg in (("l", 1.0), ("r", -1.0)):   # facing -Y -> left is +X, right is -X
        for i, j in enumerate(hand_bones[s]):
            S[:, j] = H0[s][:, i]
        sh = joint(rig, S, "upperarm_" + s)
        wr = np.repeat(wr0[s][None], F, 0)
        chord = wr - sh
        d = np.linalg.norm(chord, axis=1)
        d_clamped = np.minimum(d, 0.999 * (Lu + Lf))
        ux = chord / np.maximum(d, 1e-6)[:, None]
        along = np.clip((Lu ** 2 + d_clamped ** 2 - Lf ** 2) / (2.0 * d_clamped), -Lu, Lu)
        out = np.sqrt(np.maximum(0.0, Lu ** 2 - along ** 2))
        hint = nrm(np.broadcast_to(np.array([.45 * sg, .89, .05]), (F, 3)))
        perp = nrm(hint - (hint * ux).sum(1)[:, None] * ux)
        info[s]["elbow"] = sh + along[:, None] * ux + out[:, None] * perp
        place_arm(rig, S, info, s, shoulder=sh, wrist=wr)
    return P, S, info


def neutral_body(rig, S, R, pelvis):
    """stand the trunk, head and shoulder girdle in their rest alignment (straight back), turned by R (f,3,3) with the pelvis joint at `pelvis` (f,3)"""
    D = np.tile(np.eye(4), (len(S), 1, 1))
    D[:, :3, :3], D[:, :3, 3] = R, pelvis - R @ rig.P[rig.ni["pelvis"]]
    for n in ("pelvis", "spine_01", "spine_02", "spine_03", "neck_01", "head", *(k + s for s in "lr" for k in ("clavicle_", "thigh_", "calf_", "foot_", "ball_"))):
        S[:, rig.ni[n]] = D
    return D


def straight_limb(rig, names, a, b, hint):
    """middle joint of a two-bone limb from a to b (f,3), bending towards hint (f,3)"""
    L1, L2 = (np.linalg.norm(rig.P[rig.ni[y]] - rig.P[rig.ni[x]]) for x, y in zip(names, names[1:]))
    d = np.linalg.norm(b - a, axis=1)
    x = (b - a) / d[:, None]
    d = np.minimum(d, L1 + L2 - 1e-6)
    along = (L1 ** 2 + d ** 2 - L2 ** 2) / (2 * d)
    p = nrm(hint - (hint * x).sum(1)[:, None] * x)
    return a + along[:, None] * x + np.sqrt(np.maximum(0, L1 ** 2 - along ** 2))[:, None] * p


def solve_arm(rig, S, info, s, D, wrist, hint):
    """hang one arm on the turned trunk D: shoulder from the rest girdle, hand carried to `wrist` as it is"""
    sh = np.einsum("fij,j->fi", D[:, :3, :3], rig.P[rig.ni["upperarm_" + s]]) + D[:, :3, 3]
    info[s]["elbow"] = joint(rig, S, "lowerarm_" + s)
    place_arm(rig, S, info, s, shoulder=sh, wrist=wrist)
    now = straight_limb(rig, [n + s for n in ("upperarm_", "lowerarm_", "hand_")], sh, wrist, np.broadcast_to(hint, wrist.shape))
    x = nrm(wrist - sh)
    a, b = (nrm(e - sh - ((e - sh) * x).sum(1)[:, None] * x) for e in (info[s]["elbow"], now))
    place_arm(rig, S, info, s, turn=np.arctan2((x * np.cross(a, b)).sum(1), (a * b).sum(1)))


def dumbbell_deadlift_hinge(rig, c, acts, P, S, info):
    """Hinge at the hips with a straight back from mid-shin to lockout; it used to start as a full squat with the dumbbells on the floor."""
    F = len(S)
    P = np.repeat(P[:1], F, 0)                                             # the grip and the planted feet of frame 0
    S, info = rig.skeleton(P)
    feet = {s: S[:, [rig.ni["foot_" + s], rig.ni["ball_" + s]]].copy() for s in "lr"}
    ankle = {s: joint(rig, S, "foot_" + s) for s in "lr"}
    wrist0 = {s: joint(rig, S, "hand_" + s) for s in "lr"}
    down = 1 - np.asarray(acts, float)
    lean = np.radians(2 + 68 * (1 - (1 - down) ** 1.85))                    # knees open first, the trunk rises last
    R = rodrigues(np.outer(lean, [1., 0, 0]))
    girdle = (rig.P[rig.ni["upperarm_l"]] + rig.P[rig.ni["upperarm_r"]]) / 2 - rig.P[rig.ni["pelvis"]]
    shoulder = np.stack([np.zeros(F), -.050 - .070 * down, 1.392 - .512 * down], 1)
    D = neutral_body(rig, S, R, shoulder - R @ girdle)
    for names, at, share in ((("neck_01", "head"), "neck_01", .20), (("head",), "head", .20)):
        turn = about(rodrigues(np.outer(-share * lean, [1., 0, 0])), joint(rig, S, at))    # the eyes look ahead of the feet
        for n in names:
            S[:, rig.ni[n]] = turn @ S[:, rig.ni[n]]
    step = {}
    for s, m in (("l", 1), ("r", -1)):
        h = joint(rig, S, "thigh_" + s)
        k = straight_limb(rig, [n + s for n in ("thigh_", "calf_", "foot_")], h, ankle[s], np.tile([.20 * m, -1., 0], (F, 1)))
        aim_leg(rig, S, s, k - h, ankle[s] - k)
        S[:, [rig.ni["foot_" + s], rig.ni["ball_" + s]]] = feet[s]
        wrist = np.stack([np.full(F, wrist0[s][0, 0] + .008 * m), shoulder[:, 1] - .010, shoulder[:, 2] - .586], 1)
        solve_arm(rig, S, info, s, D, wrist, np.array([.40 * m, .90, 0]))
        step[s] = wrist - wrist0[s]
    for i in range(len(c.recs)):
        c.hold(i)
    bx = c.boxes()
    at = {s: np.stack([np.interp(c.acts, acts, v[:, k]) for k in range(3)], 1) for s, v in step.items()}
    for s, m in (("l", 1), ("r", -1)):
        recs = [i for i, (lo, hi) in enumerate(bx) if (lo[0] + hi[0]) * m > 0]
        objs = [i for i, (_, v, M) in enumerate(c.objs) if (v @ M[0, :3, :3] + M[0, 3, :3])[:, 0].mean() * m > 0]
        for i in objs:
            c.objs[i] = (*c.objs[i][:2], c.objs[i][2][:1])
        c.rigid(recs, objs, np.eye(3), at[s])
    return P, S, info


def cable_external_rotation(rig, c, acts, P, S, info):
    """Both arms: each fist closes on a D-handle hooked to the opposite tower, elbows at 90 deg beside the ribs, forearms sweeping out together."""
    from app3d_body_v7_contacts import Clip
    from retarget_app3d_cable_hands import span

    F = len(S)
    t = np.asarray(acts, float)
    P = np.repeat(P[:1], F, 0)
    S, info = rig.skeleton(P)
    step = np.array([0, -.10, 0])                                          # nearer the pulleys: the cables pull more across
    S[:, :, :3, 3] += step
    c.hide(c.pick("ER_end_ferrule", "ER_end_ferrule.001"), c.objects("ER_end_ferrule", "ER_end_ferrule.001"))
    donor = Clip(c.jp.parent, "crossover_reverse_fly", c.cat)
    donor.resample(1 - donor.acts)                                         # arms open first: the two handles lie far apart
    near = lambda i, x: min(donor.ends(i), key=lambda p: np.linalg.norm(p - x))
    ang = np.radians(-58.0 * t * t * (3.0 - 2.0 * t))                      # straight ahead -> 58 deg out
    frame = lambda a, d: np.stack([a, d, np.cross(a, d)], -1)
    square = lambda a, d: nrm(d - a * (d * a).sum(-1, keepdims=True))
    for s, m in (("l", 1), ("r", -1)):
        u, l, h = (rig.P[rig.ni[n + s]] for n in ("upperarm_", "lowerarm_", "hand_"))
        elbow = joint(rig, S, "upperarm_" + s) + np.linalg.norm(l - u) * nrm(np.array([.24 * m, -.03, -.97]))
        # the left hand stays a little higher, so the crossing cables pass each other
        fore = nrm(np.stack([-m * np.sin(ang), -np.cos(ang), np.full(F, .06 * m)], 1))
        palm = np.stack([-m * np.cos(ang), np.sin(ang), np.zeros(F)], 1)
        info[s]["elbow"] = elbow
        grip = grasp(rig, P, S, info, s, elbow + fore * np.linalg.norm(h - l), fore, palm, .022, (.070, .035), curl=True)
        axis = np.cross(fore, palm) * -m                                   # thumb side up

        # the kit D-handle of the reverse fly, with the carabiner ring that only its .wgm draws
        first = len(c.recs), len(c.objs)
        c.copy_parts_from(donor, [f"grip_{s}", *(f"handle_{s}_{k}" for k in ("-1a", "-1b", "1a", "1b", "bridge")),
                                  *(f"carabiner_{s}_{k}" for k in range(12))])
        bar = donor.ends(donor.pick(f"grip_{s}")[0])
        centre, along = bar.mean(0), nrm(bar[1] - bar[0])
        along = along * np.sign(along[2])
        tip = near(donor.pick(f"cable_out_{s}")[0], centre)
        named = donor.pick(f"cable_out_{s}", f"handle_{s}_bridge", f"carabiner_{s}_5")
        ring = min((np.linalg.norm((lo + hi) / 2 - tip), i) for i, (lo, hi) in enumerate(donor.boxes()) if i not in named)[1]
        r = donor.recs[ring]
        c.recs.append(dict(r, edited=True, added=True))
        recs, objs = range(first[0], len(c.recs)), range(first[1], len(c.objs))
        for i in recs:
            c.hold(i)
        for i in objs:
            c.objs[i] = (*c.objs[i][:2], c.objs[i][2][:1])

        name = {"l": "cable.005", "r": "cable"}[s]
        rope = c.pick(name)
        pulley = max(c.ends(rope[0]), key=lambda p: abs(p[0]))
        G, up = (play(x[:, None], acts, c.acts)[:, 0] for x in (grip, axis))
        up = nrm(up)
        R = frame(up, square(up, pulley - G)) @ frame(along, square(along, tip - centre)).T
        at = G - np.einsum("fij,j->fi", R, centre)
        c.rigid(recs, objs, R, at)
        end = np.einsum("fij,j->fi", R, tip) + at
        for i in rope:
            c.stand(i, pulley, end)
        for i in c.objects(name):
            obj, verts, M = c.objs[i]
            span(obj, np.broadcast_to(pulley, end.shape), end, axis=1, radial=np.linalg.norm(M[0, 0, :3]))
            c.objs[i] = (obj, verts, np.asarray(obj["m"]).reshape(-1, 4, 4))
        stack_follows(c, np.linalg.norm(end - pulley, axis=1), side=-m)
    return P, S, info


def one_arm_cable_row_grip(rig, c, acts, P, S, info):
    """Close the working right hand tightly around the vertical D-handle in a neutral grip and align handle, cable and stack."""
    F = len(S)
    side = "r"
    g_recs, l1_recs, l2_recs = c.pick("grip.011"), c.pick("handle_link.004"), c.pick("handle_link.005")
    rope_recs = c.pick("cable.025")
    e0 = c.ends(g_recs[0])
    grip0, axis0 = e0.mean(0), nrm(e0[1] - e0[0])
    if axis0[2] < 0:
        axis0 = -axis0
    pulley, ring0 = sorted(c.ends(rope_recs[0]), key=lambda p: -p[1])

    wrist = joint(rig, S, "hand_" + side).copy()
    elbow0 = info[side]["elbow"].copy()
    # Keep the neutral vertical grip aimed smoothly toward the low pulley while preserving the pull path.
    to_pulley = nrm(pulley - wrist)
    up = np.broadcast_to(np.array([0.0, 0.0, 1.0]), (F, 3))
    fingers = nrm(to_pulley)
    palm = nrm(np.cross(up, fingers))  # inward (-X) for right hand facing +Y
    if palm[0, 0] > 0:
        palm = -palm
    grip = grasp(rig, P, S, info, side, wrist, fingers, palm, .022, (.070, .033), curl=True)
    # Keep the elbow slightly outside the right ribcage to eliminate torso overlap while preserving the row pull.
    sh = joint(rig, S, "upperarm_" + side)
    elbow_target = elbow0 + np.array([.075, 0.0, 0.0])
    x = nrm(wrist - sh)
    a = nrm(info[side]["elbow"] - sh - ((info[side]["elbow"] - sh) * x).sum(1)[:, None] * x)
    b = nrm(elbow_target - sh - ((elbow_target - sh) * x).sum(1)[:, None] * x)
    place_arm(rig, S, info, side, turn=np.arctan2((x * np.cross(a, b)).sum(1), (a * b).sum(1)))

    grip_ax = nrm(np.cross(fingers, palm))
    if grip_ax[0, 2] < 0:
        grip_ax = -grip_ax
    G = play(grip[:, None], acts, c.acts)[:, 0]
    ax = nrm(play(grip_ax[:, None], acts, c.acts)[:, 0])

    def frame(a_v, d_v):
        d_v = nrm(d_v - a_v * (d_v * a_v).sum(-1, keepdims=True))
        return np.stack([a_v, d_v, np.cross(a_v, d_v)], -1)

    R = frame(ax, pulley - G) @ frame(axis0, ring0 - grip0).T
    recs = [*g_recs, *l1_recs, *l2_recs]
    names = ("grip.011", "handle_link.004", "handle_link.005")
    for i in recs:
        c.hold(i)
    for i in c.objects(*names, "cable.025"):
        c.objs[i] = (*c.objs[i][:2], c.objs[i][2][:1])
    t_h = G - np.einsum("fij,j->fi", R, grip0)
    c.rigid(recs, c.objects(*names), R, t_h)
    ring = np.einsum("fij,j->fi", R, ring0) + t_h
    for ci in rope_recs:
        c.hold(ci)
        c.aim(ci, ring, near=pulley)
    from retarget_app3d_cable_hands import span
    for i in c.objects("cable.025"):
        obj, verts, matrices = c.objs[i]
        span(obj, np.broadcast_to(pulley, ring.shape), ring, axis=1, radial=np.linalg.norm(matrices[0, 0, :3]))
        c.objs[i] = (obj, verts, np.asarray(obj["m"]).reshape(-1, 4, 4))
    stack_follows(c, np.linalg.norm(ring - pulley, axis=1))
    return P, S, info


def cable_curl_ez_grip(rig, c, acts, P, S, info):
    """Wrap both hands tightly around the EZ-bar's angled grips in a supinated curl grip without altering the bar or cable."""
    F = len(S)
    # Angled grip segments of the EZ-bar: rec 24 (right, +X) and rec 26 (left, -X) in the 65-frame clip.
    named = c.named()
    ez_recs = [i for i, n in named.items() if n == "ez_bar" and len(c.recs[i]["pos"]) > 1]
    seg_r = next(i for i in ez_recs if c.ends(i).mean(0)[0] > 0.10 and c.ends(i).mean(0)[0] < 0.18)
    seg_l = next(i for i in ez_recs if c.ends(i).mean(0)[0] < -0.10 and c.ends(i).mean(0)[0] > -0.18)
    for side, sign, seg in (("l", 1, seg_l), ("r", -1, seg_r)):
        ends = ends_over_time(c, seg)
        # Interpolate bar segment endpoints onto the body's acts timeline (1:1 for 65-frame clips).
        e0 = play(ends[:, 0:1], c.acts, acts)[:, 0]
        e1 = play(ends[:, 1:2], c.acts, acts)[:, 0]
        # Orient bar axis with +X so cross(fingers, palm) = +ax matches thumb (+X) on right and pinky (+X) on left.
        ax = nrm(e1 - e0)
        if ax[0, 0] < 0:
            ax = -ax
            e0, e1 = e1, e0
        # Place each fist cleanly on the outer-middle of the angled grip (x ≈ ±0.165 m, shoulder width).
        target = 0.27 * e0 + 0.73 * e1 if side == "r" else 0.73 * e0 + 0.27 * e1
        elbow = info[side]["elbow"].copy()
        fore = nrm(target - elbow)
        fingers = nrm(fore - (fore * ax).sum(1)[:, None] * ax)
        palm = nrm(np.cross(ax, fingers))
        wrist = target - (0.070 * fingers + 0.031 * palm + 0.010 * sign * np.cross(fingers, palm))
        grasp(rig, P, S, info, side, wrist, fingers, palm, .015, (.070, .031), curl=True)
    return P, S, info


MOTIONS = {
    "assisted_dip": assisted_dip_motion,
    "cable_er_both": cable_external_rotation,
    "dumbbell_deadlift": dumbbell_deadlift_hinge,
    "single_arm_landmine_press": single_arm_landmine_grip,
    "sumo_deadlift": sumo_deadlift_stance,
    "conventional_deadlift": conventional_deadlift_setup,
    "dip_machine": machine_dip_upright,
    "incline_curl": incline_curl,
    "hanging_windshield_wiper": hanging_windshield_wiper,
    "cable_er_single": single_arm_cable_external_rotation,
    "rope_overhead_extension": rope_overhead_extension,
    "cable_tower~h=low~g=d~p=overhead_ext": single_arm_cable_overhead_extension,
    "weighted_dip_tower": dip_motion(weighted=True),
    "pullup_dip_tower": dip_motion(weighted=False),
    "cuban_press": cuban_press,
    "decline_barbell_bench_press": decline_bench_rollers,
    "decline_dumbbell_bench_press": both(decline_dumbbell_pad_level, decline_bench_rollers),
    "cable_overhead_extension": cable_overhead_extension,
    "shrug_machine": shrug_machine,
    "sissy_squat": sissy_squat,
    "concentration_curl": concentration_curl,
    "plate_front_raise": plate_front_raise,
    "ez_lying_extension": ez_lying_extension,
    "cable_tower~h=high~g=rope~p=face_pull": face_pull,
    "cable_tower~h=high~g=rope~p=down": rope_extension,
    "cable_tower~h=high~g=straight~p=down": pushdown,
    "hip_thrust_barbell": hip_thrust_barbell,
    "cable_tower~h=high~g=straight~p=straight_arm": straight_arm_pulldown,
    "cable_tower~h=low~g=straight~p=up": cable_front_raise_away(cy=-.54, widen=.08),
    "cable_tower~h=low~g=d~p=up": cable_front_raise_away(cx=0., cy=-.58, widen=.11, hand_dx=-.11, hand_dy=-.10, hand_dz=.03, elbow_turn=45.),
    "pec_deck~m=reverse_single": hand_on_upright_grip,
    "cable_tower~h=low~g=d~p=bayesian": single_arm_bayesian_curl,
    "preacher_machine": shin_brace_low,
    "high_row_plate": front_cross_past_toes,
    "high_row_plate~m=single": front_cross_past_toes,
    "pulldown_machine~m=pin": both(front_cross_past_toes, end_early(.74)),
    "cable_tower~h=knee~g=d~p=lateral": one_arm_cable_lateral,
    "kickback_dumbbell": dumbbells_clear_of_thighs,
    "pec_deck~m=reverse": start_late(.08),                                 # the arms start just clear of the chest pad
    "snatch": snatch_past_knees,
    "tate_press": tate_press,
    "spider_curl": both(spider_legs, spider_arms),
    "single_arm_dumbbell_kickback": both(kneeling_foot, neutral_grip("r"), arm_clear_of_flank("r", .08),
                                         bench_rear_foot),
    "cable_curl_ez": cable_curl_ez_grip,
    "cable_tower~h=low~g=d~p=row_floor": one_arm_cable_row_grip,
    "cable_tower~h=low~g=d~p=kick": both(kickback_cable, free_hand_on_thigh),
    "inverted_row": inverted_row,
    "cable_standing_crunch": both(end_early(.94), crunch_rope_clear(-.118, .088)),
    "cable_seated_crunch": crunch_rope_clear(-.095, .070),
    "dumbbell_triceps_extension": dumbbell_triceps_extension,
    "good_morning": barbell_clear_back(.032),
    "box_squat": both(end_early(.92), barbell_clear_back(.032)),
    "dumbbell_goblet_squat": goblet_clear_chest,
    "wide_pulldown_machine": feet_on_platform(.090),
    "incline_dumbbell_fly": bench_hinge_clear,
    "step_up": step_up_clear_box,
    "rdf_seated": feet_clear_crossfoot,
    "standing_leg_curl": standing_leg_curl,
    "bicycle_crunch": bicycle,
    "chest_supported_tbar": lying_tbar,
    "seated_calf": seated_calf,
    "side_plank": side_plank,
    "leg_extension": leg_extension,
    "torso_rotation_machine": torso_rotation,
    "pulldown_machine~m=plate": front_pulldown_plate,
    "cable_donkey_kickback": both(ankle_cuff, hands_clear_track),
    "cable_glute_kickback_standing": standing_kickback_cuff,
    "leg_press_45": press_up_plate,
    "single_leg_press": idle_foot_down,
    "plate_row": feet_on_plates,
    "plate_row~m=single": feet_on_plates,
    "push_up": both(hands_back(.12), toes_tucked, level_on_mat),
    "diamond_push_up": both(hands_back(.14), toes_tucked, level_on_mat),
    "decline_push_up": both(hands_back(.12), decline_on_mat),
    "incline_push_up": toes_tucked,
    "plank": both(toes_tucked, level_on_mat),
    "wrist_curl": forearms_stay,
    "reverse_wrist_curl": forearms_stay,
    "preacher_curl_dumbbell": preacher_arms,
    "single_arm_dumbbell_preacher_curl": single_arm_preacher_curl,
    "rolling_triceps_extension": bench_under_hips,
    "hyperextension": arms_crossed,
    "lat_pulldown~g=d": grip_to_shoulder,
    "crunch": hands_on_chest,
    "sit_up": hands_on_chest,
    "decline_sit_up": hands_on_chest,
    "single_arm_dumbbell_curl": relaxed_free_arm,
    "single_arm_hammer_curl": relaxed_free_arm,
    "single_arm_dumbbell_shoulder_press": relaxed_free_arm,
    "single_arm_cable_reverse_fly": pulley_at_shoulder,
    "cable_crunch_kneel": cable_crunch_rope_clear,
    "hip_abductor": hip_foot_bracket_clear,
    "hip_adductor": hip_foot_bracket_clear,
    "one_arm_dumbbell_row": kneeling_foot,
    "pallof_press_std": pallof_align_and_face(-1.15),
    "zercher_squat": zercher_barbell_clear,
    "front_squat": barbell_clear_front(-.068, .000),
    "hang_clean": clean_front_rack((.18, .28), (.83, .92), (0.0, .042, .050), el_dz=-.025, hand_tilt_deg=0.0),
    "power_clean": clean_front_rack((.66, .78), None, (0.0, .055, .028), el_dz=-.025, hand_tilt_deg=48.0),
    "upright_row_dumbbell": upright_row_db_clear,
    "leg_press_calf": leg_press_calf_clear,
    "russian_twist": russian_twist_arms_clear,
}
