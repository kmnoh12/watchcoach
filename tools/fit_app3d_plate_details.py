"""Premium detail pass on the plate-loaded machines (after fit_app3d_unify_finish.py).

  python3 tools/fit_app3d_plate_details.py <viewer3d stage>            # add details, then check
  python3 tools/fit_app3d_plate_details.py <viewer3d stage> --check    # check only
  python3 tools/fit_app3d_plate_details.py <viewer3d stage> --smith    # the Smith machines (item 4): the same
      generic details plus Smith hardware (see smith_details), bar-sleeve end caps instead of acorn nuts

The same hardware the pin machines got (fit_app3d_pin_details.py, whose rules and clearance tests this
reuses): moulded end caps on open tube ends, acorn nuts on free axle and horn ends, hex bolts on the
rubber feet, welded gussets where uprights stand on base rails, range-of-motion dials on pivot hubs,
rubber flanges on free grip ends and weld bosses under pop pins. Plate machines carry the kit cushions
already, so the pin pass's welt/backer rule finds nothing here; there is no tower, so no placard.

Additive only: every detail is a new WGM2 record appended to the machine's overlay and riding on its
host part's track, so mechanisms, motion, loaded plates, hands and cameras stay as they are. Every
candidate is rejected unless it stays clear of the posed body (all frames) and of every part moving
relative to it. Counted in the overlay as `plateDetails` (check_app3d_kit_plate_machines.py skips them).
Untouched: the lateral raise machines and machine fly (intended designs), every pin machine.
"""
from __future__ import annotations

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

import fit_app3d_pin_details as pin  # noqa: E402
from app3d_tower_kit import record_spans  # noqa: E402
from part_catalog import _merge_meshes, make_revolved_profile  # noqa: E402
from part_registry import MAT_ACCENT, MAT_CHROME, MAT_FRAME, MAT_RUBBER  # noqa: E402
from pin_detail_parts import hex_bolt, pop_knob, round_cap  # noqa: E402
from selector_tower import CHARCOAL, COAT, RUBBER, STEEL, YELLOW, block  # noqa: E402
from fit_app3d_kit_plate_machines import FILL, TARGETS  # noqa: E402
from upgrade_app3d_adjust_bench import catalog_records  # noqa: E402
from upgrade_app3d_machines import PartCatalogPacker, pack_clip  # noqa: E402

# The landmine stations are a bare pivot and sleeve (the one axle nut found moved the single-arm camera).
PLATE = tuple(k for k in TARGETS + FILL if not k.startswith("smith_") and k not in ("landmine_press", "landmine_shoulder_press", "single_arm_landmine_press"))
SMITH = tuple(k for k in TARGETS + FILL if k.startswith("smith_"))
# Detail kinds left off a machine (the viewer's opening camera must not move; see pin.DROP).
DROP: dict[str, set] = {"shrug_machine": {"grip_flange"}, "lever_pulldown~m=plate_single": {"grip_flange"}}


# ---------------------------------------------------------------------------
# Smith machines (item 4): carriage, hooks, safeties, J-hooks and bar collars
# ---------------------------------------------------------------------------
# Real Smith machines (docs/research/equipment_refs_202612/DEVIATIONS.md, smith_shoulder_press: hook slots
# along the uprights) carry: linear-bearing end caps and cap screws on the carriages, a hook arm with an
# upturned tip that rotates into rack teeth, safety stops with a rubber bumper and a pop-pin handle,
# J-hooks on the rear uprights and a collar where the loading sleeve leaves the carriage. Each part below
# is added only where the clip does not model it yet, rides its host record's track and passes the same
# body / moving-part clearance as every other detail. Rings round a rail or the bar are checked with that
# rail or bar left out (they surround it by design) and with an explicit radial gap instead.

def _base(name):
    return re.sub(r"(\.\d+)$", "", name)


def _ring(r_in, r_out, h, seg=24):
    """Flat annulus z 0..h (open bore), lightly chamfered outer edge."""
    k = min(.0015, h * .25)
    prof = [(r_in, 0), (r_out, 0), (r_out, h - k), (r_out - k, h), (r_in, h), (r_in, 0)]
    return make_revolved_profile(prof, seg, 2, cap_bottom=False, cap_top=False)


