"""Runner for evaluating causal 25 Hz wrist PPG HR estimators on dev/test splits."""

from __future__ import annotations

import argparse
import json
import os
from typing import Dict, List, Sequence, Tuple
import numpy as np

from .algorithms import (
    AccCancelParams,
    WFPVParams,
    run_acc_cancel_tracker,
    run_simple_fft,
    run_wfpv_online,
)
from .cache_25hz import build_or_load_cache
from .loaders import StandardRecord
from .metrics import WindowEvalRow, compute_metrics, filter_slices


def evaluate_records(
    records: Sequence[StandardRecord],
    acc_params: AccCancelParams | None = None,
    wfpv_params: WFPVParams | None = None,
) -> Tuple[List[WindowEvalRow], Dict[str, float]]:
    """Run all three methods (+ any device HR present) on records and return per-window rows + latencies."""
    rows: List[WindowEvalRow] = []
    lat_sums = {"simple_fft": 0.0, "acc_cancel_track": 0.0, "wfpv_online": 0.0}
    lat_cnts = {"simple_fft": 0, "acc_cancel_track": 0, "wfpv_online": 0}

    for rec in records:
        out_a, ms_a = run_simple_fft(rec.ppg_25hz, rec.acc_25hz, rec.window_ends)
        out_b, ms_b = run_acc_cancel_tracker(rec.ppg_25hz, rec.acc_25hz, rec.window_ends, params=acc_params)
        out_c, ms_c = run_wfpv_online(rec.ppg_25hz, rec.acc_25hz, rec.window_ends, params=wfpv_params)

        n_w = len(rec.window_ends)
        lat_sums["simple_fft"] += ms_a * n_w
        lat_sums["acc_cancel_track"] += ms_b * n_w
        lat_sums["wfpv_online"] += ms_c * n_w
        for k in lat_cnts:
            lat_cnts[k] += n_w

        # Precompute cold_start (first 20s of record or first 20s of a new activity)
        # and rapid_rise (hr_true rose >= 12 bpm over preceding 16s = 8 windows of 2s step)
        act_start_t = rec.window_ends[0] / 25.0 if n_w > 0 else 0.0
        prev_act = None
        for i in range(n_w):
            hr_t = float(rec.hr_true[i])
            if not np.isfinite(hr_t) or hr_t < 35.0 or hr_t > 220.0:
                continue
            t_end = float(rec.window_ends[i] / 25.0)
            act = rec.activities[i]
            if act != prev_act:
                act_start_t = t_end - 8.0
                prev_act = act
            is_cold = (t_end - act_start_t) <= 22.0  # windows ending within first ~22s of start/activity

            # Look back ~16s (up to 8 windows ago, checking timestamp delta in [12, 20]s)
            is_rapid = False
            for j in range(max(0, i - 10), i):
                dt = t_end - float(rec.window_ends[j] / 25.0)
                if 12.0 <= dt <= 20.0 and np.isfinite(rec.hr_true[j]):
                    if (hr_t - float(rec.hr_true[j])) >= 12.0:
                        is_rapid = True
                        break

            preds: Dict[str, float] = {
                "simple_fft": out_a[i].hr_bpm,
                "acc_cancel_track": out_b[i].hr_bpm,
                "wfpv_online": out_c[i].hr_bpm,
            }
            for dev_name, dev_arr in rec.device_hr.items():
                if i < len(dev_arr):
                    preds[dev_name] = float(dev_arr[i])

            rows.append(
                WindowEvalRow(
                    dataset=rec.dataset,
                    subject=rec.subject,
                    record_id=rec.record_id,
                    activity=act,
                    t_end=t_end,
                    hr_true=hr_t,
                    cadence_bpm=out_a[i].cadence_bpm,
                    acc_rms=out_a[i].acc_rms,
                    is_cold_start=is_cold,
                    is_rapid_rise=is_rapid,
                    preds=preds,
                )
            )

    avg_lat = {k: (lat_sums[k] / max(1, lat_cnts[k])) for k in lat_sums}
    return rows, avg_lat


