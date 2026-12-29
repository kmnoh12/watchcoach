"""Dataset loaders converting public wrist PPG datasets to uniform 25 Hz Samsung-like streams.

Supported datasets (each unpacked in its own directory under work/hr-ppg/datasets/):
  1. ieee_spc_2015 (TROIKA, 125 Hz -> 25 Hz)
  2. physionet_wrist (Wrist PPG During Exercise, 256 Hz -> 25 Hz)
  3. ppg_dalia (Empatica E4 64/32 Hz -> 25 Hz, plus optional E4 device HR)
  4. galaxy_ppg (Galaxy Watch 5 native 25 Hz PPG/ACC + Polar H10 ECG + E4, if present)

All dev/test splits are strictly subject-disjoint and pre-registered here.
"""

from __future__ import annotations

from dataclasses import dataclass, field
import glob
import os
import pickle
import struct
from typing import Dict, List, Optional, Tuple
import numpy as np
import scipy.io

from .resample import resample_uniform_to_25hz, resample_timestamps_to_25hz


@dataclass
class StandardRecord:
    dataset: str
    subject: str
    record_id: str
    split: str  # "dev" or "test"
    ppg_25hz: np.ndarray  # (N,)
    acc_25hz: np.ndarray  # (N, 3) in g-units
    window_ends: np.ndarray  # (M,) int indices into 25 Hz arrays (end of 8s causal window)
    hr_true: np.ndarray  # (M,) ground truth HR (bpm)
    activities: List[str]  # (M,) activity label per window
    device_hr: Dict[str, np.ndarray] = field(default_factory=dict)  # device_name -> (M,) bpm


# Pre-registered subject-disjoint splits (never tuned on test subjects)
IEEE_DEV_SUBJECTS = {
    "DATA_01", "DATA_02", "DATA_03", "DATA_04", "DATA_05", "DATA_06",
    "S01", "S02", "S03", "S04",
}
IEEE_TEST_SUBJECTS = {
    "DATA_07", "DATA_08", "DATA_09", "DATA_10", "DATA_11", "DATA_12",
    "S05", "S06", "S07", "S08",
}

PHYSIONET_DEV_SUBJECTS = {"s1", "s5", "s8", "s9"}
PHYSIONET_TEST_SUBJECTS = {"s2", "s3", "s4", "s6"}

DALIA_DEV_SUBJECTS = {f"S{i}" for i in range(1, 8)}
DALIA_TEST_SUBJECTS = {f"S{i}" for i in range(8, 16)}

# GalaxyPPG: P01 lacks GalaxyWatch/Event.csv; 23 complete subjects P02..P24
GALAXY_DEV_SUBJECTS = {f"P{i:02d}" for i in range(2, 13)}   # 11 subjects
GALAXY_TEST_SUBJECTS = {f"P{i:02d}" for i in range(13, 25)} # 12 subjects

DALIA_ACT_MAP = {
    0: "dalia_transition",
    1: "sitting",
    2: "stairs",
    3: "table_soccer",
    4: "cycling",
    5: "driving",
    6: "lunch",
    7: "walking",
    8: "working",
}


def _rpeaks_to_window_hr(
    rpeak_times_s: np.ndarray,
    window_end_times_s: np.ndarray,
    window_sec: float = 8.0,
) -> np.ndarray:
    """Compute reference HR (bpm) in each [t_end - window_sec, t_end] from ECG R-peak times.

    Uses mean of valid physiological R-R intervals (0.27s .. 1.7s => 35..222 bpm)
    inside the 8s window, requiring at least 3 beats inside the window.
    """
    rpeaks = np.sort(np.asarray(rpeak_times_s, dtype=np.float64))
    out = np.full(len(window_end_times_s), np.nan, dtype=np.float64)
    if len(rpeaks) < 3:
        return out
    for i, t_end in enumerate(window_end_times_s):
        t_start = t_end - window_sec
        lo = int(np.searchsorted(rpeaks, t_start, side="left"))
        hi = int(np.searchsorted(rpeaks, t_end, side="right"))
        seg = rpeaks[lo:hi]
        if len(seg) < 3:
            continue
        rr = np.diff(seg)
        valid = rr[(rr >= 0.27) & (rr <= 1.70)]
        if len(valid) < 2:
            continue
        # Robust to single missed beat: reject outliers > 1.6x or < 0.6x median RR
        med = float(np.median(valid))
        inliers = valid[(valid >= 0.60 * med) & (valid <= 1.60 * med)]
        if len(inliers) < 2:
            continue
        out[i] = 60.0 / float(np.mean(inliers))
    return out


