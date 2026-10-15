"""Write testdata/strip_golden.tsv: detect_card.bottom_left_region for a few card outlines.

The device test StripParityTest computes the same regions with CardDetector.kt and must get
the same corners; rerun this after any change to the strip geometry on either side.
"""

from pathlib import Path

import numpy as np

import detect_card

ROOT = Path(__file__).resolve().parent.parent.parent

# Card outlines (TL, TR, BR, BL): upright, rotated, in perspective.
QUADS = {
    "upright": [[100, 200], [600, 200], [600, 900], [100, 900]],
    "rotated": [[420, 120], [890, 300], [640, 960], [170, 780]],
    "perspective": [[150, 260], [610, 230], [690, 980], [80, 940]],
}

lines = ["name\tupside_down\tquad\tregion"]
for name, quad in QUADS.items():
    for upside_down in (False, True):
        region = detect_card.bottom_left_region(np.array(quad, dtype=np.float32), upside_down)
        flat = lambda pts: ",".join(f"{v:.3f}" for p in pts for v in p)  # noqa: E731
        lines.append(f"{name}\t{int(upside_down)}\t{flat(quad)}\t{flat(region)}")
(ROOT / "testdata" / "strip_golden.tsv").write_text("\n".join(lines) + "\n")
print("\n".join(lines))
