package ua.church.slovo.android;

import android.content.Context;
import android.graphics.Bitmap;
import android.net.nsd.NsdManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/// Вивід зали в NDI — для трансляції: OBS, vMix, відеомікшери й монітори NDI в мережі.
///
/// Кадри шле офіційна бібліотека NDI (libndi.so з NDI SDK) через наш міст
/// `native/slovo_ndi.c`. Бібліотеки в сховищі немає — її ставить
/// tools/fetch-ndi.sh; без неї програма працює як звичайно, а цей вивід чесно
/// каже, що його немає.
///
/// Звідки кадри: з «програми» (Program.java) — єдиного кадру зали на відеокарті.
/// Відеокарта ж перетворює його в UYVY 4:2:2 (удвічі менше байт, ніж RGBA, і
/// бібліотеці NDI не треба перетворювати кольори), а бібліотека стискає кадр
/// асинхронно, у своєму потоці. Головний потік програми в цьому не бере участі —
/// тому NDI не гальмує й не «замерзає», а нові слайди йдуть без затримки.
///
/// Звук: те, що грає «Слово» (відео, аудіо, YouTube), — з SoundTap, Android 10+.
///
/// Ім'я в мережі: NDI на Android називає пристрій «LOCALHOST»; ми задаємо своє —
/// «SLOVO-ANDROID» (налаштування «Ім'я пристрою»), джерело видно як
/// «SLOVO-ANDROID (Slovo)».
///
/// Два джерела. Основне («Slovo») — завжди зал як є: тло, ефекти переходу й
/// закриття, відео, YouTube, титри. «Прозоре» («Slovo Key», вмикається окремо) —
/// лише текст слайдів і титри без тла: вони лягають поверх відео в OBS чи vMix.
/// Раніше «Прозоре тло» перемикало саме основне джерело — і тоді в NDI не було
/// ні тла, ні переходів; тепер одне одному не заважає.
///
/// Прозорі кадри («Slovo Key» і основне джерело «Без фону») — теж відеокартою (26.11): шар без фону
/// малюється полотном відеокарти на поверхні «програми» (переходи — там само), відеокарта перетворює його
/// в UYVA (UYVY і прозорість) — бібліотеці NDI нічого не перетворювати, кадри йдуть асинхронно. Коли в
/// залі відео чи YouTube (і перехід минув) — прозорі джерела беруть основний кадр зали, тобто саме відео.
/// Раніше «Slovo Key» малював процесор: кожен кадр переходу — програмно, кадр відео — знімком з екрана в
/// головному потоці, і бібліотека NDI сама перетворювала RGBA; на телефоні це не встигало за 25 к/с
/// (власник 26.11: «slovo key пропускает кадры, не отображает видео»).
///
/// Без відеокарти (кадр зали не вдалось зробити на ній) джерела малює
/// процесор — теж з ефектами переходу (спільний код із залом, HallView.drawTransition).
/// Бібліотека NDI для Android працює з Android 7.0 (API 24).
///
/// NDI® — зареєстрована торгова марка Vizrt NDI AB.
final class Ndi implements Stage.Listener, Stage.FocusListener, Media.Listener, Program.UyvySink, Program.UyvaSink {

    private static final Ndi I = new Ndi();
    private static final Handler main = new Handler(Looper.getMainLooper());
    private static final Object wake = new Object();
    private static boolean tried, loaded;
    private static Thread thread, keyThread, alphaThread;
    /// Прозорі кадри малює відеокарта (а не процесор); поверхня, на якій малюється шар без фону.
    static volatile boolean alphaGpu;
    private static android.view.Surface alphaSurface;
    /// Скільки разів намальовано шар без фону (для стенда).
    static volatile long alphaDrawn;
    /// Найдовша відрисовка шару (мс) і найдовший кадр шару від головного потоку (мс) — для стенда.
    static volatile long alphaDrawMaxMs, alphaComposeMaxMs;
    /// Шар без фону на відеокарті вже раз зламався — до перезапуску програми прозорі джерела малює процесор.
    private static volatile boolean alphaBroken;
    private static Context appContext;
    private static volatile boolean running, gpu;
    /// Номер запуску. Кожен потік знає свій і закінчується, щойно номер змінився. Раніше перезапуск
    /// (роздільність, режим) чекав старий потік лише 2 с; потік, що саме малював кадр, переживав це,
    /// бачив `running` знову увімкненим і жив далі поруч із новим, а закінчуючись — знищував передавач
    /// нового: у NDI не лишалось жодного кадру.
    private static volatile int gen;

