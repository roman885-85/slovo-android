package ua.church.slovo.android;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.SystemClock;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/// Показ презентації з тим, що PowerPoint робить у часі: перехід між слайдами, анімація об'єктів за клацаннями,
/// вставлені звук і відео, зміна слайдів за часом із файла. Перенесено зі «Слова» для Mac (PresentationPlayer.swift).
///
/// Зал отримує готові кадри тією самою дорогою, що й нерухома сторінка: слайд-кадр у `Stage` (`Stage.update`).
/// Тому анімація одразу йде і на екран по кабелю, і в монітор у вікні, і в NDI, і в потік H.264 — нових вікон
/// чи шарів немає. Кадри малюються поза головним потоком (тридцять на секунду): крок анімації й morph — з готових
/// шарів і картинок фігур (`PptxPlan`); наступний крок і перетікання до наступного слайда готуються заздалегідь, поки
/// слайд стоїть. Два кадри в роботі одночасно (наступний малюється, поки попередній іде в зал); якщо малювання не
/// встигає, зайвий кадр просто пропускається: час іде за годинником, а не за кількістю кадрів.
///
/// Перемикачі у вкладці «Презентація»: «Ефекти» (вимкнено — нерухомі сторінки, як раніше) і «Вручну» (час слайдів і
/// повтор по колу з файла не діють — слайди міняються лише клацанням). Слайд без переходу, без кроків анімації, без
/// вставленого медіа й без часу показу іде старою дорогою.
final class PresentationPlayer implements Stage.Listener {

    static final String EFFECTS = "pptxEffects", AUTO = "pptxAuto";

    static boolean effects() { return Prefs.b(EFFECTS, true); }

    /// Час слайдів і повтор по колу з файла діють (перемикач «Вручну» вимкнено). Налаштування те саме, що колись
    /// у «Автопереходу», — тож вибір людини зберігся.
    static boolean autoAdvance() { return Prefs.b(AUTO, true); }

    /// Перемикач «Вручну»: слайди міняються лише клацанням.
    static boolean manual() { return !autoAdvance(); }

    /// Чи діє в цьому файлі час слайдів: «Вручну» вимкнено і в самому файлі не сказано «вручну» (`useTimings="0"`).
    static boolean usesTimings(Pptx deck) { return autoAdvance() && deck.show.useTimings; }

    /// Чи йде показ по колу: так сказано у файлі (цикл чи кіоск) і «Вручну» вимкнено.
    static boolean loops(Pptx deck) { return autoAdvance() && deck.show.loop; }

    /// Довша сторона кадру: як у нерухомої сторінки в залі.
    static final int FRAME = 1920;
    private static final int PERIOD_MS = 33, WATCH_MS = 40;
    /// Скільки кадрів малюється одночасно: два — наступний уже малюється, поки попередній іде в зал (по одному виходило
    /// помітно менше тридцяти на секунду: потік кадрів чекав головного).
    private static final int IN_FLIGHT = 2;
    private static final int TRANSITION = 0, STEP = 1, WATCH = 2;

    /// Чи слайду потрібен програвач: перехід, кроки анімації, вставлене медіа чи зміна за часом.
    static boolean wants(Pptx deck, int index) {
        if (deck == null) return false;
        Pptx.SlideData slide = deck.slideData(index);
        if (slide == null) return false;
        // Слайд зі зміною за часом: сам він може нічого не малювати, але гортатися за таймером має — і тоді, коли
        // ефекти вимкнено (час слайдів — правило показу, а не ефект).
        if (usesTimings(deck) && slide.transition.hasAdvance()) return true;
        if (!effects()) return false;
        if (!slide.transition.isInstant() || !slide.timeline.steps.isEmpty()) return true;
        for (Pptx.Shape shape : slide.shapes) if (shape.media != null) return true;
        return false;
    }

    /// Слайд зібраний: усі кроки анімації виконано. Так він встає, коли на нього повернулися стрілкою «назад».
    static Bitmap finished(Pptx deck, int index, int maxSide) {
        Pptx.SlideData slide = deck.slideData(index);
        if (slide == null) return null;
        PptxFx.Playback state = PptxFx.state(slide.timeline, deck.frames(slide), slide.timeline.steps.size(), -1, 0);
        return deck.render(index, maxSide, state, null, null);
    }

    /// Початковий вигляд слайда в залі: об'єкти, що з'являються ефектом, ще не видно; значок звуку схований.
    /// Ефекти вимкнено — слайд одразу зібраний (лишився час слайдів, а кроків не буде).
    static Bitmap start(Pptx deck, int index, int maxSide) {
        Pptx.SlideData slide = deck.slideData(index);
        if (slide == null) return null;
        PptxFx.Playback state = PptxFx.state(slide.timeline, deck.frames(slide), effects() ? 0 : slide.timeline.steps.size(), -1, 0);
        return deck.render(index, maxSide, state, null, null);
    }

