#!/usr/bin/python3
# -*- coding: utf-8 -*-
"""Перевірка ВСІХ виводів «Слова» перед кожною збіркою — щоб старе не ламалось непомітно.

На емуляторі з програмою: показуємо вірш із картинкою тла й міряємо кожен вивід —
той самий кадр, що й у залі (порівняння з еталоном), з тлом, з ефектом переходу
й закриття (за записом виводу), відео (не заставка), титри поверх, тло порожнього
екрана, «Чорний екран». Приймачі — на імітаторах (tools/fake-receivers.py).
Наприкінці — таблиця ✅/❌ і файл звіту.

    tools/check-outputs.py [тека для звіту]

Потрібно: емулятор з програмою (adb), ffmpeg, Службові/ndi-mac/libndi6.dylib,
у збірці — NDI для x86_64 (ABIS="… x86_64" tools/fetch-ndi.sh --accept-license).
"""
import glob
import json
import re
import os
import shutil
import subprocess
import sys
import tempfile
import time

from PIL import Image, ImageChops, ImageStat

HERE = os.path.dirname(os.path.abspath(__file__))
# Вікно другого екрана емулятора на знімку головного (1080×2280): 640×360 у лівому горішньому куті.
OVERLAY = (0, 0, 640 / 1080, 360 / 2280)
ROOT = os.path.dirname(HERE)
ADB = os.path.expanduser("~/Library/Android/sdk/platform-tools/adb")
OUT = sys.argv[1] if len(sys.argv) > 1 else tempfile.mkdtemp(prefix="slovo-check-")
os.makedirs(OUT, exist_ok=True)
FILES = "/sdcard/Android/data/ua.church.slovo.android/files"
APPBG = "/data/user/0/ua.church.slovo.android/files/backgrounds/check-bg.jpg"
NDILIB = os.path.join(ROOT, "Службові/ndi-mac/libndi6.dylib")
results = []


def log(text):
    print(text, flush=True)


def adb(*args, check=False, timeout=60):
    return subprocess.run([ADB] + list(args), capture_output=True, text=True, timeout=timeout, check=check).stdout


def probe(commands, wait=4):
    if not commands.endswith("state"):
        commands += ";;state"
    out = subprocess.run([os.path.join(HERE, "probe.sh"), commands, str(wait)], capture_output=True, text=True, timeout=120).stdout
    lines = [l for l in out.splitlines() if l.startswith("{")]
    for l in reversed(lines):
        try:
            return json.loads(l)
        except Exception:
            continue
    return {}


def send(commands):
    """Команда програмі без очікування (для запису під час переходу)."""
    adb("shell", "am start -n ua.church.slovo.android/.MainActivity --es probe '%s'" % commands)


def result(name, ok, detail):
    results.append((name, ok, detail))
    log(("✅ " if ok else "❌ ") + name + " — " + detail)


def small(img):
    return img.convert("L").resize((64, 36))


def diff(a, b):
    return ImageStat.Stat(ImageChops.difference(small(a), small(b))).mean[0]


def colorful(img):
    """Середня насиченість (0–255): картинка тла (кольорові смуги) — висока, градієнт і текст — низька."""
    return ImageStat.Stat(img.convert("RGB").resize((64, 36)).convert("HSV")).mean[1]


def mean_rgb(img):
    return [round(v) for v in ImageStat.Stat(img.convert("RGB").resize((32, 18))).mean]


def ffgrab(url, path, extra=(), seconds=1.5, timeout=25):
    """Один кадр з потоку (через ffmpeg); беремо кадр через `seconds` від початку — після ключового."""
    if os.path.exists(path):
        os.remove(path)
    cmd = ["ffmpeg", "-v", "error", "-y"] + list(extra) + ["-i", url, "-ss", str(seconds), "-frames:v", "1", path]
    try:
        subprocess.run(cmd, capture_output=True, timeout=timeout)
    except subprocess.TimeoutExpired:
        return None
    return Image.open(path) if os.path.exists(path) else None


_ndi_port = {False: "5961", True: "5962"}


def ndi_ports():
    """Порти, які зараз слухає програма в діапазоні джерел NDI (5961–5999). Порт кожному джерелу вибирає сама
    бібліотека NDI — після перезапуску з двома джерелами основне буває вже не на 5961."""
    out = adb("shell", "cat /proc/net/tcp /proc/net/tcp6")
    ports = set()
    for line in out.splitlines():
        f = line.split()
        if len(f) > 3 and f[3] == "0A" and ":" in f[1]:
            port = int(f[1].rsplit(":", 1)[1], 16)
            if 5961 <= port <= 5999:
                ports.add(str(port))
    return sorted(ports)


def ndi_try(port, path):
    adb("forward", "tcp:" + port, "tcp:" + port)
    if os.path.exists(path):
        os.remove(path)
    out = subprocess.run(["python3", os.path.join(HERE, "ndi-receive.py"), path, "127.0.0.1:" + port, NDILIB],
                         capture_output=True, text=True, timeout=40).stdout
    return out if os.path.exists(path) else None


def ndi_source(key=False, fallback=None):
    """Адреса джерела NDI: основне (кадр непрозорий) чи прозоре (у кадрі є прозорість). Пошук NDI через емулятор
    не проходить, тож перебираємо порти, які програма слухає, і пробрасуємо потрібний."""
    known = _ndi_port[key]
    ports = ndi_ports()
    if known in ports and len(ports) == 1 and not key:
        return "127.0.0.1:" + known
    probe_png = os.path.join(OUT, "ndi-порт.png")
    for port in ([known] if known in ports else []) + [p for p in ports if p != known]:
        out = ndi_try(port, probe_png)
        if out is None:
            continue
        clear = "(0," in out
        if clear == key:
            _ndi_port[key] = port
            return "127.0.0.1:" + port
    return "127.0.0.1:" + (fallback or known)


def ndi_frame(path, source=None):
    if os.path.exists(path):
        os.remove(path)
    subprocess.run(["python3", os.path.join(HERE, "ndi-receive.py"), path, source or ndi_source(), NDILIB], capture_output=True, timeout=40)
    return Image.open(path) if os.path.exists(path) else None