    private static final Object startLock = new Object();

    private static boolean alive(int my) { return running && gen == my; }

    /// Запустити передавач, лише якщо цей запуск ще поточний (інакше він зруйнував би передавач нового).
    private static boolean startSender(int my, int index, String name) {
        synchronized (startLock) {
            return gen == my && nativeStart(index, name);
        }
    }
    /// Прозоре джерело: скільки дивляться, скільки кадрів.
    static volatile int keyConnections;
    static volatile long keyFrames;
    /// Чи може NDI брати кадр з відеокарти (для «Виводів»: інакше YouTube у NDI не потрапить).
    static volatile boolean gpuReady;
    private static volatile int sendFps = 25;
    /// NDI на Android знаходить і оголошує себе через системну службу — її треба тримати живою, поки є передавач.
    @SuppressWarnings("unused")
    private static NsdManager nsd;

    /// Скільки приймачів зараз дивляться наше джерело.
    static volatile int connections;
    /// Що діється: порожньо — усе гаразд.
    static volatile String problem = "";
    static volatile long frames, audioFrames;
    static Runnable onChange;

    private Ndi() { }

    private static native boolean nativeStart(int index, String name);
    private static native void nativeSend(int index, ByteBuffer buffer, int width, int height, int stride, int rateN, int rateD, boolean alpha);
    private static native void nativeSendUyvy(ByteBuffer buffer, int width, int height, int rateN, int rateD);
    private static native void nativeSendUyva(int index, ByteBuffer buffer, int width, int height, int rateN, int rateD);
    private static native void nativeFlush();
    private static native void nativeAudio(ByteBuffer buffer, int sampleRate, int channels, int samples);
    private static native int nativeConnections(int index);
    private static native String nativeVersion();
    private static native void nativeStop(int index);

    /// Чи є в цій збірці бібліотека NDI і чи підходить їй Android (з 7.0).
    static synchronized boolean available() {
        if (!tried) {
            tried = true;
            try {
                if (Build.VERSION.SDK_INT < 24) throw new UnsupportedOperationException();
                System.loadLibrary("ndi");
                System.loadLibrary("slovondi");
                loaded = true;
            } catch (Throwable missing) {
                loaded = false;
            }
        }
        return loaded;
    }

    /// Чому NDI недоступний — для вкладки «Виводи».
    static String whyMissing() {
        if (Build.VERSION.SDK_INT < 24) return W.t("NDI працює з Android 7.0; на цьому пристрої старіший Android.");
        return W.t("У цій збірці немає бібліотеки NDI (tools/fetch-ndi.sh).");
    }

    static String version() {
        try {
            return available() ? nativeVersion() : "";
        } catch (Throwable e) {
            return "";
        }
    }

    static boolean on() { return running; }

    /// Кадри йдуть з відеокарти (а не малюються процесором).
    static boolean fast() { return running && gpu; }

