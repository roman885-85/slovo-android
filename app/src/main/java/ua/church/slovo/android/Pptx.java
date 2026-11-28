package ua.church.slovo.android;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.text.Layout;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.text.style.AbsoluteSizeSpan;
import android.text.style.AlignmentSpan;
import android.text.style.ForegroundColorSpan;
import android.text.style.LeadingMarginSpan;
import android.text.style.StyleSpan;
import android.text.style.TypefaceSpan;
import android.text.style.UnderlineSpan;
import android.util.LruCache;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NamedNodeMap;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import javax.xml.parsers.DocumentBuilderFactory;

/// Презентація PowerPoint (.pptx) — свій розбір, перенесений зі «Слова»
/// (Presentation/PPTXDocument і PPTXRenderer у версіях для Mac і Windows).
///
/// Формат відкритий (ECMA-376): архів ZIP, усередині XML на кожен слайд, на
/// розмітку й на зразок, і тека `ppt/media` з картинками. Читаємо те, з чого
/// складається вигляд слайда: розмір полотна, фон, фігури, картинки й написи
/// з їхнім місцем, кеглем і кольором — з успадкуванням від розмітки, зразка
/// й теми, як це робить сам PowerPoint.
///
/// Чого немає — сказано чесно, як і в «Слові»: таблиць, діаграм, SmartArt,
/// анімації всередині слайда, текстур і об'єму. Для слайдів проповіді з
/// текстом і картинками цього не потрібно.
///
/// Одиниця довжини в OOXML — EMU: 914 400 на дюйм, 12 700 на пункт.
final class Pptx extends Deck {

    private static final int FILL_NONE = 0, FILL_SOLID = 1, FILL_PICTURE = 2, FILL_GRADIENT = 3;
    private static final int RECT = 0, ROUND = 1, ELLIPSE = 2, LINE = 3;

    private static final class Fill {
        int kind = FILL_NONE;
        int color;
        String part;
        int[] colors;
        float[] stops;
        /// Прямий перехід: кут у градусах; колами — `radial`.
        float angle;
        boolean radial;
    }

    private static final class Shadow {
        float dx, dy, blur;   // у частках висоти полотна
        int color;
    }

    private static final class Run {
        String text = "";
        float size = 18;
        boolean bold, italic, underline;
        int color = 0xFF000000;
        String font;
    }

    private static final class Para {
        final List<Run> runs = new ArrayList<>();
        String align = "left";
        String bullet;
        Integer bulletColor;
        float marginLeft, firstIndent;   // пункти
        float lineSpacing = 1f;
    }

    private static final class Shape {
        RectF frame;   // частки полотна
        Fill fill = new Fill();
        Integer strokeColor;
        float strokeWidth;   // частка висоти
        int outline = RECT;
        List<Para> paragraphs = new ArrayList<>();
        float rotation;
        boolean flipH, flipV;
        float cropL, cropT, cropR, cropB;
        String anchor = "top";
        float fontScale = 1f;
        boolean shrinks;
        /// Вставлений ролик: без кадра-афіші малюємо темну плашку зі знаком «грати», як PowerPoint.
        boolean video;
        Shadow shadow, textShadow;
    }

    private static final class SlideData {
        Fill background = new Fill();
        final List<Shape> shapes = new ArrayList<>();
    }

    /// Частина архіву з розібраним XML і її зв'язками.
    private static final class Part {
        Element root;
        Map<String, String> relations;
        String name;
    }

    private final ZipFile zip;
    private final Map<String, ZipEntry> entries = new HashMap<>();
    private final List<String> slideParts = new ArrayList<>();
    private final Map<Integer, SlideData> slides = new HashMap<>();
    private double canvasW = 9_144_000, canvasH = 6_858_000;
    private final Map<String, Integer> theme = new HashMap<>();
    private String majorFont, minorFont;
    private Element defaultTextStyle;
    private final List<Element> themeBackgrounds = new ArrayList<>();
    private Map<String, String> themeRelations = new HashMap<>();
    private String themePart = "";
    private final LruCache<String, Bitmap> pictures = new LruCache<String, Bitmap>(40 * 1024 * 1024) {
        @Override
        protected int sizeOf(String key, Bitmap value) { return value.getByteCount(); }
    };

    Pptx(File file) throws Exception {
        try {
            zip = new ZipFile(file);
        } catch (Exception e) {
            throw new Exception(W.t("Архів презентації не відкрився — файл пошкоджено"));
        }
        for (Enumeration<? extends ZipEntry> all = zip.entries(); all.hasMoreElements(); ) {
            ZipEntry entry = all.nextElement();
            entries.put(entry.getName(), entry);
        }
        Element presentation = xml("ppt/presentation.xml");
        if (presentation == null) throw new Exception(W.t("Це не презентація PowerPoint: усередині немає ppt/presentation.xml"));
        Element size = desc(presentation, "sldSz");
        if (size != null) {
            canvasW = number(attr(size, "cx"), canvasW);
            canvasH = number(attr(size, "cy"), canvasH);
        }
        Map<String, String> relations = relations("ppt/presentation.xml");
        for (Element id : descs(presentation, "sldId")) {
            String rel = attrEnding(id, ":id");
            String target = rel == null ? null : relations.get(rel);
            if (target != null) slideParts.add(resolve(target, "ppt/presentation.xml"));
        }
        if (slideParts.isEmpty()) {
            for (String name : entries.keySet()) if (name.startsWith("ppt/slides/slide") && name.endsWith(".xml")) slideParts.add(name);
            Collections.sort(slideParts, (a, b) -> digits(a) - digits(b));
        }
        if (slideParts.isEmpty()) throw new Exception(W.t("У презентації немає сторінок"));
        defaultTextStyle = desc(presentation, "defaultTextStyle");
        readTheme();
    }

    @Override
    int count() { return slideParts.size(); }

    @Override
    void close() {
        try { zip.close(); } catch (Exception ignored) { }
    }

    // MARK: Малювання