# ---------------------------------------------------------------------------
# 1. IEEE SPC 2015 (TROIKA)
# ---------------------------------------------------------------------------

def load_ieee_spc_2015(root_dir: str) -> List[StandardRecord]:
    """Load all 23 recordings (12 train + 10 test + 1 extra) resampled 125 Hz -> 25 Hz."""
    records: List[StandardRecord] = []
    fs_orig = 125.0
    fs_tgt = 25.0

    # (a) 12 Training treadmill recordings
    train_dir = os.path.join(root_dir, "train", "Training_data")
    for p in sorted(glob.glob(os.path.join(train_dir, "DATA_*_TYPE*.mat"))):
        if p.endswith("_BPMtrace.mat"):
            continue
        base = os.path.basename(p).replace(".mat", "")
        bpm_path = p.replace(".mat", "_BPMtrace.mat")
        if not os.path.exists(bpm_path):
            continue
        sig = scipy.io.loadmat(p)["sig"]  # (6, N): [ECG, PPG1, PPG2, ACCx, ACCy, ACCz]
        bpm0 = scipy.io.loadmat(bpm_path)["BPM0"].reshape(-1).astype(np.float64)

        ppg_25 = resample_uniform_to_25hz(sig[1, :], fs_orig, fs_tgt)
        acc_25 = resample_uniform_to_25hz(sig[3:6, :].T, fs_orig, fs_tgt)
        n_25 = min(len(ppg_25), len(acc_25))
        ppg_25, acc_25 = ppg_25[:n_25], acc_25[:n_25]

        # IEEE SPC windows: 8s window, 2s step -> ends at 8, 10, 12, ... s (200, 250, 300...)
        m = len(bpm0)
        win_ends = (200 + 50 * np.arange(m, dtype=np.int64))
        valid_w = win_ends <= n_25
        win_ends = win_ends[valid_w]
        bpm0 = bpm0[valid_w]

        subj = "_".join(base.split("_")[:2])  # DATA_01
        split = "dev" if subj in IEEE_DEV_SUBJECTS else "test"
        act = "treadmill_run_walk"
        records.append(
            StandardRecord(
                dataset="ieee_spc_2015",
                subject=subj,
                record_id=base,
                split=split,
                ppg_25hz=ppg_25,
                acc_25hz=acc_25,
                window_ends=win_ends,
                hr_true=bpm0,
                activities=[act] * len(win_ends),
            )
        )

    # (b) 10 Test arm/rehab/pushup/boxing recordings
    test_dir = os.path.join(root_dir, "test", "TestData")
    true_dir = os.path.join(root_dir, "true_bpm", "TrueBPM")
    for p in sorted(glob.glob(os.path.join(test_dir, "TEST_*.mat"))):
        base = os.path.basename(p).replace(".mat", "")
        # TEST_S01_T01 -> True_S01_T01.mat
        suffix = base.replace("TEST_", "")
        bpm_path = os.path.join(true_dir, f"True_{suffix}.mat")
        if not os.path.exists(bpm_path):
            continue
        sig = scipy.io.loadmat(p)["sig"]  # (5, N): [PPG1, PPG2, ACCx, ACCy, ACCz]
        bpm0 = scipy.io.loadmat(bpm_path)["BPM0"].reshape(-1).astype(np.float64)

        ppg_25 = resample_uniform_to_25hz(sig[0, :], fs_orig, fs_tgt)
        acc_25 = resample_uniform_to_25hz(sig[2:5, :].T, fs_orig, fs_tgt)
        n_25 = min(len(ppg_25), len(acc_25))
        ppg_25, acc_25 = ppg_25[:n_25], acc_25[:n_25]

        m = len(bpm0)
        win_ends = (200 + 50 * np.arange(m, dtype=np.int64))
        valid_w = win_ends <= n_25
        win_ends = win_ends[valid_w]
        bpm0 = bpm0[valid_w]

        parts = suffix.split("_")  # ['S01', 'T01']
        subj, ttype = parts[0], parts[1]
        split = "dev" if subj in IEEE_DEV_SUBJECTS else "test"
        act = "arm_pushup_jump_run" if ttype == "T01" else "intensive_arm_boxing"
        records.append(
            StandardRecord(
                dataset="ieee_spc_2015",
                subject=subj,
                record_id=base,
                split=split,
                ppg_25hz=ppg_25,
                acc_25hz=acc_25,
                window_ends=win_ends,
                hr_true=bpm0,
                activities=[act] * len(win_ends),
            )
        )

    # (c) Extra training recording DATA_S04_T01 (same subject S04 -> dev)
    extra_dir = os.path.join(root_dir, "extra", "Extra_TrainingData")
    extra_data = os.path.join(extra_dir, "DATA_S04_T01.mat")
    extra_bpm = os.path.join(extra_dir, "BPM_S04_T01.mat")
    if os.path.exists(extra_data) and os.path.exists(extra_bpm):
        sig = scipy.io.loadmat(extra_data)["sig"]  # (6, N): ECG, PPG1, PPG2, ACCx,y,z
        bpm0 = scipy.io.loadmat(extra_bpm)["BPM0"].reshape(-1).astype(np.float64)
        ppg_25 = resample_uniform_to_25hz(sig[1, :], fs_orig, fs_tgt)
        acc_25 = resample_uniform_to_25hz(sig[3:6, :].T, fs_orig, fs_tgt)
        n_25 = min(len(ppg_25), len(acc_25))
        ppg_25, acc_25 = ppg_25[:n_25], acc_25[:n_25]
        win_ends = (200 + 50 * np.arange(len(bpm0), dtype=np.int64))
        valid_w = win_ends <= n_25
        records.append(
            StandardRecord(
                dataset="ieee_spc_2015",
                subject="S04",
                record_id="EXTRA_S04_T01",
                split="dev",
                ppg_25hz=ppg_25,
                acc_25hz=acc_25,
                window_ends=win_ends[valid_w],
                hr_true=bpm0[valid_w],
                activities=["arm_pushup_jump_run"] * int(np.sum(valid_w)),
            )
        )

    return records


