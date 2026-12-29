"""Turn the old-hand V5 bundle into the phone's new-hand bundle (plus the left-wrist watch).

  python3 tools/refresh_app3d_newhand.py                       # redo only what changed (default)
  python3 tools/refresh_app3d_newhand.py --only hammer_curl ...  # reconvert just these exercises/clips
  python3 tools/refresh_app3d_newhand.py --full                 # everything from scratch (~30 min)

The PC catalog and the clip tools (build_app3d_v5.py, update_app3d_v5_clips.py) still work on the
old 893-vertex hand. They write the old-hand master bundle in work/viewer3d-oldhand. This script
converts that master with tools/build_v5_hand_viewer_copy.py, adds human_v5/watch.json, checks the
grip report and only then replaces phone/src/main/assets/viewer3d. Both folders are regenerable and gitignored.

Every refresh leaves a step record (work/viewer3d-refresh-record, see tools/app3d_refresh_cache.py).
The default run reconverts only the clips whose master files changed since the phone bundle was built
(v5_bundle_report.json "refresh_inputs"), replays every pipeline step whose inputs are byte-identical
and runs the rest for real, so the result is the same bundle a full refresh makes. It falls back to a
full refresh by itself when there is no record, the phone bundle no longer matches it, or a shared
input of the hand conversion changed (rig/hand model, master base mesh, converter code).
"""
import argparse
import json
from pathlib import Path
import platform
import shutil
import subprocess
import subprocess as sp
import sys
import tempfile
import time

from app3d_refresh_cache import (Disk, Runner, Store, clip_sigs, external_sig, hash_tree, json_format,
                                 load_record, save_record)

REPO = Path(__file__).resolve().parents[1]
BLENDER = {
    "Darwin": "/Applications/Blender.app/Contents/MacOS/Blender",
    "Windows": r"C:\Program Files\Blender Foundation\Blender 5.2\blender.exe",
}.get(platform.system(), "blender")
PHONE = REPO / "phone/src/main/assets/viewer3d"
RIG = REPO / "promo/cast/src_v5_rig.blend"


def conversion_inputs(old, ext_paths):
    """Shared inputs of the hand conversion: everything it read except the per-clip master files."""
    _, manifest_shared = clip_sigs(old)
    ext = {p: external_sig(p) for p in sorted(set(ext_paths) | {str(RIG.resolve())})}
    return dict(ext=ext, manifest=manifest_shared)


def shared_conversion_paths(old, ext):
    own = (str((old / "data").resolve()) + "/", str((old / "human_v5").resolve()) + "/")
    keep = []
    for p in ext:
        if p.startswith(own) and not p.endswith(("/base.json",)):
            continue  # per-clip master files and the master manifest: covered by clip_sigs
        keep.append(p)
    return keep


def resolve_only(old, names):
    models = json.loads((old / "exercise_models.json").read_text())
    ids = {c["id"] for c in json.loads((old / "human_v5/manifest.json").read_text())["clips"]}
    keys = set()
    for n in names:
        if n in ids:
            keys.add(n)
        elif n in models:
            keys |= set(models[n] if isinstance(models[n], list) else [models[n]])
        else:
            raise SystemExit(f"--only: {n} is neither an exercise in exercise_models.json nor a clip id")
    return keys


def merge_converted(store, tree, tmp, keys, old):
    """Put freshly converted clips (tmp, made with --clips) into the stage tree map."""
    for k in keys:
        for rel in (f"data/{k}.json", f"human_v5/{k}.bin"):
            tree[rel] = store.put((tmp / rel).read_bytes())
    new = {c["id"]: c for c in json.loads((tmp / "human_v5/manifest.json").read_text())["clips"]}
    obj, fmt, tail = json_format(store.get(tree["human_v5/manifest.json"]))
    existing = {c["id"]: c for c in obj["clips"]}
    existing.update(new)
    order = [c["id"] for c in json.loads((old / "human_v5/manifest.json").read_text())["clips"]]
    obj["clips"] = [existing[cid] for cid in order if cid in existing]
    tree["human_v5/manifest.json"] = store.put((json.dumps(obj, **fmt) + tail).encode())
    fit = json.loads((tmp / "hand_fit_report.json").read_text())
    obj, fmt, tail = json_format(store.get(tree["hand_fit_report.json"]))
    obj.update(fit)
    tree["hand_fit_report.json"] = store.put((json.dumps(obj, **fmt) + tail).encode())
    tree["exercise_models.json"] = store.put((old / "exercise_models.json").read_bytes())


