"""Visual-only printing identification experiment (no OCR).

Detects the card in each test photo, warps it to 488x680, and ranks every reference
printing (all of WHO plus all printings of the two test cards) with:
  pHash / dHash at 64 and 256 bits (full card, art crop), MobileNetV3-Large embedding
  (full, art), ORB+RANSAC.
Writes crops and overlays to out/, raw numbers to out/results.json and markdown tables to
out/results.md.

Run:  ../.venv/bin/python experiment.py
"""

import json
import multiprocessing as mp
import os
import time
from pathlib import Path

HERE = Path(__file__).resolve().parent
os.environ.setdefault("TORCH_HOME", str(HERE / "cache" / "torch"))

import cv2  # noqa: E402
import imagehash  # noqa: E402
import numpy as np  # noqa: E402
from PIL import Image  # noqa: E402

# torch is imported lazily (Embedder, main): spawned ORB workers re-import this module and
# should not each load it.

import detect  # noqa: E402
import refs as refs_mod  # noqa: E402

PHOTOS = HERE.parent.parent / "testdata" / "photos"
OUT = HERE / "out"
FEAT_CACHE = HERE / "cache" / "features"

TRUTH = {
    "IMG_20261014_200323": ("who", "311"),
    "IMG_20261014_200325": ("who", "311"),
    "IMG_20261014_200328": ("who", "311"),
    "IMG_20261014_200330": ("who", "311"),
    "IMG_20261014_200336": ("who", "311"),
    "IMG_20261014_200340": ("who", "285"),
    "IMG_20261014_200341": ("who", "285"),
    "IMG_20261014_200343": ("who", "285"),
    "IMG_20261014_200346": ("who", "285"),
}

# Art box of the modern (M15+) frame on a 488x680 image, inset a little so that a few
# pixels of warp error do not pull frame into the crop. Same fractions on both sides.
ART = (0.09, 0.125, 0.91, 0.545)  # x0, y0, x1, y1

# Two reference images count as the same picture (e.g. a surge-foil reprint that Scryfall
# shows with the regular scan) when their mean abs pixel difference at 122x170 is below this.
TWIN_MAD = 6.0

ORB_FEATURES = 1000
ORB_RATIO = 0.75
ORB_MIN_GOOD = 8
ORB_WORKERS = 3


def art_crop(card: np.ndarray) -> np.ndarray:
    h, w = card.shape[:2]
    x0, y0, x1, y1 = ART
    return card[int(y0 * h):int(y1 * h), int(x0 * w):int(x1 * w)]


def to_card_size(img: np.ndarray) -> np.ndarray:
    return cv2.resize(img, (detect.CARD_W, detect.CARD_H), interpolation=cv2.INTER_AREA)


# --- hashes ------------------------------------------------------------------------------

def _hash_bits(img_bgr: np.ndarray, fn, size: int) -> np.ndarray:
    pil = Image.fromarray(cv2.cvtColor(img_bgr, cv2.COLOR_BGR2RGB))
    return fn(pil, hash_size=size).hash.ravel().astype(np.uint8)


def make_hash_method(fn, size: int, use_art: bool):
    def feat(card):
        return _hash_bits(art_crop(card) if use_art else card, fn, size)

    def score(q, ref_mat):
        return -np.count_nonzero(ref_mat != q[None, :], axis=1)  # negated Hamming distance
    return feat, score


# --- CNN embedding -----------------------------------------------------------------------

class Embedder:
    MEAN = np.array([0.485, 0.456, 0.406], np.float32)
    STD = np.array([0.229, 0.224, 0.225], np.float32)

    def __init__(self):
        import torch
        import torchvision
        self.torch = torch
        w = torchvision.models.MobileNet_V3_Large_Weights.IMAGENET1K_V2
        m = torchvision.models.mobilenet_v3_large(weights=w).eval()
        self.body = torch.nn.Sequential(m.features, m.avgpool, torch.nn.Flatten())

    def prep(self, img_bgr: np.ndarray) -> np.ndarray:
        # Short side to 224, aspect kept; the network ends in global pooling so any size works.
        h, w = img_bgr.shape[:2]
        s = 224 / min(h, w)
        img = cv2.resize(img_bgr, (round(w * s), round(h * s)), interpolation=cv2.INTER_AREA)
        rgb = cv2.cvtColor(img, cv2.COLOR_BGR2RGB).astype(np.float32) / 255.0
        return ((rgb - self.MEAN) / self.STD).transpose(2, 0, 1)

    def __call__(self, img_bgr: np.ndarray) -> np.ndarray:
        with self.torch.inference_mode():
            x = self.torch.from_numpy(self.prep(img_bgr))[None]
            v = self.body(x)[0].numpy()
        return v / np.linalg.norm(v)


