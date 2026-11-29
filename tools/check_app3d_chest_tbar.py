"""Verify the assembled phone T-bar, including the overlays actually drawn during a rep."""
import argparse
from pathlib import Path

import numpy as np
from scipy.spatial import ConvexHull
from scipy.spatial.transform import Rotation

from check_app3d_belt_hip_levers import center, norm, playback, read, read_parts, seated
from fit_app3d_lower_contacts import faces_for, profile, section_gap
from bench_fit import swept_clear
from body_fit import SkinSweep


KEY = "chest_supported_tbar"


def gap_bounds(shapes, skin, faces):
    # Full projected skin gives a lower bound. Triangles wholly inside the
    # surface's width provide witnesses for the finite-width contact.
    gaps = []
    for part, body in zip(shapes, skin):
        tris = body[faces]
        core = tris[(tris[:, :, 0].min(1) >= part[:, 0].min() + .008)
                    & (tris[:, :, 0].max(1) <= part[:, 0].max() - .008)]
        section = profile(part)
        gaps.append([section_gap(section, t[:, :, 1:]) for t in (tris, core)])
    return np.array(gaps)


def bumper_gap(stop, moving):
    section = profile(stop[0])
    gaps = []
    for part in moving:
        p = profile(part)
        fan = p[[[0, j, j+1] for j in range(1, len(p)-1)]]
        gaps.append(section_gap(section, fan))
    return np.array(gaps)


def check(view):
    base = read(view / 'human_v5/base.json')
    catalog = read_parts(view / 'data/parts.bin')
    t, w, skin = playback(view, KEY, catalog, [('pull_pad_fit.json', 'records'), ('pull_rest_fit.json', 'count')])
    assert len(t) >= 97
    fixed = ('chest_pad', 'chest_pad_backing', 'pad_mount', 'chest_bracket', 'chest_support.002',
             'chest_support.003', 'foot_deck', 'foot_deck.003', 'rubber_stop.001')
    for moving in ('main_lever.001', 'load_sleeve.003', 'handle_riser.001', 'neutral_grip.008',
                   'neutral_grip.009', 'wide_grip.002', 'wide_grip.003', 'wide_handle.001',
                   'plate.020', 'plate.021', 'sleeve_collar.002'):
        verts = w[moving]
        hull_sweep = SkinSweep(verts, ConvexHull(verts[0]).simplices)
        for n in fixed:
            assert swept_clear(hull_sweep, w[n][0]), (moving, n)
    sweep = SkinSweep(skin, np.reshape(base['triangles'], (-1, 3)))
    for n in ('chest_support.002', 'chest_support.003', 'pad_mount', 'chest_bracket', 'chest_pad_backing',
              'deck_bracket', 'deck_bracket.001', 'deck_crossmember', 'deck_crossmember.001'):
        assert swept_clear(sweep, w[n][0]), n
    for sign, ext, side, i in [(-1, '', 'r', 0), (1, '.001', 'l', 1)]:
        rail = 'base_branch'+ext
        for front, x, y, z in [(True, .55, -.95, .035), (False, .50, 1.12, .035)]:
            shoe = 'rubber_foot.%03d' % (28+2*i+int(not front))
            assert abs(w[shoe][0, :, 2].min()) < .001
            y_in = y + (.018 if front else -.018)
            seated(w, [sign*x, y_in, z], rail, shoe)
            seated(w, [sign*(x-.009), y_in, .078], rail, 'front_runner_tie' if front else 'rear_crossmember')
        post = 'chest_support.%03d' % (2+i)
        seated(w, [sign*.515, .40, .080], rail, 'support_base_crossmember')
        seated(w, [sign*.32, .40, .083], post, 'support_base_crossmember')
        seated(w, [sign*.122, -.018, 1.105], post, 'chest_bracket')
        seated(w, [sign*.43, 1.10, .102], 'deck_post'+ext, 'rear_crossmember')
        seated(w, [sign*.428, .804, .429], 'deck_post'+ext, 'deck_crossmember'+ext)
        seated(w, [sign*.263, .8, .43], 'deck_crossmember'+ext, 'deck_bracket'+ext)
        deck = 'foot_deck' if i == 0 else 'foot_deck.003'
        seated(w, [sign*.263, .690, .514], deck, 'deck_bracket'+ext)
        seated(w, [sign*.26, 1.10, .11], 'hinge_post.%03d' % (2+i), 'rear_crossmember')
        seated(w, [sign*.26, 1.10, .419], 'hinge_post.%03d' % (2+i), 'pivot_axle.001')
        g = gap_bounds(w[deck], skin, faces_for(base, ['foot_'+side, 'ball_'+side]))
        print(side, 'shoe/deck profile gap (mm)', (1000*np.array([g.min(), g.max()])).round(2))
        assert g.min() >= -.002 and g.max() < .005
    seated(w, [0, -.018, 1.105], 'chest_bracket', 'pad_mount')
    back = center(w['chest_pad_backing'])[0]
    seated(w, back, 'pad_mount', 'chest_pad_backing')
    normal = center(w['chest_pad'])[0] - back
    seated(w, back + .005*normal/norm(normal), 'chest_pad_backing', 'chest_pad')
    g = gap_bounds(w['chest_pad'], skin, faces_for(base, ['pelvis','spine_01','spine_02','spine_03']))
    print('chest/pad profile gap (mm)', (1000*np.array([g.min(), g.max()])).round(2))
    assert g.min() >= -.002 and g.max() < .009
    stop = w['rubber_stop.001']
    seated(w, [0, -.51, .108], 'rest_cradle.001', 'base_spine')
    seated(w, [0, -.51, stop[0, :, 2].min()+.002], 'rubber_stop.001', 'rest_cradle.001')
    gap = bumper_gap(stop, w['main_lever.001'])
    assert 0 <= gap.min() < .003 and gap[-1] > .30
    pivot = center(w['pivot_axle.001'])[0]
    seated(w, pivot, 'pivot_axle.001', 'main_lever.001')
    plate = center(w['plate.020']) - pivot
    ang = np.unwrap(np.arctan2(plate[:, 2], plate[:, 1]))
    swing = Rotation.from_euler('x', ang-ang[0])
    for name in ('plate.020', 'plate.021', 'neutral_grip.008', 'neutral_grip.009', 'load_sleeve.003'):
        c = center(w[name]); error = norm(c - pivot - swing.apply(c[0]-pivot)).max()
        assert error < .001, (name, error)
        assert np.min(np.diff(c[:, 2])) >= -.0001
        if name.startswith('plate'):
            seated(w, c, 'load_sleeve.003')
            assert bumper_gap(stop, w[name]).min() > .10
        print(name, 'rise (mm)', round((c[-1, 2]-c[0, 2])*1000, 1))
    hands = read(view / 'hand_fit_report.json')[KEY]['grips']
    for side, name in [('l', 'neutral_grip.009'), ('r', 'neutral_grip.008')]:
        assert hands[side]['part'] == name
        palm = skin[:, faces_for(base, ['hand_'+side]).ravel()].mean(1)
        rel = swing.inv().apply(palm - center(w[name]))
        assert norm(rel-rel[0]).max() < .045
        pads = np.array(list(hands[side]['pad_mm'].values()))
        assert pads.min() > -1 and pads.max() < 5
    print(len(t), 'phases; both grips seated; bumper gap at rest (mm)', round(1000*gap[0], 2))


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('view', type=Path, nargs='?', default=Path('phone/src/main/assets/viewer3d'))
    check(parser.parse_args().view)
