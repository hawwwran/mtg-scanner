"""Card image hashes, shared by the database builder and the parity checks.

The Android app computes the same hashes on camera frames (CardHasher.kt). Both sides use
only OpenCV calls (same 5.0 C++ code in Python and on Android), so a given 488x680 card
image hashes to the same bits on both. Any change here must be mirrored in CardHasher.kt
and bumps HASH_VERSION, which invalidates every database built with the old version.

Two 256-bit hashes per card face, chosen in tools/visual/ (see its README):
- art: pHash of the art box. Separates card names by a wide margin.
- full: dHash of the whole card. Separates frame variants of the same art (regular vs
  extended art, borderless).
"""

import cv2
import numpy as np

HASH_VERSION = 1
CARD_W, CARD_H = 488, 680

# Art box in 488x680 card pixels (x 9-91 %, y 12.5-54.5 %), the same for every frame style.
# On non-standard frames (full art, sagas, planeswalkers) it covers different content, but
# identically on both sides. Integers so both implementations crop the same pixels.
ART_X0, ART_X1 = 44, 444
ART_Y0, ART_Y1 = 85, 371


def normalise(img_bgr: np.ndarray) -> np.ndarray:
    """Any card image to 488x680 BGR (Scryfall `normal` is already that size)."""
    if img_bgr.shape[:2] == (CARD_H, CARD_W):
        return img_bgr
    return cv2.resize(img_bgr, (CARD_W, CARD_H), interpolation=cv2.INTER_AREA)


def _bits_to_bytes(bits: np.ndarray) -> bytes:
    return np.packbits(bits.astype(np.uint8).ravel()).tobytes()


def dhash256(gray: np.ndarray) -> bytes:
    """16x16 horizontal gradient signs of a 17x16 area-downscaled image."""
    small = cv2.resize(gray, (17, 16), interpolation=cv2.INTER_AREA).astype(np.int16)
    return _bits_to_bytes(small[:, 1:] > small[:, :-1])


def phash256(gray: np.ndarray) -> bytes:
    """Signs of the 16x16 lowest DCT coefficients of a 64x64 image, against their median."""
    small = cv2.resize(gray, (64, 64), interpolation=cv2.INTER_AREA).astype(np.float32)
    low = cv2.dct(small)[:16, :16]
    return _bits_to_bytes(low > np.median(low))


def card_hashes(card_bgr: np.ndarray) -> tuple[bytes, bytes]:
    """(full, art) 32-byte hashes of a card image."""
    card = normalise(card_bgr)
    gray = cv2.cvtColor(card, cv2.COLOR_BGR2GRAY)
    return dhash256(gray), phash256(gray[ART_Y0:ART_Y1, ART_X0:ART_X1])


def hamming(a: bytes, b: bytes) -> int:
    return (int.from_bytes(a, "big") ^ int.from_bytes(b, "big")).bit_count()