    /// Увімкнути чи вимкнути вивід за налаштуванням «ndi».
    static synchronized void apply(Context context) {
        boolean want = Prefs.b("ndi", false) && available();
        if (want == running) return;
        if (!want) {
            stop();
            return;
        }
        // Колишнє «Прозоре тло» на основному джерелі — тепер окреме прозоре джерело, основне лишається повним.
        if (Prefs.b("ndiKeyed", false)) {
            Prefs.put("ndiKeyed", false);
            Prefs.put("ndiKey", true);
        }
        nsd = (NsdManager) context.getApplicationContext().getSystemService(Context.NSD_SERVICE);
        machineName(context);
        running = true;
        int my;
        synchronized (startLock) { my = ++gen; }
        problem = "";
        Stage.add((Stage.Listener) I);
        Stage.add((Stage.FocusListener) I);
        Media.I.add(I);
        // Прозорі кадри — відеокартою, якщо вона вміє (поверхню створює «програма»; без неї — процесор).
        int mask = (noBg() ? 1 : 0) | (keySource() ? 2 : 0);
        int w = width() & ~3, h = (w * 9 / 16) & ~1;
        appContext = context.getApplicationContext();
        alphaSurface = mask != 0 && !alphaBroken && !Prefs.b("ndiForceCpu", false) ? Program.setNdiAlpha(I, w, h, fps(), mask) : null;
        alphaGpu = alphaSurface != null;
        if (mask != 0 && !alphaGpu) android.util.Log.w("SlovoNdi", "прозорі кадри малює процесор: відеокарта не дала поверхні");
        thread = new Thread(() -> loop(my), "slovo-ndi");
        thread.start();
        if (keySource()) {
            keyThread = new Thread(() -> keyLoop(my), "slovo-ndi-key");
            keyThread.start();
        }
        if (alphaGpu) {
            android.view.Surface surface = alphaSurface;
            alphaThread = new Thread(() -> alphaDraw(my, surface, w, h), "slovo-ndi-alpha");
            alphaThread.start();
        }
    }

    /// Перезапустити з новими налаштуваннями (назва, розмір кадру).
    static void restart(Context context) {
        stop();
        apply(context);
    }

    static synchronized void stop() {
        if (!running) return;
        // Спершу відключити відеокарту — після цього кадрів у бібліотеку більше не надійде.
        Program.setNdi(null, 0, 0, 0);
        synchronized (startLock) { gen++; }
        running = false;
        Stage.remove((Stage.Listener) I);
        Stage.remove((Stage.FocusListener) I);
        Media.I.remove(I);
        synchronized (wake) { wake.notifyAll(); }
        for (Thread t : new Thread[] {thread, keyThread, alphaThread}) {
            if (t == null) continue;
            try { t.join(2000); } catch (InterruptedException ignored) { }
        }
        // Поверхню шару без фону — лише тепер, коли його потік уже не малює (інакше він «помилився» б на ній).
        Program.stopNdiAlpha();
        // Передавачі руйнує той, хто зупиняє: потоки, що запізнились, уже не поточні й чужого не чіпають,
        // а нового запуску ще немає (номер змінено під тим самим замком, під яким передавач створюється).
        synchronized (startLock) {
            try {
                nativeStop(0);
                nativeStop(1);
            } catch (Throwable ignored) { }
        }
        gpu = false;
        gpuReady = false;
        alphaGpu = false;
        alphaSurface = null;
        thread = null;
        keyThread = null;
        alphaThread = null;
        connections = 0;
        keyConnections = 0;
        changed();
    }

    /// Ім'я пристрою для NDI: файл ndi-config.v1.json і змінна NDI_CONFIG_DIR — так велить документація NDI SDK.
    /// Діє лише до першого запуску бібліотеки (NDIlib_initialize) — після зміни імені треба перезапустити програму.
    private static void machineName(Context context) {
        try {
            File dir = new File(context.getFilesDir(), "ndi");
            //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
            String name = Names.device().toUpperCase(java.util.Locale.ROOT);
            String json = "{\"ndi\":{\"machinename\":" + org.json.JSONObject.quote(name) + "}}";
            try (FileOutputStream out = new FileOutputStream(new File(dir, "ndi-config.v1.json"))) {
                out.write(json.getBytes(StandardCharsets.UTF_8));
            }
            android.system.Os.setenv("NDI_CONFIG_DIR", dir.getAbsolutePath(), true);
        } catch (Throwable ignored) { }
    }

    @Override
    public void onStage() { poke(); }

    @Override
    public void onFocus(boolean zoomChanged) { poke(); }

    @Override
    public void onMedia() { poke(); }

    private static void poke() {
        synchronized (wake) { wake.notifyAll(); }
    }

