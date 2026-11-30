#!/usr/bin/env python3
"""Generate and replay Tier 1 & Tier 2 virtual-watch synthetic captures against current Kotlin engine."""
from __future__ import annotations

import argparse
import csv
import hashlib
import json
import os
import re
import subprocess
import sys
import tempfile
from pathlib import Path

import numpy as np

from build_v5_hand_viewer_copy import decode as decode_wgp2
from gen_virtual_watch_pilot import (
    DESIGN, GRAVITY, HZ, NS0, PREP_S, REPO, TAIL_S,
    PoseCurve, digest, encode_capture, json_bytes, left_dorsal_watch,
    playback_phase, proper_rigid_fit, ray_triangle_hit, recover_watch,
    rotation_angle_degrees, sensors_from_motion,
)
from replay_virtual_watch_pilot import compare_events, engine_sources, read_events

WORK = REPO / "work/virtual-watch/tier12"


VARIANT_DEFS = {
    # Noise levels: a Watch-class MEMS accelerometer is roughly 1 mg rms at 25-50 Hz; 'noise' assumes 5 mg (0.05 m/s^2) and
    # 0.01 rad/s gyro with a constant bias, 'noise_hi' a 3x harsher stress case. Tilt rotates the sensor frame (start posture).
    "clean": {},
    "noise": {"an": 0.05, "gn": 0.01, "ab": (0.04, -0.03, 0.05), "gb": (0.008, -0.006, 0.01)},
    "noise_hi": {"an": 0.15, "gn": 0.03, "ab": (0.12, -0.09, 0.15), "gb": (0.024, -0.018, 0.03)},
    "tilt_x+15": {"tilt": ("x", 15)}, "tilt_x-15": {"tilt": ("x", -15)},
    "tilt_z+15": {"tilt": ("z", 15)}, "tilt_z-15": {"tilt": ("z", -15)},
    "accel_only": {"gyro_off": True}, "gyro_only": {"accel_static": True},
    "callback_0ms": {"callback_ms": 0}, "callback_40ms": {"callback_ms": 40},
    "callback_120ms": {"callback_ms": 120}, "accel_phase_20ms": {"accel_age_ms": 20},
    "accel_phase_60ms": {"accel_age_ms": 60}, "drop_1": {"missing": 1},
    "drop_3": {"missing": 3}, "gap_500ms": {"missing": 24},
    "still": {"still": True},
    "still_noise": {"still": True, "an": 0.15, "gn": 0.03, "ab": (0.12, -0.09, 0.15), "gb": (0.024, -0.018, 0.03)},
    "sway": {"still": True, "sway_m": 0.04},
}
for accel_sd, gyro_sd in ((0.03, 0.005), (0.10, 0.02)):
    for seed in (11, 29, 47, 101, 307):
        VARIANT_DEFS[f"noise_{accel_sd:g}_{seed}"] = {"an": accel_sd, "gn": gyro_sd, "seed": seed}


def apply_variant(name, stamps, acc, gyr, truth):
    cfg = VARIANT_DEFS[name]
    acc, gyr, truth = acc.copy(), gyr.copy(), dict(truth)
    rng = np.random.default_rng(cfg.get("seed", int(hashlib.sha1(name.encode()).hexdigest()[:8], 16)))
    t = (stamps - stamps[0]) / 1e9
    if cfg.get("still"):
        acc[:] = acc[0]; gyr[:] = 0.0
        truth.update(expected_reps=0, repetitions=[])
    if cfg.get("sway_m"):
        up = acc[0] / np.linalg.norm(acc[0]); w = 2 * np.pi * 0.4
        envelope = np.minimum(1.0, t / 3.0)  # sway builds up over the 3 s preparation, no abrupt start
        acc = acc + np.outer(envelope * cfg["sway_m"] * w * w * np.sin(w * t), up)
    if cfg.get("tilt"):
        axis, deg = cfg["tilt"]; c, s_ = np.cos(np.radians(deg)), np.sin(np.radians(deg))
        R = np.array({"x": [[1, 0, 0], [0, c, -s_], [0, s_, c]], "z": [[c, -s_, 0], [s_, c, 0], [0, 0, 1]]}[axis])
        acc, gyr = np.einsum("ij,nj->ni", R, acc), np.einsum("ij,nj->ni", R, gyr)
    if cfg.get("gyro_off"):
        gyr.fill(0)
    if cfg.get("accel_static"):
        acc[:] = acc[0]
    if cfg.get("an"):
        acc = acc + rng.normal(0, cfg["an"], acc.shape) + np.array(cfg.get("ab", (0, 0, 0)))
        gyr = gyr + rng.normal(0, cfg["gn"], gyr.shape) + np.array(cfg.get("gb", (0, 0, 0)))
    return acc, gyr, truth


