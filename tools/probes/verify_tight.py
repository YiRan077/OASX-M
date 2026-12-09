"""找一组「贴右下角」的取色框，在 19:9 与 16:9 上都要圈住按钮、且不圈到准备鼓/庭院。"""

import numpy as np
from PIL import Image

GOLD = lambda r, g, b: (r > 120) & (g > 70) & (b < 115) & ((r - b) > 45)

# (距右上限, 距右下限, 距下上限, 距下下限) —— 单位：短边 s
CANDS = [
    ("A 现方案宽框", 0.20, 0.005, 0.21, 0.02),
    ("B 收紧左界", 0.150, 0.005, 0.185, 0.02),
    ("C 更紧", 0.140, 0.005, 0.170, 0.02),
    ("D 居中带", 0.135, 0.010, 0.160, 0.025),
]

FRAMES = [
    ("手机606★真按钮", r"C:\Users\rantera\.dsh\attachments\v1\objects\52\524ecd2ec0bbfda0a30216d38522b077cee435d4d1c8cbd5e7d8720ca9df6438"),
    ("live24 准备鼓", r"F:\paseo default\OASX-M\_dbg\live\24.png"),
    ("live1 庭院", r"F:\paseo default\OASX-M\_dbg\live\1.png"),
    ("live20 事件页", r"F:\paseo default\OASX-M\_dbg\live\20.png"),
    ("b27 战斗", r"F:\paseo default\OASX-M\_dbg\burst720\burst\27.png"),
    ("b10 房间空", r"F:\paseo default\OASX-M\_dbg\burst720\burst\10.png"),
    ("b6 结算", r"F:\paseo default\OASX-M\_dbg\burst720\burst\6.png"),
]

for name, fr_hi, fr_lo, fb_hi, fb_lo in CANDS:
    print(f"\n=== {name}  距右 {fr_lo}~{fr_hi}s  距下 {fb_lo}~{fb_hi}s ===")
    for lbl, path in FRAMES:
        a = np.asarray(Image.open(path).convert("RGB"))
        H, W = a.shape[:2]
        s = min(W, H)
        l = max(0, int(W - s * fr_hi)); r_ = min(W, int(W - s * fr_lo))
        t = max(0, int(H - s * fb_hi)); b_ = min(H, int(H - s * fb_lo))
        sub = a[t:b_, l:r_]
        rr, gg, bb = [sub[:, :, i].astype(int) for i in range(3)]
        m = GOLD(rr, gg, bb)
        ratio = m.mean()
        h2, w2 = m.shape[0] // 2, m.shape[1] // 2
        q = [m[:h2, :w2].mean(), m[:h2, w2:].mean(), m[h2:, :w2].mean(), m[h2:, w2:].mean()]
        nz = sum(1 for v in q if v >= 0.05)
        mark = "✔亮" if ratio >= 0.08 else "  灰"
        print(f"  {lbl:16} 框{l},{t} {r_-l}x{b_-t}  金={ratio:.3f} {mark}  象限{nz}/4")