def _named(m):
    """{base name: [(json bbox lo, hi, host Part)]} matching each JSON object to its drawn record."""
    out = {}
    for o in m.raw["objects"]:
        if not o.get("verts"):
            continue
        mm = np.asarray(o["m"][0]).reshape(4, 4)
        v = np.asarray(o["verts"]).reshape(-1, 3) @ mm[:3, :3] + mm[3, :3]
        lo, hi = v.min(0), v.max(0)
        c, e = (lo + hi) / 2, hi - lo
        best, err = None, .02
        for p in m.parts:
            if not p.ok:
                continue
            w = p.w0
            d = max(np.abs((w.min(0) + w.max(0)) / 2 - c).max(), np.abs(np.ptp(w, 0) - e).max() / 2)
            if d < err and p.moving == (len(o["m"]) > 1 and np.ptp(np.asarray(o["m"])[:, 12:15], 0).max() > 2e-4):
                best, err = p, d
        out.setdefault(_base(o["name"]), []).append((lo, hi, best))
    return out


def _pick(named, *patterns):
    return [x for k, v in named.items() for x in v if any(re.fullmatch(p, k) for p in patterns)]


def _world_detail(name, mesh, host, at_w, rot_w, color, mat, smooth=True):
    """A detail given in world frame-0 coordinates, re-expressed in its host's local frame."""
    r0 = host.rot[0]
    at = r0.inv().apply(np.asarray(at_w, float) - host.pos[0])
    return pin.Detail(name, mesh, host, at, r0.inv() * rot_w, color, mat, smooth)


def _clear_without(m, d, skip, radial=None):
    """pin.Machine.clear with the parts in `skip` left out, then: no vertex inside any other solid part at
    frame 0 (box test) and, for rings, the bore keeps `radial` = (axis point, axis dir, min radius)."""
    keep = m.solid
    m.solid = [p for p in keep if p not in skip]
    try:
        if not m.clear(d):
            return False
    finally:
        m.solid = keep
    w = d.world(0)
    for p in m.solid:
        if p is d.host or p in skip:
            continue
        if p.inside(0, w, .0005).any():
            return False
    if radial is not None:
        a, u, rmin = radial
        for f in range(m.n) if d.host.moving else (0,):
            v = d.world(f) - a
            r = np.linalg.norm(v - np.outer(v @ u, u), axis=1)
            if r.min() < rmin:
                return False
    return True


def _axis_parts(m, point, axis, tol=.006):
    """Round records running along `axis` through `point` at frame 0 (rails, bar, sleeves)."""
    out = []
    for p in m.parts:
        w = p.w0
        c = (w.min(0) + w.max(0)) / 2
        off = c - point
        off -= axis * (off @ axis)
        e = np.ptp(w, 0)
        if np.linalg.norm(off) < tol and e[int(np.argmax(np.abs(axis)))] > 2 * np.sort(e)[1]:
            out.append(p)
    return out


