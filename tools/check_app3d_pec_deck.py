"""Check both modes against the serialized meshes and the untouched human caches.

Checks every human/equipment key and the viewer's interpolated poses between
keys. Only the fitted hand may touch its own grip (1 mm soft-contact budget).
"""
from __future__ import annotations

import argparse
from collections import Counter
import json
from pathlib import Path
import struct

import numpy as np
from scipy.spatial.transform import Rotation, Slerp

from fit_app3d_pec_deck import CAM_RADIUS, PEC_KEYS, decode, grip_samples, linear, read, shoulder_track
from sweep_app3d_clashes import catalog, records, winding


def read_machine(view, key, parts, overlay):
    data = view / 'data'
    raw = read(data / f'{key}.json')
    assert not overlay['targets'] and len(overlay['covered']) == len(raw['objects']) == 21
    assert all(overlay['covered'][str(i)] == o['name'] for i, o in enumerate(raw['objects']))
    blob = (data / f'{key}.wgm').read_bytes()
    n = struct.unpack_from('<H', blob, 4)[0]
    phases = np.frombuffer(blob, '<f4', n, 8).astype(float)
    recs = records(blob)
    assert np.array_equal(phases, np.float32(raw['acts'])) and n > 1
    assert len(recs) == overlay['count'] == len(overlay['pecDeckParts'])
    return phases, list(zip(overlay['pecDeckParts'], recs)), raw


def sample_record(record, phases, times):
    n = len(record['pos'])
    ts = phases if n == len(phases) else np.linspace(0, 1, n)
    q = record['q']
    rot = Rotation.from_quat(np.repeat(q, len(times), axis=0)) if n == 1 else         Slerp(ts, Rotation.from_quat(q))(np.clip(times, ts[0], ts[-1]))
    return linear(times, ts, record['pos']), linear(times, ts, record['s']), rot


def world(v, pose, f):
    p, s, rot = pose
    return rot[f].apply(v * s[f]) + p[f]


def shared_machine(a, b, xa, xb, oa, ob):
    assert oa['kitTowers'] == ob['kitTowers'], 'tower position/facing differ'
    assert len(a) == len(b)
    for x, y in zip(xa['objects'], xb['objects']):
        assert {**x, 'm': x['m'][:1]} == {**y, 'm': y['m'][:1]}, f"rest stack: {x['name']} differs"
    for (name, x), (other, y) in zip(a, b):
        assert name == other and all(x[k] == y[k] for k in ('pid', 'rgb', 'mat')), f'{name}: different hardware'
        if len(x['pos']) == len(y['pos']) == 1:
            assert all(np.array_equal(x[k], y[k]) for k in ('pos', 'q', 's')), f'{name}: different fixed assembly'
        elif name.startswith(('selected_plate_', 'selector_', 'load_socket')):
            for r in (x, y):
                assert np.ptp(r['pos'][:, :2], axis=0).max() < 1e-6, f'{name}: laterally moving stack'
            assert all(np.array_equal(x[k][0], y[k][0]) for k in ('pos', 'q', 's')), f'{name}: different stack rest pose'


def grip_distance(v, local):
    """Exact SDF of the serialized 32-sided grip prism, in its rigid local frame."""
    zlo, zhi = v[:, 2].min(), v[:, 2].max()
    ring = v[np.isclose(v[:, 2], zlo)][:, :2]
    ring = ring[np.linalg.norm(ring, axis=1) > .010]
    assert len(ring) == 32
    ring = ring[np.argsort(np.arctan2(ring[:, 1], ring[:, 0]))]
    edge = np.roll(ring, -1, axis=0) - ring
    d = local[..., None, :2] - ring
    s = np.sum(d * edge, axis=-1) / np.sum(edge * edge, axis=-1)
    outward = np.c_[edge[:, 1], -edge[:, 0]] / np.linalg.norm(edge, axis=1)[:, None]
    plane = np.sum(d * outward, axis=-1).max(axis=-1)
    edge_dist = np.linalg.norm(d - s.clip(0, 1)[..., None] * edge, axis=-1).min(axis=-1)
    radial = np.where(plane <= 0, plane, edge_dist)
    cap = np.maximum(zlo - local[..., 2], local[..., 2] - zhi)
    return np.minimum(np.maximum(radial, cap), 0) + np.hypot(radial.clip(0), cap.clip(0))