    // MARK: Стан

    private final Handler main = new Handler(Looper.getMainLooper());
    private HandlerThread thread;
    private Handler worker;

    /// Зміна слайда за часом із файла: просить «далі» (як клацання).
    Runnable onAdvanceRequest;
    /// Таймер зміни за часом поставлено чи знято — підпис під слайдом каже, коли слайд зміниться сам.
    Runnable onAutoChange;
    /// Коли слайд зміниться сам (`uptimeMillis`); 0 — чекає клацання.
    private long autoDeadline;
    /// Лічильник того, що показано: точний кадр, домальований у фоні для старого стану, у зал не йде.
    private int epoch;

    private Pptx deck;
    private int index, completed;
    private String label = "";
    /// Останнє, що віддав цей програвач залу: якщо там уже щось інше, усе зупиняється.
    private Slide lastDelivered;
    private Bitmap lastBitmap;

    private final Map<Integer, PptxMedia> embedded = new ConcurrentHashMap<>();
    private final Runnable autoTick = this::autoTick;
    private final Runnable guard = this::guardCheck;
    private final Bitmap[] ring = new Bitmap[5];
    private int ringAt;

    /// Довша сторона кадрів анімації зараз: на слабкому пристрої, де кадр 1920 не встигає за 55 мс, зменшується
    /// (1920 → 1280 → 960), а коли малювання знову встигає — вертається. Остаточна картинка слайда завжди FRAME.
    volatile int side = FRAME;
    private double averageMs;

    /// Лічильники для перевірок.
    volatile int framesDelivered;
    volatile int transitionsRun, stepsRun;
    volatile String lastKind = "";

    PresentationPlayer() {
        Stage.add(this);
    }

    int playingMediaCount() {
        int n = 0;
        for (PptxMedia item : embedded.values()) if (item.isPlaying()) n++;
        return n;
    }

    int videoFrames() {
        int n = 0;
        for (PptxMedia item : embedded.values()) n += (int) item.frames();
        return n;
    }

    String mediaProblem() {
        StringBuilder b = new StringBuilder();
        for (PptxMedia item : embedded.values()) if (!item.problem.isEmpty()) b.append(item.problem).append(' ');
        if (!PptxMedia.failure.isEmpty()) b.append("open: ").append(PptxMedia.failure);
        return b.toString().trim();
    }

    /// Для перевірок: що кажуть вставлені медіа (відео: скільки кадрів прийшло від відеокарти і що з ними).
    String mediaDiag() {
        StringBuilder b = new StringBuilder();
        for (Map.Entry<Integer, PptxMedia> item : embedded.entrySet()) b.append(item.getKey()).append(':').append(item.getValue().diag()).append(' ');
        return b.toString().trim();
    }

    int index() { return index; }

    int completed() { return completed; }

    boolean busy() { return job != null; }

    boolean hasDeck() { return deck != null; }

    /// Коли слайд у залі зміниться сам (`uptimeMillis`); 0 — таймера немає.
    long autoDeadline() { return autoDeadline; }

    /// Чи стоїть у залі те, що віддав цей програвач.
    boolean holding() { return deck != null && lastDelivered != null && Stage.live == lastDelivered; }

    private Pptx.SlideData data() { return deck == null ? null : deck.slideData(index); }

    private Handler worker() {
        if (worker == null) {
            thread = new HandlerThread("slovo-pptx-frames", android.os.Process.THREAD_PRIORITY_DISPLAY);
            thread.start();
            worker = new Handler(thread.getLooper());
        }
        return worker;
    }

    // MARK: Показати слайд

