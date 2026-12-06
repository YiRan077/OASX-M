"""
识别模板校验工具（OASX-M）

用途
----
换手机、换服务器（官服/渠道服）之后，如果怀疑"图标认不到"，用这个脚本
离线验证 app/src/main/assets 里的模板还能不能匹配上，不用装包上机试。

它模拟 App 里 IconMatch 的整套流程：
  1. 帧先按长边缩到 <=1280（ScreenGrabber.MAX_SIDE）
  2. 再 1/4 降采样（IconMatch.DIV）
  3. 模板按帧短边/720 缩放，三档尺度（0.82x / 1.0x / 1.2x）
  4. 在 ROI 里滑窗算 NCC，取最大值
输出的分数直接和 App 里的阈值比：普通 0.80、严格 0.84。

用法
----
  1) 截一张真实的游戏画面存成 shot.png（手机系统截图，别用微信转发，会压图）
  2) python tools/template_check.py shot.png
  3) 看每个模板的分数；低于阈值的那个就是认不到的元凶

还可以只测某几个模板：
  python tools/template_check.py shot.png icon_settle icon_win

重新裁剪模板
------------
换服务器排版不同时，可以先把图标从截图里抠出来，脚本会打印建议的裁剪框；
确认后再用 --crop 直接写回 assets（写之前会打印尺寸和宽高比供核对）。
  python tools/template_check.py shot.png --crop icon_settle 0.30 0.55 0.72 0.95

注意
----
NCC 用灰度，只看明暗结构，不看颜色。所以模板里如果混进了大片背景，
分数会被拉低。裁剪时尽量只框图标本体。
"""

from __future__ import annotations

import argparse
import sys
from pathlib import Path

import numpy as np
from PIL import Image

# 和 Kotlin 侧保持一致的常量
MAX_SIDE = 1280          # ScreenGrabber.MAX_SIDE
DIV = 4                  # IconMatch.DIV
REF_H = 720.0            # IconMatch.REF_H
SCALES = (0.82, 1.0, 1.2)  # IconMatch.prepareMulti 的三档
THRESHOLD = 0.80         # Tuning.ICON_THRESHOLD
THRESHOLD_STRICT = 0.84  # Tuning.ICON_THRESHOLD_STRICT

# Tuning.ROI_*，写成相对坐标
ROIS = {
    "icon_win": (0.16, 0.02, 0.74, 0.46),             # ROI_WIN
    "icon_settle": (0.18, 0.30, 0.94, 0.99),          # ROI_SETTLE
    "icon_challenge": (0.78, 0.72, 1.00, 1.00),       # ROI_CHALLENGE
    "icon_event_challenge": (0.80, 0.72, 1.00, 1.00),  # ROI_EVENT_CHALLENGE
}

ASSETS = Path(__file__).resolve().parent.parent / "app" / "src" / "main" / "assets"


def to_gray(im: Image.Image) -> np.ndarray:
    a = np.asarray(im.convert("RGB"), dtype=np.float32)
    return 0.299 * a[:, :, 0] + 0.587 * a[:, :, 1] + 0.114 * a[:, :, 2]