def make_cnn_method(emb: Embedder, use_art: bool):
    def feat(card):
        return emb(art_crop(card) if use_art else card)

    def score(q, ref_mat):
        return ref_mat @ q
    return feat, score


# --- ORB ---------------------------------------------------------------------------------

_orb = cv2.ORB_create(nfeatures=ORB_FEATURES)
_bf = cv2.BFMatcher(cv2.NORM_HAMMING)


def orb_feat(card: np.ndarray):
    kp, des = _orb.detectAndCompute(cv2.cvtColor(card, cv2.COLOR_BGR2GRAY), None)
    pts = np.array([k.pt for k in kp], np.float32).reshape(-1, 2)
    return pts, des


def orb_inliers(q, r) -> int:
    (qp, qd), (rp, rd) = q, r
    if qd is None or rd is None or len(qd) < 2 or len(rd) < 2:
        return 0
    good = [m for m, n in (p for p in _bf.knnMatch(qd, rd, k=2) if len(p) == 2)
            if m.distance < ORB_RATIO * n.distance]
    if len(good) < ORB_MIN_GOOD:
        return 0
    src = qp[[m.queryIdx for m in good]]
    dst = rp[[m.trainIdx for m in good]]
    _, mask = cv2.findHomography(src, dst, cv2.RANSAC, 5.0)
    return int(mask.sum()) if mask is not None else 0


_ORB_REFS: list = []
ORB_CACHE = FEAT_CACHE / "orb.npz"


def save_orb(feats: list) -> None:
    FEAT_CACHE.mkdir(parents=True, exist_ok=True)
    counts = np.array([len(p) for p, _ in feats])
    des = np.concatenate([d if d is not None else np.zeros((0, 32), np.uint8) for _, d in feats])
    np.savez(ORB_CACHE, counts=counts, pts=np.concatenate([p for p, _ in feats]), des=des)


def _init_orb_worker() -> None:
    # Workers are spawned, not forked: forking after OpenCV/torch thread pools started
    # deadlocked the children. So each worker loads the reference features from disk.
    cv2.setNumThreads(1)
    z = np.load(ORB_CACHE)
    # Read each array once: every z[key] access decompresses a fresh full copy, and slicing
    # per reference would keep 1225 such copies alive.
    counts, pts, des = z["counts"], z["pts"], z["des"]
    ends = np.cumsum(counts)
    starts = ends - counts
    _ORB_REFS[:] = [(pts[a:b], des[a:b] if b > a else None) for a, b in zip(starts, ends)]


def _orb_query(q_img: np.ndarray) -> tuple[np.ndarray, float]:
    """One query against every reference, single-threaded; returns (inliers, ms)."""
    t0 = time.perf_counter()
    qf = orb_feat(q_img)
    sc = np.array([orb_inliers(qf, rf) for rf in _ORB_REFS], np.float64)
    return sc, (time.perf_counter() - t0) * 1000


# --- reference features ------------------------------------------------------------------

def load_ref_images(refs: list[dict]) -> list[np.ndarray]:
    imgs = []
    for r in refs:
        img = cv2.imread(r["path"])
        if img.shape[:2] != (detect.CARD_H, detect.CARD_W):
            img = to_card_size(img)
        imgs.append(img)
    return imgs


def ref_matrix(name: str, refs: list[dict], imgs, feat) -> np.ndarray:
    FEAT_CACHE.mkdir(parents=True, exist_ok=True)
    path = FEAT_CACHE / f"{name}.npz"
    ids = np.array([r["id"] for r in refs])
    if path.exists():
        z = np.load(path)
        if np.array_equal(z["ids"], ids):
            return z["mat"]
    mat = np.stack([feat(im) for im in imgs])
    np.savez(path, ids=ids, mat=mat)
    return mat


def find_twins(imgs) -> list[set[int]]:
    """For each reference, the indices of other references with a near-identical image."""
    small = np.stack([cv2.resize(im, (122, 170), interpolation=cv2.INTER_AREA).astype(np.float32).ravel()
                      for im in imgs])
    twins = [set() for _ in imgs]
    for i in range(len(imgs)):
        mad = np.abs(small - small[i]).mean(axis=1)
        for j in np.nonzero(mad < TWIN_MAD)[0]:
            if j != i:
                twins[i].add(int(j))
    return twins


