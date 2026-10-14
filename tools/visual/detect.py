"""Find a sleeved MTG card in a photo and warp it to Scryfall `normal` size (488x680).

Tuned for the test photos: purple sleeve on a wooden table. The sleeve's saturated
purple ring is the most reliable cue, so the outer quad comes from that ring and the
card edge is found by walking inward across the ring until the purple ends.
"""

from dataclasses import dataclass

import cv2
import numpy as np

CARD_W, CARD_H = 488, 680
DET_H = 1000  # detection runs on a copy downscaled to this height

# OpenCV HSV (H in 0..180). Sleeve purple sits at H 120-140; wood is H 5-25.
PURPLE_LO = (105, 80, 40)
PURPLE_HI = (155, 255, 255)
ASPECT_RANGE = (0.62, 0.82)  # width/height; a card is 63/88 = 0.716
MIN_AREA_FRAC = 0.04


@dataclass
class Detection:
    ok: bool
    reason: str
    quad: np.ndarray | None = None        # 4x2 float32, full-res coords, TL TR BR BL
    outer_quad: np.ndarray | None = None  # sleeve edge, same convention
    inner_sides: int = 0                  # how many sides found the card edge inside the sleeve
    bbox: tuple[int, int, int, int] | None = None  # sleeve-region bbox (full res), even when partial


def _order(pts: np.ndarray) -> np.ndarray:
    pts = pts.reshape(4, 2).astype(np.float32)
    s = pts.sum(1)
    d = pts[:, 1] - pts[:, 0]
    return np.array([pts[np.argmin(s)], pts[np.argmin(d)], pts[np.argmax(s)], pts[np.argmax(d)]],
                    np.float32)


def _intersect(l1, l2) -> np.ndarray:
    (vx1, vy1, x1, y1), (vx2, vy2, x2, y2) = l1, l2
    a = np.array([[vx1, -vx2], [vy1, -vy2]], np.float64)
    b = np.array([x2 - x1, y2 - y1], np.float64)
    t = np.linalg.solve(a, b)[0]
    return np.array([x1 + t * vx1, y1 + t * vy1], np.float32)


def _rough_corners(pts: np.ndarray) -> np.ndarray:
    """Extreme points along the diagonals of the min-area rect frame."""
    (cx, cy), _, ang = cv2.minAreaRect(pts)
    th = np.deg2rad(ang)
    rot = np.array([[np.cos(th), np.sin(th)], [-np.sin(th), np.cos(th)]])
    local = (pts - [cx, cy]) @ rot.T
    corners = [pts[np.argmax(local @ np.array(d))] for d in ((-1, -1), (1, -1), (1, 1), (-1, 1))]
    return _order(np.array(corners))


def _fit_sides(pts: np.ndarray, corners: np.ndarray) -> list:
    """Fit one robust line per side, ignoring the rounded corners."""
    lines = []
    for i in range(4):
        a, b = corners[i], corners[(i + 1) % 4]
        seg = b - a
        length = np.linalg.norm(seg)
        u = seg / length
        n = np.array([-u[1], u[0]])
        rel = pts - a
        t = rel @ u / length
        dist = np.abs(rel @ n)
        sel = pts[(t > 0.15) & (t < 0.85) & (dist < 0.04 * length)]
        if len(sel) < 10:
            return []
        lines.append(cv2.fitLine(sel.astype(np.float32), cv2.DIST_HUBER, 0, 0.01, 0.01).ravel())
    return lines


def _quad_from_lines(lines) -> np.ndarray:
    # side i runs corner i -> corner i+1, so corner i is side (i-1) x side i
    return np.array([_intersect(lines[i - 1], lines[i]) for i in range(4)], np.float32)


def _inner_points(mask: np.ndarray, quad: np.ndarray, side: int, max_depth: int) -> np.ndarray:
    """Walk inward from the sleeve edge along one side; return where the purple ring ends."""
    a, b = quad[side], quad[(side + 1) % 4]
    centre = quad.mean(0)
    u = (b - a) / np.linalg.norm(b - a)
    n = np.array([-u[1], u[0]])
    if (centre - a) @ n < 0:
        n = -n
    h, w = mask.shape
    out = []
    for t in np.linspace(0.1, 0.9, 120):
        p0 = a + t * (b - a)
        ray = p0[None, :] + np.arange(max_depth)[:, None] * n[None, :]
        xi, yi = np.round(ray[:, 0]).astype(int), np.round(ray[:, 1]).astype(int)
        if xi.min() < 0 or yi.min() < 0 or xi.max() >= w or yi.max() >= h:
            continue
        vals = mask[yi, xi] > 0
        first = np.argmax(vals)
        if not vals[first] or first > 4:  # ring must start right at the outer edge
            continue
        # end of ring = first run of 3 non-purple pixels
        k = first
        while k + 3 < max_depth and (vals[k] or vals[k + 1] or vals[k + 2]):
            k += 1
        if k + 3 >= max_depth or k - first < 2:
            continue
        out.append(ray[k])
    return np.array(out, np.float32).reshape(-1, 2)


