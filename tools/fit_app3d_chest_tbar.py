"""Seat the chest-supported T-bar's fixed frame around its existing single rear hinge.

Run before the plate, pad and exterior builders: their slot names and local
centres stay intact, so visible overlays and selectable plates share the fit.
"""
import argparse
import json
from pathlib import Path

import numpy as np
from scipy.optimize import brentq

from fit_app3d_lower_contacts import mats, move, profile, save_mats, section_gap, world
from fit_app3d_lower_mounts import brace


def beam(obj, start, end):
    """Aim a centred stock box's long X axis, keeping its face upright."""
    start, end = np.asarray(start), np.asarray(end)
    axis = end - start
    length = np.linalg.norm(axis)
    x = axis / length
    across = np.cross([0, 0, 1], x)
    if np.linalg.norm(across) < 1e-6:
        across = np.array([0., 1., 0.])
    y = across / np.linalg.norm(across)
    m = np.eye(4)
    m[:3, :3] = [x, y, np.cross(x, y)]
    m[3, :3] = (start + end) * .5
    v = np.reshape(obj['verts'], (-1, 3)).copy()
    assert np.max(abs(v.min(0) + v.max(0))) < 1e-6
    v[:, 0] *= length / np.ptp(v[:, 0])
    obj['verts'] = v.ravel().tolist()
    save_mats(obj, m[None])


def fit(clip):
    parts = clip['objects']
    o = {p['name']: p for p in parts}
    color = o['base_spine']['color']
    # Two runners carry the pad yoke, foot decks and hinge on the same rails.
    for side, ext, foot, post in ((-1, '', 'foot_deck', 'chest_support.002'),
                                  (1, '.001', 'foot_deck.003', 'chest_support.003')):
        beam(o['base_branch' + ext], (side*.55, -.95, .075), (side*.50, 1.12, .075))
        beam(o[post], (side*.32, .40, .080), (side*.122, -.018, 1.105))
        # Centre each platform on its shoe, leaving the single lever a clear lane.
        deck = o[foot]
        v = np.reshape(deck['verts'], (-1, 3)).copy()
        v[:, 0] *= .245 / np.ptp(v[:, 0])
        deck['verts'] = v.ravel().tolist()
        move(deck, [side*(-.007), 0, 0])
        beam(o['deck_crossmember'+ext], (side*.43, .80, .43), (side*.228, .80, .43))
        beam(o['deck_bracket'+ext], (side*.263, .80, .43), (side*.263, .690, .514))
    beam(o['support_base_crossmember'], (-.522, .40, .08), (.522, .40, .08))
    parts.append(brace('front_runner_tie', (-.55, -.95, .077), (.55, -.95, .077), .068, color))
    beam(o['chest_bracket'], (-.13, -.018, 1.105), (.13, -.018, 1.105))
    # Pad foam met the chest 6-7 mm inside its face. The backing spreads
    # load under the cushion; the crossbar stays behind the bar's pull path.
    pad = o['chest_pad']
    m = mats(pad)[0]
    normal = m[1, :3] / np.linalg.norm(m[1, :3])
    move(pad, -.0078 * normal)
    pad_center = mats(pad)[0, 3, :3]
    back = pad_center - normal*.044
    backing = dict(name='chest_pad_backing', color=color, tris=pad['tris'], m=mats(pad).reshape(-1, 16).tolist())
    v = np.reshape(pad['verts'], (-1, 3)).copy()
    v *= np.array([.207, .012, .408]) / np.ptp(v, axis=0)
    backing['verts'] = v.ravel().tolist()
    move(backing, back - pad_center)
    parts.append(backing)
    beam(o['pad_mount'], (0., -.018, 1.105), back)
    # Move the rubber catch inboard of the load plates. At the bottom of the
    # rep the lever sits just off the bumper; its steel post ends inside it.
    stop = o['rubber_stop.001']
    move(stop, [0., .12, 0.])
    top = profile(world(stop)[0])
    lever = profile(world(o['main_lever.001'])[0])
    tri = lever[[[0, i, i+1] for i in range(1, len(lever)-1)]]
    dz = brentq(lambda z: section_gap(top + [0, z], tri) - .001, -.10, .02)
    move(stop, [0, 0, dz])
    z = world(stop)[0, :, 2].min()
    beam(o['rest_cradle.001'], (0, -.51, .10), (0, -.51, z+.004))
    clip['faces'] = sum(len(p['tris']) // 3 for p in parts)


def apply(view):
    p = view/'data/chest_supported_tbar.json'
    clip = json.loads(p.read_text())
    fit(clip)
    p.write_text(json.dumps(clip, separators=(',', ':'), allow_nan=False))


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('viewer', type=Path)
    apply(parser.parse_args().viewer)
