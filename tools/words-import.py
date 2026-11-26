#!/usr/bin/python3
# -*- coding: utf-8 -*-
"""Переклади інтерфейсу: tools/words.txt → Words.java.

Рядок у tools/words.txt:
    Український рядок з коду ¦ English ¦ Русский ¦ Deutsch
Український рядок — ключ: він мусить збігатися з тим, що стоїть у коді в
W.t("…") чи W.f("…"), знак у знак (разом із «\\n» і пробілом наприкінці).

    tools/words-import.py            занести переклади у Words.java
    tools/words-import.py --missing  показати рядки з коду, яких у файлі ще немає
"""
import io
import os
import re
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.join(HERE, "..", "app", "src", "main", "java")
WORDS = os.path.join(ROOT, "ua", "church", "slovo", "android", "Words.java")
SOURCE = os.path.join(HERE, "words.txt")
STRING = r'"((?:[^"\\]|\\.)*)"'
USE = re.compile(r'\bW\.(?:t|f)\(\s*' + STRING)


def code_keys():
    keys = []
    for folder, _dirs, files in os.walk(ROOT):
        for name in sorted(files):
            if not name.endswith(".java") or name == "Words.java":
                continue
            text = io.open(os.path.join(folder, name), encoding="utf-8").read()
            for m in USE.finditer(text):
                if m.group(1) not in keys:
                    keys.append(m.group(1))
    return keys


def table():
    rows = {}
    order = []
    for number, line in enumerate(io.open(SOURCE, encoding="utf-8"), 1):
        line = line.rstrip("\n")
        if not line.strip() or line.startswith("#"):
            continue
        parts = line.split(" ¦ ")
        if len(parts) != 4:
            print("рядок %d: не чотири частини: %s" % (number, line[:70]))
            sys.exit(1)
        key = parts[0]
        # Пробіл наприкінці ключа («Мікрофон: ») губиться при розбитті — відновлюємо за кодом нижче.
        rows[key] = parts[1:]
        order.append(key)
    return rows, order


def main():
    rows, order = table()
    keys = code_keys()
    # Ключ із пробілом наприкінці у файлі записано без нього.
    fixed = {}
    for key in keys:
        if key not in rows and key.endswith(" ") and key.rstrip() in rows:
            fixed[key] = [t.rstrip() + " " for t in rows[key.rstrip()]]
    missing = [k for k in keys if k not in rows and k not in fixed]
    if "--missing" in sys.argv:
        for k in missing:
            print(k)
        return 0
    out = []
    done = set()
    for key in order:
        real = key
        for k in fixed:
            if k.rstrip() == key:
                real = k
        en, ru, de = fixed.get(real, rows[key])
        if real in done:
            continue
        done.add(real)
        out.append('        a("%s", "%s", "%s", "%s");' % (real, en.replace('"', '\\"'), ru.replace('"', '\\"'), de.replace('"', '\\"')))
    text = io.open(WORDS, encoding="utf-8").read()
    start = text.index("    static {") + len("    static {\n")
    end = text.index("    }\n}\n\n/// Коротке звертання")
    io.open(WORDS, "w", encoding="utf-8").write(text[:start] + "\n".join(out) + "\n" + text[end:])
    print("занесено рядків: %d; без перекладу: %d" % (len(out), len(missing)))
    return 0


if __name__ == "__main__":
    sys.exit(main())
