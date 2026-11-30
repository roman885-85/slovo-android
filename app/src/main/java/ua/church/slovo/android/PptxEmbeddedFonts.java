package ua.church.slovo.android;

import android.graphics.Typeface;
import android.text.TextPaint;
import android.text.style.MetricAffectingSpan;

import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.CRC32;

/// Шрифти, вбудовані в саму презентацію (`ppt/fonts/*.fntdata`), — як у PowerPoint і як `EmbeddedFonts` на Mac і Windows.
///
/// PowerPoint показує такий слайд без жодної установки: шрифт лежить у файлі (EOT зі стисненням MTX). Тут так само:
/// контейнер розпаковує `EotDecoder`, а `add` робить шрифт доступним за ім'ям сімейства. Вшитих у програму шрифтів і
/// замін для шрифтів Office немає (рішення власника, як на Mac і Windows): чого немає у файлі — системне сімейство.
///
/// Вибір: з вбудованих шрифтів сімейства той, у якого нахил як треба і вага найближча (жирний — 700, звичайний — 400).
/// Вагу беремо з самого шрифту (таблиця OS/2), а не з того, у який слот його поклав файл: у «Table SmartArt» у слоті
/// «жирний» лежить DM Sans Black. Немає накреслення — не підробляємо: Anton жирним — звичайний Anton, як на Mac.
final class PptxEmbeddedFonts {
    private PptxEmbeddedFonts() { }

    /// Один вбудований шрифт: вага, нахил, готовий Typeface.
    private static final class Face {
        final int weight;
        final boolean italic;
        final Typeface typeface;

        Face(int weight, boolean italic, Typeface typeface) {
            this.weight = weight;
            this.italic = italic;
            this.typeface = typeface;
        }
    }

    private static final Object LOCK = new Object();
    /// Вбудовані у відкриті презентації: сімейство з `embeddedFontLst` (див. `key`) → шрифти.
    private static final Map<String, List<Face>> EMBEDDED = new HashMap<>();
    private static final Map<String, Typeface> RESOLVED = new HashMap<>();
    private static final Typeface NONE = Typeface.DEFAULT;

    /// Шрифт, вбудований у презентацію: `family` — ім'я з `embeddedFontLst` (так на нього посилаються абзаци), `ttf` —
    /// уже розпакований шрифт. Typeface на Android 5 створюється лише з файла, тож шрифт лягає в кеш програми (ім'я — за
    /// вмістом, однаковий пишеться раз). Той самий шрифт з іншої презентації (та сама вага й нахил) замінює попередній —
    /// показують зазвичай ту, що відкрили останньою. Вибір імен після цього рахується наново.
    static boolean add(String family, byte[] ttf) {
        if (family == null || family.trim().isEmpty() || ttf == null || ttf.length < 12) return false;
        try {
            CRC32 crc = new CRC32();
            crc.update(ttf);
            File folder = new File(App.I.getCacheDir(), "embedded-fonts");
            //noinspection ResultOfMethodCallIgnored
            folder.mkdirs();
            File file = new File(folder, Long.toHexString(crc.getValue()) + "-" + ttf.length + ".ttf");
            if (!file.exists() || file.length() != ttf.length) {
                File partial = new File(folder, file.getName() + ".part");
                try (FileOutputStream out = new FileOutputStream(partial)) { out.write(ttf); }
                if (!partial.renameTo(file)) return false;
            }
            Typeface typeface = Typeface.createFromFile(file);
            if (typeface == null) return false;
            int[] style = weightAndItalic(ttf);
            Face face = new Face(style[0], style[1] != 0, typeface);
            synchronized (LOCK) {
                String key = key(family);
                List<Face> list = EMBEDDED.get(key);
                if (list == null) EMBEDDED.put(key, list = new ArrayList<>());
                for (Iterator<Face> it = list.iterator(); it.hasNext(); ) {
                    Face old = it.next();
                    if (old.weight == face.weight && old.italic == face.italic) it.remove();
                }
                list.add(face);
                RESOLVED.clear();
            }
            return true;
        } catch (Throwable e) {
            return false;
        }
    }

    /// Вбудований шрифт для шматка тексту (див. опис класу); null — у відкритих презентаціях такого немає.
    static Typeface resolve(String family, boolean bold, boolean italic) {
        if (family == null || family.trim().isEmpty()) return null;
        String cacheKey = family + "|" + bold + "|" + italic;
        synchronized (LOCK) {
            Typeface known = RESOLVED.get(cacheKey);
            if (known != null) return known == NONE ? null : known;
            List<Face> candidates = EMBEDDED.get(key(family));
            int weight = bold ? 700 : 400;
            Face best = null;
            if (candidates != null) {
                for (Face face : candidates) {
                    if (best == null || better(face, best, weight, italic)) best = face;
                }
            }
            RESOLVED.put(cacheKey, best == null ? NONE : best.typeface);
            return best == null ? null : best.typeface;
        }
    }

    /// Скільки шрифтів, вбудованих у відкриті презентації, додано — для перевірки.
    static int count() {
        synchronized (LOCK) {
            int count = 0;
            for (List<Face> list : EMBEDDED.values()) count += list.size();
            return count;
        }
    }

    /// Чи `a` ближчий за `b`: спершу нахил як треба, далі найближча вага.
    private static boolean better(Face a, Face b, int weight, boolean italic) {
        int slantA = a.italic == italic ? 0 : 1, slantB = b.italic == italic ? 0 : 1;
        if (slantA != slantB) return slantA < slantB;
        return Math.abs(a.weight - weight) < Math.abs(b.weight - weight);
    }

    /// Ключ сімейства: без пропусків і регістру — «DM Sans», «DMSans» і «dm sans» — те саме.
    private static String key(String family) {
        return family.replace(" ", "").toLowerCase(Locale.ROOT);
    }

    /// Вага (`usWeightClass`) і курсив (біт 0 `fsSelection`) з таблиці OS/2 шрифту; немає таблиці — 400 і прямий.
    static int[] weightAndItalic(byte[] ttf) {
        try {
            int tables = u16(ttf, 4);
            for (int i = 0; i < tables; i++) {
                int record = 12 + i * 16;
                if (ttf[record] == 'O' && ttf[record + 1] == 'S' && ttf[record + 2] == '/' && ttf[record + 3] == '2') {
                    int offset = (int) u32(ttf, record + 8);
                    return new int[] {u16(ttf, offset + 4), u16(ttf, offset + 62) & 1};
                }
            }
        } catch (Throwable ignored) { }
        return new int[] {400, 0};
    }

    private static int u16(byte[] data, int at) {
        return (data[at] & 0xFF) << 8 | (data[at + 1] & 0xFF);
    }

    private static long u32(byte[] data, int at) {
        return ((long) u16(data, at) << 16) | u16(data, at + 2);
    }

    /// Шрифт шматка тексту. Накреслення вже у файлі, тож штучне потовщення й нахил, які могли лишитися від
    /// StyleSpan, знімаємо.
    static final class FaceSpan extends MetricAffectingSpan {
        private final Typeface face;

        FaceSpan(Typeface face) { this.face = face; }

        @Override public void updateDrawState(TextPaint paint) { apply(paint); }

        @Override public void updateMeasureState(TextPaint paint) { apply(paint); }

        private void apply(TextPaint paint) {
            paint.setTypeface(face);
            paint.setFakeBoldText(false);
            paint.setTextSkewX(0);
        }
    }
}
