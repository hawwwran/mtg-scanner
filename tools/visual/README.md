# Visual printing match experiment

Can purely visual matching (no OCR) identify the exact printing of a card from a phone photo?
Measured on the 9 Sungrass Prairie / Glacial Fortress photos in `testdata/photos/` against
1225 Scryfall reference images.

## Run

```
cd tools
python3 -m venv .venv
.venv/bin/pip install opencv-python-headless numpy pillow imagehash
.venv/bin/pip install torch torchvision --index-url https://download.pytorch.org/whl/cpu
cd visual
../.venv/bin/python experiment.py
```

The first run downloads the reference set into `cache/` (about 106 MB; API calls spaced 100 ms,
images fetched one at a time) and the MobileNetV3 weights into `cache/torch/`. Later runs make
no network calls. A full run takes about 4 minutes, most of it brute-force ORB in 3 worker
processes. `python3 refs.py` fetches only the references (stdlib, no venv needed).

Computed features are cached in `cache/features/` and checked only against the reference ids.
After changing the art-crop box, a hash size or the model, delete `cache/features/` first.

- `refs.py`: Scryfall search + image cache, `cache/refs.json` is the reference index.
- `detect.py`: card detection and perspective warp to 488x680.
- `experiment.py`: methods, evaluation, report.
- `out/`: `*_card.jpg` warped crops, `*_det.jpg` overlays (green = sleeve edge, red = card
  edge, blue = sleeve-region box), `*_whole.jpg` / `*_bbox.jpg` fallback inputs,
  `results.json`, and `results.md` (the tables below, regenerated on every run).

Only the 9 photos listed in `TRUTH` are evaluated; the Quirion Ranger photos added later are not
part of this reference set.

## Reference set

1225 printings: the 1178 that `e:who` returns with `unique=prints`, plus the 24 other printings
of Sungrass Prairie and 23 of Glacial Fortress. Inside WHO each test card has three siblings:
the extended-art printing (who/521, who/501), the surge-foil reprint (who/902, who/876) and the
surge-foil extended art (who/1112, who/1092).

Scryfall shows each surge-foil reprint with the same scan as the regular printing (who/285 vs
who/876: mean absolute pixel difference 1.7 of 255). 1141 of the 1225 references (1118 of 1178
WHO printings) have such a twin (difference below 6/255 at 122x170). No image method can
separate a twin pair, so the tables mark them "(twin)" and the summary counts "exact" and
"twin ok" separately.

## Detection

The sleeve's saturated purple border is segmented in HSV on a copy 1000 px high. Four lines
are fitted with a Huber loss through the ring's outer contour, skipping the rounded corners.
Each side is then walked inward along 120 rays until the purple ends, and four lines through
those points give the card edge. Aspect (0.62-0.82) and area checks reject non-card shapes,
and a ring touching the image border is rejected as a cut-off card. The quad is warped at 2x
and area-downscaled to 488x680. All 7 crops were checked by eye: every edge sits on the card's
own black border, not the sleeve. This relies on the sleeve colour. Unsleeved cards or other
sleeve colours need a different cue, such as edges of the card's black border.

The 2 failures are the expected ones. 200336 is the close-up of the bottom part of the card
and 200343 has the card running off the right edge. For those two, every method also ran on
two fallbacks: `whole` (the whole photo resized to 488x680) and `bbox` (the bounding box of the
visible sleeve region, resized to 488x680).

## Methods

Both sides go through the same code: a 488x680 BGR image (Scryfall `normal` as downloaded,
photo as warped), the same resize calls and the same colour conversion.

- pHash / dHash: `imagehash` on the RGB image. 64-bit (`hash_size=8`, the default) and 256-bit
  (`hash_size=16`). Full card, and art crop at fixed fractions x 0.09-0.91, y 0.125-0.545.
- CNN: torchvision MobileNetV3-Large, ImageNet weights (IMAGENET1K_V2), the 960-d pooled
  features before the classifier, L2-normalised, cosine similarity. Short side resized to 224
  (aspect kept), ImageNet mean/std. Full card and the same art crop.
- ORB: 1000 features on grayscale 488x680, brute-force Hamming kNN, ratio test 0.75, RANSAC
  homography (5 px). Score = inlier count, 0 if fewer than 8 good matches.