    /// Перехід слайда кадрами — від того, що зараз у залі. `false` — власного переходу немає (чи нічого в залі):
    /// тоді слайд ставить сам зал, як налаштовано в програмі, і далі працює `presentStill`.
    /// `target` — уже готовий початковий вигляд слайда (вкладка тримає його про запас), щоб не малювати вдруге.
    boolean presentTransition(Pptx d, int at, String text, Slide before, Bitmap target) {
        Pptx.SlideData slide = d.slideData(at);
        // Ефекти вимкнено — слайд одразу зібраний, без переходу й кроків (лише час слайдів).
        if (slide == null || !effects() || slide.transition.isInstant()) return false;
        if (before == null || before.kind == Slide.BLANK || before.isMedia()) return false;

        // Попередній слайд цього ж файла (для morph) і його стан на мить, коли ми з нього йдемо.
        boolean sameHall = deck != null && before == lastDelivered;
        final Pptx prevDeck = sameHall ? deck : null;
        final int prevIndex = index, prevCompleted = completed;
        // Кадр із «кільця» невдовзі буде перемальований наступними кадрами — для переходу беремо його копію.
        final Bitmap prevBitmap = sameHall && prevDeck == d && lastBitmap != null && !lastBitmap.isRecycled()
            ? (inRing(lastBitmap) ? lastBitmap.copy(Bitmap.Config.ARGB_8888, false) : lastBitmap) : null;
        final PptxFx.Playback prevState;
        if (prevDeck != null && prevDeck.slideData(prevIndex) != null) {
            Pptx.SlideData prev = prevDeck.slideData(prevIndex);
            prevState = PptxFx.state(prev.timeline, prevDeck.frames(prev), prevCompleted, -1, 0);
        } else {
            prevState = null;
        }

        begin(d, at, text);
        lastDelivered = before;
        lastBitmap = prevBitmap;

        final PptxFx.Transition tr = slide.transition;
        final boolean morph = tr.kind == PptxFx.Transition.MORPH && prevDeck == d && d.slideData(prevIndex) != null;
        final PptxFx.Transition effective;
        if (tr.kind == PptxFx.Transition.MORPH && !morph) {
            effective = new PptxFx.Transition();
            effective.kind = PptxFx.Transition.FADE;
            effective.duration = tr.duration;
        } else {
            effective = tr;
        }
        final int[] size = d.size(FRAME);
        final PptxFx.Playback nextState = PptxFx.state(slide.timeline, d.frames(slide), 0, -1, 0);
        final Bitmap[] images = new Bitmap[2];   // старий і новий кадри (готуються на потоці кадрів)
        // Перетікання: готове заздалегідь, якщо слайд постояв; ні — складається на потоці «наперед», а кадри тим часом
        // ідуть старим способом (зал не чекає), і щойно план готовий — з нього.
        final int planSide = side;
        final java.util.concurrent.FutureTask<Object> plan = morph
            ? plan(key(d, "morph", prevIndex, prevCompleted, at, planSide), () -> PptxPlan.Morph.of(d, prevIndex, at, planSide, prevState, nextState), true)
            : null;
        Job j = new Job(TRANSITION, Math.max(0.05, tr.duration));
        j.prepare = () -> {
            images[1] = target != null && !target.isRecycled() ? target : d.render(at, FRAME, nextState, null, null);
            if (!morph) images[0] = prevBitmap != null ? prevBitmap : Render.frame(before, size[0], size[1]);
        };
        j.render = (time, progress, overlays) -> {
            PptxPlan.Morph ready = morph ? (PptxPlan.Morph) done(plan) : null;
            if (ready != null) return ready.frame((float) progress, nextRing(ready.w, ready.h));
            int[] now = d.size(side);
            if (morph) return PptxTransitions.morph(d, prevIndex, at, (float) progress, side, prevState, nextState, nextRing(now[0], now[1]));
            Bitmap frame = nextRing(now[0], now[1]);
            Canvas c = new Canvas(frame);
            c.drawColor(Color.BLACK);
            PptxTransitions.frame(c, now[0], now[1], images[0], images[1], effective, PptxTransitions.eased(progress));
            return frame;
        };
        // Клацання, поки кадри ще готуються, доводить перехід до кінця: слайд стає на місце одразу.
        j.finish = () -> {
            if (images[1] != null) afterTransition(images[1]);
            else deliverStatic(() -> afterTransition(null));
        };
        transitionsRun++;
        lastKind = "transition:" + tr.kind;
        start(j);
        return true;
    }

    /// Слайд уже стоїть у залі (його поставив `Stage.show`): програвач лише готується до клацань, запускає
    /// першу автоматичну дію й медіа.
    /// `fromBack` — на слайд повернулися стрілкою «назад»: PowerPoint показує його вже зібраним, а не з початку анімації,
    /// і без свого переходу (той грає лише вперед).
    void presentStill(Pptx d, int at, String text, Slide shown, boolean fromBack) {
        Pptx.SlideData slide = d.slideData(at);
        if (slide == null) return;
        begin(d, at, text);
        // Ефекти вимкнено — слайд одразу зібраний, без кроків (лише час слайдів).
        if (fromBack || !effects()) completed = slide.timeline.steps.size();
        lastDelivered = shown;
        lastBitmap = shown == null ? null : shown.bitmap;
        // Власного переходу нема — зал міняє сторінку так, як налаштовано в програмі; автоматична дія чекає кінця ефекту.
        long wait = 0;
        if (shown != null && !shown.instant && Stage.effectFor(shown) != HallView.NONE) wait = Math.max(0, Stage.effectMs(shown));
        final int gen = generation;
        final Pptx owner = d;
        final int at2 = at;
        Runnable go = () -> {
            if (gen != generation || deck != owner || index != at2 || !holding()) return;
            afterTransition(null);
        };
        if (wait > 0) main.postDelayed(go, wait + 60);
        else go.run();
    }

