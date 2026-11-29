package ua.church.slovo.android;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Region;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/// Швидкі кадри анімації й morph: слайд не перемальовується цілком тридцять разів на секунду.
///
/// Перенесено зі «Слова» для Mac (PPTXCompositor.swift, 29.11.2026). Раніше кожен кадр кроку анімації чи перетікання
/// малював увесь слайд наново — фон, картинки з тінями, весь текст; на слабкому пристрої кадр не встигав, і програвач
/// зменшував кадри до 1280 і 960. Тепер те, що в цьому кроці не рухається, малюється один раз (шари «до» і «після»
/// рухомих фігур), а кожна рухома фігура — один раз у свою картинку, обрізану за непрозорими пікселями. Кадр лише
/// складає готові картинки з рухом, масштабом, поворотом, маскою й прозорістю анімації. Кінцевий нерухомий кадр і далі
/// малює `Pptx.render` — точно, як мініатюра.
///
/// Складає процесор (Canvas Android, растр Skia): на Mac CoreGraphics для цього був заповільний (25–40 мс на картинку
/// на весь кадр), тож там складає відеокарта; тут заміри (журнал, 29.11) показали, що кадр плану коротший за 15 мс і
/// без неї.
final class PptxPlan {

    private PptxPlan() { }

    /// Фігура, намальована один раз у свою картинку, і де ця картинка лежить на кадрі (точки, цілі).
    static final class Sprite {
        final Bitmap image;
        final int left, top;

        Sprite(Bitmap image, int left, int top) {
            this.image = image;
            this.left = left;
            this.top = top;
        }

        RectF bounds() { return new RectF(left, top, left + image.getWidth(), top + image.getHeight()); }
    }

    static RectF pixelRect(Pptx.Shape s, int w, int h) {
        return new RectF(s.frame.left * w, s.frame.top * h, s.frame.right * w, s.frame.bottom * h);
    }