    private static boolean wifi() { return Prefs.b("ndiWifi", false); }

    /// Друге, прозоре джерело (текст і титри без тла).
    static boolean keySource() { return !wifi() && Prefs.b("ndiKey", false); }

    /// Основне джерело «Без фону» — прозоре (у режимі Wi-Fi прозорості немає: кадр менший і без каналу прозорості).
    static boolean noBg() { return !wifi() && Keying.on(Keying.NDI); }

    /// Основне джерело зараз іде без фону.
    static volatile boolean mainKeyed;

    /// Назва прозорого джерела: «Slovo Key».
    static String keyName() { return Prefs.s("ndiName", "Slovo") + " Key"; }

    private static int width() { return wifi() ? 640 : Prefs.i("ndiW", 1280); }

    /// Рух у залі (відео, YouTube): частота NDI — не нижче 30 к/с. Ролики йдуть 30 чи 60 к/с, а від 25 приймач
    /// отримує кожен шостий кадр двічі (періодичні «мікрозупинки»); для слайдів лишається вибране в налаштуваннях.
    /// Викликається при кожній зміні залу; кадри з відеокарти — без перестворення джерела.
    static void tune() {
        if (!running || !gpuReady || wifi()) return;
        Slide s = Stage.shown();
        boolean motion = s.kind == Slide.YOUTUBE || s.kind == Slide.VIDEO && Media.I.playing();
        int want = fps();
        if (motion && want < 30) want = 30;
        if (want == sendFps) return;
        sendFps = want;
        Program.setNdiRate(want);
    }

    private static int fps() { return wifi() ? 15 : Math.max(1, Math.min(60, Prefs.i("ndiFps", 25))); }

    /// Кадр UYVY з відеокарти (потік відеокарти). Бібліотека стискає його асинхронно.
    @Override
    public void uyvy(ByteBuffer frame, int width, int height, int slot) {
        if (!running || !gpu) return;
        nativeSendUyvy(frame, width, height, sendFps * 1000, 1000);
        frames++;
    }

    /// Прозорий кадр UYVA з відеокарти для джерела `index` (потік відеокарти), асинхронно.
    @Override
    public void uyva(int index, ByteBuffer frame, int width, int height) {
        if (!running || !alphaGpu) return;
        nativeSendUyva(index, frame, width, height, sendFps * 1000, 1000);
        if (index == 0) frames++; else keyFrames++;
    }

    /// Звук того, що грає «Слово»: 16 біт, канали переплетені (з SoundTap).
    static void audio(ByteBuffer pcm, int sampleRate, int channels, int samples) {
        // Звук у NDI вимикається окремо: старі приймачі (NDI 4) зі звуком від NDI 6 не показують і картинки.
        if (!running || connections == 0 || !Prefs.b("ndiSound", true)) return;
        try {
            nativeAudio(pcm, sampleRate, channels, samples);
            audioFrames++;
        } catch (Throwable ignored) { }
    }

    private static void loop(int my) {
        // Режим Wi-Fi — як джерело «Слово Wi-Fi» у програмі для Mac: у повного NDI немає інших важелів
        // якості, крім розміру кадру й частоти. Менший кадр, рівний потік.
        int w = width() & ~1, h = (w * 9 / 16) & ~1;
        boolean started = false;
        try {
            started = startSender(my, 0, Prefs.s("ndiName", "Slovo"));
            if (!started) {
                if (gen == my) {
                    problem = W.t("бібліотека NDI не запустилась на цьому пристрої");
                    running = false;
                    changed();
                }
                return;
            }
            sendFps = fps();
            // «Без фону» основного джерела — справжня прозорість (UYVA): відеокартою (alphaDraw), а без неї — процесором.
            boolean noBg = noBg();
            mainKeyed = noBg;
            if (noBg && alphaGpu) {
                gpuReady = true;
                changed();
                watchLoop(my, 0);
                return;
            }
            // Головний шлях — кадр з відеокарти. Його немає лише тоді, коли відеокарта не дала кадру зали.
            boolean ready = !noBg && Program.canNdi() && !Prefs.b("ndiForceCpu", false);
            if (ready) {
                Program.setNdi(I, w, h, sendFps);
                ready = Program.canNdi();
            }
            gpuReady = ready;
            gpu = ready;
            if (noBg) android.util.Log.i("SlovoNdi", "основне джерело без фону (прозоре) — кадр малює процесор");
            else if (!ready) android.util.Log.w("SlovoNdi", "кадри малює процесор: " + Program.ndiProblem());
            changed();
            if (ready) gpuLoop(my); else cpuLoop(my, 0, w, h, noBg);
        } catch (Throwable error) {
            if (gen == my) problem = String.valueOf(error.getMessage());
        } finally {
            // Передавач і стан чіпає лише поточний запуск: старий потік, що запізнився, чужого не руйнує.
            if (gen == my) {
                try {
                    if (started) nativeStop(0);
                } catch (Throwable ignored) { }
                running = false;
                gpu = false;
                gpuReady = false;
                connections = 0;
                changed();
            }
        }
    }

