"""Verify the decline bench contacts and the original JM motion in the decoded phone meshes."""
import argparse
from pathlib import Path

import numpy as np
from scipy.spatial.transform import Rotation

from build_v5_hand_viewer_copy import decode
from check_app3d_belt_hip_levers import center, norm, playback, read, read_parts, seated
from check_app3d_rotary_torso import pad_gap, span
from bench_fit import swept_clear
from body_fit import SkinSweep
from fit_app3d_lower_contacts import faces_for, mats, weights
from fit_app3d_smith_decline import KEY
from fit_app3d_upper_contacts import joint

JM = 'smith_jm_press'
STAGES = [('smith_fixed_pad_fit.json', 'records'), ('rest_smith_fit.json', 'records')]


def rack_and_grip(w, skin, base, stroke):
    c = center(w['bar'])
    delta = c - c[0]
    assert abs(delta[:, :2]).max() < .0001 and np.diff(delta[:, 2]).min() >= -.0001
    assert abs(delta[-1, 2] - stroke) < .0002
    moving = {'bar', 'bearing_sleeve', 'hook_arm', 'hook_tip', 'loading_sleeve', 'plate', 'plate_collar'}
    error = max(abs(p - p[0] - (delta[:, None] if n.split('.')[0] in moving else 0)).max()
                for n, p in w.items())
    assert error < .0002, error
    radius = norm(w['bar'][:, :, 1:] - c[:, None, 1:]).max(1)
    assert abs(radius - .0145).max() < .0001
    gaps, soles = [], []
    for side, ext in [('r', ''), ('l', '.001')]:
        sleeve = w['bearing_sleeve' + ext]
        guide = w['guide_rail' + ext]
        assert abs(center(sleeve)[:, :2] - center(guide)[:, :2]).max() < .00015
        assert sleeve[:, :, 2].min() > guide[:, :, 2].min() and sleeve[:, :, 2].max() < guide[:, :, 2].max()
        for digit in ('thumb', 'index', 'middle', 'ring', 'pinky'):
            tips = skin[:, weights(base, [digit + '_03_' + side]) > .88]
            # All tips lie on the finite shaft, between the inner sleeve ends.
            assert abs(tips[:, :, 0]).max() < .50
            gaps.extend((norm(tips[:, :, 1:] - c[:, None, 1:]) - radius[:, None]).min(1))
        soles.extend(skin[:, weights(base, ['foot_' + side, 'ball_' + side]) > .6, 2].min(1))
    assert 0 < min(gaps) <= max(gaps) < .004 and max(abs(np.array(soles))) < .002
    # The finite bar translates without rotating; test all head triangles in
    # its moving reference frame, including the time between decoded samples.
    head = SkinSweep(skin - delta[:, None], faces_for(base, ['head']))
    assert swept_clear(head, w['bar'][0])
    print('  travel / max tracking error mm:', np.round(1000 * np.array([delta[-1, 2], error]), 2),
          'ten fingertip gaps mm:', (1000 * span(np.array(gaps))).round(2))


def closed_mesh(obj):
    v, f = np.reshape(obj['verts'], (-1, 3)), np.reshape(obj['tris'], (-1, 3))
    e = v[f] - v[np.roll(f, 1, axis=1)]
    assert norm(np.cross(e[:, 0], e[:, 1])).min() > 1e-10, obj['name']
    edges = np.sort(np.stack([f, np.roll(f, 1, axis=1)], axis=-1).reshape(-1, 2), axis=1)
    assert np.all(np.unique(edges, axis=0, return_counts=True)[1] == 2), obj['name']