def key_share(img, rgb):
    """Частка кадру кольору `rgb` (колір замість фону) і частка білого (текст)."""
    px = list(img.convert("RGB").resize((128, 72)).getdata())
    near = sum(1 for p in px if abs(p[0] - rgb[0]) < 70 and abs(p[1] - rgb[1]) < 70 and abs(p[2] - rgb[2]) < 70)
    white = sum(1 for p in px if min(p) > 190)
    return near / len(px), white / len(px)


def page_shot(url, path):
    """Сторінка зали так, як її бачить джерело «Браузер» в OBS: прозоре тло (tools/page-shot.mjs)."""
    if os.path.exists(path):
        os.remove(path)
    out = subprocess.run(["node", os.path.join(HERE, "page-shot.mjs"), url, path, "4000"], capture_output=True, text=True, timeout=60).stdout.strip()
    try:
        info = json.loads(out.splitlines()[-1])
    except Exception:
        info = {}
    return (Image.open(path) if os.path.exists(path) else None), info


def alpha_share(img):
    """Частки прозорих і непрозорих пікселів."""
    a = img.convert("RGBA").getchannel("A").histogram()
    n = float(sum(a))
    return sum(a[:8]) / n, sum(a[248:]) / n


def screen(path, display=0):
    subprocess.run([os.path.join(HERE, "shot.sh"), path, str(display), "1280"], capture_output=True, timeout=30)
    return Image.open(path) if os.path.exists(path) else None


def crop(img, box):
    w, h = img.size
    x, y, cw, ch = box
    return img.crop((int(x * w), int(y * h), int((x + cw) * w), int((y + ch) * h)))


def reference():
    path = os.path.join(OUT, "еталон.jpg")
    subprocess.run(["curl", "-s", "-m", "10", "-o", path, "http://127.0.0.1:8090/frame.jpg?w=1280"], timeout=15)
    return Image.open(path) if os.path.exists(path) else None


def fx(make, name, extra=()):
    """Записати перехід (`make()` повертає запис) і порахувати кадри «посередині» (tools/fx-check.py).
    Якщо зміни слайда в записі немає (запис почався запізно) — це не відповідь: записуємо ще раз, до трьох спроб."""
    out = ""
    for attempt in range(3):
        record = make(attempt)
        out = subprocess.run(["python3", os.path.join(HERE, "fx-check.py"), record] + list(extra), capture_output=True, text=True, timeout=120).stdout.strip()
        # Записати ще раз, лише коли запис не відповідає на питання: зміни немає, кадрів замало, або саме на зміні
        # приймач не отримував кадрів (дірка) — і тоді в підсумку видно, скільки було спроб.
        # Зміна в останній чверті запису — перехід у запис цілком не вліз (обірвано), відповіді немає.
        m = re.search(r"кадрів (\d+); .*зміна з кадру (\d+)", out)
        cut = bool(m) and int(m.group(2)) > int(m.group(1)) * 0.75
        # Порожня відповідь — запис не вдався (емулятор не дав записати екран): теж ще раз.
        if out and "однакові" not in out and "замало кадрів" not in out and "дірка" not in out and not cut:
            break
    middle = 0
    for part in out.split(";"):
        if "посередині" in part:
            try:
                middle = int(part.split(":")[1])
            except Exception:
                pass
    result(name, middle >= 2, out.replace("\n", " ") + ("; спроб: %d" % (attempt + 1) if attempt else ""))


def record_ndi(folder, seconds, command, attempt=0):
    shutil.rmtree(folder, ignore_errors=True)
    p = subprocess.Popen(["python3", os.path.join(HERE, "ndi-receive.py"), folder + ".png", ndi_source(), NDILIB, "--record", str(seconds + attempt)],
                         stdout=subprocess.PIPE, stderr=subprocess.PIPE)
    # Перехід — лише тоді, коли кадри вже пишуться.
    until = time.time() + 15
    while time.time() < until and len(glob.glob(os.path.join(folder, "*.png"))) < 10:
        time.sleep(0.2)
    send(command)
    p.wait(timeout=seconds + 30)
    return folder


def record_stream(url, path, seconds, command, extra=(), attempt=0):
    if os.path.exists(path):
        os.remove(path)
    p = subprocess.Popen(["ffmpeg", "-v", "error", "-y"] + list(extra) + ["-i", url, "-t", str(seconds + 2 * attempt), "-c", "copy", path],
                         stdout=subprocess.PIPE, stderr=subprocess.PIPE)
    # Перехід — лише тоді, коли запис уже йде (файл росте).
    until = time.time() + 15
    while time.time() < until and (not os.path.exists(path) or os.path.getsize(path) < 20000):
        time.sleep(0.2)
    time.sleep(0.8 + attempt)
    send(command)
    p.wait(timeout=seconds + 30)
    return path


def record_screen(path, command, display=None, attempt=0):
    adb("shell", "rm", "-f", "/sdcard/rec.mp4")
    args = ["shell", "screenrecord"] + (["--display-id", display] if display else []) + ["--time-limit", str(9 + attempt), "/sdcard/rec.mp4"]
    p = subprocess.Popen([ADB] + args)
    time.sleep(2.0 + attempt)
    send(command)
    p.wait(timeout=40)
    time.sleep(1)
    adb("pull", "/sdcard/rec.mp4", path)
    return path


# Картка «Зал» на головному екрані — праворуч угорі; точне місце залежить від смужок-підказок над нею.
CARD = (0.51, 0.09, 0.47, 0.12)


def find_card(img, ref):
    """Знайти картку «Зал» на знімку: зсуваємо рамку вниз і беремо місце, найсхожіше на еталон."""
    best, box = None, CARD
    for i in range(0, 31):
        y = 0.04 + i * 0.005
        cand = (CARD[0], y, CARD[2], CARD[3])
        d = diff(crop(img, cand), ref)
        if best is None or d < best:
            best, box = d, cand
    return box


def overlay_id():
    out = adb("shell", "dumpsys", "SurfaceFlinger", "--display-id")
    for line in out.splitlines():
        if "overlay" in line.lower() or "virtual" in line.lower():
            return line.split()[1]
    return None


