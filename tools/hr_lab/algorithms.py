"""Causal, watch-feasible 25 Hz wrist PPG heart-rate estimators.

Three methods for controlled comparison (all strictly causal: only samples <= t_end
and past window states are used):
  (A) SimpleSpectralPeak (`simple_fft`):
      Ignores accelerometer; takes dominant bandpass PPG spectral peak.
  (B) AccCancelTracker (`acc_cancel_track`):
      Time-domain causal multi-axis ACC adaptive cancellation (3-axis + norm FIR
      ridge projection on causal window) + motion-aware spectral likelihood +
      causal forward Bayesian grid tracker with overlap-aware 'unknown' (NaN).
  (C) OnlineWFPVTracker (`wfpv_online`):
      Causal adaptation of Temko (2017, IEEE TBME) Wiener Filtering + Phase Vocoder
      (dual Wiener spectral attenuation using 3-axis ACC PSD + phase-vocoder
      frequency refinement) + causal forward Bayesian grid tracker with 'unknown'.

All methods operate on 25 Hz signals with causal sliding windows (default 8 s window,
2 s hop, matching PPG-DaLiA and IEEE SPC 2015 ground-truth evaluation grids).
"""

from __future__ import annotations

from dataclasses import dataclass
from typing import Dict, List, Optional, Tuple
import time
import numpy as np
from scipy.signal import butter, sosfilt, sosfilt_zi


HR_MIN_BPM = 40.0
HR_MAX_BPM = 200.0
HR_GRID = np.arange(HR_MIN_BPM, HR_MAX_BPM + 1.0, 1.0, dtype=np.float64)  # 161 states
N_STATES = len(HR_GRID)


@dataclass
class WindowOutput:
    t_end: float
    hr_bpm: float  # np.nan means '모름' (unknown / abstain)
    confidence: float
    cadence_bpm: float  # dominant ACC frequency in [35, 210] bpm, or np.nan if stationary
    acc_rms: float
    overlap_flag: bool


def causal_bandpass(x: np.ndarray, fs: float = 25.0, low_hz: float = 0.65, high_hz: float = 3.5, order: int = 4) -> np.ndarray:
    """Strictly causal IIR Butterworth bandpass filter (sosfilt, never filtfilt)."""
    sos = butter(order, [low_hz, high_hz], btype="bandpass", fs=fs, output="sos")
    x = np.asarray(x, dtype=np.float64)
    if x.ndim == 1:
        if len(x) == 0:
            return x.copy()
        zi = sosfilt_zi(sos) * x[0]
        y, _ = sosfilt(sos, x, zi=zi)
        return y
    out = np.empty_like(x, dtype=np.float64)
    for c in range(x.shape[1]):
        zi = sosfilt_zi(sos) * x[0, c]
        out[:, c], _ = sosfilt(sos, x[:, c], zi=zi)
    return out


def _parabolic_peak(mag: np.ndarray, idx: int) -> float:
    """Sub-bin parabolic interpolation around peak index."""
    if idx <= 0 or idx >= len(mag) - 1:
        return float(idx)
    y0, y1, y2 = mag[idx - 1], mag[idx], mag[idx + 1]
    denom = y0 - 2.0 * y1 + y2
    if abs(denom) < 1e-12:
        return float(idx)
    delta = 0.5 * (y0 - y2) / denom
    delta = float(np.clip(delta, -0.5, 0.5))
    return float(idx) + delta