def azimuth(v):
    return np.unwrap(np.arctan2(v[:, 1], v[:, 0]))


def ray(tri, grid, axis, sign):
    """First triangle hit along the named axis. Project only the nearby faces."""
    xy = [i for i in range(3) if i != axis]
    g = tri[:, :, xy]
    keep = np.all((g.max(axis=1) >= grid.min(axis=0)) & (g.min(axis=1) <= grid.max(axis=0)), axis=1)
    a, b, c = g[keep].transpose(1, 0, 2)
    u, v = b - a, c - a
    det = u[:, 0] * v[:, 1] - u[:, 1] * v[:, 0]
    ok = np.abs(det) > 1e-10
    if not ok.any():
        return np.full(len(grid), sign * np.inf)
    a, u, v, det = a[ok], u[ok], v[ok], det[ok]
    dx, dy = (grid[:, None, :] - a).transpose(2, 0, 1)
    alpha = (dx * v[:, 1] - dy * v[:, 0]) / det
    beta = (u[:, 0] * dy - u[:, 1] * dx) / det
    z, zb, zc = tri[keep][ok, :, axis].T
    hit = (alpha >= -1e-9) & (beta >= -1e-9) & (alpha + beta <= 1 + 1e-9)
    return np.where(hit, sign * (z + alpha * (zb-z) + beta * (zc-z)), np.inf).min(axis=1) * sign


def pad_gaps(v, tri, body, faces, axis, sign):
    xy = [i for i in range(3) if i != axis]
    lo, hi = v.min(axis=0)[xy], v.max(axis=0)[xy]
    grid = np.mgrid[lo[0]:hi[0]:.004, lo[1]:hi[1]:.004].reshape(2, -1).T
    pad = ray(v[tri], grid, axis, -sign)
    mask = np.isfinite(pad)
    gaps = np.array([(ray(h[faces], grid[mask], axis, sign) - pad[mask])*sign for h in body])
    return gaps.min(axis=1), (gaps < .004).sum(axis=1) * .16  # cm^2, about one grid cell per hit


def pierces(a, b):
    """Vectorized triangle edge vs triangle intersection for paired AABBs."""
    u, v = b[:, 1] - b[:, 0], b[:, 2] - b[:, 0]
    for i in range(3):
        d = a[:, (i+1) % 3] - a[:, i]
        p = np.cross(d, v)
        det = (u*p).sum(axis=1)
        ok = np.abs(det) > 1e-12
        if not ok.any():
            continue
        dp = a[ok, i] - b[ok, 0]
        q = np.cross(dp, u[ok])
        s = (dp*p[ok]).sum(axis=1) / det[ok]
        t = (d[ok]*q).sum(axis=1) / det[ok]
        l = (v[ok]*q).sum(axis=1) / det[ok]
        if np.any((s >= -1e-8) & (t >= -1e-8) & (s+t <= 1+1e-8) & (l > 1e-8) & (l < 1-1e-8)):
            return True
    return False


def box_overlap(a, b, lo, hi):
    return np.all((a <= hi) & (b >= lo), axis=-1)


def clash(body, lows, highs, machine, machine_faces):
    """Test intersecting triangles in both directions, then closed-solid containment."""
    lo, hi = machine.min(axis=0), machine.max(axis=0)
    nearby = box_overlap(lows, highs, lo, hi)
    tri = machine[machine_faces]
    if nearby.any():
        a, b = np.nonzero(box_overlap(lows[nearby, None], highs[nearby, None], tri.min(1), tri.max(1)))
        if len(a):
            p, q = body[nearby][a], tri[b]
            if pierces(p, q) or pierces(q, p):
                return True
    # With no surface crossings, volume overlap is only possible if one entire
    # closed component is inside the other. A face centroid is off shared edges.
    blo, bhi = lows.min(0), highs.max(0)
    return bool((np.all(lo > blo) and np.all(hi < bhi) and winding(tri[:1].mean(1), body)[0] > .501)
                or (np.all(blo > lo) and np.all(bhi < hi) and winding(body[:1].mean(1), tri)[0] > .501))