def decline(w, s, base, objects):
    # All mounting witnesses use actual decoded convex exteriors, including
    # the slim overlay rail/mount shells, not the larger raw proxy boxes.
    fixed = {n: p[:1] for n, p in w.items()}
    rail = mats(objects['back_pad_rail'])[0]
    axis, origin = rail[0, :3], rail[3, :3]
    assert abs(np.degrees(np.arctan2(axis[2], axis[1])) + 16.5) < .02

    def on_rail(y):
        return origin + axis * ((y - origin[1]) / axis[1])

    for n, y in [('support', -.27), ('support.001', .27)]:
        seated(fixed, [0, y, .105], 'base', n)
        seated(fixed, on_rail(y), n, 'back_pad_rail')
    for n in ['back_pad_mount', 'back_pad_mount.001']:
        m = mats(objects[n])[0]
        seated(fixed, m[3, :3] + .015 * m[0, :3], n, 'back_pad')
        seated(fixed, m[3, :3] - .010 * m[0, :3], n, 'back_pad_rail')
    seated(fixed, on_rail(-.35), 'thigh_yoke', 'back_pad_rail')
    seated(fixed, [0, -.305, .105], 'thigh_yoke_stay', 'base')
    for group, mounts in [('thigh', ['thigh_yoke', 'instep_yoke', 'thigh_yoke_stay']), ('instep', ['instep_yoke'])]:
        axle = group + '_axle'
        seated(fixed, center(fixed[axle])[0], axle, *mounts)
        for side in 'lr':
            roller = group + '_roller_' + side
            seated(fixed, center(fixed[roller])[0], roller, axle)
    sweep = SkinSweep(s, np.reshape(base['triangles'], (-1, 3)))
    for n in w:
        if n.startswith(('thigh_', 'instep_')) or n.endswith('_rail_shoe'):
            closed_mesh(objects[n])
            assert swept_clear(sweep, w[n][0]), n
    for side, ext in [('r', ''), ('l', '.001')]:
        pivot = center(w['bar']); pivot[:, 0] = center(w['bearing_sleeve' + ext])[:, 0]
        release = Rotation.from_euler('x', 35, degrees=True)
        seated(w, pivot + release.apply([0, .015, .040]), 'bearing_sleeve' + ext, 'hook_arm' + ext)
        seated(w, pivot + release.apply([0, .100, .042]), 'hook_arm' + ext, 'hook_tip' + ext)
        for end in ['front', 'rear']:
            shoe = side + '_' + end + '_rail_shoe'
            assert abs(fixed[shoe][:, :, 2].min()) < 1e-6
            p = center(fixed[shoe])[0]; p[2] = .026
            seated(fixed, p, shoe, 'foot' + ext)
    teeth = [n for n in w if n.startswith('rack_tooth')]
    assert len(teeth) == 20
    clearances = []
    for n in teeth:
        p = center(fixed[n])[0]; ext = '' if p[0] < 0 else '.001'
        post = 'front_post' + ext
        leading = fixed[n][0, :, 1].min()
        ledge = fixed[post][0, :, 1].min() - leading
        assert .040 < ledge < .050
        p[1] = leading + ledge + .008
        seated(fixed, p, n, post)
        clearances.append(leading - max(w[h + ext][:, :, 1].max() for h in ['hook_arm', 'hook_tip']))
    assert min(clearances) > .003
    print('  exposed rack ledge / released hook clearance mm:', np.round(1000 * np.array([ledge, min(clearances)]), 2))
    for label, names, pad, lo, hi in [
            ('pelvis', ['pelvis'], 'back_pad', -.002, .003),
            ('back', ['spine_01', 'spine_02', 'spine_03'], 'back_pad', -.004, .005),
    ] + [(part + '_' + side, [n + '_' + side for n in bones], part + '_roller_' + side, 0, .005)
         for side in 'lr' for part, bones in [('thigh', ['thigh', 'calf']), ('instep', ['foot', 'ball', 'calf'])]]:
        a, b = span(pad_gap(w[pad], s, faces_for(base, names)))
        print(' ', label, 'signed contact range mm:', np.round(1000 * np.array([a, b]), 2))
        assert lo <= a <= b <= hi, (label, a, b)


def check(view):
    base = read(view / 'human_v5/base.json'); catalog = read_parts(view / 'data/parts.bin')
    for key, stroke in [(KEY, .437), (JM, .500)]:
        print(key)
        times, w, s = playback(view, key, catalog, STAGES)
        assert len(times) == 129 and np.isfinite(s).all() and all(np.isfinite(p).all() for p in w.values())
        rack_and_grip(w, s, base, stroke)
        if key == KEY:
            clip = read(view / 'data' / (key + '.json'))
            decline(w, s, base, {o['name']: o for o in clip['objects']})
        else:
            # The supplied exercise preview is a regular close-grip bench press.
            # Preserve the JM-specific headward bar placement and higher bottom elbows.
            regular = 'smith_close_grip_bench_press'
            _, other = decode((view / 'human_v5' / (regular + '.bin')).read_bytes())
            bar = next(o for o in read(view / 'data' / (regular + '.json'))['objects'] if o['name'] == 'bar')
            dy = center(w['bar'])[0, 1] - mats(bar)[0, 3, 1]
            dz = [joint(base, s[:1], 'lowerarm', side)[0, 2] - joint(base, other[:1], 'lowerarm', side)[0, 2]
                  for side in 'lr']
            print('  vs close-grip, bar toward head / bottom elbows higher mm:', np.round(1000 * np.array([dy, *dz]), 1))
            assert .125 < dy < .135 and .18 < min(dz) <= max(dz) < .20


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('viewer', type=Path)
    check(parser.parse_args().viewer)
