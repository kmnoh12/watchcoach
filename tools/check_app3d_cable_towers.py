"""Read back this batch's packed records. Sweep actual V6 skin faces against each changed
part's conservative bounding box on the union of equipment and human key times.
The stack can translate. Retargeted sheaves also spin about their original fixed axles.
"""

import argparse
from collections import Counter
import json
from pathlib import Path

import numpy as np
from scipy.spatial import ConvexHull
from scipy.spatial.transform import Rotation

import check_app3d_stage1 as wire
from upgrade_app3d_cable_towers import load_batch
from retarget_app3d_cable_hands import KEYS as HAND_TRACKS


def bounds(raw):
    return (raw.min(axis=1) + raw.max(axis=1)) / 2


def check(view, batch=1):
    d = view / "data"
    hdir = view / "human_v5"
    targets, _ = load_batch(batch)
    manifest = json.loads((d / "wgm_manifest.json").read_text())
    base = json.loads((hdir / "base.json").read_text())
    faces = np.asarray(base["triangles"]).reshape(-1, 3)
    assert base["vertices"] in (1401, 1455) and (hdir / "watch.json").is_file()
    catalog = wire.read_parts(d / "parts.bin")
    result = []
    groups = {}
    fit = json.loads((view / "hand_fit_report.json").read_text())
    for key, slots in targets.items():
        raw = json.loads((d / f"{key}.json").read_text())
        acts, rows = wire.read_clip(d / f"{key}.wgm", catalog)
        assert (
            manifest["machineOverlays"][key]
            == dict(targets={i: n for i, (n, g) in slots.items()}, count=len(rows))
            and key in manifest["clips"]
        )
        assert np.array_equal(acts, np.asarray(raw["acts"], "<f4"))
        hfile = hdir / f"{key}.bin"
        h = wire.build.load_wgp2_human_frames(hfile)
        assert h.shape[1] in (1401, 1455)
        ht = np.frombuffer(hfile.read_bytes(), "<f4", len(h), 40)
        times = np.union1d(ht, acts)
        j = np.searchsorted(ht, times, side="right").clip(1, len(ht) - 1)
        alpha = ((times - ht[j - 1]) / (ht[j] - ht[j - 1])).clip(0, 1)
        skin = h[j - 1] + alpha[:, None, None] * (h[j] - h[j - 1])
        tri = skin[:, faces]
        lo = tri.min(2)
        hi = tri.max(2)
        k = 0
        max_mm = 0.0
        old_t = new_t = 0
        static = Counter()
        moving = Counter()
        tested = set()
        shrouds = [raw["objects"][int(i)] for i, (_, g) in slots.items() if g.startswith("shroud_panel__")]
        wheels = [raw["objects"][int(i)] for i, (_, g) in slots.items() if g.startswith("pulley_wheel__")]
        for idx, (name, group) in slots.items():
            role = group.split("__")[0]
            obj = raw["objects"][int(idx)]
            assert obj["name"] == name
            nr = {
                "pulley_wheel": 3, "selected_stack_plate": 3, "rest_stack_plate": 3,
                "cable_mount": 2,
            }.get(role, 1)
            got = rows[k : k + nr]
            k += nr
            shared = got if batch == 2 and not role.endswith("stack_plate") else got[:1]
            pids = tuple(r["pid"] for r in shared)
            assert groups.setdefault(group, pids) == pids
            matrices = wire.build.strip_fake_animation(obj["m"])
            nf = len(matrices)
            original = np.asarray(matrices).reshape(-1, 4, 4)
            rotations = Rotation.from_matrix(original[:, :3, :3].transpose(0, 2, 1))
            expected = original[:, 3, :3].copy()
            assert nf in (1, len(acts))
            spinning = key in HAND_TRACKS and role == "pulley_wheel" and nf > 1
            if spinning:
                line = next(o for o in raw["objects"] if o["name"] == "cable.025")
                # The encoded free line has end planes at y=0 and y=1.
                payout = np.linalg.norm(np.asarray(line["m"])[:, 4:7], axis=1)
                radius = np.linalg.norm(np.asarray(obj["verts"]).reshape(-1, 3)[:, :2], axis=1).max()
                sign = {"pulley.007": -1, "pulley.008": 1, "pulley.009": 1}[name]
                driven = rotations[0] * Rotation.from_euler("z", sign * (payout - payout[0]) / radius)
                assert np.allclose(expected, expected[0]) and np.ptp(payout) > .05
                assert np.max((driven.inv() * rotations).magnitude()) < .00001
            if role == "pulley_fork":
                expected += rotations.apply([0, -0.03, 0.09])
            for layer, r in enumerate(got):
                assert (
                    r["nf"] == nf
                    and (spinning or np.allclose(r["quat"], r["quat"][0]))
                    and np.allclose(r["scale"], r["scale"][0])
                )
                orientation = original[:, :3, :3].transpose(0, 2, 1)
                target = expected
                if role == "cable_mount" and layer:
                    wheel = max(wheels, key=lambda o: o["m"][0][12])
                    target = np.asarray(wheel["m"][0][12:15])[None, :]
                    orientation = Rotation.from_euler("x", -60, degrees=True).as_matrix()
                    arm = got[0]["world"][0]
                    bracket = r["world"][0]
                    assert ((bracket > arm.min(0) + 0.005) & (bracket < arm.max(0) - 0.005)).all(1).any()
                    assert np.max(bracket[:, 0]) <= wire.original(wheel)[0, :, 0].min() + 0.0001
                    assert np.allclose(np.ptp(arm, axis=0), np.ptp(wire.original(obj)[0], axis=0), atol=0.00001)
                if role.endswith("stack_plate") and layer:
                    front = -1
                    if batch == 2:
                        cover = min(shrouds, key=lambda s: np.linalg.norm(s["m"][0][12:14] - expected[0, :2]))
                        front = -np.sign(cover["m"][0][13] - expected[0, 1])
                        orientation = np.diag([-front, -front, 1])
                    depth = np.ptp(np.asarray(obj["verts"]).reshape(-1, 3)[:, 1])
                    offset = [0, -front * (0.28 - depth) / 2, 0]
                    target = expected + (rotations.apply(offset) if batch == 3 else offset)
                if spinning:
                    # Check the actual encoded values (the component quantizer does not
                    # promise a 0.00003 bound on entries of the resulting rotation matrix).
                    q = wire.build.decompose_frames(matrices)[1]
                    encoded = q[0].astype("<f4") + np.rint((q - q[0]) * 32767) / 32767
                    assert np.allclose(r["quat"], encoded, atol=1e-12, rtol=0)
                else:
                    assert np.allclose(Rotation.from_quat(r["quat"]).as_matrix(), orientation, atol=0.00003)
                mm = 1000 * np.linalg.norm(r["pos"] - target, axis=1).max()
                max_mm = max(max_mm, mm)
                assert mm < 0.1
                new_t += len(r["faces"])
                mesh = r["world"][0] - r["pos"][0]
                lower = mesh.min(0)
                upper = mesh.max(0)
                if spinning:
                    # Conservative swept cylinder, including angles BETWEEN stored keys.
                    local = catalog[r["pid"]][0] * r["scale"][0]
                    axis = rotations[0].apply([0, 0, 1])
                    radial = np.sqrt(np.maximum(0, 1 - axis ** 2)) * np.linalg.norm(local[:, :2], axis=1).max()
                    caps = local[:, 2, None] * axis
                    lower, upper = caps.min(0) - radial, caps.max(0) + radial
                track = np.column_stack([np.interp(times, acts if nf > 1 else [0], x) for x in r["pos"].T])
                # Subtract moving origin BEFORE taking swept bounds (includes all interpolated phases).
                left = lo - track[:, None, :]
                right = hi - track[:, None, :]
                overlap = (
                    (np.minimum(left[1:], left[:-1]) <= upper) & (np.maximum(right[1:], right[:-1]) >= lower)
                ).all(2)
                assert not overlap.any(), f"{key} / {name}: skin bounds overlap; measure before accepting"
                tested.add(r["pid"])
            (moving if nf > 1 else static)[role] += 1
            old_t += len(obj["tris"]) // 3
            if role in ("pulley_bracket", "pulley_support"):
                original_bounds = wire.original(obj)[0]
                fitted_bounds = got[0]["world"][0]
                assert np.allclose(original_bounds.min(0), fitted_bounds.min(0), atol=0.0001)
                assert np.allclose(original_bounds.max(0), fitted_bounds.max(0), atol=0.0001)
            if batch == 2 and role in ("pulley_wheel", "pulley_hub"):
                local = np.concatenate([catalog[r["pid"]][0] * r["scale"][0] for r in got])
                native = np.asarray(obj["verts"]).reshape(-1, 3)
                # Preserve the cable-side rim radius and the axle's original span.
                assert abs(np.ptp(local[:, 2]) - np.ptp(native[:, 2])) < 0.00002
                assert abs(np.linalg.norm(local[:, :2], axis=1).max()
                           - np.linalg.norm(native[:, :2], axis=1).max()) < 0.00002
            if role.endswith("stack_plate"):
                assert np.allclose(bounds(got[0]["world"]), expected, atol=0.0001)
                # Vertical open channels in the actual decoded casting around the two guide axes and rod.
                # Use all triangles: none may cover even part of the shaft's projected polygon.
                cast = got[0]["world"][0]
                bodies = [
                    o
                    for o in raw["objects"]
                    if o["name"].split(".")[0] in ("guide", "stack_guide", "selector_rod", "selector_pin")
                ]
                for part in bodies:
                    if batch == 2 and abs(part["m"][0][12] - expected[0, 0]) > 0.19:
                        continue  # Guide or pin belongs to the other tower.
                    pn = part["name"].split(".")[0]
                    axis = [0, 2] if pn == "selector_pin" else [0, 1]
                    pts = wire.original(part)[0][:, axis].copy()
                    if pn == "selector_pin":
                        pts[:, 1] += expected[0, 2] - part["m"][0][14]
                    footprint = pts[ConvexHull(pts).vertices]
                    proj = cast[:, axis]
                    tris = proj[got[0]["faces"]]
                    hit = ((tris.min(1) < pts.max(0)) & (tris.max(1) > pts.min(0))).all(1)
                    for t in tris[hit]:
                        edges = np.roll(t, -1, axis=0) - t
                        if abs(np.linalg.det(edges[:2])) < 1e-13:
                            continue
                        edges = np.vstack([edges, np.roll(footprint, -1, axis=0) - footprint])
                        axes = edges[:, ::-1] * [-1, 1]
                        axes = axes[np.linalg.norm(axes, axis=1) > 1e-12]
                        a = np.einsum("ij,kj->ik", t, axes)
                        b = np.einsum("ij,kj->ik", footprint, axes)
                        assert np.any(a.max(0) <= b.min(0) + 1e-13) or np.any(b.max(0) <= a.min(0) + 1e-13), (
                            f"{key}/{name}: obstructed {pn}"
                        )
        assert k == len(rows)
        old_all = sum(len(o["tris"]) // 3 for o in raw["objects"])
        pad = [x[0] for g in fit.get(key, {}).get("grips", {}).values() for x in g["pad_mm"].values()]
        result.append(
            dict(
                model=key,
                objects=len(slots),
                static=dict(static),
                moving=dict(moving),
                parts=len(tested),
                old_tri=old_t,
                new_tri=new_t,
                old_model_tri=old_all,
                new_model_tri=old_all - old_t + new_t,
                track_mm=max_mm,
                skin_overlap_mm=0,
                hand_pad_min_mm=min(pad, default=None),
                sweep_intervals=len(times) - 1,
            )
        )
    return result


if __name__ == "__main__":
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("view", type=Path)
    batch_options = p.add_mutually_exclusive_group()
    batch_options.add_argument("--batch", type=int, choices=(1, 2, 3), default=1)
    batch_options.add_argument("--batch-03", dest="batch", action="store_const", const=3)
    p.add_argument("--report", type=Path)
    a = p.parse_args()
    r = check(a.view, a.batch)
    if a.report:
        a.report.write_text(json.dumps(r, indent=2) + chr(10))
    print(
        len(r),
        "clips;",
        sum(x["objects"] for x in r),
        "objects;",
        max(x["track_mm"] for x in r),
        "mm max track error; skin clear",
    )
