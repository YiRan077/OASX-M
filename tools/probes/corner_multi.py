from PIL import Image, ImageDraw
import os

srcs = []
for t in ["10", "9", "11", "12", "13"]:
    p = rf"F:\paseo default\OASX-M\_dbg\burst720\burst\{t}.png"
    if os.path.exists(p):
        srcs.append((f"b{t}", p))
for t in ["10", "11"]:
    p = rf"F:\paseo default\OASX-M\_dbg\live\{t}.png"
    if os.path.exists(p):
        srcs.append((f"live{t}", p))

crops = []
for tag, p in srcs:
    im = Image.open(p).convert("RGB")
    W, H = im.size
    s = min(W, H)
    box = (int(W - s * 0.30), int(H - s * 0.32), W, H)
    c = im.crop(box)
    cropW = 300
    c = c.resize((cropW, int(c.height * cropW / c.width)), Image.LANCZOS)
    crops.append((tag, c))

if crops:
    tw = sum(c.width for _, c in crops)
    th = max(c.height for _, c in crops) + 16
    sheet = Image.new("RGB", (tw, th), (0, 0, 0))
    d = ImageDraw.Draw(sheet)
    x = 0
    for tag, c in crops:
        sheet.paste(c, (x, 16))
        d.text((x + 4, 2), tag, fill=(255, 255, 0))
        x += c.width
    out = r"F:\paseo default\OASX-M\_dbg\corners_room.png"
    sheet.save(out)
    print(out, sheet.size)
else:
    print("无样本")