def extract_acc_motion_info(
    acc_win: np.ndarray,
    fs: float = 25.0,
    nfft: int = 2048,
    stationary_rms_thresh: float = 0.04,
) -> Tuple[float, float, np.ndarray, np.ndarray, List[float]]:
    """Compute ACC RMS, dominant cadence BPM, summed ACC power spectrum, freq grid (BPM), and top peaks.

    acc_win: (W, 3) bandpass-filtered or detrended accelerometer window in g-units (or normalized).
    """
    # Detrend per axis
    a = acc_win - np.mean(acc_win, axis=0, keepdims=True)
    acc_rms = float(np.sqrt(np.mean(np.sum(a * a, axis=1))))

    win = np.hanning(len(a))[:, None]
    spec = np.fft.rfft(a * win, n=nfft, axis=0)
    psd = np.sum(np.abs(spec) ** 2, axis=1)
    freqs_bpm = np.fft.rfftfreq(nfft, d=1.0 / fs) * 60.0

    # Restrict to plausible cadence/motion range [35, 210] bpm
    mask = (freqs_bpm >= 35.0) & (freqs_bpm <= 210.0)
    idx_band = np.where(mask)[0]
    psd_band = psd[idx_band]
    total_band = float(np.sum(psd_band)) + 1e-12

    if acc_rms < stationary_rms_thresh or total_band <= 1e-11:
        return acc_rms, float("nan"), psd, freqs_bpm, []

    # Local peaks in ACC spectrum
    peaks: List[Tuple[float, float]] = []
    for k in range(1, len(psd_band) - 1):
        if psd_band[k] > psd_band[k - 1] and psd_band[k] >= psd_band[k + 1]:
            f_bpm = float(freqs_bpm[idx_band[k]])
            peaks.append((float(psd_band[k]), f_bpm))
    peaks.sort(reverse=True)

    # Keep peaks that hold at least 15% of dominant ACC peak power (up to 3)
    if not peaks:
        dom_idx = int(idx_band[int(np.argmax(psd_band))])
        dom_bpm = float(freqs_bpm[dom_idx])
        return acc_rms, dom_bpm, psd, freqs_bpm, [dom_bpm]

    top_pow = peaks[0][0]
    # Check periodicity: dominant peak concentration in +/- 4 bpm
    dom_bpm = peaks[0][1]
    near_dom = np.sum(psd_band[np.abs(freqs_bpm[idx_band] - dom_bpm) <= 4.0])
    periodicity = float(near_dom / total_band)

    strong_peaks = [p[1] for p in peaks if p[0] >= 0.20 * top_pow][:3]
    if periodicity < 0.12:
        # Broadband erratic motion, still return top peaks for cancellation, cadence is weaker
        return acc_rms, dom_bpm, psd, freqs_bpm, strong_peaks
    return acc_rms, dom_bpm, psd, freqs_bpm, strong_peaks


def is_near_cadence_harmonic(hr_bpm: float, cadence_bpm: float, tol_bpm: float = 5.0) -> bool:
    """Check whether hr_bpm is within tol_bpm of 0.5x, 1x, or 2x cadence_bpm."""
    if not np.isfinite(hr_bpm) or not np.isfinite(cadence_bpm) or cadence_bpm <= 0:
        return False
    for mult in (0.5, 1.0, 2.0):
        if abs(hr_bpm - mult * cadence_bpm) <= tol_bpm:
            return True
    return False


def _build_transition_matrix(sigma_bpm: float = 3.5, jump_weight: float = 0.02, jump_sigma: float = 18.0) -> np.ndarray:
    """Heavy-tailed physiological HR transition kernel between consecutive 2s windows.

    Allows smooth tracking (~3.5 bpm/2s) AND rapid HR rises (heavy Gaussian tail)
    so the tracker doesn't get permanently trapped during fast climbs or cold start.
    """
    diff = HR_GRID[:, None] - HR_GRID[None, :]  # (prev, curr)
    p_local = np.exp(-0.5 * (diff / sigma_bpm) ** 2)
    p_local /= np.sum(p_local, axis=1, keepdims=True)
    p_jump = np.exp(-0.5 * (diff / jump_sigma) ** 2)
    p_jump /= np.sum(p_jump, axis=1, keepdims=True)
    T = (1.0 - jump_weight) * p_local + jump_weight * p_jump
    T = np.maximum(T, 1e-12)
    T /= np.sum(T, axis=1, keepdims=True)
    return T


def _sample_spectrum_on_grid(spec_power: np.ndarray, freqs_bpm: np.ndarray) -> np.ndarray:
    """Interpolate a spectrum cleanly onto HR_GRID (40..200 bpm, 1 bpm steps)."""
    return np.interp(HR_GRID, freqs_bpm, spec_power)