# --- evaluation --------------------------------------------------------------------------

def label(r: dict) -> str:
    return f"{r['set']}/{r['collector_number']} {r['name']}"


def evaluate(scores: np.ndarray, correct: int, twins: set[int], refs) -> dict:
    s_ok = scores[correct]
    better = int((scores > s_ok).sum())
    ties = int((scores == s_ok).sum()) - 1
    order = np.argsort(-scores, kind="stable")
    wrong = [i for i in order if i != correct]
    nontwin = [i for i in wrong if i not in twins]
    othername = [i for i in wrong if refs[i]["name"] != refs[correct]["name"]]
    w, nt, on = wrong[0], nontwin[0], othername[0]
    # Pessimistic about ties: a tie with any other image at the top counts as a miss.
    top_set = set(np.nonzero(scores == scores.max())[0].tolist())
    # Score distribution of other-name cards, for the large-database extrapolation: how many
    # standard deviations above the impostor mean the correct card and the best impostor sit.
    imp = scores[othername]
    mu, sd = imp.mean(), imp.std() + 1e-9
    return {
        "rank_best": better + 1,
        "rank_worst": better + ties + 1,
        "score": float(s_ok),
        "best_wrong": label(refs[w]),
        "best_wrong_is_twin": w in twins,
        "best_wrong_score": float(scores[w]),
        "margin": float(s_ok - scores[w]),
        "best_nontwin": label(refs[nt]),
        "best_nontwin_score": float(scores[nt]),
        "margin_nontwin": float(s_ok - scores[nt]),
        "best_othername": label(refs[on]),
        "best_othername_score": float(scores[on]),
        "margin_othername": float(s_ok - scores[on]),
        "z_correct": float((s_ok - mu) / sd),
        "z_best_impostor": float((scores[on] - mu) / sd),
        "top1_exact": better == 0 and ties == 0,
        "top1_twin_ok": top_set <= twins | {correct},
        "top1_name_ok": all(refs[i]["name"] == refs[correct]["name"] for i in top_set),
    }


def build_queries(photo_paths):
    """Return detection rows and (photo, variant, image) query tuples; saves crops to out/."""
    OUT.mkdir(parents=True, exist_ok=True)
    det_rows, queries = [], []
    for p in photo_paths:
        stem = p.stem
        img = cv2.imread(str(p))
        t0 = time.perf_counter()
        d = detect.detect(img)
        crop = detect.warp(img, d.quad) if d.ok else None
        det_ms = (time.perf_counter() - t0) * 1000
        det_rows.append({"photo": stem, "ok": d.ok, "reason": d.reason, "inner_sides": d.inner_sides,
                         "ms": det_ms})

        vis = img.copy()
        if d.outer_quad is not None:
            cv2.polylines(vis, [d.outer_quad.astype(np.int32)], True, (0, 255, 0), 8)
            cv2.polylines(vis, [d.quad.astype(np.int32)], True, (0, 0, 255), 8)
        if d.bbox is not None:
            x0, y0, x1, y1 = d.bbox
            cv2.rectangle(vis, (x0, y0), (x1, y1), (255, 0, 0), 4)
        cv2.imwrite(str(OUT / f"{stem}_det.jpg"), cv2.resize(vis, None, fx=0.25, fy=0.25,
                                                              interpolation=cv2.INTER_AREA))
        whole = to_card_size(img)
        cv2.imwrite(str(OUT / f"{stem}_whole.jpg"), whole)
        if d.ok:
            cv2.imwrite(str(OUT / f"{stem}_card.jpg"), crop)
            queries.append((stem, "card", crop))
        else:
            queries.append((stem, "whole", whole))
            if d.bbox is not None:
                x0, y0, x1, y1 = d.bbox
                bb = to_card_size(img[y0:y1, x0:x1])
                cv2.imwrite(str(OUT / f"{stem}_bbox.jpg"), bb)
                queries.append((stem, "bbox", bb))
        # Control: every detected photo also queried as the whole frame, to show what
        # detection buys.
        if d.ok:
            queries.append((stem, "whole-control", whole))
    return det_rows, queries


