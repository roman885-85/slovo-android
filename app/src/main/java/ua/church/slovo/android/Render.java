package ua.church.slovo.android;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/// Малювання слайда в кадр будь-якого розміру.
///
/// Одне місце на всі виводи: передпоказ у вікні, зовнішній екран, кадр JPEG
/// для веб-сторінки, Chromecast, DLNA й AirPlay. Тому зал і мережа бачать
/// той самий слайд, що й оператор.
///
/// Текст сам зменшується, щоб уміститися; коли й найменший кегль не
/// рятує — `pages` ділить його на сторінки (довгий вірш, довге оголошення).
final class Render {

    /// Кадр, за яким текст ділиться на сторінки, і розмір кадру для мережі.
    static final int REF_W = 1280, REF_H = 720;
    /// Нижче цієї частки найбільшого кегля текст не стискаємо — ділимо.
    private static final float MIN_SCALE = 0.52f;

    private Render() { }

    /// Намалювати слайд. `hall` — це живий вивід: під ним лежить шар відео,
    /// тож для відео й YouTube кадр лишається прозорим. Не `hall` (передпоказ,
    /// кадр для мережі) — замість відео малюється заглушка з назвою.
    static void draw(Canvas c, int w, int h, Slide s, boolean hall) { draw(c, w, h, s, hall, false); }

    /// Те саме; `keyed` — текстовий слайд без тла на прозорому кадрі (для титрів поверх відео в трансляції).
    static void draw(Canvas c, int w, int h, Slide s, boolean hall, boolean keyed) {
        if (s == null || s.kind == Slide.BLANK) {
            if (keyed) c.drawColor(0, PorterDuff.Mode.CLEAR);
            else if (s != null && !s.black && Style.blankSet()) background(c, w, h, Style.blank());   // своє тло порожнього залу
            else c.drawColor(Color.BLACK);
            return;
        }
        switch (s.kind) {
            case Slide.TEXT:
                text(c, w, h, s, keyed);
                break;
            case Slide.IMAGE:
            case Slide.PAGE:
                // Без фону поля довкола картинки прозорі (а не чорні) — лишається сама картинка.
                if (keyed) c.drawColor(0, PorterDuff.Mode.CLEAR); else c.drawColor(Color.BLACK);
                picture(c, w, h, s.bitmap, false);
                break;
            default:
                // Відео й YouTube: у залі під кадром шар відео; без фону — теж прозоро (замість заставки).
                if (hall || keyed) c.drawColor(0, PorterDuff.Mode.CLEAR);
                else placeholder(c, w, h, s);
                break;
        }
    }

    /// Готовий кадр слайда — для мережевих виводів і мініатюр.
    static Bitmap frame(Slide s, int w, int h) {
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        draw(new Canvas(b), w, h, s, false);
        return b;
    }

    // MARK: Тло

    /// Картинка тла мала бути, а не відкрилась (у цьому потоці, за останнє малювання) — зал перемалює кадр трохи згодом.
    static final ThreadLocal<boolean[]> bgMissed = new ThreadLocal<boolean[]>() {
        @Override
        protected boolean[] initialValue() { return new boolean[1]; }
    };

