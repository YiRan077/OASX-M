"""修正中心后（距右0.0842s / 距下0.1000s）全量重扫，看金色比例能否区分真按钮。"""
import glob, os
import numpy as np
from PIL import Image

GOLD = lambda r, g, b: (r > 120) & (g > 70) & (b < 115) & ((r - b) > 45)
STRICT = lambda r, g, b: (r > 150) & (g > 110) & (b < 140) & ((r - b) > 95)

FR, FB = 0.0842, 0.1000
HW, HH = 0.078, 0.081

frames = [("★手机606 真按钮", r"C:\Users\rantera\.dsh\attachments\v1\objects\52\524ecd2ec0bbfda0a30216d38522b077cee435d4d1c8cbd5e7d8720ca9df6438")]
for pat, tag in [(r"F:\paseo default\OASX-M\_dbg\live\*.png", "live"),
                 (r"F:\paseo default\OASX-M\_dbg\burst720\burst\*.png", "b"),
                 (r"F:\paseo default\OASX-M\_dbg\emu_cap\*.png", "e")]:
    for f in sorted(glob.glob(pat), key=lambda p: int(os.path.basename(p)[:-4])):
        frames.append((f"{tag}{os.path.basename(f)[:-4]}", f))

res = []
for lbl, p in frames:
    a = np.asarray(Image.open(p).convert("RGB")).astype(int)
    H, W = a.shape[:2]
    s = min(W, H)
    cx = W - s * FR
    cy = H - s * FB
    hw, hh = int(s * HW), int(s * HH)
    l = max(0, int(cx) - hw); r_ = min(W, int(cx) + hw)
    t = max(0, int(cy) - hh); b_ = min(H, int(cy) + hh)
    sub = a[t:b_, l:r_]
    if sub.size == 0:
        continue
    rr, gg, bb = sub[:, :, 0], sub[:, :, 1], sub[:, :, 2]
    g1 = GOLD(rr, gg, bb).mean()
    g2 = STRICT(rr, gg, bb).mean()
    res.append((lbl, g1, g2, (l, t, r_, b_)))

res.sort(key=lambda x: -x[1])
print(f"样本 {len(res)} 帧。旧判据 top10：")
for lbl, g1, g2, box in res[:10]:
    star = " ★真按钮" if lbl.startswith("★") else ""
    print(f"  {lbl:14} 旧金色={g1:.3f} 严金色={g2:.3f} 框{box}{star}")

truth = [r for r in res if r[0].startswith("★")][0]
others = [r for r in res if not r[0].startswith("★")]
print(f"\n真按钮 旧={truth[1]:.3f} 严={truth[2]:.3f}")
for idx, nm in [(1, "旧判据"), (2, "严判据")]:
    mx = max(others, key=lambda r: r[idx])
    print(f"{nm}: 非按钮最高={mx[idx]:.3f}({mx[0]})  余量={truth[idx]-mx[idx]:+.3f}")
    for th in (0.08, 0.12, 0.16, 0.20, 0.24, 0.28):
        fp = sum(1 for r in others if r[idx] >= th)
        print(f"    阈值{th:.2f}: 真按钮{'过' if truth[idx]>=th else '漏'}  误报={fp}/{len(others)}")
