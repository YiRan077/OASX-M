"""验证 ROI_CHALLENGE 在两个比例下是否裁掉按钮，并对比短边锚定搜索区。"""
import importlib.util
import numpy as np

spec = importlib.util.spec_from_file_location("tc", r"F:\paseo default\OASX-M\yys-auto\tools\template_check.py")
tc = importlib.util.module_from_spec(spec); spec.loader.exec_module(tc)

NEW = r"F:\paseo default\OASX-M\_dbg\icon_challenge_new.png"
U = r"C:\Users\rantera\.dsh\attachments\v1\objects\52\524ecd2ec0bbfda0a30216d38522b077cee435d4d1c8cbd5e7d8720ca9df6438"

frames = [("★手机606 (19:9)", U),
          ("emu40 活动页 (16:9)", r"F:\paseo default\OASX-M\_dbg\emu_cap\40.png")]


def frac_from_corner(fw_short, W, H, kx, ky):
    """右下角按短边量 kx,ky 的方块 → 相对坐标。"""
    s = fw_short
    left = max(0.0, (W - s * kx) / W)
    top = max(0.0, (H - s * ky) / H)
    return (left, top, 1.0, 1.0)


for lbl, p in frames:
    fr = tc.load_frame(p)
    fh, fw = fr.shape
    short = min(fw, fh)
    # 还原真实像素：1/4 尺度 × (原始/缩放)
    from PIL import Image
    im = Image.open(p)
    W, H = im.size
    print(f"\n{lbl}  原始{W}x{H}")
    old = tc.ROIS["icon_challenge"]
    new = frac_from_corner(short, fw, fh, 0.26, 0.30)
    for name, roi in [("旧 ROI 0.78/0.72", old), ("新 ROI 短边0.26x0.30", new)]:
        best = (-1, None, None)
        for s, v in tc.template_variants(NEW, short):
            sc, pos = tc.ncc_in_roi(fr, v, roi)
            if sc > best[0]:
                best = (sc, pos, s)
        # 换算搜索区真实像素
        px = (int(roi[0] * W), int(roi[1] * H), int(roi[2] * W), int(roi[3] * H))
        print(f"  {name:24} 像素区{px}  NCC={best[0]:.3f} 尺度{best[2]} @{best[1]}")
