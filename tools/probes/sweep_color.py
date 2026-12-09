"""全量扫描：候选取色框 × 阈值，统计误报（非房间帧被判成“亮”）。"""

import glob, os
import numpy as np
from PIL import Image

GOLD = lambda r, g, b: (r > 120) & (g > 70) & (b < 115) & ((r - b) > 45)

BOXES = {
    "A 0.20/0.21": (0.20, 0.005, 0.21, 0.020),
    "C 0.14/0.17": (0.14, 0.005, 0.17, 0.020),
    "D 0.135/0.16": (0.135, 0.010, 0.160, 0.025),
    "E 0.11/0.13": (0.110, 0.008, 0.130, 0.022),
}

files = [("手机606★真按钮", r"C:\Users\rantera\.dsh\attachments\v1\objects\52\524ecd2ec0bbfda0a30216d38522b077cee435d4d1c8cbd5e7d8720ca9df6438")]
for pat, tag in [(r"F:\paseo default\OASX-M\_dbg\live\*.png", "live"),
                 (r"F:\paseo default\OASX-M\_dbg\burst720\burst\*.png", "b"),
                 (r"F:\paseo default\OASX-M\_dbg\emu_cap\*.png", "e")]:
    for f in sorted(glob.glob(pat), key=lambda p: int(os.path.basename(p)[:-4])):
        files.append((f"{tag}{os.path.basename(f)[:-4]}", f))

cache = {}
for lbl, p in files:
    a = np.asarray(Image.open(p).convert("RGB"))
    cache[lbl] = (a, min(a.shape[0], a.shape[1]))

print(f"样本 {len(cache)} 帧（含真按钮 1 帧 + 非房间帧 {len(cache)-1} 帧）")
for bname, (frh, frl, fbh, fbl) in BOXES.items():
    ratios = {}
    for lbl, (a, s) in cache.items():
        H, W = a.shape[:2]
        l = max(0, int(W - s * frh)); r_ = min(W, int(W - s * frl))
        t = max(0, int(H - s * fbh)); b_ = min(H, int(H - s * fbl))
        sub = a[t:b_, l:r_]
        rr, gg, bb = [sub[:, :, i].astype(int) for i in range(3)]
        ratios[lbl] = GOLD(rr, gg, bb).mean()
    truth = ratios["手机606★真按钮"]
    others = {k: v for k, v in ratios.items() if k != "手机606★真按钮"}
    mx = max(others.values()); mxk = max(others, key=others.get)
    print(f"\n{bname}: 真按钮={truth:.3f}  非按钮最高={mx:.3f}({mxk})  余量={truth-mx:+.3f}")
    for th in (0.08, 0.12, 0.16, 0.20, 0.24):
        fp = sum(1 for v in others.values() if v >= th)
        tp = truth >= th
        print(f"   阈值{th:.2f}: 真按钮{'过' if tp else '漏'}  误报={fp}/{len(others)}")
