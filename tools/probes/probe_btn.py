"""在真实帧上验证「金色菱形按钮」检测器：不依赖任何写死的偏移，只用短边比例 + 右下角约束。"""
import sys, glob, os
import numpy as np
from PIL import Image


def gold_mask(a):
    r = a[:, :, 0].astype(int); g = a[:, :, 1].astype(int); b = a[:, :, 2].astype(int)
    return (r > 140) & (g > 100) & (b < 170) & ((r - b) > 45) & ((g - b) > 10)


def detect(path, verbose=False):
    im = Image.open(path).convert("RGB")
    a = np.asarray(im); H, W = a.shape[:2]
    s = min(W, H)
    m = gold_mask(a)

    # 只关心「右下角」这一块：三星难度按钮永远贴在右边
    x_lo = int(W - s * 0.30); y_lo = int(H - s * 0.42)
    x_lo = max(0, x_lo); y_lo = max(0, y_lo)
    roi = np.zeros_like(m); roi[y_lo:, x_lo:] = m[y_lo:, x_lo:]
    if roi.sum() < 80:
        return None

    ww = max(8, int(round(s * 0.155)))
    hh = max(8, int(round(s * 0.165)))
    integ = np.zeros((H + 1, W + 1), dtype=np.int32)
    integ[1:, 1:] = roi.cumsum(0).cumsum(1)

    best = (-1.0, -1, -1)
    for y in range(y_lo, H - hh + 1, 2):
        for x in range(x_lo, W - ww + 1, 2):
            n = integ[y + hh, x + ww] - integ[y, x + ww] - integ[y + hh, x] + integ[y, x]
            d = n / float(ww * hh)
            if d > best[0]:
                best = (d, x, y)
    d, bx, by = best
    if d < 0.09:
        return None
    cx, cy = bx + ww // 2, by + hh // 2
    return dict(W=W, H=H, s=s, cx=cx, cy=cy, d=d,
                fr=W - cx, fb=H - cy, w=ww, h=hh,
                bbox=(bx, bx + ww, by, by + hh))


if __name__ == "__main__":
    targets = [("用户手机606", r"C:\Users\rantera\.dsh\attachments\v1\objects\52\524ecd2ec0bbfda0a30216d38522b077cee435d4d1c8cbd5e7d8720ca9df6438")]
    for f in sorted(glob.glob(r"F:\paseo default\OASX-M\_dbg\burst720\burst\*.png"),
                    key=lambda p: int(os.path.basename(p)[:-4])):
        targets.append((f"emu{os.path.basename(f)[:-4]}", f))
    for f in sorted(glob.glob(r"F:\paseo default\OASX-M\shots\*.png")):
        targets.append((os.path.basename(f), f))

    hits = 0
    for label, p in targets:
        r = detect(p)
        if r is None:
            continue
        hits += 1
        print(f"{label:16} {r['W']}x{r['H']} s={r['s']}  中心({r['cx']},{r['cy']}) "
              f"密度{r['d']:.3f}  距右{r['fr']}={r['fr']/r['s']:.4f}s 距下{r['fb']}={r['fb']/r['s']:.4f}s")
    print(f"\n命中 {hits}/{len(targets)}")