def downscale(g: np.ndarray, div: int) -> np.ndarray:
    h, w = (g.shape[0] // div) * div, (g.shape[1] // div) * div
    if h < div or w < div:
        return g
    blocks = g[:h, :w].reshape(h // div, div, w // div, div)
    return blocks.mean(axis=(1, 3))


def load_frame(path: Path) -> np.ndarray:
    """按 App 的方式准备帧：长边<=1280，再 1/4 降采样。"""
    im = Image.open(path).convert("RGB")
    w, h = im.size
    k = min(MAX_SIDE / max(w, h), 1.0)
    if k < 1.0:
        im = im.resize((max(1, int(w * k)), max(1, int(h * k))), Image.BILINEAR)
    return downscale(to_gray(im), DIV)


def template_variants(path: Path, frame_short: float) -> list[tuple[float, np.ndarray]]:
    """按 prepareMulti 的逻辑生成三档尺度模板（都已在 1/4 尺度上）。"""
    im = Image.open(path).convert("RGB")
    base = min(max(frame_short / (REF_H / DIV), 0.45), 1.9)
    out = []
    for f in SCALES:
        k = base * f
        tw = max(6, int(round(im.width * k)))
        th = max(6, int(round(im.height * k)))
        scaled = im.resize((tw, th), Image.BILINEAR)
        g = downscale(to_gray(scaled), DIV)
        if g.shape[0] >= 6 and g.shape[1] >= 6:
            out.append((f, g))
    return out


def ncc_in_roi(frame: np.ndarray, tpl: np.ndarray, roi: tuple[float, ...]) -> tuple[float, tuple[int, int] | None]:
    fh, fw = frame.shape
    th, tw = tpl.shape
    if th + 2 > fh or tw + 2 > fw:
        return -1.0, None
    x0 = max(0, int(roi[0] * fw))
    y0 = max(0, int(roi[1] * fh))
    x1 = min(fw, int(roi[2] * fw))
    y1 = min(fh, int(roi[3] * fh))

    tz = tpl - tpl.mean()
    tn = float(np.sqrt((tz * tz).sum()))
    if tn < 1e-6:
        return -1.0, None

    best, best_pos = -1.0, None
    # 和 Kotlin 侧一样按步长扫；1/4 尺度下步长 1 就够快
    for y in range(y0, min(y1, fh - th) + 1):
        for x in range(x0, min(x1, fw - tw) + 1):
            win = frame[y:y + th, x:x + tw]
            wm = win - win.mean()
            den = float(np.sqrt((wm * wm).sum())) * tn
            if den < 1e-6:
                continue
            s = float((wm * tz).sum() / den)
            if s > best:
                best, best_pos = s, (x, y)
    return best, best_pos


def main() -> int:
    ap = argparse.ArgumentParser(description="校验 OASX-M 图标模板能否在真实截图里认到")
    ap.add_argument("shot", type=Path, help="真实游戏截图路径")
    ap.add_argument("templates", nargs="*", help="只测指定模板名（默认全测）")
    args = ap.parse_args()

    # Windows 控制台默认不是 UTF-8，中文会变乱码；统一转成能显示的形式
    try:
        sys.stdout.reconfigure(encoding="utf-8", errors="replace")
    except Exception:
        pass

    if not args.shot.exists():
        print(f"找不到截图：{args.shot}")
        return 1

    frame = load_frame(args.shot)
    short = min(frame.shape)
    print(f"帧（1/4 尺度）: {frame.shape[1]}x{frame.shape[0]}  短边={short}")
    print(f"阈值: 普通 {THRESHOLD:.2f} / 严格 {THRESHOLD_STRICT:.2f}\n")

    names = args.templates or [p.stem for p in sorted(ASSETS.glob("icon_*.png"))]
    worst = 0.0
    fails = 0
    for name in names:
        path = ASSETS / f"{name}.png"
        if not path.exists():
            print(f"  {name:<22} 模板文件不存在")
            continue
        roi = ROIS.get(name, (0.0, 0.0, 1.0, 1.0))
        variants = template_variants(path, short)
        best = (-1.0, None, 0.0)
        for f, tpl in variants:
            s, pos = ncc_in_roi(frame, tpl, roi)
            if s > best[0]:
                best = (s, pos, f)
        score, pos, scale = best
        strict = name in ("icon_challenge", "icon_event_challenge")
        need = THRESHOLD_STRICT if strict else THRESHOLD
        ok = score >= need
        if not ok:
            fails += 1
        worst = max(worst, score)
        mark = "OK  " if ok else "FAIL"
        raw = f"[{mark}] {name:<22} NCC={score:.3f} (需{need:.2f}) 尺度{scale:.2f}"
        if pos:
            raw += f" @ 1/4坐标{pos}"
        print(raw)

    print()
    if fails == 0:
        print("全部通过，模板和这张截图匹配良好。")
    else:
        print(f"{fails} 个模板认不到。按上面提示重裁，或用 --crop 现场裁。")
    return 0 if fails == 0 else 2


if __name__ == "__main__":
    sys.exit(main())
