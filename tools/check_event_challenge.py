"""Offline screenshot regression for the event challenge ROI and tap area.

Run from the repo: python tools/check_event_challenge.py --target FRAME X Y ...
Repeat --target for each manually marked diamond centre (in source pixels).
Repeat --blank FRAME for battle, settlement and other negative frames.
The Python matcher approximates Android bitmap resizing; it does not exercise OCR
or deliver gestures.
"""

from __future__ import annotations

import argparse
from pathlib import Path

from PIL import Image

import template_check as tc


WIDE = (0.60, 0.75, 0.90, 1.0, 1.05, 1.25, 1.55)


def match(im: Image.Image, from_right: float, scales: tuple[float, ...],
          asset_name="icon_event_challenge.png", top=0.66):
    asset = Image.open(tc.ASSETS / asset_name).convert("RGB")
    frame = tc.downscale(tc.to_gray(im), tc.DIV)
    short = min(im.size)
    roi = (1 - short * from_right / im.width, top, 1, 1)
    best = (-1.0, 0, 0)
    for scale in scales:
        k = min(max(short / tc.REF_H, 0.45), 1.9) * scale
        variant = asset.resize((max(8, int(asset.width * k)), max(8, int(asset.height * k))), Image.Resampling.BILINEAR)
        tpl = tc.downscale(tc.to_gray(variant), tc.DIV)
        if min(tpl.shape) < 6:
            continue
        score, pos = tc.ncc_in_roi(frame, tpl, roi)
        if pos is not None and score > best[0]:
            best = (score, pos[0] * tc.DIV + tpl.shape[1] * 2, pos[1] * tc.DIV + tpl.shape[0] * 2)
    return best


def check(path: str, expected: tuple[int, int] | None) -> bool:
    im = Image.open(Path(path)).convert("RGB")
    resize = min(tc.MAX_SIDE / max(im.size), 1.0)
    im = im.resize(tuple(int(v * resize) for v in im.size), Image.Resampling.BILINEAR)
    w, h = im.size
    short = min(w, h)
    old = match(im, 0.30, (0.60, 0.75, 0.90, 1.05, 1.25, 1.55))[0]
    score, x, y = match(im, 0.42, WIDE)
    accepted = (score >= 0.72 and 0.035 * short <= w - x <= 0.34 * short
                and 0.065 * short <= h - y <= 0.26 * short)
    source = "event"
    if not accepted:
        score, x, y = match(im, 0.26, WIDE, "icon_solo_orochi_challenge.png", 0.72)
        accepted = (score >= 0.80 and 0.035 * short <= w - x <= 0.20 * short
                    and 0.065 * short <= h - y <= 0.26 * short)
        source = "solo"
    if expected is None:
        ok = not accepted
    else:
        ex, ey = (v * resize for v in expected)
        # First attempt at template centre, retries slightly above and to either
        # side. Test the tap region corners, including the up-to-4 px gesture path
        # at 1:1, against a conservative inscribed diamond around the marked centre.
        tap_jitter = max(2, int(0.004 * short))
        retry_dx, retry_dy = int(0.012 * short), int(0.024 * short)
        worst = max(
            abs(x + dx + jx - ex) + abs(y - dy + jy - ey)
            for dx, dy in [(0, 0), (retry_dx, retry_dy), (-retry_dx, retry_dy)]
            for jx in [-tap_jitter - 4, tap_jitter + 4]
            for jy in [-tap_jitter - 4, tap_jitter + 4]
        )
        ok = accepted and worst <= 0.080 * short
    print(f"{'PASS' if ok else 'FAIL'} {Path(path).name} {w}x{h}: "
          f"old={old:.3f} {source}={score:.3f} centre=({x},{y})")
    return ok


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--target", nargs=3, metavar=("FRAME", "X", "Y"), action="append", default=[])
    parser.add_argument("--blank", metavar="FRAME", action="append", default=[])
    args = parser.parse_args()
    if not (args.target or args.blank):
        parser.error("provide at least one --target or --blank")
    results = [check(path, (int(x), int(y))) for path, x, y in args.target]
    results.extend(check(path, None) for path in args.blank)
    return 0 if all(results) else 1


if __name__ == "__main__":
    raise SystemExit(main())
