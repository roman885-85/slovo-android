package ua.church.slovo.android;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/// Кадри переходу між двома слайдами: зсув, накриття, розчинення, масштаб, переворот, маски й morph.
///
/// Перенесено зі «Слова» для Mac (PPTXTransitionRenderer). Кадр малюється в готову картинку `into` (або в нову),
/// з двох готових картинок — старого й нового слайда, — крім morph: тому потрібен сам документ.
final class PptxTransitions {

    private PptxTransitions() { }

    /// Плавність, з якою PowerPoint веде перехід: повільно на початку й у кінці.
    static float eased(double t) {
        double x = Math.max(0, Math.min(1, t));
        return (float) (x * x * (3 - 2 * x));
    }

    /// Кадр переходу з готових картинок старого й нового слайда (усе, крім morph). `t` — уже зі згладженням.
    static void frame(Canvas c, int w, int h, Bitmap old, Bitmap neu, PptxFx.Transition tr, float raw) {
        float t = Math.max(0f, Math.min(1f, raw));
        Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
        if (t >= 1f || tr.isInstant()) {
            image(c, w, h, neu, 1, 0, 0, 1, 1, 0, paint);
            return;
        }
        double[] v = PptxFx.travel(tr.side);
        switch (tr.kind) {
            case PptxFx.Transition.FADE:
                if (tr.throughBlack) {
                    c.drawColor(Color.BLACK);
                    if (t < 0.5f) image(c, w, h, old, 1 - t * 2, 0, 0, 1, 1, 0, paint);
                    else image(c, w, h, neu, t * 2 - 1, 0, 0, 1, 1, 0, paint);
                } else {
                    image(c, w, h, old, 1, 0, 0, 1, 1, 0, paint);
                    image(c, w, h, neu, t, 0, 0, 1, 1, 0, paint);
                }
                break;
            case PptxFx.Transition.PUSH:
                // Вміст їде в бік `travel`: старий уїжджає, новий приїжджає з протилежного боку.
                image(c, w, h, old, 1, (float) (v[0] * w * t), (float) (v[1] * h * t), 1, 1, 0, paint);
                image(c, w, h, neu, 1, (float) (-v[0] * w * (1 - t)), (float) (-v[1] * h * (1 - t)), 1, 1, 0, paint);
                break;
            case PptxFx.Transition.COVER:
                image(c, w, h, old, 1, 0, 0, 1, 1, 0, paint);
                image(c, w, h, neu, 1, (float) (-v[0] * w * (1 - t)), (float) (-v[1] * h * (1 - t)), 1, 1, 0, paint);
                break;
            case PptxFx.Transition.PULL:
                image(c, w, h, neu, 1, 0, 0, 1, 1, 0, paint);
                image(c, w, h, old, 1, (float) (v[0] * w * t), (float) (v[1] * h * t), 1, 1, 0, paint);
                break;
            case PptxFx.Transition.ZOOM:
                if (tr.zoomIn) {
                    image(c, w, h, old, 1 - t, 0, 0, 1, 1, 0, paint);
                    float k = 0.2f + 0.8f * t;
                    image(c, w, h, neu, Math.min(1f, t * 1.5f), 0, 0, k, k, 0, paint);
                } else {
                    image(c, w, h, neu, 1, 0, 0, 1, 1, 0, paint);
                    float k = 1 + t * 0.8f;
                    image(c, w, h, old, 1 - t, 0, 0, k, k, 0, paint);
                }
                break;
            case PptxFx.Transition.FLIP:
                c.drawColor(Color.BLACK);
                if (t < 0.5f) image(c, w, h, old, 1, 0, 0, (float) Math.max(0.001, Math.cos(Math.PI * t)), 1, 0, paint);
                else image(c, w, h, neu, 1, 0, 0, (float) Math.max(0.001, Math.cos(Math.PI * (1 - t))), 1, 0, paint);
                break;
            case PptxFx.Transition.SPIN: {
                image(c, w, h, old, 1 - t, 0, 0, 1, 1, 0, paint);
                float k = Math.max(0.01f, t);
                image(c, w, h, neu, Math.min(1f, t * 2), 0, 0, k, k, (1 - t) * 720f, paint);
                break;
            }
            case PptxFx.Transition.MASK:
                image(c, w, h, old, 1, 0, 0, 1, 1, 0, paint);
                if (tr.mask == null) {
                    image(c, w, h, neu, t, 0, 0, 1, 1, 0, paint);
                    break;
                }
                c.save();
                Path region = PptxMasks.region(tr.mask, t, new RectF(0, 0, w, h));
                c.clipPath(region);
                image(c, w, h, neu, 1, 0, 0, 1, 1, 0, paint);
                c.restore();
                break;
            default:
                image(c, w, h, neu, 1, 0, 0, 1, 1, 0, paint);
                break;
        }
    }

