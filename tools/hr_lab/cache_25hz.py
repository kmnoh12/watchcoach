"""Build & load compact 25 Hz preprocessed cache under work/hr-ppg/cache_25hz/ (avoids reloading multi-GB raw pickles)."""

from __future__ import annotations

import os
import pickle
from typing import List, Optional, Sequence

from .loaders import (
    StandardRecord,
    load_galaxy_ppg,
    load_ieee_spc_2015,
    load_physionet_wrist,
    load_ppg_dalia,
)


def build_or_load_cache(
    data_root: str = "work/hr-ppg/datasets",
    cache_dir: str = "work/hr-ppg/cache_25hz",
    datasets: Sequence[str] = ("ieee_spc_2015", "physionet_wrist", "ppg_dalia", "galaxy_ppg"),
    force_rebuild: bool = False,
) -> List[StandardRecord]:
    os.makedirs(cache_dir, exist_ok=True)
    all_recs: List[StandardRecord] = []

    loaders = {
        "ieee_spc_2015": lambda: load_ieee_spc_2015(os.path.join(data_root, "ieee_spc_2015")),
        "physionet_wrist": lambda: load_physionet_wrist(os.path.join(data_root, "physionet_wrist")),
        "ppg_dalia": lambda: load_ppg_dalia(os.path.join(data_root, "ppg_dalia")),
        "galaxy_ppg": lambda: load_galaxy_ppg(os.path.join(data_root, "galaxy_ppg")),
    }

    for ds in datasets:
        cpath = os.path.join(cache_dir, f"{ds}_25hz.pkl")
        if os.path.exists(cpath) and not force_rebuild:
            with open(cpath, "rb") as f:
                recs = pickle.load(f)
        else:
            recs = loaders[ds]()
            with open(cpath, "wb") as f:
                pickle.dump(recs, f, protocol=pickle.HIGHEST_PROTOCOL)
        all_recs.extend(recs)
    return all_recs


if __name__ == "__main__":
    recs = build_or_load_cache(force_rebuild=True)
    by_ds = {}
    for r in recs:
        by_ds.setdefault((r.dataset, r.split), []).append(r)
    for (ds, sp), lst in sorted(by_ds.items()):
        subjs = sorted({r.subject for r in lst})
        n_w = sum(len(r.window_ends) for r in lst)
        print(f"{ds:18s} {sp:4s}: {len(subjs):2d} subjects, {len(lst):2d} records, {n_w:6d} windows")
