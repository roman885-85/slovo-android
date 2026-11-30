package ua.church.slovo.android;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.Region;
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
import android.text.style.LineHeightSpan;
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
/// Переходи між слайдами, анімацію об'єктів, вставлені звук і відео читає
/// `PptxFx`, а веде показ у залі `PresentationPlayer`; тут — розбір слайда й
/// малювання (з урахуванням стану анімації: `render`).
///
/// Таблиці, діаграми й SmartArt (`p:graphicFrame`) розкладає на звичайні фігури `PptxGraphics` (діаграми —
/// `PptxCharts`), як і в «Слові» для Mac і Windows.
///
/// Чого немає — сказано чесно, як і в «Слові»: текстур і справжнього об'єму (3D-модель малюється запасним
/// знімком із mc:Fallback), зміни кольору в анімації й інтерактивних послідовностей.
///
/// Одиниця довжини в OOXML — EMU: 914 400 на дюйм, 12 700 на пункт.
final class Pptx extends Deck {

    static final int FILL_NONE = 0, FILL_SOLID = 1, FILL_PICTURE = 2, FILL_GRADIENT = 3;
    static final int RECT = 0, ROUND = 1, ELLIPSE = 2, LINE = 3;
    /// Свій многокутник із `Shape.points`: стрілки SmartArt, частки круга діаграми, ламані рядів і ліній.
    static final int POLYGON = 4;

    static final class Fill {
        int kind = FILL_NONE;
        int color;
        String part;
        int[] colors;
        float[] stops;
        /// Прямий перехід: кут у градусах; колами — `radial`.
        float angle;
        boolean radial;
    }

    static final class Shadow {
        float dx, dy, blur;   // у частках висоти полотна
        int color;
    }

    static final class Run {
        String text = "";
        float size = 18;
        boolean bold, italic, underline;
        int color = 0xFF000000;
        String font;
    }

    static final class Para {
        final List<Run> runs = new ArrayList<>();
        String align = "left";
        String bullet;
        Integer bulletColor;
        float marginLeft, firstIndent;   // пункти
        float lineSpacing = 1f;
    }

    static final class Shape {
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
        /// Номер фігури (`cNvPr id`) — на нього посилається анімація; ім'я — для morph (`!!…`).
        int id;
        String name = "";
        /// Номери груп, у яких фігура стоїть (від зовнішньої до внутрішньої): ефект на групу діє й на неї.
        List<Integer> ancestry = Collections.emptyList();
        /// Прикраса зі зразка чи розмітки: її номери з номерами слайда не пов'язані.
        boolean decoration;
        /// Вставлений звук чи ролик.
        Embed media;
        /// Поля тексту в частках ширини (ліве, праве) і висоти (верхнє, нижнє) полотна: {ліве, верхнє, праве, нижнє}.
        /// `null` — звичайні поля напису. Клітинки таблиць і блоки SmartArt мають свої.
        float[] insets;
        /// Вершини `POLYGON` у частках рамки (0…1): x0, y0, x1, y1, …
        float[] points;
        /// Замкнена ламана: частка круга — так, лінія ряду діаграми — ні (вона лише обводиться).
        boolean closed = true;
        /// Готовий напис для розміру кадру: у анімації слайд малюється тридцять разів на секунду.
        StaticLayout laid;
        int laidW, laidH, laidBox;

        /// Копія для кадру morph: рамка, поворот й обрізка в неї змінюються, тож готовий напис не спільний.
        Shape copy() {
            Shape c = new Shape();
            c.frame = new RectF(frame);
            c.fill = fill;
            c.strokeColor = strokeColor;
            c.strokeWidth = strokeWidth;
            c.outline = outline;
            c.paragraphs = paragraphs;
            c.rotation = rotation;
            c.flipH = flipH;
            c.flipV = flipV;
            c.cropL = cropL;
            c.cropT = cropT;
            c.cropR = cropR;
            c.cropB = cropB;
            c.anchor = anchor;
            c.fontScale = fontScale;
            c.shrinks = shrinks;
            c.video = video;
            c.shadow = shadow;
            c.textShadow = textShadow;
            c.id = id;
            c.name = name;
            c.ancestry = ancestry;
            c.decoration = decoration;
            c.media = media;
            c.insets = insets;
            c.points = points;
            c.closed = closed;
            return c;
        }
    }

    /// Вставлений звук чи ролик: де лежать дані й як грати.
    static final class Embed {
        boolean video;
        /// Ім'я частини архіву з даними (`ppt/media/media1.mp4`); `null` — зовнішнє посилання.
        String part;
        /// Зовнішній файл чи адреса (`TargetMode="External"`), якщо даних у файлі немає.
        String link;
        /// Обрізка в секундах (`p14:trim`); кінець менший за нуль — до кінця доріжки.
        double trimStart, trimEnd = -1;
        double fadeIn, fadeOut;
    }

    static final class SlideData {
        Fill background = new Fill();
        final List<Shape> shapes = new ArrayList<>();
        /// Як слайд змінює попередній (`<p:transition>`) і що відбувається всередині (`<p:timing>`).
        PptxFx.Transition transition = new PptxFx.Transition();
        PptxFx.Timeline timeline = new PptxFx.Timeline();
        Map<Integer, double[]> frames;
    }

    /// Частина архіву з розібраним XML і її зв'язками.
    static final class Part {
        Element root;
        Map<String, String> relations;
        String name;
    }

    private final ZipFile zip;
    private final Map<String, ZipEntry> entries = new HashMap<>();
    private final List<String> slideParts = new ArrayList<>();
    private final Map<Integer, SlideData> slides = new HashMap<>();
    double canvasW = 9_144_000, canvasH = 6_858_000;
    final Map<String, Integer> theme = new HashMap<>();
    String majorFont, minorFont;
    private Element defaultTextStyle;
    private final List<Element> themeBackgrounds = new ArrayList<>();
    private Map<String, String> themeRelations = new HashMap<>();
    private String themePart = "";
    /// Розкодовані картинки слайдів. Менше, ніж картинок на двох сусідніх слайдах, бути не може: morph і план кроку
    /// малюють обидва слайди, і при 40 МБ п'ять фото по 2048 точок (по 10–15 МБ) розкодовувались наново щокадру — кадр
    /// перетікання займав секунди («Bold Text…», 29.11). Тепер чверть пам'яті програми, від 40 до 160 МБ.
    private final LruCache<String, Bitmap> pictures = new LruCache<String, Bitmap>(
        (int) Math.max(40L << 20, Math.min(160L << 20, Runtime.getRuntime().maxMemory() / 4))) {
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
        registerEmbeddedFonts(presentation, relations);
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
        // Правила показу з файла: по колу, час слайдів, кіоск (`ppt/presProps.xml`) і сховані слайди (`show="0"`).
        String props = null;
        for (String name : entries.keySet()) if (name.equalsIgnoreCase("ppt/presProps.xml")) props = name;
        show = PptxFx.readShow(props == null ? null : xml(props));
        hiddenSlides = new boolean[slideParts.size()];
        for (int i = 0; i < hiddenSlides.length; i++) hiddenSlides[i] = readHidden(slideParts.get(i));
    }

