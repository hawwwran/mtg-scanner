"""Card outline candidates in a photo; reference implementation of CardDetector.kt.

Three sources, because none works on every photo:
- Closed contours: convex four-corner contours with a card's aspect. Fast and exact on
  plain backgrounds, but a dark sleeve often hides the card's black border, so the closed
  outline found is the card's inner frame; each one is also tried expanded by the measured
  inner-frame-to-card-edge offsets (FRAME_PRESETS).
- Lines: straight segments (LSD) merged into lines and assembled into card-shaped quads.
  Survives gaps in the outline that leave no closed contour: glare on a sleeve, an object
  touching the card. Ranked by size, since the sleeve, the card edge and its inner frame are
  the largest well-drawn rectangles and boxes inside the card (art, text) smaller ones.
- GrabCut: OpenCV's foreground segmentation seeded with "the card is roughly in the
  middle". Survives cluttered backgrounds (wood grain cuts every edge-based outline into
  pieces) but includes the sleeve, so it is also tried shrunk (SLEEVE_INSETS). Slower:
  a few hundred ms, so callers use it when the fast sources (contours + lines) found no
  good match.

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

# Card edge relative to a detected inner frame: (left, top, right, bottom) as a fraction of
# the inner quad's width/height. Measured on the M15-frame test photos (tools/carddb README).
FRAME_PRESETS = [(0.08, 0.04, 0.08, 0.06)]
# Card edge inside a GrabCut outline that includes the sleeve, as a fraction per side.
SLEEVE_INSETS = [0.0, 0.035]

# Line source: straight segments (LSD) merged into lines, near-parallel pairs of lines
# combined into card-shaped quads. Unlike closed contours it survives gaps in the outline
# (glare on a sleeve, an object touching the card).
LSD_MIN_SEGMENT = 0.025      # of the long side
MERGE_ANGLE = math.radians(2.0)
MERGE_DISTANCE = 4.0         # px at DETECT_SIDE
MIN_LINE_SUPPORT = 0.06      # summed segment length, of the long side
MAX_LINES = 40
PARALLEL = math.radians(8)
PERPENDICULAR = math.radians(15)
MIN_CARD_SIDE = 0.12         # of the long side
# Line separations measured at the lines' middles only approximate a tilted card's aspect;
# the corners are checked exactly afterwards.
PAIR_ASPECT_SLACK = 0.05
MIN_SIDE_COVER = 0.3         # each side's share covered by segments
MIN_MEAN_COVER = 0.5
# The largest quads (sleeve, card edge, inner frame) plus the best-drawn ones, so a grid of
# card slots (a binder page) whose blocks have a card's aspect can't crowd out the card.
LINE_QUADS_BY_AREA = 4
LINE_QUADS_BY_COVER = 4


def _cyclic_order(corners) -> np.ndarray:
    """TL, TR, BR, BL of a portrait card from corners already in cyclic order (either
    direction), as every source produces them. Picking corners by coordinate extremes
    instead can take one corner twice for a card near 45°. float64, like CardDetector.kt."""
    p = np.asarray(corners, np.float64).reshape(4, 2)
    if _signed_area(p) < 0:  # counter-clockwise on screen (y down)
        p = p[::-1]
    p = np.roll(p, -int(np.argmin(p[:, 0] + p[:, 1])), axis=0)
    if np.linalg.norm(p[1] - p[0]) > np.linalg.norm(p[3] - p[0]):  # lying sideways
        p = p[[3, 0, 1, 2]]
    return p


def _signed_area(p: np.ndarray) -> float:
    return sum(p[i, 0] * p[(i + 1) % 4, 1] - p[(i + 1) % 4, 0] * p[i, 1] for i in range(4)) / 2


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
            found.append((abs(_signed_area(q)), q))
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
            return _cyclic_order(approx)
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
    return _cyclic_order(corners)


class _Line:
    """Segments sharing one infinite line: direction angle theta in [0, pi) and offset rho
    along the normal (-sin, cos); `spans` are the segments' extents along the direction."""

    def __init__(self, theta: float, rho: float):
        self.theta, self.rho = theta, rho
        self.spans: list[tuple[float, float]] = []
        self.support = 0.0

    def along(self, x: float, y: float) -> float:
        return x * math.cos(self.theta) + y * math.sin(self.theta)

    def across(self, x: float, y: float) -> float:
        return -x * math.sin(self.theta) + y * math.cos(self.theta)

    def middle(self) -> tuple[float, float]:
        """The point halfway along the segments' overall extent."""
        t = (self.spans[0][0] + max(s1 for _, s1 in self.spans)) / 2
        c, s = math.cos(self.theta), math.sin(self.theta)
        return t * c - self.rho * s, t * s + self.rho * c