def check_mode(view, key, parts, machine, base, errors):
    phases, rows, raw = machine
    acts, cache = decode((view / 'human_v5' / f'{key}.bin').read_bytes())
    keys = np.unique(np.r_[acts, phases])
    times = np.unique(np.concatenate([np.linspace(a, b, 5) for a, b in zip(keys, keys[1:])]))
    body = linear(times, acts, cache)
    face = np.asarray(base['triangles']).reshape(-1, 3)
    names = np.asarray(base['bone_names'])
    dom = names[np.asarray(base['joints'])[np.arange(len(cache[0])), np.asarray(base['weights']).argmax(1)]]
    torso = face[np.any(np.char.startswith(dom, 'spine')[face] | np.isin(dom, ['neck_01','pelvis','clavicle_l','clavicle_r'])[face], axis=1)]
    seated = face[np.any(np.isin(dom, ['pelvis','spine_01','thigh_l','thigh_r','calf_l','calf_r'])[face], axis=1)]
    poses = [(name, parts[r['pid']], sample_record(r, phases, times)) for name, r in rows]
    lookup = {name: (geo, p) for name, geo, p in poses if name.startswith((
        'arm_hub_', 'pivot_shaft_', 'cam_disc_', 'grip_', 'handle_swivel_', 'seat_pad', 'torso_pad'))}
    fit, exempt, angles = {}, {}, []
    for side in 'lr':
        get_skin, digits, nv = grip_samples(base, side)
        skin = get_skin(body)
        suffix = '_pos' if skin[0, :, 0].mean() > 0 else '_neg'
        shoulder = shoulder_track(base, body, side)
        (_, pivot_tri), (pivot, _, shaft) = lookup['pivot_shaft'+suffix]
        (v, _), (center, scale, rot) = lookup['grip'+suffix]
        swivel = lookup['handle_swivel'+suffix][1][0]
        hub = lookup['arm_hub'+suffix][1][2]
        cam = lookup['cam_disc'+suffix][1][2]
        axial = np.linalg.norm(pivot[:, :2] - shoulder[:, :2], axis=1).max() * 1000
        vertical = np.abs(shaft.apply([0, 0, 1])-[0, 0, 1]).max()
        arm_dir = azimuth(hub.apply([1, 0, 0]))
        support_dir = azimuth(swivel-pivot)
        alignment = np.abs(np.rad2deg(np.angle(np.exp(1j*(arm_dir-support_dir))))).max()
        cam_error = np.rad2deg((cam.inv()*hub).magnitude().max())
        sweep = np.rad2deg(np.ptp(arm_dir))
        angles.append(np.abs(arm_dir - arm_dir[0]))
        # A hand centroid gives an independent bound on angular follow-through;
        # the swivel above verifies the rigid linkage all the way to the grip.
        hand_travel = azimuth(skin.mean(1)-shoulder)
        travel_error = np.max(np.abs(np.rad2deg((hand_travel-hand_travel[0])-(arm_dir-arm_dir[0]))))
        assert np.max(np.abs(scale-1)) < 1e-6, f'{key}: grip scales while rotating'
        local = np.stack([r.inv().apply(points-p) for r, points, p in zip(rot, skin, center)])
        d = grip_distance(v, local) * 1000
        pad_mm = {digit: [float(d[:, mask].min()), float(d[:, :nv][:, tip].min())] for digit, (mask, tip) in digits.items()}
        worst_gap = max(float(d[:, mask].min(1).max()) for mask, _ in digits.values())
        own = np.isin(dom, ['hand_'+side] + [n for n in names if n.endswith('_'+side) and n.split('_')[0] in digits])
        exempt['grip'+suffix] = ~own[face].any(axis=1)
        fit[side] = dict(part='grip'+suffix, pad_mm={d: np.round(g, 3).tolist() for d, g in pad_mm.items()})
        print(f'{key} {side}: pivot {axial:.2f} mm; arm {sweep:.1f} degrees, joint error {alignment:.2f} degrees, '
              f'hand travel delta {travel_error:.1f} degrees; grip {d.min():.2f} to {worst_gap:.2f} mm', flush=True)
        if axial > 1 or vertical > .001 or alignment > .5 or cam_error > .1 or sweep < 80 or travel_error > 14:
            errors.append(f'{key}/{side}: shoulder/arm geometry or synchronization')
        if d.min() < -1 or worst_gap > 4:
            errors.append(f'{key}/{side}: grip contact ({d.min():.3f}, {worst_gap:.3f} mm)')
    lift_obj = next(o for o in raw['objects'] if o['name'] == 'selected_plate_0')
    z = np.asarray(lift_obj['m']).reshape(-1,4,4)[:,3,2]
    lift = linear(times, phases, z) - z[0]
    assert abs(lift - CAM_RADIUS * np.mean(angles, axis=0)).max() < .0003, f'{key}: stack/cam out of step'

    for name, axis, sign, region in (('seat_pad', 2, 1, seated), ('torso_pad', 1, -1, torso)):
        (v, tri), p = lookup[name]
        assert np.ptp(p[0],axis=0).max() < 1e-6
        gap, area = pad_gaps(world(v, p, 0), tri, body, region, axis, sign)
        print(f'{key} {name}: {gap.min()*1000:.2f} to {gap.max()*1000:.2f} mm; '
              f'near area >= {area.min():.2f} cm²', flush=True)
        if gap.min() < -.0001 or gap.max() > .004 or area.min() < .16:
            errors.append(f'{key}: {name} does not meet the body cleanly')

    clipped = Counter()
    first = {}
    for f, posed in enumerate(body):
        human = posed[face]
        lo, hi = human.min(axis=1), human.max(axis=1)
        blo, bhi = posed.min(axis=0), posed.max(axis=0)
        for name, (v, t), p in poses:
            # Bounding sphere culls tower parts without transforming their triangles.
            rad = np.abs(v).max(axis=0) @ np.abs(p[1][f])
            if not box_overlap(blo, bhi, p[0][f]-rad, p[0][f]+rad):
                continue
            m = exempt.get(name, slice(None))
            if clash(human[m], lo[m], hi[m], world(v, p, f), t):
                clipped[name] += 1
                first.setdefault(name, round(float(times[f]), 5))
    print(f'{key}: tested {len(times)} poses ({len(keys)} keys); '
          f'{dict(clipped)} crossings, first at {first}' if clipped else
          f'{key}: {len(times)} poses ({len(keys)} keys), no hard-part or opposite-hand crossings', flush=True)
    if clipped:
        errors.append(f'{key}: unexpected body crossings {dict(clipped)}')
    return fit


def check(view, write=False):
    data = view / 'data'
    overlays = read(data / 'wgm_manifest.json')['machineOverlays']
    parts = catalog((data / 'parts.bin').read_bytes())
    base = read(view / 'human_v5/base.json')
    machines = [read_machine(view, k, parts, overlays[k]) for k in PEC_KEYS]
    shared_machine(machines[0][1], machines[1][1], machines[0][2], machines[1][2], *(overlays[k] for k in PEC_KEYS))
    errors = []
    fits = [check_mode(view, k, parts, m, base, errors) for k, m in zip(PEC_KEYS, machines)]
    if errors:
        raise SystemExit('\n'.join(errors))
    if write:
        path = view / 'hand_fit_report.json'
        report = read(path)
        for key, fit in zip(PEC_KEYS, fits):
            report[key]['grips'] = fit
        path.write_text(json.dumps(report, separators=(',', ':')) + '\n')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('view', type=Path)
    parser.add_argument('--write-hand-fit', action='store_true')
    a = parser.parse_args()
    check(a.view, a.write_hand_fit)