def encode_variant(name, stamps, acc, gyr, truth):
    cfg = VARIANT_DEFS[name]
    if "missing" in cfg:
        middle = np.searchsorted(stamps, truth["repetitions"][0]["turnaround_ns"])
        missing = cfg["missing"]
        first = middle - missing // 2
        keep = np.ones(len(stamps), dtype=bool)
        keep[first:first + missing] = False
        stamps, acc, gyr = stamps[keep], acc[keep], gyr[keep]
    acceleration_ns = None
    if "accel_age_ms" in cfg:
        acceleration_ns = np.maximum(stamps - cfg["accel_age_ms"] * 1_000_000, stamps[0])
        acc = np.column_stack([np.interp(acceleration_ns, stamps, values) for values in acc.T])
    received_ns = stamps + cfg["callback_ms"] * 1_000_000 if "callback_ms" in cfg else None
    return encode_capture(stamps, acc, gyr, acceleration_ns=acceleration_ns, received_ns=received_ns)


TEMPO_SCALE = 1.0  # --tempo-scale: >1 makes every rep proportionally slower


def parse_id_list(path):
    """Plain list file: one 'section: id, id, ...' per line (tier3 squat sweep)."""
    items = []
    for line in Path(path).read_text().splitlines():
        if line.startswith("- ") and ":" in line:
            head, tail = line[2:].split(":", 1)
            items += [("tier3", head.strip(), e.strip()) for e in tail.split(",") if e.strip()]
    return items
REPS = 10


def right_dorsal_watch(wrist, middle, thumb, offset_watch_axes_m=(0., .012, .028)):
    """Right-handed dorsal watch frame on the RIGHT wrist (+Y proximal, +Z dorsal, +X radial/screen-right)."""
    y = np.asarray(wrist, float) - middle
    y /= np.linalg.norm(y)
    x = np.asarray(thumb, float) - middle
    x -= np.dot(x, y) * y
    x /= np.linalg.norm(x)
    basis = np.stack((x, y, np.cross(x, y)), axis=1)
    result = np.eye(4)
    result[:3, :3] = basis
    result[:3, 3] = wrist + basis @ offset_watch_axes_m
    return result