def _causal_rls_or_ridge_cancel(
    ppg_win: np.ndarray,
    acc_win: np.ndarray,
    taps: int = 10,
    ridge: float = 1e-2,
) -> Tuple[np.ndarray, float]:
    """Causal multi-channel FIR motion cancellation on the current window.

    Uses 3-axis ACC + centered ACC vector magnitude (captures 2nd harmonic / rectified
    motion coupling) with strictly causal lags 0..taps-1.
    Returns (cleaned_ppg, motion_r2) where motion_r2 is fraction of PPG variance explained by ACC.
    """
    W = len(ppg_win)
    y = ppg_win - np.mean(ppg_win)
    y_var = float(np.dot(y, y))
    if y_var < 1e-12:
        return y.copy(), 0.0

    # 4 channels: ax, ay, az, |a| - mean(|a|)
    a = acc_win - np.mean(acc_win, axis=0, keepdims=True)
    amag = np.linalg.norm(a, axis=1, keepdims=True)
    amag = amag - np.mean(amag)
    # Normalize each channel by global window RMS so ridge regularization is scale-invariant
    scale = float(np.sqrt(np.mean(a * a))) + 1e-8
    feats = np.hstack([a / scale, amag / scale])  # (W, 4)

    # Build strictly causal Toeplitz design matrix X: row t uses feats[t - lag] for lag in 0..taps-1
    n_ch = feats.shape[1]
    X = np.zeros((W, n_ch * taps), dtype=np.float64)
    for lag in range(taps):
        if lag == 0:
            X[:, 0:n_ch] = feats
        else:
            X[lag:, lag * n_ch : (lag + 1) * n_ch] = feats[:-lag]

    # Solve regularized normal equations: (X^T X + lambda I) w = X^T y
    X = np.ascontiguousarray(X, dtype=np.float64)
    y_c = np.ascontiguousarray(y, dtype=np.float64)
    with np.errstate(all="ignore"):
        XtX = np.einsum("ij,ik->jk", X, X)
        Xty = np.einsum("ij,i->j", X, y_c)
    lam = ridge * (np.trace(XtX) / XtX.shape[0] + 1e-6)
    XtX[np.diag_indices_from(XtX)] += lam
    try:
        w = np.linalg.solve(XtX, Xty)
    except np.linalg.LinAlgError:
        w = np.linalg.lstsq(XtX, Xty, rcond=None)[0]

    with np.errstate(all="ignore"):
        motion_est = np.einsum("ij,j->i", X, w)
    cleaned = y - motion_est
    clean_var = float(np.dot(cleaned, cleaned))
    motion_r2 = float(np.clip(1.0 - clean_var / y_var, 0.0, 1.0))
    return cleaned, motion_r2


def _spectrum_snr(spec_grid: np.ndarray, peak_idx: int, half_bw: int = 4) -> float:
    """Fraction of spectral energy concentrated within +/- half_bw bpm of peak_idx."""
    total = float(np.sum(spec_grid)) + 1e-12
    lo = max(0, peak_idx - half_bw)
    hi = min(len(spec_grid), peak_idx + half_bw + 1)
    return float(np.sum(spec_grid[lo:hi]) / total)


def causal_preemphasis(x: np.ndarray, alpha: float = 0.85) -> np.ndarray:
    """Strictly causal 1st-order pre-emphasis filter y[n] = x[n] - alpha * x[n-1].

    Suppresses 1/f low-frequency baseline wander & AGC drift (40-55 bpm) without
    attenuating sharp cardiac pulses.
    """
    arr = np.asarray(x, dtype=np.float64)
    if len(arr) == 0:
        return arr.copy()
    out = np.empty_like(arr, dtype=np.float64)
    if arr.ndim == 1:
        out[0] = 0.0
        out[1:] = arr[1:] - alpha * arr[:-1]
        return out
    out[0, :] = 0.0
    out[1:, :] = arr[1:, :] - alpha * arr[:-1, :]
    return out


def _linear_detrend_1d(y: np.ndarray) -> np.ndarray:
    """Causal per-window linear detrend (removes residual DC + linear ramp inside the 8s window)."""
    n = len(y)
    if n < 2:
        return y - np.mean(y)
    t = np.arange(n, dtype=np.float64) - 0.5 * (n - 1)
    y0 = y - np.mean(y)
    denom = float(np.dot(t, t)) + 1e-12
    slope = float(np.dot(t, y0)) / denom
    return y0 - slope * t


def _acc_harmonic_penalty_curve(
    acc_peaks: List[float],
    acc_psd_grid: np.ndarray,
    acc_rms: float,
    notch_depth: float = 0.58,
    notch_sigma_bpm: float = 4.0,
    rms_ref: float = 0.12,
) -> np.ndarray:
    """Compute a soft attenuation curve in [1 - depth, 1] at ACC peaks & harmonics (including 3x)."""
    if acc_rms < 0.03 or not acc_peaks:
        return np.ones(N_STATES, dtype=np.float64)

    # Scale attenuation smoothly with motion strength
    motion_strength = float(np.clip((acc_rms - 0.03) / (rms_ref + 1e-6), 0.0, 1.0))
    eff_depth = notch_depth * motion_strength

    # Use amplitude spectrum (sqrt of PSD) so secondary ACC harmonics aren't squashed
    acc_amp = np.sqrt(np.maximum(acc_psd_grid, 0.0))
    acc_norm = acc_amp / (np.max(acc_amp) + 1e-12)
    mask = np.zeros(N_STATES, dtype=np.float64)
    dom = acc_peaks[0]
    harmonics = [
        (dom, 1.0),
        (2.0 * dom, 0.72),
        (0.5 * dom, 0.55),
        (3.0 * dom, 0.45),
    ]
    for p in acc_peaks[1:]:
        harmonics.append((p, 0.65))

    for center, weight in harmonics:
        if HR_MIN_BPM - 10 <= center <= HR_MAX_BPM + 10:
            g = weight * np.exp(-0.5 * ((HR_GRID - center) / notch_sigma_bpm) ** 2)
            mask = np.maximum(mask, g)

    combined = np.clip(np.maximum(mask, 0.85 * acc_norm), 0.0, 1.0)
    return 1.0 - eff_depth * combined