def smith_details(m):
    named = _named(m)
    found = []
    Z = np.array([0., 0., 1.])
    rails = _pick(named, r"(guide|vertical)_rail(_[lr])?")
    carriages = _pick(named, r"bearing(_sleeve)?")
    arms = _pick(named, r"hook_arm")
    tips = _pick(named, r"hook_tip")
    stops = _pick(named, r"safety_stop(_[lr])?")
    bumpers = _pick(named, r"safety_bumper(_[lr])?")
    handles = _pick(named, r"(safety_handle|stop_pin)(_[lr])?")
    rears = _pick(named, r"rear_post(_[lr])?")
    posts = _pick(named, r"post")
    teeth = _pick(named, r"rack_tooth(_[lr])?(_\d+)?")
    flanges = _pick(named, r"sleeve_flange(_[lr])?")
    sleeves = _pick(named, r"(loading_)?sleeve")
    if not rails or not carriages:
        return found
    rail_xy = [((lo + hi) / 2)[:2] for lo, hi, _ in rails]
    rail_r = max(np.sort(hi - lo)[:2].max() / 2 for lo, hi, _ in rails)
    bore = rail_r * np.sqrt(2) + .0015

    def rail_at(c):
        return min(rail_xy, key=lambda xy: np.linalg.norm(xy - c[:2]))

    def near(items, c, dist=.12):
        return [x for x in items if np.linalg.norm(((x[0] + x[1]) / 2)[:2] - c[:2]) < dist]

    for lo, hi, host in carriages:
        if host is None:
            continue
        c = (lo + hi) / 2
        xy = rail_at(c)
        axis_pt = np.array([*xy, 0.])
        skip = _axis_parts(m, axis_pt, Z)
        half = (hi - lo) / 2
        # linear bearing end caps, top and bottom (narrower where rack teeth pass close to the rail)
        for side in (1, -1):
            at = np.array([*xy, hi[2] if side > 0 else lo[2]])
            rot = pin.frame(Z * side)
            for r_out in np.arange(min(half[:2]) - .004, bore + .0045, -.003):
                d = _world_detail("smith_bearing_cap", _ring(bore, r_out, .011), host, at - Z * side * .0005, rot,
                                  STEEL, MAT_CHROME)
                if _clear_without(m, d, skip, (axis_pt, Z, bore - .0005)):
                    found.append(d)
                    break
        # cap screws on the face away from the hook (or the user-facing face when there is no hook)
        arm = near(arms, c)
        hook_dir = np.sign(((arm[0][0] + arm[0][1]) / 2)[1] - c[1]) if arm else 0
        if not arm and posts:
            post = min(posts, key=lambda x: np.linalg.norm(((x[0] + x[1]) / 2)[:2] - c[:2]))
            hook_dir = np.sign(((post[0] + post[1]) / 2)[1] - c[1])
        face_dir = -hook_dir if hook_dir else -1
        n = np.array([0, face_dir, 0.])
        for dz in (half[2] - .03, -(half[2] - .03)):
            for dx in (-half[0] * .45, half[0] * .45):
                at = np.array([c[0] + dx, hi[1] if face_dir > 0 else lo[1], c[2] + dz])
                d = _world_detail("smith_carriage_bolt", hex_bolt(.013, .006, .011), host, at - n * .0004,
                                  pin.frame(n), STEEL, MAT_CHROME)
                if m.clear(d) and not m.occupied(d.world(0).mean(0)[None] + n * .004, host).any():
                    found.append(d)
        # hook: an arm toward the rack where the clip has none (with its rack teeth on the upright: all of
        # them clear or none), an upturned tip where the arm has none
        if not arm and posts and hook_dir:
            post = min(posts, key=lambda x: np.linalg.norm(((x[0] + x[1]) / 2)[:2] - c[:2]))
            plo, phi, post_host = post
            out_x = np.sign(c[0]) or 1
            post_face = plo[1] if hook_dir > 0 else phi[1]
            start = hi[1] if hook_dir > 0 else lo[1]
            hx = c[0] - out_x * .012       # inboard of the loaded plate
            for depth in (.05, .035, .02):
                tooth_face = post_face - hook_dir * depth
                length = abs(tooth_face - start) - .016
                if length < .05 or post_host is None:
                    continue
                at = np.array([hx, start + hook_dir * (length / 2 - .004), c[2] + half[2] * .25])
                ds = [_world_detail("smith_hook_arm", block((.034, length + .008, .028), .004), host, at,
                                    Rotation.identity(), COAT, MAT_FRAME)]
                zs = np.arange(.43, min(phi[2], 2.0), .165)
                ds += [_world_detail("smith_rack_tooth", block((.05, depth + .004, .026), .004), post_host,
                                     np.array([hx, post_face - hook_dir * depth / 2, z]), Rotation.identity(),
                                     CHARCOAL, MAT_FRAME) for z in zs]
                if all(m.clear(d) and not m.occupied(d.world(0), d.host, 0).any() for d in ds):
                    found.extend(ds)
                    arm = [(at - [.017, (length + .008) / 2, .014], at + [.017, (length + .008) / 2, .014], host)]
                    break
        if arm and not near(tips, c):
            alo, ahi, ahost = arm[0]
            ac = (alo + ahi) / 2
            end = ahi[1] if hook_dir > 0 else alo[1]
            wx = ahi[0] - alo[0]
            for tall in (.05, .036):
                at = np.array([ac[0], end - hook_dir * .015, ahi[2] - .006 + tall / 2])
                d = _world_detail("smith_hook_tip", block((wx, .03, tall), .004), host, at, Rotation.identity(),
                                  COAT, MAT_FRAME)
                if m.clear(d) and not m.occupied(d.world(0)[d.world(0)[:, 2] > ahi[2] + .002], host, 0).any():
                    found.append(d)
                    break
        # bar collar where the loading sleeve leaves the carriage
        if not near(flanges, c, .15):
            out_x = np.sign(c[0]) if abs(c[0]) > .05 else 1
            X = np.array([out_x, 0, 0.])
            sl = [s for s in sleeves if np.sign((s[0][0] + s[1][0]) / 2) == out_x and s[2] is not None]
            if sl:
                slo, shi, shost = sl[0]
                sr = np.sort(shi - slo)[:2].max() / 2
                face = hi[0] if out_x > 0 else lo[0]
                at = np.array([face + out_x * .003, (slo[1] + shi[1]) / 2, (slo[2] + shi[2]) / 2])
                bar_skip = _axis_parts(m, at, np.array([1., 0, 0]))
                d = _world_detail("smith_sleeve_collar", _ring(sr + .0005, sr + .011, .012), shost, at,
                                  pin.frame(X), STEEL, MAT_CHROME)
                if _clear_without(m, d, bar_skip):
                    found.append(d)

    # safety stops: a rubber bumper on top and a pop-pin handle on the outer face where the clip has none
    lowest = {}
    for lo, hi, host in carriages:
        if host is not None:
            xy = tuple(np.round(rail_at((lo + hi) / 2), 3))
            zs = [host.world(f)[:, 2].min() for f in range(m.n)]
            lowest[xy] = min(zs)
    if not stops:
        # Rails without stops (smith_shoulder_press): add a stop clamp 12 cm under the lowest carriage pass.
        for (lo, hi, rail) in rails:
            xy = np.array(rail_at((lo + hi) / 2))
            z_top = lowest.get(tuple(np.round(xy, 3)), None)
            if z_top is None or rail is None:
                continue
            axis_pt = np.array([*xy, 0.])
            skip = _axis_parts(m, axis_pt, Z)
            for z in np.arange(z_top - .12, .35, -.04):
                at = np.array([*xy, z - .04])
                d = _world_detail("smith_safety_stop", block((.10, .12, .08), .006), rail, at, Rotation.identity(),
                                  COAT, MAT_FRAME, smooth=False)
                if _clear_without(m, d, skip):
                    found.append(d)
                    stops.append((at - [.05, .06, .04], at + [.05, .06, .04], rail))
                    break
    for lo, hi, host in stops:
        if host is None:
            continue
        c = (lo + hi) / 2
        xy = rail_at(c)
        axis_pt = np.array([*xy, 0.])
        skip = _axis_parts(m, axis_pt, Z)
        if not near(bumpers, c):
            r_out = min((hi - lo)[:2]) / 2 - .006
            d = _world_detail("smith_safety_bumper", _ring(bore, r_out, .012), host, np.array([*xy, hi[2] - .0005]),
                              Rotation.identity(), RUBBER, MAT_RUBBER)
            if _clear_without(m, d, skip, (axis_pt, Z, bore - .0005)):
                found.append(d)
        if not near(handles, c, .16):
            out_x = np.sign(c[0]) or 1
            X = np.array([out_x, 0, 0.])
            at = np.array([hi[0] if out_x > 0 else lo[0], xy[1], c[2]])
            barrel, knob = pop_knob(.012, .03)
            for name, mesh, col, mat in (("smith_safety_pin_barrel", barrel, STEEL, MAT_CHROME),
                                         ("smith_safety_pin", knob, YELLOW, MAT_ACCENT)):
                d = _world_detail(name, mesh, host, at - X * .0005, pin.frame(X), col, mat)
                if m.clear(d):
                    found.append(d)

    # J-hooks on the rear uprights, facing the rails, at the rack height of a free barbell
    for lo, hi, host in rears:
        if host is None:
            continue
        c = (lo + hi) / 2
        xy = rail_at(c)
        toward = np.sign(xy[1] - c[1])
        if not toward:
            continue
        face = lo[1] if toward < 0 else hi[1]
        for zj in (1.30, 1.18, 1.42):
            if not lo[2] + .1 < zj < hi[2] - .1:
                continue
            parts = [
                ("smith_jhook_plate", block((.074, .014, .15), .004), [0, .007, 0], CHARCOAL, MAT_FRAME),
                ("smith_jhook_arm", block((.05, .085, .02), .004), [0, .056, -.045], COAT, MAT_FRAME),
                ("smith_jhook_lip", block((.05, .016, .05), .004), [0, .09, -.02], COAT, MAT_FRAME),
                ("smith_jhook_liner", block((.044, .068, .004), .0015), [0, .05, -.0335], RUBBER, MAT_RUBBER),
            ]
            ds = []
            for name, mesh, off, col, mat in parts:
                off = np.asarray(off, float)
                at = np.array([c[0] + off[0], face + toward * off[1], zj + off[2]])
                ds.append(_world_detail(name, mesh, host, at, Rotation.identity(), col, mat, smooth=False))
            if all(m.clear(d) for d in ds):
                found.extend(ds)
                break
    return found


