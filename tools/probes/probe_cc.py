"""把右下角金色连通块拆开，分辨「挑战菱形」和「x8 角标」。"""
import numpy as np
from PIL import Image
from collections import deque


def gold_mask(a):
    r = a[:, :, 0].astype(int); g = a[:, :, 1].astype(int); b = a[:, :, 2].astype(int)
    return (r > 140) & (g > 105) & (b < 175) & ((r - b) > 45) & ((g - b) > 5)


def components(mask, min_px=120):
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
                out.append(dict(n=len(xs), x0=min(xs), x1=max(xs), y0=min(ys), y1=max(ys)))
    return out


def report(label, path, corner=True):
    a = np.asarray(Image.open(path).convert("RGB"))
    H, W = a.shape[:2]; s = min(W, H)
    m = gold_mask(a)
    if corner:
        roi = np.zeros_like(m)
        roi[int(H - s * 0.34):, int(W - s * 0.30):] = m[int(H - s * 0.34):, int(W - s * 0.30):]
        m = roi
    comps = components(m)
    comps.sort(key=lambda c: -c["n"])
    print(f"\n{label}  {W}x{H}  短边{s}  —— 金色连通块 {len(comps)} 个")
    for c in comps[:6]:
        w = c["x1"] - c["x0"] + 1; h = c["y1"] - c["y0"] + 1
        print(f"   像素{c['n']:6}  bbox x{c['x0']}..{c['x1']} y{c['y0']}..{c['y1']}  "
              f"宽{w}({w/s:.3f}s) 高{h}({h/s:.3f}s) 宽高比{w/h:.2f}  "
              f"距右{W-c['x1']}({(W-c['x1'])/s:.3f}s) 距下{H-c['y1']}({(H-c['y1'])/s:.3f}s)")


if __name__ == "__main__":
    u = r"C:\Users\rantera\.dsh\attachments\v1\objects\52\524ecd2ec0bbfda0a30216d38522b077cee435d4d1c8cbd5e7d8720ca9df6438"
    report("手机 1280x606", u)
    report("emu 帧10 (协战队伍)", r"F:\paseo default\OASX-M\_dbg\burst720\burst\10.png")
    report("emu 帧27 (战斗)", r"F:\paseo default\OASX-M\_dbg\burst720\burst\27.png")
    report("emu 帧6 (结算福袋)", r"F:\paseo default\OASX-M\_dbg\burst720\burst\6.png")