    private static void image(Canvas c, int w, int h, Bitmap image, float alpha, float ox, float oy, float sx, float sy, float rotation, Paint paint) {
        if (image == null || image.isRecycled()) return;
        paint.setAlpha(Math.round(255 * Math.max(0f, Math.min(1f, alpha))));
        c.save();
        c.translate(w / 2f + ox, h / 2f + oy);
        if (rotation != 0) c.rotate(rotation);
        c.scale(sx, sy);
        c.drawBitmap(image, null, new RectF(-w / 2f, -h / 2f, w / 2f, h / 2f), paint);
        c.restore();
    }

    // MARK: Morph

    /// Кадр morph: однакові об'єкти двох слайдів пливуть з місця на місце, решта плавно зникає й з'являється.
    /// `raw` — частка шляху без згладжування; `into` — готова картинка того ж розміру чи `null`.
    static Bitmap morph(Pptx deck, int oldIndex, int newIndex, float raw, int maxSide, PptxFx.Playback oldState, PptxFx.Playback newState, Bitmap into) {
        float t = eased(raw);
        if (raw >= 1f) return deck.render(newIndex, maxSide, newState, null, into);
        if (raw <= 0f) return deck.render(oldIndex, maxSide, oldState, null, into);
        Pptx.SlideData oldSlide = deck.slideData(oldIndex), newSlide = deck.slideData(newIndex);
        if (oldSlide == null || newSlide == null) return null;
        int[] size = deck.size(maxSide);
        int w = size[0], h = size[1];

        List<Pptx.Shape> oldShapes = shown(oldSlide, oldState), newShapes = shown(newSlide, newState);
        // Текст фігури рахуємо один раз на фігуру, а не в кожній парі: пар — добуток їх кількостей.
        String[] oldText = texts(oldShapes), newText = texts(newShapes);
        Map<Integer, Integer> matches = match(oldShapes, newShapes, oldText, newText);
        Set<Integer> matchedOld = new HashSet<>(matches.values());

        List<Pptx.Layer> layers = new ArrayList<>();
        // Зникаючі — під усім.
        for (int index = 0; index < oldShapes.size(); index++) {
            if (matchedOld.contains(index)) continue;
            PptxFx.ShapeState state = new PptxFx.ShapeState();
            state.opacity = 1 - t;
            layers.add(new Pptx.Layer(oldShapes.get(index), state));
        }
        for (int index = 0; index < newShapes.size(); index++) {
            Pptx.Shape shape = newShapes.get(index);
            Integer oldIndexOfIt = matches.get(index);
            if (oldIndexOfIt == null) {
                PptxFx.ShapeState state = new PptxFx.ShapeState();
                state.opacity = t;
                layers.add(new Pptx.Layer(shape, state));
                continue;
            }
            Pptx.Shape before = oldShapes.get(oldIndexOfIt);
            layers.addAll(morphLayers(before, shape, sameLook(before, shape, oldText[oldIndexOfIt], newText[index]), t));
        }
        Bitmap bitmap = into != null && into.getWidth() == w && into.getHeight() == h && into.isMutable() ? into : Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        List<Pptx.Fill> backgrounds = new ArrayList<>();
        backgrounds.add(oldSlide.background);
        backgrounds.add(newSlide.background);
        synchronized (deck) {
            deck.compose(new Canvas(bitmap), w, h, backgrounds, new float[] {1f, t}, layers, null);
        }
        return bitmap;
    }