Per-query time is single-threaded on a desktop x86 core (an Android build was running at the
same time), for one query against all 1225 references, detection excluded. It covers the
query's feature extraction plus scoring every reference.

How to read the tables: rank is a range when scores tie (best-worst). "best wrong" is the
top-scoring other printing, usually the twin. "best different image" is the top-scoring printing
that is not a twin. Margin = correct score minus that candidate's score, so positive means the
correct printing wins (in bits for hashes). The `z` columns in the summary place the correct
card and the best other-name card in standard deviations above the mean score of all ~1190
other-name references. They feed the large-database estimate in the conclusion.

## Detection results

| photo | detected | note | card edge found on | ms |
|---|---|---|---|---|
| 200323 | yes | ok | 4/4 sides | 53 |
| 200325 | yes | ok | 4/4 sides | 41 |
| 200328 | yes | ok | 4/4 sides | 46 |
| 200330 | yes | ok | 4/4 sides | 51 |
| 200336 | no | sleeve touches image border (card cut off) | - | 15 |
| 200340 | yes | ok | 4/4 sides | 41 |
| 200341 | yes | ok | 4/4 sides | 45 |
| 200343 | no | sleeve touches image border (card cut off) | - | 16 |
| 200346 | yes | ok | 4/4 sides | 40 |

## Summary

Primary query = warped card for the 7 detected photos, whole photo for the 2 that failed. `exact` = correct printing strictly first (ties count as misses); `twin ok` = first place is the correct printing or its same-image twin (the surge-foil reprint); `name ok` = first place has the right card name (any printing). Margins are medians over the 7 detected photos; positive = correct printing wins. `z` = score in standard deviations above the mean of all other-name references (median over detected photos).

| method | exact | twin ok | name ok | margin vs other printing, different image | margin vs other card name | z correct | z best impostor | whole-photo control, twin ok | ms/query | bytes/entry |
|---|---|---|---|---|---|---|---|---|---|---|
| phash64_full | 1/9 | 2/9 | 2/9 | +0 | +0 | 2.7 | 2.7 | 0/7 | 4.1 | 8 |
| phash64_art | 1/9 | 1/9 | 7/9 | +0 | +6 | 4.5 | 3.3 | 0/7 | 1.6 | 8 |
| dhash64_full | 0/9 | 5/9 | 5/9 | +1 | +1 | 3.4 | 2.9 | 0/7 | 3.0 | 8 |
| dhash64_art | 2/9 | 2/9 | 6/9 | +0 | +5 | 4.1 | 2.9 | 0/7 | 1.3 | 8 |
| phash256_full | 1/9 | 7/9 | 7/9 | +16 | +22 | 4.9 | 2.6 | 0/7 | 4.2 | 32 |
| phash256_art | 0/9 | 1/9 | 7/9 | +0 | +64 | 11.0 | 3.0 | 0/7 | 1.9 | 32 |
| dhash256_full | 4/9 | 7/9 | 7/9 | +17 | +34 | 5.9 | 2.6 | 0/7 | 4.0 | 32 |
| dhash256_art | 2/9 | 3/9 | 7/9 | +0 | +49 | 8.0 | 3.0 | 0/7 | 1.6 | 32 |
| cnn_full | 4/9 | 8/9 | 9/9 | +0.069 | +0.116 | 4.0 | 2.6 | 6/7 | 36.1 | 3840 |
| cnn_art | 5/9 | 5/9 | 7/9 | +0.003 | +0.351 | 7.3 | 3.3 | 0/7 | 35.3 | 3840 |
| orb_full | 5/9 | 9/9 | 9/9 | +25 | +200 | 66.0 | 7.4 | 7/7 | 19123.7 | 39990 |

## pHash 64-bit, full card (Hamming distance; lower is better)

