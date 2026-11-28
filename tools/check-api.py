#!/usr/bin/python3
# -*- coding: utf-8 -*-
"""Чи працюватиме зібраний код на найстаршому Android, який ми обіцяємо.

Розбирає зібрані класи (`javap -v -p`) і звіряє кожен виклик методу, поле й
клас Android/Java з таблицею версій SDK (`platforms/android-NN/data/
api-versions.xml`). Що з'явилось пізніше за потрібний рівень — показує.

    check-api.py <тека класів> <api-versions.xml> <мінімум> <javap> [--all]

Що вважається захищеним. Для кожної інструкції рахується, яку найменшу версію
Android вона гарантовано бачить: гілки `if (Build.VERSION.SDK_INT >= N)`,
`< N`, `> N`, `<= N`, `== N` піднімають рівень лише на тому боці, де версія
справді не менша. Перевірка з меншим числом, ніж треба викликові, не рятує.
Приватний метод і тіло лямбди успадковують рівень від місць, де їх
викликають (якщо всі вони за перевіркою); решта методів починається з
мінімуму — їх може викликати будь-хто. З ключем --all друкуються й захищені.

Чого сценарій не бачить: перевірку, сховану в змінну чи допоміжний метод
(`boolean modern = SDK_INT >= 26`), — такий виклик він покаже як незахищений,
і перевірку треба написати прямо. Виклики через рефлексію не розбираються.

Граблі.
- /usr/bin/javap на macOS — заглушка без Java, вона мовчки друкує порожньо, і
  перевірка каже «0 проблем». Тому шлях до javap передається явно, а порожній
  розбір — помилка.
- Методи в таблиці SDK записані з описом («setElevation(F)V»), поля — самим
  ім'ям. До 27.11.2026 метод шукався за голим ім'ям, не знаходився ніколи, і
  перевірка бачила лише класи й поля: «без перевірки версії: 0» вона казала
  завжди. Тому наприкінці друкується, скільки викликів звірено з таблицею:
  нуль знайдених методів — помилка, а не успіх.
- Виклик успадкованого методу через свій клас javap друкує без власника
  (`Method checkSelfPermission:(…)I`) або з нашим класом — такі виклики
  шукаються в предках з Android.
"""
import os
import re
import subprocess
import sys
import xml.etree.ElementTree as ET

TOP = 10 ** 6  # «сюди керування ще не дійшло»


def number(text):
    return int(text.split(".")[0])


def load(path):
    since, supers = {}, {}
    for cls in ET.parse(path).getroot().findall("class"):
        name = cls.get("name")
        base = number(cls.get("since", "1"))
        since[name] = base
        # Предок теж має свою версію: інтерфейс могли додати класові пізніше.
        supers[name] = [(e.get("name"), number(e.get("since", str(base))))
                        for e in cls.findall("extends") + cls.findall("implements")]
        for kind in ("method", "field"):
            for item in cls.findall(kind):
                since[name + "#" + item.get("name")] = number(item.get("since", str(base)))
    return since, supers


class Table:
    """Таблиця версій SDK: з якого рівня є клас чи член класу."""

    def __init__(self, path):
        self.since, self.supers = load(path)
        self.cache = {}

    def known(self, owner):
        return owner in self.since

    def of_class(self, owner):
        return self.since.get(owner)

    def of_member(self, owner, key):
        """Рівень члена з урахуванням успадкування: найменший серед шляхів, якими він дістається класові."""
        if owner not in self.supers:
            return None
        if key.startswith("<init>"):  # конструктори не успадковуються
            return self.since.get(owner + "#" + key)
        hit = self.cache.get((owner, key), 0)
        if hit != 0:
            return hit
        self.cache[(owner, key)] = None  # від зациклення
        best = self.since.get(owner + "#" + key)
        for parent, link in self.supers[owner]:
            found = self.of_member(parent, key)
            if found is not None:
                found = max(found, link)
                if best is None or found < best:
                    best = found
        self.cache[(owner, key)] = best
        return best


