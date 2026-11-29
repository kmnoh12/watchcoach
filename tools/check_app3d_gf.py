"""Verify group gf fixes on chest_press (under-seat torque yoke clearance and exact cable/stack sync)."""
import argparse
import json
import struct
import sys
from pathlib import Path

import numpy as np
from scipy.spatial.transform import Rotation

ROOT = Path(__file__).resolve().parent
sys.path.insert(0, str(ROOT))

from fit_app3d_gf import KEY, STACK_MOVERS, YOKE_NAMES


def _world_verts(obj):
    v = np.asarray(obj["verts"], dtype=float).reshape(-1, 3)
    ms = np.asarray(obj["m"], dtype=float).reshape(-1, 4, 4)
    return np.einsum("ij,njk->nik", v, ms[:, :3, :3]) + ms[:, None, 3, :3]


def _load_human(view, key):
    raw = (view / "human_v5" / f"{key}.bin").read_bytes()
    magic, n, nv = struct.unpack_from("<III", raw, 0)
    assert magic == 0x32504757
    mn = np.array(struct.unpack_from("<3f", raw, 16), dtype=float)
    sc = np.array(struct.unpack_from("<3f", raw, 28), dtype=float)
    off = 40 + n * 4
    deltas = np.frombuffer(raw, dtype="<u2", count=n * nv * 3, offset=off).reshape(n, nv, 3)
    q = np.cumsum(deltas, axis=0, dtype=np.uint32) & 0xFFFF
    return mn + q * sc


def _aabb_clear(a, b, margin=0.0):
    return bool(np.any(a.max(axis=0) + margin < b.min(axis=0)) or np.any(b.max(axis=0) + margin < a.min(axis=0)))


def check(view):
    raw = json.loads((view / "data" / f"{KEY}.json").read_text())
    o = {p["name"]: p for p in raw["objects"]}
    n = len(raw["acts"])
    assert n == 25, n

    # 1. Verify yoke parts exist, rotate rigidly with press arms, and clear body & fixed frame.
    pivot = np.array(o["press_axle.002"]["m"][0]).reshape(4, 4)[3, :3]
    grip_r = _world_verts(o["grip.018"]).mean(axis=1)
    vec = grip_r[:, 1:3] - pivot[1:3]
    ang = np.unwrap(np.arctan2(vec[:, 1], vec[:, 0]))
    rot = Rotation.from_euler("x", ang - ang[0])

    human = _load_human(view, KEY)
    fixed_boxes = {
        fn: _world_verts(o[fn])[0]
        for fn in ("seat_post.008", "seat.015", "base_rail.005", "pivot_post.002", "pivot_post.003", "foot_rest.001")
    }

    for name in YOKE_NAMES:
        assert name in o, f"missing {name}"
        w = _world_verts(o[name])
        assert len(w) == n, (name, len(w))
        c = w.mean(axis=1)
        pred = pivot + rot.apply(c[0] - pivot)
        err = float(np.linalg.norm(c - pred, axis=1).max())
        assert err < 0.0005, f"{name} rigid error {err*1000:.3f}mm"

        # Verify AABB clearance against every fixed frame member across all frames.
        for fn, fv in fixed_boxes.items():
            for f in range(n):
                assert _aabb_clear(w[f], fv), f"{name} collides with {fn} at frame {f}"

        # Verify crossbar clears human vertices across all frames.
        if name == "yoke_crossbar":
            for f in range(n):
                bmin, bmax = w[f].min(axis=0), w[f].max(axis=0)
                for hframe in human:
                    inside = np.all((hframe >= bmin) & (hframe <= bmax), axis=1)
                    assert not np.any(inside), f"{name} clips human at frame {f}"

    # 2. Verify cable length conservation and exact stack rise.
    m70 = np.asarray(o["cable.070"]["m"], dtype=float).reshape(-1, 4, 4)
    m68 = np.asarray(o["cable.068"]["m"], dtype=float).reshape(-1, 4, 4)
    l70 = np.linalg.norm(m70[:, 1, :3], axis=1)
    l68 = np.linalg.norm(m68[:, 1, :3], axis=1)
    total_var = float(np.ptp(l70 + l68))
    assert total_var < 0.0002, f"cable length drift {total_var*1000:.3f} mm"
    delta_l = l70 - l70[0]
    assert delta_l[-1] > 0.18, f"stack rise too small: {delta_l[-1]*1000:.1f} mm"

    for name in STACK_MOVERS:
        m = np.asarray(o[name]["m"], dtype=float).reshape(-1, 4, 4)
        dz = m[:, 3, 2] - m[0, 3, 2]
        err = float(np.max(np.abs(dz - delta_l)))
        assert err < 0.0002, (name, err)

    for i in range(5, 10):
        name = f"resting_plate.{i:03d}"
        assert len(o[name]["m"]) == 1, name

    print(
        f"OK {KEY}: {n} phases; yoke clear & rigid; "
        f"stack rise={delta_l[-1]*1000:.1f}mm; cable length drift={total_var*1000:.4f}mm"
    )


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("view", type=Path, nargs="?", default=Path("phone/src/main/assets/viewer3d"))
    check(parser.parse_args().view)
