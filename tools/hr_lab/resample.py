"""Anti-aliased resampling to 25 Hz (matching Samsung Health Sensor SDK PPG_CONTINUOUS & ACC)."""

from __future__ import annotations

from math import gcd
from typing import Tuple
import numpy as np
from scipy.signal import butter, sosfilt, sosfilt_zi, resample_poly


def resample_uniform_to_25hz(x: np.ndarray, fs_orig: float, target_fs: float = 25.0) -> np.ndarray:
    """Anti-aliased resampling of a uniform 1D or 2D (N, C) signal from fs_orig to target_fs (25 Hz).

    Uses polyphase resampling (with Kaiser anti-aliasing filter) when fs_orig is rational/integer,
    or causal low-pass + linear interpolation otherwise.
    """
    arr = np.asarray(x, dtype=np.float64)
    if abs(fs_orig - target_fs) < 1e-6:
        return arr.copy()

    # Exact integer ratio (e.g., 125->25, 64->25, 32->25, 256->25, 50->25, 100->25)
    up = int(round(target_fs * 100))
    down = int(round(fs_orig * 100))
    g = gcd(up, down)
    up //= g
    down //= g

    if max(up, down) <= 1024:
        return resample_poly(arr, up, down, axis=0, padtype="line")

    # Fallback: causal Butterworth low-pass below Nyquist of target_fs, then linear interp
    nyq = 0.5 * target_fs
    sos = butter(4, 0.85 * nyq, btype="lowpass", fs=fs_orig, output="sos")
    if arr.ndim == 1:
        zi = sosfilt_zi(sos) * arr[0]
        filt, _ = sosfilt(sos, arr, zi=zi)
        t_orig = np.arange(len(arr)) / fs_orig
        n_new = int(np.floor(t_orig[-1] * target_fs)) + 1
        t_new = np.arange(n_new) / target_fs
        return np.interp(t_new, t_orig, filt)

    filt = np.empty_like(arr)
    for c in range(arr.shape[1]):
        zi = sosfilt_zi(sos) * arr[0, c]
        filt[:, c], _ = sosfilt(sos, arr[:, c], zi=zi)
    t_orig = np.arange(len(arr)) / fs_orig
    n_new = int(np.floor(t_orig[-1] * target_fs)) + 1
    t_new = np.arange(n_new) / target_fs
    out = np.empty((n_new, arr.shape[1]), dtype=np.float64)
    for c in range(arr.shape[1]):
        out[:, c] = np.interp(t_new, t_orig, filt[:, c])
    return out


def resample_timestamps_to_25hz(
    timestamps_s: np.ndarray,
    values: np.ndarray,
    t_start: float,
    t_end: float,
    target_fs: float = 25.0,
) -> Tuple[np.ndarray, np.ndarray]:
    """Resample an irregularly-timestamped sensor stream onto a uniform 25 Hz grid [t_start, t_end].

    Deduplicates/sorts timestamps, applies anti-aliasing filter if native median rate > 30 Hz,
    and linearly interpolates onto uniform 25 Hz timestamps.
    """
    ts = np.asarray(timestamps_s, dtype=np.float64)
    vals = np.asarray(values, dtype=np.float64)
    order = np.argsort(ts)
    ts = ts[order]
    vals = vals[order]
    # Deduplicate monotonic timestamps
    keep = np.concatenate([[True], np.diff(ts) > 1e-9])
    ts = ts[keep]
    vals = vals[keep]

    n_out = int(np.floor((t_end - t_start) * target_fs)) + 1
    t_grid = t_start + np.arange(n_out, dtype=np.float64) / target_fs

    if len(ts) < 4:
        shape = (n_out,) if vals.ndim == 1 else (n_out, vals.shape[1])
        return t_grid, np.full(shape, np.nan, dtype=np.float64)

    dt_med = float(np.median(np.diff(ts)))
    fs_est = 1.0 / max(dt_med, 1e-6)
    if fs_est > target_fs * 1.15:
        # First interpolate onto uniform native grid, anti-alias filter, then interpolate to 25 Hz
        fs_hi = min(256.0, round(fs_est))
        n_hi = int(np.floor((t_end - t_start) * fs_hi)) + 1
        t_hi = t_start + np.arange(n_hi, dtype=np.float64) / fs_hi
        sos = butter(4, 0.42 * target_fs, btype="lowpass", fs=fs_hi, output="sos")
        if vals.ndim == 1:
            v_hi = np.interp(t_hi, ts, vals)
            zi = sosfilt_zi(sos) * v_hi[0]
            v_f, _ = sosfilt(sos, v_hi, zi=zi)
            return t_grid, np.interp(t_grid, t_hi, v_f)
        out = np.empty((n_out, vals.shape[1]), dtype=np.float64)
        for c in range(vals.shape[1]):
            v_hi = np.interp(t_hi, ts, vals[:, c])
            zi = sosfilt_zi(sos) * v_hi[0]
            v_f, _ = sosfilt(sos, v_hi, zi=zi)
            out[:, c] = np.interp(t_grid, t_hi, v_f)
        return t_grid, out

    if vals.ndim == 1:
        return t_grid, np.interp(t_grid, ts, vals)
    out = np.empty((n_out, vals.shape[1]), dtype=np.float64)
    for c in range(vals.shape[1]):
        out[:, c] = np.interp(t_grid, ts, vals[:, c])
    return t_grid, out