    private void begin(Pptx d, int at, String text) {
        cancelJob();
        retireMediaForNewSlide();
        clearAutoAdvance();
        epoch++;
        deck = d;
        index = at;
        completed = 0;
        label = text == null ? "" : text;
    }

    private void afterTransition(Bitmap target) {
        if (target != null) deliverSettled(target);
        PptxFx.Timeline timeline = data() == null ? null : data().timeline;
        if (completed == 0 && timeline != null && !timeline.steps.isEmpty() && timeline.steps.get(0).automatic) runStep(0);
        else settleIdle();
    }

    // MARK: Клацання

    /// «Далі»: з'їсти крок анімації. `false` — кроків не лишилось, час на наступний слайд.
    boolean advance() {
        if (deck == null || !(holding() || job != null)) return false;
        // Стеження за роликом — не анімація: клацання його не з'їдає.
        if (job != null && job.kind != WATCH) {
            skipJob();
            return true;
        }
        Pptx.SlideData slide = data();
        if (!effects() || slide == null || completed >= slide.timeline.steps.size()) return false;
        runStep(completed);
        return true;
    }

    /// «Назад»: зняти останній крок анімації. `false` — кроків немає, треба на попередній слайд.
    boolean retreat() {
        if (deck == null || !(holding() || job != null)) return false;
        if (job != null && job.kind != WATCH) {
            cancelJob();
            epoch++;
            deliverExact();
            return true;
        }
        if (!effects() || completed <= 0) return false;
        completed--;
        epoch++;
        deliverExact();
        settleIdle();
        return true;
    }

    /// Усе зупинити: зал очищено чи там інше, чи вкладка закрила презентацію.
    void stop() {
        cancelJob();
        epoch++;
        for (PptxMedia item : embedded.values()) item.stop();
        embedded.clear();
        clearAutoAdvance();
        main.removeCallbacks(guard);
        deck = null;
        lastDelivered = null;
        lastBitmap = null;
        for (java.util.concurrent.FutureTask<Object> stale : plans.values()) stale.cancel(false);
        plans.clear();
    }

    /// Перемикач «Вручну» чи «Ефекти» змінили, поки слайд у залі: таймер ставимо чи знімаємо одразу.
    void settingsChanged() {
        if (deck == null || !holding()) return;
        scheduleAutoAdvance();
        prepareAhead();
    }

    // MARK: Кроки анімації

    private void runStep(int at) {
        Pptx.SlideData slide = data();
        if (slide == null || at < 0 || at >= slide.timeline.steps.size()) {
            settleIdle();
            return;
        }
        clearAutoAdvance();
        final Pptx d = deck;
        final int slideAt = index;
        final PptxFx.Timeline timeline = slide.timeline;
        final PptxFx.Step step = timeline.steps.get(at);
        final Map<Integer, double[]> frames = d.frames(slide);
        Job j = new Job(STEP, Math.max(0.01, step.duration()));
        for (PptxFx.Behavior behavior : step.behaviors) {
            if (behavior.action.type == PptxFx.Action.MEDIA) j.commands.add(new Command(behavior.begin, behavior.shapeId, behavior.action.text));
        }
        // Шари й картинки фігур кроку — готові, якщо слайд постояв; ні — складаються на потоці «наперед», а кадри тим
        // часом ідуть старим способом (увесь слайд щокадру), і щойно план готовий — з нього.
        final int planSide = side;
        final java.util.concurrent.FutureTask<Object> plan = plan(key(d, "step", slideAt, at, planSide), () -> {
            int[] size = d.size(planSide);
            return PptxPlan.Step.of(d, slide, at, size[0], size[1]);
        }, true);
        j.render = (time, progress, overlays) -> {
            PptxFx.Playback state = PptxFx.state(timeline, frames, at, at, time);
            PptxPlan.Step ready = (PptxPlan.Step) done(plan);
            if (ready != null) return ready.frame(state, overlays, nextRing(ready.w, ready.h));
            int[] now = d.size(side);
            return d.render(slideAt, side, state, overlays, nextRing(now[0], now[1]));
        };
        j.finish = () -> {
            completed = at + 1;
            epoch++;
            // Останній кадр анімації вже в залі; точний (як мініатюра) домальовується у фоні.
            deliverExact();
            settleIdle();
        };
        stepsRun++;
        lastKind = "step:" + at;
        start(j);
    }

    /// Після всіх дій: чекаємо клацання, але стежимо за відео й таймером зміни слайда; поки стоїмо — готуємо наступний
    /// крок і перетікання до наступного слайда.
    private void settleIdle() {
        scheduleAutoAdvance();
        main.removeCallbacks(guard);
        if (deck == null) return;
        if (!watchVideo() && !embedded.isEmpty()) main.postDelayed(guard, guardDelay());
        prepareAhead();
    }