    /// Шари однієї пари на частці `t`: рамка, поворот і обрізка пливуть; однаковий вигляд — один шар (колір заливки
    /// пливе), інакше стара розчиняється в нову. Спільне для старого кадру morph і для плану (`PptxPlan.Morph`).
    static List<Pptx.Layer> morphLayers(Pptx.Shape before, Pptx.Shape shape, boolean same, float t) {
        List<Pptx.Layer> layers = new ArrayList<>(2);
        Pptx.Shape fromShape = before.copy(), toShape = shape.copy();
        RectF frame = lerp(before.frame, shape.frame, t);
        float rotation = lerpAngle(before.rotation, shape.rotation, t);
        float[] crop = {lerp(before.cropL, shape.cropL, t), lerp(before.cropT, shape.cropT, t), lerp(before.cropR, shape.cropR, t), lerp(before.cropB, shape.cropB, t)};
        for (Pptx.Shape s : new Pptx.Shape[] {fromShape, toShape}) {
            s.frame = new RectF(frame);
            s.rotation = rotation;
            s.cropL = crop[0];
            s.cropT = crop[1];
            s.cropR = crop[2];
            s.cropB = crop[3];
        }
        if (same) {
            // Колір заливки пливе між двома значеннями.
            if (before.fill.kind == Pptx.FILL_SOLID && shape.fill.kind == Pptx.FILL_SOLID) {
                Pptx.Fill mixed = new Pptx.Fill();
                mixed.kind = Pptx.FILL_SOLID;
                mixed.color = mix(before.fill.color, shape.fill.color, t);
                toShape.fill = mixed;
            }
            layers.add(new Pptx.Layer(toShape, new PptxFx.ShapeState()));
        } else {
            PptxFx.ShapeState out = new PptxFx.ShapeState(), in = new PptxFx.ShapeState();
            out.opacity = 1 - t;
            in.opacity = t;
            layers.add(new Pptx.Layer(fromShape, out));
            layers.add(new Pptx.Layer(toShape, in));
        }
        return layers;
    }

    /// Що на екрані: те, чого там немає (ще не з'явилося ефектом, значок звуку), у перетіканні не бере участі.
    static List<Pptx.Shape> shown(Pptx.SlideData slide, PptxFx.Playback state) {
        Set<Integer> hidden = slide.timeline.hiddenMedia();
        List<Pptx.Shape> result = new ArrayList<>();
        for (Pptx.Shape shape : slide.shapes) {
            if (!shape.decoration) {
                if (hidden.contains(shape.id)) continue;
                if (state != null && !PptxFx.combined(state, shape.id, shape.ancestry).visible) continue;
            }
            result.add(shape);
        }
        return result;
    }

    /// Пари «новий ← старий». Збіг за ім'ям `!!…`, за тією самою картинкою, тим самим текстом, потім за видом.
    static Map<Integer, Integer> match(List<Pptx.Shape> old, List<Pptx.Shape> neu, String[] oldText, String[] newText) {
        Map<Integer, Integer> result = new HashMap<>();
        Set<Integer> taken = new HashSet<>();
        for (int newIndex = 0; newIndex < neu.size(); newIndex++) {
            Pptx.Shape candidate = neu.get(newIndex);
            int bestIndex = -1;
            double bestScore = 0;
            for (int oldIndex = 0; oldIndex < old.size(); oldIndex++) {
                if (taken.contains(oldIndex)) continue;
                Pptx.Shape other = old.get(oldIndex);
                double score = score(other, candidate, oldText[oldIndex], newText[newIndex]);
                if (!(score > 0)) continue;
                // Серед рівних — ближчий за місцем.
                double near = 1 - Math.min(1, Math.hypot(other.frame.centerX() - candidate.frame.centerX(), other.frame.centerY() - candidate.frame.centerY()));
                double total = score + near;
                if (bestIndex < 0 || total > bestScore) {
                    bestIndex = oldIndex;
                    bestScore = total;
                }
            }
            if (bestIndex >= 0) {
                result.put(newIndex, bestIndex);
                taken.add(bestIndex);
            }
        }
        return result;
    }

