#!/usr/bin/python3
# -*- coding: utf-8 -*-
"""Перевірка ефектів презентації в залі «Слова для Android» на емуляторі.

Збирає пробну презентацію (tools/make-fx-pptx.py), кладе її в теку програми й проганяє через Probe:
  1. самоперевірка на пристрої (розбір, стан, малювання зі станом, переходи, маски, morph) — PptxCheck;
  2. показ у залі: крок «з'являється» й «влітає» йдуть кадрами, перехід на слайд 2 і morph на слайд 3 — кадрами;
     звук слайда 4 грає сам і зупиняється, коли зал забирають; ролик слайда 5 іде кадрами, зелений канал росте;
     «назад» знімає крок; з вимкненими «Ефектами» кадрів анімації немає;
  3. справжній файл (якщо є): «3D animation example.pptx» сам проходить усі п'ять слайдів із morph, звук mp3 грає.
Кадри анімації зберігаються мініатюрами й складаються в аркуш — його можна подивитись очима.

    tools/check-pptx-fx.py [тека звіту] [шлях до 3D animation example.pptx]
Змінні: ANDROID_SERIAL — який емулятор (за замовчуванням емулятор, що один на зв'язку).
"""
import json
import os
import subprocess
import sys
import tempfile
import time
import urllib.request

HERE = os.path.dirname(os.path.abspath(__file__))
ADB = os.path.expanduser("~/Library/Android/sdk/platform-tools/adb")
OUT = sys.argv[1] if len(sys.argv) > 1 else tempfile.mkdtemp(prefix="slovo-fx-")
EXAMPLE = sys.argv[2] if len(sys.argv) > 2 else os.path.expanduser("~/Downloads/3DPowerPoint-master/3D animation example.pptx")
os.makedirs(OUT, exist_ok=True)
FILES = "/sdcard/Android/data/ua.church.slovo.android/files"
results = []


PORT = 8777
CACHE = "/data/user/0/ua.church.slovo.android/cache"


def log(text):
    print(text, flush=True)


def jhash(text):
    """String.hashCode() із Java: від нього залежить ім'я файла, який Probe «deckurl» кладе в теку кешу програми."""
    h = 0
    for ch in text:
        h = (31 * h + ord(ch)) & 0xFFFFFFFF
    return h - (1 << 32) if h >= 1 << 31 else h


def fetched(name):
    """Де в теці програми опиниться файл, завантажений Probe «deckurl» з цього комп'ютера."""
    url = "http://10.0.2.2:%d/%s" % (PORT, name)
    return url, "%s/probe-%d%s" % (CACHE, abs(jhash(url)), os.path.splitext(name)[1])


def adb(*args, timeout=120):
    return subprocess.run([ADB] + list(args), capture_output=True, text=True, timeout=timeout).stdout


def record(name, ok, detail):
    results.append((name, ok, detail))
    log("  %s %s — %s" % ("✅" if ok else "❌", name, detail))


def probe(commands, seconds):
    """Крок(и) Probe на пристрої; повертає всі рядки JSON за цей час."""
    out = subprocess.run([os.path.join(HERE, "probe.sh"), commands, str(seconds)], capture_output=True, text=True, timeout=seconds + 90).stdout
    lines = []
    for line in out.splitlines():
        if line.startswith("{"):
            try:
                lines.append(json.loads(line))
            except ValueError:
                pass
    return lines


def last(lines, key):
    for item in reversed(lines):
        if key in item:
            return item
    return {}


def state(lines):
    return last(lines, "tab")


def fx(lines):
    return state(lines).get("fx", {})


def watch(lines):
    return last(lines, "fxwatch").get("fxwatch", {})


