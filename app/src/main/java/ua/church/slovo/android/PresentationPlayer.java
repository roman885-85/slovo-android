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

/// Показ презентації з тим, що PowerPoint робить у часі: перехід між слайдами, анімація об'єктів за клацаннями,
/// вставлені звук і відео. Перенесено зі «Слова» для Mac (PresentationPlayer.swift).
///
/// Зал отримує готові кадри тією самою дорогою, що й нерухома сторінка: слайд-кадр у `Stage` (`Stage.update`).
/// Тому анімація одразу йде і на екран по кабелю, і в монітор у вікні, і в NDI, і в потік H.264 — нових вікон
/// чи шарів немає. Кадри малюються поза головним потоком (тридцять на секунду), а якщо малювання не встигає,
/// зайвий кадр просто пропускається: час іде за годинником, а не за кількістю кадрів.
///
/// Вимикається перемикачем «Ефекти» у вкладці «Презентація»: тоді слайди — нерухомі сторінки, як було раніше.
/// Слайд без переходу, без кроків анімації й без вставленого медіа іде старою дорогою.
final class PresentationPlayer implements Stage.Listener {

    static final String EFFECTS = "pptxEffects", AUTO = "pptxAuto";

    static boolean effects() { return Prefs.b(EFFECTS, true); }

    static boolean autoAdvance() { return Prefs.b(AUTO, true); }

    /// Довша сторона кадру: як у нерухомої сторінки в залі.
    static final int FRAME = 1920;
    private static final int PERIOD_MS = 33, WATCH_MS = 40;
    private static final int TRANSITION = 0, STEP = 1, WATCH = 2;

