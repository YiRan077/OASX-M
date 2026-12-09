from PIL import Image

# 裁右下角 0.45s 见方放大看
jobs = [
    ("emu40", r"F:\paseo default\OASX-M\_dbg\emu_cap\40.png"),
    ("phone", r"C:\Users\rantera\.dsh\attachments\v1\objects\52\524ecd2ec0bbfda0a30216d38522b077cee435d4d1c8cbd5e7d8720ca9df6438"),
]
for tag, p in jobs:
    im = Image.open(p).convert("RGB")
    W, H = im.size
    s = min(W, H)
    box = (int(W - s * 0.28), int(H - s * 0.30), W, H)
    c = im.crop(box).resize(((box[2]-box[0])*3, (box[3]-box[1])*3), Image.NEAREST)
    out = rf"F:\paseo default\OASX-M\_dbg\corner_{tag}.png"
    c.save(out)
    print(out, box, c.size)