    /// Правила показу з файла (`p:showPr`).
    final PptxFx.Show show;
    private final boolean[] hiddenSlides;

    /// Схований слайд (`<p:sld show="0">`): PowerPoint у показі його минає, а відкрити можна лише вибравши.
    boolean hidden(int index) { return index >= 0 && index < hiddenSlides.length && hiddenSlides[index]; }

    /// Наступний слайд показу після `index` (схований минаємо; після останнього — перший, якщо `loop`); −1 — далі нічого.
    int nextShown(int index, boolean loop) { return PptxFx.nextShown(hiddenSlides, index, loop); }

    /// Попередній показаний слайд перед `index`; −1 — це перший.
    int previousShown(int index) { return PptxFx.previousShown(hiddenSlides, index); }

    /// Чи слайд схований — з першого тега частини (увесь слайд для цього розбирати не треба).
    private boolean readHidden(String part) {
        ZipEntry entry = entries.get(part);
        if (entry == null) return false;
        try (InputStream in = zip.getInputStream(entry)) {
            org.xmlpull.v1.XmlPullParser parser = android.util.Xml.newPullParser();
            parser.setInput(in, null);
            int event = parser.getEventType();
            while (event != org.xmlpull.v1.XmlPullParser.START_TAG && event != org.xmlpull.v1.XmlPullParser.END_DOCUMENT) event = parser.next();
            if (event != org.xmlpull.v1.XmlPullParser.START_TAG) return false;
            for (int i = 0; i < parser.getAttributeCount(); i++) {
                String name = parser.getAttributeName(i);
                if ((name.equals("show") || name.endsWith(":show")) && "0".equals(parser.getAttributeValue(i))) return true;
            }
        } catch (Exception ignored) {
        }
        return false;
    }

    @Override
    int count() { return slideParts.size(); }

    @Override
    void close() {
        try { zip.close(); } catch (Exception ignored) { }
    }

    // MARK: Малювання

    /// Одна фігура з її станом анімації — що і як малювати (`null` — без змін).
    static final class Layer {
        final Shape shape;
        final PptxFx.ShapeState state;

        Layer(Shape shape, PptxFx.ShapeState state) {
            this.shape = shape;
            this.state = state;
        }
    }

    /// Слайд за номером (розібраний один раз).
    synchronized SlideData slideData(int index) {
        if (index < 0 || index >= slideParts.size()) return null;
        SlideData slide = slides.get(index);
        if (slide == null) {
            slide = readSlide(slideParts.get(index));
            slides.put(index, slide);
        }
        return slide;
    }

    /// Розмір кадру: довша сторона — `maxSide` точок.
    int[] size(int maxSide) {
        float k = (float) (maxSide / Math.max(canvasW, canvasH));
        return new int[] {Math.max(2, Math.round((float) canvasW * k)), Math.max(2, Math.round((float) canvasH * k))};
    }

    @Override
    synchronized Bitmap page(int index, int maxSide) { return render(index, maxSide, null, null, null); }

    /// Слайд у картинку. `state` — стан анімації (`PptxFx.state`); без нього слайд малюється весь, як у мініатюрі.
    /// `overlays` — кадри роликів за номером фігури: вони лягають замість афіші. `into` — готова картинка того
    /// ж розміру, щоб не виділяти пам'ять на кожен кадр.
    synchronized Bitmap render(int index, int maxSide, PptxFx.Playback state, Map<Integer, Bitmap> overlays, Bitmap into) {
        SlideData slide = slideData(index);
        if (slide == null) return null;
        int[] size = size(maxSide);
        int w = size[0], h = size[1];
        Bitmap bitmap = into != null && into.getWidth() == w && into.getHeight() == h && into.isMutable() ? into : Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        compose(new Canvas(bitmap), w, h, Collections.singletonList(slide.background), new float[] {1f}, layers(slide, state), overlays);
        return bitmap;
    }

    /// Шари слайда для малювання: у кожного — його стан. Прикраси зразка й розмітки анімація не чіпає.
    static List<Layer> layers(SlideData slide, PptxFx.Playback state) {
        List<Layer> layers = new ArrayList<>();
        java.util.Set<Integer> hidden = slide.timeline.hiddenMedia();
        for (Shape shape : slide.shapes) {
            PptxFx.ShapeState own = null;
            if (state != null && !shape.decoration) {
                own = PptxFx.combined(state, shape.id, shape.ancestry);
                // Значок звуку, схований під час показу (`display="0"`), малюється лише в мініатюрі.
                if (hidden.contains(shape.id)) own.visible = false;
            }
            layers.add(new Layer(shape, own));
        }
        return layers;
    }

    /// Складає кадр: фони (кілька — при перетіканні), потім шари по черзі.
    void compose(Canvas c, int w, int h, List<Fill> backgrounds, float[] alphas, List<Layer> layers, Map<Integer, Bitmap> overlays) {
        c.drawColor(Color.WHITE);
        drawAlpha = 1f;
        RectF whole = new RectF(0, 0, w, h);
        for (int i = 0; i < backgrounds.size(); i++) {
            float alpha = alphas[i];
            if (alpha >= 0.999f) {
                fill(c, backgrounds.get(i), whole, RECT, h, null);
            } else if (alpha > 0.001f) {
                int mark = c.saveLayerAlpha(whole, Math.round(255 * alpha));
                fill(c, backgrounds.get(i), whole, RECT, h, null);
                c.restoreToCount(mark);
            }
        }
        for (Layer layer : layers) {
            // Одна фігура, що не намалювалась, не губить решту слайда.
            int mark = c.save();
            try {
                drawLayer(c, layer, w, h, overlays);
            } catch (Throwable ignored) {
            } finally {
                c.restoreToCount(mark);
            }
        }
    }

