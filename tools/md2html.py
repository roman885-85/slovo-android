#!/usr/bin/python3
# -*- coding: utf-8 -*-
"""Markdown → HTML для інструкцій (заголовки, абзаци, списки, таблиці, картинки, жирний, код).

    tools/md2html.py вхід.md вихід.html

Картинки вбудовуються у сторінку (data:), тож HTML — один файл і друкується в PDF без теки поруч.
"""
import base64
import html
import io
import os
import re
import sys

CSS = """
@page { size: A4; margin: 16mm 15mm; }
body { font: 11pt/1.5 -apple-system, 'Helvetica Neue', Arial, sans-serif; color: #16202b; max-width: 180mm; margin: 0 auto; }
h1 { font-size: 22pt; margin: 0 0 4pt; color: #2b3a8f; }
h2 { font-size: 15pt; margin: 20pt 0 6pt; padding-top: 6pt; border-top: 1px solid #d5dbe6; color: #2b3a8f; break-after: avoid; }
h3 { font-size: 12.5pt; margin: 14pt 0 4pt; break-after: avoid; }
p { margin: 5pt 0; } li { margin: 2pt 0; }
table { border-collapse: collapse; width: 100%; margin: 8pt 0; font-size: 10pt; break-inside: avoid; }
th, td { border: 1px solid #cfd6e2; padding: 5pt 7pt; text-align: left; vertical-align: top; }
th { background: #eef1f8; }
code { font: 9.5pt Menlo, monospace; background: #eef1f8; padding: 1pt 3pt; border-radius: 3pt; }
figure { margin: 10pt 0; text-align: center; break-inside: avoid; }
img { max-width: 100%; border-radius: 8pt; border: 1px solid #cfd6e2; }
img.phone { max-height: 150mm; width: auto; }
figcaption { font-size: 9pt; color: #5b6878; margin-top: 3pt; }
"""


def inline(text):
    text = html.escape(text, quote=False)
    text = re.sub(r"`([^`]+)`", r"<code>\1</code>", text)
    text = re.sub(r"\*\*([^*]+)\*\*", r"<b>\1</b>", text)
    return text


def main():
    src, dst = sys.argv[1], sys.argv[2]
    base = os.path.dirname(os.path.abspath(src))
    lines = io.open(src, encoding="utf-8").read().split("\n")
    out, i, title = [], 0, ""
    while i < len(lines):
        line = lines[i]
        m = re.match(r"^(#{1,3}) (.*)", line)
        image = re.match(r"^!\[(.*?)\]\((.*?)\)\s*$", line)
        if m:
            level = len(m.group(1))
            if level == 1:
                title = m.group(2)
            out.append("<h%d>%s</h%d>" % (level, inline(m.group(2)), level))
        elif image:
            path = os.path.join(base, image.group(2))
            data = base64.b64encode(open(path, "rb").read()).decode()
            kind = "phone" if "phone" in os.path.basename(path) else "wide"
            out.append('<figure><img class="%s" src="data:image/jpeg;base64,%s"><figcaption>%s</figcaption></figure>' % (kind, data, inline(image.group(1))))
        elif line.startswith("|"):
            rows = []
            while i < len(lines) and lines[i].startswith("|"):
                rows.append([c.strip() for c in lines[i].strip().strip("|").split("|")])
                i += 1
            i -= 1
            out.append("<table><tr>" + "".join("<th>%s</th>" % inline(c) for c in rows[0]) + "</tr>")
            for row in rows[2:]:
                out.append("<tr>" + "".join("<td>%s</td>" % inline(c) for c in row) + "</tr>")
            out.append("</table>")
        elif re.match(r"^(\d+\.|-) ", line):
            ordered = line[0].isdigit()
            out.append("<ol>" if ordered else "<ul>")
            while i < len(lines) and re.match(r"^(\d+\.|-) ", lines[i]):
                out.append("<li>%s</li>" % inline(re.sub(r"^(\d+\.|-) ", "", lines[i])))
                i += 1
            i -= 1
            out.append("</ol>" if ordered else "</ul>")
        elif line.strip():
            out.append("<p>%s</p>" % inline(line))
        i += 1
    page = "<!doctype html><html lang=\"uk\"><head><meta charset=\"utf-8\"><title>%s</title><style>%s</style></head><body>%s</body></html>" % (
        html.escape(title), CSS, "\n".join(out))
    io.open(dst, "w", encoding="utf-8").write(page)
    print(dst, len(page) // 1024, "КБ")


main()