def surface_watch_side(base, frames, rest, bind, names, side="left"):
    """Fit dorsal watch carrier to the published wrist blend ring (lowerarm 0.75 + hand 0.25)."""
    suffix = "_l" if side == "left" else "_r"
    triangles = np.asarray(base["triangles"], int).reshape(-1, 3)
    joints, weights = np.asarray(base["joints"]), np.asarray(base["weights"], float)
    lowerarm, hand = names.index(f"lowerarm{suffix}"), names.index(f"hand{suffix}")

    def bone_weight(bone):
        return np.where(joints == bone, weights, 0).sum(1)

    lw, hw = bone_weight(lowerarm), bone_weight(hand)
    tot = weights.sum(1)
    ring = np.flatnonzero(np.isclose(lw, .75, atol=1e-6) & np.isclose(hw, .25, atol=1e-6) & np.isclose(tot, 1, atol=1e-6))
    touches = np.any(np.isin(triangles, ring), axis=1)
    adj = np.unique(triangles[touches])
    proximal = np.asarray(sorted(set(adj.tolist()) - set(ring.tolist())), int)
    proximal = proximal[(lw[proximal] >= .95) & (hw[proximal] <= .05)]

    wrist = bind[hand, :3, 3]
    middle = bind[names.index(f"middle_01{suffix}"), :3, 3]
    thumb = bind[names.index(f"thumb_01{suffix}"), :3, 3]
    dorsal_fn = left_dorsal_watch if side == "left" else right_dorsal_watch
    anatomical_dorsal = dorsal_fn(wrist, middle, thumb, (0, 0, 0))[:3, 2]
    rest_center = rest[ring].mean(0)
    dorsal_score = (rest[ring] - rest_center) @ anatomical_dorsal
    dorsal = ring[np.argsort(dorsal_score)[len(ring) // 2:]]

    reference = frames[0, ring]
    reference_center = reference.mean(0)
    _, _, vt = np.linalg.svd(reference - reference_center, full_matrices=False)
    y_axis = vt[-1]
    if np.dot(y_axis, frames[0, proximal].mean(0) - reference_center) < 0:
        y_axis = -y_axis
    y_axis /= np.linalg.norm(y_axis)
    z_axis = frames[0, dorsal].mean(0) - reference_center
    z_axis -= np.dot(z_axis, y_axis) * y_axis
    z_axis /= np.linalg.norm(z_axis)
    x_axis = np.cross(y_axis, z_axis)
    x_axis /= np.linalg.norm(x_axis)
    z_axis = np.cross(x_axis, y_axis)
    z_axis /= np.linalg.norm(z_axis)
    reference_basis = np.stack((x_axis, y_axis, z_axis), axis=1)

    rotations, contacts, rigid_errors, outward_dots, surf_dists = [], [], [], [], []
    for frame, target in zip(frames, frames[:, ring]):
        rot, trans, _ = proper_rigid_fit(reference, target)
        basis = rot @ reference_basis
        center = target.mean(0)
        ray_origin = center + basis[:, 1] * .012
        try:
            _, _, _, contact, residual = ray_triangle_hit(frame, triangles, ray_origin, basis[:, 2])
        except ValueError:
            # Fallback to dorsal mean if ray misses slightly
            contact = frame[dorsal].mean(0) + basis[:, 2] * 0.005
            residual = 0.0
        dorsal_dir = frame[dorsal].mean(0) - center
        dorsal_dir -= np.dot(dorsal_dir, basis[:, 1]) * basis[:, 1]
        dorsal_dir /= np.linalg.norm(dorsal_dir)
        rotations.append(basis)
        contacts.append(contact)
        rigid_errors.append(np.linalg.norm((rot @ reference.T).T + trans - target, axis=1).max())
        outward_dots.append(np.dot(basis[:, 2], dorsal_dir))
        surf_dists.append(residual)

    poses = np.tile(np.eye(4), (len(frames), 1, 1))
    poses[:, :3, :3] = np.asarray(rotations)
    poses[:, :3, 3] = np.asarray(contacts)
    qa = {
        "carrier": f"{side}_wrist_ring",
        "surface_rigid_fit_max_error_mm": float(max(rigid_errors) * 1000),
        "screen_outward_min_dot": float(min(outward_dots)),
        "caseback_surface_max_distance_mm": float(max(surf_dists) * 1000),
    }
    return poses, qa


def palm_watch_side(base, frames, rest, palettes, bind, names, side="left"):
    """Recover dorsal watch from hand_l or hand_r rigid palm transform."""
    suffix = "_l" if side == "left" else "_r"
    h = names.index(f"hand{suffix}")
    joints, weights = np.asarray(base["joints"]), np.asarray(base["weights"])
    ids = np.flatnonzero(np.where(joints == h, weights, 0).sum(1) > .999999)
    landmarks = rest[ids]
    predicted = np.einsum("fij,nj->fni", palettes[:, h, :3, :3], landmarks) + palettes[:, h, None, :3, 3]
    palm_err = float(np.linalg.norm(predicted - frames[:, ids], axis=2).max() * 1000)
    wrist_rest = bind[h, :3, 3]
    middle = bind[names.index(f"middle_01{suffix}"), :3, 3]
    thumb = bind[names.index(f"thumb_01{suffix}"), :3, 3]
    offset = np.array([0.0, .012, .028])
    dorsal_fn = left_dorsal_watch if side == "left" else right_dorsal_watch
    rest_watch = dorsal_fn(wrist_rest, middle, thumb, offset)
    hand_from_watch = np.linalg.inv(bind[h]) @ rest_watch
    poses = recover_watch(palettes[:, h], bind[h], hand_from_watch)
    qa = {
        "carrier": f"{side}_palm",
        "palm_max_error_mm": palm_err,
    }
    return poses, qa


def pose_kinematics(poses):
    p = poses[:, :3, 3]
    disp_mm = float(np.linalg.norm(p - p[0], axis=1).max() * 1000)
    r0 = poses[0, :3, :3]
    ang_deg = float(max(rotation_angle_degrees(r0, r) for r in poses[:, :3, :3]))
    return disp_mm, ang_deg


def anchor_basis(points):
    first = points[..., 1, :] - points[..., 0, :]
    second = points[..., 2, :] - points[..., 0, :]
    x = first / np.linalg.norm(first, axis=-1, keepdims=True)
    cross = np.cross(x, second)
    z = cross / np.linalg.norm(cross, axis=-1, keepdims=True)
    return np.stack((x, np.cross(z, x), z), axis=-1)


def app_watch_mounts(app_human, bind):
    """Use the viewer's three anchor vertices; sample the right forearm independently."""
    assets = {name: (app_human / name).read_bytes() for name in ("base.json", "watch.json")}
    base = json.loads(assets["base.json"])
    watch = json.loads(assets["watch.json"])
    rest = np.asarray(base["rest"]).reshape(-1, 3)
    names = base["bone_names"]
    if len(names) != len(bind):
        raise ValueError("App body and anatomical bind have different bone counts")
    joints, weights = np.asarray(base["joints"]), np.asarray(base["weights"])
    left = np.asarray(watch["anchors"])
    left_rest = np.asarray(watch["anchor_rest"]).reshape(3, 3)
    if not np.allclose(left_rest, rest[left], rtol=0, atol=1e-6):
        raise ValueError("Watch anchor coordinates disagree with the app mesh")
    case = next(p for p in watch["parts"] if p["name"] == "Watch_Case")
    center = np.asarray(case["verts"]).reshape(-1, 3).mean(axis=0)
    reflect = np.array([-1, 1, 1])
    reflected = left_rest * reflect
    distances = np.linalg.norm(rest[None, :, :] - reflected[:, None, :], axis=-1)
    right = distances.argmin(axis=1)
    if len(set(right)) != 3 or distances[np.arange(3), right].max() > 1e-5:
        raise ValueError("Right forearm anchors are missing from the app mesh")

    mounts = {}
    for side, suffix, anchors, points, origin, dorsal in (
        ("left", "l", left, left_rest, center, left_dorsal_watch),
        ("right", "r", right, rest[right], center * reflect, right_dorsal_watch),
    ):
        lowerarm = names.index(f"lowerarm_{suffix}")
        forearm_weight = np.where(joints == lowerarm, weights, 0.0).sum(axis=1)
        near = np.flatnonzero((forearm_weight >= .95) & (forearm_weight < .995) &
                              (np.linalg.norm(rest - origin, axis=1) < .055))
        holdout = np.setdiff1d(near, anchors)
        if len(holdout) < 3:
            raise ValueError(f"Insufficient held-out {side} forearm points")
        landmark = [bind[names.index(f"{name}_{suffix}"), :3, 3] for name in ("hand", "middle_01", "thumb_01")]
        mounts[side] = (anchors, points, origin, dorsal(*landmark)[:3, :3], holdout)
    hashes = {name: hashlib.sha256(data).hexdigest() for name, data in assets.items()}
    return rest, mounts, hashes


def app_watch_side(frames, rest, mount, offset_mm=0):
    anchors, points, center, device_axes, holdout = mount
    posed_anchors = frames[:, anchors]
    rotation = anchor_basis(posed_anchors) @ anchor_basis(points).T
    if not np.isfinite(rotation).all() or not np.allclose(np.linalg.det(rotation), 1, atol=1e-5):
        raise ValueError("App watch anchors do not define proper rotations")
    translation = posed_anchors[:, 0] - rotation @ points[0]
    error_mm = np.linalg.norm(rest[holdout] @ rotation.transpose(0, 2, 1) + translation[:, None, :] - frames[:, holdout], axis=-1) * 1000
    poses = np.tile(np.eye(4), (len(frames), 1, 1))
    poses[:, :3, :3] = rotation @ device_axes
    # Shift along the mount's proximal axis while retaining the same wrist motion.
    poses[:, :3, 3] = rotation @ (center + device_axes[:, 1] * offset_mm / 1000) + translation
    disp, ang = pose_kinematics(poses)
    return poses, {"disp_mm": disp, "ang_deg": ang, "heldout_max_mm": float(error_mm.max()),
                   "heldout_rms_mm": float(np.sqrt(np.mean(error_mm**2))), "heldout_vertices": len(holdout)}


def parse_tier12():
    text = (REPO / "work/virtual-watch-tier12.md").read_text()
    items = []
    seen = set()
    section = None
    baselines = []
    for line in text.splitlines():
        if line.startswith("## 1번"):
            section = "tier1"
        elif line.startswith("## 2번"):
            section = "tier2"
        elif line.startswith("## 이번 범위에서 제외"):
            section = None
        elif section and line.startswith("- ") and ":" in line:
            head, tail = line[2:].split(":", 1)
            m = re.search(r"\(기준\s*([^)]+)\)", head)
            if m:
                for b in m.group(1).split(","):
                    b = b.strip()
                    if b and b not in seen:
                        baselines.append((head.strip(), b))
            for eid in tail.split(","):
                eid = eid.strip()
                if eid:
                    items.append((section, head.strip(), eid))
                    seen.add(eid)
    for head, b in baselines:
        if b not in seen:
            items.append(("baseline", head, b))
            seen.add(b)
    return items


def find_sources(mid, viewer_root):
    pc_json = viewer_root / f"{mid}.json"
    rolling_json = DESIGN / "app_rollout_20261109/rolling_trial" / f"{mid}.json"
    motion_path = pc_json if pc_json.is_file() else (rolling_json if rolling_json.is_file() else None)
    skin_path = next((p for p in [
        DESIGN / "catalog_trial" / f"{mid}.skin.bin",
        DESIGN / "app_rollout_20261109/rolling_trial" / f"{mid}.skin.bin",
        REPO / "design/exercise-figure/wide_pulldown_ref/output" / f"{mid}.skin.bin",
    ] if p.is_file()), None)
    return motion_path, skin_path


def compare_return_end(truth, events, tol_ms=250.0):
    """For return-counted CycleAxisRepDetector where turnaround==end==return_peak."""
    live = [e for e in events if e["channel"] == "live" and e["accepted"]]
    reps = truth["repetitions"]
    if len(live) != len(reps):
        return False
    tol_ns = int(tol_ms * 1e6)
    return all(r["start_ns"] <= e["end_ns"] <= r["end_ns"] + tol_ns for r, e in zip(reps, live))


def compare_workout_events(truth, events):
    """Match live emissions in the authored return intervals with 250 ms of replay slack."""
    live = [e for e in events if e["channel"] == "live" and e["accepted"]]
    reps = truth["repetitions"]
    windows = [[i for i, e in enumerate(live) if r["turnaround_ns"] <= e["emitted_at_ns"] <= r["end_ns"] + 250_000_000]
               for r in reps]
    one_to_one = (len(live) == len(reps) and all(len(w) == 1 for w in windows)
                  and len({w[0] for w in windows}) == len(live))
    matches = []
    if one_to_one:
        for rep, (i,) in zip(reps, windows):
            event = live[i]
            matches.append({
                "truth_index": rep["index"],
                "event_end_offset_ms": (event["end_ns"] - rep["end_ns"]) / 1e6,
                "emission_offset_ms": (event["emitted_at_ns"] - rep["end_ns"]) / 1e6,
                "cue_offset_ms": (event["scheduled_at_ns"] - rep["end_ns"]) / 1e6,
            })
    return {"accepted_live_count": len(live), "expected_reps": truth["expected_reps"],
            "one_to_one_return_windows": one_to_one, "matches": matches}


def playback_override_for(mid, acts, poses, metadata):
    """Match tools/viewer3d/index.html for full-cycle and alternating V5 clips."""
    if mid in ("alternating_dumbbell_curl", "alternating_hammer_curl"):
        # index.html plays 0->1 (left arm full rep) in 2.6s, then mirrors for right arm (left rests 2.6s).
        return {"mode": "cycle_half_hold", "period_s": 5.2, "turn_frac": 0.25}
    if mid == "cross_body_hammer_curl":
        # 0..0.5 is left arm curl, 0.5..1.0 is right arm curl.
        return {"mode": "cycle", "period_s": 5.2, "turn_frac": 0.25}
    if mid == "zottman_curl":
        # 0..1 is 1 supinated-up/pronated-down curl; pingpong 1->0 returns supinated (2 curls per pingpong).
        return {"mode": "pingpong_double", "period_s": 5.2, "reps": 5, "expected_reps": 10}
    if mid == "bradford_press":
        # 0..1 is front->overhead->back (1 vertical press); pingpong 0->1->0 is 2 presses.
        return {"mode": "pingpong_double", "period_s": 5.2, "reps": 5, "expected_reps": 10}
    return None


def synthesize_stream(poses, acts, metadata, reps=REPS, playback_override=None):
    mode = playback_override["mode"] if playback_override else metadata.get("playback_mode", "pingpong")
    period = (float(playback_override["period_s"]) if playback_override else float(metadata.get("playback_ms") or 2600) / 1000) * TEMPO_SCALE
    n_cycles = playback_override.get("reps", reps) if playback_override else reps
    eff_mode = "pingpong" if mode == "pingpong_double" else mode
    eff_meta = dict(metadata, playback_mode="cycle" if mode == "cycle_half_hold" else eff_mode, playback_ms=round(period * 1000))
    curve = PoseCurve(acts, poses)
    total = PREP_S + n_cycles * period + TAIL_S
    times = np.arange(round(total * HZ) + 1, dtype=float) / HZ
    stamps = NS0 + np.arange(len(times), dtype=np.int64) * (1_000_000_000 // HZ)
    start_phase = (eff_meta.get("playback_range") or [0, 1])[0]

    def pose(t):
        if mode == "cycle_half_hold":
            rel = np.clip(t - PREP_S, 0, n_cycles * period)
            local = np.mod(rel, period)
            half = period / 2.0
            raw_p = np.where(local <= half, local / half, 0.0)
            phase = np.where(raw_p < 0.5, 2 * raw_p**2, 1 - 2 * (1 - raw_p)**2)
            phase = np.where(local <= half, phase, 0.0)
            phase[(t <= PREP_S) | (t >= PREP_S + n_cycles * period)] = start_phase
            return curve(phase)
        phase = playback_phase(np.clip(t - PREP_S, 0, n_cycles * period), eff_meta)
        phase[(t <= PREP_S) | (t >= PREP_S + n_cycles * period)] = start_phase
        return curve(phase)

    acc, gyr = sensors_from_motion(times, pose)
    a_fine, g_fine = sensors_from_motion(times, pose, step_s=.0005)
    a_diff = float(np.linalg.norm(a_fine - acc, axis=1).max())
    g_diff = float(np.linalg.norm(g_fine - gyr, axis=1).max())
    max_gyro = float(np.linalg.norm(gyr, axis=1).max())
    max_dyn_acc = float(np.linalg.norm(acc - acc[0], axis=1).max())
    turn_frac = playback_override.get("turn_frac", 0.5) if playback_override else 0.5
    if mode == "pingpong_double":
        # Each 2.6s pingpong has 2 vertical presses: [0, 1.3] and [1.3, 2.6].
        half_p = period / 2.0
        reps_list = [
            {
                "index": i + 1,
                "start_ns": NS0 + round((PREP_S + i * half_p) * 1e9),
                "turnaround_ns": NS0 + round((PREP_S + (i + 0.5) * half_p) * 1e9),
                "end_ns": NS0 + round((PREP_S + (i + 1) * half_p) * 1e9),
            }
            for i in range(n_cycles * 2)
        ]
        exp_reps = n_cycles * 2
    else:
        reps_list = [
            {
                "index": i + 1,
                "start_ns": NS0 + round((PREP_S + i * period) * 1e9),
                "turnaround_ns": NS0 + round((PREP_S + (i + turn_frac) * period) * 1e9),
                "end_ns": NS0 + round((PREP_S + (i + 1) * period) * 1e9),
            }
            for i in range(n_cycles)
        ]
        exp_reps = n_cycles
    truth = {
        "source": "synthetic",
        "expected_reps": exp_reps,
        "period_s": period,
        "playback_mode": mode,
        "preparation": {"start_ns": int(stamps[0]), "end_ns": NS0 + round(PREP_S * 1e9)},
        "ending_static": {"start_ns": NS0 + round((PREP_S + n_cycles * period) * 1e9), "end_ns": int(stamps[-1])},
        "repetitions": reps_list,
    }
    return stamps, acc, gyr, truth, {
        "a_diff": a_diff, "g_diff": g_diff,
        "max_gyro_radps": max_gyro, "max_dyn_acc_mps2": max_dyn_acc,
        "period_s": period,
    }


def store_cases(cases, tier, group, exercise_id, model_id, acts, metadata, carriers, args, source_hashes=None):
    playback = playback_override_for(model_id, acts, carriers[0][2], metadata)
    if playback and args.reps != REPS:
        raise ValueError(f"Custom repetition count requires an ordinary clip: {model_id}")
    for carrier, side, poses, qa in carriers:
        case_id = f"{exercise_id}__{carrier}_{side}"
        stamps, acc0, gyr0, truth0, sig_qa = synthesize_stream(poses, acts, metadata, args.reps, playback)
        for variant in args.variants.split(","):
            acc, gyr, truth = apply_variant(variant, stamps, acc0, gyr0, truth0)
            name = case_id if variant == "clean" else f"{case_id}__{variant}"
            truth.update(case_id=name, exercise_id=exercise_id)
            directory = WORK / name
            directory.mkdir(parents=True, exist_ok=True)
            capture = directory / "capture.kcs"
            capture.write_bytes(encode_variant(variant, stamps, acc, gyr, truth))
            (directory / "truth.json").write_bytes(json_bytes(truth))
            cases.append(dict(tier=tier, group=group, exercise_id=exercise_id, model_id=model_id,
                              case_id=name, variant=variant, carrier_kind=carrier, side=side, qa=qa, sig_qa=sig_qa,
                              source_hashes=source_hashes, playback_override=playback, range_fraction=args.range_fraction,
                              prep_end_ns=truth["preparation"]["end_ns"], kcs_path=str(capture)))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--replay-only", action="store_true", help="Reuse existing generated KCS cases")
    parser.add_argument("--generate-only", action="store_true", help="Write captures and truth without running Gradle")
    parser.add_argument("--both-wrists", action="store_true", help="Also extract the other wrist independently")
    parser.add_argument("--app-assets", action="store_true", help="Decode WGP2 from the phone app and follow its watch anchors")
    parser.add_argument("--mount-offset-mm", type=float, default=0, help="Signed proximal offset for --app-assets")
    parser.add_argument("--range-fraction", type=float, default=1, help="Fraction of the authored motion for ping-pong clips")
    parser.add_argument("--workout", action="store_true", help="Also replay the uncalibrated workout")
    parser.add_argument("--target-reps", type=int, default=10, help="Workout target independently of the capture")
    parser.add_argument("--reps", type=int, default=REPS, help="Number of authored cycles to generate")
    parser.add_argument("--only", nargs="+", help="Filter exercise IDs")
    parser.add_argument("--list-file", help="Alternate id list file (replaces work/virtual-watch-tier12.md)")
    parser.add_argument("--tempo-scale", type=float, default=1.0, help="Stretch every rep period (1.25 = 25%% slower)")
    parser.add_argument("--variants", default="clean", help="Comma list of VARIANT_DEFS names")
    parser.add_argument("--work-dir", help="Output dir under repo (default work/virtual-watch/tier12)")
    args = parser.parse_args()
    if args.replay_only and args.generate_only:
        parser.error("--generate-only and --replay-only are mutually exclusive")
    if args.reps < 1 or args.target_reps < 0:
        parser.error("--reps must be positive and --target-reps nonnegative")
    if not 0 < args.range_fraction <= 1 or args.range_fraction < 1 and not args.app_assets:
        parser.error("--range-fraction must be in (0, 1] and requires --app-assets for reduced travel")
    if args.mount_offset_mm and (not args.app_assets or not np.isfinite(args.mount_offset_mm)):
        parser.error("--mount-offset-mm requires --app-assets and a finite offset")
    global WORK, TEMPO_SCALE
    TEMPO_SCALE = args.tempo_scale
    if args.work_dir:
        WORK = REPO / args.work_dir

    candidates = [Path.home() / "Library/Application Support" / n / "v5-catalog"
                  for n in ("__PROTECTED_WATCHCOACH_VIEWER__", "WatchGymViewer")]
    viewer_root = next((p for p in candidates if (p / "manifest.json").is_file()), None)
    app_dir = REPO / "phone/src/main/assets/viewer3d"
    app_human = app_dir / "human_v5"
    if not args.replay_only:
        mapping_bytes = (app_dir / "exercise_models.json").read_bytes()
        manifest_bytes = (app_human / "manifest.json").read_bytes()
        mapping = json.loads(mapping_bytes)
        app_clips = {c["id"]: c for c in json.loads(manifest_bytes)["clips"]}
        bind = np.asarray(json.loads((DESIGN / "anatomical_rest.json").read_text())["rest_matrices"])
        if args.app_assets:
            rest, mounts, app_hashes = app_watch_mounts(app_human, bind)
            app_hashes.update({"manifest.json": hashlib.sha256(manifest_bytes).hexdigest(),
                               "exercise_models.json": hashlib.sha256(mapping_bytes).hexdigest()})
        else:
            assert viewer_root is not None, "Viewer root missing"
            base = json.loads((viewer_root / "base.json").read_text())
            pc_clips = {c["id"]: c for c in json.loads((viewer_root / "manifest.json").read_text())["clips"]}
            names = base["bone_names"]
            rest = np.asarray(base["rest"]).reshape(-1, 3)

    WORK.mkdir(parents=True, exist_ok=True)
    cases_meta = []

    if not args.replay_only:
        items = parse_id_list(args.list_file) if args.list_file else parse_tier12()
        if args.only:
            only = set(args.only)
            items = [x for x in items if x[2] in only]
        for sec, grp, eid in items:
            mids = mapping.get(eid, [])
            if not mids:
                cases_meta.append({"tier": sec, "group": grp, "exercise_id": eid, "model_id": None, "source_error": "no_model_mapping"})
                continue
            mid = mids[0]
            if args.app_assets:
                blob = app_human / (mid + ".bin")
                meta = app_clips.get(mid)
                if not blob.is_file() or not meta:
                    cases_meta.append({"tier": sec, "group": grp, "exercise_id": eid, "model_id": mid, "source_error": "missing_app_clip_or_meta"})
                    continue
                clip_bytes = blob.read_bytes()
                acts, frames = decode_wgp2(clip_bytes)
                if len(acts) != len(frames) or frames.shape[1] != len(rest) or not np.all(np.diff(acts) > 0):
                    raise ValueError(f"Invalid app point cache for {mid}")
                variants = []
                for side in ("left", "right") if args.both_wrists else ("left",):
                    poses, qa = app_watch_side(frames, rest, mounts[side], args.mount_offset_mm)
                    qa["mount_offset_mm"] = args.mount_offset_mm
                    variants.append(("app_anchor", side, poses, qa))
                if args.range_fraction < 1:
                    if meta.get("playback_mode", "pingpong") != "pingpong" or playback_override_for(mid, acts, variants[0][2], meta):
                        raise ValueError(f"Reduced travel requires a single ping-pong cycle: {mid}")
                    start, end = meta.get("playback_range") or [0, 1]
                    meta = dict(meta, playback_range=[start, start + (end - start) * args.range_fraction])
                store_cases(cases_meta, sec, grp, eid, mid, acts, meta, variants, args,
                            dict(app_hashes, clip=hashlib.sha256(clip_bytes).hexdigest()))
                continue
            mpath, spath = find_sources(mid, viewer_root)
            meta = pc_clips.get(mid) or app_clips.get(mid)
            if not mpath or not meta:
                cases_meta.append({"tier": sec, "group": grp, "exercise_id": eid, "model_id": mid, "source_error": "missing_motion_or_meta"})
                continue

            motion = json.loads(mpath.read_text())
            acts = np.asarray(motion["acts"], float)
            frames = np.asarray(motion["frames"]).reshape(len(acts), len(rest), 3)

            variants = []
            # Check palm carriers if skin.bin exists
            l_disp, l_ang, l_err = 0.0, 0.0, 999.0
            r_disp, r_ang, r_err = 0.0, 0.0, 999.0
            l_poses = r_poses = None
            if spath:
                pal = np.fromfile(spath, dtype="<f4").reshape(len(acts), len(names), 4, 4).astype(float)
                l_poses, l_qa = palm_watch_side(base, frames, rest, pal, bind, names, "left")
                l_disp, l_ang = pose_kinematics(l_poses)
                l_err = l_qa["palm_max_error_mm"]
                r_poses, r_qa = palm_watch_side(base, frames, rest, pal, bind, names, "right")
                r_disp, r_ang = pose_kinematics(r_poses)
                r_err = r_qa["palm_max_error_mm"]

            # Determine active side: left by default; switch to right if left is essentially idle and right moves
            left_idle = (l_disp < 60.0 and l_ang < 8.0) if l_err <= 0.05 else False
            right_moves = (r_disp >= max(150.0, l_disp * 3.0) or r_ang >= 20.0) if r_err <= 0.05 else False
            if l_err > 0.05:
                # Skin mismatch (e.g. upright_row_barbell/dumbbell) -> use left_wrist_ring
                side = "left"
                poses_ring, qa_ring = surface_watch_side(base, frames, rest, bind, names, side)
                d, a = pose_kinematics(poses_ring)
                variants.append(("wrist_ring", side, poses_ring, dict(qa_ring, disp_mm=d, ang_deg=a, note="skin_mismatch_ring_fallback", palm_err_mm=l_err)))
            elif left_idle and right_moves:
                side = "right"
                variants.append(("palm", side, r_poses, dict(r_qa, disp_mm=r_disp, ang_deg=r_ang, note="model_animated_right_arm_only")))
                if r_ang < 5.0:
                    poses_ring, qa_ring = surface_watch_side(base, frames, rest, bind, names, side)
                    d, a = pose_kinematics(poses_ring)
                    variants.append(("wrist_ring", side, poses_ring, dict(qa_ring, disp_mm=d, ang_deg=a, note="right_palm_zero_rot_ring_alt")))
            else:
                side = "left"
                variants.append(("palm", side, l_poses, dict(l_qa, disp_mm=l_disp, ang_deg=l_ang)))
                if l_ang < 5.0:
                    poses_ring, qa_ring = surface_watch_side(base, frames, rest, bind, names, side)
                    d, a = pose_kinematics(poses_ring)
                    variants.append(("wrist_ring", side, poses_ring, dict(qa_ring, disp_mm=d, ang_deg=a, note="left_palm_zero_rot_ring_alt")))

            if args.both_wrists:
                other = "right" if variants[0][1] == "left" else "left"
                poses, qa = surface_watch_side(base, frames, rest, bind, names, other)
                disp, ang = pose_kinematics(poses)
                variants.append(("wrist_ring", other, poses, dict(qa, disp_mm=disp, ang_deg=ang)))
            store_cases(cases_meta, sec, grp, eid, mid, acts, meta, variants, args)
        (WORK / "cases_meta.json").write_bytes(json_bytes(cases_meta))
        if args.generate_only:
            print(f"Generated {sum('case_id' in c for c in cases_meta)} of {len(cases_meta)} cases in {WORK}")
            return
    else:
        cases_meta = json.loads((WORK / "cases_meta.json").read_text())
        if args.only:
            only = set(args.only)
            cases_meta = [c for c in cases_meta if c["exercise_id"] in only]

    # Write Kotlin replay index
    runnable = [c for c in cases_meta if "case_id" in c]
    include_side = args.workout or args.both_wrists or any(c["carrier_kind"] == "app_anchor" for c in runnable)
    toolchain = REPO.parent / "안드로이드-에뮬레이터"
    gradle = toolchain / "gradle-8.11.1/bin/gradle"
    java_home = toolchain / "jdk17/Contents/Home"

    with tempfile.TemporaryDirectory(prefix=".tier12-", dir=WORK) as tmp:
        staging = Path(tmp)
        idx = staging / "index.tsv"
        with idx.open("w") as f:
            w = csv.writer(f, delimiter="\t", lineterminator="\n")
            header = ["case_id", "exercise_id", "prep_end_ns", "kcs_path", "output_path"]
            w.writerow(header + (["side"] if include_side else []) + (["target_reps"] if args.workout else []))
            for c in runnable:
                row = [c["case_id"], c["exercise_id"], c["prep_end_ns"], c["kcs_path"], staging / c["case_id"]]
                w.writerow(row + ([c["side"]] if include_side else []) + ([args.target_reps] if args.workout else []))
        env = dict(os.environ, JAVA_HOME=str(java_home), WATCHCOACH_TIER12_INDEX=str(idx))
        sdk = java_home.parent.parent.parent / "android-sdk"
        if sdk.is_dir():
            env.setdefault("ANDROID_SDK_ROOT", str(sdk))
        log = WORK / "replay.log"
        cmd = [str(gradle), ":core:test", "--tests", "dev.kyungmin.watchcoach.core.VirtualWatchTier12ReplayTest", "--rerun", "--console=plain", "-PcoreOnly", "-Pkotlin.compiler.execution.strategy=in-process"]
        with log.open("w") as h:
            proc = subprocess.run(cmd, cwd=os.environ.get("WATCHCOACH_GRADLE_PROJECT", REPO), env=env, stdout=h, stderr=subprocess.STDOUT)
        if proc.returncode != 0:
            raise RuntimeError(f"Kotlin replay test failed (exit {proc.returncode}); see {log}")

        results = []
        for c in cases_meta:
            if "case_id" not in c:
                results.append(c)
                continue
            cid = c["case_id"]
            out = staging / cid
            stats = dict(csv.reader((out / "stats.tsv").read_text().splitlines(), delimiter="\t"))
            events = read_events(out / "events.tsv")
            truth = json.loads((WORK / cid / "truth.json").read_text())
            comp = compare_events(truth, events)
            comp["return_end_1to1"] = compare_return_end(truth, events)
            row = dict(c, stats=stats, comparison=comp, events=events)
            if args.workout and stats["mode"] != "MANUAL_REQUIRED":
                state = dict(csv.reader((out / "workout-state.tsv").read_text().splitlines(), delimiter="\t"))
                workout_events = read_events(out / "workout-events.tsv")
                row["workout"] = dict(state=state, events=workout_events,
                                      comparison=compare_workout_events(truth, workout_events))
            results.append(row)

    (WORK / "sweep_results.json").write_bytes(json_bytes(results))
    # Print concise summary
    for r in results:
        if "comparison" not in r:
            print(f"[{r['tier']:8s}] {r['exercise_id']:40s} SOURCE_ERR {r.get('source_error')}")
            continue
        c = r["comparison"]
        st = r["stats"]
        if st["mode"] == "MANUAL_REQUIRED":
            print(f"[{r['tier']:8s}] {r['case_id']:55s} MANUAL_REQUIRED")
            continue
        ok = (c["accepted_live_count"] == c["expected_reps"] and c["one_to_one_coverage"] and c["offline_flush_count"] == 0)
        ret_ok = (not ok and st["family"] == "CYCLE_AXIS_RETURN" and c["return_end_1to1"] and c["offline_flush_count"] == 0)
        tag = "PASS" if ok else ("PASS(ret_end)" if ret_ok else f"FAIL({c['accepted_live_count']}/{c['expected_reps']},1to1={c['one_to_one_coverage']},flush={c['offline_flush_count']})")
        if "workout" in r:
            w = r["workout"]["comparison"]
            match = "1:1" if w["one_to_one_return_windows"] else "review"
            tag = f"detector={tag}, workout={w['accepted_live_count']}/{w['expected_reps']} ({match})"
        print(f"[{r['tier']:8s}] {r['exercise_id']:30s} {r.get('variant', 'clean'):11s} {r['carrier_kind']:10s}({r['side']:5s}) {st['family']:25s} disp={r['qa']['disp_mm']:5.1f}mm ang={r['qa']['ang_deg']:5.1f}d gyr={r['sig_qa']['max_gyro_radps']:5.2f} | {tag}")


if __name__ == "__main__":
    main()