    /// Чи слайду потрібен програвач: перехід, кроки анімації чи вставлене медіа.
    static boolean wants(Pptx deck, int index) {
        if (deck == null || !effects()) return false;
        Pptx.SlideData slide = deck.slideData(index);
        if (slide == null) return false;
        if (!slide.transition.isInstant() || !slide.timeline.steps.isEmpty()) return true;
        // Слайд лише з автопереходом за часом: сам він нічого не малює, але гортатися за таймером має.
        if (autoAdvance() && slide.transition.hasAdvance()) return true;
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
    static Bitmap start(Pptx deck, int index, int maxSide) {
        Pptx.SlideData slide = deck.slideData(index);
        if (slide == null) return null;
        PptxFx.Playback state = PptxFx.state(slide.timeline, deck.frames(slide), 0, -1, 0);
        return deck.render(index, maxSide, state, null, null);
    }

    // MARK: Стан

    private final Handler main = new Handler(Looper.getMainLooper());
    private HandlerThread thread;
    private Handler worker;

    /// Автоперехід за таймером слайда: просить «далі» (як клацання).
    Runnable onAdvanceRequest;

    private Pptx deck;
    private int index, completed;
    private String label = "";
    /// Останнє, що віддав цей програвач залу: якщо там уже щось інше, усе зупиняється.
    private Slide lastDelivered;
    private Bitmap lastBitmap;

    private final Map<Integer, PptxMedia> embedded = new ConcurrentHashMap<>();
    private final Runnable autoTick = this::autoTick;
    private final Runnable guard = this::guardCheck;
    private final Bitmap[] ring = new Bitmap[4];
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
    boolean presentTransition(Pptx d, int at, String text, Slide before) {
        Pptx.SlideData slide = d.slideData(at);
        if (slide == null || slide.transition.isInstant()) return false;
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
        Job j = new Job(TRANSITION, Math.max(0.05, tr.duration));
        j.prepare = () -> {
            images[1] = d.render(at, FRAME, nextState, null, null);
            if (!morph) images[0] = prevBitmap != null ? prevBitmap : Render.frame(before, size[0], size[1]);
        };
        j.render = (time, progress, overlays) -> {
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
        if (fromBack) completed = slide.timeline.steps.size();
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
        main.removeCallbacks(autoTick);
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
        if (slide == null || completed >= slide.timeline.steps.size()) return false;
        runStep(completed);
        return true;
    }

    /// «Назад»: зняти останній крок анімації. `false` — кроків немає, треба на попередній слайд.
    boolean retreat() {
        if (deck == null || !(holding() || job != null)) return false;
        if (job != null && job.kind != WATCH) {
            cancelJob();
            deliverStatic(null);
            return true;
        }
        if (completed <= 0) return false;
        completed--;
        deliverStatic(null);
        scheduleAutoAdvance();
        return true;
    }

    /// Усе зупинити: зал очищено чи там інше, чи вкладка закрила презентацію.
    void stop() {
        cancelJob();
        for (PptxMedia item : embedded.values()) item.stop();
        embedded.clear();
        main.removeCallbacks(autoTick);
        main.removeCallbacks(guard);
        deck = null;
        lastDelivered = null;
        lastBitmap = null;
    }

    // MARK: Кроки анімації

    private void runStep(int at) {
        Pptx.SlideData slide = data();
        if (slide == null || at < 0 || at >= slide.timeline.steps.size()) {
            settleIdle();
            return;
        }
        main.removeCallbacks(autoTick);
        final Pptx d = deck;
        final int slideAt = index;
        final PptxFx.Timeline timeline = slide.timeline;
        final PptxFx.Step step = timeline.steps.get(at);
        final Map<Integer, double[]> frames = d.frames(slide);
        Job j = new Job(STEP, Math.max(0.01, step.duration()));
        for (PptxFx.Behavior behavior : step.behaviors) {
            if (behavior.action.type == PptxFx.Action.MEDIA) j.commands.add(new Command(behavior.begin, behavior.shapeId, behavior.action.text));
        }
        j.render = (time, progress, overlays) -> {
            PptxFx.Playback state = PptxFx.state(timeline, frames, at, at, time);
            int[] now = d.size(side);
            return d.render(slideAt, side, state, overlays, nextRing(now[0], now[1]));
        };
        j.finish = () -> {
            completed = at + 1;
            deliverStatic(this::settleIdle);
        };
        stepsRun++;
        lastKind = "step:" + at;
        start(j);
    }

    /// Після всіх дій: чекаємо клацання, але стежимо за відео й таймером автопереходу.
    private void settleIdle() {
        scheduleAutoAdvance();
        main.removeCallbacks(guard);
        if (deck == null) return;
        boolean video = false;
        for (PptxMedia item : embedded.values()) if (item.hasVideo && item.isPlaying()) video = true;
        if (video) {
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
        } else if (!embedded.isEmpty()) {
            main.postDelayed(guard, 500);
        }
    }

    private void scheduleAutoAdvance() {
        main.removeCallbacks(autoTick);
        Pptx.SlideData slide = data();
        if (slide == null || !autoAdvance() || !slide.transition.hasAdvance()) return;
        main.postDelayed(autoTick, Math.max(50, Math.round(slide.transition.advanceAfter * 1000)));
    }

    private void autoTick() {
        if (!holding()) return;
        // Клацання, а не просто наступний слайд: крок анімації, що лишився, теж іде.
        if (onAdvanceRequest != null) onAdvanceRequest.run();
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
        long started;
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
        worker().post(() -> loop(next, gen));
    }

    private void cancelJob() {
        job = null;
        generation++;
    }

    /// Крок рушія — на потоці кадрів: порахувати час, намалювати кадр, віддати головному потоку. Наступний
    /// крок ставить головний потік, коли кадр віддано, — тож малювання, що не встигає, не накопичує черги.
    private void loop(Job j, int gen) {
        if (gen != generation) return;
        long began = SystemClock.uptimeMillis();
        if (!j.prepared) {
            // Годинник переходу запускається з ПЕРШОГО показаного кадру, а не з прохання: поки готуються картинки, час не йде.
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
            j.started = SystemClock.uptimeMillis();
            began = j.started;
        }
        double time = (began - j.started) / 1000.0;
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
        if (j.kind != WATCH) tune(spent);
        main.post(() -> {
            if (gen != generation) return;
            // Зал став чужим — гасимо все.
            if (Stage.live != lastDelivered) {
                stop();
                return;
            }
            if (result != null) deliverFrame(result);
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
            long period = j.kind == WATCH ? WATCH_MS : PERIOD_MS;
            worker().postDelayed(() -> loop(j, gen), Math.max(0, period - spent));
        });
    }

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
        if (!embedded.isEmpty()) main.postDelayed(guard, 500);
    }
}
