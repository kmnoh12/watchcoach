"""Frame and mechanism replacements for five late-stage equipment clashes."""
import struct

import numpy as np
from scipy.spatial.transform import Rotation

from fit_app3d_gc import make_box_obj, make_dynamic_rod_obj, make_rod_obj, make_tube_obj
from part_catalog import _ensure_outward, make_revolved_profile
from upgrade_app3d_machines import PartCatalogPacker, decompose_frames, pack_clip


def _object(clip, name):
    return next(obj for obj in clip.raw["objects"] if obj["name"] == name)


def _record(clip, obj):
    # The kit shortens and narrows the two adductor rails compared with their
    # JSON twins. Their centre, long axis and height still identify them.
    if clip.key == "hip_adductor":
        lo, hi = clip.obj_box(obj)
        centre = (lo + hi) / 2
        found = []
        for i in range(len(clip.spans)):
            low, high = clip.rec_box0(i)
            if np.max(np.abs((low + high) / 2 - centre)) < .008 and high[1] - low[1] > .8:
                found.append(i)
    else:
        found = clip.records_like(*clip.obj_box(obj))
    if len(found) != 1:
        raise ValueError(f"{clip.key}: expected one record for {obj['name']}, found {found}")
    return found[0]


def _part(clip, verts, tris, smooth=False):
    packer = PartCatalogPacker()
    packer.add(verts, tris, smooth)
    clip.cat.extra.append(packer.build_bytes()[8:])
    return clip.cat.count + len(clip.cat.extra) - 1


def _world_mesh(obj):
    m = np.asarray(obj["m"][0]).reshape(4, 4)
    return np.asarray(obj["verts"]).reshape(-1, 3) @ m[:3, :3] + m[3, :3], obj["tris"]


def _local_mesh(obj, verts):
    m = np.asarray(obj["m"][0]).reshape(4, 4)
    return (verts - m[3, :3]) @ np.linalg.inv(m[:3, :3])


def _replace_mesh(clip, name, shape, smooth=False):
    """Replace the mesh in both formats, keeping the original equipment track."""
    obj = _object(clip, name)
    record = _record(clip, obj)
    off, _, _, _, pose = clip.rec(record)
    verts, tris = _world_mesh(shape)
    rec_verts = Rotation.from_quat(pose[3:7]).inv().apply(verts - pose[:3]) / pose[7:]
    struct.pack_into("<H", clip.blob, off, _part(clip, rec_verts, tris, smooth))
    obj["verts"] = _local_mesh(obj, verts).ravel().tolist()
    obj["tris"] = tris


def _move(clip, name, delta):
    obj = _object(clip, name)
    record = _record(clip, obj)
    clip.rec_shift(record, np.asarray(delta))
    clip.obj_shift(obj, delta)


def _with_track(clip, obj, shape):
    verts, tris = _world_mesh(shape)
    return dict(shape, verts=_local_mesh(obj, verts).ravel().tolist(), tris=tris, m=obj["m"])


def _pack(clip, obj, mat, rgb, smooth=False):
    pos, quats, sc = decompose_frames(obj["m"])
    item = dict(obj, pos=pos, quats=quats, sc=sc, mat=mat, color=np.asarray(rgb)/255,
                smooth=smooth, part_id=_part(clip, obj["verts"], obj["tris"], smooth))
    blob, _, _ = pack_clip(clip.key, clip.raw["acts"], [item])
    return blob[8 + 4 * len(clip.raw["acts"]):]


def _replace_track(clip, name, shape, smooth=False):
    obj = _object(clip, name)
    i = _record(clip, obj)
    first, last = clip.spans[i]
    r, g, b, mat = struct.unpack_from("<4B", clip.blob, first + 2)
    clip.blob[first:last] = _pack(clip, shape, mat, (r, g, b), smooth)
    clip.spans = clip.record_spans(bytes(clip.blob))
    obj.update(shape)


def _append(clip, overlay, template, shape):
    obj = _object(clip, template)
    rec = _record(clip, obj)
    off = clip.spans[rec][0]
    r, g, b, mat = struct.unpack_from("<4B", clip.blob, off + 2)
    first = len(clip.blob)
    clip.blob.extend(_pack(clip, _with_track(clip, obj, shape), mat, (r, g, b)))
    clip.spans.append((first, len(clip.blob)))
    struct.pack_into("<H", clip.blob, 6, len(clip.spans))
    overlay["count"] += 1
    idx = len(clip.raw["objects"])
    overlay.setdefault("covered", {})[str(idx)] = shape["name"]
    clip.raw["objects"].append(_with_track(clip, obj, shape))


