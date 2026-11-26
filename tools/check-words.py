#!/usr/bin/python3
# -*- coding: utf-8 -*-
"""Перевірка таблиці перекладів інтерфейсу.

Рядки в коді пишуться українською: W.t("Показати"), W.f("Сторінка %d з %d", …).
Таблиця в Words.java дає кожному англійський, російський і німецький
відповідник. Цей сценарій знаходить рядки, яких у таблиці немає, — щоб жодна
кнопка не лишилась українською в англійському чи німецькому інтерфейсі.
"""
import io
import os
import re
import sys

ROOT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "app", "src", "main", "java")
STRING = r'"((?:[^"\\]|\\.)*)"'
USE = re.compile(r'\bW\.(?:t|f)\(\s*' + STRING)
ROW = re.compile(r'^\s*a\(\s*' + STRING + r'\s*,\s*' + STRING + r'\s*,\s*' + STRING + r'\s*,\s*' + STRING + r'\s*\)\s*;', re.M)


def main():
    used = {}
    table = {}
    for folder, _dirs, files in os.walk(ROOT):
        for name in files:
            if not name.endswith(".java"):
                continue
            path = os.path.join(folder, name)
            text = io.open(path, encoding="utf-8").read()
            if name == "Words.java":
                for m in ROW.finditer(text):
                    table[m.group(1)] = m.groups()[1:]
                continue
            for m in USE.finditer(text):
                used.setdefault(m.group(1), name)
    missing = sorted(k for k in used if k not in table)
    empty = sorted(k for k, v in table.items() if not all(v))
    for key in missing:
        print("  немає перекладу: \"%s\"  (%s)" % (key, used[key]))
    for key in empty:
        print("  порожній переклад: \"%s\"" % key)
    # Кількість %-підстановок мусить збігатися в усіх мовах.
    bad = 0
    for key, row in table.items():
        want = re.findall(r"%[sd]", key)
        for text in row:
            if re.findall(r"%[sd]", text) != want:
                print("  різні підстановки: \"%s\" → \"%s\"" % (key, text))
                bad += 1
    unused = len([k for k in table if k not in used])
    print("  рядків у коді: %d, у таблиці: %d (зайвих %d)" % (len(used), len(table), unused))
    return 1 if (missing or empty or bad) else 0


if __name__ == "__main__":
    sys.exit(main())
