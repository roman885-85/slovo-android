package ua.church.slovo.android;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.util.Log;

import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/// Самоперевірка ефектів презентації на пристрої (для стенда): розбір, стан у часі, малювання зі станом, кадри
/// переходу, маски й morph. Пробна презентація — tools/make-fx-pptx.py (ті самі п'ять слайдів, що й на Mac).
/// Результат кожної перевірки — рядок JSON у журналі Android з міткою SlovoProbe:
///
///   adb shell am start -n ua.church.slovo.android/.MainActivity --es probe "fxcheck:/шлях/fx-effects.pptx"
///
/// Показ у залі (кадри, звук, відео) цією перевіркою не міряється — це робить tools/check-pptx-fx.py через Probe.
///
/// Той самий вхід (`fxcheck:`) з приставкою — інші перевірки (29.11, правила показу й швидкі кадри, як на Mac):
///   fxcheck:hall:<fx-effects.pptx> — у залі: крок анімації йде кадрами, проміжні кадри не пересобирають виводи;
///   fxcheck:rules:<правила.pptx>   — правила показу з файла (час слайдів, схований слайд, по колу) і «Вручну»;
///   fxcheck:bench:<файл.pptx>[|<слайди через кому>] — заміри: старий шлях (увесь слайд щокадру) проти плану.
/// Рядки JSON — {"fxcheck": назва, "ok", "detail"} (bench — {"fxbench": …}), наприкінці {"fxcheckDone", "passed", "failed"}.
final class PptxCheck {

    private PptxCheck() { }

    private static int passed, failed;

    private static void check(String name, boolean ok, String detail) {
        if (ok) passed++;
        else failed++;
        try {
            Log.i("SlovoProbe", new JSONObject().put("fxcheck", name).put("ok", ok).put("detail", detail).toString());
        } catch (Exception ignored) { }
    }

    /// Запуск у фоні: малювання на головному потоці було б завислим.
    static void run(String argument) {
        new Thread(() -> {
            passed = 0;
            failed = 0;
            try {
                if (argument.startsWith("hall:")) hall(argument.substring(5));
                else if (argument.startsWith("rules:")) rules(argument.substring(6));
                else if (argument.startsWith("bench:")) bench(argument.substring(6));
                else body(new Pptx(new File(argument)));
            } catch (Throwable e) {
                check("Перевірка не дійшла до кінця", false, e.toString());
            }
            try {
                Log.i("SlovoProbe", new JSONObject().put("fxcheckDone", true).put("passed", passed).put("failed", failed).toString());
            } catch (Exception ignored) { }
        }, "slovo-fxcheck").start();
    }

    private static final int SIDE = 640;