    /// Фігура в окрему картинку — без руху анімації, з тими абзацами, що зараз видно. `unrotated` — без власного
    /// повороту (morph повертає сам). `null` — від фігури на кадрі нічого не видно.
    static Sprite sprite(Pptx deck, Pptx.Shape original, Map<Integer, PptxFx.ParaState> paragraphs, int w, int h, boolean unrotated) {
        Pptx.Shape shape = original;
        if (unrotated && original.rotation != 0) {
            shape = original.copy();
            shape.rotation = 0;
        }
        Rect box = estimatedBox(shape, w, h);
        if (box == null || box.width() < 1 || box.height() < 1) return null;
        Bitmap canvas = Bitmap.createBitmap(box.width(), box.height(), Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(canvas);
        c.translate(-box.left, -box.top);
        PptxFx.ShapeState state = null;
        if (paragraphs != null && !paragraphs.isEmpty()) {
            state = new PptxFx.ShapeState();
            state.paragraphs = paragraphs;
        }
        deck.drawLayers(c, w, h, Collections.singletonList(new Pptx.Layer(shape, state)), null);
        Rect used = usedArea(canvas);
        if (used == null) {
            canvas.recycle();
            return null;
        }
        if (used.width() == canvas.getWidth() && used.height() == canvas.getHeight()) return new Sprite(canvas, box.left, box.top);
        Bitmap cropped = Bitmap.createBitmap(canvas, used.left, used.top, used.width(), used.height());
        if (cropped != canvas) canvas.recycle();
        return new Sprite(cropped, box.left + used.left, box.top + used.top);
    }

    /// Де на кадрі може бути видно фігуру (точки): рамка з поворотом, тінями й запасом. Текст без автопідгонки виходить
    /// за свою рамку вгору й униз як завгодно далеко (великий заголовок у тонкій рамці — на пів слайда): для фігури з
    /// текстом — уся висота кадру із запасом 25 %. Убік рядки не виходять (напис розкладається на ширину рамки), тож без
    /// повороту ширина — рамка із запасом (на Mac — увесь кадр: там текст розкладається інакше); зайве обріже `usedArea`.
    static Rect estimatedBox(Pptx.Shape shape, int w, int h) {
        RectF rect = pixelRect(shape, w, h);
        RectF box = new RectF(rect);
        if (shape.rotation != 0) {
            Matrix turn = new Matrix();
            turn.setRotate(shape.rotation, rect.centerX(), rect.centerY());
            turn.mapRect(box);
        }
        float pad = 4f + shape.strokeWidth * h;
        for (Pptx.Shadow shadow : new Pptx.Shadow[] {shape.shadow, shape.textShadow}) {
            if (shadow != null) pad += Math.max(1f, shadow.blur * h) * 2 + Math.max(Math.abs(shadow.dx), Math.abs(shadow.dy)) * h;
        }
        box.inset(-pad, -pad);
        RectF limit = new RectF(-w * 0.25f, -h * 0.25f, w * 1.25f, h * 1.25f);
        if (!shape.paragraphs.isEmpty()) {
            if (shape.rotation == 0) {
                box.top = limit.top;
                box.bottom = limit.bottom;
                box.left -= w * 0.02f;
                box.right += w * 0.02f;
            } else {
                box.set(limit);
            }
        }
        if (!box.intersect(limit)) return null;
        return new Rect((int) Math.floor(box.left), (int) Math.floor(box.top), (int) Math.ceil(box.right), (int) Math.ceil(box.bottom));
    }

    /// Де на полотні щось намальовано. `null` — полотно порожнє.
    static Rect usedArea(Bitmap b) {
        int w = b.getWidth(), h = b.getHeight();
        int[] row = new int[w];
        int top = -1, bottom = -1, left = w, right = -1;
        for (int y = 0; y < h; y++) {
            b.getPixels(row, 0, w, 0, y, w, 1);
            int first = -1;
            for (int x = 0; x < w; x++) {
                if ((row[x] >>> 24) != 0) {
                    first = x;
                    break;
                }
            }
            if (first < 0) continue;
            int last = first;
            for (int x = w - 1; x > first; x--) {
                if ((row[x] >>> 24) != 0) {
                    last = x;
                    break;
                }
            }
            if (top < 0) top = y;
            bottom = y;
            left = Math.min(left, first);
            right = Math.max(right, last);
        }
        return top < 0 ? null : new Rect(left, top, right + 1, bottom + 1);
    }

    /// Рух анімації фігури (зсув, поворот, масштаб навколо центру рамки) — як у `Pptx.drawLayer`. `null` — руху немає.
    static Matrix motion(Pptx.Shape shape, PptxFx.ShapeState state, int w, int h) {
        if (state.dx == 0 && state.dy == 0 && state.scaleX == 1 && state.scaleY == 1 && state.rotation == 0) return null;
        RectF rect = pixelRect(shape, w, h);
        Matrix m = new Matrix();
        m.setTranslate((float) (state.dx * w), (float) (state.dy * h));
        if (state.rotation != 0) m.preRotate((float) state.rotation, rect.centerX(), rect.centerY());
        if (state.scaleX != 1 || state.scaleY != 1) m.preScale((float) state.scaleX, (float) state.scaleY, rect.centerX(), rect.centerY());
        return m;
    }

    /// Маска відкриття (шторка, коло) — як у `Pptx.drawLayer`.
    @SuppressWarnings("deprecation")
    private static void reveal(Canvas c, Pptx.Shape shape, PptxFx.ShapeState state, int w, int h) {
        if (state.reveal == null) return;
        RectF inner = pixelRect(shape, w, h);
        inner.inset(-1, -1);
        Path region = PptxMasks.region(state.reveal, (float) state.revealProgress, inner);
        if (state.revealLeaving) c.clipPath(region, Region.Op.DIFFERENCE);
        else c.clipPath(region);
    }

    /// Готова картинка фігури зі станом анімації: ті самі рух, поворот, масштаб, маска й прозорість, що в `Pptx.drawLayer`.
    static void draw(Canvas c, Sprite sprite, Pptx.Shape shape, PptxFx.ShapeState state, int w, int h, Paint paint) {
        if (sprite == null || !state.visible || state.opacity <= 0.001 || state.scaleX <= 0.0001 || state.scaleY <= 0.0001) return;
        int mark = c.save();
        Matrix move = motion(shape, state, w, h);
        if (move != null) c.concat(move);
        reveal(c, shape, state, w, h);
        paint.setAlpha(Math.round(255 * (float) Math.min(1, state.opacity)));
        c.drawBitmap(sprite.image, sprite.left, sprite.top, paint);
        c.restoreToCount(mark);
    }

    /// Фігуру доводиться малювати щокадру (поява абзацами, кадр ролика): лише в межах `region` (з рухом анімації).
    private static void live(Canvas c, Pptx deck, Pptx.Shape shape, PptxFx.ShapeState state, RectF region, int w, int h, Map<Integer, Bitmap> overlays) {
        RectF clip = new RectF(region);
        if (state != null) {
            if (!state.visible || state.opacity <= 0.001) return;
            Matrix move = motion(shape, state, w, h);
            if (move != null) move.mapRect(clip);
        }
        int mark = c.save();
        c.clipRect(clip);
        deck.drawLayers(c, w, h, Collections.singletonList(new Pptx.Layer(shape, state)), overlays);
        c.restoreToCount(mark);
    }

    private static Bitmap target(Bitmap into, int w, int h) {
        return into != null && !into.isRecycled() && into.isMutable() && into.getWidth() == w && into.getHeight() == h
            ? into : Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
    }

    // MARK: Крок анімації

    /// Готовий до кадрів крок анімації одного слайда: шари без руху вже намальовані, рухомі фігури — у своїх картинках.
    /// Будується раз на крок (зазвичай заздалегідь, поки слайд стоїть), кадр — `frame`. Як `PPTXStepPlan` на Mac.
    static final class Step {

        private static final int STILL = 0, SPRITE = 1, LIVE = 2;

        private static final class Item {
            final int kind;
            final Pptx.Shape shape;
            final Sprite sprite;
            final RectF region;

            Item(int kind, Pptx.Shape shape, Sprite sprite, RectF region) {
                this.kind = kind;
                this.shape = shape;
                this.sprite = sprite;
                this.region = region;
            }
        }

        final int step, w, h;
        private final Pptx deck;
        private final List<Item> items = new ArrayList<>();
        private final Set<Integer> hidden;
        private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);

        /// Скільки фігур малюється картинкою, скільки щокадру і скільки шарів без руху — для перевірки.
        int sprites, liveShapes, stillLayers;
        /// Скільки мілісекунд готувався план.
        long buildMs;

        /// `null` — такого кроку немає.
        static Step of(Pptx deck, Pptx.SlideData slide, int index, int w, int h) {
            if (slide == null || index < 0 || index >= slide.timeline.steps.size()) return null;
            return new Step(deck, slide, index, w, h);
        }

        private Step(Pptx deck, Pptx.SlideData slide, int index, int w, int h) {
            long began = System.nanoTime();
            this.deck = deck;
            this.step = index;
            this.w = w;
            this.h = h;
            PptxFx.Timeline timeline = slide.timeline;
            Set<Integer> targets = new HashSet<>(), byParagraph = new HashSet<>();
            for (PptxFx.Behavior b : timeline.steps.get(index).behaviors) {
                targets.add(b.shapeId);
                if (b.paraFrom >= 0) byParagraph.add(b.shapeId);
            }
            PptxFx.Playback base = PptxFx.state(timeline, deck.frames(slide), index, -1, 0);
            hidden = timeline.hiddenMedia();

            List<Pptx.Layer> run = new ArrayList<>();
            boolean first = true;
            for (Pptx.Shape shape : slide.shapes) {
                boolean moving = !shape.decoration && !hidden.contains(shape.id) && (targets.contains(shape.id) || any(shape.ancestry, targets));
                // Ролик, що грає, — щокадру навіть нерухомий: інакше під час кроку в залі стала б афіша (на Mac так і є).
                boolean playing = shape.video && !shape.decoration && !hidden.contains(shape.id);
                if (!moving && !playing) {
                    PptxFx.ShapeState own = null;
                    if (!shape.decoration) {
                        own = PptxFx.combined(base, shape.id, shape.ancestry);
                        if (hidden.contains(shape.id)) own.visible = false;
                    }
                    run.add(new Pptx.Layer(shape, own));
                    continue;
                }
                first = flush(slide, run, first);
                run = new ArrayList<>();
                if (playing || byParagraph.contains(shape.id) || any(shape.ancestry, byParagraph)) {
                    // Межі — за картинкою фігури з усіма абзацами: текст буває далеко за рамкою.
                    Sprite whole = shape.video ? null : sprite(deck, shape, null, w, h, false);
                    RectF region = whole == null ? pixelRect(shape, w, h) : whole.bounds();
                    if (whole != null) whole.image.recycle();
                    region.inset(-4, -4);
                    items.add(new Item(LIVE, shape, null, region));
                    liveShapes++;
                } else {
                    PptxFx.ShapeState own = base.shapes.get(shape.id);
                    items.add(new Item(SPRITE, shape, sprite(deck, shape, own == null ? null : own.paragraphs, w, h, false), null));
                    sprites++;
                }
            }
            flush(slide, run, first);
            buildMs = (System.nanoTime() - began) / 1_000_000;
        }

        private static boolean any(List<Integer> ids, Set<Integer> in) {
            for (int id : ids) if (in.contains(id)) return true;
            return false;
        }

        /// Шар нерухомих фігур: перший — разом із фоном (непрозорий, на весь кадр), решта — обрізані за вмістом.
        private boolean flush(Pptx.SlideData slide, List<Pptx.Layer> run, boolean first) {
            if (first) {
                Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
                deck.composeLocked(new Canvas(b), w, h, Collections.singletonList(slide.background), new float[] {1f}, run, null);
                b.setHasAlpha(false);
                items.add(new Item(STILL, null, new Sprite(b, 0, 0), null));
                stillLayers++;
                return false;
            }
            if (run.isEmpty()) return false;
            Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            deck.drawLayers(new Canvas(b), w, h, run, null);
            Rect used = usedArea(b);
            if (used == null) {
                b.recycle();
                return false;
            }
            Bitmap cropped = used.width() == w && used.height() == h ? b : Bitmap.createBitmap(b, used.left, used.top, used.width(), used.height());
            if (cropped != b) b.recycle();
            items.add(new Item(STILL, null, new Sprite(cropped, used.left, used.top), null));
            stillLayers++;
            return false;
        }

        /// Кадр кроку зі станом анімації (`PptxFx.state(… activeStep, time)`); `overlays` — кадри роликів; `into` — готова
        /// картинка того ж розміру чи `null`.
        Bitmap frame(PptxFx.Playback state, Map<Integer, Bitmap> overlays, Bitmap into) {
            Bitmap out = target(into, w, h);
            Canvas c = new Canvas(out);
            boolean first = true;
            for (Item item : items) {
                switch (item.kind) {
                    case STILL:
                        paint.setAlpha(255);
                        c.drawBitmap(item.sprite.image, item.sprite.left, item.sprite.top, first ? null : paint);
                        first = false;
                        break;
                    case SPRITE:
                        draw(c, item.sprite, item.shape, PptxFx.combined(state, item.shape.id, item.shape.ancestry), w, h, paint);
                        break;
                    default: {
                        PptxFx.ShapeState own = PptxFx.combined(state, item.shape.id, item.shape.ancestry);
                        if (hidden.contains(item.shape.id)) own.visible = false;
                        live(c, deck, item.shape, own, item.region, w, h, overlays);
                        break;
                    }
                }
            }
            return out;
        }

        /// Картинки плану більше не потрібні.
        void release() {
            for (Item item : items) if (item.sprite != null && !item.sprite.image.isRecycled()) item.sprite.image.recycle();
            items.clear();
        }
    }

