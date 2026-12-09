"""验证「右下角金色菱形按钮」检测：找到就跟着它走，不再依赖写死偏移。"""
import glob, os
import numpy as np
from PIL import Image
from collections import deque

ROI = 0.36          # 右下角搜索方块边长（以短边为单位）
MIN_AREA = 60       # 单块最小像素
ZONE_R = (0.005, 0.30)
ZONE_B = (0.005, 0.32)
UW = (0.09, 0.30)   # 合并 bbox 宽（短边比例）
UH = (0.07, 0.30)
ASPECT = (0.50, 2.20)
FILL_MIN = 0.10


def gold(r, g, b):
    return (r > 140) & (g > 105) & (b < 175) & ((r - b) > 45) & ((g - b) > 5)


def detect(path, verbose=False):
    a = np.asarray(Image.open(path).convert("RGB"))
    H, W = a.shape[:2]
    s = min(W, H)
    x0 = max(0, int(W - s * ROI)); y0 = max(0, int(H - s * ROI))
    sub = a[y0:, x0:]
    r = sub[:, :, 0].astype(int); g = sub[:, :, 1].astype(int); b = sub[:, :, 2].astype(int)
    m = gold(r, g, b)
    hs, ws = m.shape

    seen = np.zeros_like(m, dtype=bool)
    keep = []
    for yy in range(hs):
        for xx in range(ws):
            if not m[yy, xx] or seen[yy, xx]:
                continue
            q = deque([(yy, xx)]); seen[yy, xx] = True
            ys = []; xs = []
            while q:
                cy, cx = q.popleft(); ys.append(cy); xs.append(cx)
                for dy, dx in ((1, 0), (-1, 0), (0, 1), (0, -1)):
                    ny, nx = cy + dy, cx + dx
                    if 0 <= ny < hs and 0 <= nx < ws and m[ny, nx] and not seen[ny, nx]:
                        seen[ny, nx] = True; q.append((ny, nx))
            if len(xs) < MIN_AREA:
                continue
            gx0, gx1 = min(xs) + x0, max(xs) + x0
            gy0, gy1 = min(ys) + y0, max(ys) + y0
            gcx, gcy = (gx0 + gx1) / 2.0, (gy0 + gy1) / 2.0
            fr = (W - gcx) / s
            fb = (H - gcy) / s
            if ZONE_R[0] <= fr <= ZONE_R[1] and ZONE_B[0] <= fb <= ZONE_B[1]:
                keep.append((len(xs), gx0, gx1, gy0, gy1))
    if not keep:
        return None

    ux0 = min(k[1] for k in keep); ux1 = max(k[2] for k in keep)
    uy0 = min(k[3] for k in keep); uy1 = max(k[4] for k in keep)
    uw = ux1 - ux0 + 1; uh = uy1 - uy0 + 1
    fill = sum(k[0] for k in keep) / float(uw * uh)
    if verbose:
        print(f"    块{len(keep)} union x{ux0}..{ux1} y{uy0}..{uy1} {uw}x{uh} "
              f"宽{uw/s:.3f}s 高{uh/s:.3f}s 比{uw/uh:.2f} fill={fill:.3f}")
    if not (UW[0] * s <= uw <= UW[1] * s): return None
    if not (UH[0] * s <= uh <= UH[1] * s): return None
    if not (ASPECT[0] <= uw / float(uh) <= ASPECT[1]): return None
    if fill < FILL_MIN: return None
    return dict(W=W, H=H, s=s, cx=(ux0 + ux1) // 2, cy=(uy0 + uy1) // 2,
                w=uw, h=uh, fill=fill,
                fr=(W - (ux0 + ux1) / 2.0) / s, fb=(H - (uy0 + uy1) / 2.0) / s)


if __name__ == "__main__":
    cases = [("手机606★真按钮", r"C:\Users\rantera\.dsh\attachments\v1\objects\52\524ecd2ec0bbfda0a30216d38522b077cee435d4d1c8cbd5e7d8720ca9df6438", True)]
    for f in sorted(glob.glob(r"F:\paseo default\OASX-M\_dbg\live\*.png"), key=lambda p: int(os.path.basename(p)[:-4])):
        cases.append((f"live{os.path.basename(f)[:-4]}", f, False))
    for f in sorted(glob.glob(r"F:\paseo default\OASX-M\_dbg\burst720\burst\*.png"), key=lambda p: int(os.path.basename(p)[:-4])):
        cases.append((f"b{os.path.basename(f)[:-4]}", f, False))
    for f in sorted(glob.glob(r"F:\paseo default\OASX-M\shots\*.png")):
        cases.append((os.path.basename(f), f, False))

    hits = []
    for lbl, p, vb in cases:
        res = detect(p, vb)
        if res:
            hits.append(lbl)
            print(f"[命中] {lbl:16} {res['W']}x{res['H']} s={res['s']} 中心({res['cx']},{res['cy']}) "
                  f"{res['w']}x{res['h']} 距右{res['fr']:.3f}s 距下{res['fb']:.3f}s fill={res['fill']:.2f}")
        elif vb:
            print(f"[未命中] {lbl}")
    print(f"\n命中 {len(hits)}/{len(cases)} -> {hits}")