    /// Ролик у слайді грає — кадри йдуть у зал, поки він грає. `false` — ролика, що грає, немає.
    private boolean watchVideo() {
        boolean video = false;
        for (PptxMedia item : embedded.values()) if (item.hasVideo && item.isPlaying()) video = true;
        if (!video) return false;
        final Pptx d = deck;
        final int slideAt = index;
        final Pptx.SlideData slide = data();
        final PptxFx.Playback state = PptxFx.state(slide.timeline, d.frames(slide), completed, -1, 0);
        Job j = new Job(WATCH, Double.POSITIVE_INFINITY);
        j.render = (time, progress, overlays) -> {
            int[] now = d.size(side);
            return d.render(slideAt, side, state, overlays, nextRing(now[0], now[1]));
        };
        j.finish = () -> { };
        start(j);
        return true;
    }

    /// Ролик щойно запущено (команда кроку пішла, а грати він почне за мить) — перевіряємо часто, щоб кадри пішли одразу.
    private long guardDelay() {
        for (PptxMedia item : embedded.values()) if (item.hasVideo && !item.isPlaying()) return 100;
        return 500;
    }

    private void scheduleAutoAdvance() {
        main.removeCallbacks(autoTick);
        autoDeadline = 0;
        Pptx.SlideData slide = data();
        if (slide != null && usesTimings(deck) && slide.transition.hasAdvance()) {
            long delay = Math.max(50, Math.round(slide.transition.advanceAfter * 1000));
            autoDeadline = SystemClock.uptimeMillis() + delay;
            main.postDelayed(autoTick, delay);
        }
        if (onAutoChange != null) onAutoChange.run();
    }

    private void clearAutoAdvance() {
        main.removeCallbacks(autoTick);
        if (autoDeadline != 0) {
            autoDeadline = 0;
            if (onAutoChange != null) onAutoChange.run();
        }
    }

    private void autoTick() {
        autoDeadline = 0;
        if (onAutoChange != null) onAutoChange.run();
        if (!holding()) return;
        // Клацання, а не просто наступний слайд: крок анімації, що лишився, теж іде.
        if (onAdvanceRequest != null) onAdvanceRequest.run();
    }

    // MARK: Наперед

    /// Плани, готові заздалегідь чи ті, що саме готуються на потоці «наперед»: ключ (що саме готували) → завдання.
    /// Кадр, якому план потрібен, не чекає й не складає його вдруге: поки завдання не скінчилось — малює старим способом.
    private final Map<String, java.util.concurrent.FutureTask<Object>> plans = new HashMap<>();
    private HandlerThread aheadThread;
    private Handler ahead;

    private Handler ahead() {
        if (ahead == null) {
            aheadThread = new HandlerThread("slovo-pptx-ahead", android.os.Process.THREAD_PRIORITY_DEFAULT);
            aheadThread.start();
            ahead = new Handler(aheadThread.getLooper());
        }
        return ahead;
    }

    private static String key(Pptx d, Object... parts) {
        StringBuilder b = new StringBuilder(Integer.toHexString(System.identityHashCode(d)));
        for (Object part : parts) b.append('|').append(part);
        return b.toString();
    }

    /// Завдання на план із ключем `key`: уже готове чи те, що готується, — або нове (`urgent` — першим у черзі: його чекає
    /// кадр, що вже йде). Узяте для показу з запасу прибирається.
    private java.util.concurrent.FutureTask<Object> plan(String key, java.util.concurrent.Callable<Object> build, boolean take) {
        java.util.concurrent.FutureTask<Object> task = take ? plans.remove(key) : plans.get(key);
        if (task != null) return task;
        task = new java.util.concurrent.FutureTask<>(() -> {
            try {
                return build.call();
            } catch (Throwable e) {
                return null;
            }
        });
        if (take) ahead().postAtFrontOfQueue(task);
        else {
            plans.put(key, task);
            ahead().post(task);
        }
        return task;
    }

    /// Готовий план або `null` (ще готується, не вийшов).
    private static Object done(java.util.concurrent.FutureTask<Object> task) {
        if (task == null || !task.isDone()) return null;
        try {
            return task.get();
        } catch (Exception e) {
            return null;
        }
    }

