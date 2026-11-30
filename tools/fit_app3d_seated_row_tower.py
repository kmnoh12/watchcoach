"""Give both pin-loaded seated rows the lat station's closed selector tower.

  python3 tools/fit_app3d_seated_row_tower.py <viewer3d stage>

Run after every overlay batch that touches seated_row_machine(~m=single). The rest of each
machine (frame, seat, chest pad, arms, pivots, handles, foot plates, pulley) stays exactly as the
pull-station and exterior batches made it. Only the old uprights, crown, stack, guides, selector
and stack cable are deleted from the clip and rebuilt with selector_tower.pin_stack_tower:
charcoal housing, translucent selector window, numbered castings, chrome guide rods, yellow pin.
The window faces the side the app camera shows. The plates and the pin keep the old selector
stroke, and small JSON twins named selected_plate_*/rest_plate_*/selector_pin under the overlay
let the viewer's live stack follow the set weight.
"""

import argparse
import json
from pathlib import Path
import re
import struct
import sys

import numpy as np
from scipy.spatial.transform import Rotation

TOOLS = Path(__file__).resolve().parent
sys.path.insert(0, str(TOOLS))
sys.path.insert(0, str(TOOLS / "viewer3d"))

from part_catalog import make_box  # noqa: E402
from part_registry import MAT_FRAME, MAT_RUBBER  # noqa: E402
from scene_lat_parts import palette  # noqa: E402
from selector_tower import COAT, block, cylinder, pin_stack_tower  # noqa: E402
from upgrade_app3d_adjust_bench import catalog_records  # noqa: E402
from upgrade_app3d_machines import PartCatalogPacker, load_wgp2_human_frames, pack_clip  # noqa: E402

# World X of the service window: the side each clip's camera looks from.
WINDOW_SIDE = {"seated_row_machine": -1.0, "seated_row_machine~m=single": 1.0}
OLD_TOWER = re.compile(
    r"^(guide(\.001)?|mopt_tower_crown|mopt_stack_support|stack_base|tower_side(\.001)?|"
    r"selector_(pin|rod)|mopt_(fixed|selected)_plate_\d+|(selected|rest)_plate(\.\d+)?|"
    r"shroud_(back|panel|top)|cable)$")
# Stack axis 76 mm further from the rider than before so the housing clears the foot plates.
AXIS = np.array([0.0, -1.16, 0.0])
WIDTH, DEPTH, HEIGHT, PITCH, BED, FIXED, LIFT = .18, .30, 1.80, .042, .115, 12, 8


def world(obj, frame=0):
    m = np.asarray(obj["m"][frame]).reshape(4, 4)
    return np.asarray(obj["verts"]).reshape(-1, 3) @ m[:3, :3] + m[3, :3]


def matrices(positions, rotation):
    m = np.tile(np.eye(4), (len(positions), 1, 1))
    m[:, :3, :3] = rotation.as_matrix().T
    m[:, 3, :3] = positions
    return m.reshape(len(positions), 16).tolist()


def box_twin(name, verts, positions, rotation, color):
    """JSON stand-in with the rendered part's bounds: the viewer's live stack reads names from these."""
    v, t = make_box(verts.min(0), verts.max(0))
    return dict(name=name, color=list(color), verts=np.round(v, 6).ravel().tolist(),
                tris=np.asarray(t).ravel().tolist(), m=matrices(positions, rotation))


