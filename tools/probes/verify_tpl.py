"""验证：把模板按「真实宽高比」归一 + 多尺度重检，能否跨 16:9 / 19:9 命中。"""
import importlib.util, glob, os
import numpy as np
from PIL import Image

spec = importlib.util.spec_from_file_location("tc", r"F:\paseo default\OASX-M\yys-auto\tools\template_check.py")
tc = importlib.util.module_from_spec(spec); spec.loader.exec_module(tc)

NEW = r"F:\paseo default\OASX-M\_dbg\icon_challenge_new.png"
ROI = tc.ROIS["icon_challenge"]


def best_ncc(frame, tpl_path, roi):
    fh, fw = frame.shape
    best = (-1.0, None, None)
    for s, v in tc.template_variants(tpl_path, min(fw, fh)):
        sc, pos = tc.ncc_in_roi(frame, v, roi)
        if sc > best[0]:
            best = (sc, pos, s)
    return best


files = [("手机606★", r"F:\paseo default\OASX-M\_dbg\room.jpg")]
for f in sorted(glob.glob(r"F:\paseo default\OASX-M\_dbg\live\*.png"), key=lambda p: int(os.path.basename(p)[:-4])):
    files.append((f"live{os.path.basename(f)[:-4]}", f))
for f in sorted(glob.glob(r"F:\paseo default\OASX-M\_dbg\burst720\burst\*.png"), key=lambda p: int(os.path.basename(p)[:-4])):
    files.append((f"b{os.path.basename(f)[:-4]}", f))

rows = []
for lbl, p in files:
    fr = tc.load_frame(p)
    sc, pos, s = best_ncc(fr, NEW, ROI)
    rows.append((lbl, sc, pos, s))

rows.sort(key=lambda r: -r[1])
for lbl, sc, pos, s in rows[:8]:
    print(f"{lbl:12} NCC={sc:.3f} 尺度{s} @{pos}{'  <<< 过线' if sc >= 0.84 else ''}")
print(f"\n过 0.84 的帧: {[r[0] for r in rows if r[1] >= 0.84]}")
print(f"第二名 NCC={rows[1][1]:.3f} ({rows[1][0]})，真按钮={rows[0][1]:.3f}，间距={rows[0][1]-rows[1][1]:.3f}")