def main():
    log("звіт: " + OUT)
    # Підготовка: картинка тла (кольорові смуги — видно, чи є тло), ролик, імітатори приймачів, виводи.
    bg = os.path.join(OUT, "check-bg.jpg")
    subprocess.run(["ffmpeg", "-v", "error", "-y", "-f", "lavfi", "-i", "smptehdbars=s=1280x720", "-frames:v", "1", bg], check=True)
    clip = os.path.join(OUT, "clip.mp4")
    subprocess.run(["ffmpeg", "-v", "error", "-y", "-f", "lavfi", "-i", "testsrc2=s=640x360:r=25", "-f", "lavfi", "-i", "sine=f=440",
                    "-t", "30", "-c:v", "libx264", "-pix_fmt", "yuv420p", "-c:a", "aac", "-shortest", clip], check=True)
    # Журнал програми під час усієї перевірки: зависання головного потоку (сторож), ефір, приймачі.
    logcat = subprocess.Popen([ADB, "logcat", "-v", "time", "-s", "SlovoWatch:W", "SlovoRtmp:I", "SlovoOut:I", "SlovoNdi:*", "SlovoLive:*", "SlovoImages:*", "AndroidRuntime:E"],
                              stdout=open(os.path.join(OUT, "журнал-програми.txt"), "w"), stderr=subprocess.DEVNULL)
    # Свій спосіб показу приймачів (devmode) з перерваного прогону — прибрати: інакше телевізор іде «кадрами».
    probe("license:accept;;lang:uk;;rtmp:off;;udp:off;;ndi:off;;live:off;;disconnect;;devmode:DLNA=-1;;devmode:Chromecast=-1;;devmode:AirPlay=-1", 8)
    # Після першого прийняття угоди її екран на емуляторі буває, що лишається поверх програми (стенд) — перезапуск.
    # NDI й потік перед цим вимкнено: з ними програма під час запуску питає дозвіл на звук (системне вікно поверх).
    adb("shell", "am", "force-stop", "ua.church.slovo.android")
    time.sleep(2)
    probe("state", 15)
    adb("push", bg, FILES + "/check-bg.jpg")
    adb("push", clip, FILES + "/clip.mp4")
    for port in ("8090", "5960", "5961", "5962"):
        adb("forward", "tcp:" + port, "tcp:" + port)
    adb("forward", "tcp:18554", "tcp:8554")
    fake_dir = os.path.join(OUT, "імітатори")
    os.makedirs(fake_dir, exist_ok=True)
    subprocess.run(["pkill", "-f", "fake-receivers.py"])
    env = dict(os.environ, SLOVO_FAKE_DLNA="strict")
    fake = subprocess.Popen(["/usr/bin/python3", os.path.join(HERE, "fake-receivers.py"), fake_dir], env=env,
                            stdout=open(os.path.join(fake_dir, "out.txt"), "w"), stderr=subprocess.STDOUT)
    time.sleep(2)
    state = probe("nobg:off;;nobg:color=#000000;;prefb:externalAsk=false;;prefb:externalDisplay=true;;prefi:liveW=960;;prefi:ndiW=1280;;prefi:frameW=1280;;ndi:off;;hallres:0;;bgadd:%s/check-bg.jpg;;stylebg:0,%s;;blankbg:;;prefi:effect=1;;prefi:effectMs=1000;;"
                  "prefi:effectClose=1;;prefi:effectCloseMs=1000;;ndi:on;;live:on;;udp:10.0.2.2:5004;;tab:bible;;go:Ів 3:16;;show" % (FILES, APPBG), 25)
    program = state.get("program", {})
    result("Кадр зали на відеокарті", bool(program.get("on")), "розмір %s, проблема «%s»" % (program.get("size"), program.get("problem", "")))
    time.sleep(2)

    # 1. Той самий кадр і з тлом — на кожному виводі.
    ref = reference()
    if ref is None:
        result("Еталонний кадр (/frame.jpg)", False, "сервер не віддав кадр")
        return finish(fake)
    ref.save(os.path.join(OUT, "еталон.png"))
    base_color = colorful(ref)
    result("Тло-картинка в еталоні", base_color > 60, "насиченість %.0f (картинка — кольорові смуги)" % base_color)
    outputs = []
    main = screen(os.path.join(OUT, "головний.png"))
    card = CARD
    if main:
        card = find_card(main, ref)
        outputs.append(("Картка «Зал» у програмі", crop(main, card)))
    # Другий екран емулятора («Overlay») Android малює напівпрозорим вікном 640×360 у лівому горішньому куті
    # головного екрана — його й беремо зі знімка (крізь нього трохи видно програму, тож поріг ширший).
    adb("shell", "settings", "put", "global", "overlay_display_devices", "1280x720/213")
    time.sleep(5)
    ext_full = screen(os.path.join(OUT, "зовнішній.png"))
    ext = crop(ext_full, OVERLAY) if ext_full else None
    outputs.append(("NDI", ndi_frame(os.path.join(OUT, "ndi.png"))))
    outputs.append(("RTSP", ffgrab("rtsp://127.0.0.1:18554/slovo", os.path.join(OUT, "rtsp.png"), ["-rtsp_transport", "tcp"])))
    outputs.append(("HTTP MPEG-TS", ffgrab("http://127.0.0.1:8090/live.ts", os.path.join(OUT, "ts.png"))))
    outputs.append(("HLS", ffgrab("http://127.0.0.1:8090/live.m3u8", os.path.join(OUT, "hls.png"), seconds=0.5)))
    outputs.append(("MJPEG", ffgrab("http://127.0.0.1:8090/stream.mjpg", os.path.join(OUT, "mjpeg.png"), ["-f", "mpjpeg"], seconds=0)))
    outputs.append(("Кадр JPEG (/frame.jpg)", ref))
    udp = os.path.join(OUT, "udp.png")
    outputs.append(("MPEG-TS по UDP", ffgrab("udp://127.0.0.1:5004?timeout=15000000&overrun_nonfatal=1&fifo_size=1000000", udp)))
    for name, img in outputs:
        if img is None:
            result(name + ": кадр", False, "кадру немає")
            continue
        d, c = diff(img, ref), colorful(img)
        result(name + ": той самий кадр із тлом", d < 25 and c > base_color * 0.6, "відмінність від еталону %.1f, насиченість %.0f" % (d, c))
    if ext is None:
        result("Зовнішній екран (кабель): кадр", False, "кадру немає")
    else:
        d, c = diff(ext, ref), colorful(ext)
        result("Зовнішній екран (кабель): той самий кадр із тлом", d < 40 and c > base_color * 0.4, "відмінність від еталону %.1f (вікно напівпрозоре), насиченість %.0f" % (d, c))

    # RTSP так, як підключаються VLC, OBS і vMix (спершу UDP; сервер відповідає «лише TCP» — приймач перепитує).
    img = ffgrab("rtsp://127.0.0.1:18554/slovo", os.path.join(OUT, "rtsp-типово.png"), seconds=1)
    result("RTSP із налаштуваннями приймача за замовчуванням", img is not None and diff(img, ref) < 25,
           "кадр отримано" if img is not None else "кадру немає")
    st = probe("state", 3)
    lag = str(st.get("live", {}).get("lagMs", "?/?"))
    try:
        avg = int(lag.split("/")[0])
    except Exception:
        avg = 99999
    result("Кадр не чекає в черзі кодера", avg < 300, "затримка в кодері сер./найб. %s мс (емулятор; на телефоні кодер апаратний)" % lag)

    # 2. Сторінка зали в браузері.
    try:
        page = subprocess.run(["curl", "-s", "-m", "8", "http://127.0.0.1:8090/"], capture_output=True, text=True).stdout
        st = json.loads(subprocess.run(["curl", "-s", "-m", "8", "http://127.0.0.1:8090/state"], capture_output=True, text=True).stdout)
        result("Сторінка зали в браузері", "frame.jpg" in page and "caption.png" in page and st.get("kind") == "text",
               "сторінка %d байт, стан: %s, ефект %s/%s мс" % (len(page), st.get("kind"), st.get("effect"), st.get("ms")))
    except Exception as e:
        result("Сторінка зали в браузері", False, str(e))

    # 3. Ефект переходу й закриття — за записом виводу.
    fx(lambda n: record_ndi(os.path.join(OUT, "ndi-перехід"), 4, "next", n), "Ефект переходу: NDI")
    fx(lambda n: record_stream("rtsp://127.0.0.1:18554/slovo", os.path.join(OUT, "rtsp-перехід.mp4"), 8, "next", ["-rtsp_transport", "tcp"], n), "Ефект переходу: RTSP")
    fx(lambda n: record_screen(os.path.join(OUT, "головний-перехід.mp4"), "next", None, n), "Ефект переходу: картка «Зал»", [",".join("%.4f" % v for v in card)])
    fx(lambda n: record_screen(os.path.join(OUT, "зовнішній-перехід.mp4"), "next", None, n), "Ефект переходу: зовнішній екран", [",".join(str(v) for v in OVERLAY)])

    # Мала роздільність зали — на зовнішньому екрані все одно на весь екран (без чорних полів).
    probe("hallres:540", 6)
    time.sleep(3)
    small_ext = screen(os.path.join(OUT, "зовнішній-540.png"))
    if small_ext:
        win = crop(small_ext, OVERLAY)
        edges = [colorful(crop(win, box)) for box in ((0, 0.3, 0.04, 0.4), (0.96, 0.3, 0.04, 0.4), (0.3, 0, 0.4, 0.04), (0.3, 0.96, 0.4, 0.04))]
        st = probe("state", 3)
        result("Мала роздільність (540p) — на весь зовнішній екран", min(edges) > 25,
               "кадр зали %s; насиченість біля країв %s (чорні поля дали б ~0)" % (st.get("program", {}).get("size"), [round(e) for e in edges]))
    probe("hallres:0", 6)
    fx(lambda n: record_ndi(os.path.join(OUT, "ndi-закриття"), 4, "hide" if n == 0 else "go:Ів 3:16;;show;;wait:2500;;hide", n), "Ефект закриття: NDI")

    # 3а. NDI без відеокарти (так буває на деяких телефонах): тло й перехід — теж.
    probe("ndi:cpu;;go:Ів 3:16;;show", 8)
    time.sleep(2)
    img = ndi_frame(os.path.join(OUT, "ndi-процесор.png"))
    result("NDI без відеокарти: кадр із тлом", img is not None and diff(img, ref) < 25 and colorful(img) > base_color * 0.6,
           ("відмінність від еталону %.1f, насиченість %.0f" % (diff(img, ref), colorful(img))) if img else "кадру немає")
    fx(lambda n: record_ndi(os.path.join(OUT, "ndi-процесор-перехід"), 4, "next", n), "NDI без відеокарти: ефект переходу")
    probe("ndi:gpu", 8)

    # 3б. Друге, прозоре джерело NDI («… Key»): текст без тла, а основне — повне.
    probe("ndi:keyed;;go:Ів 3:16;;show", 10)
    time.sleep(2)
    key_png = os.path.join(OUT, "ndi-key.png")
    out = subprocess.run(["python3", os.path.join(HERE, "ndi-receive.py"), key_png, ndi_source(key=True), NDILIB], capture_output=True, text=True, timeout=40).stdout
    result("NDI: друге джерело — текст на прозорому тлі", "(0, 255)" in out, out.strip().split("\n")[-2] if out.strip() else "кадру немає")
    img = ndi_frame(os.path.join(OUT, "ndi-основне-з-ключем.png"))
    result("NDI: основне джерело й при другому — з тлом", img is not None and colorful(img) > base_color * 0.6,
           ("насиченість %.0f" % colorful(img)) if img else "кадру немає")
    probe("ndi:solid", 8)

    # 4. Тло порожнього екрана й «Чорний екран».
    probe("hide;;blankbg:#2050C0", 3)   # тло ПОРОЖНЬОГО екрана — спершу сховати слайд
    time.sleep(1.5)
    img = ndi_frame(os.path.join(OUT, "ndi-порожній.png"))
    rgb = mean_rgb(img) if img else [0, 0, 0]
    result("Тло порожнього екрана в NDI", rgb[2] > 120 and rgb[2] > rgb[0] + 40, "середній колір %s (синій)" % rgb)
    probe("black", 3)
    time.sleep(1.5)
    img = ndi_frame(os.path.join(OUT, "ndi-чорний.png"))
    rgb = mean_rgb(img) if img else [255, 255, 255]
    result("«Чорний екран» — справді чорний", max(rgb) < 12, "середній колір %s" % rgb)
    probe("black;;blankbg:", 3)

    # 5. Титри поверх картинки.
    probe("go:Ів 3:16;;show", 4)
    time.sleep(1.5)
    plain = ndi_frame(os.path.join(OUT, "ndi-без-титрів.png"))
    probe("tab:captions;;say:Бог є любов і хто перебуває в любові;;captionshow", 4)
    time.sleep(1.5)
    withcap = ndi_frame(os.path.join(OUT, "ndi-титри.png"))
    if plain and withcap:
        bottom = (0, 0.75, 1, 0.25)
        d = diff(crop(withcap, bottom), crop(plain, bottom))
        result("Титри поверх у NDI", d > 4, "різниця внизу кадру %.1f" % d)
    else:
        result("Титри поверх у NDI", False, "кадру немає")
    cap = subprocess.run(["curl", "-s", "-m", "8", "-o", os.path.join(OUT, "caption.png"), "-w", "%{http_code}", "http://127.0.0.1:8090/caption.png?w=1280"],
                         capture_output=True, text=True).stdout
    result("Титри на сторінці зали (/caption.png)", cap == "200", "код %s" % cap)
    # «Очистити» — ВИДАЛЯЄ все: і в залі, і у вікні; запізніла фраза старого рушія не повертається.
    st = probe("say:Ще одна фраза;;captionclear;;saystale:Запізніла фраза з буфера рушія", 5)
    result("Титри: «Очистити» видаляє весь текст, запізніле не повертається", st.get("caption") == "" and st.get("captionText") == "",
           "у залі «%s», у вікні «%s»" % (st.get("caption"), st.get("captionText")))
    st = probe("say:Нова фраза", 3)
    result("Титри: після «Очистити» нове йде з чистого", st.get("captionText") == "Нова фраза", "у вікні «%s»" % st.get("captionText"))
    # «Стоп» лише вимикає мікрофон: текст у залі лишається (прибирають «Сховати», «Очистити», таймер) — власник 26.11.
    st = probe("say:Текст що має лишитися після стоп;;captionshow;;wait:500;;captionstop;;wait:800", 4)
    st2 = probe("captionclear;;wait:500", 3)
    result("Титри: «Стоп» вимикає мікрофон, а текст у залі лишається (до «Очистити»)",
           "лишитися після стоп" in st.get("caption", "") and st2.get("caption") == "",
           "після «Стоп» у залі «%s»; після «Очистити» «%s»" % (st.get("caption"), st2.get("caption")))
    # «За заготовкою»: «Очистити» спорожнює зал, і фраза сама не повертається, коли мовець її каже (власник 26.11).
    st1 = probe("captionmode:prepared,Перша фраза про любов Божу до людей|Друга фраза про віру надію й терпіння;;captionshow;;wait:600", 4)
    st2 = probe("captionclear;;wait:400;;say:друга фраза про віру надію й терпіння;;wait:400;;say:про віру надію й терпіння", 4)
    st3 = probe("captionshow;;wait:500", 3)
    result("Титри за заготовкою: «Очистити» — зал порожній і сам не повертається; «Показати» — фраза, до якої дійшов мовець",
           st1.get("caption", "").startswith("Перша") and st2.get("caption") == "" and st3.get("caption", "").startswith("Друга"),
           "показали «%s» → після «Очистити» й мовлення «%s» → «Показати» «%s»" % (st1.get("caption"), st2.get("caption"), st3.get("caption")))
    probe("captionmode:live;;captionclear;;hide;;tab:bible", 3)

    # 6. Відео з файла — у NDI ролик, а не заставка.
    probe("media:%s/clip.mp4;;wait:1500;;show" % FILES, 6)
    time.sleep(2)
    img = ndi_frame(os.path.join(OUT, "ndi-відео.png"))
    c = colorful(img) if img else 0
    result("Відео в NDI (кадр ролика, не заставка)", c > 80, "насиченість %.0f (ролик — кольорова таблиця)" % c)
    probe("hide", 3)

    # 7. Приймачі на імітаторах: потік зали (типово) і кадри.
    probe("go:Ів 3:16;;show;;castmode:2;;connect:DLNA@10.0.2.2", 14)
    time.sleep(10)
    probe("connect:Chromecast@10.0.2.2", 14)
    time.sleep(8)
    log_text = open(os.path.join(fake_dir, "out.txt"), encoding="utf-8").read()
    # Не лише заголовок: телевізор має справді отримати потік (раніше тут зараховувався й «НЕ забрано: timed out»).
    # І не байти: порожні пакети («залп», вирівнювання) байтів додають — рахуються кадри відео за 6 с.
    got = re.search(r"MPEG-TS: забрано (\d+) байт за 6 с: відео й звук (\d+), порожніх (\d+)", log_text)
    frames_ts = re.search(r"MPEG-TS: кадрів відео .*nb_read_frames=(\d+)", log_text)
    nframes = int(frames_ts.group(1)) if frames_ts else 0
    live_flag = re.search(r"MPEG-TS: video/mp2t, DLNA ([^,]+)", log_text)
    result("DLNA: потік позначено як живе джерело (прапорець SP)", bool(live_flag) and "FLAGS=8" in live_flag.group(1),
           live_flag.group(1) if live_flag else "заголовка contentFeatures немає")
    result("DLNA: потік зали (MPEG-TS) телевізор забрав — кадри відео йдуть і після залпу", bool(got) and nframes >= 50 and "MPEG-TS НЕ забрано" not in log_text,
           ("за 6 с: %s байт, із них відео й звук %s, порожніх %s; кадрів відео %d" % (got.group(1), got.group(2), got.group(3), nframes)) if got
           else "журнал імітатора: " + "; ".join(l.strip() for l in log_text.splitlines() if "MPEG-TS" in l)[-200:])
    # Журнал програми пишеться весь час перевірки (probe.sh чистить logcat — тому з файла).
    burst_line = [l for l in open(os.path.join(OUT, "журнал-програми.txt"), encoding="utf-8", errors="replace").read().splitlines() if "залп" in l]
    result("DLNA: залп одразу після ключового кадру (запас телевізора наповнюється за мить)", bool(burst_line),
           burst_line[-1].split("SlovoOut", 1)[-1][-120:] if burst_line else "у журналі приймачів залпу немає")
    result("Chromecast: потік зали (HLS) забрано", "HLS: шматок" in log_text and "HLS НЕ забрано" not in log_text,
           "журнал імітатора: " + "; ".join(l.strip()[9:] for l in log_text.splitlines() if "HLS" in l and "#" not in l)[-200:])
    # Кадрами — свій вибір саме для цього телевізора (меню телевізора → «Показувати на ньому кадрами»), спільний лишається «потоком».
    probe("disconnect;;castmode:2", 6)
    mark = len(open(os.path.join(fake_dir, "out.txt"), encoding="utf-8").read())
    probe("devmode:DLNA=0;;connect:DLNA@10.0.2.2", 14)
    for _ in range(3):
        probe("next", 4)
    state = probe("state", 3)
    rec = [r for r in state.get("receivers", []) if r.startswith("DLNA")]
    tail = open(os.path.join(fake_dir, "out.txt"), encoding="utf-8").read()[mark:]
    result("DLNA кадрами: картинка 1920×1080 (на весь екран телевізора)", "frame.jpg?w=1920" in tail, "адреси кадрів у журналі імітатора")
    result("DLNA кадрами: 4 слайди без розриву (телевізор, що не бере кадр поверх)", bool(rec) and "[показує]" in rec[0] and tail.count("image/jpeg, код 200") >= 3,
           (rec[0] if rec else "приймача немає") + "; кадрів забрано: %d; перемикань без зупинки (Next): %d" % (tail.count("image/jpeg, код 200"), tail.count("Next → показую")))
    probe("media:%s/clip.mp4;;wait:1500;;show" % FILES, 10)
    time.sleep(4)
    tail = open(os.path.join(fake_dir, "out.txt"), encoding="utf-8").read()[mark:]
    result("DLNA кадрами: відео — сам ролик, не заставка", "video/mp4, код 206" in tail or "video/mp4, код 200" in tail, "ролик забрано" if "video/mp4" in tail else "ролика не забрано")
    probe("devmode:DLNA=-1", 3)
    probe("hide;;disconnect;;castmode:2", 5)

    # 8. Ефір RTMP.
    rtmp_file = os.path.join(OUT, "rtmp.flv")
    if os.path.exists(rtmp_file):
        os.remove(rtmp_file)
    server = subprocess.Popen(["ffmpeg", "-v", "error", "-y", "-listen", "1", "-i", "rtmp://127.0.0.1:1935/live/check", "-t", "6", "-c", "copy", rtmp_file],
                              stdout=subprocess.PIPE, stderr=subprocess.PIPE)
    time.sleep(1)
    probe("go:Ів 3:16;;show;;rtmp:rtmp://10.0.2.2:1935/live|check", 5)
    try:
        server.wait(timeout=60)
    except subprocess.TimeoutExpired:
        server.kill()
    info = subprocess.run(["ffprobe", "-v", "error", "-show_entries", "stream=codec_name", "-of", "csv=p=0", rtmp_file], capture_output=True, text=True).stdout.split()
    result("Ефір RTMP (YouTube, Facebook)", "h264" in info and "aac" in info, "у записі: %s" % " ".join(info))
    probe("rtmp:off;;udp:off", 4)

    # 8а. «Без фону» — окремо для кожного виводу; кожен перемикач діє лише на свій вивід.
    no_bg(ref, base_color)

    # 9. Навантаження: вмикати й вимикати потік, ефір, UDP і «Потік зали» підряд, поки приймачі дивляться.
    #    Раніше на такому програма зависала назавжди (кодер і відеокарта чекали одне одного).
    watcher = subprocess.Popen(["ffmpeg", "-v", "error", "-y", "-rtsp_transport", "tcp", "-i", "rtsp://127.0.0.1:18554/slovo", "-t", "60", "-f", "null", "-"],
                               stdout=subprocess.PIPE, stderr=subprocess.PIPE)
    probe("castmode:2;;connect:DLNA@10.0.2.2", 12)
    started = time.time()
    for i in range(4):
        probe("live:off;;live:on;;udp:10.0.2.2:5004;;rtmp:rtmp://10.0.2.2:1999/none|x;;next;;udp:off;;rtmp:off;;castmode:0;;castmode:2;;prev", 4)
        # Перезапуски NDI (роздільність, шлях кадру) — раніше після них NDI лишався без жодного кадру.
        probe("hallres:%d;;ndi:%s;;next;;hallres:0;;ndi:gpu;;prev" % (540 if i % 2 == 0 else 720, "cpu" if i % 2 == 0 else "gpu"), 6)
    # Остання зміна роздільності перезапускає потік — він має знову піти (чекаємо до ~15 с, і видно, скільки).
    waited = time.time()
    for _ in range(5):
        alive = probe("state", 3)
        if alive.get("live") and alive["live"].get("on"):
            break
    on = bool(alive.get("live") and alive["live"].get("on"))
    result("Навантаження: 4 кола вмикань і вимикань виводів", on,
           "за %.0f с; потік після кіл: %s" % (waited - started, ("іде (знову пішов за %.0f с)" % (time.time() - waited)) if on
                                             else "НЕ йде" if alive else "немає відповіді"))
    watcher.kill()
    probe("go:Ів 3:16;;show", 5)
    time.sleep(2)
    img = ndi_frame(os.path.join(OUT, "ndi-після-навантаження.png"))
    result("NDI після всіх перезапусків — кадр із тлом", img is not None and colorful(img) > base_color * 0.6,
           ("насиченість %.0f" % colorful(img)) if img else "кадру немає")
    # NDI вимкнули — джерело справді зникає (передавач зруйновано), увімкнули — знову є.
    last = ndi_source()
    probe("ndi:off", 5)
    gone = ndi_frame(os.path.join(OUT, "ndi-вимкнено.png"), last)
    probe("ndi:on", 8)
    back = ndi_frame(os.path.join(OUT, "ndi-знову.png"))
    result("NDI: вимкнули — джерела немає, увімкнули — є", gone is None and back is not None,
           "після вимкнення: %s; після вмикання: %s" % ("кадр є (джерело лишилось!)" if gone else "кадрів немає", "кадр є" if back else "кадрів немає"))
    who_check()
    captions_restart()
    probe("disconnect;;live:off", 5)
    return finish(fake)


