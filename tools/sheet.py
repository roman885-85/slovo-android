#!/usr/bin/python3
# -*- coding: utf-8 -*-
"""Стенд: скласти кілька знімків екрана в один аркуш — щоб глянути на всі розділи разом.

    tools/sheet.py аркуш.png знімок1.png знімок2.png … [--height 900] [--cols 5]
"""
import sys
from PIL import Image

def main():
    args = [a for a in sys.argv[1:] if not a.startswith("--")]
    height = int(sys.argv[sys.argv.index("--height") + 1]) if "--height" in sys.argv else 900
    cols = int(sys.argv[sys.argv.index("--cols") + 1]) if "--cols" in sys.argv else 5
    args = [a for a in args if not a.isdigit()]
    out, files = args[0], args[1:]
    shots = []
    for f in files:
        im = Image.open(f).convert("RGB")
        shots.append(im.resize((max(1, im.width * height // im.height), height), Image.LANCZOS))
    rows = [shots[i:i + cols] for i in range(0, len(shots), cols)]
    width = max(sum(s.width + 8 for s in r) for r in rows)
    sheet = Image.new("RGB", (width, len(rows) * (height + 8)), (40, 40, 40))
    y = 0
    for r in rows:
        x = 0
        for s in r:
            sheet.paste(s, (x, y))
            x += s.width + 8
        y += height + 8
    sheet.save(out)
    print(out, sheet.size)

main()
