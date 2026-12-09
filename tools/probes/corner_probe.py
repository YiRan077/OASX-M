"""量 16:9 上各种“贴右下角的挑战按钮”的真实位置，检验「短边锚定」假设。"""
import numpy as np
from PIL import Image

def corner_frame(lbl, path, refine=True):
    a = np.asarray(Image.open(path).convert("RGB")).astype(int)
    H, W = a.shape[:2]
    s = min(W, H)
    # 只看右下角 0.45s 见方的区域，找“亮色/高饱和”连通块
    x0 = max(0, W - int(s * 0.45)); y0 = max(0, H - int(s * 0.45))
    sub = a[y0:H, x0:W]
    r, g, b = sub[:, :, 0], sub[:, :, 1], sub[:, :, 2]
    mx = sub.max(axis=2); mn = sub.min(axis=2)
    bright = (mx > 150) & ((mx - mn) > 30)
    ys, xs = np.nonzero(bright)
    if len(xs) == 0:
        print(f"{lbl}: 右下角无亮块"); return
    bx0, bx1 = xs.min() + x0, xs.max() + x0
    by0, by1 = ys.min() + y0, ys.max() + y0
    cx, cy = (bx0 + bx1) / 2, (by0 + by1) / 2
    print(f"{lbl}: {W}x{H} s={s}")
    print(f"   亮块 bbox ({bx0},{by0})-({bx1},{by1})  {bx1-bx0+1}x{by1-by0+1} 宽高比{(bx1-bx0+1)/(by1-by0+1):.2f}")
    print(f"   中心 ({cx:.0f},{cy:.0f})  距右={W-cx:.0f}px = {(W-cx)/s:.4f}s   距下={H-cy:.0f}px = {(H-cy)/s:.4f}s")

corner_frame("★手机606 御魂挑战(基准)", r"C:\Users\rantera\.dsh\attachments\v1\objects\52\524ecd2ec0bbfda0a30216d38522b077cee435d4d1c8cbd5e7d8720ca9df6438")
corner_frame("emu40 精英战斗-挑战(16:9)", r"F:\paseo default\OASX-M\_dbg\emu_cap\40.png")
corner_frame("emu21 战斗事件页(16:9)", r"F:\paseo default\OASX-M\_dbg\emu_cap\21.png")