| photo | input | rank | score | best wrong | score | margin | best different image | score | margin | ms |
|---|---|---|---|---|---|---|---|---|---|---|
| 200323 | card | 1-7 | 16 | who/30 The War Games | 16 | +0 | who/30 The War Games | 16 | +0 | 135.2 |
| 200325 | card | 13-52 | 18 | who/283 Furycalm Snarl | 14 | -4 | who/283 Furycalm Snarl | 14 | -4 | 4.0 |
| 200328 | card | 1 | 14 | who/170 Ace's Baseball Bat | 16 | +2 | who/170 Ace's Baseball Bat | 16 | +2 | 4.0 |
| 200330 | card | 1-6 | 16 | who/58 Time Beetle | 16 | +0 | who/58 Time Beetle | 16 | +0 | 4.1 |
| 200336 | whole | 52-176 | 30 | who/571 Bowie Base One | 22 | -8 | who/571 Bowie Base One | 22 | -8 | 4.0 |
| 200336 | bbox | 558-841 | 26 | who/422 Kate Stewart | 16 | -10 | who/422 Kate Stewart | 16 | -10 | 4.0 |
| 200340 | card | 17-50 | 16 | who/32 Wilfred Mott | 12 | -4 | who/32 Wilfred Mott | 12 | -4 | 4.1 |
| 200341 | card | 3-20 | 14 | who/330 War Room | 12 | -2 | who/330 War Room | 12 | -2 | 4.1 |
| 200343 | whole | 34-104 | 26 | who/2 The Fourth Doctor | 22 | -4 | who/2 The Fourth Doctor | 22 | -4 | 4.1 |
| 200343 | bbox | 518-788 | 24 | who/905 Temple of Deceit | 14 | -10 | who/905 Temple of Deceit | 14 | -10 | 4.1 |
| 200346 | card | 1-2 | 12 | who/876 Glacial Fortress (twin) | 12 | +0 | who/4 The Thirteenth Doctor | 14 | +2 | 4.0 |

## pHash 64-bit, art crop (Hamming distance; lower is better)

| photo | input | rank | score | best wrong | score | margin | best different image | score | margin | ms |
|---|---|---|---|---|---|---|---|---|---|---|
| 200323 | card | 1-4 | 10 | who/521 Sungrass Prairie | 10 | +0 | who/521 Sungrass Prairie | 10 | +0 | 1.3 |
| 200325 | card | 1-4 | 16 | who/521 Sungrass Prairie | 16 | +0 | who/521 Sungrass Prairie | 16 | +0 | 1.5 |
| 200328 | card | 4 | 18 | who/521 Sungrass Prairie | 16 | -2 | who/521 Sungrass Prairie | 16 | -2 | 1.6 |
| 200330 | card | 1 | 6 | who/521 Sungrass Prairie | 8 | +2 | who/521 Sungrass Prairie | 8 | +2 | 1.6 |
| 200336 | whole | 62-189 | 26 | who/570 Besieged Viking Village | 18 | -8 | who/570 Besieged Viking Village | 18 | -8 | 1.6 |
| 200336 | bbox | 655-915 | 32 | who/261 Choked Estuary | 20 | -12 | who/261 Choked Estuary | 20 | -12 | 1.9 |
| 200340 | card | 1-4 | 12 | who/501 Glacial Fortress | 12 | +0 | who/501 Glacial Fortress | 12 | +0 | 1.8 |
| 200341 | card | 1-4 | 14 | who/501 Glacial Fortress | 14 | +0 | who/501 Glacial Fortress | 14 | +0 | 1.7 |
| 200343 | whole | 909-1060 | 36 | who/116 Blink | 20 | -16 | who/116 Blink | 20 | -16 | 1.9 |
| 200343 | bbox | 124-230 | 28 | who/297 River of Tears | 20 | -8 | who/297 River of Tears | 20 | -8 | 1.6 |
| 200346 | card | 1-4 | 10 | who/501 Glacial Fortress | 10 | +0 | who/501 Glacial Fortress | 10 | +0 | 1.5 |

## dHash 64-bit, full card (Hamming distance; lower is better)

