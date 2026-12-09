"""在 16:9 实景帧上验证新模板 NCC + 严格金色判定 + 新搜索区。"""
import importlib.util
import numpy as np
from PIL import Image

spec = importlib.util.spec_from_file_location("tc", r"F:\paseo default\OASX-M\yys-auto\tools\template_check.py")
tc = importlib.util.module_from_spec(spec); spec.loader.exec_module(tc)

NEW = r"F:\paseo default\OASX-M\_dbg\icon_challenge_new.png"
H9 = r"F:\paseo default\OASX-M\_dbg\h9.png"          # 1280x720 协战队伍（灰按钮）
H8 = r"F:\paseo default\OASX-M\_dbg\h8.png"          # 1280x720 创建弹窗（无按钮）
H7 = r"F:\paseo default\OASX-M\_dbg\h7.png"          # 1280x720 组队列表（无按钮）
H6 = r"F:\paseo default\OASX-M\_dbg\h6.png"          # 1280x720 庭院（无按钮）
U  = r"C:\Users\rantera\.dsh\attachments\v1\objects\52\524ecd2ec0bbfda0a30216d38522b077cee435d4d1c8cbd5e7d8720ca9df6438"


def roi_frac(short, W, H, kx, ky):
    left = max(0.0, (W - short * kx) / W)
    top = max(0.0, (H - short * ky) / H)
    return (left, top, 1.0, 1.0)


def gold_ratio(im, cx, cy, hw, hh, strict=True):
    a = np.asarray(im.convert("RGB")).astype(np.int16)
    H, W = a.shape[:2]
    x0, x1 = max(0, int(cx - hw)), min(W, int(cx + hw))
    y0, y1 = max(0, int(cy - hh)), min(H, int(cy + hh))
    sub = a[y0:y1, x0:x1].reshape(-1, 3)
    r, g, b = sub[:, 0], sub[:, 1], sub[:, 2]
    if strict:
        hit = (r > 150) & (g > 110) & (b < 140) & ((r - b) > 95)
    else:
        hit = (r > 120) & (g > 70) & (b < 115) & ((r - b) > 45)
    return float(hit.sum()) / float(max(1, len(sub)))


print("=" * 70)
print("A. 模板 NCC（新搜索区 短边0.26x0.30，阈值 0.84）")
print("=" * 70)
for lbl, p in [("★ h9 协战队伍 有按钮", H9), ("  h8 创建弹窗", H8),
               ("  h7 组队列表", H7), ("  h6 庭院", H6)]:
    fr = tc.load_frame(p)
    short = min(fr.shape)
    roi = roi_frac(short, fr.shape[1], fr.shape[0], 0.26, 0.30)
    best = (-1, None, None)
    for s, v in tc.template_variants(NEW, short):
        sc, pos = tc.ncc_in_roi(fr, v, roi)
        if sc > best[0]:
            best = (sc, pos, s)
    flag = "PASS" if best[0] >= 0.84 else "fail"
    print(f"  {lbl:22} NCC={best[0]:.3f} 尺度{best[2]} @{best[1]}  [{flag}]")

print()
print("=" * 70)
print("B. 金色判定（新中心 短边锚定 + 严格谓词，阈值 0.06）")
print("=" * 70)
for lbl, p in [("★ h9 协战队伍 灰按钮", H9), ("  h8 创建弹窗", H8),
               ("  h7 组队列表", H7), ("  h6 庭院", H6), ("★ 手机606 亮按钮", U)]:
    im = Image.open(p)
    W, H = im.size
    s = min(W, H)
    cx = W - s * 0.0842
    cy = H - s * 0.1056
    hw = s * 0.0800
    hh = s * 0.0800
    gs = gold_ratio(im, cx, cy, hw, hh, strict=True)
    gl = gold_ratio(im, cx, cy, hw, hh, strict=False)
    print(f"  {lbl:22} 中心({cx:.0f},{cy:.0f})  严格={gs:.3f}  宽松={gl:.3f}"
          f"  严格{'→点亮' if gs >= 0.06 else '→等待'}")
