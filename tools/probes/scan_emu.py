"""在模拟器实时帧上跑新模板，找“真·挑战按钮亮着”的样本，并同时报几何量。"""
import glob, os, importlib.util
import numpy as np
from PIL import Image

spec = importlib.util.spec_from_file_location("tc", r"F:\paseo default\OASX-M\yys-auto\tools\template_check.py")
tc = importlib.util.module_from_spec(spec); spec.loader.exec_module(tc)

NEW = r"F:\paseo default\OASX-M\_dbg\icon_challenge_new.png"
ROI = tc.ROIS["icon_challenge"]

files = sorted(glob.glob(r"F:\paseo default\OASX-M\_dbg\emu_cap\*.png"), key=lambda p: int(os.path.basename(p)[:-4]))
print(f"帧数 {len(files)}")
sizes = {}
rows = []
for p in files:
    fr = tc.load_frame(p)
    fh, fw = fr.shape
    sizes[(fw, fh)] = sizes.get((fw, fh), 0) + 1
    best = (-1, None, None)
    for s, v in tc.template_variants(NEW, min(fw, fh)):
        sc, pos = tc.ncc_in_roi(fr, v, ROI)
        if sc > best[0]:
            best = (sc, pos, s)
    rows.append((os.path.basename(p)[:-4], best[0], best[1], best[2]))
print("尺寸分布:", sizes)

rows.sort(key=lambda r: -r[1])
for n, sc, pos, s in rows[:10]:
    print(f"  帧{n:>3} NCC={sc:.3f} 尺度{s} @{pos}")

hit = [r for r in rows if r[1] >= 0.84]
print(f"\n过 0.84 的帧: {[(r[0], round(r[1],3)) for r in hit]}")
highest_no = max([r[1] for r in rows if r[1] < 0.84], default=0)
print(f"非命中帧最高 NCC = {highest_no:.3f}")