    private static void body(Pptx deck) {
        Pptx.SlideData one = deck.slideData(0), two = deck.slideData(1), three = deck.slideData(2), four = deck.slideData(3), five = deck.slideData(4);
        check("Слайди розібрано", deck.count() == 5 && one != null && five != null, "слайдів " + deck.count() + " (чекали 5)");
        check("Кроки анімації розібрано", one.timeline.steps.size() == 2 && one.timeline.initiallyHidden.size() == 2
            && one.timeline.initiallyHidden.contains(4) && one.timeline.initiallyHidden.contains(5),
            "кроків " + one.timeline.steps.size() + " (чекали 2), сховано до ефекту " + one.timeline.initiallyHidden);
        check("Перехід слайда розібрано", two.transition.kind == PptxFx.Transition.PUSH && Math.abs(two.transition.duration - 0.6) < 0.01
            && three.transition.kind == PptxFx.Transition.MORPH && one.transition.isInstant(),
            "слайд 2: kind " + two.transition.kind + ", " + two.transition.duration + " с; слайд 3: kind " + three.transition.kind);
        Pptx.Shape sound = null, movie = null;
        for (Pptx.Shape s : four.shapes) if (s.media != null) sound = s;
        for (Pptx.Shape s : five.shapes) if (s.media != null) movie = s;
        check("Вставлений звук і ролик знайдено", sound != null && !sound.media.video && sound.media.part != null && movie != null && movie.media.video
            && four.timeline.media.size() == 1 && four.timeline.media.get(0).slides == 5 && four.timeline.steps.get(0).automatic
            && deck.mediaFile(sound.media.part, new File(App.I.getCacheDir(), "slovo-pptx-check")) != null,
            "звук: " + (sound == null ? "—" : sound.media.part) + ", ролик: " + (movie == null ? "—" : movie.media.part));

        // Стан у часі.
        Map<Integer, double[]> frames = deck.frames(one);
        PptxFx.Playback start = PptxFx.state(one.timeline, frames, 0, -1, 0), half = PptxFx.state(one.timeline, frames, 0, 0, 0.25), end = PptxFx.state(one.timeline, frames, 1, -1, 0);
        double opacityHalf = half.shapes.get(4).opacity;
        check("Поява об'єкта йде плавно", !start.shapes.get(4).visible && opacityHalf > 0.3 && opacityHalf < 0.7 && end.shapes.get(4).visible,
            "посередині прозорість " + String.format(java.util.Locale.ROOT, "%.2f", opacityHalf));
        double dx0 = PptxFx.state(one.timeline, frames, 1, 1, 0).shapes.get(5).dx, dxHalf = PptxFx.state(one.timeline, frames, 1, 1, 0.25).shapes.get(5).dx,
            dxEnd = PptxFx.state(one.timeline, frames, 2, -1, 0).shapes.get(5).dx;
        check("Виліт зліва рухається до місця", dx0 < -0.3 && dxHalf > dx0 && dxHalf < -0.01 && Math.abs(dxEnd) < 0.001,
            String.format(java.util.Locale.ROOT, "зсув: %.3f → %.3f → %.4f", dx0, dxHalf, dxEnd));

        // Малювання зі станом: прихований об'єкт не потрапляє в кадр, видимий — потрапляє.
        Bitmap before = deck.render(0, SIDE, start, null, null), after = deck.render(0, SIDE, end, null, null);
        double difference = diff(before, after);
        check("Кадр до й після кроку різний", difference > 0.003, String.format(java.util.Locale.ROOT, "різниця кадрів %.4f (чекали понад 0,003)", difference));

        // Прозорість фігури з написом (шлях «шар на всю фігуру»): посередині кольор між початковим і кінцевим.
        Bitmap mid = deck.render(0, SIDE, half, null, null);
        int x = SIDE / 4, y = Math.round(SIDE * 9f / 16f * (3000000f / 6858000f)) - 30;   // жовта плашка, повз напис
        int pStart = Color.red(before.getPixel(x, y)), pMid = Color.red(mid.getPixel(x, y)), pEnd = Color.red(after.getPixel(x, y));
        check("Прозорість фігури з написом: посередині — між початком і кінцем", pMid > pStart + 20 && pMid < pEnd - 20,
            "червоний канал плашки: " + pStart + " → " + pMid + " → " + pEnd);

        // Кадри переходу: початок — старий слайд, кінець — новий, посередині — зсув.
        int[] size = deck.size(SIDE);
        Bitmap old = deck.render(0, SIDE, PptxFx.state(one.timeline, frames, 2, -1, 0), null, null), neu = deck.render(1, SIDE, null, null, null);
        Bitmap first = frame(old, neu, two.transition, 0.0001f, size), last = frame(old, neu, two.transition, 1f, size), middle = frame(old, neu, two.transition, 0.5f, size);
        check("Кадри переходу йдуть від старого до нового", diff(first, old) < 0.01 && diff(last, neu) < 0.001 && diff(middle, old) > 0.01 && diff(middle, neu) > 0.01,
            String.format(java.util.Locale.ROOT, "початок≈старий %.4f, кінець≈новий %.5f, середина від старого %.3f, від нового %.3f", diff(first, old), diff(last, neu), diff(middle, old), diff(middle, neu)));

        // Види переходів: кожен дає кадр, відмінний і від старого, і від нового.
        StringBuilder bad = new StringBuilder();
        for (int kind : new int[] {PptxFx.Transition.FADE, PptxFx.Transition.PUSH, PptxFx.Transition.COVER, PptxFx.Transition.PULL, PptxFx.Transition.ZOOM, PptxFx.Transition.FLIP, PptxFx.Transition.SPIN}) {
            PptxFx.Transition t = new PptxFx.Transition();
            t.kind = kind;
            t.duration = 1;
            Bitmap f = frame(old, neu, t, 0.5f, size);
            if (!(diff(f, old) > 0.005 && diff(f, neu) > 0.005)) bad.append(kind).append(' ');
        }
        check("Усі види переходу дають проміжний кадр", bad.length() == 0, bad.length() == 0 ? "fade, push, cover, pull, zoom, flip, spin" : "без проміжного кадру: " + bad);

        // Маски: білий «старий» і чорний «новий»; на 0 — усе біле, на 1 — усе чорне, посередині — обидва кольори.
        String[] names = {"шторка", "розкол", "жалюзі", "квадрат", "коло", "ромб", "хрест", "клин", "колесо", "шашки", "смуги", "розчинення"};
        StringBuilder maskBad = new StringBuilder();
        for (int kind = 0; kind <= PptxFx.Mask.DISSOLVE; kind++) {
            PptxFx.Mask m = new PptxFx.Mask(kind);
            m.spokes = 4;
            m.vertical = kind % 2 == 0;
            double zero = black(m, 0f), full = black(m, 1f), part = black(m, 0.4f);
            if (!(zero < 0.001 && full > 0.999 && part > 0.01 && part < 0.99)) maskBad.append(names[kind]).append(String.format(java.util.Locale.ROOT, "(%.2f/%.2f/%.2f) ", zero, part, full));
        }
        check("Маски відкриття: 0 — старе, 1 — нове, посередині — обидва", maskBad.length() == 0, maskBad.length() == 0 ? "дванадцять видів" : "не так: " + maskBad);

        // Маска, що стискається до центру: посередині в центрі лишається старе, по краях — вже нове (правило «парний-непарний»).
        StringBuilder hole = new StringBuilder();
        for (int kind : new int[] {PptxFx.Mask.CIRCLE, PptxFx.Mask.DIAMOND, PptxFx.Mask.BOX, PptxFx.Mask.PLUS}) {
            PptxFx.Mask inward = new PptxFx.Mask(kind);
            inward.outward = false;
            PptxFx.Mask outward = new PptxFx.Mask(kind);
            int[] in = corners(inward, 0.3f), out = corners(outward, 0.3f);
            // у inward центр білий (0), кут чорний (1); у outward навпаки.
            if (!(in[0] == 0 && in[1] == 1 && out[0] == 1 && out[1] == 0)) hole.append(kind).append(":").append(in[0]).append(in[1]).append(out[0]).append(out[1]).append(' ');
        }
        check("Маска «до центру» залишає дірку посередині", hole.length() == 0, hole.length() == 0 ? "коло, ромб, квадрат, хрест — центр і кут" : "не так: " + hole);

        // Morph: «ящик» плавно їде з верху на низ; у проміжному кадрі він між двома місцями.
        Bitmap start2 = PptxTransitions.morph(deck, 1, 2, 0.0001f, SIDE, null, null, null);
        Bitmap mid2 = PptxTransitions.morph(deck, 1, 2, 0.5f, SIDE, null, null, null);
        Bitmap end2 = PptxTransitions.morph(deck, 1, 2, 1f, SIDE, null, null, null);
        int cx = size[0] / 2;
        int oldCenterY = Math.round(size[1] * 2250000f / 6858000f), midY = Math.round(size[1] * 3375000f / 6858000f);
        boolean ok = mid2 != null && Color.red(mid2.getPixel(cx, midY)) > 240 && Color.red(mid2.getPixel(cx, oldCenterY)) < 160
            && Color.red(start2.getPixel(cx, oldCenterY)) > 240 && Color.red(end2.getPixel(cx, Math.round(size[1] * 4500000f / 6858000f))) > 240;
        check("Morph: об'єкт з однаковим іменем пливе з місця на місце", ok,
            mid2 == null ? "кадр не вийшов" : "посередині на новому місці " + Color.red(mid2.getPixel(cx, midY)) + ", на старому " + Color.red(mid2.getPixel(cx, oldCenterY)) + " (білий 255, тло 112)");
        // Morph між слайдами без спільного: усе перетікає прозорістю, кадр є.
        Bitmap odd = PptxTransitions.morph(deck, 0, 3, 0.5f, SIDE, null, null, null);
        check("Morph малює проміжний кадр і без спільних об'єктів", odd != null && odd.getWidth() == size[0], odd == null ? "кадр не вийшов" : odd.getWidth() + "×" + odd.getHeight());

        // Швидкість: повний кадр 1920 зі станом (для плавності потрібно менше ~33 мс на потужному телефоні; на емуляторі — довше).
        long t0 = System.nanoTime();
        int n = 8;
        Bitmap reuse = null;
        for (int i = 0; i < n; i++) reuse = deck.render(0, PresentationPlayer.FRAME, half, null, reuse);
        long ms = (System.nanoTime() - t0) / 1_000_000 / n;
        t0 = System.nanoTime();
        for (int i = 0; i < 4; i++) PptxTransitions.morph(deck, 1, 2, 0.3f + i * 0.1f, PresentationPlayer.FRAME, null, null, reuse);
        long morphMs = (System.nanoTime() - t0) / 1_000_000 / 4;
        check("Швидкість кадру 1920 (довідково)", ms < 2000 && morphMs < 4000, "слайд зі станом " + ms + " мс, кадр morph " + morphMs + " мс");

        plans(deck, one, two, three);
        deck.close();
    }

    // MARK: Швидкі кадри (план кроку й morph), як на Mac (Diagnostics+PresentationEffects, compositorChecks)