# Copied from tools/viewer3d on every refresh; release.sh and the i18n generator also put them in the phone
# bundle directly, so a difference here does not mean the made clips are stale.
COPIED = {"index.html", "viewer_startup.js", "camera_views.json", "human_stats.html", "muscle_targets.json", "i18n.json"}


def made(tree):
    return {p: h for p, h in tree.items() if p not in COPIED and not p.startswith("cardio/")}


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--oldhand", type=Path, default=REPO / "work/viewer3d-oldhand")
    parser.add_argument("--output", type=Path, default=PHONE)
    parser.add_argument("--blender", default=BLENDER)
    parser.add_argument("--workers", type=int, default=4)
    parser.add_argument("--full", action="store_true", help="rebuild everything (also refreshes the step record)")
    parser.add_argument("--only", nargs="+", metavar="ID", help="reconvert only these exercises or clip ids")
    parser.add_argument("--changed", action="store_true", help="reconvert the clips whose master changed (default)")
    parser.add_argument("--record", type=Path, help="step record folder (default: work/viewer3d-refresh-record "
                                                     "for the phone bundle, <output>.refresh-record otherwise)")
    parser.add_argument("--strict", action="store_true", help="fail instead of falling back to a full refresh")
    args = parser.parse_args()
    started = time.time()
    old = args.oldhand.resolve()
    args.output = args.output.resolve()
    assert (old / "human_v5/base.json").exists(), f"old-hand master missing: {old}"
    assert json.loads((old / "human_v5/base.json").read_text())["vertices"] == 893, "master is not the old-hand bundle"
    stage = args.output.with_name("viewer3d-newhand-building")
    if stage.exists():
        shutil.rmtree(stage)
    root = args.record or (REPO / "work/viewer3d-refresh-record" if args.output == PHONE.resolve()
                           else args.output.with_name(args.output.name + ".refresh-record"))
    root.mkdir(parents=True, exist_ok=True)
    store = Store(root)
    sigs, _ = clip_sigs(old)
    keys = list(sigs)

    record, why = None, None
    added = set()
    if args.full:
        why = "--full"
    else:
        record = load_record(root)
        if record is None:
            why = "no step record yet"
        elif not args.output.exists() or made(hash_tree(args.output)) != made(record["final"]):
            why = "the phone bundle differs from the last recorded refresh"
        else:
            old_keys = set(record["conversion"]["clips"])
            added = set(keys) - old_keys
            removed = old_keys - set(keys)
            cur_inputs = conversion_inputs(old, record["conversion"]["inputs"]["ext"])
            if removed:
                why = "clips were removed in the master"
            elif added and args.only and not (added <= resolve_only(old, args.only)):
                why = "new clips in the master are outside --only"
            elif cur_inputs != record["conversion"]["inputs"]:
                if added and cur_inputs["ext"] == record["conversion"]["inputs"]["ext"]:
                    pass  # master manifest clip_ids changed only because new clips were added
                elif args.only:
                    # Only the named clips get the new converter; the record keeps the old inputs, so the next
                    # plain refresh still rebuilds everything.
                    print("[refresh] WARNING: a shared input of the hand conversion changed; --only reconverts just "
                          "the named clips with it (run a plain refresh later to rebuild the rest)", flush=True)
                else:
                    why = "a shared input of the hand conversion changed (rig, hand, base mesh or converter code)"
        if why:
            record = None
            if args.strict:
                raise SystemExit(f"incremental refresh impossible: {why}")
    if record is None:
        print(f"[refresh] full refresh: {why}", flush=True)
    disk = Disk(stage, store)  # the converter makes the stage folder itself
    if record is None:
        conv = Runner(stage, REPO, store, disk, {}, keys)
        reads = conv.traced([sys.executable, str(REPO / "tools/build_v5_hand_viewer_copy.py"), str(old), str(stage),
                             "--blender", args.blender, "--workers", str(args.workers)])
        conv.finish()
        conversion = dict(inputs=conversion_inputs(old, shared_conversion_paths(old, reads["ext"])), clips=sigs)
        dirty = set(keys)
    else:
        try:
            inputs = json.loads((args.output / "v5_bundle_report.json").read_text())["refresh_inputs"]["clips"]
        except (KeyError, ValueError):
            inputs = record["conversion"]["clips"]
        dirty = resolve_only(old, args.only) if args.only else ({k for k in keys if sigs[k] != inputs.get(k)} | added)
        stage.mkdir(parents=True)
        tree = dict(record["stage0"])
        if dirty:
            with tempfile.TemporaryDirectory() as tmp:
                tmp = Path(tmp) / "conv"
                sp.run([sys.executable, str(REPO / "tools/build_v5_hand_viewer_copy.py"), str(old), str(tmp),
                        "--blender", args.blender, "--workers", str(args.workers), "--clips", *sorted(dirty)],
                       check=True)
                merge_converted(store, tree, tmp, dirty, old)
        clips = dict(record["conversion"]["clips"])
        clips.update({k: sigs[k] for k in dirty})
        conv_inputs = dict(record["conversion"]["inputs"])
        if added:
            conv_inputs["manifest"] = conversion_inputs(old, record["conversion"]["inputs"]["ext"])["manifest"]
        conversion = dict(inputs=conv_inputs, clips=clips)
        disk.materialize(tree)
        print(f"[refresh] incremental: reconverted {len(dirty)} clip(s) {sorted(dirty)} "
              f"in {time.time() - started:.0f} s", flush=True)
    watch = REPO / "tools/viewer3d/watch_v5.json"
    if watch.exists():
        shutil.copyfile(watch, stage / "human_v5/watch.json")
    # The hand converter copies the old viewer. Install the current renderer and rebuild
    # the shared machine catalogue against the final hand-adjusted grips before replacing anything.
    shutil.copyfile(REPO / "tools/viewer3d/index.html", stage / "index.html")
    shutil.copyfile(REPO / "tools/viewer3d/viewer_startup.js", stage / "viewer_startup.js")
    shutil.copyfile(REPO / "tools/viewer3d/camera_views.json", stage / "camera_views.json")
    shutil.copytree(REPO / "tools/viewer3d/cardio", stage / "cardio", dirs_exist_ok=True)
    stage0 = disk.scan()
    runner = Runner(stage, REPO, store, disk, stage0, keys,
                    old_steps=record and record["steps"], old_stage0=record and record["stage0"], dirty=dirty)
    # Pipeline steps: `subprocess` is the runner from here on (runs a step, or replays it when its inputs are unchanged).
    subprocess = runner
    subprocess.run([sys.executable, str(REPO / "tools/retarget_app3d_cable_hands.py"), "--stage", str(stage)], check=True)
    subprocess.run([sys.executable, str(REPO / "tools/retarget_app3d_cable_paths.py"), str(stage)], check=True)
    subprocess.run([sys.executable, str(REPO / "tools/fit_app3d_belt_hip_levers.py"), str(stage)], check=True)
    subprocess.run([sys.executable, str(REPO / "tools/fit_app3d_chest_tbar.py"), str(stage)], check=True)
    subprocess.run([sys.executable, str(REPO / "tools/fit_app3d_pullover_shrug.py"), str(stage)], check=True)
    subprocess.run([sys.executable, str(REPO / "tools/fit_app3d_decline_flat_presses.py"), str(stage)], check=True)
    subprocess.run([sys.executable, str(REPO / "tools/fit_app3d_rotary_torso.py"), str(stage)], check=True)
    subprocess.run([sys.executable, str(REPO / "tools/fit_app3d_pendulum_pec.py"), str(stage)], check=True)
    subprocess.run([sys.executable, str(REPO / "tools/fit_app3d_smith_decline.py"), str(stage)], check=True)
    subprocess.run([sys.executable, str(REPO / "tools/fit_app3d_assist_stations.py"), str(stage)], check=True)
    subprocess.run([sys.executable, str(REPO / "tools/fit_app3d_gf.py"), str(stage)], check=True)
    subprocess.run([sys.executable, str(REPO / "tools/fit_app3d_gg.py"), str(stage)], check=True)
    subprocess.run([sys.executable, str(REPO / "tools/upgrade_app3d_machines.py"),
                    "--viewer-dir", str(stage), "--stage1", "--plates"], check=True)
    subprocess.run([sys.executable, str(REPO / "tools/upgrade_app3d_cable_towers.py"), str(stage)], check=True)
    subprocess.run([sys.executable, str(REPO / "tools/upgrade_app3d_adjust_bench.py"), str(stage)], check=True)
    subprocess.run([sys.executable, str(REPO / "tools/upgrade_app3d_bench_pads.py"), str(stage)], check=True)
    subprocess.run([sys.executable, str(REPO / "tools/upgrade_app3d_bench_pads.py"), str(stage), "--batch", "2"], check=True)
    subprocess.run([sys.executable, str(REPO / "tools/upgrade_app3d_bench_pads.py"), str(stage), "--batch", "3"], check=True)
    subprocess.run([sys.executable, str(REPO / "tools/upgrade_app3d_cable_towers.py"),
                    str(stage), "--batch-03"], check=True)
    subprocess.run([sys.executable, str(REPO / "tools/upgrade_app3d_cable_towers.py"),
                    str(stage), "--batch", "2"], check=True)
    # Accessory benches share clips with the cable stations: append after the towers.
    subprocess.run([sys.executable, str(REPO / "tools/upgrade_app3d_bench_pads.py"), str(stage), "--batch", "4"], check=True)
    subprocess.run([sys.executable, str(REPO / "tools/upgrade_app3d_pull_stations.py"), str(stage)], check=True)
    subprocess.run([sys.executable, str(REPO / "tools/upgrade_app3d_pull_pads.py"), str(stage)], check=True)
    subprocess.run([sys.executable, str(REPO / "tools/upgrade_app3d_row_pads.py"), str(stage)], check=True)
    subprocess.run([sys.executable, str(REPO / "tools/upgrade_app3d_rest_pull_stations.py"), str(stage)], check=True)
    subprocess.run([sys.executable, str(REPO / "tools/upgrade_app3d_upper_stations.py"), str(stage)], check=True)
    subprocess.run([sys.executable, str(REPO / "tools/upgrade_app3d_lower_towers.py"), str(stage)], check=True)
    subprocess.run([sys.executable, str(REPO / "tools/upgrade_app3d_lower_pads.py"), str(stage)], check=True)
    subprocess.run([sys.executable, str(REPO / "tools/upgrade_app3d_lower_press_pads.py"), str(stage)], check=True)
    subprocess.run([sys.executable, str(REPO / "tools/upgrade_app3d_lower_sled.py"), str(stage)], check=True)
    subprocess.run([sys.executable, str(REPO / "tools/upgrade_app3d_lower_iso.py"), str(stage)], check=True)
    subprocess.run([sys.executable, str(REPO / "tools/upgrade_app3d_press_stations.py"), str(stage)], check=True)
    subprocess.run([sys.executable, str(REPO / "tools/upgrade_app3d_chest_press_pads.py"), str(stage)], check=True)
    subprocess.run([sys.executable, str(REPO / "tools/upgrade_app3d_chest_press_rest.py"), str(stage)], check=True)
    subprocess.run([sys.executable, str(REPO / "tools/upgrade_app3d_arm_press_pads.py"), str(stage)], check=True)
    subprocess.run([sys.executable, str(REPO / "tools/upgrade_app3d_pull_tower_pads.py"), str(stage)], check=True)
    subprocess.run([sys.executable, str(REPO / "tools/upgrade_app3d_rest_pull_tower.py"), str(stage)], check=True)
    subprocess.run([sys.executable, str(REPO / "tools/upgrade_app3d_rest_pull_rack.py"), str(stage)], check=True)
    subprocess.run([sys.executable, str(REPO / "tools/upgrade_app3d_adjust_bench.py"), str(stage), "--smith"], check=True)
    subprocess.run([sys.executable, str(REPO / "tools/upgrade_app3d_bench_pads.py"), str(stage), "--batch", "5"], check=True)
    subprocess.run([sys.executable, str(REPO / "tools/upgrade_app3d_rest_smith.py"), str(stage)], check=True)
    subprocess.run([sys.executable, str(REPO / "tools/upgrade_app3d_rest_bars.py"), str(stage)], check=True)
    subprocess.run([sys.executable, str(REPO / "tools/upgrade_app3d_rest_bench.py"), str(stage)], check=True)
    subprocess.run([sys.executable, str(REPO / "tools/upgrade_app3d_adjust_bench_rest.py"), str(stage)], check=True)
    subprocess.run([sys.executable, str(REPO / "tools/upgrade_app3d_rest_bars.py"), str(stage), "--batch", "2"], check=True)
    subprocess.run([sys.executable, str(REPO / "tools/upgrade_app3d_adjust_bench_rest.py"), str(stage), "--fixed"], check=True)
    subprocess.run([sys.executable, str(REPO / "tools/upgrade_app3d_adjust_bench_rest.py"), str(stage), "--flat"], check=True)
    subprocess.run([sys.executable, str(REPO / "tools/upgrade_app3d_strength_access.py"), str(stage)], check=True)
    subprocess.run([sys.executable, str(REPO / "tools/upgrade_app3d_rest_cables.py"), str(stage)], check=True)
    subprocess.run([sys.executable, str(REPO / "tools/upgrade_app3d_rest_cables.py"),
                    str(stage), "--batch-03"], check=True)
    subprocess.run([sys.executable, str(REPO / "tools/upgrade_app3d_rest_bench.py"),
                    str(stage), "--handweights"], check=True)
    subprocess.run([sys.executable, str(REPO / "tools/upgrade_app3d_rest_bench.py"),
                    str(stage), "--handweights-02"], check=True)
    subprocess.run([sys.executable, str(REPO / "tools/upgrade_app3d_rest_bench.py"),
                    str(stage), "--handweights-03"], check=True)
    subprocess.run([sys.executable, str(REPO / "tools/upgrade_app3d_rest_bench.py"),
                    str(stage), "--special"], check=True)
    subprocess.run([sys.executable, str(REPO / "tools/upgrade_app3d_cable_rest.py"), str(stage)], check=True)
    subprocess.run([sys.executable, str(REPO / "tools/upgrade_app3d_pull_rest.py"), str(stage)], check=True)
    subprocess.run([sys.executable, str(REPO / "tools/upgrade_app3d_rest_mat.py"), str(stage)], check=True)
    subprocess.run([sys.executable, str(REPO / "tools/upgrade_app3d_rest_mat.py"),
                    str(stage), "--batch", "2"], check=True)
    subprocess.run([sys.executable, str(REPO / "tools/fit_app3d_floating_mounts.py"), str(stage)], check=True)
    subprocess.run([sys.executable, str(REPO / "tools/upgrade_app3d_press_rest.py"), str(stage)], check=True)
    subprocess.run([sys.executable, str(REPO / "tools/fit_app3d_lower_contacts.py"), str(stage)], check=True)
    subprocess.run([sys.executable, str(REPO / "tools/fit_app3d_lower_mounts.py"), str(stage)], check=True)
    subprocess.run([sys.executable, str(REPO / "tools/fit_app3d_upper_contacts.py"), str(stage)], check=True)
    subprocess.run([sys.executable, str(REPO / "tools/upgrade_app3d_arm_extension.py"), str(stage)], check=True)
    subprocess.run([sys.executable, str(REPO / "tools/fit_app3d_pulldowns.py"), "--viewer-dir", str(stage)], check=True)
    subprocess.run([sys.executable, str(REPO / "tools/check_app3d_pulldowns.py"), "--viewer-dir", str(stage)], check=True)
    subprocess.run([sys.executable, str(REPO / "tools/fit_app3d_gb.py"), "--viewer-dir", str(stage)], check=True)
    subprocess.run([sys.executable, str(REPO / "tools/check_app3d_gb.py"), "--viewer-dir", str(stage)], check=True)
    subprocess.run([sys.executable, str(REPO / "tools/fit_app3d_seated_row_tower.py"), str(stage)], check=True)
    subprocess.run([sys.executable, str(REPO / "tools/fit_app3d_ge.py"), "--viewer-dir", str(stage)], check=True)
    subprocess.run([sys.executable, str(REPO / "tools/check_app3d_ge.py"), "--viewer-dir", str(stage)], check=True)
    subprocess.run([sys.executable, str(REPO / "tools/fit_app3d_gc.py"), "--viewer-dir", str(stage)], check=True)
    subprocess.run([sys.executable, str(REPO / "tools/check_app3d_gc.py"), "--viewer-dir", str(stage)], check=True)
    subprocess.run([sys.executable, str(REPO / "tools/fit_app3d_ga.py"), "--viewer-dir", str(stage)], check=True)
    subprocess.run([sys.executable, str(REPO / "tools/check_app3d_ga.py"), "--viewer-dir", str(stage)], check=True)
    subprocess.run([sys.executable, str(REPO / "tools/fit_app3d_gd.py"), "--viewer-dir", str(stage)], check=True)
    subprocess.run([sys.executable, str(REPO / "tools/check_app3d_gd.py"), "--viewer-dir", str(stage)], check=True)
    subprocess.run([sys.executable, str(REPO / "tools/check_app3d_gg.py"), str(stage)], check=True)
    subprocess.run([sys.executable, str(REPO / "tools/check_app3d_gf.py"), str(stage)], check=True)
    subprocess.run([sys.executable, str(REPO / "tools/fit_app3d_pec_deck.py"), str(stage)], check=True)
    subprocess.run([sys.executable, str(REPO / "tools/fit_app3d_lateral_towers.py"), str(stage)], check=True)
    # Every pin machine (cable stations and standalone machines) gets the lat station's tower.
    subprocess.run([sys.executable, str(REPO / "tools/fit_app3d_kit_towers.py"), str(stage)], check=True)
    subprocess.run([sys.executable, str(REPO / "tools/check_app3d_kit_towers.py"), str(stage)], check=True)
    # Plate-loaded machines get the same finish (kit frame, chrome, lat cushions, printed plates).
    subprocess.run([sys.executable, str(REPO / "tools/fit_app3d_kit_plate_machines.py"), str(stage)], check=True)
    subprocess.run([sys.executable, str(REPO / "tools/check_app3d_kit_plate_machines.py"), str(stage)], check=True)
    # The pin machines' own frames, arms and pads get the kit finish (no flat gray JSON parts left).
    subprocess.run([sys.executable, str(REPO / "tools/fit_app3d_kit_finish.py"), str(stage)], check=True)
    # Cable stations get the premium detail parts (caps, bolts, gussets, pulley cheeks, pop-pin knobs, placards).
    subprocess.run([sys.executable, str(REPO / "tools/fit_app3d_cable_detail.py"), str(stage)], check=True)
    # Standalone pin machines get premium hardware details (caps, bolts, welts, dials, placard), additive only.
    subprocess.run([sys.executable, str(REPO / "tools/fit_app3d_pin_details.py"), str(stage)], check=True)
    # One palette everywhere: off-palette leftovers (lemon/mint pins, blue-gray and satin-silver tubes) in the
    # lat station's kit finish, stale tinted windows around kit towers deleted (header bytes only, no geometry).
    subprocess.run([sys.executable, str(REPO / "tools/fit_app3d_unify_finish.py"), str(stage)], check=True)
    # Plate-loaded machines get the pin machines' hardware details (caps, nuts, bolts, gussets, ROM dials), additive only.
    subprocess.run([sys.executable, str(REPO / "tools/fit_app3d_plate_details.py"), str(stage)], check=True)
    # Smith machines: generic details plus bearing caps, carriage bolts, hooks, safety bumpers/pins, J-hooks, collars.
    subprocess.run([sys.executable, str(REPO / "tools/fit_app3d_plate_details.py"), str(stage), "--smith"], check=True)
    # Contained clash fixes found by tools/sweep_app3d_clashes.py (Smith plates off the rails, hooks clear of the rack teeth).
    subprocess.run([sys.executable, str(REPO / "tools/fit_app3d_clash_fixes.py"), str(stage)], check=True)
    # Real-machine deviations (docs/research/equipment_refs_202612/DEVIATIONS.md): T-bar mid load horns, Viking
    # crosswise grips, the single-arm pin pulldown's second (left) weight tower, then the two-arm pin pulldowns' towers moved to the user's left like the HS-FPD.
    subprocess.run([sys.executable, str(REPO / "tools/fit_app3d_deviations_p1.py"), str(stage)], check=True)
    subprocess.run([sys.executable, str(REPO / "tools/fit_app3d_deviations_p2.py"), str(stage)], check=True)
    subprocess.run([sys.executable, str(REPO / "tools/fit_app3d_deviations_p3a.py"), str(stage)], check=True)
    subprocess.run([sys.executable, str(REPO / "tools/fit_app3d_deviations_p3b.py"), str(stage)], check=True)
    subprocess.run([sys.executable, str(REPO / "tools/fit_app3d_deviations_p3c.py"), str(stage)], check=True)
    subprocess.run([sys.executable, str(REPO / "tools/check_app3d_pec_deck.py"), str(stage),
                    "--write-hand-fit"], check=True)
    # Everything above works on the V5 body it was written for. The approved body V7 takes over here, on the finished motion.
    subprocess.run([sys.executable, str(REPO / "tools/convert_app3d_body_v7.py"), str(stage)], check=True)
    runner.finish()
    fit = json.loads((stage / "hand_fit_report.json").read_text())
    worst = min((min(p[0] for p in g["pad_mm"].values()), key, side)
                for key, row in fit.items() for side, g in row["grips"].items())
    report = json.loads((old / "v5_bundle_report.json").read_text())
    manifest = json.loads((stage / "human_v5/manifest.json").read_text())
    manifest["revision"] = report["revision"] + "+newhand"
    (stage / "human_v5/manifest.json").write_text(json.dumps(manifest, ensure_ascii=False, separators=(",", ":")))
    report.update(
        hand="V5 new hand (promo/models/fix_v5_hands.py), converted by tools/build_v5_hand_viewer_copy.py",
        body="V7 (tools/viewer3d/body_v7.json), converted by tools/convert_app3d_body_v7.py",
        vertices=json.loads((stage / "human_v5/base.json").read_text())["vertices"],
        worst_finger_gap_mm=dict(gap=worst[0], clip=worst[1], side=worst[2]),
        watch=watch.exists(),
        bytes=sum(p.stat().st_size for p in stage.rglob("*") if p.is_file()),
        refresh_inputs=dict(clips=conversion["clips"]),
    )
    (stage / "v5_bundle_report.json").write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n")
    if worst[0] < -1:
        print(f"WARNING: fingers cut {-worst[0]:.1f} mm into {worst[1]} ({worst[2]}); fix that motion in the catalog")
    # The stats figure finds its muscle faces by position on this body; refuse to replace the phone bundle if they no longer fit.
    shutil.copyfile(REPO / "tools/viewer3d/human_stats.html", stage / "human_stats.html")
    shutil.copyfile(REPO / "tools/viewer3d/muscle_targets.json", stage / "muscle_targets.json")
    shutil.copyfile(REPO / "tools/viewer3d/i18n.json", stage / "i18n.json")
    sp.run([sys.executable, str(REPO / "tools/check_stats_faces.py"), str(stage)], check=True)
    final = hash_tree(stage)
    # Swap folders so the phone bundle is never half written.
    previous = args.output.with_name(args.output.name + ".previous")
    if previous.exists():
        shutil.rmtree(previous)
    if args.output.exists():
        args.output.rename(previous)
    stage.rename(args.output)
    shutil.rmtree(previous, ignore_errors=True)
    removed = save_record(root, store, dict(stage0=stage0, conversion=conversion, steps=runner.steps, final=final))
    for note in runner.notes:
        print("[refresh]", note)
    print(f"[refresh] {'full' if record is None else 'incremental'}: {runner.real} steps run "
          f"({runner.real_seconds:.0f} s), {runner.replayed} replayed, total {time.time() - started:.0f} s; "
          f"record {root} ({removed} stale objects removed)", flush=True)
    print(json.dumps({k: v for k, v in report.items() if k != "rows"}, ensure_ascii=False))


if __name__ == "__main__":
    main()
