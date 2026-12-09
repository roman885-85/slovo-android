#!/usr/bin/python3
# -*- coding: utf-8 -*-
"""Вивантаження у відкрите сховище GitHub (roman885-85/slovo-android).

Робоче сховище (тут) має внутрішній журнал розробки й звіти перевірок стенда — у відкрите вони не йдуть.
Сценарій копіює в теку відкритого сховища все, що відстежує git, крім виключеного, видаляє там файли, яких тут
уже немає, і перевіряє, що в копії немає заборонених слів (особиста пошта, локальні шляхи, ключі).

    tools/export-public.py <тека відкритого сховища>

Потім у тій теці: git add -A && git commit && git push (комітить автор roman885-85 з адресою noreply GitHub).
"""
import os
import re
import shutil
import subprocess
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)

# Що у відкрите не йде: внутрішній журнал і звіти перевірок стенда (у них розмови й подробиці робочого місця).
SKIP = [
    re.compile(r"^ЖУРНАЛ\.md$"),
    re.compile(r"^docs/перевірки/"),
]
# Чого не має бути в жодному вивантаженому текстовому файлі.
FORBIDDEN = [
    re.compile(r"[A-Za-z0-9._%+-]+@gmail\.com", re.I),
    re.compile(r"/Users/[A-Za-z]"),
    re.compile(r"BEGIN (RSA |EC )?PRIVATE KEY"),
    re.compile(r"\bgh[pousr]_[A-Za-z0-9]{20,}"),
    re.compile(r"\bgsk_[A-Za-z0-9]{20,}"),
]
# Публічні адреси авторів сторонніх бібліотек у їхніх ліцензіях (рядок авторського права MIT прибирати не можна).
ALLOWED = {"cse.samir@gmail.com"}  # jMuxer, app/src/main/assets/jmuxer_license.txt
# Файли, що створюються збіркою документації, а не git, — теж іде (PDF і HTML інструкцій).
EXTRA = ["docs/Як користуватись.html", "docs/Як користуватись.pdf", "docs/Опис програми.html", "docs/Опис програми.pdf"]


def tracked():
    out = subprocess.run(["git", "-C", ROOT, "ls-files", "-z"], capture_output=True, check=True).stdout.decode("utf-8")
    return [f for f in out.split("\0") if f]


def main():
    if len(sys.argv) < 2:
        sys.exit(__doc__)
    target = os.path.abspath(sys.argv[1])
    os.makedirs(target, exist_ok=True)
    files = [f for f in tracked() if not any(p.search(f) for p in SKIP)]
    files += [f for f in EXTRA if os.path.exists(os.path.join(ROOT, f)) and f not in files]
    problems = []
    for f in files:
        src = os.path.join(ROOT, f)
        if not os.path.isfile(src):
            continue
        with open(src, "rb") as h:
            data = h.read()
        if b"\0" not in data[:4096]:
            text = data.decode("utf-8", errors="replace")
            for p in FORBIDDEN:
                for m in p.finditer(text):
                    if m.group(0).lower() not in ALLOWED:
                        problems.append("%s: «%s»" % (f, m.group(0)))
                        break
        dst = os.path.join(target, f)
        os.makedirs(os.path.dirname(dst), exist_ok=True)
        shutil.copy2(src, dst)
    if problems:
        print("ЗАБОРОНЕНЕ у вивантаженні — не публікувати, доки не виправлено:")
        for p in problems:
            print("  " + p)
        sys.exit(1)
    # Прибрати те, чого вже немає (окрім самого .git відкритого сховища).
    keep = set(files)
    removed = 0
    for base, dirs, names in os.walk(target):
        if ".git" in dirs:
            dirs.remove(".git")
        for n in names:
            rel = os.path.relpath(os.path.join(base, n), target).replace(os.sep, "/")
            if rel not in keep:
                os.remove(os.path.join(base, n))
                removed += 1
    print("вивантажено файлів: %d, прибрано застарілих: %d → %s" % (len(files), removed, target))


if __name__ == "__main__":
    main()