def _stepped_tube(name, x, width, sections, color):
    """Single chamfered rectangular member through (Y, bottom, top) stations."""
    ring = np.array([[-1, -1], [1, -1], [1, 1], [-1, 1]])
    bevel = .003
    verts = []
    for y, bottom, top in sections:
        for sx, sz in ring:
            sx, sz = int(sx), int(sz)
            px = sx * width / 2 + x
            pz = bottom if sz < 0 else top
            corner = [(px - sx * bevel, y, pz), (px, y, pz - sz * bevel)]
            verts.extend(reversed(corner) if sx == sz else corner)
    tris = []
    last = 8 * (len(sections) - 1)
    for i in range(1, 7):
        tris.extend((0, i, i + 1, last, last + i + 1, last + i))
    for j in range(0, last, 8):
        for i in range(8):
            a, b = j + i, j + (i + 1) % 8
            tris.extend((a, a + 8, b + 8, a, b + 8, b))
    verts = np.array(verts)
    return dict(name=name, verts=verts.ravel().tolist(), tris=_ensure_outward(verts, np.array(tris)).tolist(),
                m=[np.eye(4).ravel().tolist()], color=color)


def incline_pin(clip, overlay):
    # Tie the tower tops together just above and in front of the arm pivots: the counterweight levers swing
    # back-and-down behind the pivots and the cable arms below them, so this is the one corridor neither
    # reaches in any frame (searched over the whole clip, 6 mm clearance). The beam's top sits at the tower top.
    beam = _object(clip, "top_cross_beam")
    lo, hi = clip.obj_box(beam)
    caps = [k for k in range(len(clip.spans)) if clip.rec(k)[3] == 1
            and np.all(np.abs(np.array(clip.rec_box0(k))[:, 1:] - np.array([lo, hi])[:, 1:]) < .004)
            and abs(abs(np.mean(clip.rec_box0(k), axis=0)[0]) - hi[0]) < .004]
    if len(caps) != 2:
        raise ValueError(f"{clip.key}: expected both top tie end caps, found {caps}")
    shift = np.array([0, -.090, .155])
    for k in caps:
        clip.rec_shift(k, shift)
    _move(clip, "top_cross_beam", shift)


def seated_calf(clip, overlay):
    name = "lever_main_beam"
    color = _object(clip, name)["color"]
    # Lower the middle span under the stationary saddle. Preserve the two ends
    # that weld into the loaded front column and the rear pivot hub.
    stations = [(-.620, .352, .428), (-.190, .352, .428), (.085, .250, .326),
                (.475, .250, .326), (.655, .352, .428), (.680, .352, .428)]
    _replace_mesh(clip, name, _stepped_tube(name, 0, .072, stations, color))


def hip_adductor(clip, overlay):
    for x, name in ((-.420, "crossfoot"), (.420, "crossfoot.001")):
        color = _object(clip, name)["color"]
        # Route both runners under the pedal sweep, and return to the original
        # floor-frame level behind the pedals for the seat columns and gussets.
        stations = [(-.600, .019, .052), (-.060, .019, .052),
                    (.025, .041, .099), (.550, .041, .099)]
        _replace_mesh(clip, name, _stepped_tube(name, x, .058, stations, color))


def viking_press(clip, overlay):
    # A low stop under the load cross at the bottom of its stroke. The
    # telescoping post leans back from the existing front floor crossmember.
    outer = "rest_post_outer"
    inner = "rest_post_inner"
    bumper = "rest_bumper"
    colour = lambda name: _object(clip, name)["color"]
    foot = np.array([0, -.460, .040])
    top = np.array([0, -.580, 1.022])
    axis = (top - foot) / np.linalg.norm(top - foot)
    _replace_mesh(clip, outer, make_tube_obj(outer, foot, top - .070 * axis, .056, colour(outer)))
    _replace_mesh(clip, inner, make_tube_obj(inner, top - .125 * axis, top + .005 * axis, .040, colour(inner)))
    _move(clip, "rest_adjust_pin", (0, -.110, -.145))
    _replace_mesh(clip, bumper, make_box_obj(bumper, [-.045, -.616, 1.020], [.045, -.544, 1.055],
                                            colour(bumper), bevel=.004))