def sheet(prefix, name):
    """Складає мініатюри кадрів fx-<prefix>-N.jpg з пристрою в один аркуш."""
    names = [n for n in adb("shell", "ls", FILES).split() if n.startswith("fx-%s-" % prefix)]
    if not names:
        return
    from PIL import Image
    folder = tempfile.mkdtemp(prefix="fx-frames-")
    images = []
    for n in sorted(names):
        adb("pull", "%s/%s" % (FILES, n), folder)
        images.append(Image.open(os.path.join(folder, n)).convert("RGB"))
    cols = min(6, len(images))
    rows = (len(images) + cols - 1) // cols
    w, h = images[0].size
    canvas = Image.new("RGB", (cols * w, rows * h), (30, 30, 30))
    for i, im in enumerate(images):
        canvas.paste(im, ((i % cols) * w, (i // cols) * h))
    canvas.save(os.path.join(OUT, name))
    adb("shell", "rm", "-f", *["%s/%s" % (FILES, n) for n in names])
    log("    аркуш кадрів: %s (%d кадрів)" % (os.path.join(OUT, name), len(images)))


def main():
    fixture = os.path.join(OUT, "fx-effects.pptx")
    subprocess.run([sys.executable, os.path.join(HERE, "make-fx-pptx.py"), fixture], check=True)
    # Читати з /sdcard програмі без дозволу не можна — файли віддаємо їй по мережі (Probe «deckurl»).
    server = subprocess.Popen([sys.executable, "-m", "http.server", str(PORT), "--bind", "0.0.0.0", "--directory", OUT],
                              stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    try:
        time.sleep(1.5)
        return run(fixture)
    finally:
        server.terminate()


def run(fixture):
    url, path = fetched("fx-effects.pptx")
    adb("shell", "rm", "-f", *["%s/%s" % (FILES, n) for n in adb("shell", "ls", FILES).split() if n.startswith("fx-") and n.endswith(".jpg")])

    log("1. Самоперевірка на пристрої")
    lines = probe("license:accept;;lang:uk;;deckurl:%s;;wait:3000;;fxcheck:%s" % (url, path), 75)
    done = last(lines, "fxcheckDone")
    for item in lines:
        if "fxcheck" in item:
            record(item["fxcheck"], item["ok"], item["detail"])
    record("Самоперевірка дійшла до кінця", bool(done) and done.get("failed", 1) == 0, "пройшло %s, не пройшло %s" % (done.get("passed"), done.get("failed")))

    log("2. Показ у залі")
    lines = probe("prefb:pptxEffects=true;;prefb:pptxAuto=false;;deckurl:%s;;wait:2500;;deckpage:1;;wait:5000;;state" % url, 26)
    f = fx(lines)
    record("Слайд 1 у залі до першого клацання", f.get("holding") is True and f.get("page") == 1 and f.get("steps") == 0 and state(lines).get("kind") == "page",
           "зал: %s, у програвачі: сторінка %s, кроків %s" % (state(lines).get("kind"), f.get("page"), f.get("steps")))

    lines = probe("fxwatch:1800,fade;;next;;wait:2300;;state", 8)
    w, f = watch(lines), fx(lines)
    record("Крок «з'являється» йде кадрами в зал", w.get("animFrames", 0) >= 4 and w.get("distinct", 0) >= 3 and f.get("steps") == 1,
           "кадрів анімації %s, різних %s, кроків виконано %s (чекали ≥4, ≥3, 1)" % (w.get("animFrames"), w.get("distinct"), f.get("steps")))
    sheet("fade", "кадри-1-з'являється.png")

    lines = probe("fxwatch:1800,fly;;next;;wait:2300;;state", 8)
    w, f = watch(lines), fx(lines)
    record("Крок «влітає зліва» йде кадрами в зал", w.get("animFrames", 0) >= 4 and w.get("distinct", 0) >= 3 and f.get("steps") == 2,
           "кадрів анімації %s, різних %s, кроків виконано %s" % (w.get("animFrames"), w.get("distinct"), f.get("steps")))
    sheet("fly", "кадри-2-влітає.png")

    lines = probe("fxwatch:2200,push;;next;;wait:2700;;state", 9)
    w, f = watch(lines), fx(lines)
    record("Перехід на слайд 2 (виїзд знизу) йде кадрами в зал", w.get("animFrames", 0) >= 6 and w.get("distinct", 0) >= 4 and f.get("page") == 2 and f.get("transitions", 0) >= 1
           and state(lines).get("kind") == "page", "кадрів %s, різних %s, слайд %s, переходів %s (чекали ≥6, ≥4, 2, ≥1)" % (w.get("animFrames"), w.get("distinct"), f.get("page"), f.get("transitions")))
    sheet("push", "кадри-3-перехід.png")

    lines = probe("fxwatch:2400,morph;;next;;wait:2900;;state", 10)
    w, f = watch(lines), fx(lines)
    record("Morph на слайд 3 іде кадрами в зал", w.get("animFrames", 0) >= 6 and w.get("distinct", 0) >= 4 and f.get("page") == 3 and f.get("transitions", 0) >= 2,
           "кадрів %s, різних %s, слайд %s, переходів %s" % (w.get("animFrames"), w.get("distinct"), f.get("page"), f.get("transitions")))
    sheet("morph", "кадри-4-morph.png")

    lines = probe("next;;wait:3500;;state", 9)
    f = fx(lines)
    record("Вставлений звук грає сам на слайді 4", f.get("page") == 4 and f.get("playing") == 1, "слайд %s, звуків, що грають: %s (чекали 1) %s" % (f.get("page"), f.get("playing"), f.get("mediaProblem", "")))
    lines = probe("hide;;wait:1200;;state", 5)
    f = fx(lines)
    record("«Сховати» зупиняє звук слайда", f.get("playing") == 0, "звуків, що грають після «Сховати»: %s" % f.get("playing"))

    lines = probe("deckpage:5;;fxwatch:6000,video;;wait:7500;;state", 20)
    w, f = watch(lines), fx(lines)
    spread = w.get("centerGreenMax", 0) - w.get("centerGreenMin", 0)
    record("Ролик у слайді йде кадрами в зал", f.get("videoFrames", 0) > 10 and w.get("distinct", 0) >= 6 and spread > 20,
           "кадрів відео %s, різних кадрів у залі %s, зелений у центрі %s…%s (росте 0→230), програє: %s %s" % (
               f.get("videoFrames"), w.get("distinct"), w.get("centerGreenMin"), w.get("centerGreenMax"), f.get("playing"), f.get("mediaProblem", "")))
    sheet("video", "кадри-5-ролик.png")
    probe("hide;;wait:800", 4)

    lines = probe("deckpage:1;;wait:2500;;next;;wait:1500;;next;;wait:1500;;prev;;wait:1500;;state", 14)
    f = fx(lines)
    record("«Назад» знімає крок анімації, а не йде на інший слайд", f.get("page") == 1 and f.get("steps") == 1, "слайд %s, виконано кроків %s (чекали 1 і 1)" % (f.get("page"), f.get("steps")))

    probe("deckpage:1;;wait:4500", 10)
    f0 = fx(probe("deckpage:2;;wait:4500;;state", 12))
    f = fx(probe("prev;;wait:4000;;state", 10))
    record("«Назад» на попередній слайд: він встає зібраним і без свого переходу", f.get("page") == 1 and f.get("steps") == 2 and f.get("transitions") == f0.get("transitions"),
           "слайд %s, виконано кроків %s (чекали 2), переходів було %s, стало %s" % (f.get("page"), f.get("steps"), f0.get("transitions"), f.get("transitions")))

    steps_before = f.get("stepsRun", 0)
    lines = probe("prefb:pptxEffects=false;;deckpage:1;;wait:2200;;fxwatch:1200;;next;;wait:1500;;state", 9)
    w, f = watch(lines), fx(lines)
    record("З вимкненими «Ефектами» кадрів анімації немає, слайди — нерухомі сторінки", f.get("effects") is False and w.get("animFrames", 1) == 0 and f.get("stepsRun") == steps_before,
           "ефекти: %s, кадрів анімації %s, кроків виконано %s (було %s); слайд у залі: %s" % (f.get("effects"), w.get("animFrames"), f.get("stepsRun"), steps_before, state(lines).get("label")))
    probe("prefb:pptxEffects=true;;hide", 4)

    log("3. Справжній файл")
    if os.path.exists(EXAMPLE):
        import shutil
        shutil.copy(EXAMPLE, os.path.join(OUT, "3d.pptx"))
        url3, path3 = fetched("3d.pptx")
        # Показ одним проходом: «усе само» (advTm=0) — кадри міряємо з першої миті, а не по завершенні.
        base = fx(probe("prefb:pptxEffects=true;;prefb:pptxAuto=true;;hide;;wait:500;;state", 6)).get("transitions", 0)
        lines = probe("deckurl:%s;;wait:3000;;fxwatch:26000,real;;deckpage:1;;wait:27000;;state" % url3, 48)
        w, f = watch(lines), fx(lines)
        record("3D animation example: перехід morph між слайдами йде кадрами", w.get("animFrames", 0) >= 10 and w.get("distinct", 0) >= 6 and f.get("transitions", 0) - base >= 3,
               "кадрів %s, різних %s, переходів morph за показ %s (чекали ≥3)" % (w.get("animFrames"), w.get("distinct"), f.get("transitions", 0) - base))
        record("3D animation example: пройшов усі п'ять слайдів сам (advTm=0)", f.get("page") == 5, "зараз слайд %s з 5" % f.get("page"))
        record("3D animation example: звук mp3 заграв сам і грає через слайди", f.get("playing") == 1,
               "звуків, що грають наприкінці (слайд %s): %s; %s %s" % (f.get("page"), f.get("playing"), f.get("media", ""), f.get("mediaProblem", "")))
        sheet("real", "кадри-6-3d-приклад.png")
        probe("hide;;wait:800", 4)
    else:
        log("  справжнього файла немає (%s) — частину пропущено" % EXAMPLE)

    bad = [r for r in results if not r[1]]
    log("")
    log("ПІДСУМОК: %d з %d перевірок пройшло" % (len(results) - len(bad), len(results)))
    with open(os.path.join(OUT, "звіт.txt"), "w", encoding="utf-8") as report:
        for name, ok, detail in results:
            report.write("%s %s — %s\n" % ("OK  " if ok else "FAIL", name, detail))
    return 1 if bad else 0


if __name__ == "__main__":
    sys.exit(main())