    // MARK: Morph

    /// Готове перетікання двох слайдів: фони й фігури намальовані один раз, кадр лише пересуває, масштабує й розчиняє
    /// їхні картинки. Пари з текстом, що міняє розмір рамки, обрізку картинки, лінії й ролики малюємо щокадру — як
    /// раніше, але в межах їхньої області. Як `PPTXMorphPlan` на Mac.
    static final class Morph {

        private static final int FADE_OUT = 0, FADE_IN = 1, PAIR = 2, LIVE = 3;
        private static final int NEW_ONLY = 0, OVERLAY = 1, BLEND = 2;

        private static final class Piece {
            int kind, mode;
            Sprite old, neu;
            RectF from, to, region;
            float turnFrom, turnTo;
            Pptx.Shape oldShape, newShape;
            boolean same;
        }

        final int w, h, maxSide;
        private final Pptx deck;
        private final int oldIndex, newIndex;
        private final PptxFx.Playback oldState, newState;
        private final Bitmap oldBackground, newBackground;
        private final List<Piece> pieces = new ArrayList<>();
        private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
        int spritePieces, livePairs;
        long buildMs;

        /// `null` — котрогось слайда немає.
        static Morph of(Pptx deck, int oldIndex, int newIndex, int maxSide, PptxFx.Playback oldState, PptxFx.Playback newState) {
            if (deck.slideData(oldIndex) == null || deck.slideData(newIndex) == null) return null;
            return new Morph(deck, oldIndex, newIndex, maxSide, oldState, newState);
        }

