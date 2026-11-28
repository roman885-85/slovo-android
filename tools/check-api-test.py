#!/usr/bin/python3
# -*- coding: utf-8 -*-
"""Самоперевірка tools/check-api.py: чи бачить вона те, що мусить бачити.

Збирає зразок tools/check-api-test/Sample.java, запускає на ньому check-api.py (мінімум API 21)
і звіряє рядки: позначені «✗» мусять бути показані як виклики без перевірки версії, позначені
«✓» — як захищені, решта не згадуватись. Викликається збіркою перед перевіркою самої програми:
до 27.11.2026 перевірка не знаходила жодного методу й завжди казала «0» — тепер таке видно одразу.

    check-api-test.py <android.jar> <api-versions.xml> <тека з javac і javap> <робоча тека>
"""
import os
import re
import shutil
import subprocess
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
SAMPLE = os.path.join(HERE, "check-api-test", "Sample.java")
HEADERS = 1  # рядків «клас успадковує …» у зразку (NewParent)


def main():
    jar, table, java_bin, work = sys.argv[1:5]
    out = os.path.join(work, "check-api-test")
    shutil.rmtree(out, ignore_errors=True)
    os.makedirs(out)
    built = subprocess.run([os.path.join(java_bin, "javac"), "--release", "17", "-nowarn", "-encoding", "UTF-8",
                            "-Xlint:-options", "-classpath", jar, "-d", out, SAMPLE], capture_output=True, text=True)
    if built.returncode != 0:
        print("  зразок не зібрався:\n" + built.stdout + built.stderr)
        return 1
    want = {"✗": set(), "✓": set()}
    with open(SAMPLE, encoding="utf-8") as source:
        for number, line in enumerate(source, 1):
            m = re.search(r"// ([✗✓])\s*$", line)
            if m:
                want[m.group(1)].add(number)
    run = subprocess.run(["/usr/bin/python3", os.path.join(HERE, "check-api.py"), out, table, "21",
                          os.path.join(java_bin, "javap"), "--all"], capture_output=True, text=True)
    got = {"✗": set(), "✓": set()}
    headers = 0
    for line in run.stdout.splitlines():
        mark = line.strip()[:1]
        if mark not in got:
            continue
        m = re.search(r"Sample\.java:(\d+)", line)
        if m:
            got[mark].add(int(m.group(1)))
        elif "клас успадковує" in line:
            headers += 1
    wrong = []
    for mark, name in (("✗", "без перевірки версії"), ("✓", "за перевіркою")):
        for number in sorted(want[mark] - got[mark]):
            wrong.append("рядок %d мав бути показаний як «%s» — не показано" % (number, name))
        for number in sorted(got[mark] - want[mark]):
            wrong.append("рядок %d показано як «%s» — не мав" % (number, name))
    if headers != HEADERS:
        wrong.append("рядків «клас успадковує»: %d, мало бути %d" % (headers, HEADERS))
    if wrong:
        print("  самоперевірка check-api.py НЕ пройшла (Sample.java):")
        for row in wrong:
            print("    " + row)
        print(run.stdout + run.stderr)
        return 1
    print("  самоперевірка check-api.py: %d викликів без перевірки й %d захищених знайдено як слід"
          % (len(want["✗"]), len(want["✓"])))
    return 0


if __name__ == "__main__":
    sys.exit(main())