    /// `compose` під замком документа (малювання ділить поле прозорості й готові написи).
    synchronized void composeLocked(Canvas c, int w, int h, List<Fill> backgrounds, float[] alphas, List<Layer> layers, Map<Integer, Bitmap> overlays) {
        compose(c, w, h, backgrounds, alphas, layers, overlays);
    }

    /// Лише фігури — на полотно, що вже має своє тло (картинка однієї фігури, шар плану кроку, шматок кадру). `w`, `h` —
    /// розмір усього кадру слайда: полотно може бути зсунуте (`translate`) на місце фігури.
    synchronized void drawLayers(Canvas c, int w, int h, List<Layer> layers, Map<Integer, Bitmap> overlays) {
        drawAlpha = 1f;
        for (Layer layer : layers) {
            int mark = c.save();
            try {
                drawLayer(c, layer, w, h, overlays);
            } catch (Throwable ignored) {
            } finally {
                c.restoreToCount(mark);
            }
        }
    }

    @SuppressWarnings("deprecation")
    private void drawLayer(Canvas c, Layer layer, int w, int h, Map<Integer, Bitmap> overlays) {
        Shape shape = layer.shape;
        PptxFx.ShapeState state = layer.state;
        Bitmap overlay = overlays == null || !shape.video ? null : overlays.get(shape.id);
        if (state == null || state.isIdentity()) {
            draw(c, shape, w, h, overlay, null);
            return;
        }
        if (!state.visible || state.opacity <= 0.001 || state.scaleX <= 0.0001 || state.scaleY <= 0.0001) return;
        RectF rect = new RectF(shape.frame.left * w, shape.frame.top * h, shape.frame.right * w, shape.frame.bottom * h);

        // Рух, масштаб і поворот анімації — навколо центру фігури.
        if (state.dx != 0 || state.dy != 0 || state.scaleX != 1 || state.scaleY != 1 || state.rotation != 0) {
            c.translate((float) (state.dx * w), (float) (state.dy * h));
            if (state.rotation != 0) c.rotate((float) state.rotation, rect.centerX(), rect.centerY());
            if (state.scaleX != 1 || state.scaleY != 1) c.scale((float) state.scaleX, (float) state.scaleY, rect.centerX(), rect.centerY());
        }
        if (state.reveal != null) {
            RectF inner = new RectF(rect);
            inner.inset(-1, -1);
            Path region = PptxMasks.region(state.reveal, (float) state.revealProgress, inner);
            if (state.revealLeaving) c.clipPath(region, Region.Op.DIFFERENCE);
            else c.clipPath(region);
        }
        // Прозорість фігури. Окремий прозорий шар (щоб заливка й текст бліднули як одне ціле) коштує дорого — лише коли
        // він потрібен: у фігури є і тіло (заливка чи обведення), і текст, бо інакше нема чому просвічувати крізь текст.
        // Шар обмежено рамкою фігури з полем 10 % + 8 точок. В усіх інших випадках прозорість множиться на малюванні.
        boolean fading = state.opacity < 0.999;
        boolean body = shape.fill.kind != FILL_NONE || (shape.strokeColor != null && shape.strokeWidth > 0);
        boolean grouped = fading && body && !shape.paragraphs.isEmpty();
        if (grouped) {
            RectF bounds = new RectF(rect);
            bounds.inset(-(rect.width() * 0.10f + 8f), -(rect.height() * 0.10f + 8f));
            c.saveLayerAlpha(bounds, Math.round(255 * (float) state.opacity));
        }
        drawAlpha = fading && !grouped ? (float) state.opacity : 1f;
        try {
            draw(c, shape, w, h, overlay, state.paragraphs.isEmpty() ? null : state.paragraphs);
        } finally {
            drawAlpha = 1f;
        }
    }

    /// Прозорість, на яку множиться все, що малює поточна фігура (1 — без змін). Малювання йде під замком `render`/`compose`,
    /// тож поле спільне безпечно.
    private float drawAlpha = 1f;

    private int fade(int color) {
        if (drawAlpha >= 0.999f) return color;
        return Color.argb(Math.round(Color.alpha(color) * drawAlpha), Color.red(color), Color.green(color), Color.blue(color));
    }

    private void draw(Canvas c, Shape s, int w, int h, Bitmap overlay, Map<Integer, PptxFx.ParaState> paragraphStates) {
        RectF r = new RectF(s.frame.left * w, s.frame.top * h, s.frame.right * w, s.frame.bottom * h);
        c.save();
        if (s.rotation != 0) c.rotate(s.rotation, r.centerX(), r.centerY());
        if (s.flipH || s.flipV) c.scale(s.flipH ? -1 : 1, s.flipV ? -1 : 1, r.centerX(), r.centerY());
        if (overlay != null) {
            // Кадр ролика замість афіші — розтягнутий на рамку фігури.
            Paint p = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
            p.setAlpha(Math.round(255 * drawAlpha));
            c.drawBitmap(overlay, null, r, p);
        } else if (s.fill.kind == FILL_PICTURE) {
            Bitmap picture = picture(s.fill.part);
            if (picture != null) {
                Rect src = new Rect(Math.round(picture.getWidth() * s.cropL), Math.round(picture.getHeight() * s.cropT),
                    Math.round(picture.getWidth() * (1 - s.cropR)), Math.round(picture.getHeight() * (1 - s.cropB)));
                Paint p = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
                p.setAlpha(Math.round(255 * drawAlpha));
                if (s.shadow != null) {
                    Paint under = new Paint(Paint.ANTI_ALIAS_FLAG);
                    under.setColor(fade(s.shadow.color));
                    under.setShadowLayer(Math.max(1f, s.shadow.blur * h), s.shadow.dx * h, s.shadow.dy * h, fade(s.shadow.color));
                    c.drawRect(r, under);
                }
                if (src.width() > 0 && src.height() > 0) c.drawBitmap(picture, src, r, p);
            }
        } else {
            fill(c, s.fill, r, s.outline, h, s.shadow, s);
        }
        if (s.video && overlay == null && (s.fill.kind != FILL_PICTURE || picture(s.fill.part) == null)) videoPlate(c, r);
        if (s.strokeColor != null && s.strokeWidth > 0) {
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(Math.max(1f, s.strokeWidth * h));
            p.setColor(fade(s.strokeColor));
            if (s.outline == POLYGON) {
                p.setStrokeJoin(Paint.Join.ROUND);
                p.setStrokeCap(Paint.Cap.ROUND);
            }
            outline(c, r, s.outline, s, p);
        }
        if (s.flipH || s.flipV) c.scale(s.flipH ? -1 : 1, s.flipV ? -1 : 1, r.centerX(), r.centerY());   // текст не віддзеркалюється
        text(c, s, r, w, h, paragraphStates);
        c.restore();
    }