def main():
    refs = refs_mod.load_refs()
    idx = {(r["set"], r["collector_number"]): i for i, r in enumerate(refs)}
    print(f"{len(refs)} references")
    imgs = load_ref_images(refs)
    twins = find_twins(imgs)
    n_twinned = sum(1 for t in twins if t)
    who = [i for i, r in enumerate(refs) if r["set"] == "who"]
    n_who_twinned = sum(1 for i in who if twins[i])
    print(f"references with a near-identical twin: {n_twinned} ({n_who_twinned} of {len(who)} in WHO)")

    t0 = time.perf_counter()
    _ORB_REFS[:] = [orb_feat(im) for im in imgs]
    save_orb(_ORB_REFS)
    print(f"ref features orb: {time.perf_counter() - t0:.1f}s")

    cv2.setNumThreads(1)  # detection timings single-threaded, like the per-query ones
    det_rows, queries = build_queries([PHOTOS / f"{stem}.jpg" for stem in TRUTH])

    # ORB brute force is slow, so queries run in a few parallel processes; each one is still
    # single-threaded, which is what its reported time measures. Kept at 3 workers so the
    # run stays light on a shared machine; this runs before torch is loaded for the same reason.
    with mp.get_context("spawn").Pool(ORB_WORKERS, initializer=_init_orb_worker) as pool:
        orb_out = pool.map(_orb_query, [q for _, _, q in queries])

    import torch
    torch.set_num_threads(8)
    cv2.setNumThreads(8)
    emb = Embedder()
    methods = {}
    for size in (8, 16):  # 64-bit (imagehash default) and 256-bit
        for name, fn in (("phash", imagehash.phash), ("dhash", imagehash.dhash)):
            for art in (False, True):
                methods[f"{name}{size * size}_{'art' if art else 'full'}"] = make_hash_method(fn, size, art)
    for art in (False, True):
        methods[f"cnn_{'art' if art else 'full'}"] = make_cnn_method(emb, art)

    mats = {}
    for name, (feat, _) in methods.items():
        t0 = time.perf_counter()
        mats[name] = ref_matrix(name, refs, imgs, feat)
        print(f"ref features {name}: {mats[name].shape} in {time.perf_counter() - t0:.1f}s")

    # Per-query timings are single-threaded to stay comparable with a phone core budget.
    torch.set_num_threads(1)
    cv2.setNumThreads(1)
    results = []
    for (stem, variant, q_img), (orb_sc, orb_ms) in zip(queries, orb_out):
        correct = idx[TRUTH[stem]]
        row = {"photo": stem, "variant": variant, "methods": {}}
        for name, (feat, score) in methods.items():
            t0 = time.perf_counter()
            sc = score(feat(q_img), mats[name])
            ms = (time.perf_counter() - t0) * 1000
            row["methods"][name] = evaluate(sc.astype(np.float64), correct, twins[correct], refs) | {"ms": ms}
        row["methods"]["orb_full"] = evaluate(orb_sc, correct, twins[correct], refs) | {"ms": orb_ms}
        results.append(row)
        print(stem, variant, {k: (v["rank_best"], v["rank_worst"]) for k, v in row["methods"].items()})

    summary = {
        "n_refs": len(refs),
        "n_who": len(who),
        "n_twinned": n_twinned,
        "n_who_twinned": n_who_twinned,
        "twins_of_truth": {f"{s}/{c}": [label(refs[j]) for j in twins[idx[(s, c)]]]
                           for s, c in sorted(set(TRUTH.values()))},
        # Hash bits are stored one per byte here; on disk they pack 8 per byte.
        "feature_bytes": {name: int(mats[name].shape[1] // 8 if "hash" in name else mats[name][0].nbytes)
                          for name in mats}
        | {"orb_full": int(np.mean([(d.nbytes if d is not None else 0) + p.nbytes for p, d in _ORB_REFS]))},
    }
    (OUT / "results.json").write_text(json.dumps(
        {"summary": summary, "detection": det_rows, "results": results}, indent=1))
    (OUT / "results.md").write_text(render_md(summary, det_rows, results))
    print(f"wrote {OUT / 'results.md'}")


# --- report ------------------------------------------------------------------------------

def _hash_title(kind: str, bits: int, where: str) -> str:
    return f"{kind} {bits}-bit, {where} (Hamming distance; lower is better)"


METHOD_TITLES = {
    f"{k}{b}_{w}": _hash_title(k.replace("hash", "Hash"), b, "full card" if w == "full" else "art crop")
    for b in (64, 256) for k in ("phash", "dhash") for w in ("full", "art")
} | {
    "cnn_full": "MobileNetV3-Large embedding, full card (cosine; higher is better)",
    "cnn_art": "MobileNetV3-Large embedding, art crop (cosine; higher is better)",
    "orb_full": "ORB + ratio test + RANSAC homography, full card (inliers; higher is better)",
}


def _is_hash(name: str) -> bool:
    return "hash" in name


def _fmt(v: float, name: str) -> str:
    if _is_hash(name):
        return f"{-v:.0f}"
    return f"{v:.3f}" if name.startswith("cnn") else f"{v:.0f}"


def _margin(v: float, name: str) -> str:
    # Positive margin = correct printing beat the candidate, for every method.
    return f"{v:+.3f}" if name.startswith("cnn") else f"{v:+.0f}"


def _rank(m: dict) -> str:
    return str(m["rank_best"]) if m["rank_best"] == m["rank_worst"] else f"{m['rank_best']}-{m['rank_worst']}"


def render_md(summary, det_rows, results) -> str:
    out = ["## Detection results\n",
           "| photo | detected | note | card edge found on | ms |",
           "|---|---|---|---|---|"]
    for d in det_rows:
        sides = f"{d['inner_sides']}/4 sides" if d["ok"] else "-"
        out.append(f"| {d['photo'][-6:]} | {'yes' if d['ok'] else 'no'} | {d['reason']} | {sides} | "
                   f"{d['ms']:.0f} |")
    out.append("")

    prim = [r for r in results if r["variant"] in ("card", "whole")]
    det = [r for r in prim if r["variant"] == "card"]
    ctrl = [r for r in results if r["variant"] == "whole-control"]
    out += ["## Summary\n",
            "Primary query = warped card for the 7 detected photos, whole photo for the 2 that "
            "failed. `exact` = correct printing strictly first (ties count as misses); `twin ok` = "
            "first place is the correct printing or its same-image twin (the surge-foil reprint); "
            "`name ok` = first place has the right card name (any printing). "
            "Margins are medians over the 7 detected photos; positive = correct printing wins. "
            "`z` = score in standard deviations above the mean of all other-name references "
            "(median over detected photos).\n",
            "| method | exact | twin ok | name ok | margin vs other printing, different image | "
            "margin vs other card name | z correct | z best impostor | "
            "whole-photo control, twin ok | ms/query | bytes/entry |",
            "|---|---|---|---|---|---|---|---|---|---|---|"]
    for name in METHOD_TITLES:
        def med(key, rows=det):
            return float(np.median([r["methods"][name][key] for r in rows]))
        out.append(
            f"| {name} | {sum(r['methods'][name]['top1_exact'] for r in prim)}/9 | "
            f"{sum(r['methods'][name]['top1_twin_ok'] for r in prim)}/9 | "
            f"{sum(r['methods'][name]['top1_name_ok'] for r in prim)}/9 | "
            f"{_margin(med('margin_nontwin'), name)} | {_margin(med('margin_othername'), name)} | "
            f"{med('z_correct'):.1f} | {med('z_best_impostor'):.1f} | "
            f"{sum(r['methods'][name]['top1_twin_ok'] for r in ctrl)}/{len(ctrl)} | "
            f"{med('ms', prim):.1f} | {summary['feature_bytes'][name]} |")
    out.append("")

    for name, title in METHOD_TITLES.items():
        out += [f"## {title}\n",
                "| photo | input | rank | score | best wrong | score | margin | "
                "best different image | score | margin | ms |",
                "|---|---|---|---|---|---|---|---|---|---|---|"]
        for r in results:
            if r["variant"] == "whole-control":
                continue
            m = r["methods"][name]
            out.append(
                f"| {r['photo'][-6:]} | {r['variant']} | {_rank(m)} | {_fmt(m['score'], name)} | "
                f"{m['best_wrong']}{' (twin)' if m['best_wrong_is_twin'] else ''} | "
                f"{_fmt(m['best_wrong_score'], name)} | {_margin(m['margin'], name)} | "
                f"{m['best_nontwin']} | {_fmt(m['best_nontwin_score'], name)} | "
                f"{_margin(m['margin_nontwin'], name)} | {m['ms']:.1f} |")
        out.append("")
    return "\n".join(out)


if __name__ == "__main__":
    main()