    static void background(Canvas c, int w, int h, Style st) {
        Bitmap image = st.bgImage.isEmpty() ? null : Images.cached(st.bgImage, 1920);
        if (image == null && !st.bgImage.isEmpty()) bgMissed.get()[0] = true;
        if (image != null) {
            c.drawColor(Color.BLACK);
            picture(c, w, h, image, true);
            if (st.dim > 0) c.drawColor(Color.argb(Math.min(255, st.dim * 255 / 100), 0, 0, 0));
            return;
        }
        if (st.bgTop == st.bgBottom) {
            c.drawColor(st.bgTop);
            return;
        }
        Paint p = new Paint();
        p.setShader(new LinearGradient(0, 0, 0, h, st.bgTop, st.bgBottom, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, w, h, p);
    }

    /// Картинка в кадрі: цілком (з чорними полями) або на весь кадр з обрізанням.
    static void picture(Canvas c, int w, int h, Bitmap b, boolean cover) {
        if (b == null || b.isRecycled() || b.getWidth() == 0 || b.getHeight() == 0) return;
        float sx = (float) w / b.getWidth(), sy = (float) h / b.getHeight();
        float scale = cover ? Math.max(sx, sy) : Math.min(sx, sy);
        float bw = b.getWidth() * scale, bh = b.getHeight() * scale;
        float left = (w - bw) / 2f, top = (h - bh) / 2f;
        Paint p = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
        c.drawBitmap(b, null, new RectF(left, top, left + bw, top + bh), p);
    }

    /// Заглушка відео для передпоказу й кадру мережі: трикутник і назва.
    private static void placeholder(Canvas c, int w, int h, Slide s) {
        c.drawColor(0xFF10151C);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(s.kind == Slide.YOUTUBE ? 0xFFE5484D : 0xFF4C8DFF);
        float r = h * 0.13f, cx = w / 2f, cy = h * 0.42f;
        c.drawCircle(cx, cy, r, p);
        p.setColor(Color.WHITE);
        android.graphics.Path tri = new android.graphics.Path();
        tri.moveTo(cx - r * 0.32f, cy - r * 0.48f);
        tri.lineTo(cx + r * 0.52f, cy);
        tri.lineTo(cx - r * 0.32f, cy + r * 0.48f);
        tri.close();
        c.drawPath(tri, p);
        TextPaint tp = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        tp.setColor(0xFFF2F4F7);
        tp.setTextSize(h * 0.06f);
        int box = Math.round(w * 0.86f);
        StaticLayout l = layout(s.label, tp, box, Layout.Alignment.ALIGN_CENTER);
        c.save();
        c.translate((w - box) / 2f, cy + r + h * 0.05f);
        c.clipRect(0, 0, box, h * 0.24f);
        l.draw(c);
        c.restore();
    }

    // MARK: Текст

    private static TextPaint paint(Style st, int color, boolean bold) {
        TextPaint p = new TextPaint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
        p.setColor(color);
        Typeface family;
        switch (st.font) {
            case "serif": family = Typeface.SERIF; break;
            case "mono": family = Typeface.MONOSPACE; break;
            case "condensed": family = Typeface.create("sans-serif-condensed", Typeface.NORMAL); break;
            default: family = Typeface.SANS_SERIF; break;
        }
        p.setTypeface(Typeface.create(family, bold ? Typeface.BOLD : Typeface.NORMAL));
        return p;
    }

    @SuppressWarnings("deprecation")
    private static StaticLayout layout(CharSequence text, TextPaint p, int width, Layout.Alignment align) {
        return new StaticLayout(text, p, Math.max(1, width), align, 1.06f, 0f, false);
    }

    private static Layout.Alignment alignment(int align) {
        return align == 0 ? Layout.Alignment.ALIGN_NORMAL
            : align == 2 ? Layout.Alignment.ALIGN_OPPOSITE : Layout.Alignment.ALIGN_CENTER;
    }

    /// Найбільший кегль, з яким текст уміщується в рамку (не менший за `min`).
    private static StaticLayout fit(CharSequence text, TextPaint p, int boxW, int boxH, float max, float min,
                                    Layout.Alignment align) {
        // Найбільший кегль, що вміщається, — діленням навпіл (7–8 розкладок замість до 20 підряд).
        p.setTextSize(max);
        StaticLayout l = layout(text, p, boxW, align);
        if (l.getHeight() <= boxH) return l;
        float lo = min, hi = max;
        StaticLayout best = null;
        while (hi - lo > Math.max(0.5f, max * 0.015f)) {
            float mid = (lo + hi) / 2f;
            p.setTextSize(mid);
            StaticLayout m = layout(text, p, boxW, align);
            if (m.getHeight() <= boxH) {
                lo = mid;
                best = m;
            } else {
                hi = mid;
            }
        }
        if (best != null) {
            p.setTextSize(lo);
            return best;
        }
        p.setTextSize(min);
        return layout(text, p, boxW, align);
    }

    /// Рамка тексту й заголовка для стилю — спільна для малювання й поділу на сторінки.
    private static final class Frame {
        int left, width, top, bottom;
        StaticLayout title;
        int titleY;
    }

    private static Frame frame(int w, int h, Slide s, Style st) {
        Frame f = new Frame();
        int m = Math.round(w * st.margin / 100f);
        f.left = m;
        f.width = w - 2 * m;
        f.top = Math.round(h * 0.055f);
        f.bottom = h - f.top;
        String head = s.title;
        if (!s.footer.isEmpty()) head = head.isEmpty() ? s.footer : head + "   ·   " + s.footer;
        if (st.titlePos != 2 && !head.isEmpty()) {
            TextPaint tp = paint(st, st.titleColor, true);
            tp.setTextSize(h * st.titleSize / 100f);
            if (st.shadow) tp.setShadowLayer(tp.getTextSize() * 0.10f, 0, tp.getTextSize() * 0.05f, 0xD0000000);
            f.title = layout(head, tp, f.width, Layout.Alignment.ALIGN_CENTER);
            int gap = Math.round(h * 0.025f);
            if (st.titlePos == 0) {
                f.titleY = f.top;
                f.top += f.title.getHeight() + gap;
            } else {
                f.titleY = f.bottom - f.title.getHeight();
                f.bottom -= f.title.getHeight() + gap;
            }
        }
        return f;
    }

    private static void text(Canvas c, int w, int h, Slide s, boolean keyed) {
        Style st = Style.get(s.style);
        if (keyed) c.drawColor(0, PorterDuff.Mode.CLEAR); else background(c, w, h, st);
        if (s.bare) return;
        words(c, w, h, s, st);
    }

    /// Титри поверх картинки — вигляд «Субтитри», але без тла: під ними лишається слайд, фото чи відео.
    static void caption(Canvas c, int w, int h, String text) {
        if (text == null || text.trim().isEmpty() || w <= 0 || h <= 0) return;
        words(c, w, h, Slide.text(Style.CAPTION, "", text, ""), Style.get(Style.CAPTION));
    }

    /// Заголовок і текст слайда (без тла).
    private static void words(Canvas c, int w, int h, Slide s, Style st) {
        Frame f = frame(w, h, s, st);
        if (f.title != null) {
            c.save();
            c.translate(f.left, f.titleY);
            f.title.draw(c);
            c.restore();
        }
        String body = st.caps ? s.text.toUpperCase(Locale.getDefault()) : s.text;
        if (body.trim().isEmpty()) return;
        TextPaint bp = paint(st, st.textColor, st.bold);
        float max = h * st.size / 100f;
        StaticLayout l;
        if (s.style == Style.CAPTION) {
            // Субтитри: кегль сталий, на екрані — останні рядки сказаного.
            bp.setTextSize(max);
            l = layout(body, bp, f.width, alignment(st.align));
            int keep = Math.max(1, st.lines);
            if (l.getLineCount() > keep) {
                int from = l.getLineStart(l.getLineCount() - keep);
                l = layout(body.substring(from), bp, f.width, alignment(st.align));
            }
        } else {
            l = fit(body, bp, f.width, f.bottom - f.top, max, max * 0.3f, alignment(st.align));
        }
        int free = f.bottom - f.top - l.getHeight();
        int y = f.top + (st.valign == 0 ? 0 : st.valign == 2 ? Math.max(0, free) : Math.max(0, free / 2));
        float px = bp.getTextSize();
        if (s.style == Style.CAPTION && st.band) {
            Paint band = new Paint(Paint.ANTI_ALIAS_FLAG);
            band.setColor(0x99000000);
            float pad = px * 0.35f;
            c.drawRoundRect(new RectF(f.left - pad, y - pad, f.left + f.width + pad, y + l.getHeight() + pad),
                px * 0.3f, px * 0.3f, band);
        }
        c.save();
        c.translate(f.left, y);
        if (st.outline) {
            bp.setStyle(Paint.Style.STROKE);
            bp.setStrokeWidth(px * 0.14f);
            bp.setStrokeJoin(Paint.Join.ROUND);
            bp.setColor(0xFF000000);
            l.draw(c);
            bp.setStyle(Paint.Style.FILL);
            bp.setColor(st.textColor);
        }
        if (st.shadow) bp.setShadowLayer(px * 0.09f, 0, px * 0.05f, 0xE0000000);
        l.draw(c);
        c.restore();
    }

    // MARK: Сторінки

    /// Поділити довгий текст на сторінки для цього вигляду. Короткий — одна
    /// сторінка. Ділимо по словах; рядки, які людина розбила сама, зберігаємо.
    static List<String> pages(String text, String title, int styleKind) {
        List<String> out = new ArrayList<>();
        String body = text == null ? "" : text.trim();
        if (body.isEmpty()) {
            out.add("");
            return out;
        }
        Style st = Style.get(styleKind);
        Slide probe = Slide.text(styleKind, title, body, "0/0");
        Frame f = frame(REF_W, REF_H, probe, st);
        int boxH = f.bottom - f.top;
        TextPaint p = paint(st, st.textColor, st.bold);
        float max = REF_H * st.size / 100f;
        Layout.Alignment al = alignment(st.align);
        if (fit(body, p, f.width, boxH, max, max * MIN_SCALE, al).getHeight() <= boxH) {
            out.add(body);
            return out;
        }
        // Сторінки набираємо кеглем трохи більшим за найменший — щоб не всі
        // вони виходили «в обріз».
        p.setTextSize(max * (MIN_SCALE + 0.12f));
        String[] words = body.split("(?<=\\s)");
        StringBuilder page = new StringBuilder();
        for (String word : words) {
            String candidate = page + word;
            if (page.length() > 0 && layout(candidate.trim(), p, f.width, al).getHeight() > boxH) {
                out.add(page.toString().trim());
                page.setLength(0);
            }
            page.append(word);
        }
        if (page.toString().trim().length() > 0) out.add(page.toString().trim());
        return out;
    }
}
