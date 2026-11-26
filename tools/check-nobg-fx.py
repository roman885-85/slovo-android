#!/usr/bin/python3
# -*- coding: utf-8 -*-
"""Перехід в основному NDI «Без фону» — новий шлях (шар на відеокарті, UYVA) і старий (процесор), по черзі.

Записує приймачем NDI 6 с навколо зміни слайда й рахує кадри «посередині» (tools/fx-check.py). По черзі, бо
навантаження Mac міняється: порівнювати треба сусідні заміри, а не один прогін.

    tools/check-nobg-fx.py [тека] [кругів]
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

rounds = int(sys.argv[2]) if len(sys.argv) > 2 else 2


def one(kind, i, command):
    c.probe("ndi:%s;;prefb:ndiKey=false;;nobg:ndi=1;;ndi:off;;ndi:on;;tab:bible;;go:Ів 3:16;;show" % kind, 10)
    time.sleep(2)
    ports = c.ndi_ports()
    source = "127.0.0.1:" + (ports[0] if ports else "5961")
    c.adb("forward", "tcp:" + source.split(":")[1], "tcp:" + source.split(":")[1])
    folder = os.path.join(c.OUT, "%s-%d" % (kind, i))
    import glob
    import shutil
    shutil.rmtree(folder, ignore_errors=True)
    p = subprocess.Popen(["python3", os.path.join(HERE, "ndi-receive.py"), folder + ".png", source, c.NDILIB, "--record", "6"],
                         stdout=subprocess.PIPE, stderr=subprocess.PIPE)
    until = time.time() + 15
    while time.time() < until and len(glob.glob(os.path.join(folder, "*.png"))) < 10:
        time.sleep(0.2)
    c.send(command)
    p.wait(timeout=60)
    out = subprocess.run(["python3", os.path.join(HERE, "fx-check.py"), folder], capture_output=True, text=True, timeout=120).stdout.strip()
    st = c.probe("state", 3).get("ndi", {})
    load = subprocess.run(["uptime"], capture_output=True, text=True).stdout.split("averages:")[-1].strip()
    c.log("%s %d (%s): %s · шар намальовано %s, найдовша відрисовка %s мс · навантаження Mac %s" % (
        "відеокарта" if kind == "gpu" else "процесор", i, command, out.replace("\n", " "), st.get("alphaDrawn"), st.get("alphaDrawMaxMs"), load))


for i in range(rounds):
    for kind in ("gpu", "cpu"):
        one(kind, i, "next")
c.probe("nobg:off;;ndi:gpu;;ndi:off", 5)