# ---------------------------------------------------------------------------
# Method (A): Simple Spectral Peak (ignores accelerometer)
# ---------------------------------------------------------------------------

def run_simple_fft(
    ppg_25hz: np.ndarray,
    acc_25hz: np.ndarray,
    window_ends: np.ndarray,
    fs: float = 25.0,
    window_sec: float = 8.0,
    min_snr: float = 0.08,
) -> Tuple[List[WindowOutput], float]:
    """(A) Motion-blind simple bandpass FFT peak estimator."""
    t0 = time.perf_counter()
    ppg_f = causal_bandpass(ppg_25hz, fs=fs)
    acc_f = causal_bandpass(acc_25hz, fs=fs)

    W = int(round(window_sec * fs))
    nfft = 2048
    hann = np.hanning(W)
    freqs_bpm = np.fft.rfftfreq(nfft, d=1.0 / fs) * 60.0
    band_mask = (freqs_bpm >= HR_MIN_BPM) & (freqs_bpm <= HR_MAX_BPM)
    band_idx = np.where(band_mask)[0]

    outputs: List[WindowOutput] = []
    for end_idx in window_ends:
        start_idx = end_idx - W
        if start_idx < 0 or end_idx > len(ppg_f):
            outputs.append(WindowOutput(end_idx / fs, float("nan"), 0.0, float("nan"), 0.0, False))
            continue

        p_win = ppg_f[start_idx:end_idx]
        a_win = acc_f[start_idx:end_idx]
        acc_rms, cadence_bpm, _, _, _ = extract_acc_motion_info(a_win, fs=fs, nfft=nfft)

        p_std = float(np.std(p_win))
        if p_std < 1e-8 or not np.all(np.isfinite(p_win)):
            outputs.append(WindowOutput(end_idx / fs, float("nan"), 0.0, cadence_bpm, acc_rms, False))
            continue

        spec = np.abs(np.fft.rfft((p_win - np.mean(p_win)) * hann, n=nfft)) ** 2
        band_pow = spec[band_idx]
        total_pow = float(np.sum(band_pow)) + 1e-12
        pk_local = int(np.argmax(band_pow))
        pk_global = int(band_idx[pk_local])
        pk_interp = _parabolic_peak(np.sqrt(spec), pk_global)
        hr_bpm = float(pk_interp * (fs / nfft) * 60.0)

        # SNR within +/- 4 bpm
        near = np.sum(band_pow[np.abs(freqs_bpm[band_idx] - hr_bpm) <= 4.0])
        snr = float(near / total_pow)
        overlap = is_near_cadence_harmonic(hr_bpm, cadence_bpm, tol_bpm=5.0)
        if snr < min_snr:
            hr_bpm = float("nan")
        outputs.append(WindowOutput(end_idx / fs, hr_bpm, snr, cadence_bpm, acc_rms, overlap))

    elapsed_ms = (time.perf_counter() - t0) * 1000.0
    ms_per_win = elapsed_ms / max(1, len(window_ends))
    return outputs, ms_per_win


# ---------------------------------------------------------------------------
# Method (B): Causal ACC Cancellation + Forward Bayesian Tracker
# ---------------------------------------------------------------------------

@dataclass
class AccCancelParams:
    preemph_alpha: float = 0.50
    taps: int = 12
    ridge: float = 0.04
    notch_depth: float = 0.62
    notch_sigma_bpm: float = 4.0
    rms_ref: float = 0.12
    lik_power: float = 1.6
    trans_sigma: float = 3.8
    jump_weight: float = 0.006
    jump_sigma: float = 24.0
    abstain_conf_thresh: float = 0.28
    abstain_high_r2: float = 0.80
    abstain_high_r2_snr: float = 0.24
    abstain_overlap_r2: float = 0.52
    abstain_overlap_snr: float = 0.26
    min_clean_snr: float = 0.13