def who_check():
    """«Хто підключений»: справжні клієнти — RTSP (ffmpeg), MPEG-TS (curl), сторінка зали, NDI — видно в переліку з адресами."""
    probe("live:on;;ndi:on;;go:Ів 3:16;;show", 6)
    clients = [
        subprocess.Popen(["ffmpeg", "-v", "error", "-rtsp_transport", "tcp", "-i", "rtsp://127.0.0.1:18554/slovo", "-t", "40", "-f", "null", "-"],
                         stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL),
        subprocess.Popen(["curl", "-s", "-m", "40", "-o", "/dev/null", "http://127.0.0.1:8090/live.ts"], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL),
        subprocess.Popen(["python3", os.path.join(HERE, "ndi-receive.py"), os.path.join(OUT, "x.png"), ndi_source(), NDILIB, "--seconds", "30"],
                         stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL),
    ]
    subprocess.run(["curl", "-s", "-m", "5", "-o", "/dev/null", "http://127.0.0.1:8090/"])
    time.sleep(10)
    st = probe("who;;wait:1500", 4)
    rows = st.get("who", [])
    titles = ["%s · %s" % (r.get("title"), r.get("detail")) for r in rows]
    has = lambda t, d="": any(r.get("title") == t and d in r.get("detail", "") for r in rows)
    ndi_seen = any(r.get("group") == "NDI" and "дивляться: " in r.get("detail", "") for r in rows)
    result("«Хто підключений»: RTSP, MPEG-TS, сторінка зали й NDI — з адресами й лічильником",
           has("RTSP", "127.0.0.1") and has("HTTP (MPEG-TS)", "127.0.0.1") and has("Сторінка зали", "127.0.0.1") and ndi_seen,
           "; ".join(titles)[:400])
    shot = os.path.join(OUT, "хто-підключений.png")
    with open(shot, "wb") as f:
        subprocess.run([ADB, "exec-out", "screencap", "-p"], stdout=f, timeout=30)
    for p in clients:
        p.kill()
    adb("shell", "input", "keyevent", "KEYCODE_BACK")
    time.sleep(1)


