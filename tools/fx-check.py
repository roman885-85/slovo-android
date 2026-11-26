#!/usr/bin/python3
# -*- coding: utf-8 -*-
"""Стенд: чи є ефект переходу на виводі — за записом цього виводу.

Беремо послідовність кадрів (з відео — ffmpeg, з NDI — tools/ndi-receive.py
--record), для кожного міряємо, наскільки він схожий на кадр «до» і на кадр
«після». Ефект є, якщо між ними є кадри, не схожі ні на той, ні на той
(розчинення, зсув, шторка): їх тривалість і показуємо.

    tools/fx-check.py <запис.mp4 | тека з кадрами .png> [x,y,w,h — частка кадру]

Друкує: скільки кадрів, коли почалась і скінчилась зміна, скільки кадрів
«посередині» і найбільшу «серединність» (0 — немає, 1 — рівно посередині).
"""
import glob
import os
import subprocess
import sys
import tempfile

from PIL import Image, ImageChops, ImageStat


def frames(source):
    if os.path.isdir(source):
        return sorted(glob.glob(os.path.join(source, "*.png")))
    out = tempfile.mkdtemp(prefix="fx-")
    subprocess.run(["ffmpeg", "-v", "error", "-y", "-i", source, "-vf", "fps=30,scale=320:-2", os.path.join(out, "f%04d.png")], check=True)
    return sorted(glob.glob(os.path.join(out, "*.png")))


def load(path, crop):
    im = Image.open(path).convert("L")
    if crop:
        w, h = im.size
        x, y, cw, ch = crop
        im = im.crop((int(x * w), int(y * h), int((x + cw) * w), int((y + ch) * h)))
    return im.resize((96, 54))


def diff(a, b):
    return ImageStat.Stat(ImageChops.difference(a, b)).mean[0]


def main():
    source = sys.argv[1]
    crop = [float(v) for v in sys.argv[2].split(",")] if len(sys.argv) > 2 else None
    paths = frames(source)
    if len(paths) < 3:
        sys.exit("замало кадрів: %d" % len(paths))
    ims = [load(p, crop) for p in paths]
    first, last = ims[0], ims[-1]
    total = diff(first, last)
    if total < 2:
        print("кадрів %d; «до» і «після» однакові (різниця %.1f) — зміни слайда в записі немає" % (len(ims), total))
        return
    changed, middle, best = [], 0, 0.0
    for i, im in enumerate(ims):
        a, b = diff(im, first), diff(im, last)
        # Схожість на «до» (0) чи «після» (1); посередині — обидві відстані помітні.
        share = a / max(1e-6, a + b)
        if a > total * 0.15 and b > total * 0.15:
            middle += 1
            best = max(best, 1 - abs(share - 0.5) * 2)
        if a > total * 0.15:
            changed.append(i)
    start = changed[0] if changed else -1
    # Запис NDI (тека кадрів): у назві — мс від початку. Дірка саме навколо зміни (приймач тоді не отримував кадрів,
    # напр. емулятор без процесора) — про ефект такий запис нічого не каже; її видно в підсумку.
    gap = 0
    if os.path.isdir(source) and start > 0:
        def ms(path):
            try:
                return int(os.path.basename(path).split("_")[1].split(".")[0])
            except Exception:
                return 0
        gap = ms(paths[start]) - ms(paths[start - 1])
    print("кадрів %d; різниця «до»/«після» %.1f; зміна з кадру %d; кадрів посередині: %d; найбільша серединність %.2f%s"
          % (len(ims), total, start, middle, best, ("; дірка в записі навколо зміни %d мс" % gap) if gap > 400 else ""))
    print("ЕФЕКТ Є" if middle >= 2 else "ЕФЕКТУ НЕМАЄ (зміна миттєва)")


if __name__ == "__main__":
    main()