def run_acc_cancel_tracker(
    ppg_25hz: np.ndarray,
    acc_25hz: np.ndarray,
    window_ends: np.ndarray,
    fs: float = 25.0,
    window_sec: float = 8.0,
    params: Optional[AccCancelParams] = None,
) -> Tuple[List[WindowOutput], float]:
    """(B) Time-domain causal ACC cancellation + motion-penalized likelihood + causal Bayesian tracker."""
    if params is None:
        params = AccCancelParams()

    t0 = time.perf_counter()
    # Causal bandpass + pre-emphasis (suppresses 1/f drift & AGC jumps while preserving pulse peaks)
    ppg_bp = causal_bandpass(ppg_25hz, fs=fs, low_hz=0.70, high_hz=3.5)
    acc_bp = causal_bandpass(acc_25hz, fs=fs, low_hz=0.70, high_hz=3.5)
    ppg_f = causal_preemphasis(ppg_bp, alpha=params.preemph_alpha) if params.preemph_alpha > 0 else ppg_bp
    acc_f_reg = causal_preemphasis(acc_bp, alpha=params.preemph_alpha) if params.preemph_alpha > 0 else acc_bp

    W = int(round(window_sec * fs))
    nfft = 2048
    hann = np.hanning(W)
    freqs_bpm = np.fft.rfftfreq(nfft, d=1.0 / fs) * 60.0
    T = _build_transition_matrix(
        sigma_bpm=params.trans_sigma,
        jump_weight=params.jump_weight,
        jump_sigma=params.jump_sigma,
    )

    # Unbiased flat physiological prior over [40, 200] bpm (avoids pulling running HR down to 85)
    init_prior = np.ones(N_STATES, dtype=np.float64) / N_STATES
    posterior = init_prior.copy()
    has_locked = False
    consecutive_low = 0

    outputs: List[WindowOutput] = []
    for end_idx in window_ends:
        start_idx = end_idx - W
        if start_idx < 0 or end_idx > len(ppg_f):
            outputs.append(WindowOutput(end_idx / fs, float("nan"), 0.0, float("nan"), 0.0, False))
            continue

        p_win = _linear_detrend_1d(ppg_f[start_idx:end_idx])
        a_win_raw = acc_bp[start_idx:end_idx]
        a_win_reg = acc_f_reg[start_idx:end_idx]
        acc_rms, cadence_bpm, acc_psd, _, acc_peaks = extract_acc_motion_info(a_win_raw, fs=fs, nfft=nfft)

        p_std = float(np.std(p_win))
        if p_std < 1e-8 or not np.all(np.isfinite(p_win)):
            posterior = 0.8 * posterior + 0.2 * init_prior
            outputs.append(WindowOutput(end_idx / fs, float("nan"), 0.0, cadence_bpm, acc_rms, False))
            continue

        # Step 1: Time-domain causal multi-axis + magnitude FIR ACC cancellation
        if acc_rms >= 0.025:
            p_clean, motion_r2 = _causal_rls_or_ridge_cancel(
                p_win, a_win_reg, taps=params.taps, ridge=params.ridge
            )
            p_clean = _linear_detrend_1d(p_clean)
        else:
            p_clean = p_win
            motion_r2 = 0.0

        # Step 2: Spectrum of cleaned PPG + soft ACC harmonic penalty
        spec_clean = np.abs(np.fft.rfft(p_clean * hann, n=nfft)) ** 2
        spec_grid = np.maximum(_sample_spectrum_on_grid(spec_clean, freqs_bpm), 0.0)
        acc_grid = _sample_spectrum_on_grid(acc_psd, freqs_bpm)

        raw_pk_idx = int(np.argmax(spec_grid))
        clean_snr = _spectrum_snr(spec_grid, raw_pk_idx, half_bw=4)

        penalty = _acc_harmonic_penalty_curve(
            acc_peaks,
            acc_grid,
            acc_rms,
            notch_depth=params.notch_depth,
            notch_sigma_bpm=params.notch_sigma_bpm,
            rms_ref=params.rms_ref,
        )
        penalized = spec_grid * penalty
        pen_max = float(np.max(penalized)) + 1e-12
        lik = (penalized / pen_max) ** params.lik_power + 0.02
        lik /= np.sum(lik)

        # Step 3: Causal forward Bayesian predict & update
        if not has_locked:
            pred = init_prior
        else:
            p_safe = np.where(posterior > 1e-12, posterior, 0.0)
            p_safe /= np.sum(p_safe) + 1e-15
            with np.errstate(all="ignore"):
                pred = np.einsum("i,ij->j", p_safe, T)
            if consecutive_low >= 5:
                # Re-broaden gently after 10s of uncertainty so fast re-acquisition is possible
                pred = 0.85 * pred + 0.15 * init_prior

        post_unnorm = pred * lik
        post_sum = float(np.sum(post_unnorm))
        if post_sum <= 1e-15:
            posterior = init_prior.copy()
        else:
            posterior = post_unnorm / post_sum

        map_idx = int(np.argmax(posterior))
        lo = max(0, map_idx - 5)
        hi = min(N_STATES, map_idx + 6)
        local_mass = float(np.sum(posterior[lo:hi]))
        hr_est = float(np.sum(HR_GRID[lo:hi] * posterior[lo:hi]) / (local_mass + 1e-12))

        clean_support = _spectrum_snr(spec_grid, map_idx, half_bw=4)
        overlap = is_near_cadence_harmonic(hr_est, cadence_bpm, tol_bpm=5.0)
        if not overlap and acc_peaks:
            for pk in acc_peaks[:2]:
                if is_near_cadence_harmonic(hr_est, pk, tol_bpm=5.0):
                    overlap = True
                    break

        conf = float(np.clip(0.55 * local_mass + 0.45 * min(1.0, clean_support / 0.35), 0.0, 1.0))

        # Principled abstain ('모름') decision:
        abstain = False
        if clean_snr < params.min_clean_snr:
            abstain = True
        elif conf < params.abstain_conf_thresh:
            abstain = True
        elif motion_r2 >= params.abstain_high_r2 and clean_support < params.abstain_high_r2_snr:
            # Signal almost entirely explained by motion and no crisp residual cardiac peak
            abstain = True
        elif overlap and acc_rms >= 0.08 and (
            motion_r2 >= params.abstain_overlap_r2 and clean_support < params.abstain_overlap_snr
        ):
            abstain = True

        if abstain:
            consecutive_low += 1
            hr_out = float("nan")
        else:
            has_locked = True
            consecutive_low = 0
            hr_out = hr_est

        outputs.append(WindowOutput(end_idx / fs, hr_out, conf, cadence_bpm, acc_rms, overlap))

    elapsed_ms = (time.perf_counter() - t0) * 1000.0
    return outputs, elapsed_ms / max(1, len(window_ends))