def build(key, raw, side):
    objects = raw["objects"]
    by_name = {o["name"]: o for o in objects}
    n = len(raw["acts"])
    pin = by_name["selector_pin"]
    stroke = np.asarray(pin["m"])[:, 12:15] - pin["m"][0][12:15]
    assert stroke.shape == (n, 3) and np.abs(stroke[:, :2]).max() < 5e-4, f"{key}: selector stroke is not vertical"
    lift = np.zeros((n, 3))
    lift[:, 2] = np.rint(stroke[:, 2] * 1e4) / 1e4
    cable = np.asarray(by_name["cable"]["m"][0]).reshape(4, 4)
    pulley = world(by_name["pulley.001"])
    # The old unit cable (local +Y) ended on the pulley axle; drop the new one off the sheave's far rim.
    cable_top = cable[3, :3] + cable[1, :3] - [0, np.ptp(pulley[:, 1]) / 2, 0]

    kit, pin_z = pin_stack_tower(WIDTH, DEPTH, HEIGHT, PITCH, BED, FIXED, LIFT)
    rotation = Rotation.from_euler("z", 90 * side, degrees=True)  # local -Y window -> world side*X
    quat = rotation.as_quat()
    red = palette()["lower_red"]
    rows, twins, pin_parts = [], [], []

    def emit(name, verts, tris, color, mat, smooth, pos, q=None, sc=None):
        pos = np.asarray(pos, float).reshape(-1, 3)
        rows.append(dict(name=name, verts=np.asarray(verts), tris=np.asarray(tris).ravel(), smooth=smooth,
                         mat=mat, color=list(color), pos=pos,
                         quats=np.tile(quat, (len(pos), 1)) if q is None else q,
                         sc=np.ones_like(pos) if sc is None else sc))

    for placed in kit:
        sp = placed.part
        pos = AXIS + rotation.apply(placed.at) + (lift if placed.lift else np.zeros((1, 3)))
        color = red if placed.name == "anchor" else sp.color
        emit(placed.name, sp.verts, sp.tris, color, sp.mat_preset, sp.smooth, pos)
        if re.fullmatch(r"(selected|rest)_plate_\d+", placed.name):
            twins.append(box_twin(placed.name, sp.verts, pos, rotation, sp.color))
        elif placed.name.startswith("selector_"):
            pin_parts.append((sp.verts, placed.at))
    pin_local = np.vstack([v + at for v, at in pin_parts])
    pin_center = np.asarray(pin_parts[0][1]) * [1, 1, 0] + [0, 0, pin_z]
    twins.append(box_twin("selector_pin", pin_local - pin_center, AXIS + rotation.apply(pin_center) + lift,
                          rotation, by_name["selector_pin"]["color"]))

    # Crown stubs that carry the two arm-axle links on the housing's top band.
    ident = np.array([0, 0, 0, 1.0])
    for link in ("axle_link", "axle_link.001"):
        w = world(by_name[link])
        s = np.sign(w[:, 0].mean())
        x0, x1 = sorted((s * .12, s * (np.abs(w[:, 0]).max() + .012)))
        y0 = w[:, 1].min()
        z0, z1 = w[:, 2].min(), w[:, 2].max()
        size = (x1 - x0, .07, z1 - z0)
        v, t = block(size, .004)
        emit("crown_stub", v, t, COAT, MAT_FRAME, False, [[(x0 + x1) / 2, y0 + .03, (z0 + z1) / 2]],
             q=ident[None], sc=None)

    # Stack cable from the old pulley axle to the load socket, re-aimed every frame.
    socket = next(r for r in rows if r["name"] == "load_socket")
    bottom = socket["pos"] + [0, 0, socket["verts"][:, 2].max()]
    span = cable_top - bottom
    length = np.linalg.norm(span, axis=1)
    aim = np.array([Rotation.align_vectors([d], [[0, 0, 1]])[0].as_quat() for d in span])
    v, t = cylinder(.0048, 1.0, 2, 8)
    emit("stack_cable", v, t, by_name["cable"]["color"], MAT_RUBBER, True, bottom + span / 2, q=aim,
         sc=np.column_stack([np.ones(n), np.ones(n), length]))
    return rows, twins, lift