| photo | input | rank | score | best wrong | score | margin | best different image | score | margin | ms |
|---|---|---|---|---|---|---|---|---|---|---|
| 200323 | card | 1-2 | 13 | who/902 Sungrass Prairie (twin) | 13 | +0 | who/749 The Master, Gallifrey's End | 14 | +1 | 2.5 |
| 200325 | card | 3-4 | 14 | who/874 Furycalm Snarl | 12 | -2 | who/874 Furycalm Snarl | 12 | -2 | 2.9 |
| 200328 | card | 2-4 | 12 | who/797 Day of Destiny | 11 | -1 | who/797 Day of Destiny | 11 | -1 | 2.9 |
| 200330 | card | 1-2 | 12 | who/902 Sungrass Prairie (twin) | 12 | +0 | who/764 The Sixth Doctor | 13 | +1 | 3.3 |
| 200336 | whole | 369-496 | 29 | who/582 Fixed Point in Time | 19 | -10 | who/582 Fixed Point in Time | 19 | -10 | 3.6 |
| 200336 | bbox | 599-759 | 32 | who/114 The Beast, Deathless Prince | 22 | -10 | who/114 The Beast, Deathless Prince | 22 | -10 | 3.5 |
| 200340 | card | 1-2 | 9 | who/876 Glacial Fortress (twin) | 9 | +0 | who/501 Glacial Fortress | 10 | +1 | 3.0 |
| 200341 | card | 1-2 | 10 | who/876 Glacial Fortress (twin) | 10 | +0 | who/501 Glacial Fortress | 11 | +1 | 3.1 |
| 200343 | whole | 731-855 | 29 | who/440 The Second Doctor | 15 | -14 | who/440 The Second Doctor | 15 | -14 | 3.1 |
| 200343 | bbox | 17-26 | 23 | who/33 Adric, Mathematical Genius | 20 | -3 | who/33 Adric, Mathematical Genius | 20 | -3 | 3.0 |
| 200346 | card | 1-2 | 5 | who/876 Glacial Fortress (twin) | 5 | +0 | who/501 Glacial Fortress | 8 | +3 | 2.9 |

## dHash 64-bit, art crop (Hamming distance; lower is better)

| photo | input | rank | score | best wrong | score | margin | best different image | score | margin | ms |
|---|---|---|---|---|---|---|---|---|---|---|
| 200323 | card | 2-4 | 11 | who/1112 Sungrass Prairie | 9 | -2 | who/1112 Sungrass Prairie | 9 | -2 | 1.0 |
| 200325 | card | 1-3 | 14 | who/902 Sungrass Prairie (twin) | 14 | +0 | who/1112 Sungrass Prairie | 14 | +0 | 1.6 |
| 200328 | card | 1-4 | 10 | who/521 Sungrass Prairie | 10 | +0 | who/521 Sungrass Prairie | 10 | +0 | 1.2 |
| 200330 | card | 2-4 | 8 | who/1112 Sungrass Prairie | 6 | -2 | who/1112 Sungrass Prairie | 6 | -2 | 1.3 |
| 200336 | whole | 561-638 | 33 | who/548 The War Doctor | 16 | -17 | who/548 The War Doctor | 16 | -17 | 1.3 |
| 200336 | bbox | 774-870 | 33 | who/198 Island | 17 | -16 | who/198 Island | 17 | -16 | 7.3 |
| 200340 | card | 1 | 17 | who/501 Glacial Fortress | 18 | +1 | who/501 Glacial Fortress | 18 | +1 | 1.4 |
| 200341 | card | 1-3 | 19 | who/232 Farseek | 19 | +0 | who/232 Farseek | 19 | +0 | 1.3 |
| 200343 | whole | 576-653 | 33 | who/570 Besieged Viking Village | 14 | -19 | who/570 Besieged Viking Village | 14 | -19 | 1.3 |
| 200343 | bbox | 358-441 | 30 | who/1158 Island | 19 | -11 | who/1158 Island | 19 | -11 | 1.2 |
| 200346 | card | 1 | 19 | who/31 The Wedding of River Song | 20 | +1 | who/31 The Wedding of River Song | 20 | +1 | 1.2 |

## pHash 256-bit, full card (Hamming distance; lower is better)

