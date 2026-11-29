"""Fit the decline bench around the existing floor-planted close-grip pose, before overlays."""
import argparse
import json
from pathlib import Path

import numpy as np
from scipy.spatial.transform import Rotation

from fit_app3d_belt_hip_levers import round_x
from fit_app3d_chest_tbar import beam
from fit_app3d_lower_contacts import mats, move, save_mats
from fit_app3d_lower_mounts import brace
from fit_app3d_pendulum_pec import box

KEY = 'smith_decline_close_grip_bench_press'


def fit(clip):
    parts = clip['objects']
    o = {p['name']: p for p in parts}
    assert 'instep_axle' not in o, 'apply to the converted source, not an already fitted bench'
    pad, rail = o['back_pad'], o['back_pad_rail']
    frame, foam, steel = (o[n]['color'] for n in ('base', 'back_pad', 'loading_sleeve'))
    # The pelvis sank into the cushion by 22 mm. Preserve its mounting face;
    # reduce the foam stack and tip the fixed cradle one degree towards level.
    pivot = mats(pad)[0, 3, :3].copy()
    tilt = Rotation.from_euler('x', 1, degrees=True).as_matrix().T
    for name in ('back_pad', 'back_pad_mount', 'back_pad_mount.001', 'back_pad_rail'):
        m = mats(o[name])[:1].copy()
        m[0, 3, :3] = (m[0, 3, :3] - pivot) @ tilt + pivot
        m[0, :3, :3] = m[0, :3, :3] @ tilt
        save_mats(o[name], m)
    v = np.reshape(pad['verts'], (-1, 3)).copy()
    depth = np.ptp(v[:, 2]); assert np.isclose(depth, .09)
    v[:, 2] *= (depth - .017) / depth
    pad['verts'] = v.ravel().tolist()
    move(pad, -.0085 * mats(pad)[0, 2, :3])
    rm = mats(rail)[0]; rc = rm[3, :3]; axis = rm[0, :3]

    def on_rail(y):
        return rc + axis * ((y - rc[1]) / axis[1])

    for name, y in [('support', -.27), ('support.001', .27)]:
        beam(o[name], [0, y, .105], on_rail(y))

    # Two transverse pairs: distal thigh on the upper roller, shoe under the
    # lower one. Both soles stay on the floor. Nothing on this yoke follows the bar.
    upper = np.array([0., -.490, .379]); lower = np.array([0., -.718, .122])
    parts.extend((brace('thigh_yoke', on_rail(-.35), upper, .045, frame),
                  brace('instep_yoke', upper, lower, .045, frame),
                  brace('thigh_yoke_stay', [0, -.305, .105], upper, .039, frame)))
    for name, at, radius, cx in [('thigh', upper, .060, .210), ('instep', lower, .052, .180)]:
        half = .102
        end = cx + half + .005
        parts.append(round_x(name + '_axle', [(.014, -end), (.014, end)], at, steel))
        profile = [(radius-.008, -half), (radius-.003, -half+.003), (radius, -half+.008),
                   (radius, half-.008), (radius-.003, half-.003), (radius-.008, half)]
        for sign, suffix in [(-1, '_r'), (1, '_l')]:
            parts.append(round_x(name + '_roller' + suffix, profile, at + [sign*cx, 0, 0], foam, sides=32))

    # The stock rack runners ended 21 mm above ground and the loose teeth
    # crossed the moving hooks. Seat the racks on shoes, and weld the tooth backs
    # into the uprights, leaving the hook tips free during the press (unlatched).
    release = Rotation.from_euler('x', 35, degrees=True).as_matrix().T
    bar = mats(o['bar'])[:, 3, :3]
    for name, part in o.items():
        if name.startswith('rack_tooth'):
            move(part, [0, .044, 0])  # 44.5 mm remains exposed in front of the post
        elif name.startswith(('hook_arm', 'hook_tip')):
            # Rotate the hooks about the shaft, not about their own centres:
            # this is the unlatched position, not a wrist movement in the clip.
            m = mats(part)
            m[:, 3, :3] = (m[:, 3, :3] - bar) @ release + bar
            m[:, :3, :3] = m[:, :3, :3] @ release
            save_mats(part, m)
    for suffix, side in [('', 'r'), ('.001', 'l')]:
        c = mats(o['foot'+suffix])[0, 3, :3]
        for off, end in [(-.575, 'front'), (.575, 'rear')]:
            parts.append(box(side+'_'+end+'_rail_shoe', [c[0], c[1]+off, .015],
                             [.100, .15, .030], o['foot_cap']['color']))
    clip['faces'] = sum(len(p['tris']) // 3 for p in parts)


def apply(view):
    path = view / 'data' / (KEY + '.json')
    clip = json.loads(path.read_text())
    fit(clip)
    path.write_text(json.dumps(clip, separators=(',', ':'), allow_nan=False))


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('viewer', type=Path)
    apply(parser.parse_args().viewer)