class Insn:
    __slots__ = ("off", "op", "arg", "ref", "targets")

    def __init__(self, off, op, arg):
        self.off, self.op, self.arg, self.ref, self.targets = off, op, arg, None, []


class Method:
    def __init__(self, cls, decl, name, desc):
        self.cls, self.decl, self.name, self.desc = cls, decl, name, desc
        self.key = name + desc
        self.private = False
        self.ins, self.handlers, self.lines = [], [], []
        self.entry, self.level = 0, []

    def line(self, off):
        best = 0
        for start, number_ in self.lines:
            if start <= off:
                best = number_
        return best


class Class:
    def __init__(self, name):
        self.name, self.supers, self.source = name, [], ""
        self.declared = set()
        self.methods = []
        self.boot = {}  # номер способу виклику → на що посилаються його аргументи


INSN = re.compile(r"^\s+(\d+): ([a-z_]\w*)\s*(.*)$")
REF = re.compile(r"^#\d+(?:,\s*\d+)?\s*// (Method|InterfaceMethod|Field|class|InvokeDynamic) (.+)$")
HEADER = re.compile(r"^(?:[\w]+ )*?(?:class|interface|enum|@interface) (\S+)(.*)$")
SECTION = re.compile(r"^([A-Z][A-Za-z]*(?: table)?):")
CASE = re.compile(r"^\s+(?:-?\d+|default): (\d+)$")
CATCH = re.compile(r"^\s+(\d+)\s+(\d+)\s+(\d+)\s+(?:Class (\S+)|any)$")
LINE = re.compile(r"^\s+line (\d+): (\d+)$")
BOOT = re.compile(r"^  (\d+): #\d+ REF_\w+ (\S+?)[.:]")
BOOT_ARG = re.compile(r"^\s+#\d+ REF_\w+ (.+)$")
CONST = {"iconst_m1": -1, "iconst_0": 0, "iconst_1": 1, "iconst_2": 2, "iconst_3": 3, "iconst_4": 4, "iconst_5": 5}
STOP = {"return", "ireturn", "lreturn", "freturn", "dreturn", "areturn", "athrow", "ret"}
SDK_INT = ("Field", "android/os/Build$VERSION", "SDK_INT", "I")
# Лямбди й склеювання рядків d8 розгортає сам — на телефоні цих класів не треба.
DESUGARED = ("java/lang/invoke/LambdaMetafactory", "java/lang/invoke/StringConcatFactory")


def plain(name):
    """Ім'я класу з посилання: без лапок, а в масиву — клас його елементів."""
    name = name.strip('"')
    if name.startswith("["):
        name = name.lstrip("[")
        if not (name.startswith("L") and name.endswith(";")):
            return None  # масив простих чисел
        name = name[1:-1]
    return name


def member(text, here):
    """«власник.ім'я:опис» або «ім'я:опис» (власник — поточний клас) → (власник, ім'я, опис)."""
    left, desc = text.split(":", 1)
    if "." in left:
        owner, name = left.rsplit(".", 1)
        owner = plain(owner)
    else:
        owner, name = here, left
    return owner, name.strip('"'), desc