| photo | input | rank | score | best wrong | score | margin | best different image | score | margin | ms |
|---|---|---|---|---|---|---|---|---|---|---|
| 200323 | card | 1-2 | 60 | who/902 Sungrass Prairie (twin) | 60 | +0 | who/298 Rockfall Vale | 74 | +14 | 3.1 |
| 200325 | card | 1-2 | 52 | who/902 Sungrass Prairie (twin) | 52 | +0 | who/521 Sungrass Prairie | 70 | +18 | 7.8 |
| 200328 | card | 1-2 | 60 | who/902 Sungrass Prairie (twin) | 60 | +0 | who/521 Sungrass Prairie | 74 | +14 | 3.9 |
| 200330 | card | 1 | 60 | who/902 Sungrass Prairie (twin) | 62 | +2 | who/521 Sungrass Prairie | 72 | +12 | 4.1 |
| 200336 | whole | 40-74 | 118 | who/41 The Eleventh Hour | 106 | -12 | who/41 The Eleventh Hour | 106 | -12 | 4.2 |
| 200336 | bbox | 482-638 | 128 | who/163 Truth or Consequences | 110 | -18 | who/163 Truth or Consequences | 110 | -18 | 7.4 |
| 200340 | card | 1-2 | 32 | who/876 Glacial Fortress (twin) | 32 | +0 | who/501 Glacial Fortress | 48 | +16 | 4.2 |
| 200341 | card | 1-2 | 34 | who/876 Glacial Fortress (twin) | 34 | +0 | who/501 Glacial Fortress | 52 | +18 | 4.3 |
| 200343 | whole | 431-568 | 132 | who/302 Seaside Citadel | 110 | -22 | who/302 Seaside Citadel | 110 | -22 | 4.4 |
| 200343 | bbox | 1189-1202 | 140 | who/297 River of Tears | 104 | -36 | who/297 River of Tears | 104 | -36 | 4.0 |
| 200346 | card | 1-2 | 38 | who/876 Glacial Fortress (twin) | 38 | +0 | who/501 Glacial Fortress | 54 | +16 | 5.2 |

## pHash 256-bit, art crop (Hamming distance; lower is better)

| photo | input | rank | score | best wrong | score | margin | best different image | score | margin | ms |
|---|---|---|---|---|---|---|---|---|---|---|
| 200323 | card | 1-4 | 38 | who/521 Sungrass Prairie | 38 | +0 | who/521 Sungrass Prairie | 38 | +0 | 1.4 |
| 200325 | card | 3-4 | 42 | who/521 Sungrass Prairie | 40 | -2 | who/521 Sungrass Prairie | 40 | -2 | 2.0 |
| 200328 | card | 2-4 | 44 | who/902 Sungrass Prairie (twin) | 42 | -2 | who/521 Sungrass Prairie | 44 | +0 | 1.8 |
| 200330 | card | 1-4 | 28 | who/521 Sungrass Prairie | 28 | +0 | who/521 Sungrass Prairie | 28 | +0 | 1.8 |
| 200336 | whole | 44-76 | 114 | who/143 The Master, Formed Anew | 106 | -8 | who/143 The Master, Formed Anew | 106 | -8 | 2.2 |
| 200336 | bbox | 827-947 | 132 | who/261 Choked Estuary | 104 | -28 | who/261 Choked Estuary | 104 | -28 | 2.0 |
| 200340 | card | 1-3 | 34 | who/876 Glacial Fortress (twin) | 34 | +0 | who/1092 Glacial Fortress | 34 | +0 | 2.2 |
| 200341 | card | 1-3 | 52 | who/876 Glacial Fortress (twin) | 52 | +0 | who/1092 Glacial Fortress | 52 | +0 | 1.8 |
| 200343 | whole | 190-305 | 122 | who/726 The Day of the Doctor | 102 | -20 | who/726 The Day of the Doctor | 102 | -20 | 1.9 |
| 200343 | bbox | 893-985 | 134 | who/211 Return to Dust | 106 | -28 | who/211 Return to Dust | 106 | -28 | 1.8 |
| 200346 | card | 1-4 | 40 | who/501 Glacial Fortress | 40 | +0 | who/501 Glacial Fortress | 40 | +0 | 2.1 |

## dHash 256-bit, full card (Hamming distance; lower is better)

