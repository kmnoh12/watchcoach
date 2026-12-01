"""Equipment-only P1 reference corrections, applied after the final equipment kit pass."""
import argparse
import json
import struct
from pathlib import Path

from fit_app3d_clash_fixes import Catalog, Clip
from fit_app3d_gc import make_rod_obj
from fit_app3d_structural import _object, _pack, _with_track

FRAME = (65, 68, 70)
GRIP = (46, 47, 49)
CHROME = (172, 176, 179)


def add_record(clip, overlay, blob):
    start = len(clip.blob)
    clip.blob.extend(blob)
    clip.spans.append((start, len(clip.blob)))
    struct.pack_into("<H", clip.blob, 6, len(clip.spans))
    overlay["count"] += 1


def add_shape(clip, overlay, shape, mat, rgb, track=None):
    if track:
        shape = _with_track(clip, _object(clip, track), shape)
    shape["color"] = [v / 255 for v in rgb]
    add_record(clip, overlay, _pack(clip, shape, mat, rgb, mat == 3))
    overlay.setdefault("covered", {})[str(len(clip.raw["objects"]))] = shape["name"]
    clip.raw["objects"].append(shape)


def rod(name, start, end, radius):
    return make_rod_obj(name, start, end, radius, [0, 0, 0])


def tbar(clip, overlay):
    # Second loading station between the foot decks and the rear pivot. Both
    # sleeves weld to the moving centre beam at the same lever radius.
    for side, sign in (("l", -1), ("r", 1)):
        pts = [[sign * x, .475, .368] for x in (.032, .058, .310)]
        add_shape(clip, overlay, rod("mid_horn_stop_" + side, pts[0], pts[1], .042),
                  1, FRAME, "main_lever")
        add_shape(clip, overlay, rod("mid_load_horn_" + side, pts[1], pts[2], .024),
                  3, CHROME, "main_lever")


def viking(clip, overlay):
    for side, sign in (("l", 1), ("r", -1)):
        track = "handle_stem_" + side
        grip = rod("axial_grip_" + side, [sign * .310, .067, 1.454],
                   [sign * .490, .067, 1.454], .018)
        add_shape(clip, overlay, grip, 6, GRIP, track)


FIXES = {
    "tbar_row_machine": tbar,
    "viking_press": viking,
}


def convert(view, keys=None):
    path = view / "data/wgm_manifest.json"
    manifest = json.loads(path.read_text())
    cat = Catalog(view / "data/parts.bin")
    for key in (FIXES if keys is None else keys):
        overlay = manifest["machineOverlays"][key]
        if overlay.get("p1ReferenceFit"):
            continue
        clip = Clip(view, key, cat)
        FIXES[key](clip, overlay)
        clip.save()
        overlay["p1ReferenceFit"] = True
        print(key, flush=True)
    cat.save()
    path.write_text(json.dumps(manifest, separators=(",", ":")))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("view", type=Path)
    parser.add_argument("--only", nargs="+", choices=list(FIXES))
    args = parser.parse_args()
    convert(args.view, args.only)