def parse(text):
    classes, cls, method = {}, None, None
    section, previous, awaiting, switch, boot = "", "", False, None, None
    for line in text.splitlines():
        if line.startswith("Classfile "):
            cls, method, section, awaiting = None, None, "", True
            continue
        if awaiting:
            m = HEADER.match(line)
            if m:
                awaiting = False
                cls = Class(m.group(1).replace(".", "/"))
                rest = m.group(2)
                while True:  # узагальнення («LruCache<String, Bitmap>») тут зайві
                    shorter = re.sub(r"<[^<>]*>", "", rest)
                    if shorter == rest:
                        break
                    rest = shorter
                cls.supers = [p.replace(".", "/") for p in re.split(r"[\s,]+", rest)
                              if p and p not in ("extends", "implements")]
                classes[cls.name] = cls
            continue
        if cls is None:
            continue
        if line and not line.startswith(" "):
            section, method, switch = line.split(":")[0], None, None
            if line.startswith("SourceFile:"):
                cls.source = line.split('"')[1]
            previous = line
            continue
        if section == "BootstrapMethods":
            m = BOOT.match(line)
            if m:
                boot = int(m.group(1))
                cls.boot[boot] = {"via": m.group(2), "refs": []}
            elif boot is not None:
                m = BOOT_ARG.match(line)
                if m:
                    cls.boot[boot]["refs"].append(member(m.group(1), cls.name))
            continue
        if line.startswith("    descriptor: "):
            desc = line.split(": ", 1)[1].strip()
            decl = previous.strip()
            if desc.startswith("("):
                head = decl.split("(")[0].split()
                name = head[-1] if head else ""
                if decl.startswith("static {}"):
                    name = "<clinit>"
                elif name.replace(".", "/") == cls.name:
                    name = "<init>"
                method = Method(cls, decl, name, desc)
                cls.methods.append(method)
                cls.declared.add(method.key)
            else:
                method = None
                cls.declared.add(decl.rstrip(";").split()[-1])
            section = ""
            previous = line
            continue
        previous = line if line.strip() else previous
        if method is None:
            continue
        if line.startswith("    flags: "):
            method.private = "ACC_PRIVATE" in line
            continue
        stripped = line.strip()
        m = SECTION.match(stripped)
        if m:  # «Code:», «Exception table:», «LineNumberTable:», «StackMapTable: number_of_entries = 3»…
            section, switch = m.group(1), None
            continue
        if section == "Code":
            if switch is not None:
                m = CASE.match(line)
                if m:
                    switch.targets.append(int(m.group(1)))
                    continue
                if stripped == "}":
                    switch = None
                    continue
            m = INSN.match(line)
            if m:
                insn = Insn(int(m.group(1)), m.group(2), m.group(3))
                r = REF.match(insn.arg)
                if r:
                    kind, what = r.group(1), r.group(2).strip()
                    if kind == "class":
                        insn.ref = ("class", plain(what), None, None)
                    elif kind == "InvokeDynamic":
                        index, _name, desc = what.split(":", 2)
                        insn.ref = ("dynamic", int(index.lstrip("#")), None, desc)
                    else:
                        insn.ref = (kind,) + member(what, cls.name)
                if insn.op in ("tableswitch", "lookupswitch"):
                    switch = insn
                method.ins.append(insn)
        elif section == "Exception table":
            m = CATCH.match(line)
            if m:
                method.handlers.append((int(m.group(1)), int(m.group(2)), int(m.group(3)), m.group(4)))
        elif section == "LineNumberTable":
            m = LINE.match(line)
            if m:
                method.lines.append((int(m.group(2)), int(m.group(1))))
    return classes


def constant(insn):
    if insn.op in CONST:
        return CONST[insn.op]
    if insn.op in ("bipush", "sipush"):
        return int(insn.arg.split()[0])
    return None


def gains(ins, i):
    """Порівняння SDK_INT із числом: на скільки піднімає гарантовану версію (перехід, далі по тексту)."""
    op = ins[i].op
    if i < 2 or not op.startswith("if_icmp"):
        return 0, 0
    a, b = ins[i - 2], ins[i - 1]
    if a.ref == SDK_INT and constant(b) is not None:
        n = constant(b)
    elif b.ref == SDK_INT and constant(a) is not None:
        n = constant(a)  # «N <= SDK_INT»: те саме порівняння, записане навпаки
        op = {"if_icmplt": "if_icmpgt", "if_icmpgt": "if_icmplt", "if_icmple": "if_icmpge", "if_icmpge": "if_icmple"}.get(op, op)
    else:
        return 0, 0
    return {
        "if_icmplt": (0, n),       # перехід, коли версія менша за N
        "if_icmple": (0, n + 1),
        "if_icmpge": (n, 0),       # перехід, коли версія не менша за N
        "if_icmpgt": (n + 1, 0),
        "if_icmpeq": (n, 0),
        "if_icmpne": (0, n),
    }.get(op, (0, 0))