def print_summary(rows: Sequence[WindowEvalRow], methods: Sequence[str], title: str) -> None:
    print(f"\n=== {title} (n={len(rows)}) ===")
    header = f"{'Method':18s} | {'MAE':>6s} | {'MedAE':>6s} | {'<=5(p)':>7s} | {'<=10(p)':>7s} | {'<=10(a)':>7s} | {'Unk%':>6s} | {'Lock(a)':>7s} | {'Lock(m)':>7s}"
    print(header)
    print("-" * len(header))
    for m in methods:
        st = compute_metrics(rows, m)
        print(
            f"{m:18s} | {st['mae_bpm']:6.2f} | {st['medae_bpm']:6.2f} | "
            f"{st['within5_pred_pct']:6.1f}% | {st['within10_pred_pct']:6.1f}% | "
            f"{st['within10_all_pct']:6.1f}% | {st['unknown_pct']:5.1f}% | "
            f"{st['cadence_lock_all_pct']:6.2f}% | {st['cadence_lock_moving_pct']:6.2f}%"
        )


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--data-root", default="work/hr-ppg/datasets")
    parser.add_argument("--split", choices=["dev", "test", "all"], default="dev")
    parser.add_argument(
        "--datasets",
        nargs="+",
        default=["ieee_spc_2015", "physionet_wrist", "ppg_dalia", "galaxy_ppg"],
    )
    parser.add_argument("--cache-dir", default="work/hr-ppg/cache_25hz")
    parser.add_argument("--out-json", default="")
    args = parser.parse_args()

    recs = build_or_load_cache(
        data_root=args.data_root,
        cache_dir=args.cache_dir,
        datasets=args.datasets,
        force_rebuild=False,
    )

    if args.split != "all":
        recs = [r for r in recs if r.split == args.split]

    rows, avg_lat = evaluate_records(recs)
    methods = ["simple_fft", "acc_cancel_track", "wfpv_online"]
    # Also detect any device_hr keys present
    dev_methods = sorted({k for r in rows for k in r.preds.keys() if k not in methods})
    all_methods = methods + dev_methods

    print(f"Loaded {len(recs)} records ({args.split} split), {len(rows)} valid windows.")
    print("Avg runtime per 8s window (ms):", {k: round(v, 3) for k, v in avg_lat.items()})

    # Per-dataset summary (including device HR where available)
    ds_names = sorted(set(r.dataset for r in rows))
    for ds in ds_names:
        ds_rows = [r for r in rows if r.dataset == ds]
        ds_dev = sorted({k for r in ds_rows for k in r.preds.keys() if k not in methods})
        print_summary(ds_rows, methods + ds_dev, f"DATASET: {ds}")

    slices = filter_slices(rows)
    for sl_name, sl_rows in slices.items():
        if sl_rows:
            print_summary(sl_rows, methods, f"SLICE (ALL DATASETS): {sl_name}")

    # Per-activity breakdown
    acts = sorted(set(r.activity for r in rows))
    for act in acts:
        act_rows = [r for r in rows if r.activity == act]
        act_dev = sorted({k for r in act_rows for k in r.preds.keys() if k not in methods})
        print_summary(act_rows, methods + act_dev, f"ACTIVITY: {act}")

    if args.out_json:
        os.makedirs(os.path.dirname(args.out_json), exist_ok=True)
        # Also compute per-dataset slices (so device_hr is compared on the exact same slices)
        ds_slices = {}
        for ds in ds_names:
            ds_rows = [r for r in rows if r.dataset == ds]
            ds_m = methods + sorted({k for r in ds_rows for k in r.preds.keys() if k not in methods})
            ds_sl = filter_slices(ds_rows)
            ds_slices[ds] = {
                sl: {m: compute_metrics(sl_r, m) for m in ds_m}
                for sl, sl_r in ds_sl.items()
            }
        # Per-subject breakdown for transparency
        subj_stats = {}
        for ds in ds_names:
            ds_rows = [r for r in rows if r.dataset == ds]
            ds_m = methods + sorted({k for r in ds_rows for k in r.preds.keys() if k not in methods})
            subjs = sorted({r.subject for r in ds_rows})
            subj_stats[ds] = {
                s: {m: compute_metrics([r for r in ds_rows if r.subject == s], m) for m in ds_m}
                for s in subjs
            }

        out = {
            "split": args.split,
            "n_records": len(recs),
            "n_windows": len(rows),
            "avg_ms_per_window": avg_lat,
            "datasets": {
                ds: {
                    m: compute_metrics([r for r in rows if r.dataset == ds], m)
                    for m in methods + sorted({k for r in rows if r.dataset == ds for k in r.preds.keys() if k not in methods})
                }
                for ds in ds_names
            },
            "dataset_slices": ds_slices,
            "slices": {
                sl: {m: compute_metrics(sl_r, m) for m in methods}
                for sl, sl_r in slices.items()
            },
            "activities": {
                act: {
                    m: compute_metrics([r for r in rows if r.activity == act], m)
                    for m in methods + sorted({k for r in rows if r.activity == act for k in r.preds.keys() if k not in methods})
                }
                for act in acts
            },
            "subjects": subj_stats,
        }
        with open(args.out_json, "w") as f:
            json.dump(out, f, indent=2)


if __name__ == "__main__":
    main()