    private static double score(Pptx.Shape a, Pptx.Shape b, String ta, String tb) {
        if (a.name.startsWith("!!") && a.name.equals(b.name)) return 200;
        if (a.fill.kind == Pptx.FILL_PICTURE && b.fill.kind == Pptx.FILL_PICTURE) return a.fill.part != null && a.fill.part.equals(b.fill.part) ? 100 : 0;
        if (!ta.isEmpty() || !tb.isEmpty()) {
            if (ta.equals(tb)) return 80;
            // Той самий напис, трохи змінений: збігаються перші слова.
            String[] wa = ta.split(" "), wb = tb.split(" ");
            if (!ta.isEmpty() && !tb.isEmpty() && wa[0].equals(wb[0])) return 30;
            return 0;
        }
        // Без тексту й картинки: однакова форма й заливка.
        if (a.outline == b.outline && a.paragraphs.isEmpty() && b.paragraphs.isEmpty()) {
            if (a.fill.kind == Pptx.FILL_SOLID && b.fill.kind == Pptx.FILL_SOLID) return colorDistance(a.fill.color, b.fill.color) < 0.25 ? 20 : 10;
            if (a.fill.kind == Pptx.FILL_NONE && b.fill.kind == Pptx.FILL_NONE) return 5;
        }
        return 0;
    }

    /// Текст кожної фігури списку — один раз.
    static String[] texts(List<Pptx.Shape> shapes) {
        String[] result = new String[shapes.size()];
        for (int i = 0; i < result.length; i++) result[i] = plainText(shapes.get(i));
        return result;
    }

    static String plainText(Pptx.Shape shape) {
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < shape.paragraphs.size(); i++) {
            if (i > 0) text.append(' ');
            for (Pptx.Run run : shape.paragraphs.get(i).runs) text.append(run.text);
        }
        return text.toString().trim();
    }

    /// Чи однаковий вигляд (картинка, текст) — тоді досить одного шару, а не перетікання двох.
    static boolean sameLook(Pptx.Shape a, Pptx.Shape b, String ta, String tb) {
        if (!ta.equals(tb)) return false;
        if (a.fill.kind == Pptx.FILL_PICTURE && b.fill.kind == Pptx.FILL_PICTURE) return a.fill.part != null && a.fill.part.equals(b.fill.part);
        return a.fill.kind == b.fill.kind && a.fill.kind != Pptx.FILL_PICTURE;
    }

    static float lerp(float a, float b, float t) { return a + (b - a) * t; }

    static RectF lerp(RectF a, RectF b, float t) {
        return new RectF(lerp(a.left, b.left, t), lerp(a.top, b.top, t), lerp(a.right, b.right, t), lerp(a.bottom, b.bottom, t));
    }

    /// Поворот найкоротшим шляхом.
    static float lerpAngle(float a, float b, float t) {
        float delta = (b - a) % 360f;
        if (delta > 180f) delta -= 360f;
        if (delta < -180f) delta += 360f;
        return a + delta * t;
    }

    static int mix(int a, int b, float t) {
        return Color.argb(Math.round(lerp(Color.alpha(a), Color.alpha(b), t)), Math.round(lerp(Color.red(a), Color.red(b), t)),
            Math.round(lerp(Color.green(a), Color.green(b), t)), Math.round(lerp(Color.blue(a), Color.blue(b), t)));
    }

    static double colorDistance(int a, int b) {
        double dr = (Color.red(a) - Color.red(b)) / 255.0, dg = (Color.green(a) - Color.green(b)) / 255.0, db = (Color.blue(a) - Color.blue(b)) / 255.0;
        return Math.sqrt(dr * dr + dg * dg + db * db) / Math.sqrt(3);
    }
}
