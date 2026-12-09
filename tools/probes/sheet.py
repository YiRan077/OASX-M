import glob, os
from PIL import Image, ImageDraw

files = sorted(glob.glob(r"F:\paseo default\OASX-M\_dbg\emu_cap\*.png"), key=lambda p: int(os.path.basename(p)[:-4]))
CW, CH = 320, 180
COLS = 5
rows = (len(files) + COLS - 1) // COLS
sheet = Image.new("RGB", (CW * COLS, CH * rows), (20, 20, 20))
d = ImageDraw.Draw(sheet)
for i, f in enumerate(files):
    im = Image.open(f).convert("RGB").resize((CW, CH))
    x, y = (i % COLS) * CW, (i // COLS) * CH
    sheet.paste(im, (x, y))
    d.text((x + 4, y + 2), os.path.basename(f)[:-4], fill=(255, 255, 0))
out = r"F:\paseo default\OASX-M\_dbg\sheet_emu.png"
sheet.save(out)
print(out, sheet.size)