def detect(img: np.ndarray) -> Detection:
    h0, w0 = img.shape[:2]
    s = DET_H / h0
    sm = cv2.resize(img, None, fx=s, fy=s, interpolation=cv2.INTER_AREA)
    H, W = sm.shape[:2]
    hsv = cv2.cvtColor(cv2.GaussianBlur(sm, (5, 5), 0), cv2.COLOR_BGR2HSV)
    raw = cv2.inRange(hsv, PURPLE_LO, PURPLE_HI)
    closed = cv2.morphologyEx(raw, cv2.MORPH_CLOSE, np.ones((9, 9), np.uint8))

    contours, _ = cv2.findContours(closed, cv2.RETR_EXTERNAL, cv2.CHAIN_APPROX_NONE)
    if not contours:
        return Detection(False, "no sleeve-coloured region")
    # Pick by hull area: the ring is thin, so its pixel count can lose to purple card art.
    ring = max(contours, key=lambda c: cv2.contourArea(cv2.convexHull(c)))
    hull = cv2.convexHull(ring)
    x, y, bw, bh = cv2.boundingRect(hull)
    bbox = (int(x / s), int(y / s), int((x + bw) / s), int((y + bh) / s))
    if cv2.contourArea(hull) < MIN_AREA_FRAC * H * W:
        return Detection(False, "sleeve region too small", bbox=bbox)
    hp = hull[:, 0, :]
    if np.any((hp[:, 0] <= 2) | (hp[:, 0] >= W - 3) | (hp[:, 1] <= 2) | (hp[:, 1] >= H - 3)):
        return Detection(False, "sleeve touches image border (card cut off)", bbox=bbox)

    pts = ring[:, 0, :].astype(np.float32)
    lines = _fit_sides(pts, _rough_corners(pts))
    if not lines:
        return Detection(False, "could not fit four sides", bbox=bbox)
    outer = _quad_from_lines(lines)
    if not cv2.isContourConvex(outer.reshape(-1, 1, 2).astype(np.int32)):
        return Detection(False, "outer quad not convex", bbox=bbox)
    wid = (np.linalg.norm(outer[1] - outer[0]) + np.linalg.norm(outer[2] - outer[3])) / 2
    hei = (np.linalg.norm(outer[3] - outer[0]) + np.linalg.norm(outer[2] - outer[1])) / 2
    if not ASPECT_RANGE[0] <= wid / hei <= ASPECT_RANGE[1]:
        return Detection(False, f"aspect {wid / hei:.2f} outside card range", bbox=bbox)

    max_depth = int(0.08 * wid)
    inner_lines, found = [], 0
    thickness = []
    for i in range(4):
        ip = _inner_points(raw, outer, i, max_depth)
        if len(ip) >= 30:
            line = cv2.fitLine(ip, cv2.DIST_HUBER, 0, 0.01, 0.01).ravel()
            inner_lines.append(line)
            found += 1
            vx, vy, lx, ly = lines[i]
            thickness.append(np.median(np.abs((ip - [lx, ly]) @ np.array([-vy, vx]))))
        else:
            inner_lines.append(None)
    if found:
        # A side whose ring was unreadable (glare) gets the outer line moved inward by the
        # median ring thickness of the sides that worked.
        med = float(np.median(thickness))
        centre = outer.mean(0)
        for i in range(4):
            if inner_lines[i] is None:
                vx, vy, lx, ly = lines[i]
                n = np.array([-vy, vx])
                if (centre - [lx, ly]) @ n < 0:
                    n = -n
                inner_lines[i] = np.array([vx, vy, lx + med * n[0], ly + med * n[1]], np.float32)
        quad = _quad_from_lines(inner_lines)
    else:
        quad = outer
    return Detection(True, "ok", quad=quad / s, outer_quad=outer / s, inner_sides=found, bbox=bbox)


def warp(img: np.ndarray, quad: np.ndarray) -> np.ndarray:
    """Perspective-warp at 2x, then INTER_AREA down to 488x680 to avoid aliasing."""
    dst = np.array([[0, 0], [2 * CARD_W - 1, 0], [2 * CARD_W - 1, 2 * CARD_H - 1], [0, 2 * CARD_H - 1]],
                   np.float32)
    m = cv2.getPerspectiveTransform(quad.astype(np.float32), dst)
    big = cv2.warpPerspective(img, m, (2 * CARD_W, 2 * CARD_H), flags=cv2.INTER_LINEAR,
                              borderMode=cv2.BORDER_REPLICATE)
    return cv2.resize(big, (CARD_W, CARD_H), interpolation=cv2.INTER_AREA)
