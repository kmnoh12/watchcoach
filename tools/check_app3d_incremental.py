"""Prove an incremental refresh equals a full one: compare two viewer3d bundles byte for byte.

  python3 tools/check_app3d_incremental.py FULL_BUNDLE INCREMENTAL_BUNDLE [--clips KEY ...]

Prints how many files match, lists every missing/extra/different file and exits 1 on any
difference. --clips only labels which of the files belong to the reconverted clips.
"""
import argparse
import hashlib
from pathlib import Path
import sys


def tree(folder):
    return {p.relative_to(folder).as_posix(): hashlib.sha256(p.read_bytes()).hexdigest()
            for p in sorted(folder.rglob("*")) if p.is_file()}


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("full", type=Path)
    ap.add_argument("incremental", type=Path)
    ap.add_argument("--clips", nargs="*", default=[])
    args = ap.parse_args()
    a, b = tree(args.full), tree(args.incremental)
    own = {f"data/{k}.json" for k in args.clips} | {f"data/{k}.wgm" for k in args.clips} | \
          {f"human_v5/{k}.bin" for k in args.clips}
    missing = sorted(set(a) - set(b))
    extra = sorted(set(b) - set(a))
    differ = sorted(p for p in set(a) & set(b) if a[p] != b[p])
    same = len(set(a) & set(b)) - len(differ)
    named = sum(1 for p in own if p in a and p in b and a[p] == b[p])
    print(f"{same} of {len(a)} files byte-identical ({named} of {len([p for p in own if p in a])} "
          f"belong to the reconverted clips, {same - named} to everything else)")
    for label, items in (("missing", missing), ("extra", extra), ("different", differ)):
        for p in items:
            print(f"  {label}: {p}")
    sys.exit(1 if missing or extra or differ else 0)


if __name__ == "__main__":
    main()