    /// Кадри шле потік відеокарти (uyvy); тут — лише стежити, чи хтось дивиться (ніхто — рідше, батарея).
    private static void gpuLoop(int my) throws InterruptedException {
        long shown = -1;
        while (alive(my)) {
            connections = nativeConnections(0);
            if (connections != shown) {
                shown = connections;
                changed();
            }
            Program.setNdiIdle(connections == 0);
            synchronized (wake) { wake.wait(250); }
        }
    }

    /// Прозоре джерело — окремим потоком, свій передавач.
    private static void keyLoop(int my) {
        int w = width() & ~1, h = (w * 9 / 16) & ~1;
        boolean started = false;
        try {
            started = startSender(my, 1, keyName());
            if (started && alphaGpu) watchLoop(my, 1);
            else if (started) cpuLoop(my, 1, w, h, true);
        } catch (Throwable error) {
            if (gen == my) problem = String.valueOf(error.getMessage());
        } finally {
            if (gen == my) {
                try {
                    if (started) nativeStop(1);
                } catch (Throwable ignored) { }
                keyConnections = 0;
                changed();
            }
        }
    }

    /// Прозорі кадри шле потік відеокарти; тут — стежити, скільки дивляться (ніхто — кадр на секунду).
    private static void watchLoop(int my, int index) throws InterruptedException {
        long shown = -1;
        while (alive(my)) {
            int seen = nativeConnections(index);
            if (index == 0) connections = seen; else keyConnections = seen;
            if (seen != shown) {
                shown = seen;
                changed();
            }
            Program p = Program.get();
            if (p != null) p.alphaIdle = (noBg() ? connections : 0) + (keySource() ? keyConnections : 0) == 0;
            synchronized (wake) { wake.wait(250); }
        }
    }

