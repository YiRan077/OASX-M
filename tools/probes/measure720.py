"""量 1280x720 协战队伍房间里挑战菱形的真实几何。"""
import numpy as np
from PIL import Image

p = r"F:\paseo default\OASX-M\_dbg\h9.png"
im = Image.open(p).convert("RGB")
W, H = im.size
s = min(W, H)
print(f"屏幕 {W}x{H}  短边 s={s}")

a = np.asarray(im).astype(np.int16)

# 只看右下角
X0, Y0 = int(W * 0.85), int(H * 0.74)
sub = a[Y0:H, X0:W]
r, g, b = sub[:, :, 0], sub[:, :, 1], sub[:, :, 2]

# 菱形按钮是浅灰白（灰态）或金色（亮态）的描边+字，背景是暗红/紫
light = (r > 150) & (g > 150) & (b > 140)
ys, xs = np.where(light)
print(f"亮像素 {len(xs)}")
bx0, bx1 = xs.min() + X0, xs.max() + X0
by0, by1 = ys.min() + Y0, ys.max() + Y0
print(f"bbox x{bx0}..{bx1}  y{by0}..{by1}   宽{bx1-bx0+1} 高{by1-by0+1}")
cx, cy = (bx0 + bx1) / 2, (by0 + by1) / 2
print(f"中心 ({cx:.1f},{cy:.1f})")
print(f"距右 {(W-cx):.1f}px = {(W-cx)/s:.4f}s")
print(f"距下 {(H-cy):.1f}px = {(H-cy)/s:.4f}s")
print(f"半宽 xs 范围相对中心: {(cx-bx0)/s:.4f}s .. {(bx1-cx)/s:.4f}s")
print(f"半高 {(cy-by0)/s:.4f}s .. {(by1-cy)/s:.4f}s")
print(f"宽高比 {(bx1-bx0+1)/(by1-by0+1):.3f}")