    /// Поки слайд стоїть: наступний крок (шари й картинки фігур) чи, якщо кроків не лишилось і до наступного слайда
    /// morph, — перетікання. Клацання тоді не чекає на малювання. Початковий вигляд наступного слайда тримає про запас
    /// сама вкладка (`DeckPanel`). Застарілі заготовки (інший слайд, інший крок) — геть.
    private void prepareAhead() {
        if (deck == null || !effects()) return;
        final Pptx.SlideData slide = data();
        if (slide == null) return;
        final Pptx d = deck;
        final int at = index, done = completed, planSide = side;
        String wanted;
        java.util.concurrent.Callable<Object> build;
        if (done < slide.timeline.steps.size()) {
            wanted = key(d, "step", at, done, planSide);
            build = () -> {
                int[] size = d.size(planSide);
                return PptxPlan.Step.of(d, slide, done, size[0], size[1]);
            };
        } else {
            final int next = d.nextShown(at, loops(d));
            if (next < 0) {
                for (java.util.concurrent.FutureTask<Object> stale : plans.values()) stale.cancel(false);
                plans.clear();
                return;
            }
            wanted = key(d, "morph", at, done, next, planSide);
            build = () -> {
                Pptx.SlideData following = d.slideData(next);
                // До наступного слайда не morph — готувати нічого (порожнє завдання теж запам'ятовуємо).
                if (following == null || following.transition.kind != PptxFx.Transition.MORPH || following.transition.isInstant()) return null;
                return PptxPlan.Morph.of(d, at, next, planSide, PptxFx.state(slide.timeline, d.frames(slide), done, -1, 0),
                    PptxFx.state(following.timeline, d.frames(following), 0, -1, 0));
            };
        }
        for (Map.Entry<String, java.util.concurrent.FutureTask<Object>> stale : plans.entrySet()) {
            if (!stale.getKey().equals(wanted)) stale.getValue().cancel(false);
        }
        plans.keySet().retainAll(java.util.Collections.singleton(wanted));
        plan(wanted, build, false);
    }

    // MARK: Рушій кадрів

    private interface Renderer {
        Bitmap frame(double time, double progress, Map<Integer, Bitmap> overlays);
    }

    private static final class Command {
        final double begin;
        final int shapeId;
        final String text;

        Command(double begin, int shapeId, String text) {
            this.begin = begin;
            this.shapeId = shapeId;
            this.text = text;
        }
    }

    private static final class Job {
        final int kind;
        final double duration;
        Renderer render;
        /// Готується на потоці кадрів ДО того, як піде час (старий і новий кадри переходу).
        Runnable prepare;
        Runnable finish;
        boolean prepared;
        /// Перший кадр уже в залі — з нього й іде час ефекту (план міг складатися на першому кадрі).
        volatile boolean primed;
        volatile long started;
        /// Наступний кадр уже поставлено в чергу потоку кадрів.
        final AtomicBoolean queued = new AtomicBoolean();
        /// Скільки кадрів намальовано, але ще не віддано залу.
        final AtomicInteger inFlight = new AtomicInteger();
        final List<Command> commands = new ArrayList<>();

        Job(int kind, double duration) {
            this.kind = kind;
            this.duration = duration;
        }
    }

    private volatile int generation;
    private Job job;

    private void start(Job next) {
        cancelJob();
        job = next;
        final int gen = ++generation;
        next.queued.set(true);
        worker().post(() -> loop(next, gen));
    }

    /// Поставити наступний кадр, якщо його ще не поставлено.
    private void schedule(Job j, int gen, long spent) {
        if (!j.queued.compareAndSet(false, true)) return;
        long period = j.kind == WATCH ? WATCH_MS : PERIOD_MS;
        worker().postDelayed(() -> loop(j, gen), Math.max(0, period - spent));
    }

    private void cancelJob() {
        job = null;
        generation++;
    }

