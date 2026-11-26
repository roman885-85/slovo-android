#!/usr/bin/python3
# -*- coding: utf-8 -*-
"""Стенд: замір затримки живого потоку H.264 від «Показати» до кадру в приймачі.

Як міряємо: приймач (ffmpeg, як в OBS) декодує потік у крихітні сірі кадри;
сценарій стежить за середньою яскравістю. На пристрої по черзі вмикається й
вимикається «Чорний екран» (команди mark;;black через tools/probe.sh), і
пристрій пише в журнал свій час. Затримка = коли приймач побачив зміну мінус
коли пристрій її зробив; годинники пристрою й Mac звіряються на початку.

    tools/stream-latency.py srt  "srt://127.0.0.1:9000?mode=caller&latency=120"
    tools/stream-latency.py rtsp rtsp://127.0.0.1:8554/slovo [tcp|udp]
    tools/stream-latency.py http http://127.0.0.1:8090/live.ts

Для SRT ffmpeg цього Mac протоколу не має — потік бере srt-live-transmit
(Службові/srt-cache/build-host) і віддає ffmpeg через трубу. Мережі між
емулятором і Mac майже немає — це затримка кодера, протоколу й декодера, не Wi-Fi.
"""
import os
import re
import subprocess
import sys
import threading
import time

HERE = os.path.dirname(os.path.abspath(__file__))
ADB = os.path.expanduser("~/Library/Android/sdk/platform-tools/adb")
SLT = os.path.join(HERE, "..", "Службові", "srt-cache", "build-host", "srt-live-transmit")
W, H = 32, 18

kind, url = sys.argv[1], sys.argv[2]
transport = sys.argv[3] if len(sys.argv) > 3 else "tcp"
low = ["-fflags", "nobuffer", "-flags", "low_delay", "-probesize", "500000", "-analyzeduration", "2000000"]
# passthrough — кожен декодований кадр одразу, без вирівнювання темпу (ffmpeg інакше дублює кадри й затримує видачу).
out = ["-an", "-fps_mode", "passthrough", "-vf", "scale=%d:%d,format=gray" % (W, H), "-f", "rawvideo", "-"]
if kind == "srt":
    source = subprocess.Popen([SLT, "-q", url, "file://con"], stdout=subprocess.PIPE, stderr=subprocess.DEVNULL)
    ffmpeg = subprocess.Popen(["ffmpeg", "-hide_banner", "-loglevel", "error"] + low + ["-f", "mpegts", "-i", "-"] + out,
                              stdin=source.stdout, stdout=subprocess.PIPE)
elif kind == "rtsp":
    source = None
    ffmpeg = subprocess.Popen(["ffmpeg", "-hide_banner", "-loglevel", "error", "-rtsp_transport", transport] + low + ["-i", url] + out,
                              stdout=subprocess.PIPE)
else:
    source = None
    ffmpeg = subprocess.Popen(["ffmpeg", "-hide_banner", "-loglevel", "error"] + low + ["-i", url] + out, stdout=subprocess.PIPE)

changes = []      # (час Mac, яскравість)
frames = [0]


def read():
    last = None
    while True:
        data = ffmpeg.stdout.read(W * H)
        if not data or len(data) < W * H:
            return
        frames[0] += 1
        mean = sum(data) / len(data)
        dark = mean < 20
        if last is None or dark != last:
            changes.append((time.time(), mean, dark))
            last = dark


threading.Thread(target=read, daemon=True).start()


def device_offset():
    """Різниця годинників: пристрій мінус Mac, мс (за найкоротшим обміном)."""
    best = None
    for _ in range(6):
        t0 = time.time()
        r = subprocess.run([ADB, "shell", "date +%s%3N"], capture_output=True, text=True).stdout.strip()
        t1 = time.time()
        if not r.isdigit():
            continue
        rtt = t1 - t0
        offset = int(r) - (t0 + t1) / 2 * 1000
        if best is None or rtt < best[0]:
            best = (rtt, offset)
    return best[1] if best else 0.0


def probe(script):
    subprocess.run([ADB, "logcat", "-c"])
    subprocess.run([ADB, "shell", "am start -n ua.church.slovo.android/.MainActivity --es probe '%s'" % script],
                   capture_output=True)
    for _ in range(40):
        time.sleep(0.1)
        log = subprocess.run([ADB, "logcat", "-d", "-s", "SlovoProbe:I"], capture_output=True, text=True).stdout
        m = re.search(r'"mark":(\d+)', log)
        if m:
            return int(m.group(1))
    return None


for _ in range(30):
    if frames[0] > 0:
        break
    time.sleep(1)   # дати приймачу з'єднатися й почати декодувати
if frames[0] == 0:
    print("приймач не отримав жодного кадру — потік не йде")
    sys.exit(1)
offset = device_offset()
results = []
for i in range(6):
    before = len(changes)
    mark = probe("mark;;black")
    if mark is None:
        print("немає мітки пристрою")
        continue
    deadline = time.time() + 5
    while time.time() < deadline and len(changes) == before:
        time.sleep(0.01)
    if len(changes) > before:
        seen = changes[before][0] * 1000
        latency = seen - (mark - offset)
        results.append(latency)
        print("зміна %d: %4.0f мс" % (i + 1, latency))
    else:
        print("зміна %d: приймач не побачив" % (i + 1))
    time.sleep(1.2)
ffmpeg.kill()
if source:
    source.kill()
if results:
    results.sort()
    print("затримка %s: найменша %.0f мс, серединна %.0f мс, найбільша %.0f мс; кадрів прийнято %d (годинники: пристрій %+.0f мс)"
          % (kind.upper(), results[0], results[len(results) // 2], results[-1], frames[0], offset))
