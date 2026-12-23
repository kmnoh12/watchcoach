"""Summarize PullUpVerticalAuditTest from its private PULLUP_REPLAY_DIR.

Run with NumPy from the experiment directory. input.tsv and dec_results/input.tsv
list the original nine and two KCS paths in review order. No capture is bundled.
"""
import csv
import struct
from pathlib import Path

import numpy as np


# Previously marked non-stroke intervals, not video-confirmed negative labels.
SETUP = {
    0: [(0, 1.6)],
    1: [(5.6, 9), (9, 24), (24, 32.5)],
    3: [(0, 6.6), (9.5, 12), (15, 17)],
    4: [(1.4, 2.6)],
    8: [(0, .8), (13.2, 14.5), (24, 25.57)],
    9: [(0, .65), (26.8, 28.73)],
    10: [(0, .65), (25.9, 28.21)],
}
FIELDS = "duration span_cm lift_cm up down shorter asymmetry".split()


def read(path):
    data = Path(path).read_bytes()
    magic, version, count, _ = struct.unpack_from(">4siid", data)
    if magic != b"KCS1" or version not in (1, 2):
        raise ValueError("Expected KCS version 1 or 2")
    size = 40 if version == 1 else 76
    records = np.array([struct.unpack_from(">q3f", data, 20 + j * size) for j in range(count)])
    return (records[:, 0] - records[0, 0]) / 1e9, records[:, 1:]


def integrate(y, t):
    return np.r_[0, np.cumsum((y[1:] + y[:-1]) * .5 * np.diff(t))]


def measure(t, a):
    t = t - t[0]
    # Approximate vertical acceleration. Horizontal acceleration also affects the norm.
    v = integrate(np.linalg.norm(a, axis=1) - 9.81, t)
    v -= v[-1] * t / t[-1]
    h = integrate(v, t)
    # Assume closure for the candidate window only. This is not absolute height.
    h -= h[-1] * t / t[-1]
    v = np.diff(h) / np.diff(t)
    edges = np.r_[0, np.where(np.diff(np.signbit(v)))[0] + 1, len(v)]
    pairs = []
    for start, apex, end in zip(edges, edges[1:], edges[2:]):
        if v[start] > 0 and v[apex] < 0:
            lift = min(h[apex] - h[start], h[apex] - h[end])
            pairs.append((lift, t[apex] - t[start], t[end] - t[apex]))
    lift, up, down = max(pairs, default=(0, 0, 0))
    imbalance = abs(up - down) / (up + down) if up + down else 0
    return [t[-1], 100 * np.ptp(h), 100 * lift, up, down, min(up, down), imbalance]


def grip(degrees, omega, acceleration):
    # Mirror the Kotlin rotation, timestamps and Float quantization.
    t = np.arange(200) / 50
    j = np.arange(200) - 30
    angle = np.clip(np.minimum(j, 95 - j) / 35, 0, 1) * np.radians(degrees)
    mag = 9.81 + np.where((j >= 0) & (j < 100), acceleration * np.cos(omega * j / 50), 0)
    a = np.c_[mag * np.cos(angle), mag * np.sin(angle), np.zeros(len(t))]
    return t, a.astype(np.float32).astype(float)


def signal(key, captures):
    fields = key.split("-")
    if fields[0] == "real":
        t, a = captures[8 + int(fields[1])]
        return np.floor(t * float(fields[2]) * 1e9) / 1e9, a
    if fields[0] == "grid":
        cm, twice_hz, degrees = map(int, fields[1:])
        omega = twice_hz * np.pi
        return grip(degrees, omega, cm * .005 * omega ** 2)
    if fields[0] == "review":
        return grip(int(fields[1]), 2 * np.pi, .6)
    raise ValueError(key)


def main():
    paths = [line.split("\t")[-1] for name in ("input.tsv", "dec_results/input.tsv")
             for line in Path(name).read_text().splitlines()]
    if len(paths) != 11 or paths[8:] != Path("live-input").read_text().splitlines():
        raise ValueError("Check capture order against live-input")
    captures = [read(path) for path in paths]
    data = []
    counts = {}

    def window(key, t, a, left, right):
        mask = (t >= left - 1e-8) & (t <= right + 1e-8)
        if mask.sum() < 3:
            raise ValueError(key)
        data.append([key, left, right, *measure(t[mask], a[mask])])

    for line in Path("vertical-events.tsv").read_text().splitlines():
        key, events = line.split("\t")
        counts[key] = len(events.split())
        if not events:
            continue
        t, a = signal(key, captures)
        for j, pair in enumerate(events.split(), 1):
            left, right = np.array(pair.split(","), float) / 1e9
            window(f"{key}_{j}", t, a, left, right)

    # Compare 1.5 s windows with 50% overlap, including the tail.
    for index, segments in SETUP.items():
        t, a = captures[index]
        for left, right in segments:
            starts = np.r_[np.arange(left, right - 1.5, .75), max(left, right - 1.5)]
            for j, start in enumerate(np.unique(starts)):
                window(f"setup-{index}-{left}_{j}", t, a, start, min(right, start + 1.5))

    with open("vertical.csv", "w", newline="") as out:
        writer = csv.writer(out)
        writer.writerow(["key", "start", "end", *FIELDS])
        writer.writerows(data)

    print("review", {k: v for k, v in counts.items() if k.startswith("review")})
    for hz in range(1, 5):
        print("Hz", hz / 2, [sum(counts[f"grid-{cm}-{hz}-{deg}"] > 0 for deg in range(8, 46))
                             for cm in range(2, 7)])
    groups = {}
    for label in ("real", "grid", "review", "setup"):
        groups[label] = np.array([r[3:] for r in data if r[0].startswith(label)])
    groups["raw"] = np.array([r[3:] for r in data if r[0].startswith("real") and "-1.0_" in r[0]])
    groups["known_only"] = np.array([r[3:] for r in data if r[0].startswith("real") and not r[0].endswith("_11")])
    print(FIELDS)
    for label, values in groups.items():
        print(label, len(values), np.round(np.percentile(values, [0, 50, 100], axis=0), 3))
    for label in ("raw", "real", "known_only"):
        x = groups[label]
        for kind in ("review", "grid", "setup"):
            y = groups[kind]
            inside = ((y >= x.min(0)) & (y <= x.max(0))).all(1)
            print(label, kind, "within", inside.sum())


if __name__ == "__main__":
    main()