| photo | input | rank | score | best wrong | score | margin | best different image | score | margin | ms |
|---|---|---|---|---|---|---|---|---|---|---|
| 200323 | card | 1 | 35 | who/902 Sungrass Prairie (twin) | 38 | +3 | who/521 Sungrass Prairie | 58 | +23 | 2.1 |
| 200325 | card | 1 | 38 | who/902 Sungrass Prairie (twin) | 39 | +1 | who/521 Sungrass Prairie | 55 | +17 | 7.3 |
| 200328 | card | 1 | 29 | who/902 Sungrass Prairie (twin) | 32 | +3 | who/521 Sungrass Prairie | 52 | +23 | 3.3 |
| 200330 | card | 1 | 28 | who/902 Sungrass Prairie (twin) | 29 | +1 | who/521 Sungrass Prairie | 51 | +23 | 3.7 |
| 200336 | whole | 229-266 | 124 | who/357 Five Hundred Year Diary | 99 | -25 | who/357 Five Hundred Year Diary | 99 | -25 | 4.0 |
| 200336 | bbox | 780-852 | 138 | who/1035 Strax, Sontaran Nurse | 113 | -25 | who/1035 Strax, Sontaran Nurse | 113 | -25 | 3.5 |
| 200340 | card | 1-2 | 43 | who/876 Glacial Fortress (twin) | 43 | +0 | who/501 Glacial Fortress | 60 | +17 | 8.8 |
| 200341 | card | 1-2 | 51 | who/876 Glacial Fortress (twin) | 51 | +0 | who/501 Glacial Fortress | 60 | +9 | 3.5 |
| 200343 | whole | 593-653 | 131 | who/351 Adric, Mathematical Genius | 106 | -25 | who/351 Adric, Mathematical Genius | 106 | -25 | 8.1 |
| 200343 | bbox | 678-757 | 134 | who/488 Deserted Beach | 105 | -29 | who/488 Deserted Beach | 105 | -29 | 3.6 |
| 200346 | card | 1-2 | 41 | who/876 Glacial Fortress (twin) | 41 | +0 | who/501 Glacial Fortress | 50 | +9 | 6.5 |

## dHash 256-bit, art crop (Hamming distance; lower is better)

| photo | input | rank | score | best wrong | score | margin | best different image | score | margin | ms |
|---|---|---|---|---|---|---|---|---|---|---|
| 200323 | card | 1-2 | 46 | who/1112 Sungrass Prairie | 46 | +0 | who/1112 Sungrass Prairie | 46 | +0 | 0.9 |
| 200325 | card | 1-2 | 54 | who/1112 Sungrass Prairie | 54 | +0 | who/1112 Sungrass Prairie | 54 | +0 | 1.6 |
| 200328 | card | 1-2 | 42 | who/1112 Sungrass Prairie | 42 | +0 | who/1112 Sungrass Prairie | 42 | +0 | 1.5 |
| 200330 | card | 1-2 | 30 | who/1112 Sungrass Prairie | 30 | +0 | who/1112 Sungrass Prairie | 30 | +0 | 2.4 |
| 200336 | whole | 498-526 | 130 | who/582 Fixed Point in Time | 91 | -39 | who/582 Fixed Point in Time | 91 | -39 | 1.6 |
| 200336 | bbox | 331-374 | 123 | who/761 The Second Doctor | 98 | -25 | who/761 The Second Doctor | 98 | -25 | 1.5 |
| 200340 | card | 1 | 50 | who/876 Glacial Fortress (twin) | 56 | +6 | who/1092 Glacial Fortress | 56 | +6 | 1.7 |
| 200341 | card | 1 | 65 | who/876 Glacial Fortress (twin) | 67 | +2 | who/501 Glacial Fortress | 68 | +3 | 1.5 |
| 200343 | whole | 601-648 | 129 | who/571 Bowie Base One | 95 | -34 | who/571 Bowie Base One | 95 | -34 | 4.6 |
| 200343 | bbox | 1181-1192 | 149 | who/77 Coward // Killer | 97 | -52 | who/77 Coward // Killer | 97 | -52 | 1.5 |
| 200346 | card | 1-2 | 66 | who/876 Glacial Fortress (twin) | 66 | +0 | who/501 Glacial Fortress | 67 | +1 | 1.6 |

## MobileNetV3-Large embedding, full card (cosine; higher is better)