    /// Крок рушія — на потоці кадрів: порахувати час, намалювати кадр, віддати головному потоку. Поки перший кадр не в
    /// залі, — по одному й час стоїть («primed»: повільний перший кадр не з'їдає анімацію); далі — два в роботі:
    /// наступний малюється, поки попередній іде в зал. Малювання, що не встигає, черги не накопичує.
    private void loop(Job j, int gen) {
        if (gen != generation) return;
        j.queued.set(false);
        long began = SystemClock.uptimeMillis();
        if (!j.prepared) {
            try {
                if (j.prepare != null) j.prepare.run();
            } catch (Throwable e) {
                main.post(() -> {
                    if (gen != generation) return;
                    job = null;
                    if (j.finish != null) j.finish.run();
                });
                return;
            }
            j.prepared = true;
            if (gen != generation) return;
            began = SystemClock.uptimeMillis();
        }
        final boolean primed = j.primed;
        double time = primed ? (began - j.started) / 1000.0 : 0;
        double progress = Double.isInfinite(j.duration) ? 0 : Math.min(1, time / j.duration);

        // Команди звуку й відео, чий час настав.
        if (!j.commands.isEmpty()) {
            List<Command> due = new ArrayList<>();
            for (Command command : j.commands) if (command.begin <= time) due.add(command);
            if (!due.isEmpty()) {
                j.commands.removeAll(due);
                main.post(() -> {
                    if (gen != generation) return;
                    for (Command command : due) run(command.text, command.shapeId);
                });
            }
        }
        Map<Integer, Bitmap> overlays = new HashMap<>();
        for (Map.Entry<Integer, PptxMedia> item : embedded.entrySet()) {
            if (!item.getValue().hasVideo) continue;
            Bitmap frame = item.getValue().frame();
            if (frame != null) overlays.put(item.getKey(), frame);
        }
        Bitmap image = null;
        try {
            image = j.render.frame(time, progress, overlays);
        } catch (Throwable ignored) {
        }
        final Bitmap result = image;
        final boolean finishing = progress >= 1;
        final long spent = SystemClock.uptimeMillis() - began;
        if (j.kind != WATCH && primed) tune(spent);
        lastFrameMs = spent;
        j.inFlight.incrementAndGet();
        main.post(() -> {
            j.inFlight.decrementAndGet();
            if (gen != generation) return;
            // Зал став чужим — гасимо все.
            if (Stage.live != lastDelivered) {
                stop();
                return;
            }
            if (result != null) deliverFrame(result);
            if (!j.primed) {
                j.started = SystemClock.uptimeMillis();
                j.primed = true;
            }
            if (finishing) {
                Runnable done = j.finish;
                cancelJob();
                if (done != null) done.run();
                return;
            }
            if (j.kind == WATCH) {
                boolean video = false;
                for (PptxMedia item : embedded.values()) if (item.hasVideo && item.isPlaying()) video = true;
                if (!video) {
                    cancelJob();
                    settleIdle();
                    return;
                }
            }
            // Потік кадрів не поставив наступного сам (перший кадр чи два вже в роботі) — ставимо тут.
            schedule(j, gen, spent);
        });
        if (!finishing && primed && j.kind != WATCH && j.inFlight.get() < IN_FLIGHT) schedule(j, gen, spent);
    }

    /// Скільки мілісекунд малювався останній кадр — для перевірок.
    volatile long lastFrameMs;

    private void tune(long ms) {
        averageMs = averageMs == 0 ? ms : averageMs * 0.6 + ms * 0.4;
        int now = side;
        if (averageMs > 55 && now > 960) {
            side = now > 1280 ? 1280 : 960;
            averageMs = 0;
        } else if (averageMs > 0 && averageMs < 18 && now < FRAME) {
            side = now < 1280 ? 1280 : FRAME;
            averageMs = 0;
        }
    }

    private void skipJob() {
        // Клацання під час анімації доводить її до кінця одразу.
        Job running = job;
        Runnable done = running == null ? null : running.finish;
        cancelJob();
        if (running != null && running.kind != WATCH && done != null) done.run();
    }

    private boolean inRing(Bitmap b) {
        for (Bitmap item : ring) if (item == b) return true;
        return false;
    }

    /// Картинка для кадру: чотири по колу (кадр не лежить у залі довше за мить; відразу перемальовується в зал).
    private Bitmap nextRing(int w, int h) {
        ringAt = (ringAt + 1) % ring.length;
        Bitmap b = ring[ringAt];
        if (b == null || b.getWidth() != w || b.getHeight() != h || b.isRecycled()) {
            b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            ring[ringAt] = b;
        }
        return b;
    }

    // MARK: Віддати залу

    /// Кадр анімації: міняє показане одразу, без ефекту переходу й без перемальовування кнопок.
    private void deliverFrame(Bitmap image) {
        Slide s = Slide.page(image, label);
        s.instant = true;
        s.frame = true;
        lastDelivered = s;
        lastBitmap = image;
        framesDelivered++;
        Stage.update(s);
    }

    /// Остаточна картинка слайда в цей момент (після переходу чи кроку): лежить у залі, поки щось не зміниться.
    private void deliverSettled(Bitmap image) {
        Slide s = Slide.page(image, label);
        s.instant = true;
        lastDelivered = s;
        lastBitmap = image;
        framesDelivered++;
        Stage.update(s);
    }

    /// Точний кадр поточного стану (як мініатюра) — малюється на потоці кадрів і йде в зал, якщо за цей час нічого не
    /// змінилося. Головний потік не чекає.
    private void deliverExact() {
        if (deck == null) return;
        final int mark = epoch;
        final Pptx d = deck;
        final int at = index, done = completed;
        final Pptx.SlideData slide = d.slideData(at);
        if (slide == null) return;
        worker().post(() -> {
            if (mark != epoch) return;
            Map<Integer, Bitmap> overlays = new HashMap<>();
            for (Map.Entry<Integer, PptxMedia> item : embedded.entrySet()) {
                Bitmap frame = item.getValue().hasVideo ? item.getValue().frame() : null;
                if (frame != null) overlays.put(item.getKey(), frame);
            }
            PptxFx.Playback state = PptxFx.state(slide.timeline, d.frames(slide), done, -1, 0);
            Bitmap image = d.render(at, FRAME, state, overlays, null);
            main.post(() -> {
                if (mark != epoch || deck != d || (job != null && job.kind != WATCH)) return;
                if (Stage.live != lastDelivered) {
                    stop();
                    return;
                }
                if (image != null) deliverSettled(image);
            });
        });
    }