def _angle_between(a: float, b: float) -> float:
    d = abs(a - b) % math.pi
    return min(d, math.pi - d)


def _merged_lines(gray: np.ndarray) -> list[_Line]:
    long_side = max(gray.shape)
    found = cv2.createLineSegmentDetector().detect(gray)[0]
    segs = [] if found is None else [tuple(map(float, s)) for s in found.reshape(-1, 4)]
    segs.sort(key=lambda s: -math.hypot(s[2] - s[0], s[3] - s[1]))
    lines: list[_Line] = []
    for x1, y1, x2, y2 in segs:
        length = math.hypot(x2 - x1, y2 - y1)
        if length < LSD_MIN_SEGMENT * long_side:
            break  # sorted: the rest are shorter
        theta = math.atan2(y2 - y1, x2 - x1) % math.pi
        mx, my = (x1 + x2) / 2, (y1 + y2) / 2
        home = next((ln for ln in lines if _angle_between(theta, ln.theta) < MERGE_ANGLE
                     and abs(ln.across(mx, my) - ln.rho) < MERGE_DISTANCE), None)
        if home is None:
            home = _Line(theta, 0.0)
            home.rho = home.across(mx, my)
            lines.append(home)
        a, b = home.along(x1, y1), home.along(x2, y2)
        home.spans.append((min(a, b), max(a, b)))
        home.support += length
    lines = [ln for ln in lines if ln.support >= MIN_LINE_SUPPORT * long_side]
    lines.sort(key=lambda ln: -ln.support)
    lines = lines[:MAX_LINES]
    for ln in lines:
        ln.spans.sort()
    return lines


def _separation(a: _Line, b: _Line) -> float:
    """Distance between two near-parallel lines where they are, not at the image origin:
    sides converging in perspective are closer at one end."""
    return (abs(a.across(*b.middle()) - a.rho) + abs(b.across(*a.middle()) - b.rho)) / 2


def _intersection(a: _Line, b: _Line) -> tuple[float, float] | None:
    # Solve across_a(p) = rho_a, across_b(p) = rho_b.
    a11, a12 = -math.sin(a.theta), math.cos(a.theta)
    b11, b12 = -math.sin(b.theta), math.cos(b.theta)
    det = a11 * b12 - a12 * b11
    if abs(det) < 1e-9:
        return None
    return (a.rho * b12 - a12 * b.rho) / det, (a11 * b.rho - a.rho * b11) / det


def _cover(line: _Line, p: tuple[float, float], q: tuple[float, float]) -> float:
    """Share of the side p-q (lying on `line`) that the line's segments cover."""
    t0, t1 = sorted((line.along(*p), line.along(*q)))
    if t1 - t0 < 1:
        return 0.0
    covered, end = 0.0, -math.inf
    for s0, s1 in line.spans:  # sorted by _merged_lines
        a, b = max(s0, t0, end), min(s1, t1)
        if b > a:
            covered += b - a
            end = b
    return covered / (t1 - t0)


def _line_quads(gray: np.ndarray) -> list[np.ndarray]:
    """Card-shaped quads whose four sides are well covered by segments: the largest (the
    sleeve, card edge and inner frame are the largest such rectangles, boxes inside the card
    such as art and text box smaller ones) and the best-drawn."""
    h, w = gray.shape
    long_side = max(h, w)
    lines = _merged_lines(gray)
    pairs = [(a, b, _separation(a, b)) for i, a in enumerate(lines) for b in lines[i + 1:]
             if _angle_between(a.theta, b.theta) < PARALLEL]
    pairs = [p for p in pairs if p[2] >= MIN_CARD_SIDE * long_side]
    found = []
    for i, (a, b, s1) in enumerate(pairs):
        for c, d, s2 in pairs[i + 1:]:
            if abs(_angle_between(a.theta, c.theta) - math.pi / 2) > PERPENDICULAR:
                continue
            ratio = min(s1, s2) / max(s1, s2)
            if not CARD_ASPECT[0] - PAIR_ASPECT_SLACK <= ratio <= CARD_ASPECT[1] + PAIR_ASPECT_SLACK:
                continue
            corners = [_intersection(a, c), _intersection(c, b), _intersection(b, d), _intersection(d, a)]
            if any(p is None for p in corners):
                continue
            slack = 0.02 * long_side
            if any(not (-slack <= x <= w + slack and -slack <= y <= h + slack) for x, y in corners):
                continue
            covers = [_cover(c, corners[0], corners[1]), _cover(b, corners[1], corners[2]),
                      _cover(d, corners[2], corners[3]), _cover(a, corners[3], corners[0])]
            if min(covers) < MIN_SIDE_COVER or sum(covers) / 4 < MIN_MEAN_COVER:
                continue
            q = _cyclic_order(corners)
            if CARD_ASPECT[0] <= _aspect(q) <= CARD_ASPECT[1]:
                found.append((abs(_signed_area(q)), sum(covers) / 4, q))
    tolerance = 0.01 * math.hypot(h, w)
    by_area = _dedupe([q for _, _, q in sorted(found, key=lambda t: -t[0])], tolerance)[:LINE_QUADS_BY_AREA]
    by_cover = _dedupe([q for _, _, q in sorted(found, key=lambda t: -t[1])], tolerance)[:LINE_QUADS_BY_COVER]
    return _dedupe(by_area + by_cover, tolerance)


