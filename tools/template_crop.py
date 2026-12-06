"""
从真实截图里裁剪识别模板（OASX-M）

什么时候用
----------
官服/渠道服排版不一样，或者官方改版之后图标变了，模板就认不到了
（template_check.py 会报 FAIL）。这时用这张新截图重新裁一份就行。

用法
----
先看一眼截图里图标的相对位置（0~1 的相对坐标，左上原点）：

  python tools/template_crop.py shot.png icon_settle 0.30 0.52 0.62 0.88

参数顺序：截图  模板名  左 上 右 下（相对坐标）

它会：
  1. 按相对坐标裁出来
  2. 打印裁剪后的尺寸和宽高比
  3. 用 template_check.py 的同一套逻辑算一遍 NCC，告诉你能不能认到
  4. 加 --save 才真的写入 assets（默认只看不写，防止手抖覆盖）

为什么要注意宽高比
------------------
App 里模板是按"帧短边/720"整体缩放的，不会单独拉伸。
所以模板的宽高比和游戏里那个图标不一致时，NCC 会明显偏低甚至认不到。
裁剪时尽量只框图标本体，别带大片背景。
"""

from __future__ import annotations

import sys
from pathlib import Path

from PIL import Image

sys.path.insert(0, str(Path(__file__).resolve().parent))

from template_check import (  # noqa: E402
    ASSETS,
    ROIS,
    THRESHOLD,
    THRESHOLD_STRICT,
    ncc_in_roi,
    template_variants,
    to_gray,
    downscale,
    load_frame,
)
import numpy as np  # noqa: E402


def main() -> int:
    try:
        sys.stdout.reconfigure(encoding="utf-8", errors="replace")
    except Exception:
        pass

    args = sys.argv[1:]
    if len(args) < 6:
        print(__doc__)
        return 1

    shot = Path(args[0])
    name = args[1]
    try:
        l, t, r, b = (float(v) for v in args[2:6])
    except ValueError:
        print("相对坐标必须是 0~1 的小数，例如 0.30 0.52 0.62 0.88")
        return 1
    save = "--save" in args

    if not shot.exists():
        print(f"找不到截图：{shot}")
        return 1
    if not (0 <= l < r <= 1 and 0 <= t < b <= 1):
        print(f"坐标区间不合法：左{l} 上{t} 右{r} 下{b}")
        return 1

    im = Image.open(shot).convert("RGB")
    W, H = im.size
    box = (int(l * W), int(t * H), int(r * W), int(b * H))
    crop = im.crop(box)
    if crop.width < 12 or crop.height < 12:
        print(f"裁出来太小了：{crop.size}")
        return 1

    print(f"截图 {W}x{H}  裁剪框 {box}")
    print(f"结果 {crop.width}x{crop.height}  宽高比 {crop.width / crop.height:.3f}")

    # 用同一帧检验能不能认到
    frame = load_frame(shot)
    short = min(frame.shape)
    roi = ROIS.get(name, (0.0, 0.0, 1.0, 1.0))
    best, best_scale = -1.0, 1.0
    tmp_path = ASSETS / f"._probe_{name}.png"
    crop.save(tmp_path)
    try:
        for f, tpl in template_variants(tmp_path, short):
            s, _ = ncc_in_roi(frame, tpl, roi)
            if s > best:
                best, best_scale = s, f
    finally:
        tmp_path.unlink(missing_ok=True)

    strict = name in ("icon_challenge", "icon_event_challenge")
    need = THRESHOLD_STRICT if strict else THRESHOLD
    ok = best >= need
    print(f"自检 NCC={best:.3f}（需{need:.2f}，尺度{best_scale:.2f}）-> {'可以用' if ok else '还是偏低'}")

    if not ok:
        print("建议：把框收小一点，只框图标本体，别带背景。")

    if save:
        dest = ASSETS / f"{name}.png"
        crop.save(dest)
        print(f"已写入 {dest}")
    else:
        print("（只看不写。确认没问题后加 --save 才会写入 assets）")
    return 0


if __name__ == "__main__":
    sys.exit(main())