# ---------------------------------------------------------------------------
# 2. PhysioNet Wrist PPG During Exercise (256 Hz -> 25 Hz)
# ---------------------------------------------------------------------------

def _parse_mit_atr(path: str) -> np.ndarray:
    """Parse MIT-format .atr annotation file to R-peak sample indices."""
    raw = open(path, "rb").read()
    i, t = 0, 0
    beats: List[int] = []
    while i + 1 < len(raw):
        val = struct.unpack_from("<H", raw, i)[0]
        i += 2
        ann, delta = val >> 10, val & 0x3FF
        if ann == 0 and delta == 0:
            break
        elif ann == 59:  # SKIP
            if i + 3 < len(raw):
                hi, lo = struct.unpack_from("<HH", raw, i)
                skip = (hi << 16) | lo
                if skip >= 0x80000000:
                    skip -= 0x100000000
                t += skip
                i += 4
        elif ann == 63:  # AUX
            i += delta + (delta % 2)
        elif ann in (60, 61, 62):
            pass
        else:
            t += delta
            if ann in (1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 34, 38):
                beats.append(t)
    return np.asarray(beats, dtype=np.int64)


def load_physionet_wrist(root_dir: str) -> List[StandardRecord]:
    """Load PhysioNet Wrist PPG During Exercise (19 recordings, 8 subjects)."""
    base = os.path.join(root_dir, "wrist-ppg-during-exercise-1.0.0")
    if not os.path.isdir(base):
        base = root_dir
    rec_file = os.path.join(base, "RECORDS")
    if not os.path.exists(rec_file):
        return []
    rec_names = [l.strip() for l in open(rec_file) if l.strip()]

    records: List[StandardRecord] = []
    fs_tgt = 25.0
    for rec in rec_names:
        hea_path = os.path.join(base, rec + ".hea")
        dat_path = os.path.join(base, rec + ".dat")
        atr_path = os.path.join(base, rec + ".atr")
        if not (os.path.exists(hea_path) and os.path.exists(dat_path) and os.path.exists(atr_path)):
            continue

        lines = [l.strip() for l in open(hea_path) if l.strip() and not l.startswith("#")]
        hdr = lines[0].split()
        n_sig, fs_orig = int(hdr[1]), float(hdr[2])
        gains, baselines, names = [], [], []
        for l in lines[1 : 1 + n_sig]:
            parts = l.split()
            g_part = parts[2].split("/")[0]
            if "(" in g_part:
                g, b = g_part.split("(")
                gains.append(float(g))
                baselines.append(float(b.rstrip(")")))
            else:
                gains.append(float(g_part))
                baselines.append(0.0)
            names.append(parts[-1])

        raw = np.fromfile(dat_path, dtype="<i2").reshape(-1, n_sig)
        phys = (raw.astype(np.float64) - np.asarray(baselines)) / np.asarray(gains)

        ppg_idx = [i for i, n in enumerate(names) if n == "wrist_ppg"]
        wr_idx = [i for i, n in enumerate(names) if "wide_range_accelerometer" in n]
        ln_idx = [i for i, n in enumerate(names) if "low_noise_accelerometer" in n]
        acc_idx = wr_idx if len(wr_idx) == 3 else ln_idx
        if not ppg_idx or len(acc_idx) != 3:
            continue

        ppg_raw = phys[:, ppg_idx[0]]
        acc_raw_g = phys[:, acc_idx] / 9.80665  # m/s^2 -> g

        ppg_25 = resample_uniform_to_25hz(ppg_raw, fs_orig, fs_tgt)
        acc_25 = resample_uniform_to_25hz(acc_raw_g, fs_orig, fs_tgt)
        n_25 = min(len(ppg_25), len(acc_25))
        ppg_25, acc_25 = ppg_25[:n_25], acc_25[:n_25]

        # Build 8s windows, 2s step
        win_ends = np.arange(200, n_25 + 1, 50, dtype=np.int64)
        win_end_times = win_ends / fs_tgt
        beats = _parse_mit_atr(atr_path)
        hr_true = _rpeaks_to_window_hr(beats / fs_orig, win_end_times, window_sec=8.0)

        subj = rec.split("_")[0]
        act = "_".join(rec.split("_")[1:])
        split = "dev" if subj in PHYSIONET_DEV_SUBJECTS else "test"
        records.append(
            StandardRecord(
                dataset="physionet_wrist",
                subject=subj,
                record_id=rec,
                split=split,
                ppg_25hz=ppg_25,
                acc_25hz=acc_25,
                window_ends=win_ends,
                hr_true=hr_true,
                activities=[act] * len(win_ends),
            )
        )
    return records


