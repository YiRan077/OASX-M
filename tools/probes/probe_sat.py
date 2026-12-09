import numpy as np
from PIL import Image


def stats(lbl, path, box):
    a = np.asarray(Image.open(path).convert("RGB"))
    x0, y0, x1, y1 = box
    sub = a[y0:y1, x0:x1]
    r, g, b = [sub[:, :, i].astype(int) for i in range(3)]
    mx = np.maximum(np.maximum(r, g), b)
    mn = np.minimum(np.minimum(r, g), b)
    sat = mx - mn
    print(f"-- {lbl} --")
    for nm, m in [
        ("旧判据 r-b>45,b<115", (r > 120) & (g > 70) & (b < 115) & ((r - b) > 45)),
        ("严格 r-b>95", (r > 150) & (g > 110) & ((r - b) > 95)),
        ("严格 r-b>110", (r > 150) & (g > 110) & ((r - b) > 110)),
        ("严格 r-b>95,b<110", (r > 150) & (g > 110) & (b < 110) & ((r - b) > 95)),
        ("严格 r-b>120", (r > 160) & (g > 120) & ((r - b) > 120)),
    ]:
        print(f"   {nm:22} = {m.mean():.3f}")
    print(f"   平均饱和度 = {sat.mean():.1f}  中位 = {np.median(sat):.0f}")


U = r"C:\Users\rantera\.dsh\attachments\v1\objects\52\524ecd2ec0bbfda0a30216d38522b077cee435d4d1c8cbd5e7d8720ca9df6438"
stats("真挑战按钮(手机606)", U, (1182, 496, 1277, 590))
stats("准备鼓(emu live24)", r"F:\paseo default\OASX-M\_dbg\live\24.png", (1100, 520, 1255, 670))
stats("事件页挑战(emu live20)", r"F:\paseo default\OASX-M\_dbg\live\20.png", (1140, 563, 1228, 646))
stats("战斗鼓(emu b27)", r"F:\paseo default\OASX-M\_dbg\burst720\burst\27.png", (1100, 520, 1255, 670))