| photo | input | rank | score | best wrong | score | margin | best different image | score | margin | ms |
|---|---|---|---|---|---|---|---|---|---|---|
| 200323 | card | 1 | 0.903 | who/902 Sungrass Prairie (twin) | 0.902 | +0.001 | who/1112 Sungrass Prairie | 0.834 | +0.069 | 31.3 |
| 200325 | card | 1 | 0.916 | who/902 Sungrass Prairie (twin) | 0.913 | +0.003 | who/1112 Sungrass Prairie | 0.845 | +0.070 | 50.9 |
| 200328 | card | 1 | 0.920 | who/902 Sungrass Prairie (twin) | 0.917 | +0.002 | who/1112 Sungrass Prairie | 0.841 | +0.078 | 33.1 |
| 200330 | card | 1 | 0.910 | who/902 Sungrass Prairie (twin) | 0.907 | +0.003 | who/1112 Sungrass Prairie | 0.837 | +0.073 | 37.3 |
| 200336 | whole | 4 | 0.772 | who/1112 Sungrass Prairie | 0.778 | -0.006 | who/1112 Sungrass Prairie | 0.778 | -0.006 | 34.4 |
| 200336 | bbox | 2 | 0.840 | who/902 Sungrass Prairie (twin) | 0.842 | -0.002 | who/1112 Sungrass Prairie | 0.821 | +0.019 | 45.7 |
| 200340 | card | 2 | 0.875 | who/876 Glacial Fortress (twin) | 0.880 | -0.005 | who/501 Glacial Fortress | 0.842 | +0.033 | 36.1 |
| 200341 | card | 2 | 0.864 | who/876 Glacial Fortress (twin) | 0.869 | -0.005 | who/501 Glacial Fortress | 0.839 | +0.024 | 36.6 |
| 200343 | whole | 2 | 0.750 | who/876 Glacial Fortress (twin) | 0.754 | -0.004 | who/277 Fetid Pools | 0.743 | +0.006 | 32.1 |
| 200343 | bbox | 2 | 0.811 | who/876 Glacial Fortress (twin) | 0.815 | -0.004 | who/278 Fiery Islet | 0.799 | +0.012 | 48.6 |
| 200346 | card | 2 | 0.861 | who/876 Glacial Fortress (twin) | 0.864 | -0.004 | who/501 Glacial Fortress | 0.828 | +0.033 | 38.9 |

## MobileNetV3-Large embedding, art crop (cosine; higher is better)

| photo | input | rank | score | best wrong | score | margin | best different image | score | margin | ms |
|---|---|---|---|---|---|---|---|---|---|---|
| 200323 | card | 1 | 0.885 | who/902 Sungrass Prairie (twin) | 0.883 | +0.002 | who/521 Sungrass Prairie | 0.882 | +0.003 | 36.7 |
| 200325 | card | 1 | 0.869 | who/902 Sungrass Prairie (twin) | 0.867 | +0.002 | who/521 Sungrass Prairie | 0.865 | +0.004 | 34.8 |
| 200328 | card | 1 | 0.902 | who/902 Sungrass Prairie (twin) | 0.902 | +0.000 | who/521 Sungrass Prairie | 0.899 | +0.003 | 28.7 |
| 200330 | card | 1 | 0.897 | who/521 Sungrass Prairie | 0.894 | +0.003 | who/521 Sungrass Prairie | 0.894 | +0.003 | 55.5 |
| 200336 | whole | 29 | 0.485 | who/598 Singing Towers of Darillium | 0.633 | -0.148 | who/598 Singing Towers of Darillium | 0.633 | -0.148 | 37.6 |
| 200336 | bbox | 1 | 0.754 | who/902 Sungrass Prairie (twin) | 0.751 | +0.003 | who/521 Sungrass Prairie | 0.746 | +0.009 | 30.3 |
| 200340 | card | 1 | 0.869 | who/501 Glacial Fortress | 0.868 | +0.001 | who/501 Glacial Fortress | 0.868 | +0.001 | 27.2 |
| 200341 | card | 2 | 0.748 | who/501 Glacial Fortress | 0.750 | -0.002 | who/501 Glacial Fortress | 0.750 | -0.002 | 29.8 |
| 200343 | whole | 83 | 0.445 | who/721 Blink | 0.622 | -0.177 | who/721 Blink | 0.622 | -0.177 | 38.0 |
| 200343 | bbox | 1 | 0.652 | who/876 Glacial Fortress (twin) | 0.649 | +0.003 | who/501 Glacial Fortress | 0.647 | +0.005 | 30.0 |
| 200346 | card | 3 | 0.804 | who/501 Glacial Fortress | 0.806 | -0.002 | who/501 Glacial Fortress | 0.806 | -0.002 | 35.3 |