# ---------------------------------------------------------------------------
# 3. PPG-DaLiA (Empatica E4 64/32 Hz -> 25 Hz + E4 device HR + RespiBAN ECG GT)
# ---------------------------------------------------------------------------

def _extract_dalia_e4_hr(subj_dir: str, subj: str, pkl_bvp_64hz: np.ndarray, win_end_times_s: np.ndarray) -> Optional[np.ndarray]:
    """Align Empatica E4 device HR.csv inside S*_E4.zip to the pickle timeline using exact BVP match."""
    import zipfile

    e4_zip = os.path.join(subj_dir, f"{subj}_E4.zip")
    if not os.path.exists(e4_zip):
        return None
    try:
        with zipfile.ZipFile(e4_zip) as z:
            if "BVP.csv" not in z.namelist() or "HR.csv" not in z.namelist():
                return None
            bvp_lines = z.read("BVP.csv").decode("utf-8", errors="ignore").splitlines()
            hr_lines = z.read("HR.csv").decode("utf-8", errors="ignore").splitlines()
    except Exception:
        return None

    if len(bvp_lines) < 30 or len(hr_lines) < 10:
        return None
    t0_bvp = float(bvp_lines[0].strip())
    fs_bvp = float(bvp_lines[1].strip())
    t0_hr = float(hr_lines[0].strip())
    fs_hr = float(hr_lines[1].strip())

    e4_bvp = np.array([float(x) for x in bvp_lines[2:] if x.strip()], dtype=np.float64)
    e4_hr = np.array([float(x) for x in hr_lines[2:] if x.strip()], dtype=np.float64)
    if len(e4_bvp) < len(pkl_bvp_64hz) // 2 or len(e4_hr) < 10:
        return None

    # Exact match of first 25 samples of pkl_bvp inside e4_bvp
    needle = pkl_bvp_64hz[:25]
    cands = np.where(np.abs(e4_bvp[: max(1, len(e4_bvp) - 25)] - needle[0]) < 1e-3)[0]
    match_idx = None
    for c in cands:
        if np.max(np.abs(e4_bvp[c : c + 25] - needle)) < 1e-3:
            match_idx = int(c)
            break
    if match_idx is None:
        return None

    t_pkl_start = t0_bvp + match_idx / fs_bvp
    t_hr = t0_hr + np.arange(len(e4_hr), dtype=np.float64) / fs_hr
    # Evaluate E4 device HR at window end times (causal: E4 HR is already a causal moving average)
    target_t = t_pkl_start + win_end_times_s
    out = np.full(len(target_t), np.nan, dtype=np.float64)
    valid = (target_t >= t_hr[0]) & (target_t <= t_hr[-1])
    if np.any(valid):
        out[valid] = np.interp(target_t[valid], t_hr, e4_hr)
    return out