# ---------------------------------------------------------------------------
# Method (C): Causal Online WFPV (Temko 2017 IEEE TBME) + Harmonic-Aware Bayesian Tracker
# ---------------------------------------------------------------------------

@dataclass
class WFPVParams:
    preemph_alpha: float = 0.50
    wiener_alpha: float = 0.65
    wf1_noise_weight: float = 1.3
    wf2_noise_weight: float = 2.4
    use_rls_preclean: bool = True
    rls_taps: int = 12
    rls_ridge: float = 0.04
    lik_power: float = 1.7
    trans_sigma: float = 3.6
    jump_weight: float = 0.006
    jump_sigma: float = 24.0
    abstain_conf_thresh: float = 0.28
    abstain_high_r2: float = 0.80
    abstain_high_r2_snr: float = 0.23
    abstain_overlap_ratio: float = 0.55
    min_wf_snr: float = 0.13


def _phase_vocoder_refine(
    sig_win: np.ndarray,
    target_bpm: float,
    fs: float = 25.0,
    nfft: int = 2048,
    hop_samples: int = 10,
) -> float:
    """Refine peak frequency using phase difference between two overlapping sub-windows (causal)."""
    W = len(sig_win)
    sub_len = W - hop_samples
    if sub_len < 32:
        return target_bpm
    hann = np.hanning(sub_len)
    X1 = np.fft.rfft(sig_win[:sub_len] * hann, n=nfft)
    X2 = np.fft.rfft(sig_win[hop_samples : hop_samples + sub_len] * hann, n=nfft)
    freqs_hz = np.fft.rfftfreq(nfft, d=1.0 / fs)

    k = int(np.argmin(np.abs(freqs_hz * 60.0 - target_bpm)))
    if k <= 0 or k >= len(freqs_hz) - 1:
        return target_bpm

    expected_dphi = 2.0 * np.pi * freqs_hz[k] * (hop_samples / fs)
    actual_dphi = np.angle(X2[k] * np.conj(X1[k]))
    dev = np.angle(np.exp(1j * (actual_dphi - expected_dphi)))
    inst_hz = freqs_hz[k] + dev / (2.0 * np.pi * (hop_samples / fs))
    inst_bpm = float(inst_hz * 60.0)
    if abs(inst_bpm - target_bpm) <= 3.0 and HR_MIN_BPM <= inst_bpm <= HR_MAX_BPM:
        return inst_bpm
    return target_bpm


