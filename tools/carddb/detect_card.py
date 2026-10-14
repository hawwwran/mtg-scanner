"""Card outline candidates in a photo; reference implementation of CardDetector.kt.

Two sources, because neither works on every background:
- Closed contours: convex four-corner contours with a card's aspect. Fast and exact on
  plain backgrounds, but a dark sleeve often hides the card's black border, so the closed
  outline found is the card's inner frame; each one is also tried expanded by the measured
  inner-frame-to-card-edge offsets (FRAME_PRESETS).
- GrabCut: OpenCV's foreground segmentation seeded with "the card is roughly in the
  middle". Survives cluttered backgrounds (wood grain cuts every edge-based outline into
  pieces) but includes the sleeve, so it is also tried shrunk (SLEEVE_INSETS). Slower:
  a few hundred ms, so callers use it when the fast source found no good match.

Several candidates come back; the caller hashes each and keeps the best database match,
so this only has to make sure a good outline is among them.
"""

import math

import cv2
import numpy as np

import cardhash

DETECT_SIDE = 1000           # detection runs on a copy with this long side
MIN_AREA_FRAC = 0.05         # of the image
CARD_ASPECT = (0.62, 0.80)   # short/long side of a contour quad; a card is 63/88 = 0.716
GRABCUT_SIDE = 400           # GrabCut runs on a copy with this long side
GRABCUT_MARGIN = 0.06        # seed rectangle inset from the image border
GRABCUT_SEED = 12345         # GrabCut's k-means init draws from OpenCV's RNG
# 12, not the usual 4-5: with few iterations the result swung with the seed (134-197 bits
# against the right card on the same photo); 12 converged on all test photos.
GRABCUT_ITERATIONS = 12
MAX_CANDIDATES = 6

# Card edge relative to a detected inner frame: (left, top, right, bottom) as a fraction of
# the inner quad's width/height. Measured on the M15-frame test photos (tools/carddb README).
FRAME_PRESETS = [(0.08, 0.04, 0.08, 0.06)]
# Card edge inside a GrabCut outline that includes the sleeve, as a fraction per side.
SLEEVE_INSETS = [0.0, 0.035]


def _order(pts: np.ndarray) -> np.ndarray:
    """TL, TR, BR, BL of a portrait card: the short sides become top and bottom."""
    pts = pts.reshape(4, 2).astype(np.float32)
    s, d = pts.sum(1), pts[:, 1] - pts[:, 0]
    q = np.array([pts[np.argmin(s)], pts[np.argmin(d)], pts[np.argmax(s)], pts[np.argmax(d)]], np.float32)
    if np.linalg.norm(q[1] - q[0]) > np.linalg.norm(q[3] - q[0]):  # lying sideways
        q = q[[3, 0, 1, 2]]
    return q


def _aspect(q: np.ndarray) -> float:
    w = (np.linalg.norm(q[1] - q[0]) + np.linalg.norm(q[2] - q[3])) / 2
    h = (np.linalg.norm(q[3] - q[0]) + np.linalg.norm(q[2] - q[1])) / 2
    return min(w, h) / max(w, h)


def expand(q: np.ndarray, left: float, top: float, right: float, bottom: float) -> np.ndarray:
    """Grow a quad outward in its own perspective-corrected frame."""
    unit = np.array([[0, 0], [1, 0], [1, 1], [0, 1]], np.float32)
    m = cv2.getPerspectiveTransform(unit, q.astype(np.float32))
    grown = np.array([[-left, -top], [1 + right, -top], [1 + right, 1 + bottom], [-left, 1 + bottom]], np.float32)
    return cv2.perspectiveTransform(grown.reshape(-1, 1, 2), m).reshape(4, 2)


def _edges(gray: np.ndarray) -> np.ndarray:
    median = float(np.median(gray))
    return cv2.Canny(gray, 0.66 * median, 1.33 * median)


def _contour_quads(edges: np.ndarray) -> list[np.ndarray]:
    closed = cv2.morphologyEx(edges, cv2.MORPH_CLOSE, np.ones((5, 5), np.uint8))
    contours, _ = cv2.findContours(closed, cv2.RETR_LIST, cv2.CHAIN_APPROX_SIMPLE)
    min_area = MIN_AREA_FRAC * edges.shape[0] * edges.shape[1]
    found = []
    for c in contours:
        if cv2.contourArea(c) < min_area:
            continue
        q = _approx_quad(c)
        if q is not None and CARD_ASPECT[0] <= _aspect(q) <= CARD_ASPECT[1]:
            found.append((cv2.contourArea(q), q))
    found.sort(key=lambda t: -t[0])
    return [q for _, q in found]


def _dedupe(quads: list[np.ndarray], tolerance: float) -> list[np.ndarray]:
    kept: list[np.ndarray] = []
    for q in quads:
        if all(np.abs(q - k).max() > tolerance for k in kept):
            kept.append(q)
    return kept


def _approx_quad(contour: np.ndarray) -> np.ndarray | None:
    hull = cv2.convexHull(contour)
    perimeter = cv2.arcLength(hull, True)
    for eps in (0.02, 0.03, 0.04, 0.06):  # rounded corners and bumps need a looser fit
        approx = cv2.approxPolyDP(hull, eps * perimeter, True)
        if len(approx) == 4:
            return _order(approx)
    return None