    private static void plans(Pptx deck, Pptx.SlideData one, Pptx.SlideData two, Pptx.SlideData three) {
        int[] size = deck.size(1280);
        int w = size[0], h = size[1];
        Map<Integer, double[]> frames = deck.frames(one);
        PptxPlan.Step plan = PptxPlan.Step.of(deck, one, 0, w, h), fly = PptxPlan.Step.of(deck, one, 1, w, h);
        if (plan == null || fly == null) {
            check("План кроку анімації складається", false, "плану немає");
            return;
        }
        // Кінець кроку — той самий кадр, що й точне малювання; посередині — та сама поява й виліт.
        Bitmap endExact = deck.render(0, 1280, PptxFx.state(one.timeline, frames, 1, -1, 0), null, null);
        Bitmap endPlan = plan.frame(PptxFx.state(one.timeline, frames, 0, 0, 10), null, null);
        PptxFx.Playback midState = PptxFx.state(one.timeline, frames, 1, 1, 0.25);
        Bitmap midExact = deck.render(0, 1280, midState, null, null);
        Bitmap midPlan = fly.frame(midState, null, null);
        double endDiff = diff(endPlan, endExact), midDiff = diff(midPlan, midExact);
        check("Кадр кроку з готових шарів — той самий, що й намальований увесь", endDiff < 0.002 && midDiff < 0.01,
            f("кінець кроку: різниця %.4f, середина вильоту: %.4f; картинок фігур %d, щокадру %d, шарів %d", endDiff, midDiff, fly.sprites, fly.liveShapes, fly.stillLayers));

        // Morph із готових картинок проти старого (кожна фігура щокадру).
        PptxPlan.Morph morph = PptxPlan.Morph.of(deck, 1, 2, 1280, null, null);
        Bitmap planMid = morph == null ? null : morph.frame(0.5f, null);
        Bitmap oldMid = PptxTransitions.morph(deck, 1, 2, 0.5f, 1280, null, null, null);
        double morphDiff = diff(planMid, oldMid);
        check("Morph із готових картинок — той самий кадр", morphDiff < 0.02,
            f("різниця посередині %.4f; картинок %d, щокадру %d", morphDiff, morph == null ? 0 : morph.spritePieces, morph == null ? 0 : morph.livePairs));

        // Швидкість: кадр із плану проти всього слайда щокадру (1280×720, як на Mac; і 1920×1080 — довідково).
        Bitmap[] reuse = {null, null};
        double whole = millis(() -> reuse[0] = deck.render(0, 1280, midState, null, reuse[0]));
        double planned = millis(() -> reuse[1] = fly.frame(midState, null, reuse[1]));
        int[] big = deck.size(PresentationPlayer.FRAME);
        PptxPlan.Step flyBig = PptxPlan.Step.of(deck, one, 1, big[0], big[1]);
        Bitmap[] reuseBig = {null, null};
        double whole1920 = millis(() -> reuseBig[0] = deck.render(0, PresentationPlayer.FRAME, midState, null, reuseBig[0]));
        double planned1920 = flyBig == null ? -1 : millis(() -> reuseBig[1] = flyBig.frame(midState, null, reuseBig[1]));
        check("Кадр кроку з плану не довший за 33 мс (30 кадрів на секунду)", planned < 33,
            f("1280×720: план %.1f мс, увесь слайд %.1f мс; 1920×1080: план %.1f мс (готувався %d мс), увесь слайд %.1f мс",
                planned, whole, planned1920, flyBig == null ? -1 : flyBig.buildMs, whole1920));
    }

    /// Середній час однієї роботи, мс: один прогрів і десять разів.
    private static double millis(Runnable work) {
        work.run();
        long t0 = System.nanoTime();
        for (int i = 0; i < 10; i++) work.run();
        return (System.nanoTime() - t0) / 1e6 / 10;
    }

    // MARK: Головний потік і вкладка «Презентація» (для перевірок у залі)

    private static MainActivity activity() {
        MainActivity a = MainActivity.self;
        if (a == null) throw new IllegalStateException("немає вікна програми");
        return a;
    }

