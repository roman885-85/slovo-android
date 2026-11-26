#!/usr/bin/python3
# -*- coding: utf-8 -*-
"""Прицільна перевірка прозорих джерел NDI («Slovo Key» і основне «Без фону») на емуляторі.

Порівнює по черзі (на тому самому стенді, тим самим приймачем NDI) новий шлях — шар без фону
малює відеокарта (UYVA) — і старий — процесор (ndi:cpu). Для кожного:
  • слайд із текстом — у кадрі є прозорість (тло прозоре, текст непрозорий);
  • відео — у «Key» видно сам ролик (кольоровий, непрозорий), а не порожнечу;
  • частота кадрів на відео й на переході (скільки кадрів приймач отримав за секунди);
  • перехід — кадри «посередині» (tools/fx-check.py).

    tools/check-key.py [тека для звіту]

Потрібне те саме, що й для tools/check-outputs.py (його помічники й беруться).
"""
import importlib.util
import os
import subprocess
import sys
import time

HERE = os.path.dirname(os.path.abspath(__file__))
spec = importlib.util.spec_from_file_location("check_outputs", os.path.join(HERE, "check-outputs.py"))
c = importlib.util.module_from_spec(spec)
spec.loader.exec_module(c)
from PIL import Image


def receive(path, source, *extra):
    out = subprocess.run(["python3", os.path.join(HERE, "ndi-receive.py"), path, source, c.NDILIB] + list(extra),
                         capture_output=True, text=True, timeout=90).stdout
    return out


def fps(source, seconds=8):
    out = receive(os.path.join(c.OUT, "x.png"), source, "--seconds", str(seconds))
    for line in out.splitlines():
        if line.startswith("прийнято"):
            try:
                return float(line.split("—")[1].split()[0]), line
            except Exception:
                return 0.0, line
    return 0.0, out.strip()[:120]


def frame(name, source):
    path = os.path.join(c.OUT, name)
    out = receive(path, source)
    alpha = (0, 0)
    for line in out.splitlines():
        if line.startswith("прозорість"):
            alpha = tuple(int(v) for v in line.split(":")[1].strip(" ()").split(","))
    return (Image.open(path) if os.path.exists(path) else None), alpha, out


def setup(path_kind, main_nobg):
    """`path_kind` — «gpu» (новий шлях) чи «cpu» (старий); `main_nobg` — основне джерело теж без фону."""
    c.probe("ndi:%s;;prefb:ndiKey=true;;nobg:ndi=%d;;ndi:off;;ndi:on;;tab:bible;;go:Ів 3:16;;show" % (path_kind, 1 if main_nobg else 0), 10)
    time.sleep(2)
    c._ndi_port[True] = "5962"
    c._ndi_port[False] = "5961"


def run(path_kind, main_nobg=False):
    tag = ("відеокарта" if path_kind == "gpu" else "процесор") + (" · основне теж без фону" if main_nobg else "")
    setup(path_kind, main_nobg)
    key = c.ndi_source(key=True)
    st = c.probe("state", 3)
    img, alpha, out = frame("key-%s-слайд.png" % path_kind, key)
    c.result("Key (%s): слайд — тло прозоре, текст непрозорий" % tag, alpha == (0, 255), "прозорість %s, %s" % (alpha, key))
    # Перехід на наступний вірш — записом приймача.
    folder = os.path.join(c.OUT, "key-%s-перехід" % path_kind)
    c.fx(lambda n: rec(folder, key, 4, "next" if n % 2 == 0 else "prev", n), "Key (%s): ефект переходу" % tag)
    # Відео.
    c.probe("media:%s/clip.mp4;;wait:1500;;show" % c.FILES, 8)
    time.sleep(3)
    img, alpha, out = frame("key-%s-відео.png" % path_kind, key)
    color = c.colorful(img) if img else 0
    c.result("Key (%s): відео видно (ролик, а не порожнеча)" % tag, img is not None and color > 60 and alpha[1] == 255,
             "насиченість %.0f (ролик testsrc2 — кольоровий), прозорість %s" % (color, alpha))
    rate, line = fps(key, 8)
    c.result("Key (%s): частота на відео" % tag, rate >= 10, line)
    c.probe("go:Ів 3:16;;show", 6)
    return rate


def rec(folder, source, seconds, command, attempt):
    import glob
    import shutil
    shutil.rmtree(folder, ignore_errors=True)
    p = subprocess.Popen(["python3", os.path.join(HERE, "ndi-receive.py"), folder + ".png", source, c.NDILIB, "--record", str(seconds + attempt)],
                         stdout=subprocess.PIPE, stderr=subprocess.PIPE)
    until = time.time() + 15
    while time.time() < until and len(glob.glob(os.path.join(folder, "*.png"))) < 10:
        time.sleep(0.2)
    c.send(command)
    p.wait(timeout=seconds + 30)
    return folder


def main():
    c.log("звіт: " + c.OUT)
    clip = os.path.join(c.OUT, "clip.mp4")
    subprocess.run(["ffmpeg", "-v", "error", "-y", "-f", "lavfi", "-i", "testsrc2=s=640x360:r=25", "-f", "lavfi", "-i", "sine=f=440",
                    "-t", "60", "-c:v", "libx264", "-pix_fmt", "yuv420p", "-c:a", "aac", "-shortest", clip], check=True)
    c.adb("push", clip, c.FILES + "/clip.mp4")
    for port in ("8090", "5960", "5961", "5962"):
        c.adb("forward", "tcp:" + port, "tcp:" + port)
    c.probe("license:accept;;lang:uk;;nobg:off;;prefb:externalAsk=false;;prefi:ndiW=1280;;prefi:effect=1;;prefi:effectMs=1000;;live:off", 8)
    rates = {}
    # По черзі: новий шлях, старий, новий — навантаження Mac міняється, тож порівнюємо сусідні заміри.
    for kind in ("gpu", "cpu", "gpu"):
        rates.setdefault(kind, []).append(run(kind))
    run("gpu", main_nobg=True)
    c.probe("nobg:off;;ndi:gpu;;prefb:ndiKey=false;;ndi:off", 6)
    c.log("частота Key на відео: відеокарта %s, процесор %s" % (rates.get("gpu"), rates.get("cpu")))
    ok = sum(1 for r in c.results if r[1])
    c.log("\nПідсумок: %d з %d" % (ok, len(c.results)))
    with open(os.path.join(c.OUT, "звіт.txt"), "w") as f:
        for name, good, detail in c.results:
            f.write(("✅ " if good else "❌ ") + name + " — " + detail + "\n")


if __name__ == "__main__":
    main()