def _round(x: float) -> int:
    """Half up, like CardDetector.kt; Python's round() goes to even at .5."""
    return math.floor(x + 0.5)


def _fit_sides(outline: np.ndarray, q: np.ndarray) -> np.ndarray:
    """Corners from a robust line through each side's outline points, instead of the four
    outline points approxPolyDP kept, which sit on mask noise (glare, sleeve edges). The
    outer 15 % of each side is skipped (rounded corners). Falls back to `q` on thin data."""
    # float64 like CardDetector.kt's doubles, so both keep the same points at the boundaries.
    pts = outline.reshape(-1, 2).astype(np.float64)
    q64 = q.astype(np.float64)
    lines = []
    for i in range(4):
        a, b = q64[i], q64[(i + 1) % 4]
        length = float(np.linalg.norm(b - a))
        u = (b - a) / length
        n = np.array([-u[1], u[0]])
        rel = pts - a
        t, off = rel @ u, np.abs(rel @ n)
        near = pts[(t > 0.15 * length) & (t < 0.85 * length) & (off < 0.04 * length)]
        if len(near) < 10:
            return q
        lines.append(cv2.fitLine(near.astype(np.float32), cv2.DIST_HUBER, 0, 0.01, 0.01).ravel().astype(np.float64))
    corners = []
    for i in range(4):
        (vx1, vy1, x1, y1), (vx2, vy2, x2, y2) = lines[i - 1], lines[i]
        det = vx1 * -vy2 - -vx2 * vy1
        if abs(det) < 1e-6:
            return q
        t = ((x2 - x1) * -vy2 - -vx2 * (y2 - y1)) / det
        corners.append([x1 + t * vx1, y1 + t * vy1])
    return _order(np.array(corners, np.float32))


def _scaled(img_bgr: np.ndarray, side: int) -> tuple[np.ndarray, float]:
    h, w = img_bgr.shape[:2]
    scale = min(1.0, side / max(h, w))
    return cv2.resize(img_bgr, (_round(w * scale), _round(h * scale)), interpolation=cv2.INTER_AREA), scale


def contour_candidates(img_bgr: np.ndarray) -> list[np.ndarray]:
    """Fast source: closed outlines and their inner-frame expansions, full-res coords."""
    small, scale = _scaled(img_bgr, DETECT_SIDE)
    edges = _edges(cv2.GaussianBlur(cv2.cvtColor(small, cv2.COLOR_BGR2GRAY), (5, 5), 0))
    quads = []
    for q in _contour_quads(edges)[:2]:
        quads.append(q)
        quads.extend(expand(q, *preset) for preset in FRAME_PRESETS)
    quads = _dedupe(quads, 0.01 * math.hypot(*small.shape[:2]))
    return [q / scale for q in quads[:MAX_CANDIDATES]]


def grabcut_candidates(img_bgr: np.ndarray) -> list[np.ndarray]:
    """Slow source: the foreground outline and its sleeve insets, full-res coords."""
    small, scale = _scaled(img_bgr, GRABCUT_SIDE)
    h, w = small.shape[:2]
    rect = (_round(w * GRABCUT_MARGIN), _round(h * GRABCUT_MARGIN),
            _round(w * (1 - 2 * GRABCUT_MARGIN)), _round(h * (1 - 2 * GRABCUT_MARGIN)))
    mask = np.zeros((h, w), np.uint8)
    bg, fg = np.zeros((1, 65), np.float64), np.zeros((1, 65), np.float64)
    cv2.setRNGSeed(GRABCUT_SEED)
    cv2.grabCut(small, mask, rect, bg, fg, GRABCUT_ITERATIONS, cv2.GC_INIT_WITH_RECT)
    fg_mask = np.where((mask == cv2.GC_FGD) | (mask == cv2.GC_PR_FGD), 255, 0).astype(np.uint8)
    fg_mask = cv2.morphologyEx(fg_mask, cv2.MORPH_OPEN, np.ones((5, 5), np.uint8))
    contours, _ = cv2.findContours(fg_mask, cv2.RETR_EXTERNAL, cv2.CHAIN_APPROX_NONE)
    if not contours:
        return []
    outline = max(contours, key=cv2.contourArea)
    q = _approx_quad(outline)
    if q is None:
        return []
    q = _fit_sides(outline, q)
    if not CARD_ASPECT[0] <= _aspect(q) <= CARD_ASPECT[1]:
        return []
    return [expand(q, -i, -i, -i, -i) / scale for i in SLEEVE_INSETS]


def warp(img_bgr: np.ndarray, quad: np.ndarray) -> np.ndarray:
    """Card at 488x680. Warped at 2x then area-downscaled, which averages like INTER_AREA
    would (warpPerspective has no area interpolation)."""
    w2, h2 = cardhash.CARD_W * 2, cardhash.CARD_H * 2
    dst = np.array([[0, 0], [w2 - 1, 0], [w2 - 1, h2 - 1], [0, h2 - 1]], np.float32)
    m = cv2.getPerspectiveTransform(quad.astype(np.float32), dst)
    big = cv2.warpPerspective(img_bgr, m, (w2, h2), flags=cv2.INTER_LINEAR)
    return cv2.resize(big, (cardhash.CARD_W, cardhash.CARD_H), interpolation=cv2.INTER_AREA)