        private Morph(Pptx deck, int oldIndex, int newIndex, int maxSide, PptxFx.Playback oldState, PptxFx.Playback newState) {
            long began = System.nanoTime();
            this.deck = deck;
            this.oldIndex = oldIndex;
            this.newIndex = newIndex;
            this.maxSide = maxSide;
            this.oldState = oldState;
            this.newState = newState;
            int[] size = deck.size(maxSide);
            w = size[0];
            h = size[1];
            Pptx.SlideData old = deck.slideData(oldIndex), neu = deck.slideData(newIndex);
            oldBackground = background(old.background);
            oldBackground.setHasAlpha(false);
            // Той самий фон на обох слайдах (найчастіше) — другий не розчиняємо: це ще одна картинка на весь кадр щокадру.
            newBackground = sameFill(old.background, neu.background) ? null : background(neu.background);

            List<Pptx.Shape> oldShapes = PptxTransitions.shown(old, oldState), newShapes = PptxTransitions.shown(neu, newState);
            String[] oldText = PptxTransitions.texts(oldShapes), newText = PptxTransitions.texts(newShapes);
            Map<Integer, Integer> matches = PptxTransitions.match(oldShapes, newShapes, oldText, newText);
            Set<Integer> matchedOld = new HashSet<>(matches.values());
            // Зникаючі — під усім.
            for (int index = 0; index < oldShapes.size(); index++) {
                if (matchedOld.contains(index)) continue;
                Pptx.Shape shape = oldShapes.get(index);
                Sprite sprite = sprite(deck, shape, paragraphs(shape, oldState), w, h, false);
                if (sprite == null) continue;
                Piece p = new Piece();
                p.kind = FADE_OUT;
                p.old = sprite;
                pieces.add(p);
                spritePieces++;
            }
            for (int index = 0; index < newShapes.size(); index++) {
                Pptx.Shape shape = newShapes.get(index);
                Integer oldAt = matches.get(index);
                if (oldAt == null) {
                    Sprite sprite = sprite(deck, shape, paragraphs(shape, newState), w, h, false);
                    if (sprite == null) continue;
                    Piece p = new Piece();
                    p.kind = FADE_IN;
                    p.neu = sprite;
                    pieces.add(p);
                    spritePieces++;
                    continue;
                }
                Pptx.Shape before = oldShapes.get(oldAt);
                boolean same = PptxTransitions.sameLook(before, shape, oldText[oldAt], newText[index]);
                RectF a = pixelRect(before, w, h), b = pixelRect(shape, w, h);
                boolean hasText = !before.paragraphs.isEmpty() || !shape.paragraphs.isEmpty();
                boolean resized = Math.abs(a.width() - b.width()) > Math.max(a.width(), b.width()) * 0.01f + 0.5f
                    || Math.abs(a.height() - b.height()) > Math.max(a.height(), b.height()) * 0.01f + 0.5f;
                boolean cropMoves = before.cropL != shape.cropL || before.cropT != shape.cropT || before.cropR != shape.cropR || before.cropB != shape.cropB;
                boolean thin = a.width() < 1 || a.height() < 1 || b.width() < 1 || b.height() < 1 || before.outline == Pptx.LINE || shape.outline == Pptx.LINE;
                if ((hasText && resized) || cropMoves || thin || before.video || shape.video) {
                    // Межі — обидва кінці перетікання (з текстом, що за рамкою) і запас на перенос рядків посередині.
                    RectF region = new RectF(a);
                    region.union(b);
                    for (Object[] end : new Object[][] {{before, oldState}, {shape, newState}}) {
                        Pptx.Shape piece = (Pptx.Shape) end[0];
                        if (piece.paragraphs.isEmpty()) continue;
                        Sprite whole = sprite(deck, piece, paragraphs(piece, (PptxFx.Playback) end[1]), w, h, false);
                        if (whole != null) {
                            region.union(whole.bounds());
                            whole.image.recycle();
                        }
                    }
                    float pad = Math.max(region.width(), region.height()) * 0.1f + 8f;
                    region.inset(-pad, -pad);
                    Piece p = new Piece();
                    p.kind = LIVE;
                    p.oldShape = before;
                    p.newShape = shape;
                    p.same = same;
                    p.region = region;
                    pieces.add(p);
                    livePairs++;
                    continue;
                }
                Piece p = new Piece();
                p.kind = PAIR;
                p.neu = sprite(deck, shape, paragraphs(shape, newState), w, h, true);
                p.mode = BLEND;
                if (same) {
                    boolean recolours = before.fill.kind == Pptx.FILL_SOLID && shape.fill.kind == Pptx.FILL_SOLID
                        && PptxTransitions.colorDistance(before.fill.color, shape.fill.color) > 0.002;
                    p.mode = recolours ? OVERLAY : NEW_ONLY;
                }
                p.old = p.mode == NEW_ONLY ? null : sprite(deck, before, paragraphs(before, oldState), w, h, true);
                p.from = a;
                p.to = b;
                p.turnFrom = before.rotation;
                p.turnTo = shape.rotation;
                pieces.add(p);
                spritePieces++;
            }
            buildMs = (System.nanoTime() - began) / 1_000_000;
        }

