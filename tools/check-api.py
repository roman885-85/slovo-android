#!/usr/bin/python3
# -*- coding: utf-8 -*-
"""Чи працюватиме зібраний код на найстаршому Android, який ми обіцяємо.

Розбирає зібрані класи (`javap -c -p`) і звіряє кожен виклик методу, поле й
клас Android/Java з таблицею версій SDK (`platforms/android-NN/data/
api-versions.xml`). Що з'явилось пізніше за потрібний рівень — показує.

Виклик, захищений перевіркою версії, сценарій бачить так: у тому самому
методі перед ним читається `Build$VERSION.SDK_INT`. Такі місця вважаються
безпечними й друкуються лише з ключем --all.

Граблі з пульта «Слова»: /usr/bin/javap на macOS — заглушка без Java, вона
мовчки друкує порожньо, і перевірка каже «0 проблем». Тому шлях до javap
передається явно, а порожній розбір — помилка.
"""
import os
import re
import subprocess
import sys
import xml.etree.ElementTree as ET


def load(path):
    since = {}
    supers = {}
    for cls in ET.parse(path).getroot().findall("class"):
        name = cls.get("name")
        base = int(cls.get("since", "1"))
        since[name] = base
        supers[name] = [e.get("name") for e in cls.findall("extends")] + [e.get("name") for e in cls.findall("implements")]
        for kind in ("method", "field"):
            for item in cls.findall(kind):
                since[name + "#" + item.get("name")] = int(item.get("since", str(base)))
    return since, supers


def member_since(since, supers, owner, member, seen=None):
    """Рівень API для члена класу з урахуванням успадкування: беремо найменший серед предків, де він є."""
    seen = seen or set()
    if owner in seen or owner not in supers:
        return None
    seen.add(owner)
    best = since.get(owner + "#" + member)
    for parent in supers.get(owner, []):
        found = member_since(since, supers, parent, member, seen)
        if found is not None and (best is None or found < best):
            best = found
    return best


def main():
    classes, table, minimum, javap = sys.argv[1], sys.argv[2], int(sys.argv[3]), sys.argv[4]
    show_all = "--all" in sys.argv
    since, supers = load(table)
    files = []
    for folder, _dirs, names in os.walk(classes):
        files += [os.path.join(folder, n) for n in names if n.endswith(".class")]
    out = subprocess.run([javap, "-c", "-p"] + files, capture_output=True, text=True).stdout
    if len(out) < 1000:
        print("  javap нічого не надрукував — перевірка неможлива (%s)" % javap)
        return 1
    ref = re.compile(r"// (Method|InterfaceMethod|Field|class) ([\w/$\[;]+)(?:\.\"?([\w$<>]+)\"?:(\S+))?")
    problems, guarded = [], []
    current_class, current_method, saw_sdk = "", "", False
    for line in out.splitlines():
        m = re.match(r"^(?:public |final |abstract |static )*(?:class|interface|enum) ([\w.$]+)", line)
        if m:
            current_class = m.group(1)
            continue
        if re.match(r"^  \S.*\(.*\).*;$", line) or line.strip().startswith("static {}"):
            current_method, saw_sdk = line.strip(), False
            continue
        if "android/os/Build$VERSION.SDK_INT" in line:
            saw_sdk = True
            continue
        m = ref.search(line)
        if not m:
            continue
        kind, owner, member = m.group(1), m.group(2), m.group(3)
        owner = owner.lstrip("[").rstrip(";")
        if owner.startswith("L"):
            owner = owner[1:]
        if owner.startswith("ua/church/"):
            continue
        if kind == "class" or member is None:
            level = since.get(owner)
            what = owner
        else:
            level = member_since(since, supers, owner, member)
            if level is None:
                level = since.get(owner)
            what = owner + "." + member
        if level is None or level <= minimum:
            continue
        row = "%s  API %d  у %s → %s" % (what, level, current_class, current_method)
        (guarded if saw_sdk else problems).append(row)
    for row in sorted(set(problems)):
        print("  ✗ " + row)
    if show_all:
        for row in sorted(set(guarded)):
            print("  ✓ (за перевіркою версії) " + row)
    print("  класів: %d, без перевірки версії: %d, за перевіркою: %d" % (len(files), len(set(problems)), len(set(guarded))))
    return 1 if problems else 0


if __name__ == "__main__":
    sys.exit(main())