    /// Зробити на головному потоці й дочекатися.
    private static void onMain(Runnable work) {
        java.util.concurrent.CountDownLatch done = new java.util.concurrent.CountDownLatch(1);
        activity().main.post(() -> {
            try {
                work.run();
            } finally {
                done.countDown();
            }
        });
        try {
            done.await(5, java.util.concurrent.TimeUnit.SECONDS);
        } catch (InterruptedException ignored) {
        }
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ignored) {
        }
    }

    /// Відкрити файл у вкладці «Презентація» і дочекатися, доки він відкриється.
    private static boolean open(String path) {
        MainActivity a = activity();
        String name = new File(path).getName();
        onMain(() -> {
            a.openTab(a.deck);
            a.deck.probe(path);
        });
        long until = android.os.SystemClock.uptimeMillis() + 20000;
        while (android.os.SystemClock.uptimeMillis() < until) {
            String[] now = {""};
            onMain(() -> now[0] = a.deck.openedName());
            if (now[0].equals(name)) return true;
            sleep(100);
        }
        return false;
    }

    /// Показати в залі сторінку (з 0) і дочекатися, доки вона там стане.
    private static boolean showPage(int page) {
        MainActivity a = activity();
        onMain(() -> a.deck.probePage(page));
        long until = android.os.SystemClock.uptimeMillis() + 10000;
        while (android.os.SystemClock.uptimeMillis() < until) {
            boolean[] live = {false};
            onMain(() -> live[0] = a.liveSource == a.deck && a.deck.pageIndex() == page && Stage.live != null);
            if (live[0]) return true;
            sleep(40);
        }
        return false;
    }

    private static int page() {
        int[] at = {-1};
        onMain(() -> at[0] = activity().deck.pageIndex());
        return at[0];
    }

    // MARK: У залі: кадри кроку й пересборки виводів

    /// Крок анімації в залі йде кадрами, а проміжні кадри не пересобирають виводи (лише кінцевий) — як на Mac.
    private static void hall(String path) {
        MainActivity a = activity();
        boolean savedEffects = PresentationPlayer.effects(), savedAuto = PresentationPlayer.autoAdvance();
        try {
            Prefs.put(PresentationPlayer.EFFECTS, true);
            if (!open(path) || !showPage(0)) {
                check("Пробна презентація показалась у залі", false, "не відкрилась чи не стала в зал");
                return;
            }
            sleep(2500);   // ефект зали й підготовка наступного кроку наперед
            int full0 = Stage.fullChanges, frames0 = Stage.frameChanges;
            Slide[] last = {Stage.live};
            int[] distinct = {0};
            long[] span = {0, 0};   // перший і останній кадр анімації, uptimeMillis
            long clicked = android.os.SystemClock.uptimeMillis();
            onMain(() -> a.stepLive(1));
            long until = clicked + 1500;
            while (android.os.SystemClock.uptimeMillis() < until) {
                onMain(() -> {
                    if (Stage.live != last[0]) {
                        last[0] = Stage.live;
                        if (Stage.live != null && Stage.live.frame) {
                            distinct[0]++;
                            long now = android.os.SystemClock.uptimeMillis();
                            if (span[0] == 0) span[0] = now;
                            span[1] = now;
                        }
                    }
                });
                sleep(8);
            }
            int rebuilds = Stage.fullChanges - full0, frames = Stage.frameChanges - frames0;
            check("Крок анімації йде кадрами в зал", frames >= 8,
                "за крок (0,5 с) у зал прийшло " + frames + " кадрів (побачено " + distinct[0] + "; чекали не менше восьми, як на Mac); перший кадр через "
                    + (span[0] == 0 ? -1 : span[0] - clicked) + " мс після клацання, кадри йшли " + (span[1] - span[0]) + " мс; кадр плану "
                    + a.deck.player.lastFrameMs + " мс");
            check("Проміжні кадри не пересобирають виводи", rebuilds <= 2 && frames >= 8,
                "повних змін зали за крок: " + rebuilds + " на " + frames + " кадрів (чекали не більше двох; проміжні кадри — лише в шари зали й NDI)");
            onMain(a::hideHall);
        } finally {
            Prefs.put(PresentationPlayer.EFFECTS, savedEffects);
            Prefs.put(PresentationPlayer.AUTO, savedAuto);
        }
    }

    // MARK: Правила показу з файла

    /// Які слайди побували у вкладці (номери з одиниці), поки не набереться `enough` чи не мине `ms`.
    private static List<Integer> visited(long ms, int enough) {
        List<Integer> seen = new ArrayList<>();
        long until = android.os.SystemClock.uptimeMillis() + ms;
        while (android.os.SystemClock.uptimeMillis() < until && seen.size() < enough) {
            int number = page() + 1;
            if (seen.isEmpty() || seen.get(seen.size() - 1) != number) seen.add(number);
            sleep(20);
        }
        return seen;
    }

    /// Правила показу з файла в залі: слайд міняється сам за своїм часом, схований минається, після останнього — перший
    /// (по колу); «Вручну» це вимикає; при вимкнених ефектах час слайдів усе одно діє. Пробний файл — tools/make-rules-pptx.py
    /// (чотири слайди, другий схований, у presProps — «по колу»; час слайда — як на Mac, 0,4 с, чи довший для емулятора).
    private static void rules(String path) throws Exception {
        Pptx parsed = new Pptx(new File(path));
        StringBuilder times = new StringBuilder();
        boolean sameTime = true;
        double first = parsed.slideData(0).transition.advanceAfter;
        for (int i = 0; i < parsed.count(); i++) {
            double t = parsed.slideData(i).transition.advanceAfter;
            times.append(i == 0 ? "" : ", ").append(f("%.1f", t));
            if (Math.abs(t - first) > 1e-6 || t <= 0) sameTime = false;
        }
        boolean ok = parsed.count() == 4 && parsed.show.loop && parsed.show.useTimings && parsed.hidden(1) && !parsed.hidden(0) && sameTime;
        check("Правила показу розібрано (по колу, час слайдів, схований слайд)", ok,
            "по колу: " + parsed.show.loop + ", час: " + parsed.show.useTimings + ", схований другий: " + parsed.hidden(1) + ", час слайдів: " + times);
        check("Навігація за правилами: далі минає схований, після останнього — перший",
            parsed.nextShown(0, true) == 2 && parsed.nextShown(3, true) == 0 && parsed.nextShown(3, false) == -1 && parsed.previousShown(2) == 0,
            "після 1 → " + (parsed.nextShown(0, true) + 1) + ", після 4 по колу → " + (parsed.nextShown(3, true) + 1) + ", без кола → " + parsed.nextShown(3, false)
                + ", перед 3 → " + (parsed.previousShown(2) + 1));
        parsed.close();
        long slideMs = Math.round(first * 1000);
        // На слайд: час слайда, ефект зали (700 мс за умовчанням) і запас на малювання під навантаженням.
        long perSlide = slideMs + Prefs.i("effectMs", HallView.DEFAULT_MS) + 2500;

        MainActivity a = activity();
        boolean savedEffects = PresentationPlayer.effects(), savedAuto = PresentationPlayer.autoAdvance();
        try {
            if (!open(path)) {
                check("Презентація з правилами показу відкривається", false, "не відкрилась за 20 с");
                return;
            }
            // Правила файла діють самі: 1 → 3 (2 схований) → 4 → 1 (по колу).
            Prefs.put(PresentationPlayer.EFFECTS, true);
            Prefs.put(PresentationPlayer.AUTO, true);
            boolean shown = showPage(0);
            boolean pending = false;
            String caption = "";
            long until = android.os.SystemClock.uptimeMillis() + perSlide;
            while (shown && android.os.SystemClock.uptimeMillis() < until && !pending) {
                boolean[] p = {false};
                String[] c = {""};
                onMain(() -> {
                    p[0] = a.deck.autoPending();
                    c[0] = a.deck.caption();
                });
                pending = p[0];
                caption = c[0];
                if (!pending) sleep(20);
            }
            List<Integer> order = visited(perSlide * 4, 4);
            check("Слайди йдуть самі за часом із файла, схований минається, по колу",
                pending && order.equals(java.util.Arrays.asList(1, 3, 4, 1)),
                "у залі побували " + order + " (чекали [1, 3, 4, 1]); таймер стояв: " + (pending ? "так" : "ні"));
            String marker = W.t("далі само через %d с");
            marker = marker.substring(0, marker.indexOf('%')).trim();
            check("Підпис каже, що слайд зміниться сам", caption.contains(marker), "«" + caption.replace('\n', ' ') + "»");
            onMain(a::hideHall);
            sleep(600);

            // «Вручну»: час слайдів не діє.
            Prefs.put(PresentationPlayer.AUTO, false);
            showPage(0);
            List<Integer> manualOrder = visited(slideMs + 2500, 2);
            boolean[] manualPending = {true};
            onMain(() -> manualPending[0] = a.deck.autoPending());
            check("«Вручну» — слайд стоїть, поки не клацнуть", manualOrder.equals(java.util.Collections.singletonList(1)) && !manualPending[0],
                "у залі побували " + manualOrder + " (чекали [1]); таймер: " + (manualPending[0] ? "стоїть" : "немає"));
            // Клацання «далі» вручну теж минає схований слайд.
            onMain(() -> a.stepLive(1));
            sleep(300);
            int afterClick = page() + 1;
            check("«Далі» минає схований слайд", afterClick == 3, "після клацання на слайді " + afterClick + " (чекали 3)");
            onMain(a::hideHall);
            sleep(600);

            // Ефекти вимкнено, правила файла — ні: слайди все одно йдуть за часом.
            Prefs.put(PresentationPlayer.EFFECTS, false);
            Prefs.put(PresentationPlayer.AUTO, true);
            showPage(0);
            List<Integer> plainOrder = visited(perSlide * 2, 2);
            check("Без ефектів час слайдів із файла теж діє", plainOrder.size() >= 2 && plainOrder.get(0) == 1 && plainOrder.get(1) == 3,
                "у залі побували " + plainOrder + " (чекали початок [1, 3])");
            onMain(a::hideHall);
        } finally {
            Prefs.put(PresentationPlayer.EFFECTS, savedEffects);
            Prefs.put(PresentationPlayer.AUTO, savedAuto);
        }
    }

    // MARK: Заміри

    private static void bench(String argument) throws Exception {
        int bar = argument.indexOf('|');
        String path = bar < 0 ? argument : argument.substring(0, bar);
        Pptx deck = new Pptx(new File(path));
        List<Integer> wanted = new ArrayList<>();
        if (bar >= 0) for (String part : argument.substring(bar + 1).split(",")) if (!part.trim().isEmpty()) wanted.add(Integer.parseInt(part.trim()));
        if (wanted.isEmpty()) for (int i = 1; i <= deck.count(); i++) wanted.add(i);
        int side = PresentationPlayer.FRAME;
        int[] size = deck.size(side);
        bench("файл", new File(path).getName() + ", слайдів " + deck.count() + ", кадр " + size[0] + "×" + size[1]);
        // Скільки коштує процесору одна картинка на весь кадр: непрозора, із прозорістю 0,5 і ще й зі зсувом на півточки
        // (на Mac CoreGraphics — 25 і 18–38 мс; звідти там відеокарта).
        {
            Bitmap layer = deck.render(0, side, null, null, null), frame = Bitmap.createBitmap(size[0], size[1], Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(frame);
            Paint p = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
            double opaque = millis(() -> c.drawBitmap(layer, 0, 0, null));
            p.setAlpha(128);
            double half = millis(() -> c.drawBitmap(layer, 0, 0, p));
            double shifted = millis(() -> c.drawBitmap(layer, 0.5f, 0.5f, p));
            bench("складання процесором", f("картинка на весь кадр: непрозора %.1f мс, з прозорістю 0,5 — %.1f мс, ще й зі зсувом на півточки — %.1f мс",
                opaque, half, shifted));
        }
        for (int number : wanted) {
            Pptx.SlideData slide = deck.slideData(number - 1);
            if (slide == null) continue;
            Bitmap[] reuse = {null, null};
            double still = millis(() -> reuse[0] = deck.render(number - 1, side, null, null, reuse[0]));
            bench("слайд " + number, f("нерухомий кадр %.1f мс", still));
            Map<Integer, double[]> frames = deck.frames(slide);
            for (int index = 0; index < Math.min(3, slide.timeline.steps.size()); index++) {
                double half = slide.timeline.steps.get(index).duration() / 2;
                PptxFx.Playback middle = PptxFx.state(slide.timeline, frames, index, index, half);
                double old = millis(() -> reuse[0] = deck.render(number - 1, side, middle, null, reuse[0]));
                PptxPlan.Step plan = PptxPlan.Step.of(deck, slide, index, size[0], size[1]);
                if (plan == null) continue;
                double planned = millis(() -> reuse[1] = plan.frame(middle, null, reuse[1]));
                PptxFx.Playback end = PptxFx.state(slide.timeline, frames, index, index, half * 2 + 1);
                Bitmap exact = deck.render(number - 1, side, PptxFx.state(slide.timeline, frames, index + 1, -1, 0), null, null);
                PptxFx.Playback early = PptxFx.state(slide.timeline, frames, index, index, half * 0.6);
                bench("слайд " + number + ", крок " + (index + 1), f("увесь слайд щокадру %.1f мс; план %.1f мс (готувався %d мс; картинок %d, щокадру %d, шарів %d); "
                        + "кінець: план проти точного %.4f; 30 %%: %.4f", old, planned, plan.buildMs, plan.sprites, plan.liveShapes, plan.stillLayers,
                    diff(plan.frame(end, null, null), exact), diff(plan.frame(early, null, null), deck.render(number - 1, side, early, null, null))));
                plan.release();
            }
            if (number > 1 && slide.transition.kind == PptxFx.Transition.MORPH) {
                int from = number - 2, to = number - 1;
                double old = millis(() -> reuse[0] = PptxTransitions.morph(deck, from, to, 0.5f, side, null, null, reuse[0]));
                PptxPlan.Morph morph = PptxPlan.Morph.of(deck, from, to, side, null, null);
                if (morph == null) continue;
                double planned = millis(() -> reuse[1] = morph.frame(0.5f, reuse[1]));
                StringBuilder diffs = new StringBuilder();
                for (float t : new float[] {0.25f, 0.5f, 0.75f}) {
                    diffs.append(diffs.length() == 0 ? "" : ", ").append(f("%.0f %% — %.4f", t * 100, diff(morph.frame(t, null), PptxTransitions.morph(deck, from, to, t, side, null, null, null))));
                }
                bench("morph " + (number - 1) + "→" + number, f("старий кадр %.1f мс; план %.1f мс (готувався %d мс; картинок %d, щокадру пар %d); план проти старого: %s",
                    old, planned, morph.buildMs, morph.spritePieces, morph.livePairs, diffs));
                morph.release();
            }
        }
        deck.close();
    }

    private static void bench(String name, String detail) {
        try {
            Log.i("SlovoProbe", new JSONObject().put("fxbench", name).put("detail", detail).toString());
        } catch (Exception ignored) { }
    }

    // MARK: Таблиці, діаграми й SmartArt

    /// Перевірка таблиць, діаграм і SmartArt на пробній презентації `tools/make-graphics-pptx.py` (8 слайдів) — ті самі
    /// десять пунктів і допуски, що й на Mac (`PPTXGraphicsCheck.swift`, `slovo-scan --pptx-graphics`) і Windows. Рядки
    /// JSON з міткою SlovoProbe: {"gfxcheck": назва, "ok", "detail"}, наприкінці {"gfxcheckDone", "passed", "failed"}.
    /// Слайди лягають картинками 1920 у теку програми: gfx-slide-01.png … gfx-slide-08.png (їх забирає скрипт).
    ///
    ///   adb shell am start -n ua.church.slovo.android/.MainActivity --es probe "gfxcheck:/шлях/graphics.pptx"
    static void graphics(String path) {
        new Thread(() -> {
            int[] count = {0, 0};
            try {
                Pptx deck = new Pptx(new File(path));
                for (Object[] r : graphicsBody(deck)) {
                    boolean ok = (Boolean) r[1];
                    count[ok ? 0 : 1]++;
                    Log.i("SlovoProbe", new JSONObject().put("gfxcheck", r[0]).put("ok", ok).put("detail", r[2]).toString());
                }
                // Скільки фігур дав кожен слайд — для звірки з Mac і Windows (там ті самі числа).
                org.json.JSONArray counts = new org.json.JSONArray();
                for (int i = 0; i < deck.count(); i++) counts.put(deck.slideData(i).shapes.size());
                Log.i("SlovoProbe", new JSONObject().put("gfxshapes", counts).toString());
                File folder = App.I.getExternalFilesDir(null);
                for (int i = 0; i < deck.count(); i++) {
                    Bitmap b = deck.render(i, 1920, null, null, null);
                    try (java.io.FileOutputStream out = new java.io.FileOutputStream(new File(folder, "gfx-slide-0" + (i + 1) + ".png"))) {
                        b.compress(Bitmap.CompressFormat.PNG, 100, out);
                    }
                }
                deck.close();
            } catch (Throwable e) {
                count[1]++;
                try {
                    Log.i("SlovoProbe", new JSONObject().put("gfxcheck", "Перевірка не дійшла до кінця").put("ok", false).put("detail", e.toString()).toString());
                } catch (Exception ignored) { }
            }
            try {
                Log.i("SlovoProbe", new JSONObject().put("gfxcheckDone", true).put("passed", count[0]).put("failed", count[1]).toString());
            } catch (Exception ignored) { }
        }, "slovo-gfxcheck").start();
    }

    private static boolean near(Integer color, int hex, double tolerance) {
        if (color == null) return false;
        return Math.abs(Color.red(color) - ((hex >> 16) & 0xFF)) <= tolerance * 255 + 1e-9
            && Math.abs(Color.green(color) - ((hex >> 8) & 0xFF)) <= tolerance * 255 + 1e-9
            && Math.abs(Color.blue(color) - (hex & 0xFF)) <= tolerance * 255 + 1e-9;
    }

    private static boolean near(Integer color, int hex) { return near(color, hex, 3.0 / 255); }

    private static String hex(Integer color) {
        return color == null ? "—" : String.format(java.util.Locale.ROOT, "%02X%02X%02X", Color.red(color), Color.green(color), Color.blue(color));
    }

    private static Integer fillColor(Pptx.Shape s) { return s != null && s.fill.kind == Pptx.FILL_SOLID ? s.fill.color : null; }

    private static String text(Pptx.Shape s) {
        StringBuilder b = new StringBuilder();
        for (Pptx.Para p : s.paragraphs) for (Pptx.Run r : p.runs) b.append(r.text);
        return b.toString();
    }

    private static Pptx.Shape shape(Pptx.SlideData slide, String wanted) {
        for (Pptx.Shape s : slide.shapes) if (text(s).equals(wanted)) return s;
        return null;
    }

    private static int vertices(Pptx.Shape s) { return s.points == null ? 0 : s.points.length / 2; }

    /// Площа многокутника в EMU² (шнурування).
    private static double area(Pptx.Shape s, double cw, double ch) {
        int n = vertices(s);
        if (n < 3) return 0;
        double sum = 0;
        for (int i = 0; i < n; i++) {
            int j = (i + 1) % n;
            double ax = (s.frame.left + s.points[i * 2] * s.frame.width()) * cw, ay = (s.frame.top + s.points[i * 2 + 1] * s.frame.height()) * ch;
            double bx = (s.frame.left + s.points[j * 2] * s.frame.width()) * cw, by = (s.frame.top + s.points[j * 2 + 1] * s.frame.height()) * ch;
            sum += ax * by - bx * ay;
        }
        return Math.abs(sum) / 2;
    }

    private static Integer pixel(Bitmap b, double fx, double fy) {
        if (b == null) return null;
        int x = (int) (fx * b.getWidth()), y = (int) (fy * b.getHeight());
        if (x < 0 || y < 0 || x >= b.getWidth() || y >= b.getHeight()) return null;
        return b.getPixel(x, y);
    }

    private static String f(String format, Object... args) { return String.format(java.util.Locale.ROOT, format, args); }

    static List<Object[]> graphicsBody(Pptx deck) {
        List<Object[]> results = new ArrayList<>();
        if (deck.count() < 8) {
            results.add(new Object[] {"Пробна презентація має 8 слайдів", false, "слайдів " + deck.count()});
            return results;
        }
        double cw = deck.canvasW, ch = deck.canvasH;
        Pptx.SlideData[] slides = new Pptx.SlideData[8];
        for (int i = 0; i < 8; i++) slides[i] = deck.slideData(i);

        // 1. Таблиця зі стилем.
        {
            Pptx.SlideData slide = slides[0];
            Pptx.Shape head = shape(slide, "Служіння"), band1 = shape(slide, "Недільне зібрання"), band2 = shape(slide, "Молодіжне");
            double headWidth = head == null ? 0 : head.frame.width(), expectedWidth = (3_000_000.0 + 2_600_000) / cw;
            Pptx.Run headRun = head == null || head.paragraphs.isEmpty() || head.paragraphs.get(0).runs.isEmpty() ? null : head.paragraphs.get(0).runs.get(0);
            int lines = 0;
            for (Pptx.Shape s : slide.shapes) if (s.outline == Pptx.LINE && near(s.strokeColor, 0xFFFFFF)) lines++;
            Integer b1 = fillColor(band1), b2 = fillColor(band2);
            boolean lighter = (b2 == null ? 0 : Color.red(b2)) > (b1 == null ? 255 : Color.red(b1));
            boolean ok = near(fillColor(head), 0x4472C4) && Math.abs(headWidth - expectedWidth) < 0.001 && headRun != null && near(headRun.color, 0xFFFFFF)
                && headRun.bold && near(b1, 0xC7D1EB, 12.0 / 255) && lighter && lines >= 10;
            results.add(new Object[] {"Таблиця зі стилем: шапка, злиття, смуги", ok,
                "шапка " + hex(fillColor(head)) + " ширина " + f("%.4f (чекали %.4f)", headWidth, expectedWidth) + ", текст шапки " + hex(headRun == null ? null : headRun.color)
                    + " жирний: " + (headRun != null && headRun.bold ? "так" : "ні") + "; смуга 1 " + hex(b1) + ", смуга 2 " + hex(b2) + "; білих меж " + lines});
        }

        // 2. Таблиця без стилю.
        {
            Pptx.SlideData slide = slides[1];
            Pptx.Shape total = shape(slide, "Підсумок"), rowA = shape(slide, "Ряд A"), two = shape(slide, "2");
            List<Pptx.Shape> black = new ArrayList<>();
            for (Pptx.Shape s : slide.shapes) if (s.outline == Pptx.LINE && near(s.strokeColor, 0x000000)) black.add(s);
            boolean width = !black.isEmpty() && Math.abs(black.get(0).strokeWidth - 19050 / ch) < 1e-6;
            String twoAlign = two == null || two.paragraphs.isEmpty() ? "—" : two.paragraphs.get(0).align;
            boolean ok = near(fillColor(total), 0xC00000) && total != null && Math.abs(total.frame.width() - 9_600_000 / cw) < 0.001
                && rowA != null && Math.abs(rowA.frame.height() - 1_600_000 / ch) < 0.001 && "center".equals(rowA.anchor)
                && two != null && "bottom".equals(two.anchor) && "right".equals(twoAlign) && black.size() >= 16 && width;
            results.add(new Object[] {"Таблиця без стилю: свої заливки, межі, об'єднання", ok,
                "«Підсумок» " + hex(fillColor(total)) + " ширина " + f("%.4f", total == null ? 0 : total.frame.width()) + ", «Ряд A» висота "
                    + f("%.4f", rowA == null ? 0 : rowA.frame.height()) + " (" + (rowA == null ? "—" : rowA.anchor) + "), «2» " + (two == null ? "—" : two.anchor) + "/" + twoAlign
                    + "; чорних меж " + black.size()});
        }

        // 3. Стовпчаста діаграма.
        {
            Pptx.SlideData slide = slides[2];
            List<Pptx.Shape> blue = new ArrayList<>();
            // Квадратик легенди — теж синій прямокутник; стовпці від нього відрізняє висота.
            for (Pptx.Shape s : slide.shapes) if (s.outline == Pptx.RECT && near(fillColor(s), 0x4472C4) && s.paragraphs.isEmpty() && s.frame.height() > 0.03) blue.add(s);
            java.util.Collections.sort(blue, (a, b) -> Float.compare(a.frame.left, b.frame.left));
            double ratio = blue.size() == 4 && blue.get(0).frame.height() > 0 ? blue.get(3).frame.height() / (double) blue.get(0).frame.height() : 0;
            java.util.Set<String> texts = new java.util.HashSet<>();
            for (Pptx.Shape s : slide.shapes) texts.add(text(s));
            List<String> missing = new ArrayList<>();
            for (String w : new String[] {"Відвідуваність за місяцями", "Січень", "Квітень", "180", "165", "Присутні", "Нові", "Діти"}) if (!texts.contains(w)) missing.add(w);
            boolean sameBottom = blue.size() == 4;
            for (Pptx.Shape s : blue) if (Math.abs(s.frame.bottom - blue.get(0).frame.bottom) > 1e-6) sameBottom = false;
            results.add(new Object[] {"Стовпчаста діаграма: висоти за кешем значень", blue.size() == 4 && Math.abs(ratio - 165.0 / 120) < 0.005 && sameBottom && missing.isEmpty(),
                "синіх стовпців " + blue.size() + ", висота 165/120 = " + f("%.4f (чекали %.4f)", ratio, 165.0 / 120) + ", спільна основа: " + (sameBottom ? "так" : "ні")
                    + "; бракує підписів: " + (missing.isEmpty() ? "—" : PptxCharts.join(", ", missing))});
        }

        // 4. Лінії з маркерами й складена гістограма.
        {
            Pptx.SlideData slide = slides[3];
            int lineCount = 0;
            boolean blueLine = false, orangeLine = false;
            double markerHeight = 6 * 12_700 / ch;
            int circles = 0, diamonds = 0;
            List<Pptx.Shape> stacked = new ArrayList<>();
            for (Pptx.Shape s : slide.shapes) {
                if (s.outline == Pptx.POLYGON && !s.closed) {
                    lineCount++;
                    if (near(s.strokeColor, 0x4472C4)) blueLine = true;
                    if (near(s.strokeColor, 0xED7D31)) orangeLine = true;
                }
                // Маркери рядів — 8 пт; у легенді маркер менший (5 пт), його не рахуємо.
                if (s.outline == Pptx.ELLIPSE && near(fillColor(s), 0x4472C4) && s.frame.height() > markerHeight) circles++;
                if (s.outline == Pptx.POLYGON && s.closed && vertices(s) == 4 && near(fillColor(s), 0xED7D31) && s.frame.height() > markerHeight) diamonds++;
                if (s.outline == Pptx.RECT && s.paragraphs.isEmpty() && s.frame.left > 0.5) stacked.add(s);
            }
            // Складена: стовпці «А» (4,3 + 2,4 + 2,0) стоять один на одному.
            float minLeft = Float.MAX_VALUE;
            for (Pptx.Shape s : stacked) minLeft = Math.min(minLeft, s.frame.left);
            List<Pptx.Shape> columnA = new ArrayList<>();
            for (Pptx.Shape s : stacked) if (Math.abs(s.frame.left - minLeft) < 1e-6) columnA.add(s);
            java.util.Collections.sort(columnA, (a, b) -> Float.compare(b.frame.bottom, a.frame.bottom));
            boolean touching = columnA.size() == 3 && Math.abs(columnA.get(0).frame.top - columnA.get(1).frame.bottom) < 1e-6
                && Math.abs(columnA.get(1).frame.top - columnA.get(2).frame.bottom) < 1e-6;
            double proportion = columnA.size() == 3 ? columnA.get(0).frame.height() / (double) columnA.get(2).frame.height() : 0;
            boolean themeColors = columnA.size() == 3 && near(fillColor(columnA.get(0)), 0x4472C4) && near(fillColor(columnA.get(1)), 0xED7D31) && near(fillColor(columnA.get(2)), 0xA5A5A5);
            results.add(new Object[] {"Лінії з маркерами й складена гістограма", blueLine && orangeLine && circles == 4 && diamonds == 4 && touching
                && Math.abs(proportion - 4.3 / 2.0) < 0.005 && themeColors,
                "ламаних " + lineCount + " (синя " + (blueLine ? "є" : "немає") + ", помаранчева " + (orangeLine ? "є" : "немає") + "), кружечків " + circles + ", ромбів " + diamonds
                    + "; стовпець «А»: частин " + columnA.size() + ", стик: " + (touching ? "так" : "ні") + ", 4,3/2,0 = " + f("%.4f", proportion)
                    + ", кольори теми: " + (themeColors ? "так" : "ні")});
        }

        // 5. Кругова.
        List<Pptx.Shape> sectors = new ArrayList<>();
        {
            Pptx.SlideData slide = slides[4];
            for (Pptx.Shape s : slide.shapes) if (s.outline == Pptx.POLYGON && s.closed && vertices(s) > 8) sectors.add(s);
            double total = 0;
            double[] areas = new double[sectors.size()];
            for (int i = 0; i < areas.length; i++) { areas[i] = area(sectors.get(i), cw, ch); total += areas[i]; }
            double[] expected = {0.45, 0.25, 0.15, 0.10, 0.05};
            int[] colors = {0x4472C4, 0xED7D31, 0xA5A5A5, 0xFFC000, 0x5B9BD5};
            boolean sharesOK = sectors.size() == 5, colorsOK = sectors.size() == 5;
            StringBuilder shares = new StringBuilder();
            for (int i = 0; i < areas.length; i++) {
                double share = total > 0 ? areas[i] / total : 0;
                shares.append(i > 0 ? " " : "").append(f("%.3f", share));
                if (i < 5 && Math.abs(share - expected[i]) >= 0.004) sharesOK = false;
                if (i < 5 && !near(fillColor(sectors.get(i)), colors[i])) colorsOK = false;
            }
            java.util.Set<String> texts = new java.util.HashSet<>();
            for (Pptx.Shape s : slide.shapes) texts.add(text(s));
            List<String> missing = new ArrayList<>();
            for (String w : new String[] {"45%", "25%", "15%", "10%", "5%", "Десятина", "Інше"}) if (!texts.contains(w)) missing.add(w);
            results.add(new Object[] {"Кругова діаграма: частки за значеннями", sharesOK && colorsOK && missing.isEmpty(),
                "секторів " + sectors.size() + ", частки " + shares + ", кольори: " + (colorsOK ? "так" : "ні") + ", бракує підписів: " + (missing.isEmpty() ? "—" : PptxCharts.join(", ", missing))});
        }

        // 6–7. SmartArt.
        {
            Pptx.SlideData slide = slides[5];
            List<Pptx.Shape> blocks = new ArrayList<>();
            int arrows = 0;
            for (Pptx.Shape s : slide.shapes) {
                if (s.outline == Pptx.ROUND) blocks.add(s);
                if (s.outline == Pptx.POLYGON && vertices(s) == 7) arrows++;
            }
            List<String> colors = new ArrayList<>();
            for (Pptx.Shape s : blocks) colors.add(hex(fillColor(s)));
            int words = 0;
            boolean white = true;
            for (String w : new String[] {"Слухати", "Вірити", "Жити"}) {
                Pptx.Shape s = shape(slide, w);
                if (s == null) continue;
                words++;
                if (!near(s.paragraphs.get(0).runs.get(0).color, 0xFFFFFF)) white = false;
            }
            boolean ok = blocks.size() == 3 && near(fillColor(blocks.get(0)), 0x4472C4) && near(fillColor(blocks.get(1)), 0xED7D31)
                && near(fillColor(blocks.get(2)), 0x70AD47) && arrows == 2 && words == 3 && white;
            results.add(new Object[] {"SmartArt: блоки й стрілки зі знімка drawing", ok,
                "блоків " + blocks.size() + " (" + PptxCharts.join(", ", colors) + "), стрілок " + arrows + ", написів " + words + ", білі: " + (white ? "так" : "ні")});

            List<String> names = new ArrayList<>();
            for (Pptx.Shape s : slides[6].shapes) if (s.outline == Pptx.ROUND) names.add(text(s));
            results.add(new Object[] {"SmartArt без знімка: ряд блоків за моделлю даних", names.equals(java.util.Arrays.asList("Один", "Два", "Три", "Чотири")),
                "блоків " + names.size() + ": " + PptxCharts.join(", ", names)});
        }

        // 8. Група з масштабом.
        {
            Pptx.SlideData slide = slides[7];
            Pptx.Shape left = shape(slide, "Ліво");
            double expected = 1_500_000.0 * (7_400_000.0 / 8_400_000.0) / cw;
            int bars = 0;
            for (Pptx.Shape s : slide.shapes) if (near(fillColor(s), 0x70AD47) && s.outline == Pptx.RECT) bars++;
            double got = left == null ? 0 : left.frame.width();
            results.add(new Object[] {"Група: таблиця в масштабі, смугова діаграма", Math.abs(got - expected) < 0.0005 && bars == 3,
                "клітинка «Ліво» " + f("%.4f (чекали %.4f)", got, expected) + ", зелених смуг " + bars});
        }

        // 9. Анімація: частини таблиці й діаграми — одна фігура з номером кадра.
        {
            Pptx.SlideData slide = slides[2];
            int parts = 0;
            for (Pptx.Shape s : slide.shapes) if (s.ancestry.contains(2)) parts++;
            double[] frame = deck.frames(slide).get(2);
            if (frame == null) frame = new double[] {0, 0, 0, 0};
            double cx = 609_600 / cw, cy = 1_000_000 / ch, cwid = 10_972_800 / cw, chei = 5_600_000 / ch;
            boolean inside = frame[0] >= cx - 0.001 && frame[1] >= cy - 0.001 && frame[0] + frame[2] <= cx + cwid + 0.001 && frame[1] + frame[3] <= cy + chei + 0.001
                && frame[2] > cwid * 0.8;
            results.add(new Object[] {"Ефект на кадр діє на всі частини діаграми", parts == slide.shapes.size() - 1 && inside,
                "частин із номером кадра " + parts + " з " + (slide.shapes.size() - 1) + ", рамка анімації " + f("%.3f,%.3f %.3f×%.3f", frame[0], frame[1], frame[2], frame[3])});
        }

        // 10. Пікселі готових кадрів (Android малює колір файла точно — порівнюємо з самим 4472C4).
        {
            Bitmap table = deck.render(0, 1280, null, null, null);
            Integer headPixel = pixel(table, (914_400 + 1_000_000) / cw, (1_300_000 + 600_000) / ch);
            Bitmap pie = deck.render(4, 1280, null, null, null);
            Integer piePixel = null;
            if (!sectors.isEmpty()) {
                float l = Float.MAX_VALUE, t = Float.MAX_VALUE, r = -Float.MAX_VALUE, b = -Float.MAX_VALUE;
                for (Pptx.Shape s : sectors) { l = Math.min(l, s.frame.left); t = Math.min(t, s.frame.top); r = Math.max(r, s.frame.right); b = Math.max(b, s.frame.bottom); }
                double centerX = (l + r) / 2.0, centerY = (t + b) / 2.0;
                // Перший сектор (45 %) іде від 12 години за стрілкою: середина — 81°.
                double angle = (81.0 - 90) * Math.PI / 180, radius = (b - t) / 2.0 * 0.35;
                piePixel = pixel(pie, centerX + radius * Math.cos(angle) * ch / cw, centerY + radius * Math.sin(angle));
            }
            Bitmap art = deck.render(5, 1280, null, null, null);
            Integer artPixel = pixel(art, (609_600 + 300_000) / cw, (1_500_000 + 900_000) / ch);
            results.add(new Object[] {"Кадр: шапка таблиці, сектор і блок SmartArt мають свої кольори",
                near(headPixel, 0x4472C4, 6.0 / 255) && near(piePixel, 0x4472C4, 6.0 / 255) && near(artPixel, 0x4472C4, 6.0 / 255),
                "шапка " + hex(headPixel) + ", сектор " + hex(piePixel) + ", блок " + hex(artPixel) + " (чекали 4472C4)"});
        }
        return results;
    }

    private static Bitmap frame(Bitmap old, Bitmap neu, PptxFx.Transition t, float progress, int[] size) {
        Bitmap b = Bitmap.createBitmap(size[0], size[1], Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        c.drawColor(Color.BLACK);
        PptxTransitions.frame(c, size[0], size[1], old, neu, t, progress);
        return b;
    }

    /// Частка чорного в кадрі маски (старе — біле, нове — чорне).
    private static double black(PptxFx.Mask mask, float progress) {
        Bitmap b = maskFrame(mask, progress);
        int black = 0, total = 0;
        for (int y = 0; y < b.getHeight(); y += 3) {
            for (int x = 0; x < b.getWidth(); x += 3) {
                total++;
                if (Color.red(b.getPixel(x, y)) < 128) black++;
            }
        }
        return total == 0 ? 0 : (double) black / total;
    }

    private static Bitmap maskFrame(PptxFx.Mask mask, float progress) {
        int w = 160, h = 90;
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        c.drawColor(Color.WHITE);
        Path region = PptxMasks.region(mask, progress, new RectF(0, 0, w, h));
        Paint p = new Paint();
        p.setColor(Color.BLACK);
        c.save();
        c.clipPath(region);
        c.drawRect(0, 0, w, h, p);
        c.restore();
        return b;
    }

    /// {центр чорний?, кут чорний?} на кадрі маски.
    private static int[] corners(PptxFx.Mask mask, float progress) {
        Bitmap b = maskFrame(mask, progress);
        return new int[] {Color.red(b.getPixel(b.getWidth() / 2, b.getHeight() / 2)) < 128 ? 1 : 0, Color.red(b.getPixel(3, 3)) < 128 ? 1 : 0};
    }

    /// Середня різниця двох кадрів, 0…1.
    static double diff(Bitmap a, Bitmap b) {
        if (a == null || b == null || a.getWidth() != b.getWidth() || a.getHeight() != b.getHeight()) return 1;
        long sum = 0;
        int count = 0;
        for (int y = 0; y < a.getHeight(); y += 3) {
            for (int x = 0; x < a.getWidth(); x += 3) {
                int p = a.getPixel(x, y), q = b.getPixel(x, y);
                sum += Math.abs(Color.red(p) - Color.red(q)) + Math.abs(Color.green(p) - Color.green(q)) + Math.abs(Color.blue(p) - Color.blue(q));
                count++;
            }
        }
        return count == 0 ? 0 : sum / (3.0 * 255 * count);
    }
}