def edges(method):
    ins = method.ins
    index = {x.off: i for i, x in enumerate(ins)}
    out = [[] for _ in ins]
    for i, x in enumerate(ins):
        op = x.op
        if op in ("goto", "goto_w"):
            out[i].append((index[int(x.arg.split()[0])], 0))
        elif op in STOP:
            pass
        elif op in ("tableswitch", "lookupswitch"):
            out[i] += [(index[t], 0) for t in x.targets]
        elif op.startswith("if"):
            jump, fall = gains(ins, i)
            out[i].append((index[int(x.arg.split()[0])], jump))
            if i + 1 < len(ins):
                out[i].append((i + 1, fall))
        elif i + 1 < len(ins):
            out[i].append((i + 1, 0))
    # Обробник винятку бачить версію, не кращу за будь-яку інструкцію зі свого блоку try.
    for start, end, target, _type in method.handlers:
        for i, x in enumerate(ins):
            if start <= x.off < end:
                out[i].append((index[target], 0))
    return out


def flow(method, graph):
    """Найменша версія Android, яку гарантовано бачить кожна інструкція методу."""
    level = [TOP] * len(method.ins)
    if not level:
        return level
    level[0] = method.entry
    work = [0]
    while work:
        i = work.pop()
        for j, gain in graph[i]:
            reached = max(level[i], gain)
            if reached < level[j]:
                level[j] = reached
                work.append(j)
    return level