    @Override
    synchronized Bitmap page(int index, int maxSide) {
        if (index < 0 || index >= slideParts.size()) return null;
        SlideData slide = slides.get(index);
        if (slide == null) {
            slide = readSlide(slideParts.get(index));
            slides.put(index, slide);
        }
        float k = (float) (maxSide / Math.max(canvasW, canvasH));
        int w = Math.max(2, Math.round((float) canvasW * k)), h = Math.max(2, Math.round((float) canvasH * k));
        Bitmap bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bitmap);
        c.drawColor(Color.WHITE);
        fill(c, slide.background, new RectF(0, 0, w, h), RECT, h, null);
        for (Shape shape : slide.shapes) {
            // Одна фігура, що не намалювалась, не губить решту слайда.
            int mark = c.save();
            try {
                draw(c, shape, w, h);
            } catch (Throwable ignored) {
            } finally {
                c.restoreToCount(mark);
            }
        }
        return bitmap;
    }

    private void draw(Canvas c, Shape s, int w, int h) {
        RectF r = new RectF(s.frame.left * w, s.frame.top * h, s.frame.right * w, s.frame.bottom * h);
        c.save();
        if (s.rotation != 0) c.rotate(s.rotation, r.centerX(), r.centerY());
        if (s.flipH || s.flipV) c.scale(s.flipH ? -1 : 1, s.flipV ? -1 : 1, r.centerX(), r.centerY());
        if (s.fill.kind == FILL_PICTURE) {
            Bitmap picture = picture(s.fill.part);
            if (picture != null) {
                Rect src = new Rect(Math.round(picture.getWidth() * s.cropL), Math.round(picture.getHeight() * s.cropT),
                    Math.round(picture.getWidth() * (1 - s.cropR)), Math.round(picture.getHeight() * (1 - s.cropB)));
                Paint p = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
                if (s.shadow != null) {
                    Paint under = new Paint(Paint.ANTI_ALIAS_FLAG);
                    under.setColor(s.shadow.color);
                    under.setShadowLayer(Math.max(1f, s.shadow.blur * h), s.shadow.dx * h, s.shadow.dy * h, s.shadow.color);
                    c.drawRect(r, under);
                }
                if (src.width() > 0 && src.height() > 0) c.drawBitmap(picture, src, r, p);
            }
        } else {
            fill(c, s.fill, r, s.outline, h, s.shadow);
        }
        if (s.video && (s.fill.kind != FILL_PICTURE || picture(s.fill.part) == null)) videoPlate(c, r);
        if (s.strokeColor != null && s.strokeWidth > 0) {
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(Math.max(1f, s.strokeWidth * h));
            p.setColor(s.strokeColor);
            outline(c, r, s.outline, p);
        }
        if (s.flipH || s.flipV) c.scale(s.flipH ? -1 : 1, s.flipV ? -1 : 1, r.centerX(), r.centerY());   // текст не віддзеркалюється
        text(c, s, r, w, h);
        c.restore();
    }

    /// Ролик без афіші: темна плашка й знак «грати» посередині.
    private static void videoPlate(Canvas c, RectF r) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(0xFF1B1B1B);
        c.drawRect(r, p);
        float size = Math.min(r.width(), r.height()) * 0.28f, cx = r.centerX(), cy = r.centerY();
        android.graphics.Path triangle = new android.graphics.Path();
        triangle.moveTo(cx - size * 0.35f, cy - size * 0.5f);
        triangle.lineTo(cx - size * 0.35f, cy + size * 0.5f);
        triangle.lineTo(cx + size * 0.55f, cy);
        triangle.close();
        p.setColor(0xFFFFFFFF);
        c.drawPath(triangle, p);
    }

    private static void outline(Canvas c, RectF r, int outline, Paint p) {
        switch (outline) {
            case ELLIPSE: c.drawOval(r, p); break;
            case ROUND: {
                float radius = Math.min(r.width(), r.height()) * 0.1667f;
                c.drawRoundRect(r, radius, radius, p);
                break;
            }
            case LINE: c.drawLine(r.left, r.top, r.right, r.bottom, p); break;
            default: c.drawRect(r, p); break;
        }
    }

    private void fill(Canvas c, Fill f, RectF r, int outline, int h, Shadow shadow) {
        if (f.kind == FILL_NONE || outline == LINE) return;
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        if (shadow != null) p.setShadowLayer(Math.max(1f, shadow.blur * h), shadow.dx * h, shadow.dy * h, shadow.color);
        switch (f.kind) {
            case FILL_SOLID:
                p.setColor(f.color);
                outline(c, r, outline, p);
                break;
            case FILL_GRADIENT:
                if (f.radial) {
                    p.setShader(new RadialGradient(r.centerX(), r.centerY(), Math.max(r.width(), r.height()) * 0.6f, f.colors, f.stops, Shader.TileMode.CLAMP));
                } else {
                    double a = Math.toRadians(f.angle);
                    float dx = (float) Math.cos(a) * r.width() / 2, dy = (float) Math.sin(a) * r.height() / 2;
                    p.setShader(new LinearGradient(r.centerX() - dx, r.centerY() - dy, r.centerX() + dx, r.centerY() + dy, f.colors, f.stops, Shader.TileMode.CLAMP));
                }
                outline(c, r, outline, p);
                break;
            case FILL_PICTURE: {
                Bitmap picture = picture(f.part);
                if (picture != null) c.drawBitmap(picture, null, r, p);
                break;
            }
            default:
                break;
        }
    }

    private Bitmap picture(String part) {
        Bitmap ready = pictures.get(part);
        if (ready != null) return ready;
        ZipEntry entry = entries.get(part);
        if (entry == null) return null;
        try {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            try (InputStream in = zip.getInputStream(entry)) { BitmapFactory.decodeStream(in, null, bounds); }
            if (bounds.outWidth <= 0) return null;   // EMF, WMF та інше, чого Android не малює
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = 1;
            while (Math.max(bounds.outWidth, bounds.outHeight) / (opts.inSampleSize * 2) >= 1920) opts.inSampleSize *= 2;
            Bitmap b;
            try (InputStream in = zip.getInputStream(entry)) { b = BitmapFactory.decodeStream(in, null, opts); }
            if (b != null) pictures.put(part, b);
            return b;
        } catch (Throwable e) {
            return null;
        }
    }

    private static Typeface typeface(String name) {
        String n = name == null ? "" : name.toLowerCase(Locale.ROOT);
        if (n.contains("times") || n.contains("georgia") || n.contains("serif") && !n.contains("sans") || n.contains("cambria") || n.contains("garamond") || n.contains("book antiqua")) return Typeface.SERIF;
        if (n.contains("courier") || n.contains("consolas") || n.contains("mono")) return Typeface.MONOSPACE;
        if (n.contains("narrow") || n.contains("condensed")) return Typeface.create("sans-serif-condensed", Typeface.NORMAL);
        return Typeface.SANS_SERIF;
    }

    @SuppressWarnings("deprecation")
    private void text(Canvas c, Shape s, RectF r, int w, int h) {
        if (s.paragraphs.isEmpty()) return;
        // Внутрішні поля напису — близько відсотка полотна, як у «Слові».
        RectF box = new RectF(r.left + w * 0.006f, r.top + h * 0.006f, r.right - w * 0.006f, r.bottom - h * 0.006f);
        if (box.width() < 2 || box.height() < 2) return;
        float scale = s.fontScale;
        StaticLayout layout = null;
        // Стискаємо лише тоді, коли так робить сам PowerPoint (normAutofit), і починаємо з його числа.
        for (int guard = 0; guard < 13; guard++) {
            layout = layout(s, Math.round(box.width()), h, scale);
            if (layout == null) return;
            if (!s.shrinks || layout.getHeight() <= box.height() || scale <= 0.3f) break;
            scale -= 0.08f;
        }
        float visible = s.shrinks ? Math.min(layout.getHeight(), box.height()) : layout.getHeight();
        float top = "center".equals(s.anchor) ? box.centerY() - visible / 2 : "bottom".equals(s.anchor) ? box.bottom - visible : box.top;
        c.save();
        c.translate(box.left, top);
        layout.draw(c);
        c.restore();
    }

    @SuppressWarnings("deprecation")
    private StaticLayout layout(Shape s, int width, int h, float scale) {
        float pointPx = (float) (h / (canvasH / 12700.0)) * scale;
        SpannableStringBuilder text = new SpannableStringBuilder();
        float spacing = 1f;
        for (int i = 0; i < s.paragraphs.size(); i++) {
            Para para = s.paragraphs.get(i);
            int start = text.length();
            float first = para.runs.isEmpty() ? 18 : para.runs.get(0).size;
            if (para.bullet != null && !para.runs.isEmpty()) {
                text.append(para.bullet).append(' ');
                Run lead = para.runs.get(0);
                text.setSpan(new AbsoluteSizeSpan(Math.max(1, Math.round(lead.size * pointPx))), start, text.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                text.setSpan(new ForegroundColorSpan(para.bulletColor != null ? para.bulletColor : lead.color), start, text.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
            for (Run run : para.runs) {
                int from = text.length();
                text.append(run.text);
                int to = text.length();
                if (to == from) continue;
                text.setSpan(new AbsoluteSizeSpan(Math.max(1, Math.round(run.size * pointPx))), from, to, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                text.setSpan(new ForegroundColorSpan(run.color), from, to, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                int style = (run.bold ? Typeface.BOLD : 0) | (run.italic ? Typeface.ITALIC : 0);
                if (style != 0) text.setSpan(new StyleSpan(style), from, to, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                if (run.underline) text.setSpan(new UnderlineSpan(), from, to, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                Typeface face = typeface(run.font);
                if (face == Typeface.SERIF) text.setSpan(new TypefaceSpan("serif"), from, to, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                else if (face == Typeface.MONOSPACE) text.setSpan(new TypefaceSpan("monospace"), from, to, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
            if (para.runs.isEmpty()) {
                // Порожній абзац — порожній рядок кеглем сусіднього тексту.
                text.append(' ');
                text.setSpan(new AbsoluteSizeSpan(Math.max(1, Math.round(first * pointPx))), start, text.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
            if (i + 1 < s.paragraphs.size()) text.append('\n');
            int end = text.length();
            Layout.Alignment align = "center".equals(para.align) ? Layout.Alignment.ALIGN_CENTER
                : "right".equals(para.align) ? Layout.Alignment.ALIGN_OPPOSITE : Layout.Alignment.ALIGN_NORMAL;
            text.setSpan(new AlignmentSpan.Standard(align), start, end, Spanned.SPAN_PARAGRAPH);
            int rest = Math.round(para.marginLeft * pointPx), lead = Math.round(Math.max(0, para.marginLeft + para.firstIndent) * pointPx);
            if (rest > 0 || lead > 0) text.setSpan(new LeadingMarginSpan.Standard(Math.min(lead, width / 2), Math.min(rest, width / 2)), start, end, Spanned.SPAN_PARAGRAPH);
            if (i == 0) spacing = para.lineSpacing;
        }
        if (text.toString().trim().isEmpty()) return null;
        TextPaint paint = new TextPaint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
        paint.setColor(0xFF000000);
        paint.setTextSize(18 * pointPx);
        if (s.textShadow != null) paint.setShadowLayer(Math.max(1f, s.textShadow.blur * h), s.textShadow.dx * h, s.textShadow.dy * h, s.textShadow.color);
        return new StaticLayout(text, paint, Math.max(1, width), Layout.Alignment.ALIGN_NORMAL, Math.max(0.6f, Math.min(3f, spacing)), 0f, false);
    }

    // MARK: Розбір слайда

    private Part part(String name) {
        if (name == null) return null;
        Element root = xml(name);
        if (root == null) return null;
        Part p = new Part();
        p.root = root;
        p.name = name;
        p.relations = relations(name);
        return p;
    }

    private static String targetContaining(Map<String, String> relations, String word) {
        for (String target : relations.values()) if (target.contains(word)) return target;
        return null;
    }

    private SlideData readSlide(String name) {
        SlideData slide = new SlideData();
        Part self = part(name);
        if (self == null) return slide;
        String layoutTarget = targetContaining(self.relations, "slideLayout");
        Part layout = layoutTarget == null ? null : part(resolve(layoutTarget, name));
        String masterTarget = layout == null ? null : targetContaining(layout.relations, "slideMaster");
        Part master = masterTarget == null ? null : part(resolve(masterTarget, layout.name));

        Fill background = background(self);
        if (background == null && layout != null) background = background(layout);
        if (background == null && master != null) background = background(master);
        if (background != null) slide.background = background;

        // Прикраси зразка й розмітки (не заповнювачі) — під вмістом слайда.
        if (!"0".equals(attr(self.root, "showMasterSp"))) {
            for (Part source : new Part[] {master, layout}) {
                Element tree = source == null ? null : desc(source.root, "spTree");
                if (tree != null) collect(tree, slide.shapes, source, null, null, null, true);
            }
        }
        Element tree = desc(self.root, "spTree");
        if (tree != null) collect(tree, slide.shapes, self, layout == null ? null : layout.root, master == null ? null : master.root, null, false);
        return slide;
    }

    /// Перерахунок місця фігури з координат групи в координати слайда.
    private static final class Group {
        double childX, childY, childW, childH, placedX, placedY, placedW, placedH;

        double[] apply(double x, double y, double w, double h) {
            double sx = childW > 0 ? placedW / childW : 1, sy = childH > 0 ? placedH / childH : 1;
            return new double[] {placedX + (x - childX) * sx, placedY + (y - childY) * sy, w * sx, h * sy};
        }
    }

    private void collect(Element tree, List<Shape> shapes, Part part, Element layout, Element master, Group group, boolean decorationsOnly) {
        for (Element element : children(tree, null)) {
            String local = local(element);
            Element named = desc(element, "cNvPr");
            if (named != null && "1".equals(attr(named, "hidden"))) continue;
            if (decorationsOnly && !local.equals("grpSp") && placeholder(element) != null) continue;
            if (local.equals("sp") || local.equals("pic") || local.equals("cxnSp")) {
                Shape shape = null;
                try {
                    shape = readShape(element, part, layout, master);
                } catch (Throwable ignored) { }
                if (shape == null) continue;
                if (group != null) {
                    double[] moved = group.apply(shape.frame.left * canvasW, shape.frame.top * canvasH, shape.frame.width() * canvasW, shape.frame.height() * canvasH);
                    shape.frame = new RectF((float) (moved[0] / canvasW), (float) (moved[1] / canvasH),
                        (float) ((moved[0] + moved[2]) / canvasW), (float) ((moved[1] + moved[3]) / canvasH));
                }
                shapes.add(shape);
            } else if (local.equals("grpSp")) {
                Group inner = group;
                Element xfrm = path(element, "grpSpPr", "xfrm");
                Element off = xfrm == null ? null : child(xfrm, "off"), ext = xfrm == null ? null : child(xfrm, "ext");
                Element chOff = xfrm == null ? null : child(xfrm, "chOff"), chExt = xfrm == null ? null : child(xfrm, "chExt");
                if (off != null && ext != null && chOff != null && chExt != null) {
                    double[] placed = {number(attr(off, "x"), 0), number(attr(off, "y"), 0), number(attr(ext, "cx"), 0), number(attr(ext, "cy"), 0)};
                    if (group != null) placed = group.apply(placed[0], placed[1], placed[2], placed[3]);
                    inner = new Group();
                    inner.childX = number(attr(chOff, "x"), 0);
                    inner.childY = number(attr(chOff, "y"), 0);
                    inner.childW = number(attr(chExt, "cx"), 0);
                    inner.childH = number(attr(chExt, "cy"), 0);
                    inner.placedX = placed[0];
                    inner.placedY = placed[1];
                    inner.placedW = placed[2];
                    inner.placedH = placed[3];
                }
                collect(element, shapes, part, layout, master, inner, decorationsOnly);
            } else if (local.equals("AlternateContent")) {
                // PowerPoint кладе в mc:AlternateContent усе, чого не знають старіші читачі: 3D-моделі, ролики й звук із ефектами,
                // morph, масштаб слайда. До кожного такого вибору є запасний варіант (mc:Fallback) — зазвичай картинка-знімок,
                // — без нього береться mc:Choice. Раніше такі слайди виходили порожніми.
                int before = shapes.size();
                Element fallback = child(element, "Fallback");
                if (fallback != null) collect(fallback, shapes, part, layout, master, group, decorationsOnly);
                if (shapes.size() == before) {
                    for (Element choice : children(element, "Choice")) {
                        collect(choice, shapes, part, layout, master, group, decorationsOnly);
                        if (shapes.size() > before) break;
                    }
                }
            }
        }
    }

    private Shape readShape(Element element, Part part, Element layout, Element master) {
        double[] box = frame(element);
        String[] wanted = placeholder(element);
        if (box == null && wanted != null) {
            box = placeholderFrame(wanted, layout);
            if (box == null) box = placeholderFrame(wanted, master);
        }
        if (box == null || !(box[2] > 0) || !(box[3] > 0) && !local(element).equals("cxnSp")) return null;
        Shape s = new Shape();
        s.frame = new RectF((float) (box[0] / canvasW), (float) (box[1] / canvasH), (float) ((box[0] + box[2]) / canvasW), (float) ((box[1] + box[3]) / canvasH));
        Element properties = child(element, "spPr");

        Element blipFill = desc(element, "blipFill");
        Element blip = blipFill == null ? null : child(blipFill, "blip");
        String embed = blip == null ? null : attrEnding(blip, ":embed");
        if (embed != null && part.relations.get(embed) != null) {
            s.fill.kind = FILL_PICTURE;
            s.fill.part = resolve(part.relations.get(embed), part.name);
        } else if (properties != null && child(properties, "noFill") == null) {
            Integer solid = directColor(properties, null);
            if (solid != null) {
                s.fill.kind = FILL_SOLID;
                s.fill.color = solid;
            } else {
                Fill gradient = gradient(child(properties, "gradFill"), null);
                if (gradient != null) s.fill = gradient;
            }
        }
        Element line = properties == null ? null : child(properties, "ln");
        if (line != null && child(line, "noFill") == null) {
            s.strokeColor = directColor(line, null);
            if (s.strokeColor != null) s.strokeWidth = (float) (number(attr(line, "w"), 9525) / canvasH);
        }
        Element geometry = properties == null ? null : child(properties, "prstGeom");
        String preset = geometry == null ? "rect" : String.valueOf(attr(geometry, "prst"));
        s.outline = preset.equals("ellipse") || preset.equals("circle") ? ELLIPSE : preset.equals("roundRect") ? ROUND
            : preset.equals("line") || preset.equals("straightConnector1") || local(element).equals("cxnSp") ? LINE : RECT;

        Element xfrm = desc(element, "xfrm");
        s.rotation = (float) (number(attr(xfrm, "rot"), 0) / 60000.0);
        s.flipH = "1".equals(attr(xfrm, "flipH"));
        s.flipV = "1".equals(attr(xfrm, "flipV"));
        Element source = desc(element, "srcRect");
        if (source != null) {
            s.cropL = (float) (number(attr(source, "l"), 0) / 100000.0);
            s.cropT = (float) (number(attr(source, "t"), 0) / 100000.0);
            s.cropR = (float) (number(attr(source, "r"), 0) / 100000.0);
            s.cropB = (float) (number(attr(source, "b"), 0) / 100000.0);
        }

        s.video = desc(element, "videoFile") != null || desc(element, "quickTimeFile") != null;

        Element body = desc(element, "bodyPr");
        String anchor = attr(body, "anchor");
        if (anchor == null && wanted != null) {
            for (Element root : new Element[] {layout, master}) {
                Element twin = root == null ? null : placeholderElement(wanted, root);
                Element twinBody = twin == null ? null : desc(twin, "bodyPr");
                if (attr(twinBody, "anchor") != null) {
                    anchor = attr(twinBody, "anchor");
                    break;
                }
            }
        }
        s.anchor = "ctr".equals(anchor) ? "center" : "b".equals(anchor) ? "bottom" : "top";
        Element autofit = body == null ? null : child(body, "normAutofit");
        s.shrinks = autofit != null;
        s.fontScale = (float) Math.max(0.1, Math.min(1, number(attr(autofit, "fontScale"), 100000) / 100000.0));

        Element effects = properties == null ? null : child(properties, "effectLst");
        if (effects != null) s.shadow = shadow(effects);
        Element textBody = child(element, "txBody");
        Element textEffects = textBody == null ? null : desc(textBody, "effectLst");
        if (textEffects != null) s.textShadow = shadow(textEffects);
        s.paragraphs = paragraphs(element, layout, master);
        return s;
    }

    private Shadow shadow(Element list) {
        Element outer = child(list, "outerShdw");
        if (outer == null) return null;
        double distance = number(attr(outer, "dist"), 0), blur = number(attr(outer, "blurRad"), 0);
        double angle = Math.toRadians(number(attr(outer, "dir"), 5_400_000) / 60000.0);
        Shadow s = new Shadow();
        s.dx = (float) (Math.cos(angle) * distance / 6_858_000.0);
        s.dy = (float) (Math.sin(angle) * distance / 6_858_000.0);
        s.blur = (float) (blur / 6_858_000.0);
        Integer color = colorOf(outer, null);
        s.color = color == null ? 0x80000000 : color;
        return s;
    }

    private static String styleName(String type) {
        return type.equals("title") || type.equals("ctrTitle") ? "titleStyle"
            : type.equals("body") || type.equals("subTitle") || type.equals("obj") ? "bodyStyle" : "otherStyle";
    }

    /// Звідки абзац бере стиль свого рівня: свій список, заповнювач розмітки, заповнювач зразка, стилі зразка.
    private List<Element> levelStyles(Element element, Element layout, Element master) {
        List<Element> roots = new ArrayList<>();
        Element own = path(element, "txBody", "lstStyle");
        if (own != null) roots.add(own);
        String[] wanted = placeholder(element);
        if (wanted == null) return roots;
        for (Element root : new Element[] {layout, master}) {
            Element twin = root == null ? null : placeholderElement(wanted, root);
            Element list = twin == null ? null : path(twin, "txBody", "lstStyle");
            if (list != null) roots.add(list);
        }
        Element styles = master == null ? null : desc(master, "txStyles");
        Element named = styles == null ? null : child(styles, styleName(wanted[0]));
        if (named != null) roots.add(named);
        return roots;
    }

    private List<Para> paragraphs(Element element, Element layout, Element master) {
        List<Para> result = new ArrayList<>();
        Element body = child(element, "txBody");
        if (body == null) return result;
        List<Element> inherited = levelStyles(element, layout, master);
        if (defaultTextStyle != null) inherited.add(defaultTextStyle);
        Map<Integer, Integer> numbering = new HashMap<>();
        for (Element paragraph : children(body, "p")) {
            Element properties = child(paragraph, "pPr");
            int level = (int) number(attr(properties, "lvl"), 0);
            List<Element> chain = new ArrayList<>();
            if (properties != null) chain.add(properties);
            for (Element root : inherited) {
                Element found = child(root, "lvl" + (level + 1) + "pPr");
                if (found != null) chain.add(found);
            }
            Para para = new Para();
            String align = null;
            for (Element item : chain) if (align == null) align = attr(item, "algn");
            para.align = "ctr".equals(align) ? "center" : "r".equals(align) ? "right" : "left";
            List<Element> defaults = new ArrayList<>();
            for (Element item : chain) {
                Element def = child(item, "defRPr");
                if (def != null) defaults.add(def);
            }
            for (Element item : chain) {
                if (child(item, "buNone") != null) break;
                Element mark = child(item, "buChar");
                if (mark != null && attr(mark, "char") != null) {
                    para.bullet = attr(mark, "char");
                    break;
                }
                Element auto = child(item, "buAutoNum");
                if (auto != null) {
                    int start = (int) number(attr(auto, "startAt"), 1);
                    Integer current = numbering.get(level);
                    int number = current == null ? start : current;
                    numbering.put(level, number + 1);
                    para.bullet = number + ".";
                    break;
                }
            }
            if (para.bullet != null) {
                String bulletFont = null;
                for (Element item : chain) {
                    Element font = child(item, "buFont");
                    if (bulletFont == null && font != null) bulletFont = attr(font, "typeface");
                    Element colour = child(item, "buClr");
                    if (para.bulletColor == null && colour != null) para.bulletColor = colorOf(colour, null);
                }
                // Позначки зі шрифтів-значків (Wingdings, Symbol) Android не має — ставимо звичайну крапку.
                if (bulletFont != null && (bulletFont.toLowerCase(Locale.ROOT).contains("wingdings") || bulletFont.equalsIgnoreCase("Symbol"))) para.bullet = "•";
            }
            para.marginLeft = (float) (firstNumber(chain, "marL", 0) / 12700.0);
            para.firstIndent = (float) (firstNumber(chain, "indent", 0) / 12700.0);
            for (Element item : chain) {
                Element spacing = path(item, "lnSpc", "spcPct");
                if (spacing != null) {
                    para.lineSpacing = (float) (number(attr(spacing, "val"), 100000) / 100000.0);
                    break;
                }
            }
            for (Element run : children(paragraph, null)) {
                String kind = local(run);
                Run r = new Run();
                if (kind.equals("br")) {
                    r.text = "\n";
                } else if (kind.equals("r") || kind.equals("fld")) {
                    Element t = child(run, "t");
                    if (t == null) continue;
                    r.text = t.getTextContent();
                } else {
                    continue;
                }
                Element style = child(run, "rPr");
                r.size = (float) (number(own(style, defaults, "sz"), 1800) / 100.0);
                r.bold = "1".equals(own(style, defaults, "b"));
                r.italic = "1".equals(own(style, defaults, "i"));
                String underline = own(style, defaults, "u");
                r.underline = underline != null && !underline.equals("none");
                Integer color = style == null ? null : directColor(style, null);
                for (Element def : defaults) if (color == null) color = directColor(def, null);
                r.color = color == null ? 0xFF000000 : color;
                String font = fontName(style);
                for (Element def : defaults) if (font == null) font = fontName(def);
                r.font = font == null || !font.startsWith("+") ? font : font.startsWith("+mj") ? majorFont : minorFont;
                para.runs.add(r);
            }
            result.add(para);
        }
        while (!result.isEmpty() && result.get(result.size() - 1).runs.isEmpty()) result.remove(result.size() - 1);
        return result;
    }

    private static String own(Element style, List<Element> defaults, String name) {
        String value = attr(style, name);
        for (Element def : defaults) if (value == null) value = attr(def, name);
        return value;
    }

    private static double firstNumber(List<Element> chain, String name, double fallback) {
        for (Element item : chain) {
            String value = attr(item, name);
            if (value != null) return number(value, fallback);
        }
        return fallback;
    }

    private static String fontName(Element style) {
        if (style == null) return null;
        for (String tag : new String[] {"latin", "cs"}) {
            Element font = child(style, tag);
            String name = attr(font, "typeface");
            if (name != null && !name.isEmpty()) return name;
        }
        return null;
    }

    // MARK: Заповнювачі

    /// {тип, номер} заповнювача або `null`.
    private static String[] placeholder(Element element) {
        Element ph = desc(element, "ph");
        if (ph == null) return null;
        String type = attr(ph, "type"), index = attr(ph, "idx");
        return new String[] {type == null ? "body" : type, index == null ? "" : index};
    }

    private static Element placeholderElement(String[] wanted, Element root) {
        Element byType = null;
        for (Element shape : descs(root, "sp")) {
            String[] found = placeholder(shape);
            if (found == null) continue;
            if (!wanted[1].isEmpty() && found[1].equals(wanted[1])) return shape;
            if (byType == null && found[0].equals(wanted[0])) byType = shape;
        }
        return byType;
    }

    private static double[] placeholderFrame(String[] wanted, Element root) {
        if (root == null) return null;
        for (Element shape : descs(root, "sp")) {
            String[] found = placeholder(shape);
            if (found == null) continue;
            boolean sameIndex = !wanted[1].isEmpty() && found[1].equals(wanted[1]);
            if (!sameIndex && !found[0].equals(wanted[0])) continue;
            double[] box = frame(shape);
            if (box != null) return box;
        }
        return null;
    }

    private static double[] frame(Element element) {
        Element xfrm = desc(element, "xfrm");
        Element off = xfrm == null ? null : child(xfrm, "off"), ext = xfrm == null ? null : child(xfrm, "ext");
        if (off == null || ext == null || attr(off, "x") == null || attr(ext, "cx") == null) return null;
        return new double[] {number(attr(off, "x"), 0), number(attr(off, "y"), 0), number(attr(ext, "cx"), 0), number(attr(ext, "cy"), 0)};
    }

    // MARK: Фон, тема, кольори

    private Fill background(Part part) {
        Element background = desc(part.root, "bg");
        if (background == null) return null;
        Element blip = desc(background, "blip");
        String embed = blip == null ? null : attrEnding(blip, ":embed");
        if (embed != null && part.relations.get(embed) != null) {
            Fill f = new Fill();
            f.kind = FILL_PICTURE;
            f.part = resolve(part.relations.get(embed), part.name);
            return f;
        }
        Element properties = child(background, "bgPr");
        if (properties != null) {
            Integer solid = directColor(properties, null);
            if (solid != null) return solid(solid);
            Fill gradient = gradient(child(properties, "gradFill"), null);
            if (gradient != null) return gradient;
        }
        Element reference = child(background, "bgRef");
        Integer referenced = reference == null ? null : colorOf(reference, null);
        if (referenced == null) return null;
        int index = (int) number(attr(reference, "idx"), 0) - 1001;
        if (index >= 0 && index < themeBackgrounds.size()) {
            Element style = themeBackgrounds.get(index);
            String kind = local(style);
            if (kind.equals("solidFill")) {
                Integer own = colorOf(style, referenced);
                return solid(own == null ? referenced : own);
            }
            if (kind.equals("gradFill")) {
                Fill gradient = gradient(style, referenced);
                if (gradient != null) return gradient;
            }
            if (kind.equals("blipFill")) {
                Element styleBlip = child(style, "blip");
                String id = styleBlip == null ? null : attrEnding(styleBlip, ":embed");
                if (id != null && themeRelations.get(id) != null) {
                    Fill f = new Fill();
                    f.kind = FILL_PICTURE;
                    f.part = resolve(themeRelations.get(id), themePart);
                    return f;
                }
            }
        }
        return solid(referenced);
    }

    private static Fill solid(int color) {
        Fill f = new Fill();
        f.kind = FILL_SOLID;
        f.color = color;
        return f;
    }

    private Fill gradient(Element fill, Integer phClr) {
        if (fill == null) return null;
        Element list = child(fill, "gsLst");
        if (list == null) return null;
        List<float[]> stops = new ArrayList<>();
        List<Integer> colors = new ArrayList<>();
        for (Element stop : children(list, "gs")) {
            Integer color = colorOf(stop, phClr);
            if (color == null) continue;
            float position = (float) Math.max(0, Math.min(1, number(attr(stop, "pos"), 0) / 100000.0));
            int at = 0;
            while (at < stops.size() && stops.get(at)[0] <= position) at++;
            stops.add(at, new float[] {position});
            colors.add(at, color);
        }
        if (colors.isEmpty()) return null;
        if (colors.size() == 1) return solid(colors.get(0));
        Fill f = new Fill();
        f.kind = FILL_GRADIENT;
        f.colors = new int[colors.size()];
        f.stops = new float[colors.size()];
        for (int i = 0; i < f.colors.length; i++) {
            f.colors[i] = colors.get(i);
            f.stops[i] = stops.get(i)[0];
        }
        f.radial = child(fill, "path") != null;
        f.angle = (float) (number(attr(child(fill, "lin"), "ang"), 0) / 60000.0);
        return f;
    }

    private void readTheme() {
        for (String name : entries.keySet()) {
            if (name.startsWith("ppt/theme/") && name.endsWith(".xml") && (themePart.isEmpty() || name.compareTo(themePart) < 0)) themePart = name;
        }
        Element root = themePart.isEmpty() ? null : xml(themePart);
        if (root == null) return;
        Element scheme = desc(root, "clrScheme");
        if (scheme != null) {
            for (Element element : children(scheme, null)) {
                Element own = child(element, "srgbClr"), system = child(element, "sysClr");
                Integer value = own != null ? hex(attr(own, "val")) : system != null ? hex(attr(system, "lastClr")) : null;
                if (value != null) theme.put(local(element), value);
            }
        }
        String[][] same = {{"lt1", "bg1"}, {"dk1", "tx1"}, {"lt2", "bg2"}, {"dk2", "tx2"}};
        for (String[] pair : same) if (!theme.containsKey(pair[1]) && theme.containsKey(pair[0])) theme.put(pair[1], theme.get(pair[0]));
        Element fonts = desc(root, "fontScheme");
        if (fonts != null) {
            majorFont = attr(path(fonts, "majorFont", "latin"), "typeface");
            minorFont = attr(path(fonts, "minorFont", "latin"), "typeface");
        }
        Element backgrounds = desc(root, "bgFillStyleLst");
        if (backgrounds != null) themeBackgrounds.addAll(children(backgrounds, null));
        themeRelations = relations(themePart);
    }

    private Integer directColor(Element element, Integer phClr) {
        Element solid = child(element, "solidFill");
        return solid == null ? null : colorOf(solid, phClr);
    }

    /// Колір із вузла, де лежить `srgbClr` чи `schemeClr`, з його поправками (світліше, темніше, прозорість).
    private Integer colorOf(Element holder, Integer phClr) {
        Element own = child(holder, "srgbClr");
        if (own != null) {
            Integer value = hex(attr(own, "val"));
            return value == null ? null : transformed(value, own);
        }
        Element scheme = child(holder, "schemeClr");
        if (scheme != null) {
            String name = String.valueOf(attr(scheme, "val"));
            Integer base = name.equals("phClr") ? phClr : theme.containsKey(name) ? theme.get(name) : defaultScheme(name);
            return base == null ? null : transformed(base, scheme);
        }
        Element system = child(holder, "sysClr");
        if (system != null) return hex(attr(system, "lastClr"));
        Element preset = child(holder, "prstClr");
        if (preset != null) {
            String name = String.valueOf(attr(preset, "val"));
            return transformed(name.equals("white") ? 0xFFFFFFFF : name.equals("black") ? 0xFF000000 : 0xFF808080, preset);
        }
        return null;
    }

    private static Integer defaultScheme(String name) {
        switch (name) {
            case "bg1": case "lt1": case "background1": return 0xFFFFFFFF;
            case "tx1": case "dk1": case "text1": return 0xFF000000;
            case "bg2": case "lt2": return 0xFFEDEDED;
            case "tx2": case "dk2": return 0xFF292929;
            default: return null;
        }
    }

    private static Integer hex(String value) {
        if (value == null || value.trim().length() < 6) return null;
        try {
            return 0xFF000000 | (int) (Long.parseLong(value.trim(), 16) & 0xFFFFFF);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static double linear(double c) { return c <= 0.04045 ? c / 12.92 : Math.pow((c + 0.055) / 1.055, 2.4); }

    private static double gamma(double c) { return c <= 0.0031308 ? c * 12.92 : 1.055 * Math.pow(c, 1 / 2.4) - 0.055; }

    /// Поправки кольору OOXML: tint, shade, lumMod, lumOff, satMod, alpha — у тому порядку, як записані.
    private static int transformed(int color, Element element) {
        List<Element> changes = children(element, null);
        if (changes.isEmpty()) return color;
        double r = Color.red(color) / 255.0, g = Color.green(color) / 255.0, b = Color.blue(color) / 255.0, alpha = Color.alpha(color) / 255.0;
        for (Element node : changes) {
            double v = number(attr(node, "val"), 100000) / 100000.0;
            switch (local(node)) {
                case "tint":
                    r = gamma(linear(r) * v + (1 - v));
                    g = gamma(linear(g) * v + (1 - v));
                    b = gamma(linear(b) * v + (1 - v));
                    break;
                case "shade":
                    r = gamma(linear(r) * v);
                    g = gamma(linear(g) * v);
                    b = gamma(linear(b) * v);
                    break;
                case "lumMod": case "lumOff": case "satMod": {
                    float[] hsl = new float[3];
                    double hi = Math.max(r, Math.max(g, b)), lo = Math.min(r, Math.min(g, b)), l = (hi + lo) / 2, h = 0, s = 0;
                    if (hi > lo) {
                        double d = hi - lo;
                        s = l > 0.5 ? d / (2 - hi - lo) : d / (hi + lo);
                        h = hi == r ? (g - b) / d + (g < b ? 6 : 0) : hi == g ? (b - r) / d + 2 : (r - g) / d + 4;
                        h /= 6;
                    }
                    if (local(node).equals("lumMod")) l = Math.min(1, Math.max(0, l * v));
                    if (local(node).equals("lumOff")) l = Math.min(1, Math.max(0, l + v));
                    if (local(node).equals("satMod")) s = Math.min(1, Math.max(0, s * v));
                    if (!(s > 0)) {
                        r = g = b = l;
                    } else {
                        double q = l < 0.5 ? l * (1 + s) : l + s - l * s, p = 2 * l - q;
                        r = channel(p, q, h + 1.0 / 3);
                        g = channel(p, q, h);
                        b = channel(p, q, h - 1.0 / 3);
                    }
                    break;
                }
                case "alpha":
                    alpha = Math.min(1, Math.max(0, v));
                    break;
                default:
                    break;
            }
        }
        return Color.argb((int) Math.round(alpha * 255), clamp(r), clamp(g), clamp(b));
    }

    private static int clamp(double v) { return (int) Math.round(Math.max(0, Math.min(1, v)) * 255); }

    private static double channel(double p, double q, double t) {
        if (t < 0) t += 1;
        if (t > 1) t -= 1;
        if (t < 1.0 / 6) return p + (q - p) * 6 * t;
        if (t < 1.0 / 2) return q;
        if (t < 2.0 / 3) return p + (q - p) * (2.0 / 3 - t) * 6;
        return p;
    }

    // MARK: Архів і XML

    private Element xml(String name) {
        ZipEntry entry = entries.get(name);
        if (entry == null) return null;
        try (InputStream in = zip.getInputStream(entry)) {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setNamespaceAware(false);
            Document document = factory.newDocumentBuilder().parse(new ByteArrayInputStream(ModuleReaders.readAll(in)));
            return document.getDocumentElement();
        } catch (Exception e) {
            return null;
        }
    }

    private Map<String, String> relations(String part) {
        Map<String, String> result = new HashMap<>();
        int slash = part.lastIndexOf('/');
        String folder = slash < 0 ? "" : part.substring(0, slash), name = part.substring(slash + 1);
        Element root = xml((folder.isEmpty() ? "" : folder + "/") + "_rels/" + name + ".rels");
        if (root == null) return result;
        for (Element element : descs(root, "Relationship")) {
            String id = attr(element, "Id"), target = attr(element, "Target");
            if (id != null && target != null) result.put(id, target);
        }
        return result;
    }

    private static String resolve(String target, String part) {
        if (target.startsWith("/")) return target.substring(1);
        List<String> pieces = new ArrayList<>();
        int slash = part.lastIndexOf('/');
        if (slash > 0) for (String piece : part.substring(0, slash).split("/")) if (!piece.isEmpty()) pieces.add(piece);
        for (String piece : target.split("/")) {
            if (piece.equals("..")) {
                if (!pieces.isEmpty()) pieces.remove(pieces.size() - 1);
            } else if (!piece.isEmpty() && !piece.equals(".")) {
                pieces.add(piece);
            }
        }
        StringBuilder out = new StringBuilder();
        for (String piece : pieces) out.append(out.length() > 0 ? "/" : "").append(piece);
        return out.toString();
    }

    private static int digits(String name) {
        String d = name.replaceAll("^.*?(\\d+)\\.xml$", "$1");
        try {
            return Integer.parseInt(d);
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static double number(String value, double fallback) {
        if (value == null) return fallback;
        try {
            return Double.parseDouble(value.trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static String local(Node node) {
        String name = node.getNodeName();
        int colon = name.indexOf(':');
        return colon >= 0 ? name.substring(colon + 1) : name;
    }

    private static String attr(Element element, String name) {
        return element == null || !element.hasAttribute(name) ? null : element.getAttribute(name);
    }

    /// Атрибут з простором назв («r:embed», «r:id») — за закінченням імені.
    private static String attrEnding(Element element, String ending) {
        NamedNodeMap all = element.getAttributes();
        for (int i = 0; i < all.getLength(); i++) {
            Node a = all.item(i);
            if (a.getNodeName().endsWith(ending)) return a.getNodeValue();
        }
        return null;
    }

    /// Прямі нащадки з такою назвою (без простору назв); `null` — усі елементи.
    private static List<Element> children(Element element, String name) {
        List<Element> out = new ArrayList<>();
        if (element == null) return out;
        NodeList list = element.getChildNodes();
        for (int i = 0; i < list.getLength(); i++) {
            Node n = list.item(i);
            if (n.getNodeType() == Node.ELEMENT_NODE && (name == null || local(n).equals(name))) out.add((Element) n);
        }
        return out;
    }

    private static Element child(Element element, String name) {
        if (element == null) return null;
        NodeList list = element.getChildNodes();
        for (int i = 0; i < list.getLength(); i++) {
            Node n = list.item(i);
            if (n.getNodeType() == Node.ELEMENT_NODE && local(n).equals(name)) return (Element) n;
        }
        return null;
    }

    private static Element path(Element element, String... names) {
        Element at = element;
        for (String name : names) {
            at = child(at, name);
            if (at == null) return null;
        }
        return at;
    }

    /// Перший нащадок будь-якої глибини з такою назвою, у порядку документа.
    private static Element desc(Element element, String name) {
        if (element == null) return null;
        NodeList list = element.getChildNodes();
        for (int i = 0; i < list.getLength(); i++) {
            Node n = list.item(i);
            if (n.getNodeType() != Node.ELEMENT_NODE) continue;
            if (local(n).equals(name)) return (Element) n;
            Element deeper = desc((Element) n, name);
            if (deeper != null) return deeper;
        }
        return null;
    }

    private static List<Element> descs(Element element, String name) {
        List<Element> out = new ArrayList<>();
        gather(element, name, out);
        return out;
    }

    private static void gather(Element element, String name, List<Element> out) {
        if (element == null) return;
        NodeList list = element.getChildNodes();
        for (int i = 0; i < list.getLength(); i++) {
            Node n = list.item(i);
            if (n.getNodeType() != Node.ELEMENT_NODE) continue;
            if (local(n).equals(name)) out.add((Element) n);
            gather((Element) n, name, out);
        }
    }
}
