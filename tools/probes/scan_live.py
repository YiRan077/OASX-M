"""逐帧扫描右下角金色连通块，看「挑战菱形」在哪些帧出现、锚点在哪。"""
import glob, os
import numpy as np
from PIL import Image
from collections import deque


def gold_mask(a):
    r = a[:, :, 0].astype(int); g = a[:, :, 1].astype(int); b = a[:, :, 2].astype(int)
    return (r > 140) & (g > 105) & (b < 175) & ((r - b) > 45) & ((g - b) > 5)


def comps(mask, min_px=200):
    H, W = mask.shape
    seen = np.zeros_like(mask, dtype=bool)
    out = []
    for y in range(H):
        for x in range(W):
            if not mask[y, x] or seen[y, x]:
                continue
            q = deque([(y, x)]); seen[y, x] = True
            ys = []; xs = []
            while q:
                cy, cx = q.popleft(); ys.append(cy); xs.append(cx)
                for dy, dx in ((1, 0), (-1, 0), (0, 1), (0, -1)):
                    ny, nx = cy + dy, cx + dx
                    if 0 <= ny < H and 0 <= nx < W and mask[ny, nx] and not seen[ny, nx]:
                        seen[ny, nx] = True; q.append((ny, nx))
            if len(xs) >= min_px:
                out.append((len(xs), min(xs), max(xs), min(ys), max(ys)))
    return sorted(out, reverse=True)


def scan(path):
    a = np.asarray(Image.open(path).convert("RGB"))
    H, W = a.shape[:2]; s = min(W, H)
    m = gold_mask(a)
    roi = np.zeros_like(m)
    y0 = int(H - s * 0.34); x0 = int(W - s * 0.30)
    roi[y0:, x0:] = m[y0:, x0:]
    return W, H, s, comps(roi)


if __name__ == "__main__":
    files = sorted(glob.glob(r"F:\paseo default\OASX-M\_dbg\live\*.png"),
                   key=lambda p: int(os.path.basename(p)[:-4]))
    u = r"C:\Users\rantera\.dsh\attachments\v1\objects\52\524ecd2ec0bbfda0a30216d38522b077cee435d4d1c8cbd5e7d8720ca9df6438"
    print("=== 手机 1280x606 ===")
    W, H, s, cs = scan(u)
    for n, x0, x1, y0, y1 in cs[:4]:
        w = x1 - x0 + 1; h = y1 - y0 + 1
        print(f"  px{n:6} x{x0}..{x1} y{y0}..{y1} 宽{w} 高{h} 比{w/h:.2f} "
              f"距右{W-x1}({(W-x1)/s:.3f}s) 距下{H-y1}({(H-y1)/s:.3f}s)")

    print("\n=== 模拟器实时 1280x720 ===")
    for f in files:
        W, H, s, cs = scan(f)
        name = os.path.basename(f)
        if not cs:
            print(f"  {name:>7}  无金色块")
        else:
            n, x0, x1, y0, y1 = cs[0]
            w = x1 - x0 + 1; h = y1 - y0 + 1
            print(f"  {name:>7}  最大块 px{n:5} x{x0}..{x1} y{y0}..{y1} 宽{w} 高{h} 比{w/h:.2f} "
                  f"距右{W-x1}({(W-x1)/s:.3f}s)")