        private static Map<Integer, PptxFx.ParaState> paragraphs(Pptx.Shape shape, PptxFx.Playback state) {
            if (state == null || shape.decoration) return null;
            PptxFx.ShapeState own = state.shapes.get(shape.id);
            return own == null ? null : own.paragraphs;
        }

        private Bitmap background(Pptx.Fill fill) {
            Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            deck.composeLocked(new Canvas(b), w, h, Collections.singletonList(fill), new float[] {1f}, Collections.<Pptx.Layer>emptyList(), null);
            return b;
        }

        /// Однакове тло: той самий колір, та сама картинка чи той самий перехід кольорів.
        static boolean sameFill(Pptx.Fill a, Pptx.Fill b) {
            if (a == b) return true;
            if (a == null || b == null || a.kind != b.kind) return false;
            switch (a.kind) {
                case Pptx.FILL_NONE: return true;
                case Pptx.FILL_SOLID: return a.color == b.color;
                case Pptx.FILL_PICTURE: return a.part != null && a.part.equals(b.part);
                case Pptx.FILL_GRADIENT:
                    return a.angle == b.angle && a.radial == b.radial && java.util.Arrays.equals(a.colors, b.colors) && java.util.Arrays.equals(a.stops, b.stops);
                default: return false;
            }
        }

