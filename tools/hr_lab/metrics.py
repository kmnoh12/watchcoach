"""Evaluation metrics & slice analysis for causal 25 Hz wrist PPG HR estimation.

Implements every metric required for the WatchCoach HR feasibility study:
- MAE (bpm), median AE (bpm) on predicted windows
- Within 5 bpm & Within 10 bpm rates (both among predicted windows and over all windows)
- Unknown ('모름') abstain rate
- Cadence-lock rate: estimated HR within +/-5 bpm of {0.5x, 1x, 2x} dominant ACC
  cadence while differing from ground-truth HR by > 10 bpm
- Dedicated slice evaluations:
  1. True HR near cadence harmonic (|HR_true - k*cadence| <= 5 bpm, moving)
  2. True HR > cadence + 20 bpm (incline-walk scenario, moving with cadence >= 60 bpm)
  3. Cold start (first 20 s of session or first 20 s of an activity block)
  4. Rapid HR rise (true HR rose >= 12 bpm over preceding 16 s)
"""

from __future__ import annotations

from dataclasses import dataclass
from typing import Dict, List, Optional, Sequence
import numpy as np

from .algorithms import is_near_cadence_harmonic


@dataclass
class WindowEvalRow:
    dataset: str
    subject: str
    record_id: str
    activity: str
    t_end: float
    hr_true: float
    cadence_bpm: float  # dominant ACC freq (bpm), NaN if stationary
    acc_rms: float
    is_cold_start: bool
    is_rapid_rise: bool
    preds: Dict[str, float]  # method_name -> hr_bpm (or NaN for '모름')


def is_cadence_locked(hr_pred: float, hr_true: float, cadence_bpm: float, acc_rms: float, min_rms: float = 0.04) -> bool:
    """True iff pred is finite, within 5 bpm of 0.5x/1x/2x cadence, AND |pred - true| > 10 bpm."""
    if not (np.isfinite(hr_pred) and np.isfinite(hr_true) and np.isfinite(cadence_bpm)):
        return False
    if acc_rms < min_rms:
        return False
    if abs(hr_pred - hr_true) <= 10.0:
        return False
    return is_near_cadence_harmonic(hr_pred, cadence_bpm, tol_bpm=5.0)


def compute_metrics(rows: Sequence[WindowEvalRow], method: str) -> Dict[str, float]:
    """Aggregate all core metrics for `method` over `rows`."""
    n_total = len(rows)
    if n_total == 0:
        return {
            "n_windows": 0,
            "n_pred": 0,
            "unknown_pct": float("nan"),
            "mae_bpm": float("nan"),
            "medae_bpm": float("nan"),
            "within5_pred_pct": float("nan"),
            "within10_pred_pct": float("nan"),
            "within5_all_pct": float("nan"),
            "within10_all_pct": float("nan"),
            "cadence_lock_all_pct": float("nan"),
            "cadence_lock_pred_pct": float("nan"),
            "cadence_lock_moving_pct": float("nan"),
            "n_moving": 0,
        }

    abs_errs: List[float] = []
    n_unknown = 0
    n_lock = 0
    n_moving = 0
    n_lock_moving = 0

    for r in rows:
        pred = r.preds.get(method, float("nan"))
        moving = np.isfinite(r.cadence_bpm) and r.acc_rms >= 0.04
        if moving:
            n_moving += 1
        if not np.isfinite(pred):
            n_unknown += 1
            continue
        err = abs(pred - r.hr_true)
        abs_errs.append(err)
        locked = is_cadence_locked(pred, r.hr_true, r.cadence_bpm, r.acc_rms)
        if locked:
            n_lock += 1
            if moving:
                n_lock_moving += 1

    n_pred = len(abs_errs)
    arr = np.asarray(abs_errs, dtype=np.float64) if n_pred > 0 else np.array([], dtype=np.float64)
    mae = float(np.mean(arr)) if n_pred > 0 else float("nan")
    medae = float(np.median(arr)) if n_pred > 0 else float("nan")
    w5_pred = float(100.0 * np.mean(arr <= 5.0)) if n_pred > 0 else float("nan")
    w10_pred = float(100.0 * np.mean(arr <= 10.0)) if n_pred > 0 else float("nan")
    w5_all = float(100.0 * np.sum(arr <= 5.0) / n_total)
    w10_all = float(100.0 * np.sum(arr <= 10.0) / n_total)

    return {
        "n_windows": int(n_total),
        "n_pred": int(n_pred),
        "unknown_pct": float(100.0 * n_unknown / n_total),
        "mae_bpm": mae,
        "medae_bpm": medae,
        "within5_pred_pct": w5_pred,
        "within10_pred_pct": w10_pred,
        "within5_all_pct": w5_all,
        "within10_all_pct": w10_all,
        "cadence_lock_all_pct": float(100.0 * n_lock / n_total),
        "cadence_lock_pred_pct": float(100.0 * n_lock / n_pred) if n_pred > 0 else float("nan"),
        "cadence_lock_moving_pct": float(100.0 * n_lock_moving / n_moving) if n_moving > 0 else float("nan"),
        "n_moving": int(n_moving),
    }


def filter_slices(rows: Sequence[WindowEvalRow]) -> Dict[str, List[WindowEvalRow]]:
    """Return the key diagnostic slices requested by the study protocol."""
    slices: Dict[str, List[WindowEvalRow]] = {
        "all": list(rows),
        "moving": [],
        "hr_near_cadence": [],
        "hr_above_cadence_20": [],
        "cold_start": [],
        "rapid_rise": [],
    }
    for r in rows:
        moving = np.isfinite(r.cadence_bpm) and r.acc_rms >= 0.04
        if moving:
            slices["moving"].append(r)
            if is_near_cadence_harmonic(r.hr_true, r.cadence_bpm, tol_bpm=5.0):
                slices["hr_near_cadence"].append(r)
            if r.cadence_bpm >= 60.0 and (r.hr_true - r.cadence_bpm) >= 20.0:
                slices["hr_above_cadence_20"].append(r)
        if r.is_cold_start:
            slices["cold_start"].append(r)
        if r.is_rapid_rise:
            slices["rapid_rise"].append(r)
    return slices
