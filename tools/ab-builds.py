#!/usr/bin/python3
# -*- coding: utf-8 -*-
"""Дві збірки по черзі на тому самому стенді: перехід в основному NDI і в картці «Зал» (кадри «посередині»).

Коли перевірка падає на виводі, якого зміна не торкалась, — чи це зміна, чи завантажений Mac? Ставимо стару
й нову збірки по черзі (навантаження міняється — порівнюються сусідні заміри) і рахуємо те саме.

    tools/ab-builds.py стара.apk нова.apk [тека] [кругів]
"""
import importlib.util
import os
import re
import subprocess
import sys
import time

HERE = os.path.dirname(os.path.abspath(__file__))
old_apk, new_apk = sys.argv[1], sys.argv[2]
rounds = int(sys.argv[4]) if len(sys.argv) > 4 else 2
sys.argv = [sys.argv[0]] + sys.argv[3:4]   # тека звіту — для помічників check-outputs.py
spec = importlib.util.spec_from_file_location("check_outputs", os.path.join(HERE, "check-outputs.py"))
c = importlib.util.module_from_spec(spec)
spec.loader.exec_module(c)


def middle(out):
    m = re.search(r"кадрів посередині: (\d+)", out)
    return int(m.group(1)) if m else -1


def measure(name, apk, i):
    # Стара збірка може мати менший номер версії — поверх нової Android її не поставить: ставимо начисто.
    subprocess.run([c.ADB, "uninstall", "ua.church.slovo.android"], capture_output=True, timeout=120)
    subprocess.run([c.ADB, "install", apk], capture_output=True, timeout=180)
    c.probe("license:accept;;lang:uk", 10)
    c.adb("shell", "am", "force-stop", "ua.church.slovo.android")   # екран угоди на емуляторі буває, що лишається
    time.sleep(2)
    c.probe("state", 15)
    c.probe("license:accept;;lang:uk;;nobg:off;;prefb:externalAsk=false;;prefb:ndiKey=false;;ndi:gpu;;prefi:effect=1;;prefi:effectMs=1000;;"
            "ndi:on;;live:on;;tab:bible;;go:Ів 3:16;;show", 20)
    time.sleep(3)
    c._ndi_port[False] = "5961"
    ndi, card = [], []
    for k, cmd in enumerate(("next", "prev", "next")):
        folder = c.record_ndi(os.path.join(c.OUT, "%s-%d-ndi-%d" % (name, i, k)), 4, cmd)
        out = subprocess.run(["python3", os.path.join(HERE, "fx-check.py"), folder], capture_output=True, text=True, timeout=120).stdout
        ndi.append(middle(out))
    for k, cmd in enumerate(("prev", "next")):
        rec = c.record_screen(os.path.join(c.OUT, "%s-%d-card-%d.mp4" % (name, i, k)), cmd)
        main = c.screen(os.path.join(c.OUT, "%s-card.png" % name))
        ref = c.reference()
        box = c.find_card(main, ref) if main and ref else c.CARD
        out = subprocess.run(["python3", os.path.join(HERE, "fx-check.py"), rec, ",".join("%.4f" % v for v in box)],
                             capture_output=True, text=True, timeout=120).stdout
        card.append(middle(out))
    load = subprocess.run(["uptime"], capture_output=True, text=True).stdout.split("averages:")[-1].strip()
    c.log("%s, коло %d: NDI — кадрів посередині %s; картка «Зал» — %s · навантаження Mac %s" % (name, i + 1, ndi, card, load))


for i in range(rounds):
    measure("стара", old_apk, i)
    measure("нова", new_apk, i)