        /// Кадр перетікання; `raw` — частка часу 0…1 (згладжування — тут, як у `PptxTransitions.morph`).
        Bitmap frame(float raw, Bitmap into) {
            if (raw >= 1f) return deck.render(newIndex, maxSide, newState, null, target(into, w, h));
            if (raw <= 0f) return deck.render(oldIndex, maxSide, oldState, null, target(into, w, h));
            float t = PptxTransitions.eased(raw);
            Bitmap out = target(into, w, h);
            Canvas c = new Canvas(out);
            c.drawBitmap(oldBackground, 0, 0, null);
            if (newBackground != null) {
                paint.setAlpha(Math.round(255 * t));
                c.drawBitmap(newBackground, 0, 0, paint);
            }
            for (Piece p : pieces) {
                switch (p.kind) {
                    case FADE_OUT:
                        paint.setAlpha(Math.round(255 * (1 - t)));
                        c.drawBitmap(p.old.image, p.old.left, p.old.top, paint);
                        break;
                    case FADE_IN:
                        paint.setAlpha(Math.round(255 * t));
                        c.drawBitmap(p.neu.image, p.neu.left, p.neu.top, paint);
                        break;
                    case PAIR: {
                        RectF place = PptxTransitions.lerp(p.from, p.to, t);
                        float rotation = PptxTransitions.lerpAngle(p.turnFrom, p.turnTo, t);
                        if (p.mode == NEW_ONLY) {
                            carry(c, p.neu, p.to, place, rotation, 1f);
                        } else if (p.mode == OVERLAY) {
                            carry(c, p.neu, p.to, place, rotation, 1f);
                            carry(c, p.old, p.from, place, rotation, 1 - t);
                        } else {
                            carry(c, p.old, p.from, place, rotation, 1 - t);
                            carry(c, p.neu, p.to, place, rotation, t);
                        }
                        break;
                    }
                    default: {
                        int mark = c.save();
                        c.clipRect(p.region);
                        deck.drawLayers(c, w, h, PptxTransitions.morphLayers(p.oldShape, p.newShape, p.same, t), null);
                        c.restoreToCount(mark);
                        break;
                    }
                }
            }
            return out;
        }

        /// Картинку фігури з її рамки `source` — у проміжну рамку `target` з проміжним поворотом.
        private void carry(Canvas c, Sprite sprite, RectF source, RectF target, float rotation, float alpha) {
            if (sprite == null || alpha <= 0.001f) return;
            Matrix m = new Matrix();
            m.setTranslate(-source.centerX(), -source.centerY());
            m.postScale(source.width() > 0.5f ? target.width() / source.width() : 1f, source.height() > 0.5f ? target.height() / source.height() : 1f);
            if (rotation != 0) m.postRotate(rotation);
            m.postTranslate(target.centerX(), target.centerY());
            int mark = c.save();
            c.concat(m);
            paint.setAlpha(Math.round(255 * Math.min(1f, alpha)));
            c.drawBitmap(sprite.image, sprite.left, sprite.top, paint);
            c.restoreToCount(mark);
        }

        void release() {
            for (Piece p : pieces) {
                if (p.old != null && !p.old.image.isRecycled()) p.old.image.recycle();
                if (p.neu != null && !p.neu.image.isRecycled()) p.neu.image.recycle();
            }
            pieces.clear();
            oldBackground.recycle();
            if (newBackground != null) newBackground.recycle();
        }
    }
}