    /// Шар без фону для прозорих джерел — полотном відеокарти на поверхні «програми». Малюється, лише коли
    /// щось змінилось (слайд, титри, указка) і під час переходу — кожен кадр; темп у мережу тримає «програма».
    /// Відео й YouTube у шар не потрапляють: тоді «програма» бере основний кадр зали.
    private static void alphaDraw(int my, android.view.Surface surface, int w, int h) {
        android.graphics.Paint paint = new android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG);
        android.graphics.RectF dst = new android.graphics.RectF();
        Bitmap prev = null, cur = null;
        long key = -1, fadeStart = 0;
        int lastSeq = -1, fadeMs = 0, effect = HallView.NONE;
        boolean dirty = true, hardware = Build.VERSION.SDK_INT >= 23;
        int fps = fps();
        try {
            while (alive(my)) {
                Slide s = Stage.shown();
                long now = Stage.seq * 1_000_003L + Stage.focusSeq * 31L + Stage.captionSeq * 7L;
                if (now != key || cur == null) {
                    long c0 = android.os.SystemClock.uptimeMillis();
                    Bitmap fresh = compose(my, w, h, true, false);
                    alphaComposeMaxMs = Math.max(alphaComposeMaxMs, android.os.SystemClock.uptimeMillis() - c0);
                    if (!alive(my)) break;
                    if (fresh != null) {
                        if (cur != null && Stage.seq != lastSeq) {
                            // Новий слайд — перехід від попереднього шару. Бітмапи не звільняємо вручну: їх може
                            // ще дочитувати відеокарта — звільнить збирач сміття.
                            prev = cur;
                            effect = Stage.effectFor(s);
                            fadeMs = s.instant ? 0 : Stage.effectMs(s);
                            fadeStart = android.os.SystemClock.uptimeMillis();
                        }
                        lastSeq = Stage.seq;
                        cur = fresh;
                        key = now;
                        dirty = true;
                    }
                }
                if (cur == null) {
                    synchronized (wake) { wake.wait(200); }
                    continue;
                }
                float t = prev == null || fadeMs <= 0 || effect == HallView.NONE ? 1f
                    : HallView.ease((android.os.SystemClock.uptimeMillis() - fadeStart) / (float) fadeMs);
                // Перехід іде (`prev`) — кожен кадр; щойно скінчився — ще раз, уже кінцевий кадр (t = 1).
                if (dirty || prev != null) {
                    long d0 = android.os.SystemClock.uptimeMillis();
                    android.graphics.Canvas c = null;
                    // Версія названа й тут прямо (у `hardware` вона вже врахована): tools/check-api.py бачить лише
                    // перевірку, написану в умові, а не сховану в змінну. Поведінка та сама.
                    if (hardware && Build.VERSION.SDK_INT >= 23) {
                        try {
                            c = surface.lockHardwareCanvas();
                        } catch (Throwable e) {
                            // Полотно відеокарти не дали — далі програмне (те саме, лише повільніше); змішувати не можна.
                            hardware = false;
                            android.util.Log.w("SlovoNdi", "шар без фону: полотна відеокарти немає: " + e.getMessage());
                        }
                    }
                    if (c == null) c = surface.lockCanvas(null);
                    try {
                        c.drawColor(0, android.graphics.PorterDuff.Mode.CLEAR);
                        if (t < 1f) HallView.drawTransition(c, w, h, prev, cur, t, effect, true, paint, dst);
                        else c.drawBitmap(cur, 0, 0, paint);
                    } finally {
                        surface.unlockCanvasAndPost(c);
                    }
                    alphaDrawn++;
                    alphaDrawMaxMs = Math.max(alphaDrawMaxMs, android.os.SystemClock.uptimeMillis() - d0);
                    dirty = false;
                    if (t >= 1f) prev = null;
                }
                if (t < 1f) {
                    Thread.sleep(Math.max(1, 1000 / fps));
                } else {
                    synchronized (wake) {
                        if (alive(my) && now == Stage.seq * 1_000_003L + Stage.focusSeq * 31L + Stage.captionSeq * 7L) wake.wait(1000);
                    }
                }
            }
        } catch (Throwable error) {
            // Поверхню забрали («програму» перезапущено) чи полотно не далось — сказати (видно у «Виводах» і звіті).
            if (alive(my)) {
                android.util.Log.w("SlovoNdi", "шар без фону зупинився — далі прозорі джерела малює процесор", error);
                alphaBroken = true;
                // Перезапустити NDI на процесорному шляху, щоб прозоре джерело не застигло.
                main.post(() -> {
                    if (gen == my && running && appContext != null) restart(appContext);
                });
            }
        }
    }

    /// Кадри, які малює процесор: прозоре джерело (`keyed`) і основне, коли відеокарта кадру не дає.
    /// Зміна слайда — з тим самим ефектом переходу, що й у залі (HallView.drawTransition).
    private static void cpuLoop(int my, int index, int w, int h, boolean keyed) throws InterruptedException {
        int fps = fps();
        ByteBuffer buffer = ByteBuffer.allocateDirect(w * h * 4);
        android.graphics.Paint paint = new android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG);
        android.graphics.RectF dst = new android.graphics.RectF();
        Bitmap prev = null, cur = null, mix = null;
        long key = -1, fadeStart = 0, shown = -1;
        int lastSeq = -1;
        int fadeMs = 0, effect = HallView.NONE;
        boolean clear = keyed;
        while (alive(my)) {
            int seen = nativeConnections(index);
            if (index == 0) connections = seen; else keyConnections = seen;
            if (seen != shown) {
                shown = seen;
                changed();
            }
            Slide s = Stage.shown();
            boolean video = (s.kind == Slide.VIDEO || Media.streamShown(s)) && Media.I.playing();
            long now = Stage.seq * 1_000_003L + Stage.focusSeq * 31L + Stage.captionSeq * 7L;
            if (video || now != key || cur == null) {
                Bitmap fresh = compose(my, w, h, keyed, true);
                if (!alive(my)) {
                    if (fresh != null) fresh.recycle();
                    break;
                }
                if (fresh != null) {
                    boolean newSlide = cur != null && Stage.seq != lastSeq && !video;
                    lastSeq = Stage.seq;
                    if (newSlide) {
                        if (prev != null) prev.recycle();
                        prev = cur;
                        effect = Stage.effectFor(s);
                        fadeMs = s.instant ? 0 : Stage.effectMs(s);
                        fadeStart = android.os.SystemClock.uptimeMillis();
                        clear = keyed || s.isMedia();
                    } else if (cur != null) {
                        cur.recycle();
                    }
                    cur = fresh;
                    key = now;
                }
            }
            if (cur == null) {
                synchronized (wake) { wake.wait(200); }
                continue;
            }
            float t = prev == null || fadeMs <= 0 || effect == HallView.NONE ? 1f
                : HallView.ease((android.os.SystemClock.uptimeMillis() - fadeStart) / (float) fadeMs);
            Bitmap frame = cur;
            if (t < 1f) {
                if (mix == null) mix = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
                android.graphics.Canvas c = new android.graphics.Canvas(mix);
                c.drawColor(0, android.graphics.PorterDuff.Mode.CLEAR);
                HallView.drawTransition(c, w, h, prev, cur, t, effect, clear, paint, dst);
                frame = mix;
            } else if (prev != null) {
                prev.recycle();
                prev = null;
            }
            buffer.rewind();
            frame.copyPixelsToBuffer(buffer);
            nativeSend(index, buffer, w, h, w * 4, fps * 1000, 1000, keyed);
            if (index == 0) frames++; else keyFrames++;
            // Перехід, відео чи хтось дивиться — повний темп; інакше — кадр на секунду (батарея).
            boolean busy = t < 1f || video;
            long period = busy || seen > 0 ? 1000 / fps : 1000;
            if (busy) {
                Thread.sleep(Math.max(1, period));
            } else {
                synchronized (wake) {
                    if (alive(my) && now == Stage.seq * 1_000_003L + Stage.focusSeq * 31L + Stage.captionSeq * 7L) wake.wait(period);
                }
            }
        }
        if (prev != null) prev.recycle();
        if (cur != null) cur.recycle();
        if (mix != null) mix.recycle();
    }

    /// Кадр малюється в головному потоці (там живуть слайд, вигляд і шар відео).
    private static Bitmap compose(int my, int w, int h, boolean keyed, boolean video) {
        Bitmap[] result = new Bitmap[1];
        CountDownLatch done = new CountDownLatch(1);
        main.post(() -> {
            try {
                result[0] = Frames.compose(w, h, keyed, video);
            } catch (Throwable ignored) {
            } finally {
                done.countDown();
            }
        });
        // Чекати кадр, але не довше, ніж живе цей запуск: головний потік, що саме зупиняє NDI, кадру не намалює.
        long until = android.os.SystemClock.uptimeMillis() + 2000;
        try {
            while (!done.await(50, TimeUnit.MILLISECONDS)) {
                if (!alive(my) || android.os.SystemClock.uptimeMillis() > until) break;
            }
        } catch (InterruptedException ignored) { }
        return result[0];
    }

    private static void changed() {
        main.post(() -> {
            if (onChange != null) onChange.run();
        });
    }
}