    /// Нерухомий слайд у стані `completed` кроків — малюється на потоці кадрів, головний потік не чекає.
    private void deliverStatic(Runnable after) {
        if (deck == null) return;
        final int gen = generation;
        final Pptx d = deck;
        final int at = index, done = completed;
        final Pptx.SlideData slide = d.slideData(at);
        if (slide == null) return;
        worker().post(() -> {
            if (gen != generation) return;
            Map<Integer, Bitmap> overlays = new HashMap<>();
            for (Map.Entry<Integer, PptxMedia> item : embedded.entrySet()) {
                Bitmap frame = item.getValue().hasVideo ? item.getValue().frame() : null;
                if (frame != null) overlays.put(item.getKey(), frame);
            }
            PptxFx.Playback state = PptxFx.state(slide.timeline, d.frames(slide), done, -1, 0);
            Bitmap image = d.render(at, FRAME, state, overlays, null);
            main.post(() -> {
                if (gen != generation || deck != d) return;
                if (Stage.live != lastDelivered) {
                    stop();
                    return;
                }
                if (image != null) deliverSettled(image);
                if (after != null) after.run();
            });
        });
    }

    // MARK: Звук і відео

    private void run(String raw, int shapeId) {
        if (deck == null) return;
        Pptx.SlideData slide = data();
        if (slide == null) return;
        String command = raw.trim();
        int open = command.indexOf('(');
        String name = open >= 0 ? command.substring(0, open) : command;
        double offset = 0;
        int close = command.indexOf(')');
        if (open >= 0 && close > open) {
            try {
                offset = Double.parseDouble(command.substring(open + 1, close).trim());
            } catch (NumberFormatException ignored) {
            }
        }
        if (name.equals("stopAll")) {
            for (PptxMedia item : embedded.values()) item.stop();
            embedded.clear();
            return;
        }
        PptxMedia item = embedded.get(shapeId);
        if (item == null) {
            Pptx.Shape shape = null;
            // Номери фігур зразка й розмітки з номерами слайда не пов'язані — прикраси не беремо.
            for (Pptx.Shape candidate : slide.shapes) if (candidate.id == shapeId && !candidate.decoration && candidate.media != null) shape = candidate;
            if (shape == null || shape.media.part == null) return;
            File file = deck.mediaFile(shape.media.part, App.I == null ? null : new File(App.I.getCacheDir(), "slovo-pptx-media"));
            if (file == null) return;
            item = PptxMedia.open(file, shape.media, slide.timeline.mediaOf(shapeId));
            if (item == null) return;
            embedded.put(shapeId, item);
        }
        switch (name) {
            case "playFrom": item.play(offset); break;
            case "play": case "resume": item.resume(); break;
            case "pause": item.pause(); break;
            case "togglePause": item.togglePause(); break;
            case "stop": item.stop(); embedded.remove(shapeId); break;
            default: break;
        }
    }

    /// Новий слайд: звук із `numSld > 1` грає далі, решта замовкає.
    private void retireMediaForNewSlide() {
        for (Map.Entry<Integer, PptxMedia> entry : new ArrayList<>(embedded.entrySet())) {
            PptxMedia item = entry.getValue();
            item.slidesLeft--;
            if (item.slidesLeft <= 0 || item.hasVideo) {
                item.stop();
                embedded.remove(entry.getKey());
            }
        }
    }

    // MARK: Зал

    private final Runnable checkLater = () -> {
        if (deck != null && Stage.live != lastDelivered) stop();
    };

    @Override
    public void onStage() {
        // Зал міняється й тоді, коли новий слайд ще не встиг повідомити програвач (він дізнається в `wentLive`
        // одразу після `Stage.show`): тому перевірка — трохи згодом, а не миттєво.
        if (deck == null || Stage.live == lastDelivered) return;
        main.removeCallbacks(checkLater);
        main.postDelayed(checkLater, Stage.live == null ? 0 : 300);
    }

    private void guardCheck() {
        if (deck == null) return;
        if (!holding()) {
            stop();
            return;
        }
        // Ролик заграв уже після того, як слайд став (точний кадр кроку тепер малюється у фоні, і стеження починається
        // раніше, ніж ролик устигає запуститись) — стежимо за ним кадрами.
        if (job == null && watchVideo()) return;
        if (!embedded.isEmpty()) main.postDelayed(guard, guardDelay());
    }
}