def main():
    classes_dir, table_path, minimum, javap = sys.argv[1], sys.argv[2], int(sys.argv[3]), sys.argv[4]
    show_all = "--all" in sys.argv
    table = Table(table_path)
    files = []
    for folder, _dirs, names in os.walk(classes_dir):
        files += [os.path.join(folder, n) for n in names if n.endswith(".class")]
    out = subprocess.run([javap, "-v", "-p"] + sorted(files), capture_output=True, text=True).stdout
    if len(out) < 1000:
        print("  javap нічого не надрукував — перевірка неможлива (%s)" % javap)
        return 1
    own = parse(out)
    methods = [m for c in own.values() for m in c.methods]
    by_key = {(c.name, m.key): m for c in own.values() for m in c.methods}
    graphs = {id(m): edges(m) for m in methods}

    def declared_above(cls, key, seen):
        """Чи оголошено член у нашому класі або в наших предках."""
        if cls in seen or cls not in own:
            return False
        seen.add(cls)
        if key in own[cls].declared:
            return True
        return not key.startswith("<init>") and any(declared_above(p, key, seen) for p in own[cls].supers)

    def outside(cls, seen):
        """Найближчі предки не з нашого коду."""
        if cls in seen:
            return []
        seen.add(cls)
        if cls not in own:
            return [cls]
        found = []
        for parent in own[cls].supers:
            found += outside(parent, seen)
        return found

    def member_level(owner, key):
        if owner is None:
            return None
        if owner in own:
            if declared_above(owner, key, set()) or key.startswith("<init>"):
                return None
            levels = [table.of_member(p, key) for p in outside(owner, set())]
            levels = [x for x in levels if x is not None]
            return min(levels) if levels else None
        found = table.of_member(owner, key)
        base = table.of_class(owner)
        if found is None:
            return base
        return max(found, base or 0)

    def needs(cls, insn):
        """Що потрібно інструкції: список (назва, рівень API)."""
        ref = insn.ref
        if ref is None:
            return []
        kind = ref[0]
        if kind == "class":
            return [(ref[1], table.of_class(ref[1]))] if ref[1] else []
        if kind == "dynamic":
            found = []
            made = re.search(r"\)L([^;]+);$", ref[3])  # тип, яким стає лямбда
            if made:
                found.append((made.group(1), table.of_class(made.group(1))))
            boot = cls.boot.get(ref[1])
            if boot is None or boot["via"] not in DESUGARED:
                found.append(("невідомий спосіб виклику " + (boot["via"] if boot else "#%d" % ref[1]), TOP))
            else:
                for owner, name, desc in boot["refs"]:
                    found.append((owner + "." + name, member_level(owner, name + desc if desc.startswith("(") else name)))
            return found
        _kind, owner, name, desc = ref
        key = name if kind == "Field" else name + desc
        return [((owner or "?") + "." + name, member_level(owner, key))]

    def targets(cls, insn):
        """Наші методи, на які посилається інструкція (виклик або лямбда)."""
        ref = insn.ref
        if ref is None or ref[0] in ("class", "Field"):
            return []
        if ref[0] == "dynamic":
            boot = cls.boot.get(ref[1])
            pairs = [(o, n + d) for o, n, d in boot["refs"]] if boot else []
        else:
            pairs = [(ref[1], ref[2] + ref[3])]
        return [by_key[p] for p in pairs if p in by_key]

    # Приватний метод і тіло лямбди викликають лише з нашого ж коду — їхній початковий рівень
    # дорівнює найменшому серед місць виклику. Решта починається з мінімуму.
    inherits = {id(m) for m in methods if m.private or m.name.startswith("lambda$")}
    for m in methods:
        m.entry = TOP if id(m) in inherits else minimum
    for _round in range(50):
        for m in methods:
            m.level = flow(m, graphs[id(m)])
        seen_at = {}
        for m in methods:
            for i, insn in enumerate(m.ins):
                for target in targets(m.cls, insn):
                    if id(target) in inherits:
                        seen_at[id(target)] = min(seen_at.get(id(target), TOP), m.level[i])
        changed = False
        for m in methods:
            if id(m) not in inherits:
                continue
            # Немає жодного видимого виклику (викликає рідний код чи рефлексія) — рахуємо з мінімуму.
            entry = seen_at.get(id(m), minimum)
            if entry != m.entry:
                m.entry, changed = entry, True
        if not changed:
            break
    # Що так і лишилось «недосяжним» (приватні методи, які викликають лише один одного), рахуємо з мінімуму.
    for m in methods:
        if m.entry >= TOP:
            m.entry = minimum
    for m in methods:
        m.level = flow(m, graphs[id(m)])

    problems, guarded, checked = {}, {}, 0
    for cls in sorted(own.values(), key=lambda c: c.name):
        for parent in cls.supers:
            level = table.of_class(parent)
            if level is not None and level > minimum:
                problems.setdefault("клас успадковує %s  API %d  у %s" % (parent, level, cls.name.replace("/", ".")), "")
        for m in cls.methods:
            index = {x.off: i for i, x in enumerate(m.ins)}
            wanted = []
            for i, insn in enumerate(m.ins):
                for what, level in needs(cls, insn):
                    if insn.ref[0] in ("Method", "InterfaceMethod") and level is not None:
                        checked += 1
                    wanted.append((i, insn.off, what, level))
            for start, _end, _target, caught in m.handlers:
                if caught:
                    wanted.append((index[start], start, caught, table.of_class(caught)))
            for i, off, what, level in wanted:
                if level is None or level <= minimum:
                    continue
                have = m.level[i]
                if have >= TOP:
                    continue  # недосяжний код
                level_text = "API %d" % level if level < TOP else "—"
                row = "%s  %s  у %s → %s" % (what, level_text, cls.name.replace("/", "."), m.decl)
                where = "%s:%d" % (cls.source, m.line(off))
                if have >= level:
                    how = "перевірка ≥ %d" % have + (" у місцях виклику" if m.entry >= level else "")
                    guarded.setdefault(row, "%s, %s" % (how, where))
                else:
                    note = where if have <= minimum else "%s; перевірка лише ≥ %d" % (where, have)
                    problems.setdefault(row, note)
    for row in sorted(problems):
        print("  ✗ %s%s" % (row, "  (%s)" % problems[row] if problems[row] else ""))
    if show_all:
        for row in sorted(guarded):
            print("  ✓ (%s) %s" % (guarded[row], row))
    print("  класів: %d, викликів методів звірено з таблицею: %d, без перевірки версії: %d, за перевіркою: %d"
          % (len(files), checked, len(problems), len(guarded)))
    if checked < 100:
        print("  у таблиці знайшлося лише %d викликів методів — перевірка зламана або тека класів не та" % checked)
        return 1
    return 1 if problems else 0


if __name__ == "__main__":
    sys.exit(main())