## ORB + ratio test + RANSAC homography, full card (inliers; higher is better)

| photo | input | rank | score | best wrong | score | margin | best different image | score | margin | ms |
|---|---|---|---|---|---|---|---|---|---|---|
| 200323 | card | 1 | 223 | who/902 Sungrass Prairie (twin) | 216 | +7 | who/1112 Sungrass Prairie | 213 | +10 | 19937.8 |
| 200325 | card | 1 | 232 | who/521 Sungrass Prairie | 226 | +6 | who/521 Sungrass Prairie | 226 | +6 | 17365.3 |
| 200328 | card | 2 | 290 | who/902 Sungrass Prairie (twin) | 296 | -6 | who/1112 Sungrass Prairie | 267 | +23 | 16230.6 |
| 200330 | card | 1 | 252 | who/902 Sungrass Prairie (twin) | 248 | +4 | who/1112 Sungrass Prairie | 225 | +27 | 19393.4 |
| 200336 | whole | 2 | 100 | who/902 Sungrass Prairie (twin) | 102 | -2 | who/521 Sungrass Prairie | 94 | +6 | 17757.9 |
| 200336 | bbox | 4 | 99 | who/902 Sungrass Prairie (twin) | 107 | -8 | who/1112 Sungrass Prairie | 103 | -4 | 20707.0 |
| 200340 | card | 2 | 259 | who/876 Glacial Fortress (twin) | 264 | -5 | who/501 Glacial Fortress | 217 | +42 | 19123.7 |
| 200341 | card | 2 | 165 | who/876 Glacial Fortress (twin) | 168 | -3 | who/1092 Glacial Fortress | 140 | +25 | 27719.4 |
| 200343 | whole | 1 | 130 | who/876 Glacial Fortress (twin) | 126 | +4 | who/1092 Glacial Fortress | 94 | +36 | 22553.6 |
| 200343 | bbox | 2 | 169 | who/876 Glacial Fortress (twin) | 178 | -9 | who/501 Glacial Fortress | 137 | +32 | 18176.9 |
| 200346 | card | 1 | 215 | who/876 Glacial Fortress (twin) | 211 | +4 | who/501 Glacial Fortress | 157 | +58 | 17074.7 |

## Conclusion

- Usable: 256-bit hashes of a cleanly warped card. The full-card dHash put the right card and
  frame first on 7/7 detected photos, beating the extended-art sibling by 9-23 bits and every
  other card name by at least 22 bits. The art-crop pHash separates card names by at least 50
  bits but cannot tell the regular printing from the extended art. So the art hash should
  identify the card and the full-card hash the frame variant.
- Fails: 64-bit hashes, where unrelated WHO cards tie the correct one. Every hash without a
  clean crop (0/7 on whole photos, and both cut-off photos fail). Every method on the
  surge-foil twin, which needs the collector line (OCR) or a foil cue. MobileNetV3 found the
  right name 9/9, fallbacks included, but its name margin is thin. ORB was right up to the
  twin 9/9, but brute force costs 19 s per query and 40 KB per entry, so it only fits as a
  re-ranker for a short list.
- Sleeves and glare: the purple sleeve made detection easy (card edge found on all 4 sides,
  7/7 photos with the whole card in frame). Glare and colour cast still flipped 11-23% of the
  256 bits on the correct match. The app should require the whole card in frame, vote over several frames, and
  leave the choice between same-art variants to OCR.
- 99k database: 32 bytes per hash per entry, so about 3 MB per hash (6 MB for art + full card).
  The CNN takes 3.8 KB per entry (about 190 MB at fp16) and ORB about 4 GB. Here the best of
  ~1190 other-name cards scored about 3 sigma above their mean. At 99k a Gaussian tail moves
  that to about 4.3 sigma, and real tails are heavier (dhash256_art already had one at 4.6).
  On the worst photo the correct card sat at 3.3 sigma for cnn_full, 3.7 for phash256_full
  and 4.4 for dhash256_full, so all three would start confusing card names at 99k. The
  art-crop 256-bit hashes (6.3 dHash, 9.0 pHash) keep headroom. With 2 cards and 9 photos,
  this is a feasibility signal, not an accuracy estimate.
