#!/usr/bin/python3
# -*- coding: utf-8 -*-
"""Перевірка таблиць, діаграм і SmartArt у презентаціях «Слова для Android» на емуляторі.

Збирає пробну презентацію (tools/make-graphics-pptx.py — та сама, що на Mac і Windows), віддає її програмі через
Probe «deckurl» і проганяє «gfxcheck» (PptxCheck.graphics): десять пунктів із тими самими числами й допусками, що
`slovo-scan --pptx-graphics` на Mac. Слайди 1920 забирає з пристрою картинками (gfx-slide-01.png … 08) і складає аркуш.

    ANDROID_SERIAL=emulator-5560 tools/check-pptx-graphics.py [тека звіту]
Змінні: ANDROID_SERIAL — який емулятор; SLOVO_PROBE_PORT — порт місцевого сервера (типово 8779).
"""
import json
import os
import subprocess
import sys
import tempfile
import time

HERE = os.path.dirname(os.path.abspath(__file__))
ADB = os.path.expanduser("~/Library/Android/sdk/platform-tools/adb")
OUT = sys.argv[1] if len(sys.argv) > 1 else tempfile.mkdtemp(prefix="slovo-gfx-")
os.makedirs(OUT, exist_ok=True)
FILES = "/sdcard/Android/data/ua.church.slovo.android/files"
CACHE = "/data/user/0/ua.church.slovo.android/cache"
PORT = int(os.environ.get("SLOVO_PROBE_PORT", "8779"))


def log(text):
    print(text, flush=True)


def jhash(text):
    """String.hashCode() із Java: від нього залежить ім'я файла, який Probe «deckurl» кладе в теку кешу програми."""
    h = 0
    for ch in text:
        h = (31 * h + ord(ch)) & 0xFFFFFFFF
    return h - (1 << 32) if h >= 1 << 31 else h


def adb(*args, timeout=120):
    return subprocess.run([ADB] + list(args), capture_output=True, text=True, timeout=timeout).stdout


def probe(commands, seconds):
    out = subprocess.run([os.path.join(HERE, "probe.sh"), commands, str(seconds)], capture_output=True, text=True, timeout=seconds + 90).stdout
    lines = []
    for line in out.splitlines():
        if line.startswith("{"):
            try:
                lines.append(json.loads(line))
            except ValueError:
                pass
    return lines


def main():
    fixture = os.path.join(OUT, "graphics.pptx")
    subprocess.run([sys.executable, os.path.join(HERE, "make-graphics-pptx.py"), fixture], check=True)
    server = subprocess.Popen([sys.executable, "-m", "http.server", str(PORT), "--bind", "0.0.0.0", "--directory", OUT],
                              stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    try:
        time.sleep(1.5)
        url = "http://10.0.2.2:%d/graphics.pptx" % PORT
        path = "%s/probe-%d.pptx" % (CACHE, abs(jhash(url)))
        adb("shell", "rm", "-f", *["%s/gfx-slide-0%d.png" % (FILES, i) for i in range(1, 9)])
        lines = probe("license:accept;;lang:uk;;deckurl:%s;;wait:3500;;gfxcheck:%s" % (url, path), 70)
    finally:
        server.terminate()
    results = [(item["gfxcheck"], item["ok"], item["detail"]) for item in lines if "gfxcheck" in item]
    done = [item for item in lines if "gfxcheckDone" in item]
    for name, ok, detail in results:
        log("  %s %s — %s" % ("✅" if ok else "❌", name, detail))
    for item in lines:
        if "gfxshapes" in item:
            log("  фігур на слайдах: %s (Mac: 68 49 57 71 22 9 5 90)" % " ".join(str(n) for n in item["gfxshapes"]))
    if not done:
        log("  ❌ перевірка не дійшла до кінця (немає gfxcheckDone)")
    pulled = []
    for i in range(1, 9):
        name = "gfx-slide-0%d.png" % i
        adb("pull", "%s/%s" % (FILES, name), os.path.join(OUT, name))
        if os.path.exists(os.path.join(OUT, name)):
            pulled.append(os.path.join(OUT, name))
    log("  картинок слайдів: %d → %s" % (len(pulled), OUT))
    if pulled:
        try:
            from PIL import Image
            images = [Image.open(p).convert("RGB").resize((640, 360)) for p in pulled]
            sheet = Image.new("RGB", (1280, 360 * ((len(images) + 1) // 2)), "white")
            for i, im in enumerate(images):
                sheet.paste(im, ((i % 2) * 640, (i // 2) * 360))
            sheet.save(os.path.join(OUT, "аркуш.png"))
        except ImportError:
            pass
    passed = sum(1 for r in results if r[1])
    log("")
    log("ПІДСУМОК: %d з %d перевірок пройшло" % (passed, len(results)))
    with open(os.path.join(OUT, "звіт.txt"), "w", encoding="utf-8") as report:
        for name, ok, detail in results:
            report.write("%s %s — %s\n" % ("OK  " if ok else "FAIL", name, detail))
    return 0 if done and results and passed == len(results) else 1


if __name__ == "__main__":
    sys.exit(main())
