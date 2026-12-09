"""精确量 emu40 活动页「挑战」菱形（奶油色）的 bbox，检验短边等比假设。"""
import numpy as np
from PIL import Image

p = r"F:\paseo default\OASX-M\_dbg\emu_cap\40.png"
a = np.asarray(Image.open(p).convert("RGB")).astype(int)
H, W = a.shape[:2]
s = min(W, H)
print(f"{W}x{H} s={s}")

# 奶油色：高亮、低饱和、偏暖
r, g, b = a[:, :, 0], a[:, :, 1], a[:, :, 2]
mx = a.max(axis=2); mn = a.min(axis=2)
cream = (r > 180) & (g > 165) & (b > 120) & (b < 205) & ((mx - mn) < 75) & (r >= b)

# 只看右下角
y0 = int(H - s * 0.45); x0 = int(W - s * 0.45)
m = np.zeros_like(cream)
m[y0:H, x0:W] = cream[y0:H, x0:W]
ys, xs = np.nonzero(m)
print(f"奶油像素 {len(xs)}   bbox ({xs.min()},{ys.min()})-({xs.max()},{ys.max()})")
bw = xs.max() - xs.min() + 1
bh = ys.max() - ys.min() + 1
cx = (xs.min() + xs.max()) / 2
cy = (ys.min() + ys.max()) / 2
print(f"  {bw}x{bh} aspect={bw/bh:.2f}  中心({cx:.0f},{cy:.0f})")
print(f"  距右={(W-cx)/s:.4f}s  距下={(H-cy)/s:.4f}s")
print(f"  换算到 s=606 应为: 距右{(W-cx)/s*606:.0f}px 距下{(H-cy)/s*606:.0f}px, 尺寸 {bw*606/s:.0f}x{bh*606/s:.0f}")