def run_wfpv_online(
    ppg_25hz: np.ndarray,
    acc_25hz: np.ndarray,
    window_ends: np.ndarray,
    fs: float = 25.0,
    window_sec: float = 8.0,
    params: Optional[WFPVParams] = None,
) -> Tuple[List[WindowOutput], float]:
    """(C) Causal Online WFPV (Temko 2017): in-band pre-cleaning + per-axis dual Wiener + phase vocoder."""
    if params is None:
        params = WFPVParams()

    t0 = time.perf_counter()
    # Strictly in-band cardiac filtering (0.70 - 3.5 Hz) so FIR pre-cleaning focuses 100% on cardiac band
    ppg_bp = causal_bandpass(ppg_25hz, fs=fs, low_hz=0.70, high_hz=3.5)
    acc_bp = causal_bandpass(acc_25hz, fs=fs, low_hz=0.70, high_hz=3.5)
    ppg_f = causal_preemphasis(ppg_bp, alpha=params.preemph_alpha) if params.preemph_alpha > 0 else ppg_bp
    acc_f_reg = causal_preemphasis(acc_bp, alpha=params.preemph_alpha) if params.preemph_alpha > 0 else acc_bp

    W = int(round(window_sec * fs))
    nfft = 2048
    hann = np.hanning(W)
    freqs_bpm = np.fft.rfftfreq(nfft, d=1.0 / fs) * 60.0
    T = _build_transition_matrix(
        sigma_bpm=params.trans_sigma,
        jump_weight=params.jump_weight,
        jump_sigma=params.jump_sigma,
    )

    init_prior = np.ones(N_STATES, dtype=np.float64) / N_STATES
    posterior = init_prior.copy()
    has_locked = False
    consecutive_low = 0

    S_ema_wf1: Optional[np.ndarray] = None
    S_ema_wf2: Optional[np.ndarray] = None

    outputs: List[WindowOutput] = []
    for end_idx in window_ends:
        start_idx = end_idx - W
        if start_idx < 0 or end_idx > len(ppg_f):
            outputs.append(WindowOutput(end_idx / fs, float("nan"), 0.0, float("nan"), 0.0, False))
            continue

        p_win = _linear_detrend_1d(ppg_f[start_idx:end_idx])
        a_win_raw = acc_bp[start_idx:end_idx]
        a_win_reg = acc_f_reg[start_idx:end_idx]
        acc_rms, cadence_bpm, acc_psd, _, acc_peaks = extract_acc_motion_info(a_win_raw, fs=fs, nfft=nfft)

        p_std = float(np.std(p_win))
        if p_std < 1e-8 or not np.all(np.isfinite(p_win)):
            posterior = 0.8 * posterior + 0.2 * init_prior
            outputs.append(WindowOutput(end_idx / fs, float("nan"), 0.0, cadence_bpm, acc_rms, False))
            continue

        if params.use_rls_preclean and acc_rms >= 0.025:
            p_pre, motion_r2 = _causal_rls_or_ridge_cancel(
                p_win, a_win_reg, taps=params.rls_taps, ridge=params.rls_ridge
            )
            p_pre = _linear_detrend_1d(p_pre)
        else:
            p_pre = p_win
            motion_r2 = 0.0

        # Pre-cleaned PPG magnitude spectrum on HR grid
        P_pre_full = np.abs(np.fft.rfft(p_pre * hann, n=nfft))
        P_pre_g = _sample_spectrum_on_grid(P_pre_full, freqs_bpm)
        P_pre_g /= np.max(P_pre_g) + 1e-12

        # Per-axis normalized ACC magnitude spectra (Temko 2017): max across x, y, z axes
        # prevents single-axis arm swing from being diluted by quieter axes
        if acc_rms >= 0.03:
            a_det = a_win_raw - np.mean(a_win_raw, axis=0, keepdims=True)
            A_axes = np.abs(np.fft.rfft(a_det * hann[:, None], n=nfft, axis=0))
            A_max_g = np.zeros(N_STATES, dtype=np.float64)
            for c in range(3):
                ac = _sample_spectrum_on_grid(A_axes[:, c], freqs_bpm)
                ac_m = float(np.max(ac))
                if ac_m > 1e-12:
                    A_max_g = np.maximum(A_max_g, ac / ac_m)
            # Combine per-axis max spectrum with explicit harmonic shadow (0.5x, 1x, 2x, 3x)
            A_harm = A_max_g.copy()
            if acc_peaks:
                dom = acc_peaks[0]
                for mult, wt in ((1.0, 0.95), (2.0, 0.72), (0.5, 0.50), (3.0, 0.45)):
                    c_f = mult * dom
                    if HR_MIN_BPM - 10 <= c_f <= HR_MAX_BPM + 10:
                        A_harm = np.maximum(A_harm, wt * np.exp(-0.5 * ((HR_GRID - c_f) / 4.0) ** 2))
            motion_scale = float(np.clip((acc_rms - 0.025) / 0.12, 0.0, 1.5))
            N_psd = (A_harm ** 2) * motion_scale
        else:
            N_psd = np.zeros(N_STATES, dtype=np.float64)

        # Dual causal Wiener filters (Temko 2017 WF1 + WF2) on pre-cleaned spectrum
        if S_ema_wf1 is None:
            S_ema_wf1 = P_pre_g.copy()
            S_ema_wf2 = P_pre_g.copy()
        else:
            S_ema_wf1 = 0.55 * P_pre_g + 0.45 * S_ema_wf1
            S_ema_wf2 = (1.0 - params.wiener_alpha) * P_pre_g + params.wiener_alpha * S_ema_wf2

        S1_pow = S_ema_wf1 ** 2 + 1e-6
        S2_pow = S_ema_wf2 ** 2 + 1e-6
        W1 = S1_pow / (S1_pow + params.wf1_noise_weight * N_psd + 1e-6)
        W2 = S2_pow / (S2_pow + params.wf2_noise_weight * N_psd + 1e-6)

        Y1 = P_pre_g * W1
        Y2 = P_pre_g * W2
        Y1 /= np.max(Y1) + 1e-12
        Y2 /= np.max(Y2) + 1e-12
        Y_comb = 0.55 * Y1 + 0.45 * Y2
        Y_pow = Y_comb ** 2

        S_ema_wf1 = 0.5 * S_ema_wf1 + 0.5 * Y_comb
        S_ema_wf2 = 0.75 * S_ema_wf2 + 0.25 * Y_comb

        lik = (Y_pow / (np.max(Y_pow) + 1e-12)) ** params.lik_power + 0.02
        lik /= np.sum(lik)

        if not has_locked:
            pred = init_prior
        else:
            p_safe = np.where(posterior > 1e-12, posterior, 0.0)
            p_safe /= np.sum(p_safe) + 1e-15
            with np.errstate(all="ignore"):
                pred = np.einsum("i,ij->j", p_safe, T)
            if consecutive_low >= 5:
                pred = 0.85 * pred + 0.15 * init_prior

        post_unnorm = pred * lik
        post_sum = float(np.sum(post_unnorm))
        posterior = init_prior.copy() if post_sum <= 1e-15 else (post_unnorm / post_sum)

        map_idx = int(np.argmax(posterior))
        lo = max(0, map_idx - 5)
        hi = min(N_STATES, map_idx + 6)
        local_mass = float(np.sum(posterior[lo:hi]))
        hr_est = float(np.sum(HR_GRID[lo:hi] * posterior[lo:hi]) / (local_mass + 1e-12))

        hr_refined = _phase_vocoder_refine(p_pre, hr_est, fs=fs, nfft=nfft, hop_samples=10)

        wf_snr = _spectrum_snr(Y_pow, map_idx, half_bw=4)
        noise_at_hr = float(N_psd[map_idx])
        sig_at_hr = float(S1_pow[map_idx])
        noise_ratio = noise_at_hr / (sig_at_hr + noise_at_hr + 1e-6)

        overlap = is_near_cadence_harmonic(hr_refined, cadence_bpm, tol_bpm=5.0)
        if not overlap and acc_peaks:
            for pk in acc_peaks[:2]:
                if is_near_cadence_harmonic(hr_refined, pk, tol_bpm=5.0):
                    overlap = True
                    break

        conf = float(np.clip(0.55 * local_mass + 0.45 * min(1.0, wf_snr / 0.35), 0.0, 1.0))

        abstain = False
        if wf_snr < params.min_wf_snr:
            abstain = True
        elif conf < params.abstain_conf_thresh:
            abstain = True
        elif motion_r2 >= params.abstain_high_r2 and wf_snr < params.abstain_high_r2_snr:
            abstain = True
        elif overlap and acc_rms >= 0.08 and (
            noise_ratio >= params.abstain_overlap_ratio and motion_r2 >= 0.50
        ):
            abstain = True

        if abstain:
            consecutive_low += 1
            hr_out = float("nan")
        else:
            has_locked = True
            consecutive_low = 0
            hr_out = hr_refined

        outputs.append(WindowOutput(end_idx / fs, hr_out, conf, cadence_bpm, acc_rms, overlap))

    elapsed_ms = (time.perf_counter() - t0) * 1000.0
    return outputs, elapsed_ms / max(1, len(window_ends))