def standing_calf(clip, overlay):
    colour = lambda name: _object(clip, name)["color"]
    for side, sign in (("l", -1), ("r", 1)):
        cap = f"guide_top_cap_{side}"
        guide = f"carriage_guide_{side}"
        upright = f"main_upright_{side}"
        for name, end, dz in ((guide, 2, .050), (upright, 2, .050)):
            obj = _object(clip, name)
            clip.rec_trim(_record(clip, obj), end, 1, -dz)
            clip.obj_trim(obj, end, 1, -dz)
        _move(clip, cap, (0, 0, .050))
        obj = _object(clip, cap)
        clip.rec_trim(_record(clip, obj), 1, 1, -.024)
        clip.obj_trim(obj, 1, 1, -.024)

        # Round cantilever rail fixed to the linear carriage, with a bored
        # yoke collar gliding along it. The rail is inboard of the guide rod.
        x = sign * .220
        track = f"foreaft_track_{side}"
        _replace_mesh(clip, track, make_rod_obj(track, [x, .075, 1.860], [x, .218, 1.860],
                                               .012, colour(track)), smooth=True)
        mount = f"foreaft_mount_{side}"
        edges = sorted((x - sign * .014, sign * .285))
        block = make_box_obj(mount, [edges[0], .198, 1.840], [edges[1], .224, 1.880], colour(track))
        _append(clip, overlay, track, block)
        slide = f"yoke_slider_{side}"
        profile = [(.0145, -.023), (.023, -.023), (.023, .023), (.0145, .023), (.0145, -.023)]
        verts, tris = make_revolved_profile(profile, n_seg=16, axis=1, center=np.array([x, .105, 1.860]),
                                          cap_bottom=False, cap_top=False)
        # Weld the seam in the closed annular profile.
        tris = np.where(tris >= 64, tris - 64, tris)
        collar = dict(name=slide, verts=verts[:64].ravel().tolist(), tris=tris.tolist(),
                      m=[np.eye(4).ravel().tolist()], color=colour("yoke_cross"))
        _append(clip, overlay, "yoke_cross", collar)
        drop = f"grip_drop_{side}"
        _replace_mesh(clip, drop, make_tube_obj(drop, [sign * .180, .105, 1.860],
                                               [sign * .285, -.030, 1.596], .034, colour(drop)))

    name = "yoke_cross"
    _replace_mesh(clip, name, make_tube_obj(name, [-.203, .105, 1.860], [.203, .105, 1.860],
                                           .056, colour(name)))
    _move(clip, "carriage_bridge", (0, 0, -.055))
    # The bridge ends stay inside the carriage sleeves but clear the main uprights' inner faces.
    obj = _object(clip, "carriage_bridge")
    rec = _record(clip, obj)
    for end in (1, -1):
        clip.rec_trim(rec, 0, end, .010)
        clip.obj_trim(obj, 0, end, .010)
    _move(clip, "top_header", (0, .035, .050))
    _move(clip, "pulley_carr_top", (0, 0, .087))

    # Lift the carriage pulley above full travel, and lengthen its drop to
    # the lowered bridge at the same cable purchase. The stack end stays fixed.
    name = "cable_carr_drop"
    lower = np.asarray(_object(clip, name)["m"])[:, 12:15] + [0, 0, -.029]
    pulley = np.array([0., .220, 2.037])
    # The drop meets the sheave at the bottom of its groove (the wrap itself is hidden by the sheave).
    upper = np.tile(pulley - [0, 0, .044], (len(lower), 1))
    _replace_track(clip, name, make_dynamic_rod_obj(name, lower, upper, .0055, colour(name)), smooth=True)
    name = "cable_top_run"
    _replace_mesh(clip, name, make_rod_obj(name, pulley, [.780, .280, 1.920], .0055, colour(name)), smooth=True)


STRUCTURAL_FIXES = {
    "chest_press_variants~m=incline_pin": incline_pin,
    "standing_calf": standing_calf,
    "viking_press": viking_press,
    "seated_calf": seated_calf,
    "hip_adductor": hip_adductor,
}
