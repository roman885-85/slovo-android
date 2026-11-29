package ua.church.slovo.android;

import android.os.Handler;
import android.os.Looper;

import java.util.ArrayList;

/// Зал: що зараз показано людям і в якому стані вивід.
///
/// Єдине джерело правди для всіх виводів. Зовнішній екран, монітор у вікні,
/// веб-сторінка, Chromecast, DLNA й AirPlay питають одне — `shown()` — і
/// дізнаються про зміни однаково, через `Listener`. Усе змінюється лише з
/// головного потоку.
final class Stage {

    interface Listener { void onStage(); }

    /// Останнє, що показали (лишається й під «Чорним екраном»).
    static Slide live;
    static boolean black;
    static boolean noText;
    static boolean frozen;
    private static Slide frozenSlide;
    /// Номер зміни: виводи за ним бачать, що кадр новий.
    static volatile int seq = 1;
    /// Ефект переходу, який нав'язує План (−1 — як у налаштуваннях).
    static int effectOverride = -1;

    /// Указка й наближення — у частках ПОКАЗАНОГО кадру (0…1), як у «Слові» для комп'ютера:
    /// тоді точка, якої торкнувся оператор, та сама на екрані будь-якого розміру.
    interface FocusListener { void onFocus(boolean zoomChanged); }

    /// Наближення: 1 — вихідний вигляд; центр — яка точка кадру стоїть посередині екрана.
    static float zoom = 1f, zoomX = 0.5f, zoomY = 0.5f;
    /// Указка; від'ємне — схована.
    static float pointX = -1f, pointY = -1f;
    static volatile int focusSeq = 1, zoomSeq = 1;
    private static final ArrayList<FocusListener> focusListeners = new ArrayList<>();
    private static final Runnable hidePointer = () -> setPointer(-1f, -1f);

    /// Титри поверх картинки: текст сказаного лежить поверх слайда, відео чи фото й не закриває їх.
    /// Окремо від слайда — «Показати» щось інше титрів не прибирає; ховає їх «Сховати титри» і «Чорний екран».
    static String caption = "";
    static boolean captionOn;
    static volatile int captionSeq = 1;

    private static final ArrayList<Listener> listeners = new ArrayList<>();
    private static final Handler main = new Handler(Looper.getMainLooper());
    private static final Slide BLANK = new Slide();
    /// «Чорний екран» — справді чорний, навіть коли для порожнього залу вибрано своє тло.
    private static final Slide BLACK = new Slide();

    static {
        BLACK.black = true;
    }

    private Stage() { }

    /// Ефект переходу, що діє зараз: свій у Плану або з налаштувань.
    static int effect() { return effectOverride >= 0 ? effectOverride : Prefs.i("effect", HallView.FADE); }

    /// Ефект для того, що з'являється зараз: зал порожніє («Сховати», «Чорний екран») — «ефект закриття»,
    /// решта — перехід між слайдами.
    static int effectFor(Slide s) {
        if (s == null || s.kind == Slide.BLANK) {
            int close = Prefs.i("effectClose", HallView.FADE);
            return close < 0 ? effect() : Math.min(close, HallView.NAMES.length - 1);
        }
        return effect();
    }

    static int effectMs(Slide s) {
        return s == null || s.kind == Slide.BLANK ? Prefs.i("effectCloseMs", HallView.DEFAULT_CLOSE_MS) : Prefs.i("effectMs", HallView.DEFAULT_MS);
    }

    /// Що бачить зал просто зараз.
    static Slide shown() {
        if (frozen) return frozenSlide == null ? BLANK : frozenSlide;
        if (black) return BLACK;
        if (live == null) return BLANK;
        if (noText && live.kind == Slide.TEXT) return live.withoutText();
        return live;
    }

    /// Показати слайд. «Показати» знімає «Чорний екран» і «Сховати текст» —
    /// як у «Слові»: інакше оператор тисне «Показати», а зал лишається чорним.
    static void show(Slide slide) {
        // Слайд презентації зі своїм переходом (PowerPoint) веде його кадрами від того, що в залі зараз.
        // Лише коли зал звичайний: під «Чорним екраном», «Без тексту» чи «Стоп-кадром» перехід нічого б не показав.
        Slide before = shown();
        boolean plain = !black && !noText && !frozen && live != null && before.kind != Slide.BLANK;
        if (plain && slide.takeover != null && slide.takeover.enter(before)) {
            if (zoom > 1.001f) setZoom(1f, 0.5f, 0.5f);
            return;
        }
        live = slide;
        black = false;
        noText = false;
        // Новий слайд — вихідний вигляд: наближення стосувалось попереднього.
        if (zoom > 1.001f) setZoom(1f, 0.5f, 0.5f);
        changed();
    }