def _scaled(img_bgr: np.ndarray, side: int) -> tuple[np.ndarray, float]:
    h, w = img_bgr.shape[:2]
    scale = min(1.0, side / max(h, w))
    return cv2.resize(img_bgr, (_round(w * scale), _round(h * scale)), interpolation=cv2.INTER_AREA), scale


def fast_candidates(img_bgr: np.ndarray) -> list[np.ndarray]:
    """Fast sources: closed outlines with their inner-frame expansions, then line quads;
    full-res coords."""
    small, scale = _scaled(img_bgr, DETECT_SIDE)
    gray = cv2.cvtColor(small, cv2.COLOR_BGR2GRAY)
    edges = _edges(cv2.GaussianBlur(gray, (5, 5), 0))
    quads = []
    for q in _contour_quads(edges)[:2]:
        quads.append(q)
        quads.extend(expand(q, *preset) for preset in FRAME_PRESETS)
    quads.extend(_line_quads(gray))
    quads = _dedupe(quads, 0.01 * math.hypot(*small.shape[:2]))
    return [q / scale for q in quads]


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


# The bottom-left strip OCR reads the collector line from (CardDetector.bottomLeftRegion /
# bottomLeftStrip, VisualMatcher.bottomLeftStrip): the card's lowest 14 % and 2 % below it, its
# left 60 %; twice its size in the photo, 600-1400 px wide, height to its shape (a card is 63 x 88 mm).
STRIP_HEIGHT, STRIP_BELOW, STRIP_SKIP_RIGHT = 0.14, 0.02, 0.40
STRIP_ASPECT = (STRIP_HEIGHT + STRIP_BELOW) * 88 / ((1 - STRIP_SKIP_RIGHT) * 63)
STRIP_MIN_W, STRIP_MAX_W = 600, 1400


def bottom_left_region(quad: np.ndarray, upside_down: bool) -> np.ndarray:
    q = np.asarray(quad, dtype=np.float32)
    if upside_down:
        return expand(q, -STRIP_SKIP_RIGHT, STRIP_BELOW, 0.0, -(1 - STRIP_HEIGHT))
    return expand(q, 0.0, -(1 - STRIP_HEIGHT), -STRIP_SKIP_RIGHT, STRIP_BELOW)


def bottom_left_strip(img_bgr: np.ndarray, region: np.ndarray, upside_down: bool) -> np.ndarray:
    r = np.asarray(region, dtype=np.float32)
    w = int(min(max(2 * float(np.hypot(*(r[1] - r[0]))), STRIP_MIN_W), STRIP_MAX_W))
    h = int(w * STRIP_ASPECT)
    dst = np.array([[0, 0], [w - 1, 0], [w - 1, h - 1], [0, h - 1]], dtype=np.float32)
    m = cv2.getPerspectiveTransform(r, dst)
    strip = cv2.warpPerspective(img_bgr, m, (w, h), flags=cv2.INTER_CUBIC)
    return cv2.rotate(strip, cv2.ROTATE_180) if upside_down else strip


def warp(img_bgr: np.ndarray, quad: np.ndarray) -> np.ndarray:
    """Card at 488x680. Warped at 2x then area-downscaled, which averages like INTER_AREA
    would (warpPerspective has no area interpolation)."""
    w2, h2 = cardhash.CARD_W * 2, cardhash.CARD_H * 2
    dst = np.array([[0, 0], [w2 - 1, 0], [w2 - 1, h2 - 1], [0, h2 - 1]], np.float32)
    m = cv2.getPerspectiveTransform(quad.astype(np.float32), dst)
    big = cv2.warpPerspective(img_bgr, m, (w2, h2), flags=cv2.INTER_LINEAR)
    return cv2.resize(big, (cardhash.CARD_W, cardhash.CARD_H), interpolation=cv2.INTER_AREA)