def captions_restart():
    """Режим «За заготовкою» не переживає перезапуску: після нього в залі — сказане, а не старий текст заготовки."""
    probe("captionmode:prepared,СТАРИЙ ТЕКСТ ЗАГОТОВКИ|Друга фраза;;captionshow;;wait:600", 4)
    adb("shell", "am", "force-stop", "ua.church.slovo.android")
    time.sleep(2)
    probe("state", 12)
    st = probe("captionshow;;wait:1200;;say:Новий сказаний текст;;wait:600", 6)
    result("Титри після перезапуску: «Наживо», у залі нове сказане (не старий текст заготовки)",
           st.get("captionPrepared") is False and "Новий сказаний текст" in st.get("caption", "") and "СТАРИЙ" not in st.get("caption", ""),
           "режим заготовки: %s; у залі «%s»" % (st.get("captionPrepared"), st.get("caption")))
    probe("captionclear;;hide;;live:on;;ndi:on;;tab:bible", 8)


def no_bg(ref, base_color):
    GREEN, BLUE = (0, 255, 0), (0, 0, 255)
    rtsp = "rtsp://127.0.0.1:18554/slovo"
    probe("disconnect;;castmode:2;;nobg:off;;nobg:color=#00FF00;;live:on;;hide;;tab:bible;;go:Ів 3:16;;show", 6)
    time.sleep(2)

    # Потік H.264 без фону: текст на зеленому; зал і NDI — з тлом, як були.
    probe("nobg:live=1", 5)
    time.sleep(2)
    img = ffgrab(rtsp, os.path.join(OUT, "без-фону-rtsp.png"), ["-rtsp_transport", "tcp"])
    share, white = key_share(img, GREEN) if img else (0, 0)
    ts = ffgrab("http://127.0.0.1:8090/live.ts", os.path.join(OUT, "без-фону-ts.png"))
    ts_share = key_share(ts, GREEN)[0] if ts else 0
    ext_full = screen(os.path.join(OUT, "без-фону-потік-зовнішній.png"))
    ext = crop(ext_full, OVERLAY) if ext_full else None
    ndi = ndi_frame(os.path.join(OUT, "без-фону-потік-ndi.png"))
    result("Без фону — потік H.264: текст на зеленому (RTSP і HTTP)", share > 0.6 and white > 0.01 and ts_share > 0.6,
           "RTSP: зеленого %.0f%%, тексту %.1f%%; HTTP MPEG-TS: зеленого %.0f%%" % (share * 100, white * 100, ts_share * 100))
    result("Без фону потоку — зал і NDI лишаються з тлом", ext is not None and colorful(ext) > base_color * 0.4 and ndi is not None and colorful(ndi) > base_color * 0.6,
           "насиченість: зовнішній %s, NDI %s" % (round(colorful(ext)) if ext else "немає", round(colorful(ndi)) if ndi else "немає"))
    fx(lambda n: record_stream(rtsp, os.path.join(OUT, "без-фону-rtsp-перехід.mp4"), 8, "next", ["-rtsp_transport", "tcp"], n), "Без фону: ефект переходу в потоці (RTSP)")
    probe("media:%s/clip.mp4;;wait:1500;;show" % FILES, 6)
    time.sleep(3)
    img = ffgrab(rtsp, os.path.join(OUT, "без-фону-rtsp-відео.png"), ["-rtsp_transport", "tcp"])
    c = colorful(img) if img else 0
    result("Без фону — відео в потоці (сам ролик, не колір)", c > 80, "насиченість %.0f (ролик — кольорова таблиця)" % c)
    probe("hide;;go:Ів 3:16;;show", 4)

    # Зал без фону (екран по кабелю): текст на синьому; потік — знову з тлом.
    probe("nobg:live=0;;nobg:hall=1;;nobg:color=#0000FF", 5)
    time.sleep(2)
    ext_full = screen(os.path.join(OUT, "без-фону-зовнішній.png"))
    ext = crop(ext_full, OVERLAY) if ext_full else None
    rgb = mean_rgb(ext) if ext else [0, 0, 0]
    img = ffgrab(rtsp, os.path.join(OUT, "без-фону-зал-rtsp.png"), ["-rtsp_transport", "tcp"])
    result("Без фону — зал (зовнішній екран): текст на синьому", rgb[2] > rgb[0] + 60 and rgb[2] > rgb[1] + 60,
           "середній колір вікна %s (вікно емулятора напівпрозоре)" % rgb)
    result("Без фону зали — потік лишається з тлом", img is not None and diff(img, ref) < 25 and colorful(img) > base_color * 0.6,
           ("відмінність від еталону %.1f, насиченість %.0f" % (diff(img, ref), colorful(img))) if img else "кадру немає")
    fx(lambda n: record_screen(os.path.join(OUT, "без-фону-зовнішній-перехід.mp4"), "next", None, n), "Без фону: ефект переходу на зовнішньому екрані",
       [",".join(str(v) for v in OVERLAY)])

    # NDI без фону: основне джерело справді прозоре.
    probe("nobg:hall=0;;nobg:ndi=1", 8)
    time.sleep(2)
    path = os.path.join(OUT, "без-фону-ndi.png")
    out = subprocess.run(["python3", os.path.join(HERE, "ndi-receive.py"), path, ndi_source(), NDILIB], capture_output=True, text=True, timeout=40).stdout
    result("Без фону — NDI, основне джерело прозоре", "(0, 255)" in out, out.strip().split("\n")[-2] if out.strip() else "кадру немає")
    fx(lambda n: record_ndi(os.path.join(OUT, "без-фону-ndi-перехід"), 4, "next", n), "Без фону: ефект переходу в NDI")

    # Сторінка зали без фону — прозора (як її бачить OBS); «?bg=1» — з фоном.
    probe("nobg:ndi=0;;nobg:web=1;;go:Ів 3:16;;show", 6)
    img, info = page_shot("http://127.0.0.1:8090/", os.path.join(OUT, "без-фону-сторінка.png"))
    clear, solid = alpha_share(img) if img else (0, 0)
    layers = [l.get("src", "") for l in info.get("layers", []) if l.get("w")]
    result("Без фону — сторінка зали прозора (джерело «Браузер» в OBS)", clear > 0.5 and solid > 0.01 and info.get("bg") == "rgba(0, 0, 0, 0)" and any("frame.png" in l for l in layers),
           "прозорого %.0f%%, тексту %.1f%%; тло сторінки %s; шар %s" % (clear * 100, solid * 100, info.get("bg"), layers))
    img, info = page_shot("http://127.0.0.1:8090/?bg=1", os.path.join(OUT, "сторінка-з-фоном.png"))
    clear, solid = alpha_share(img) if img else (0, 0)
    result("Сторінка «?bg=1» — з фоном, хоч перемикач і ввімкнено", img is not None and solid > 0.99 and colorful(img) > base_color * 0.6,
           "непрозорого %.0f%%, насиченість %.0f" % (solid * 100, colorful(img) if img else 0))

    # Кадри JPEG і MJPEG без фону — на зеленому; «?bg=1» — з фоном.
    probe("nobg:web=0;;nobg:frames=1;;nobg:color=#00FF00", 5)
    path = os.path.join(OUT, "без-фону-кадр.jpg")
    subprocess.run(["curl", "-s", "-m", "10", "-o", path, "http://127.0.0.1:8090/frame.jpg?w=1280"], timeout=15)
    jpg = Image.open(path) if os.path.exists(path) else None
    mj = ffgrab("http://127.0.0.1:8090/stream.mjpg", os.path.join(OUT, "без-фону-mjpeg.png"), ["-f", "mpjpeg"], seconds=0)
    path1 = os.path.join(OUT, "кадр-bg1.jpg")
    subprocess.run(["curl", "-s", "-m", "10", "-o", path1, "http://127.0.0.1:8090/frame.jpg?w=1280&bg=1"], timeout=15)
    full = Image.open(path1) if os.path.exists(path1) else None
    js, jw = key_share(jpg, GREEN) if jpg else (0, 0)
    ms = key_share(mj, GREEN)[0] if mj else 0
    result("Без фону — кадри JPEG і MJPEG на зеленому", js > 0.6 and jw > 0.01 and ms > 0.6,
           "JPEG: зеленого %.0f%%, тексту %.1f%%; MJPEG: зеленого %.0f%%" % (js * 100, jw * 100, ms * 100))
    result("Кадр «?bg=1» — з фоном", full is not None and diff(full, ref) < 25, ("відмінність від еталону %.1f" % diff(full, ref)) if full else "кадру немає")

    # Усе вимкнули — усі виводи знову з тлом.
    probe("nobg:off;;nobg:color=#000000;;go:Ів 3:16;;show", 6)
    time.sleep(2)
    img = ffgrab(rtsp, os.path.join(OUT, "після-без-фону-rtsp.png"), ["-rtsp_transport", "tcp"])
    ndi = ndi_frame(os.path.join(OUT, "після-без-фону-ndi.png"))
    ok = img is not None and diff(img, ref) < 25 and ndi is not None and diff(ndi, ref) < 25
    result("«Без фону» вимкнули — потік і NDI знову з тлом", ok,
           "відмінність від еталону: RTSP %s, NDI %s" % (round(diff(img, ref), 1) if img else "немає", round(diff(ndi, ref), 1) if ndi else "немає"))


