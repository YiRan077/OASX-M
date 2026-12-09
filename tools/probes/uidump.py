import re
import sys

p = sys.argv[1] if len(sys.argv) > 1 else r"F:\paseo default\OASX-M\_dbg\ui.xml"
s = open(p, encoding="utf-8").read()
for m in re.finditer(r"<node[^>]*>", s):
    seg = m.group(0)

    def attr(name):
        mm = re.search(name + r'="([^"]*)"', seg)
        return mm.group(1) if mm else ""

    txt = attr("text")
    bnd = attr("bounds")
    cls = attr("class").split(".")[-1]
    clk = attr("clickable") == "true"
    rid = attr("resource-id").split("/")[-1]
    if clk or txt.strip() or rid:
        print(f"{'CLK' if clk else '   '} {cls:20} {txt!r:22} {rid:18} {bnd}")