def bar_end_caps(kept):
    """On a Smith bar an acorn nut on the sleeve end reads wrong: give moving sleeve ends a chrome end cap."""
    out = []
    for d in kept:
        if d.name == "axle_nut" and d.host.moving:
            r = np.sort(d.host.ext)[1] / 2
            out.append(pin.Detail("smith_sleeve_cap", round_cap(r, .006, .0012), d.host, d.at, d.rot, STEEL, MAT_CHROME))
        else:
            out.append(d)
    return out


def convert(view, keys):
    data = view / "data"
    manifest = json.loads((data / "wgm_manifest.json").read_text())
    stock = (data / "parts.bin").read_bytes()
    magic, count = struct.unpack_from("<4sI", stock)
    catalog = pin.decode_parts(stock)
    indices = {p: i for i, p in enumerate(catalog_records(stock))}
    extra, writes, total = [], {}, 0
    for key in keys:
        overlay = manifest["machineOverlays"][key]
        if overlay.get("plateDetails"):
            print(f"{key}: details already added")
            continue
        pin.DROP[key] = DROP.get(key, set())
        m, kept = pin.plan(view, key, catalog)
        if key in SMITH:
            kept = bar_end_caps(kept) + smith_details(m)
        rows = [d.row() for d in kept]
        if not rows:
            continue
        for r in rows:
            packer = PartCatalogPacker()
            packer.add(r["verts"], r["tris"], r["smooth"])
            part = packer.build_bytes()[8:]
            if part not in indices:
                indices[part] = count + len(extra)
                extra.append(part)
            r["part_id"] = indices[part]
        blob, tris, _ = pack_clip(key, m.raw["acts"], rows)
        off = 8 + 4 * m.n
        prev = m.blob
        assert len(record_spans(prev)) == overlay["count"] and prev[8:off] == blob[8:off], f"{key}: overlay out of step"
        writes[data / f"{key}.wgm"] = prev[:6] + struct.pack("<H", overlay["count"] + len(rows)) + prev[8:] + blob[off:]
        overlay["count"] += len(rows)
        overlay["plateDetails"] = len(rows)
        tally = {}
        for d in kept:
            tally[d.name] = tally.get(d.name, 0) + 1
        total += len(rows)
        print(f"{key}: +{len(rows)} detail records ({tris} tris) {tally}")
    for target, payload in writes.items():
        target.write_bytes(payload)
    (data / "parts.bin").write_bytes(struct.pack("<4sI", magic, count + len(extra)) + stock[8:] + b"".join(extra))
    (data / "wgm_manifest.json").write_text(json.dumps(manifest, separators=(",", ":")))
    print(f"plate details: {total} records on {len(writes)} machines, +{len(extra)} catalog parts")