def load_ppg_dalia(root_dir: str, subjects_filter: Optional[set] = None) -> List[StandardRecord]:
    """Load PPG-DaLiA subjects (S1..S15), resampling wrist BVP (64Hz) & ACC (32Hz) to 25 Hz."""
    base = os.path.join(root_dir, "extracted", "PPG_FieldStudy")
    if not os.path.isdir(base):
        base = os.path.join(root_dir, "PPG_FieldStudy")
    if not os.path.isdir(base):
        return []

    records: List[StandardRecord] = []
    fs_tgt = 25.0
    subjs = sorted(
        [d for d in os.listdir(base) if d.startswith("S") and os.path.isdir(os.path.join(base, d))],
        key=lambda s: int(s[1:]) if s[1:].isdigit() else 999,
    )
    for subj in subjs:
        if subjects_filter is not None and subj not in subjects_filter:
            continue
        subj_dir = os.path.join(base, subj)
        pkl_path = os.path.join(subj_dir, f"{subj}.pkl")
        if not os.path.exists(pkl_path):
            continue
        with open(pkl_path, "rb") as f:
            data = pickle.load(f, encoding="latin1")

        bvp_64 = np.asarray(data["signal"]["wrist"]["BVP"], dtype=np.float64).reshape(-1).copy()
        acc_32 = np.asarray(data["signal"]["wrist"]["ACC"], dtype=np.float64).copy()  # already in g
        hr_true = np.asarray(data["label"], dtype=np.float64).reshape(-1).copy()
        act_4hz = np.asarray(data["activity"], dtype=np.int64).reshape(-1).copy()
        del data
        import gc
        gc.collect()

        ppg_25 = resample_uniform_to_25hz(bvp_64, 64.0, fs_tgt)
        acc_25 = resample_uniform_to_25hz(acc_32, 32.0, fs_tgt)
        n_25 = min(len(ppg_25), len(acc_25))
        ppg_25, acc_25 = ppg_25[:n_25], acc_25[:n_25]

        # Official PPG-DaLiA windows: 8s window, 2s shift -> ends at 8, 10, 12, ... s
        win_ends = 200 + 50 * np.arange(len(hr_true), dtype=np.int64)
        valid_w = win_ends <= n_25
        win_ends = win_ends[valid_w]
        hr_true = hr_true[valid_w]
        win_end_times = win_ends / fs_tgt

        # Majority activity code inside [t_end - 8s, t_end] from 4 Hz activity array
        acts: List[str] = []
        for t_end in win_end_times:
            i0 = max(0, int(round((t_end - 8.0) * 4.0)))
            i1 = min(len(act_4hz), int(round(t_end * 4.0)))
            if i1 <= i0:
                code = 0
            else:
                vals, cnts = np.unique(act_4hz[i0:i1], return_counts=True)
                code = int(vals[int(np.argmax(cnts))])
            acts.append(DALIA_ACT_MAP.get(code, "dalia_transition"))

        dev_hr: Dict[str, np.ndarray] = {}
        e4_hr = _extract_dalia_e4_hr(subj_dir, subj, bvp_64, win_end_times)
        if e4_hr is not None:
            dev_hr["empatica_e4_hr"] = e4_hr

        split = "dev" if subj in DALIA_DEV_SUBJECTS else "test"
        records.append(
            StandardRecord(
                dataset="ppg_dalia",
                subject=subj,
                record_id=f"dalia_{subj}",
                split=split,
                ppg_25hz=ppg_25,
                acc_25hz=acc_25,
                window_ends=win_ends,
                hr_true=hr_true,
                activities=acts,
                device_hr=dev_hr,
            )
        )
    return records


