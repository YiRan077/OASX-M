"""挑战按钮几何的跨比例回归：短边锚定必须在 16:9 与 19:9 上同时成立。

跑法（在仓库根）：
    python -X utf8 tools/check_challenge_geometry.py
可选：--frames A.png B.png ... 追加帧一起跑。
"""
import argparse
import importlib.util
import os
import sys

import numpy as np
from PIL import Image

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)
ASSETS = os.path.join(ROOT, "app", "src", "main", "assets")

spec = importlib.util.spec_from_file_location("tc", os.path.join(HERE, "template_check.py"))
tc = importlib.util.module_from_spec(spec)
spec.loader.exec_module(tc)

TPL = os.path.join(ASSETS, "icon_challenge.png")

# 与 Regions.kt 保持一致
FROM_RIGHT_S = 0.0842
FROM_BOTTOM_S = 0.1056
HALF_S = 0.0800
SEARCH_X_S = 0.26
SEARCH_Y_S = 0.30
GOLD_CUT = 0.06
THRESHOLD_STRICT = tc.THRESHOLD_STRICT   # 与 Tuning.ICON_THRESHOLD_STRICT 同源

# 与 Engine.challengeEnabled() 里的严格谓词保持一致
def gold_strict(r, g, b):
    return (r > 150) & (g > 110) & (b < 140) & ((r - b) > 95)


def gold_ratio(im, cx, cy, hw, hh):
    a = np.asarray(im.convert("RGB")).astype(np.int16)
    H, W = a.shape[:2]
    x0, x1 = max(0, int(cx - hw)), min(W, int(cx + hw))
    y0, y1 = max(0, int(cy - hh)), min(H, int(cy + hh))
    sub = a[y0:y1, x0:x1].reshape(-1, 3)
    hit = gold_strict(sub[:, 0], sub[:, 1], sub[:, 2])
    return float(hit.sum()) / float(max(1, len(sub)))


def search_roi(short, W, H):
    return (max(0.0, (W - short * SEARCH_X_S) / W),
            max(0.0, (H - short * SEARCH_Y_S) / H), 1.0, 1.0)


def run(path):
    """返回 (W, H, ncc, gold)。

    注意这里只负责**测量**，判定留给调用方：
    灰按钮的帧 NCC 应该过、金色应该不过（脚本该等），
    亮按钮的帧两个都该过。把两者混成一个布尔值就会把
    “灰按钮被正确拦下”误判成失败。
    """
    im = Image.open(path)
    W, H = im.size
    s = min(W, H)

    fr = tc.load_frame(path)
    short = min(fr.shape)
    roi = search_roi(short, fr.shape[1], fr.shape[0])
    ncc = -1.0
    for _sc, v in tc.template_variants(TPL, short):
        sc, _pos = tc.ncc_in_roi(fr, v, roi)
        ncc = max(ncc, sc)

    cx = W - s * FROM_RIGHT_S
    cy = H - s * FROM_BOTTOM_S
    gold = gold_ratio(im, cx, cy, s * HALF_S, s * HALF_S)
    return W, H, ncc, gold


def main():
    ap = argparse.ArgumentParser()
    # --frames：图上有挑战菱形（灰或亮都算）。要求认得到（NCC 过）。
    ap.add_argument("--frames", nargs="*", default=[])
    # --ready：图上按钮是亮的。要求 NCC 过 且 金色过。
    ap.add_argument("--ready", nargs="*", default=[])
    # --blank：图上没有挑战按钮。要求 NCC 不过 且 金色不过。
    ap.add_argument("--blank", nargs="*", default=[])
    a = ap.parse_args()

    fails = 0
    print(f"模板 {TPL}")
    print(f"短边锚定 距右{FROM_RIGHT_S}s 距下{FROM_BOTTOM_S}s 半宽高{HALF_S}s "
          f"金色阈值{GOLD_CUT}")
    print()
    print(f"{'帧':38} {'尺寸':>10} {'NCC':>6} {'金色':>6}  判定")
    print("-" * 78)

    for p in a.frames:
        W, H, ncc, gold = run(p)
        ok = ncc >= THRESHOLD_STRICT          # 只要求认到，不管亮不亮
        fails += 0 if ok else 1
        print(f"{os.path.basename(p):38} {W}x{H:<6} {ncc:6.3f} {gold:6.3f}  "
              f"{'PASS 认到按钮' if ok else 'FAIL 应认出按钮'}")

    for p in a.ready:
        W, H, ncc, gold = run(p)
        ok = ncc >= THRESHOLD_STRICT and gold >= GOLD_CUT
        fails += 0 if ok else 1
        print(f"{os.path.basename(p):38} {W}x{H:<6} {ncc:6.3f} {gold:6.3f}  "
              f"{'PASS 认到且判定点亮' if ok else 'FAIL 亮按钮应点亮'}")

    for p in a.blank:
        W, H, ncc, gold = run(p)
        ok = ncc < THRESHOLD_STRICT and gold < GOLD_CUT
        fails += 0 if ok else 1
        print(f"{os.path.basename(p):38} {W}x{H:<6} {ncc:6.3f} {gold:6.3f}  "
              f"{'PASS 正确忽略' if ok else 'FAIL 不该认出'}")

    print("-" * 78)
    if not (a.frames or a.ready or a.blank):
        print("没给帧；--frames 给有按钮的帧（灰/亮皆可），--ready 给亮按钮帧，"
              "--blank 给没有按钮的帧。")
        return 0
    print("全部通过" if fails == 0 else f"{fails} 项失败")
    return 0 if fails == 0 else 1


if __name__ == "__main__":
    sys.exit(main())