    // MARK: Указка й наближення

    static void add(FocusListener l) {
        if (!focusListeners.contains(l)) focusListeners.add(l);
    }

    static void remove(FocusListener l) { focusListeners.remove(l); }

    private static void focusChanged(boolean zoomChanged) {
        focusSeq++;
        if (zoomChanged) zoomSeq++;
        for (FocusListener l : new ArrayList<>(focusListeners)) l.onFocus(zoomChanged);
    }

    /// Наблизити в `z` разів так, щоб точка (cx, cy) кадру стала посередині. Край кадру за екран не виїжджає.
    static void setZoom(float z, float cx, float cy) {
        z = Math.max(1f, Math.min(6f, z));
        float half = 0.5f / z;
        zoom = z;
        zoomX = z <= 1.001f ? 0.5f : Math.max(half, Math.min(1f - half, cx));
        zoomY = z <= 1.001f ? 0.5f : Math.max(half, Math.min(1f - half, cy));
        focusChanged(true);
    }

    /// Показати указку в точці показаного кадру; від'ємне — сховати.
    static void setPointer(float x, float y) {
        main.removeCallbacks(hidePointer);
        pointX = x < 0 ? -1f : Math.max(0f, Math.min(1f, x));
        pointY = y < 0 ? -1f : Math.max(0f, Math.min(1f, y));
        focusChanged(false);
    }

    /// Сховати указку трохи згодом — коли палець відпустили.
    static void releasePointer() {
        main.removeCallbacks(hidePointer);
        main.postDelayed(hidePointer, Prefs.i("pointerHold", 1500));
    }

    /// Текст титрів поверх картинки (дописується на льоту).
    static void setCaption(String text) {
        String t = text == null ? "" : text;
        if (t.equals(caption)) return;
        caption = t;
        if (captionOn) {
            captionSeq++;
            focusChanged(false);
        }
    }

    /// Показати чи сховати титри поверх картинки.
    static void showCaption(boolean on) {
        if (on == captionOn) return;
        captionOn = on;
        captionSeq++;
        focusChanged(false);
    }

    /// Що з титрів видно в залі просто зараз: порожньо — нічого.
    static String visibleCaption() { return captionOn && !black && !caption.trim().isEmpty() ? caption : ""; }

    static void resetFocus() {
        main.removeCallbacks(hidePointer);
        pointX = pointY = -1f;
        setZoom(1f, 0.5f, 0.5f);
    }

    /// Те саме, але без зняття «Чорного екрана» (субтитри дописуються на льоту).
    static void update(Slide slide) {
        live = slide;
        changed();
    }

    static void setBlack(boolean on) {
        black = on;
        captionSeq++;
        changed();
        focusChanged(false);
    }

    static void setNoText(boolean on) {
        noText = on;
        changed();
    }

    /// Заморозити зал: люди бачать останній кадр, оператор готує наступне.
    static void setFrozen(boolean on) {
        if (on && !frozen) frozenSlide = shown();
        frozen = on;
        if (!on) frozenSlide = null;
        changed();
    }

    static void clear() {
        live = null;
        changed();
    }

    static void add(Listener l) {
        if (!listeners.contains(l)) listeners.add(l);
    }

    static void remove(Listener l) { listeners.remove(l); }

    /// Скільки разів зал мінявся повністю (усі виводи) і скільки — проміжним кадром анімації презентації (для перевірок).
    static volatile int fullChanges, frameChanges;

    /// Вигляд слайдів змінили — перемалювати все тим самим слайдом.
    static void changed() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post(Stage::changed);
            return;
        }
        seq++;
        Trace.change();
        boolean frame = live != null && live.frame && !black && !frozen;
        if (frame) frameChanges++;
        else fullChanges++;
        for (Listener l : new ArrayList<>(listeners)) {
            if (frame && quietOnFrames(l)) continue;
            l.onStage();
        }
    }

    /// Проміжний кадр анімації презентації (тридцять на секунду) іде лише в шари зали (`HallView`) і в мережу (NDI, потік):
    /// веб-сторінці зали й розкладці шарів (`HallLayout`: відео, YouTube) він не потрібен — сторінка підхопить зміну сама
    /// не частіше разу на секунду, а кінцевий кадр ефекту — звичайна зміна для всіх. Як на Mac: проміжні кадри не
    /// пересобирають виводи (`pushStillFrame(settled: false)`). Кнопки (`MainActivity`) і бездротові приймачі (`Outputs`)
    /// пропускають такі кадри самі.
    private static boolean quietOnFrames(Listener l) { return l instanceof Server || l instanceof HallLayout; }
}
