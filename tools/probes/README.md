# 调试探针脚本（存档）

这些是定位按钮坐标、标定 ROI、验证识别算法时用的一次性脚本，
留着是为了**保留当时的标定方法和数据来源**，不是生产代码，平时用不到。

按需参考：
- `measure720.py` / `corner_*.py` —— 量按钮在 720 高画面上的尺寸和相对位置
- `probe_btn.py` / `probe_sat.py` / `sweep_color.py` —— 金色阈值怎么定出来的
- `verify_box.py` / `verify_roi.py` / `verify_169.py` —— 验证取色框、搜索区在 16:9 等比例下是否正确
- `verify_algo.py` / `verify_tpl.py` / `verify_tight.py` —— 验证 NCC 算法和模板裁剪
- `scan_live.py` / `emu_cap.ps1` 等 —— 从模拟器/真机批量抓帧

注意：这些脚本当初引用的截图目录（`_dbg/`）已经清理，
需要用时得重新抓帧。