def check(view, keys):
    """Each machine carries its details as the overlay's last records, clear of the body at every frame."""
    data = view / "data"
    manifest = json.loads((data / "wgm_manifest.json").read_text())
    catalog = pin.decode_parts((data / "parts.bin").read_bytes())
    bad = []
    for key in keys:
        overlay = manifest["machineOverlays"][key]
        n_det = overlay.get("plateDetails", 0)
        if not n_det:
            bad.append(f"{key}: no detail records")
            continue
        m = pin.Machine(view, key, catalog)
        assert len(m.parts) == overlay["count"], f"{key}: overlay count out of step"
        hits = 0
        for d in m.parts[-n_det:]:
            for hf, f in enumerate(m.hframe):
                if d.inside(f, m.human[hf], -.001).any() and d.ext.min() > .004:
                    hits += 1
                    break
        if hits:
            bad.append(f"{key}: {hits} detail record(s) touch the body")
    for line in bad:
        print("FAIL", line)
    if bad:
        raise SystemExit(f"plate detail check failed on {len(bad)} issue(s)")
    print(f"plate detail check: {len(keys)} machines carry their detail records, body clear")


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("view", type=Path)
    ap.add_argument("--check", action="store_true")
    ap.add_argument("--smith", action="store_true", help="the Smith machines instead of the other plate machines")
    ap.add_argument("--only", nargs="*")
    args = ap.parse_args()
    keys = [k for k in (SMITH if args.smith else PLATE) if not args.only or k in args.only]
    if not args.check:
        convert(args.view, keys)
    check(args.view, keys)


if __name__ == "__main__":
    main()