def finish(fake):
    try:
        fake.kill()
    except Exception:
        pass
    time.sleep(1)
    journal = os.path.join(OUT, "журнал-програми.txt")
    text = open(journal, encoding="utf-8", errors="replace").read() if os.path.exists(journal) else ""
    hangs = text.count("головний потік завис")
    result("Головний потік жодного разу не зависав > 3 с", hangs == 0, "зависань: %d (подробиці — журнал-програми.txt)" % hangs)
    crashes = text.count("FATAL EXCEPTION")
    result("Без падінь програми", crashes == 0, "падінь: %d" % crashes)
    adb("shell", "settings", "put", "global", "overlay_display_devices", "none")
    ok = sum(1 for r in results if r[1])
    lines = ["| Перевірка | | Подробиці |", "| --- | --- | --- |"]
    for name, good, detail in results:
        lines.append("| %s | %s | %s |" % (name, "✅" if good else "❌", detail.replace("|", "/")))
    report = "# Перевірка виводів — %s\n\nПройшло %d з %d.\n\n%s\n" % (time.strftime("%Y-%m-%d %H:%M"), ok, len(results), "\n".join(lines))
    open(os.path.join(OUT, "звіт.md"), "w", encoding="utf-8").write(report)
    log("\nПройшло %d з %d. Звіт: %s" % (ok, len(results), os.path.join(OUT, "звіт.md")))
    return 0 if ok == len(results) else 1


if __name__ == "__main__":
    sys.exit(main())
