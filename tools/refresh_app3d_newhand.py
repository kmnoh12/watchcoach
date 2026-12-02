"""Turn the old-hand V5 bundle into the phone's new-hand bundle (plus the left-wrist watch).

  python3 tools/refresh_app3d_newhand.py

The PC catalog and the clip tools (build_app3d_v5.py, update_app3d_v5_clips.py) still work on the
old 893-vertex hand. They write the old-hand master bundle in work/viewer3d-oldhand. This script
converts that master with tools/build_v5_hand_viewer_copy.py, adds human_v5/watch.json, checks the
grip report and only then replaces phone/src/main/assets/viewer3d. Both folders are regenerable and gitignored.
"""
import argparse
import json
from pathlib import Path
import platform
import shutil
import subprocess
import sys

REPO = Path(__file__).resolve().parents[1]
BLENDER = {
    "Darwin": "/Applications/Blender.app/Contents/MacOS/Blender",
    "Windows": r"C:\Program Files\Blender Foundation\Blender 5.2\blender.exe",
}.get(platform.system(), "blender")


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--oldhand", type=Path, default=REPO / "work/viewer3d-oldhand")
    parser.add_argument("--output", type=Path, default=REPO / "phone/src/main/assets/viewer3d")
    parser.add_argument("--blender", default=BLENDER)
    parser.add_argument("--workers", type=int, default=4)
    args = parser.parse_args()
    old = args.oldhand
    assert (old / "human_v5/base.json").exists(), f"old-hand master missing: {old}"
    assert json.loads((old / "human_v5/base.json").read_text())["vertices"] == 893, "master is not the old-hand bundle"
    stage = args.output.with_name("viewer3d-newhand-building")
    if stage.exists():
        shutil.rmtree(stage)
    subprocess.run([sys.executable, str(REPO / "tools/build_v5_hand_viewer_copy.py"), str(old), str(stage),
                    "--blender", args.blender, "--workers", str(args.workers)], check=True)
    watch = REPO / "tools/viewer3d/watch_v5.json"
    if watch.exists():
        shutil.copyfile(watch, stage / "human_v5/watch.json")
    # The hand converter copies the old viewer. Install the current renderer and rebuild
    # the shared machine catalogue against the final hand-adjusted grips before replacing anything.
    shutil.copyfile(REPO / "tools/viewer3d/index.html", stage / "index.html")
    shutil.copyfile(REPO / "tools/viewer3d/camera_views.json", stage / "camera_views.json")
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
    fit = json.loads((stage / "hand_fit_report.json").read_text())
    worst = min((min(p[0] for p in g["pad_mm"].values()), key, side)
                for key, row in fit.items() for side, g in row["grips"].items())
    report = json.loads((old / "v5_bundle_report.json").read_text())
    manifest = json.loads((stage / "human_v5/manifest.json").read_text())
    manifest["revision"] = report["revision"] + "+newhand"
    (stage / "human_v5/manifest.json").write_text(json.dumps(manifest, ensure_ascii=False, separators=(",", ":")))
    report.update(
        hand="V5 new hand (promo/models/fix_v5_hands.py), converted by tools/build_v5_hand_viewer_copy.py",
        vertices=json.loads((stage / "human_v5/base.json").read_text())["vertices"],
        worst_finger_gap_mm=dict(gap=worst[0], clip=worst[1], side=worst[2]),
        watch=watch.exists(),
        bytes=sum(p.stat().st_size for p in stage.rglob("*") if p.is_file()),
    )
    (stage / "v5_bundle_report.json").write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n")
    if worst[0] < -1:
        print(f"WARNING: fingers cut {-worst[0]:.1f} mm into {worst[1]} ({worst[2]}); fix that motion in the catalog")
    # The stats figure finds its muscle faces by position on this body; refuse to replace the phone bundle if they no longer fit.
    shutil.copyfile(REPO / "tools/viewer3d/human_stats.html", stage / "human_stats.html")
    subprocess.run([sys.executable, str(REPO / "tools/check_stats_faces.py"), str(stage)], check=True)
    shutil.rmtree(args.output)
    stage.rename(args.output)
    print(json.dumps({k: v for k, v in report.items() if k != "rows"}, ensure_ascii=False))


if __name__ == "__main__":
    main()
