"""验证「角锚定 + 短边比例」坐标框：两种比例下都必须真正罩住按钮。"""

import numpy as np
from PIL import Image

# 候选常量（全部以短边 s 为单位，从右下角量）
FROM_RIGHT = 0.0842   # 按钮中心距右
FROM_BOTTOM = 0.1055  # 按钮中心距下
BOX_L = 0.175         # 取色框左边：距右
BOX_T = 0.195         # 取色框上边：距下
BOX_R = 0.005         # 取色框右边：距右
BOX_B = 0.020         # 取色框下边：距下


def gold(r, g, b):
    return (r > 120) & (g > 70) & (b < 115) & ((r - b) > 45)


def report(lbl, path):
    a = np.asarray(Image.open(path).convert("RGB"))
    H, W = a.shape[:2]
    s = min(W, H)
    l = max(0, int(W - s * BOX_L)); r_ = min(W, int(W - s * BOX_R))
    t = max(0, int(H - s * BOX_T)); b_ = min(H, int(H - s * BOX_B))
    sub = a[t:b_, l:r_]
    rr, gg, bb = [sub[:, :, i].astype(int) for i in range(3)]
    m = gold(rr, gg, bb)
    ratio = m.mean()
    h2, w2 = m.shape[0] // 2, m.shape[1] // 2
    q = [m[:h2, :w2].mean(), m[:h2, w2:].mean(), m[h2:, :w2].mean(), m[h2:, w2:].mean()]
    nz = sum(1 for v in q if v >= 0.04)
    cx = W - s * FROM_RIGHT
    cy = H - s * FROM_BOTTOM
    print(f"{lbl:16} {W}x{H} s={s} 框=({l},{t})-({r_},{b_}) {r_-l}x{b_-t}")
    print(f"                 金比例={ratio:.3f} 象限{nz}/4 {[round(v,2) for v in q]}  点=({cx:.0f},{cy:.0f})")


U = r"C:\Users\rantera\.dsh\attachments\v1\objects\52\524ecd2ec0bbfda0a30216d38522b077cee435d4d1c8cbd5e7d8720ca9df6438"
report("手机606★真按钮", U)
report("emu20 事件页", r"F:\paseo default\OASX-M\_dbg\live\20.png")
report("live24 准备鼓", r"F:\paseo default\OASX-M\_dbg\live\24.png")
report("live1 庭院", r"F:\paseo default\OASX-M\_dbg\live\1.png")
report("b10 房间空", r"F:\paseo default\OASX-M\_dbg\burst720\burst\10.png")
report("b6 结算", r"F:\paseo default\OASX-M\_dbg\burst720\burst\6.png")
report("b27 战斗", r"F:\paseo default\OASX-M\_dbg\burst720\burst\27.png")

print("\n--- 旧常量在同一批帧上的表现 ---")
OLD_R, OLD_T = 0.1914, 0.9010
for lbl, path in [("手机606★", U), ("live24 准备鼓", r"F:\paseo default\OASX-M\_dbg\live\24.png")]:
    a = np.asarray(Image.open(path).convert("RGB"))
    H, W = a.shape[:2]; s = min(W, H)
    cx = int(W - s * OLD_R); cy = int(H * OLD_T)
    hw, hh = int(s * 0.078), int(s * 0.081)
    sub = a[max(0, cy - hh):cy + hh, max(0, cx - hw):cx + hw]
    rr, gg, bb = [sub[:, :, i].astype(int) for i in range(3)]
    print(f"{lbl:16} 旧点=({cx},{cy}) 旧框金比例={gold(rr,gg,bb).mean():.3f}")