def apply(view: Path):
    data = view / "data"
    manifest = json.loads((data / "wgm_manifest.json").read_text())
    stock = (data / "parts.bin").read_bytes()
    magic, count = struct.unpack_from("<4sI", stock)
    indices = {p: i for i, p in enumerate(catalog_records(stock))}
    extra, writes = [], {}
    for key, side in WINDOW_SIDE.items():
        path = data / f"{key}.json"
        raw = json.loads(path.read_text())
        overlay = manifest["machineOverlays"][key]
        names = [o["name"] for o in raw["objects"]]
        if "selected_plate_0" in names:
            raise SystemExit(f"{key}: tower already rebuilt")
        old = {i for i, nm in enumerate(names) if OLD_TOWER.match(nm)}
        assert not old & {int(i) for i in [*overlay["targets"], *overlay.get("covered", {})]}, \
            f"{key}: an overlay batch still targets the old tower"
        rows, twins, lift = build(key, raw, side)

        keep = [i for i in range(len(names)) if i not in old]
        renum = {old_i: new_i for new_i, old_i in enumerate(keep)}
        raw["objects"] = [raw["objects"][i] for i in keep] + twins
        overlay["targets"] = {str(renum[int(i)]): nm for i, nm in overlay["targets"].items()}
        covered = {str(renum[int(i)]): nm for i, nm in overlay.get("covered", {}).items()}
        covered.update({str(len(keep) + j): t["name"] for j, t in enumerate(twins)})
        overlay["covered"] = covered
        assert all(raw["objects"][int(i)]["name"] == nm for i, nm in {**overlay["targets"], **covered}.items())

        for row in rows:
            packer = PartCatalogPacker()
            packer.add(row["verts"], row["tris"], row["smooth"])
            part = packer.build_bytes()[8:]
            if part not in indices:
                indices[part] = count + len(extra)
                extra.append(part)
            row["part_id"] = indices[part]
        blob, tris, _ = pack_clip(key, raw["acts"], rows)
        wgm = data / f"{key}.wgm"
        prev = wgm.read_bytes()
        prev_count = struct.unpack_from("<H", prev, 6)[0]
        off = 8 + 4 * len(raw["acts"])
        assert prev_count == overlay["count"] and prev[:6] == blob[:6] and prev[8:off] == blob[8:off]
        overlay["count"] = prev_count + len(rows)
        check(view, key, raw, rows, lift)
        writes[wgm] = prev[:6] + struct.pack("<H", prev_count + len(rows)) + prev[8:] + blob[off:]
        writes[path] = json.dumps(raw, separators=(",", ":")).encode()
        print(f"{key}: removed {len(old)} old tower objects, +{len(rows)} tower records ({tris} tris), "
              f"window toward {'+' if side > 0 else '-'}X, stroke {lift[:, 2].max() * 1000:.0f} mm")
    # Every check passed: only now touch the bundle.
    for target, payload in writes.items():
        target.write_bytes(payload)
    (data / "parts.bin").write_bytes(struct.pack("<4sI", magic, count + len(extra)) + stock[8:] + b"".join(extra))
    (data / "wgm_manifest.json").write_text(json.dumps(manifest, separators=(",", ":")))


def part_world(row, frame):
    i = min(frame, len(row["pos"]) - 1)
    q = row["quats"][min(i, len(row["quats"]) - 1)]
    return Rotation.from_quat(q).apply(row["verts"] * row["sc"][i]) + row["pos"][i]


def check(view, key, raw, rows, lift):
    """Stroke, body clearance and frame clearance of the new tower."""
    n = len(raw["acts"])
    by = {o["name"]: o for o in raw["objects"]}
    top = by["selected_plate_0"]
    rise = np.asarray(top["m"])[:, 14] - top["m"][0][14]
    pin = np.asarray(by["selector_pin"]["m"])[:, 14] - by["selector_pin"]["m"][0][14]
    assert rise.max() > .05 and np.allclose(rise, pin) and np.allclose(rise, lift[:, 2]), f"{key}: stack does not rise"
    assert len(by["rest_plate_0"]["m"]) == 1
    human = load_wgp2_human_frames(view / "human_v5" / f"{key}.bin")
    assert human is not None and len(human) == n
    tower = [r for r in rows if r["name"] not in ("crown_stub", "stack_cable")]
    lo = np.min([part_world(r, f).min(0) for r in tower for f in (0, n - 1)], axis=0)
    hi = np.max([part_world(r, f).max(0) for r in tower for f in (0, n - 1)], axis=0)
    inside = np.all((human >= lo - .01) & (human <= hi + .01), axis=2)
    assert not inside.any(), f"{key}: body enters the tower envelope"
    # The rider's foot plates, peg arms and the seat column must stay outside the housing.
    boxes = [(w.min(0) + .001, w.max(0) - .001) for w in (part_world(r, 0) for r in tower)]
    for name in ("foot_plate_low", "foot_plate_low.001", "peg_arm_low", "peg_arm_low.001", "foot_plate_high",
                 "foot_plate_high.001", "column", "pad_post", "chest_pad"):
        if name in by:
            w = world(by[name])
            assert not any(np.all((w > a) & (w < b), axis=1).any() for a, b in boxes), \
                f"{key}: {name} runs into the tower housing"
    window = max(r["pos"][:, 2].max() for r in rows if r["name"] == "load_socket")
    assert window + .03 < HEIGHT - .172, f"{key}: top plate rises above the window"
    print(f"  {key}: tower x {lo[0]:+.3f}..{hi[0]:+.3f} y {lo[1]:+.3f}..{hi[1]:+.3f} z ..{hi[2]:.3f}, "
          f"body clear, stroke {rise.max() * 1000:.0f} mm")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("view", type=Path)
    apply(parser.parse_args().view)
