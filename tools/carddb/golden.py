"""Write testdata/hash_golden.tsv: Python hashes of testdata/refs/*.jpg.

The device test HashParityTest hashes the same files with CardHasher.kt and must get the
same bits; rerun this after any change to cardhash.py.
"""

from pathlib import Path

import cv2

import cardhash

ROOT = Path(__file__).resolve().parent.parent.parent
REFS = ROOT / "testdata" / "refs"

lines = ["file\tfull\tart"]
for path in sorted(REFS.glob("*.jpg")):
    full, art = cardhash.card_hashes(cv2.imread(str(path)))
    lines.append(f"{path.name}\t{full.hex()}\t{art.hex()}")
(ROOT / "testdata" / "hash_golden.tsv").write_text("\n".join(lines) + "\n")
print("\n".join(lines))