# ---------------------------------------------------------------------------
# 4. GalaxyPPG (Native Samsung Galaxy Watch 5 25Hz PPG/ACC + GW5 HR + Polar H10 GT)
# ---------------------------------------------------------------------------

def _normalize_galaxy_activity(session_name: str) -> str:
    s = session_name.strip().lower()
    if s in ("walking", "jogging", "running", "standing", "keyboard-typing", "mobile-typing"):
        return f"gw_{s.replace('-', '_')}"
    if s.startswith("rest") or s in ("baseline", "adaptation", "meditation-1", "meditation-2", "screen-reading"):
        return "gw_sedentary_rest"
    if s.startswith("tsst") or s.startswith("ssst"):
        return "gw_stress_speech"
    return f"gw_{s}"


def load_galaxy_ppg(root_dir: str, subjects_filter: Optional[set] = None) -> List[StandardRecord]:
    """Load GalaxyPPG (P02..P24) native Galaxy Watch 5 25Hz PPG + ACC + GW5 HR vs Polar H10 GT."""
    import csv

    base = os.path.join(root_dir, "Dataset")
    if not os.path.isdir(base):
        base = root_dir
    if not os.path.isdir(base):
        return []

    records: List[StandardRecord] = []
    fs_tgt = 25.0
    subjs = sorted([d for d in os.listdir(base) if d.startswith("P") and os.path.isdir(os.path.join(base, d))])

    for subj in subjs:
        if subjects_filter is not None and subj not in subjects_filter:
            continue
        pdir = os.path.join(base, subj)
        gw_ppg_p = os.path.join(pdir, "GalaxyWatch", "PPG.csv")
        gw_acc_p = os.path.join(pdir, "GalaxyWatch", "ACC.csv")
        gw_hr_p = os.path.join(pdir, "GalaxyWatch", "HR.csv")
        ph_hr_p = os.path.join(pdir, "PolarH10", "HR.csv")
        ev_p = os.path.join(pdir, "Event.csv")
        if not all(os.path.exists(p) for p in (gw_ppg_p, gw_acc_p, ph_hr_p, ev_p)):
            continue

        # 1. Read Event.csv intervals (UTC ms)
        ev_starts: Dict[str, float] = {}
        intervals: List[Tuple[float, float, str]] = []
        with open(ev_p) as f:
            for row in csv.DictReader(f):
                ts = float(row["timestamp"]) / 1000.0
                sess = row["session"].strip()
                st = row["status"].strip().upper()
                if st == "ENTER":
                    ev_starts[sess] = ts
                elif st == "EXIT" and sess in ev_starts:
                    intervals.append((ev_starts.pop(sess), ts, _normalize_galaxy_activity(sess)))
        if not intervals:
            continue

        # 2. Read Galaxy Watch 5 PPG (25 Hz, UTC ms)
        ppg_t, ppg_v = [], []
        with open(gw_ppg_p) as f:
            for row in csv.DictReader(f):
                ppg_t.append(float(row["timestamp"]) / 1000.0)
                ppg_v.append(float(row["ppg"]))
        ppg_t_arr = np.asarray(ppg_t, dtype=np.float64)
        ppg_v_arr = np.asarray(ppg_v, dtype=np.float64)

        # 3. Read Galaxy Watch 5 ACC (25 Hz, m/s^2 -> g)
        acc_t, acc_xyz = [], []
        with open(gw_acc_p) as f:
            for row in csv.DictReader(f):
                acc_t.append(float(row["timestamp"]) / 1000.0)
                acc_xyz.append((float(row["x"]), float(row["y"]), float(row["z"])))
        acc_t_arr = np.asarray(acc_t, dtype=np.float64)
        acc_xyz_arr = np.asarray(acc_xyz, dtype=np.float64) / 9.80665

        # 4. Read Polar H10 HR (KST UTC+9 ms -> subtract 9h to align with UTC)
        ph_t, ph_hr = [], []
        with open(ph_hr_p) as f:
            for row in csv.DictReader(f):
                h = float(row["hr"])
                if 35.0 <= h <= 220.0:
                    ph_t.append((float(row["phoneTimestamp"]) - 9.0 * 3600.0 * 1000.0) / 1000.0)
                    ph_hr.append(h)
        ph_t_arr = np.asarray(ph_t, dtype=np.float64)
        ph_hr_arr = np.asarray(ph_hr, dtype=np.float64)
        if len(ph_t_arr) < 30:
            continue

        # 5. Read Galaxy Watch 5 device HR (1 Hz, UTC ms; hrStatus == 1 is valid) if present
        gw_ht, gw_hv = [], []
        if os.path.exists(gw_hr_p):
            with open(gw_hr_p) as f:
                for row in csv.DictReader(f):
                    st = int(row["hrStatus"])
                    h = float(row["hr"])
                    gw_ht.append(float(row["timestamp"]) / 1000.0)
                    gw_hv.append(h if (st == 1 and 35.0 <= h <= 220.0) else np.nan)
        gw_ht_arr = np.asarray(gw_ht, dtype=np.float64)
        gw_hv_arr = np.asarray(gw_hv, dtype=np.float64)

        # Common overlapping time span
        t_start = max(ppg_t_arr[0], acc_t_arr[0], ph_t_arr[0])
        t_end = min(ppg_t_arr[-1], acc_t_arr[-1], ph_t_arr[-1])
        if t_end - t_start < 60.0:
            continue

        t_grid, ppg_25 = resample_timestamps_to_25hz(ppg_t_arr, ppg_v_arr, t_start, t_end, fs_tgt)
        _, acc_25 = resample_timestamps_to_25hz(acc_t_arr, acc_xyz_arr, t_start, t_end, fs_tgt)
        n_25 = min(len(ppg_25), len(acc_25))
        ppg_25, acc_25 = ppg_25[:n_25], acc_25[:n_25]

        # Build 8s causal windows, 2s hop
        win_ends = np.arange(200, n_25 + 1, 50, dtype=np.int64)
        win_end_abs = t_start + win_ends / fs_tgt

        # Polar H10 ground truth: mean HR over [t_end - 8s, t_end]
        hr_true = np.full(len(win_ends), np.nan, dtype=np.float64)
        for i, te in enumerate(win_end_abs):
            lo = int(np.searchsorted(ph_t_arr, te - 8.0, side="left"))
            hi = int(np.searchsorted(ph_t_arr, te, side="right"))
            if hi - lo >= 3:
                hr_true[i] = float(np.mean(ph_hr_arr[lo:hi]))

        # Galaxy Watch 5 device HR at window end (nearest sample within 2s; NaN if hrStatus != 1 -> abstain)
        gw_hr_win = np.full(len(win_ends), np.nan, dtype=np.float64)
        if len(gw_ht_arr) > 0:
            idx_near = np.searchsorted(gw_ht_arr, win_end_abs, side="right") - 1
            for i, j in enumerate(idx_near):
                if 0 <= j < len(gw_ht_arr) and abs(win_end_abs[i] - gw_ht_arr[j]) <= 2.5:
                    gw_hr_win[i] = gw_hv_arr[j]

        # Map each window to Event.csv activity
        acts: List[str] = []
        for te in win_end_abs:
            t_mid = te - 4.0
            found = "gw_transition"
            for a0, a1, aname in intervals:
                if a0 <= t_mid <= a1:
                    found = aname
                    break
            acts.append(found)

        dev_hr_dict: Dict[str, np.ndarray] = {}
        if len(gw_ht_arr) > 0:
            dev_hr_dict["galaxy_watch5_hr"] = gw_hr_win

        split = "dev" if subj in GALAXY_DEV_SUBJECTS else "test"
        records.append(
            StandardRecord(
                dataset="galaxy_ppg",
                subject=subj,
                record_id=f"galaxy_{subj}",
                split=split,
                ppg_25hz=ppg_25,
                acc_25hz=acc_25,
                window_ends=win_ends,
                hr_true=hr_true,
                activities=acts,
                device_hr=dev_hr_dict,
            )
        )
    return records