    /// Ролик без афіші: темна плашка й знак «грати» посередині.
    private void videoPlate(Canvas c, RectF r) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(fade(0xFF1B1B1B));
        c.drawRect(r, p);
        float size = Math.min(r.width(), r.height()) * 0.28f, cx = r.centerX(), cy = r.centerY();
        Path triangle = new Path();
        triangle.moveTo(cx - size * 0.35f, cy - size * 0.5f);
        triangle.lineTo(cx - size * 0.35f, cy + size * 0.5f);
        triangle.lineTo(cx + size * 0.55f, cy);
        triangle.close();
        p.setColor(fade(0xFFFFFFFF));
        c.drawPath(triangle, p);
    }

    private static void outline(Canvas c, RectF r, int outline, Paint p) { outline(c, r, outline, null, p); }

    /// Шлях многокутника: вершини в частках рамки. Незамкнена ламана лише обводиться (лінія ряду діаграми).
    private static Path polygon(RectF r, Shape s) {
        Path path = new Path();
        float[] pts = s.points;
        for (int i = 0; i + 1 < pts.length; i += 2) {
            float x = r.left + pts[i] * r.width(), y = r.top + pts[i + 1] * r.height();
            if (i == 0) path.moveTo(x, y); else path.lineTo(x, y);
        }
        if (s.closed) path.close();
        return path;
    }

    private static void outline(Canvas c, RectF r, int outline, Shape s, Paint p) {
        if (outline == POLYGON) {
            if (s != null && s.points != null && s.points.length >= 4) c.drawPath(polygon(r, s), p);
            return;
        }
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

    private void fill(Canvas c, Fill f, RectF r, int outline, int h, Shadow shadow) { fill(c, f, r, outline, h, shadow, null); }

    private void fill(Canvas c, Fill f, RectF r, int outline, int h, Shadow shadow, Shape s) {
        if (f.kind == FILL_NONE || outline == LINE) return;
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        if (shadow != null) p.setShadowLayer(Math.max(1f, shadow.blur * h), shadow.dx * h, shadow.dy * h, fade(shadow.color));
        if (f.kind != FILL_SOLID) p.setAlpha(Math.round(255 * drawAlpha));
        switch (f.kind) {
            case FILL_SOLID:
                p.setColor(fade(f.color));
                outline(c, r, outline, s, p);
                break;
            case FILL_GRADIENT:
                if (f.radial) {
                    p.setShader(new RadialGradient(r.centerX(), r.centerY(), Math.max(r.width(), r.height()) * 0.6f, f.colors, f.stops, Shader.TileMode.CLAMP));
                } else {
                    double a = Math.toRadians(f.angle);
                    float dx = (float) Math.cos(a) * r.width() / 2, dy = (float) Math.sin(a) * r.height() / 2;
                    p.setShader(new LinearGradient(r.centerX() - dx, r.centerY() - dy, r.centerX() + dx, r.centerY() + dy, f.colors, f.stops, Shader.TileMode.CLAMP));
                }
                outline(c, r, outline, s, p);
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

    /// Місце кожної фігури слайда за `cNvPr id`: {x, y, ширина, висота} у частках слайда; у груп — об'єднання дітей.
    /// Потрібне, щоб порахувати вирази анімації `#ppt_x`.
    Map<Integer, double[]> frames(SlideData slide) {
        if (slide.frames != null) return slide.frames;
        Map<Integer, double[]> frames = new HashMap<>();
        for (Shape shape : slide.shapes) {
            if (shape.decoration) continue;
            if (shape.id != 0) unite(frames, shape.id, shape.frame);
            for (int group : shape.ancestry) unite(frames, group, shape.frame);
        }
        slide.frames = frames;
        return frames;
    }

    private static void unite(Map<Integer, double[]> frames, int id, RectF frame) {
        double[] known = frames.get(id);
        if (known == null) {
            frames.put(id, new double[] {frame.left, frame.top, frame.width(), frame.height()});
            return;
        }
        double left = Math.min(known[0], frame.left), top = Math.min(known[1], frame.top);
        double right = Math.max(known[0] + known[2], frame.right), bottom = Math.max(known[1] + known[3], frame.bottom);
        frames.put(id, new double[] {left, top, right - left, bottom - top});
    }

    /// Дані вставленого звуку чи ролика: вийняти з архіву в теку `dir` (один раз) і віддати файл.
    File mediaFile(String part, File dir) {
        ZipEntry entry = entries.get(part);
        if (entry == null) return null;
        String base = part.substring(part.lastIndexOf('/') + 1);
        // Одне ім'я в різних файлах бути може («media1.mp3»): до нього — відбиток і розмір.
        File file = new File(dir, Long.toHexString(entry.getCrc()) + "-" + entry.getSize() + "-" + base);
        if (file.exists() && file.length() == entry.getSize()) return file;
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        File partial = new File(dir, file.getName() + ".part");
        try (InputStream in = zip.getInputStream(entry); java.io.FileOutputStream out = new java.io.FileOutputStream(partial)) {
            byte[] buffer = new byte[65536];
            int n;
            while ((n = in.read(buffer)) > 0) out.write(buffer, 0, n);
        } catch (Exception e) {
            //noinspection ResultOfMethodCallIgnored
            partial.delete();
            return null;
        }
        return partial.renameTo(file) ? file : null;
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
    private void text(Canvas c, Shape s, RectF r, int w, int h, Map<Integer, PptxFx.ParaState> states) {
        if (s.paragraphs.isEmpty()) return;
        // Внутрішні поля напису — близько відсотка полотна, як у «Слові»; свої (клітинка таблиці, блок SmartArt, підпис
        // діаграми) — {ліве, верхнє, праве, нижнє} у частках полотна.
        RectF box = s.insets != null && s.insets.length == 4
            ? new RectF(r.left + w * s.insets[0], r.top + h * s.insets[1], r.right - w * s.insets[2], r.bottom - h * s.insets[3])
            : new RectF(r.left + w * 0.006f, r.top + h * 0.006f, r.right - w * 0.006f, r.bottom - h * 0.006f);
        if (box.width() < 1 || box.height() < 1) return;
        // Готовий напис для цього розміру кадру: анімація малює слайд по тридцять разів на секунду, а розкладати текст
        // щоразу — це десятки мілісекунд. Лише коли абзаци не мають свого стану (прозорості по абзацах).
        StaticLayout layout = null;
        int boxWidth = Math.round(box.width());
        boolean plain = states == null && drawAlpha >= 0.999f;
        if (plain && s.laid != null && s.laidW == w && s.laidH == h && s.laidBox == boxWidth) layout = s.laid;
        if (layout == null) {
            float scale = s.fontScale;
            // Стискаємо лише тоді, коли так робить сам PowerPoint (normAutofit), і починаємо з його числа.
            for (int guard = 0; guard < 13; guard++) {
                layout = layout(s, boxWidth, h, scale, states);
                if (layout == null) return;
                if (!s.shrinks || layout.getHeight() <= box.height() || scale <= 0.3f) break;
                scale -= 0.08f;
            }
            if (plain) {
                s.laid = layout;
                s.laidW = w;
                s.laidH = h;
                s.laidBox = boxWidth;
            }
        }
        float visible = s.shrinks ? Math.min(layout.getHeight(), box.height()) : layout.getHeight();
        float top = "center".equals(s.anchor) ? box.centerY() - visible / 2 : "bottom".equals(s.anchor) ? box.bottom - visible : box.top;
        c.save();
        c.translate(box.left, top);
        layout.draw(c);
        c.restore();
    }

    /// Колір з урахуванням стану абзацу: абзац, якого ще не показав ефект, лишається на місці, але прозорий.
    private int tint(int color, Map<Integer, PptxFx.ParaState> states, int paragraph) {
        PptxFx.ParaState state = states == null ? null : states.get(paragraph);
        double factor = state == null ? 1 : state.visible ? state.opacity : 0;
        factor *= drawAlpha;
        if (factor >= 0.999) return color;
        return Color.argb(Math.round(Color.alpha(color) * (float) Math.max(0, factor)), Color.red(color), Color.green(color), Color.blue(color));
    }

    @SuppressWarnings("deprecation")
    private StaticLayout layout(Shape s, int width, int h, float scale, Map<Integer, PptxFx.ParaState> states) {
        float pointPx = (float) (h / (canvasH / 12700.0)) * scale;
        SpannableStringBuilder text = new SpannableStringBuilder();
        for (int i = 0; i < s.paragraphs.size(); i++) {
            Para para = s.paragraphs.get(i);
            int start = text.length();
            float first = para.runs.isEmpty() ? 18 : para.runs.get(0).size;
            if (para.bullet != null && !para.runs.isEmpty()) {
                text.append(para.bullet).append(' ');
                Run lead = para.runs.get(0);
                text.setSpan(new AbsoluteSizeSpan(Math.max(1, Math.round(lead.size * pointPx))), start, text.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                text.setSpan(new ForegroundColorSpan(tint(para.bulletColor != null ? para.bulletColor : lead.color, states, i)), start, text.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
            for (Run run : para.runs) {
                int from = text.length();
                text.append(run.text);
                int to = text.length();
                if (to == from) continue;
                text.setSpan(new AbsoluteSizeSpan(Math.max(1, Math.round(run.size * pointPx))), from, to, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                text.setSpan(new ForegroundColorSpan(tint(run.color, states, i)), from, to, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                if (run.underline) text.setSpan(new UnderlineSpan(), from, to, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                // Спершу шрифт, вбудований у саму презентацію (PptxEmbeddedFonts), — накреслення вже у файлі; лише
                // якщо його немає, — системне сімейство з потовщенням і нахилом Android.
                Typeface embedded = PptxEmbeddedFonts.resolve(run.font, run.bold, run.italic);
                if (embedded != null) {
                    text.setSpan(new PptxEmbeddedFonts.FaceSpan(embedded), from, to, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                } else {
                    int style = (run.bold ? Typeface.BOLD : 0) | (run.italic ? Typeface.ITALIC : 0);
                    if (style != 0) text.setSpan(new StyleSpan(style), from, to, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    Typeface face = typeface(run.font);
                    if (face == Typeface.SERIF) text.setSpan(new TypefaceSpan("serif"), from, to, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    else if (face == Typeface.MONOSPACE) text.setSpan(new TypefaceSpan("monospace"), from, to, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                }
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
            // Висота рядка, як у PowerPoint (і на Mac ef459f7, Windows): одинарний інтервал — 1,2 кегля, помножений на
            // інтервал абзацу. Метрики шрифту не беремо: у Anton вони дають 1,5 кегля. Кегль — найбільший у абзаці.
            float tallest = para.runs.isEmpty() ? 18 : 0;
            for (Run run : para.runs) tallest = Math.max(tallest, run.size);
            text.setSpan(new FixedLine(tallest * pointPx * 1.2f * para.lineSpacing), start, end, Spanned.SPAN_PARAGRAPH);
        }
        if (text.toString().trim().isEmpty()) return null;
        TextPaint paint = new TextPaint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
        paint.setColor(0xFF000000);
        paint.setTextSize(18 * pointPx);
        if (s.textShadow != null) paint.setShadowLayer(Math.max(1f, s.textShadow.blur * h), s.textShadow.dx * h, s.textShadow.dy * h, fade(s.textShadow.color));
        return new StaticLayout(text, paint, Math.max(1, width), Layout.Alignment.ALIGN_NORMAL, 1f, 0f, false);
    }

    /// Стала висота кожного рядка абзацу — як `minimumLineHeight` = `maximumLineHeight` у CoreText на Mac: рядок має
    /// рівно цю висоту, а знаки (висота над і під базовою лінією за шрифтом) стоять посередині — запас чи нестача
    /// ділиться навпіл зверху й знизу. Рядки цілі в пікселях, тож низ k-го рядка ставимо на округлене
    /// «початок абзацу + k × висота»: похибка не накопичується.
    static final class FixedLine implements LineHeightSpan {
        private final float height;

        FixedLine(float height) { this.height = height; }

        @Override
        public void chooseHeight(CharSequence text, int start, int end, int spanstartv, int v, Paint.FontMetricsInt fm) {
            if (height <= 0) return;
            int natural = fm.descent - fm.ascent;
            int index = Math.round((v - spanstartv) / height);
            int bottom = spanstartv + Math.round((index + 1) * height);
            int line = Math.max(1, bottom - v);
            int ascent = fm.ascent - Math.round((line - natural) / 2f);
            fm.ascent = ascent;
            fm.descent = ascent + line;
            fm.top = fm.ascent;
            fm.bottom = fm.descent;
        }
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
                if (tree != null) collect(tree, slide.shapes, source, null, null, null, true, Collections.<Integer>emptyList());
            }
        }
        Element tree = desc(self.root, "spTree");
        if (tree != null) collect(tree, slide.shapes, self, layout == null ? null : layout.root, master == null ? null : master.root, null, false, Collections.<Integer>emptyList());
        // Як слайд змінює попередній і що відбувається всередині: перехід, кроки анімації, звук і ролики.
        try {
            slide.transition = PptxFx.readTransition(self.root);
            slide.timeline = PptxFx.readTimeline(self.root);
        } catch (Throwable ignored) { }
        return slide;
    }

    /// Перерахунок місця фігури з координат групи в координати слайда.
    /// `rotation` — поворот групи в радіанах, за годинниковою стрілкою (як у PowerPoint), разом із поворотами груп,
    /// у яких вона лежить. Група повертається як ціле навколо свого центру: лінія з `rot="-5400000"` стає
    /// вертикальною, а не лежить поперек слайда (як на Mac і Windows).
    static final class Group {
        double childX, childY, childW, childH, placedX, placedY, placedW, placedH;
        double rotation;

        double[] apply(double x, double y, double w, double h) {
            double sx = childW > 0 ? placedW / childW : 1, sy = childH > 0 ? placedH / childH : 1;
            double[] unrotated = {placedX + (x - childX) * sx, placedY + (y - childY) * sy, w * sx, h * sy};
            if (rotation == 0) return unrotated;
            // Y іде вниз, тож додатний кут повертає за годинниковою стрілкою на екрані.
            double pivotX = placedX + placedW / 2, pivotY = placedY + placedH / 2;
            double dx = unrotated[0] + unrotated[2] / 2 - pivotX, dy = unrotated[1] + unrotated[3] / 2 - pivotY;
            double cosine = Math.cos(rotation), sine = Math.sin(rotation);
            double centreX = pivotX + dx * cosine - dy * sine, centreY = pivotY + dx * sine + dy * cosine;
            return new double[] {centreX - unrotated[2] / 2, centreY - unrotated[3] / 2, unrotated[2], unrotated[3]};
        }
    }

    private void collect(Element tree, List<Shape> shapes, Part part, Element layout, Element master, Group group, boolean decorationsOnly, List<Integer> groups) {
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
                shape.id = shapeId(element);
                shape.name = attr(named, "name") == null ? "" : attr(named, "name");
                shape.ancestry = groups;
                shape.decoration = decorationsOnly;
                if (group != null) {
                    double[] moved = group.apply(shape.frame.left * canvasW, shape.frame.top * canvasH, shape.frame.width() * canvasW, shape.frame.height() * canvasH);
                    shape.frame = new RectF((float) (moved[0] / canvasW), (float) (moved[1] / canvasH),
                        (float) ((moved[0] + moved[2]) / canvasW), (float) ((moved[1] + moved[3]) / canvasH));
                    // Група повернута — повертається і фігура всередині (градуси, як у її власному `rot`).
                    shape.rotation += (float) Math.toDegrees(group.rotation);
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
                    // Поворот самої групи (`grpSpPr/xfrm@rot`, у 60 000-х градуса) додається до поворотів батьківських.
                    inner.rotation = (group == null ? 0 : group.rotation) + Math.toRadians(number(attr(xfrm, "rot"), 0) / 60_000);
                }
                List<Integer> inside = groups;
                int groupId = shapeId(element);
                if (groupId != 0) {
                    inside = new ArrayList<>(groups);
                    inside.add(groupId);
                }
                collect(element, shapes, part, layout, master, inner, decorationsOnly, inside);
            } else if (local.equals("graphicFrame")) {
                // Таблиця (`a:tbl`), діаграма (`c:chart`), SmartArt (`dgm:relIds`): розкладаємо на звичайні фігури —
                // прямокутники, лінії, многокутники й текст, — далі їх малює той самий код, що й решту слайда (PptxGraphics).
                // Інше (вставлений об'єкт OLE) — запасна картинка всередині.
                List<Shape> built = null;
                try {
                    built = PptxGraphics.graphicFrame(this, element, part, group, groups, decorationsOnly);
                } catch (Throwable ignored) { }
                if (built != null && !built.isEmpty()) shapes.addAll(built);
                else {
                    Element data = desc(element, "graphicData");
                    if (data != null) collect(data, shapes, part, layout, master, group, decorationsOnly, groups);
                }
            } else if (local.equals("oleObj")) {
                // Запасна картинка вставленого об'єкта (`p:oleObj/p:pic`) — усередині graphicFrame.
                collect(element, shapes, part, layout, master, group, decorationsOnly, groups);
            } else if (local.equals("AlternateContent")) {
                // PowerPoint кладе в mc:AlternateContent усе, чого не знають старіші читачі: 3D-моделі, ролики й звук із ефектами,
                // morph, масштаб слайда. До кожного такого вибору є запасний варіант (mc:Fallback) — зазвичай картинка-знімок,
                // — без нього береться mc:Choice. Раніше такі слайди виходили порожніми.
                int before = shapes.size();
                Element fallback = child(element, "Fallback");
                if (fallback != null) collect(fallback, shapes, part, layout, master, group, decorationsOnly, groups);
                if (shapes.size() == before) {
                    for (Element choice : children(element, "Choice")) {
                        collect(choice, shapes, part, layout, master, group, decorationsOnly, groups);
                        if (shapes.size() > before) break;
                    }
                }
            }
        }
    }

    /// Номер фігури: `p:nvSpPr/p:cNvPr`, `p:nvPicPr/p:cNvPr`, `p:nvGrpSpPr/p:cNvPr`.
    static int shapeId(Element element) {
        Element named = desc(element, "cNvPr");
        return (int) number(attr(named, "id"), 0);
    }

    /// Звук чи ролик, вставлений у фігуру: `a:audioFile`/`a:videoFile` (посилання) і `p14:media` (дані в архіві).
    private static Embed embed(Element element, Part part) {
        Element nvPr = null;
        for (Element child : children(element, null)) {
            if (local(child).startsWith("nv")) {
                nvPr = child(child, "nvPr");
                if (nvPr != null) break;
            }
        }
        if (nvPr == null) return null;
        Boolean video = null;
        String linked = null;
        for (Element child : children(nvPr, null)) {
            switch (local(child)) {
                case "videoFile": case "quickTimeFile":
                    video = true;
                    linked = PptxFx.attrLocal(child, "link");
                    break;
                case "audioFile": case "wavAudioFile":
                    video = false;
                    linked = PptxFx.attrLocal(child, "link") != null ? PptxFx.attrLocal(child, "link") : PptxFx.attrLocal(child, "embed");
                    break;
                default:
                    break;
            }
        }
        if (video == null) return null;
        Embed result = new Embed();
        result.video = video;
        Element extra = desc(nvPr, "media");
        if (extra != null) {
            String embedded = PptxFx.attrLocal(extra, "embed");
            if (embedded != null && part.relations.get(embedded) != null) result.part = resolve(part.relations.get(embedded), part.name);
            Element trim = child(extra, "trim");
            if (trim != null) {
                result.trimStart = number(attr(trim, "st"), 0) / 1000;
                result.trimEnd = attr(trim, "end") == null ? -1 : number(attr(trim, "end"), 0) / 1000;
            }
            Element fade = child(extra, "fade");
            if (fade != null) {
                result.fadeIn = number(attr(fade, "in"), 0) / 1000;
                result.fadeOut = number(attr(fade, "out"), 0) / 1000;
            }
        }
        if (result.part == null && linked != null && part.relations.get(linked) != null) {
            String target = part.relations.get(linked);
            if (target.contains("://")) result.link = target;
            else result.part = resolve(target, part.name);
        }
        return result;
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
        s.media = embed(element, part);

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
        // Поля тексту з `bodyPr` (lIns, tIns, rIns, bIns), а коли їх нема на слайді — з розмітки чи зразка, далі за
        // умовчанням PowerPoint: 0,1 дюйма збоку, 0,05 дюйма зверху й знизу (як на Mac ef459f7 і Windows). Раніше всім
        // текстовим фігурам ставилося 0,6 % полотна з кожного боку, і текст сидів нижче, ніж у PowerPoint.
        s.insets = new float[] {
            (float) (inset(body, wanted, layout, master, "lIns", 91440) / canvasW),
            (float) (inset(body, wanted, layout, master, "tIns", 45720) / canvasH),
            (float) (inset(body, wanted, layout, master, "rIns", 91440) / canvasW),
            (float) (inset(body, wanted, layout, master, "bIns", 45720) / canvasH)};
        Element autofit = body == null ? null : child(body, "normAutofit");
        s.shrinks = autofit != null;
        s.fontScale = (float) Math.max(0.1, Math.min(1, number(attr(autofit, "fontScale"), 100000) / 100000.0));

        Element effects = properties == null ? null : child(properties, "effectLst");
        if (effects != null) s.shadow = shadow(effects);
        Element textBody = child(element, "txBody");
        Element textEffects = textBody == null ? null : desc(textBody, "effectLst");
        if (textEffects != null) s.textShadow = shadow(textEffects);
        s.paragraphs = paragraphs(element, layout, master);
        // Власний контур (`custGeom`): трапеції, стрілки, шеврони в експортах Google Slides і Canva (як на Mac 8f41d9b і
        // Windows). Без нього такі фігури ставали прямокутниками.
        Object[] custom = customPoints(element);
        if (custom != null) {
            s.outline = POLYGON;
            s.points = (float[]) custom[0];
            s.closed = (Boolean) custom[1];
        }
        return s;
    }

    /// Вершини першого контуру (`custGeom/pathLst/path`) у частках рамки ({x0, y0, x1, y1, …}) і чи замкнений він —
    /// рядок у рядок як `customPoints` на Mac. Криві Безьє розбиваємо на 8 відрізків, дуги пропускаємо; другий і далі
    /// контури не беремо (один многокутник не вміє дірок). null — контуру немає.
    static Object[] customPoints(Element element) {
        Element geometry = desc(element, "custGeom");
        Element path = geometry == null ? null : desc(geometry, "path");
        if (path == null) return null;
        double width = number(attr(path, "w"), 0), height = number(attr(path, "h"), 0);
        if (!(width > 0) || !(height > 0)) return null;
        List<double[]> outline = new ArrayList<>();
        boolean closed = false, started = false;
        for (Element command : children(path, null)) {
            String kind = local(command);
            List<double[]> control = new ArrayList<>();
            for (Element pt : children(command, "pt")) {
                String x = attr(pt, "x"), y = attr(pt, "y");
                if (x == null || y == null) continue;
                double px = number(x, Double.NaN), py = number(y, Double.NaN);
                if (Double.isNaN(px) || Double.isNaN(py)) continue;
                control.add(new double[] {px / width, py / height});
            }
            if (kind.equals("moveTo")) {
                // Другий контур не малюємо: один многокутник не вміє дірок.
                if (started) return outline.size() > 1 ? polygon(outline, closed) : null;
                started = true;
                outline.addAll(control);
            } else if (kind.equals("lnTo")) {
                outline.addAll(control);
            } else if (kind.equals("cubicBezTo") || kind.equals("quadBezTo")) {
                // Опорні точки: 3 для кубічної, 2 для квадратичної. Кінцева точка — остання.
                if (outline.isEmpty() || control.size() < 2) continue;
                double[] start = outline.get(outline.size() - 1), end = control.get(control.size() - 1);
                double[] c1 = control.get(0), c2 = control.size() >= 3 ? control.get(1) : control.get(0);
                int steps = 8;
                for (int step = 1; step <= steps; step++) {
                    double t = (double) step / steps, u = 1 - t;
                    double x, y;
                    if (control.size() >= 3) {
                        x = u * u * u * start[0] + 3 * u * u * t * c1[0] + 3 * u * t * t * c2[0] + t * t * t * end[0];
                        y = u * u * u * start[1] + 3 * u * u * t * c1[1] + 3 * u * t * t * c2[1] + t * t * t * end[1];
                    } else {
                        x = u * u * start[0] + 2 * u * t * c1[0] + t * t * end[0];
                        y = u * u * start[1] + 2 * u * t * c1[1] + t * t * end[1];
                    }
                    outline.add(new double[] {x, y});
                }
            } else if (kind.equals("close")) {
                closed = true;
            }
            // Дуги (`arcTo`) не малюємо — фігуру лишаємо як є.
        }
        return outline.size() > 1 ? polygon(outline, closed) : null;
    }

    private static Object[] polygon(List<double[]> outline, boolean closed) {
        float[] points = new float[outline.size() * 2];
        for (int i = 0; i < outline.size(); i++) {
            points[i * 2] = (float) outline.get(i)[0];
            points[i * 2 + 1] = (float) outline.get(i)[1];
        }
        return new Object[] {points, closed};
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

    /// Властивості тексту, що йдуть «знизу»: стиль таблиці (`tcTxStyle`) і посилання на шрифт блока SmartArt
    /// (`dsp:style/fontRef`). Власні властивості шматка сильніші, стилі презентації за умовчанням — слабші.
    static final class TextBase {
        Integer color;
        boolean bold, italic;
    }

    private List<Para> paragraphs(Element element, Element layout, Element master) { return paragraphs(element, layout, master, null); }

    List<Para> paragraphs(Element element, Element layout, Element master, TextBase base) {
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
                String bold = attr(style, "b"), italic = attr(style, "i");
                if (bold == null) bold = base != null && base.bold ? "1" : own(null, defaults, "b");
                if (italic == null) italic = base != null && base.italic ? "1" : own(null, defaults, "i");
                r.bold = "1".equals(bold);
                r.italic = "1".equals(italic);
                String underline = own(style, defaults, "u");
                r.underline = underline != null && !underline.equals("none");
                Integer color = style == null ? null : directColor(style, null);
                if (color == null && base != null) color = base.color;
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

    /// Поле тексту `name` (EMU): своє в `bodyPr`, інакше того самого заповнювача в розмітці чи зразку, інакше `fallback`.
    private static double inset(Element body, String[] wanted, Element layout, Element master, String name, double fallback) {
        String own = attr(body, name);
        if (own != null) return number(own, fallback);
        if (wanted != null) {
            for (Element root : new Element[] {layout, master}) {
                Element twin = root == null ? null : placeholderElement(wanted, root);
                String found = attr(twin == null ? null : desc(twin, "bodyPr"), name);
                if (found != null) return number(found, fallback);
            }
        }
        return fallback;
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

    static double[] frame(Element element) {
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

    Fill gradient(Element fill, Integer phClr) {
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

    Integer directColor(Element element, Integer phClr) {
        Element solid = child(element, "solidFill");
        return solid == null ? null : colorOf(solid, phClr);
    }

    /// Колір із вузла, де лежить `srgbClr` чи `schemeClr`, з його поправками (світліше, темніше, прозорість).
    Integer colorOf(Element holder, Integer phClr) {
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

    static Integer defaultScheme(String name) {
        switch (name) {
            case "bg1": case "lt1": case "background1": return 0xFFFFFFFF;
            case "tx1": case "dk1": case "text1": return 0xFF000000;
            case "bg2": case "lt2": return 0xFFEDEDED;
            case "tx2": case "dk2": return 0xFF292929;
            default: return null;
        }
    }

    static Integer hex(String value) {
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
    static int transformed(int color, Element element) {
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
                case "lumMod": case "lumOff": case "satMod": case "satOff": case "hueOff": {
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
                    if (local(node).equals("satOff")) s = Math.min(1, Math.max(0, s + v));
                    if (local(node).equals("hueOff")) {
                        // Зсув відтінку — у 60 000-х градуса; у SmartArt «різнобарвний» ряд кольорів зроблено саме ним.
                        h += number(attr(node, "val"), 0) / 21_600_000.0;
                        h -= Math.floor(h);
                    }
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

    Element xml(String name) {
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

    /// Шрифти, вбудовані в саму презентацію (`ppt/fonts/*.fntdata`, EOT зі стисненням MTX), — як у PowerPoint, на Mac
    /// (EmbeddedFonts.swift) і Windows: кожне накреслення з `embeddedFontLst` розпаковує `EotDecoder`, і шрифт стає
    /// доступним за ім'ям сімейства (`PptxEmbeddedFonts.add`). Не розпакувалося — без нього, слайд усе одно покажеться.
    private void registerEmbeddedFonts(Element presentation, Map<String, String> relations) {
        for (Element entry : descs(presentation, "embeddedFont")) {
            String family = attr(child(entry, "font"), "typeface");
            if (family == null || family.isEmpty()) continue;
            for (Element holder : children(entry, null)) {
                String slot = local(holder);
                if (!slot.equals("regular") && !slot.equals("bold") && !slot.equals("italic") && !slot.equals("boldItalic")) continue;
                String rel = attrEnding(holder, ":id");
                String target = rel == null ? null : relations.get(rel);
                ZipEntry part = target == null ? null : entries.get(resolve(target, "ppt/presentation.xml"));
                if (part == null) continue;
                try (InputStream in = zip.getInputStream(part)) {
                    byte[] ttf = EotDecoder.toTtf(ModuleReaders.readAll(in));
                    if (ttf != null) PptxEmbeddedFonts.add(family, ttf);
                } catch (Throwable ignored) {
                    // Пошкоджена частина архіву — без цього шрифту.
                }
            }
        }
    }

    Map<String, String> relations(String part) {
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

    static String resolve(String target, String part) {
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

    static double number(String value, double fallback) {
        if (value == null) return fallback;
        try {
            return Double.parseDouble(value.trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    static String local(Node node) {
        String name = node.getNodeName();
        int colon = name.indexOf(':');
        return colon >= 0 ? name.substring(colon + 1) : name;
    }

    static String attr(Element element, String name) {
        return element == null || !element.hasAttribute(name) ? null : element.getAttribute(name);
    }

    /// Атрибут з простором назв («r:embed», «r:id») — за закінченням імені.
    static String attrEnding(Element element, String ending) {
        NamedNodeMap all = element.getAttributes();
        for (int i = 0; i < all.getLength(); i++) {
            Node a = all.item(i);
            if (a.getNodeName().endsWith(ending)) return a.getNodeValue();
        }
        return null;
    }

    /// Прямі нащадки з такою назвою (без простору назв); `null` — усі елементи.
    static List<Element> children(Element element, String name) {
        List<Element> out = new ArrayList<>();
        if (element == null) return out;
        NodeList list = element.getChildNodes();
        for (int i = 0; i < list.getLength(); i++) {
            Node n = list.item(i);
            if (n.getNodeType() == Node.ELEMENT_NODE && (name == null || local(n).equals(name))) out.add((Element) n);
        }
        return out;
    }

    static Element child(Element element, String name) {
        if (element == null) return null;
        NodeList list = element.getChildNodes();
        for (int i = 0; i < list.getLength(); i++) {
            Node n = list.item(i);
            if (n.getNodeType() == Node.ELEMENT_NODE && local(n).equals(name)) return (Element) n;
        }
        return null;
    }

    static Element path(Element element, String... names) {
        Element at = element;
        for (String name : names) {
            at = child(at, name);
            if (at == null) return null;
        }
        return at;
    }

    /// Перший нащадок будь-якої глибини з такою назвою, у порядку документа.
    static Element desc(Element element, String name) {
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

    static List<Element> descs(Element element, String name) {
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
