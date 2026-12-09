package ua.church.slovo.android;

import android.app.Presentation;
import android.content.Context;
import android.graphics.SurfaceTexture;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.opengl.EGL14;
import android.opengl.EGLConfig;
import android.opengl.EGLContext;
import android.opengl.EGLDisplay;
import android.opengl.EGLExt;
import android.opengl.EGLSurface;
import android.opengl.GLES11Ext;
import android.opengl.GLES20;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Display;
import android.view.Surface;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/// Єдиний кадр зали — «програма», як у мікшерах трансляції.
///
/// Зал малюється рівно один раз — на невидимому екрані Android (віртуальний
/// дисплей) — і система сама складає кадр: слайди з ефектами, відео, ролик
/// YouTube, указку й наближення, титри. Готовий кадр приходить на відеокарту
/// (SurfaceTexture), і звідти копіюється всім виводам одразу:
///  • екранам — зовнішньому по кабелю, монітору в головному вікні, залу на весь
///    екран (копія на відеокарті, процесор не працює);
///  • кодеру H.264 — рівно з його частотою кадрів (нерухомий кадр повторюється);
///  • NDI — перетворений на відеокарті в UYVY 4:2:2 (так радить документація NDI:
///    без перетворення кольору на процесорі й удвічі менше байт), потім
///    асинхронна відправка.
///
/// Так виводи завжди однакові, відео декодується один раз, і головний потік
/// програми вільний від малювання для мережі — звідси й плавність NDI.
///
/// «Без фону» (Keying.java) для екранів і кодера — другий невидимий екран із тим
/// самим залом без тла на рівному кольорі (HallLayout.KEYED). Кожен вивід бере
/// свій кадр: з фоном чи без. Коли в залі відео чи YouTube, вивід без фону бере
/// основний кадр (відео — це те, що показують, а не тло).
///
/// Відкрита основа: прийоми EGL/SurfaceTexture/кодер — як у прикладах Google «Grafika»
/// (Apache 2.0); перетворення в UYVY — стандартні коефіцієнти BT.709.
final class Program implements SurfaceTexture.OnFrameAvailableListener {

    interface UyvySink {
        /// Кадр UYVY готовий (потік відеокарти). Буфер дійсний до наступного виклику з тим самим номером.
        void uyvy(ByteBuffer frame, int width, int height, int slot);
    }

    /// Прозорий кадр NDI (UYVA: UYVY, за ним прозорість) для джерела `index` (потік відеокарти).
    interface UyvaSink {
        void uyva(int index, ByteBuffer frame, int width, int height);
    }

    private static Program I;
    private static final int EGL_RECORDABLE_ANDROID = 0x3142;

    private HandlerThread thread;
    private Handler gl;
    private EGLDisplay dpy = EGL14.EGL_NO_DISPLAY;
    private EGLContext ctx = EGL14.EGL_NO_CONTEXT;
    private EGLConfig config;
    private EGLSurface pbuffer = EGL14.EGL_NO_SURFACE;
    private int oes;
    private SurfaceTexture texture;
    private Surface input;
    private final float[] matrix = new float[16];
    private boolean hasFrame;
    private VirtualDisplay display;
    private Presentation presentation;
    private int width, height;
    private int copyProgram, uyvyProgram, uyvaColorProgram, uyvaAlphaProgram;
    private volatile String problem = "";
    /// Чому кадри для NDI не з відеокарти (шейдер UYVY не зібрався); порожньо — усе гаразд.
    private volatile String ndiProblem = "";
    private long frames;

    /// Вікно, куди копіюється кадр: екран по кабелю, монітор у вікні, зал на весь екран.
    private static final class Window {
        final Object surface;
        EGLSurface egl = EGL14.EGL_NO_SURFACE;
        int w, h;

        Window(Object surface, int w, int h) {
            this.surface = surface;
            this.w = w;
            this.h = h;
        }
    }

    private final CopyOnWriteArrayList<Window> windows = new CopyOnWriteArrayList<>();

    // Кодер H.264
    private EGLSurface encoder = EGL14.EGL_NO_SURFACE;
    private int encoderW, encoderH;
    private long encoderPeriodMs = 40;
    /// Кадри кодера й NDI йдуть по рівній сітці (минулий момент + точний період у наносекундах), а не «через період
    /// від початку кожного кадру»: інакше затримка пробудження накопичується, темп з'їжджає, а відео (YouTube 25/30/60
    /// к/с) приймач бачить із періодичними дублями й пропусками — «мікрозупинками».
    private long encoderPeriodNs = 40_000_000L, encoderNextNs;
    private final Runnable encoderTick = this::encoderTick;

    // NDI (UYVY)
    private UyvySink ndi;
    private int ndiW, ndiH;
    private long ndiPeriodMs = 40;
    private long ndiPeriodNs = 40_000_000L, ndiNextNs;
    private int fbo, fboTexture, ndiSlot;
    private final ByteBuffer[] ndiBuffers = new ByteBuffer[2];
    private final Runnable ndiTick = this::ndiTick;
    /// Частота NDI, коли ніхто не дивиться: кадр на секунду (батарея).
    volatile boolean ndiIdle;

    // NDI з прозорістю (UYVA): «Slovo Key» і основне джерело «Без фону». Шар без фону малює Ndi (полотно
    // відеокарти на поверхні `alphaInput`), тут — лише перетворення в UYVA й читання; коли в залі відео чи
    // YouTube (і перехід минув) — непрозорий основний кадр, тобто саме відео.
    private int alphaOes;
    private SurfaceTexture alphaTexture;
    private Surface alphaInput;
    private final float[] alphaMatrix = new float[16];
    private boolean alphaHasFrame;
    private volatile long alphaFrames, alphaSent;
    private int alphaW, alphaH, alphaSlot, alphaLast = -1;
    private long alphaPeriodMs = 40, alphaVersion = Long.MIN_VALUE;
    /// Кому слати: біт 0 — основне джерело, біт 1 — «… Key».
    private volatile int alphaSenders;
    private UyvaSink alphaSink;
    private final int[] alphaFbo = new int[4];   // {кадр кольору, його текстура, кадр прозорості, його текстура}
    private final ByteBuffer[] alphaBuffers = new ByteBuffer[2];
    private final Runnable alphaTick = this::alphaTick;
    /// Ніхто не дивиться прозорих джерел — кадр на секунду.
    volatile boolean alphaIdle;

    // Кадр зали без фону (другий невидимий екран) — для екранів і кодера, де вибрано «Без фону».
    private int keyOes;
    private SurfaceTexture keyTexture;
    private Surface keyInput;
    private final float[] keyMatrix = new float[16];
    private boolean keyHasFrame;
    private VirtualDisplay keyDisplay;
    private Presentation keyPresentation;
    private long keyFrames;
    /// Хто бере кадр без фону: екрани («Без фону» зали) і кодер («Без фону» потоку); колір замість фону.
    private volatile boolean keyHall, keyLive;
    private volatile int keyColor = 0xFF000000;
    /// Коли в залі змінився слайд (для виводів без фону: відео беремо з основного кадру, щойно минув перехід).
    private int keySeq = -1;
    private long keySeqAt;

    private Program() { }

    static Program get() { return I; }

    static String problem() { return I == null ? "" : I.problem; }

    // MARK: Запуск

    /// Запустити (або підігнати розмір) за тим, які виводи є: зовнішній екран задає пропорції зали,
    /// потік і NDI — найменший розмір кадру. Лише з головного потоку.
    static void apply(Context context) {
        if (!Prefs.b("gpuProgram", true) || failed) {
            stop();
            return;
        }
        int[] size = size(context);
        start(context, size[0], size[1]);
        Program p = I;
        if (p != null) p.syncKeyed(context);
    }

    /// Роздільність зали на вибір (висота кадру); 0 — «Авто».
    static final int[] HEIGHTS = {0, 540, 720, 1080, 1440, 2160};

    /// Розмір кадру зали. «Авто»: як у зовнішнього екрана (до 1920 по довшій стороні), а без нього — 16:9 за
    /// найбільшим з увімкнених виводів. Вибрана роздільність («Роздільність зали»): висота — як вибрано,
    /// пропорції — зовнішнього екрана (проектор 16:10, старий 4:3) або 16:9.
    @SuppressWarnings("deprecation")
    static int[] size(Context context) {
        int w = 1280;
        if (Prefs.b("live", false) || LiveStream.forReceivers) w = Math.max(w, LiveStream.widthSetting());
        if (Prefs.b("ndi", false) && !Prefs.b("ndiWifi", false)) w = Math.max(w, Prefs.i("ndiW", 1280));
        w = Math.min(1920, w);
        int h = w * 9 / 16;
        float aspect = 16f / 9f;
        if (Prefs.b("externalDisplay", true)) {
            DisplayManager dm = (DisplayManager) context.getSystemService(Context.DISPLAY_SERVICE);
            Display[] ds = dm.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION);
            if (ds.length > 0) {
                android.graphics.Point real = new android.graphics.Point();
                ds[0].getRealSize(real);
                if (real.x > 0 && real.y > 0) {
                    float k = Math.min(1f, 1920f / Math.max(real.x, real.y));
                    w = Math.round(real.x * k);
                    h = Math.round(real.y * k);
                    aspect = (float) real.x / real.y;
                }
            }
        }
        int chosen = Prefs.i("hallH", 0);
        if (chosen > 0) {
            h = chosen;
            w = Math.round(h * aspect);
            if (w > 3840) {
                w = 3840;
                h = Math.round(w / aspect);
            }
        }
        return new int[] {Math.max(64, w & ~1), Math.max(64, h & ~1)};
    }

    /// Вибрати роздільність зали (0 — «Авто»). Ту саму беруть потік H.264, NDI й кадри для приймачів
    /// (не більше 1920×1080: більше мережею не має сенсу) — щоб не шукати три окремі налаштування.
    static void setHall(Context context, int height) {
        Prefs.put("hallH", height);
        if (height > 0) {
            int w = Math.min(1920, height * 16 / 9);
            Prefs.put("liveW", w >= 1920 ? 1920 : w >= 1280 ? 1280 : 960);
            Prefs.put("ndiW", w >= 1920 ? 1920 : w >= 1280 ? 1280 : 960);
            Prefs.put("frameW", w >= 1920 ? 1920 : w >= 1280 ? 1280 : 960);
        }
        apply(context);
        LiveStream.restart(context);
        if (Ndi.on()) Ndi.restart(context);
        Stage.changed();
    }

    /// Роздільність зали словами: «Авто · 1280×720» чи «1920×1080».
    static String hallName() {
        Program p = I;
        String now = p == null ? "" : p.width + "×" + p.height;
        return Prefs.i("hallH", 0) == 0 ? W.t("Авто") + (now.isEmpty() ? "" : " · " + now) : now.isEmpty() ? Prefs.i("hallH", 0) + "p" : now;
    }

    /// Відеокарта вже раз відмовила — далі виводи малюють самі (як до «програми»).
    private static boolean failed;

    private static void start(Context context, int w, int h) {
        if (I != null) {
            if (I.width != w || I.height != h) I.resize(w, h);
            return;
        }
        Program p = new Program();
        if (p.open(context, w, h)) {
            I = p;
        } else {
            failed = true;
            android.util.Log.w("SlovoProgram", "без програми: " + p.problem);
            lastProblem = p.problem;
            p.close();
        }
    }

    /// Чому «програма» не запустилась (для «Виводів» і перевірок).
    static String lastProblem = "";

    static void stop() {
        Program p = I;
        I = null;
        if (p != null) p.close();
    }

    private boolean open(Context context, int w, int h) {
        width = w;
        height = h;
        thread = new HandlerThread("slovo-program", android.os.Process.THREAD_PRIORITY_DISPLAY);
        thread.start();
        gl = new Handler(thread.getLooper());
        // Перший запуск драйвера відеокарти на телефоні буває довгим — чекаємо до 10 с.
        if (!onGl(10, () -> {
            initEgl();
            oes = newTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES);
            texture = new SurfaceTexture(oes);
            texture.setDefaultBufferSize(w, h);
            texture.setOnFrameAvailableListener(this, gl);
            input = new Surface(texture);
            copyProgram = program(VERTEX, COPY);
            try {
                uyvyProgram = program(VERTEX, UYVY);
            } catch (Throwable e) {
                // Без перетворення в UYVY екрани й потік працюють; NDI тоді малює процесор.
                uyvyProgram = 0;
                ndiProblem = String.valueOf(e.getMessage());
                android.util.Log.w("SlovoProgram", "UYVY: " + ndiProblem);
            }
            try {
                uyvaColorProgram = program(VERTEX, UYVA_COLOR);
                uyvaAlphaProgram = program(VERTEX, UYVA_ALPHA);
            } catch (Throwable e) {
                // Прозорі кадри NDI тоді малює процесор (RGBA), як раніше.
                uyvaColorProgram = uyvaAlphaProgram = 0;
                android.util.Log.w("SlovoProgram", "UYVA: " + e.getMessage());
            }
        })) {
            problem = W.t("відеокарта не дала створити кадр зали: ") + problem;
            return false;
        }
        try {
            DisplayManager dm = (DisplayManager) context.getSystemService(Context.DISPLAY_SERVICE);
            display = dm.createVirtualDisplay("Slovo program", w, h, dpi(h), input, DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY);
            presentation = hall(context, display.getDisplay());
            syncKeyed(context);
            return true;
        } catch (Throwable e) {
            problem = W.t("Android не дав створити невидимий екран зали: ") + e.getMessage();
            return false;
        }
    }

    private static int dpi(int h) { return Math.max(120, h * 213 / 720); }

    private void resize(int w, int h) {
        width = w;
        height = h;
        onGl(() -> {
            texture.setDefaultBufferSize(w, h);
            if (keyTexture != null) keyTexture.setDefaultBufferSize(w, h);
        });
        try {
            if (display != null) display.resize(w, h, dpi(h));
            if (keyDisplay != null) keyDisplay.resize(w, h, dpi(h));
        } catch (Throwable ignored) { }
    }

    // MARK: Без фону

    /// Відкрити чи закрити другий невидимий екран (зал без фону) — за тим, чи комусь він потрібен. Лише з головного потоку.
    private void syncKeyed(Context context) {
        keyColor = Keying.color();
        boolean hall = Keying.on(Keying.HALL), live = Keying.on(Keying.LIVE);
        boolean want = hall || live;
        if (want && keyDisplay == null) {
            if (!onGl(() -> {
                keyOes = newTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES);
                keyTexture = new SurfaceTexture(keyOes);
                keyTexture.setDefaultBufferSize(width, height);
                keyTexture.setOnFrameAvailableListener(this, gl);
                keyInput = new Surface(keyTexture);
                keyHasFrame = false;
            })) {
                android.util.Log.w("SlovoProgram", "без фону: відеокарта не дала другого кадру: " + problem);
                want = false;
            } else {
                try {
                    DisplayManager dm = (DisplayManager) context.getSystemService(Context.DISPLAY_SERVICE);
                    keyDisplay = dm.createVirtualDisplay("Slovo program key", width, height, dpi(height), keyInput,
                        DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY);
                    keyPresentation = keyed(context, keyDisplay.getDisplay());
                } catch (Throwable e) {
                    android.util.Log.w("SlovoProgram", "без фону: невидимий екран не створено: " + e.getMessage());
                    closeKeyed();
                    want = false;
                }
            }
        } else if (!want && keyDisplay != null) {
            closeKeyed();
        }
        keyHall = want && hall;
        keyLive = want && live;
        if (gl != null) gl.post(this::drawWindows);
    }

    private void closeKeyed() {
        try { if (keyPresentation != null) keyPresentation.dismiss(); } catch (Exception ignored) { }
        try { if (keyDisplay != null) keyDisplay.release(); } catch (Exception ignored) { }
        keyPresentation = null;
        keyDisplay = null;
        keyHall = false;
        keyLive = false;
        if (gl == null) return;
        // Без очікування: головний потік не чекає відеокарту (вона може саме віддавати кадр кодеру). Наступне
        // відкриття стане в ту саму чергу потоку відеокарти після цього — порядок зберігається.
        gl.post(() -> {
            try {
                if (keyTexture != null) keyTexture.release();
                if (keyInput != null) keyInput.release();
                if (keyOes != 0) GLES20.glDeleteTextures(1, new int[] {keyOes}, 0);
            } catch (Throwable ignored) { }
            keyTexture = null;
            keyInput = null;
            keyOes = 0;
            keyHasFrame = false;
        });
    }

    private static Presentation keyed(Context context, Display d) {
        Presentation p;
        try {
            p = new KeyedPresentation(context.getApplicationContext(), d);
            p.show();
        } catch (Throwable noToken) {
            p = new KeyedPresentation(context, d);
            p.show();
        }
        return p;
    }

    private static final class KeyedPresentation extends Presentation {
        KeyedPresentation(Context outer, Display display) {
            super(outer, display, R.style.Theme_Slovo_Hall);
        }

        @Override
        protected void onCreate(Bundle state) {
            super.onCreate(state);
            setContentView(new HallLayout(getContext(), HallLayout.KEYED));
        }
    }

    /// Вивід без фону бере основний кадр: у залі відео чи YouTube, і перехід до нього вже минув
    /// (поки триває — видно, як гасне текст слайда на кольорі, а не перехід із тлом). Потік відеокарти.
    private boolean keyedFromProgram() {
        Slide s = Stage.shown();
        long now = SystemClock.uptimeMillis();
        int ms = s.instant ? 0 : Stage.effectMs(s);
        if (Stage.seq != keySeq) {
            keySeq = Stage.seq;
            keySeqAt = now;
            // Відео на паузі нових кадрів не дає — перемалювати екрани самим, щойно перехід мине.
            if (s.isMedia()) gl.postDelayed(this::drawWindows, ms + 80);
        }
        return s.isMedia() && now - keySeqAt >= ms + 40;
    }

    /// Кадр для виводу w×h: з фоном (основний) чи без (`keyed`).
    private void drawOut(int w, int h, boolean keyed) {
        if (!keyed) {
            drawFit(w, h, oes, matrix, 0xFF000000);
            return;
        }
        if (hasFrame && keyedFromProgram()) {
            drawFit(w, h, oes, matrix, keyColor);
        } else if (keyHasFrame) {
            drawFit(w, h, keyOes, keyMatrix, keyColor);
        } else {
            clear(w, h, keyColor);
        }
    }

    long keyFrames() { return keyFrames; }

    boolean keyedOpen() { return keyDisplay != null; }

    private void close() {
        closeKeyed();
        try { if (presentation != null) presentation.dismiss(); } catch (Exception ignored) { }
        try { if (display != null) display.release(); } catch (Exception ignored) { }
        if (thread == null) return;
        onGl(() -> {
            alphaSink = null;
            releaseAlpha();
            for (Window win : windows) releaseSurface(win.egl);
            windows.clear();
            releaseSurface(encoder);
            encoder = EGL14.EGL_NO_SURFACE;
            if (texture != null) texture.release();
            if (input != null) input.release();
            if (dpy != EGL14.EGL_NO_DISPLAY) {
                EGL14.eglMakeCurrent(dpy, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT);
                releaseSurface(pbuffer);
                EGL14.eglDestroyContext(dpy, ctx);
                EGL14.eglTerminate(dpy);
            }
        });
        thread.quitSafely();
    }

    /// Зал на невидимому екрані. Спершу без вікна програми (тоді зал живе, поки вікно
    /// перебудовується), а якщо Android так не дасть — у межах вікна.
    static Presentation hall(Context context, Display d) {
        Presentation p;
        try {
            p = new HallPresentation(context.getApplicationContext(), d);
            p.show();
        } catch (Throwable noToken) {
            p = new HallPresentation(context, d);
            p.show();
        }
        return p;
    }

    private static final class HallPresentation extends Presentation {
        HallPresentation(Context outer, Display display) {
            super(outer, display, R.style.Theme_Slovo_Hall);
        }

        @Override
        protected void onCreate(Bundle state) {
            super.onCreate(state);
            setContentView(new HallLayout(getContext(), HallLayout.PROGRAM));
        }
    }

    // MARK: Виводи

    /// Додати вікно (Surface чи SurfaceTexture) розміром w×h — кадр зали копіюватиметься туди.
    static void addWindow(Object surface, int w, int h) {
        Program p = I;
        if (p == null) return;
        p.gl.post(() -> {
            for (Window win : p.windows) {
                if (win.surface == surface) {
                    win.w = w;
                    win.h = h;
                    p.drawWindows();
                    return;
                }
            }
            Window win = new Window(surface, w, h);
            try {
                win.egl = EGL14.eglCreateWindowSurface(p.dpy, p.config, surface, new int[] {EGL14.EGL_NONE}, 0);
            } catch (Throwable e) {
                return;
            }
            if (win.egl == EGL14.EGL_NO_SURFACE) return;
            p.windows.add(win);
            p.drawWindows();
        });
    }

    /// Прибрати вікно — і дочекатися, поки відеокарта його відпустить (потім поверхню можна знищувати).
    static void removeWindow(Object surface) {
        Program p = I;
        if (p == null) return;
        p.onGl(() -> {
            for (Window win : p.windows) {
                if (win.surface == surface) {
                    p.windows.remove(win);
                    p.releaseSurface(win.egl);
                }
            }
        });
    }

    /// Кодер H.264: вхідна поверхня кодера, розмір і частота. `null` — відключити.
    /// `false` — відеокарта не відповіла вчасно.
    static boolean setEncoder(Surface surface, int w, int h, int fps) {
        Program p = I;
        if (p == null) return true;
        return p.onGl(() -> {
            p.gl.removeCallbacks(p.encoderTick);
            p.releaseSurface(p.encoder);
            p.encoder = EGL14.EGL_NO_SURFACE;
            if (surface == null) return;
            p.encoder = EGL14.eglCreateWindowSurface(p.dpy, p.config, surface, new int[] {EGL14.EGL_NONE}, 0);
            p.encoderW = w;
            p.encoderH = h;
            p.encoderPeriodMs = Math.max(10, 1000L / Math.max(1, fps));
            p.encoderPeriodNs = 1_000_000_000L / Math.max(1, fps);
            p.encoderNextNs = 0;
            p.gl.post(p.encoderTick);
        });
    }

    /// NDI: кадри UYVY розміром w×h з частотою fps. `null` — відключити.
    /// Чи може відеокарта давати кадри для NDI.
    static boolean canNdi() {
        Program p = I;
        return p != null && p.uyvyProgram != 0;
    }

    static String ndiProblem() {
        Program p = I;
        return p == null ? lastProblem : p.ndiProblem;
    }

    static void setNdi(UyvySink sink, int w, int h, int fps) {
        Program p = I;
        if (p == null || p.uyvyProgram == 0 && sink != null) return;
        p.onGl(() -> {
            p.gl.removeCallbacks(p.ndiTick);
            p.ndi = sink;
            if (sink == null) {
                p.releaseFbo();
                return;
            }
            p.ndiW = w & ~1;
            p.ndiH = h;
            p.ndiPeriodMs = Math.max(10, 1000L / Math.max(1, fps));
            p.ndiPeriodNs = 1_000_000_000L / Math.max(1, fps);
            p.ndiNextNs = 0;
            p.makeFbo(p.ndiW / 2, p.ndiH);
            p.ndiFrame = -1;
            p.ndiLast = -1;
            for (int i = 0; i < 2; i++) p.ndiBuffers[i] = ByteBuffer.allocateDirect(p.ndiW * p.ndiH * 2).order(ByteOrder.nativeOrder());
            p.gl.post(p.ndiTick);
        });
    }

    /// Змінити частоту NDI «на льоту» (без перестворення буферів): наприклад 30 к/с, поки грає відео чи YouTube.
    static void setNdiRate(int fps) {
        Program p = I;
        if (p == null) return;
        p.onGl(() -> {
            p.ndiPeriodMs = Math.max(10, 1000L / Math.max(1, fps));
            p.ndiPeriodNs = 1_000_000_000L / Math.max(1, fps);
            p.ndiNextNs = 0;
        });
    }

    /// Ніхто не дивиться NDI — кадр на секунду (батарея); дивляться — повна частота.
    static void setNdiIdle(boolean idle) {
        Program p = I;
        if (p != null) p.ndiIdle = idle;
    }

    // MARK: NDI з прозорістю

    /// Чи може відеокарта давати прозорі кадри NDI (UYVA).
    static boolean canNdiAlpha() {
        Program p = I;
        return p != null && p.uyvaColorProgram != 0 && p.uyvaAlphaProgram != 0;
    }

    /// Прозорі кадри NDI w×h з частотою fps: повертає поверхню, на якій Ndi малює шар без фону (з будь-якого
    /// потоку, полотном відеокарти); `null` — не вийшло. Кадри йдуть у `sink` для джерел з маски `senders`.
    static Surface setNdiAlpha(UyvaSink sink, int w, int h, int fps, int senders) {
        Program p = I;
        if (p == null || !canNdiAlpha()) return null;
        Surface[] out = new Surface[1];
        if (!p.onGl(() -> {
            p.releaseAlpha();
            p.alphaW = w & ~3;
            p.alphaH = h & ~1;
            p.alphaPeriodMs = Math.max(10, 1000L / Math.max(1, fps));
            p.alphaOes = newTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES);
            p.alphaTexture = new SurfaceTexture(p.alphaOes);
            p.alphaTexture.setDefaultBufferSize(p.alphaW, p.alphaH);
            p.alphaTexture.setOnFrameAvailableListener(p, p.gl);
            p.alphaInput = new Surface(p.alphaTexture);
            p.alphaHasFrame = false;
            p.alphaLast = -1;
            p.alphaVersion = Long.MIN_VALUE;
            int[] fb = fbo(p.alphaW / 2, p.alphaH), fa = fbo(p.alphaW / 4, p.alphaH);
            p.alphaFbo[0] = fb[0];
            p.alphaFbo[1] = fb[1];
            p.alphaFbo[2] = fa[0];
            p.alphaFbo[3] = fa[1];
            for (int i = 0; i < 2; i++) p.alphaBuffers[i] = ByteBuffer.allocateDirect(p.alphaW * p.alphaH * 3).order(ByteOrder.nativeOrder());
            p.alphaSink = sink;
            p.alphaSenders = senders;
            p.gl.post(p.alphaTick);
            out[0] = p.alphaInput;
        })) return null;
        return out[0];
    }

    /// Відключити прозорі кадри NDI (Ndi зупиняється). Не чекає відеокарти.
    static void stopNdiAlpha() {
        Program p = I;
        if (p == null || p.gl == null) return;
        p.alphaSink = null;
        p.alphaSenders = 0;
        p.gl.post(p::releaseAlpha);
    }

    /// Скільки прозорих кадрів намальовано й скільки разів слано (для стенда).
    static long[] alphaCounts() {
        Program p = I;
        return p == null ? new long[] {0, 0} : new long[] {p.alphaFrames, p.alphaSent};
    }

    private void releaseAlpha() {
        gl.removeCallbacks(alphaTick);
        try {
            if (alphaTexture != null) alphaTexture.release();
            if (alphaInput != null) alphaInput.release();
        } catch (Throwable ignored) { }
        if (alphaOes != 0) GLES20.glDeleteTextures(1, new int[] {alphaOes}, 0);
        if (alphaFbo[0] != 0) GLES20.glDeleteFramebuffers(2, new int[] {alphaFbo[0], alphaFbo[2]}, 0);
        if (alphaFbo[1] != 0) GLES20.glDeleteTextures(2, new int[] {alphaFbo[1], alphaFbo[3]}, 0);
        java.util.Arrays.fill(alphaFbo, 0);
        alphaTexture = null;
        alphaInput = null;
        alphaOes = 0;
        alphaHasFrame = false;
        alphaLast = -1;
    }

    /// Кадр для джерел з прозорістю: новий — перетворити й прочитати; той самий — повторити (рівний темп).
    private void alphaTick() {
        UyvaSink sink = alphaSink;
        if (sink == null || alphaTexture == null) return;
        long next = SystemClock.uptimeMillis() + (alphaIdle ? 1000 : alphaPeriodMs);
        boolean fromProgram = hasFrame && keyedFromProgram();
        if (fromProgram || alphaHasFrame) {
            long version = fromProgram ? -1 - frames : alphaFrames;
            if (version != alphaVersion || alphaLast < 0) {
                long t0 = System.nanoTime();
                ByteBuffer out = alphaBuffers[alphaSlot];
                int tex = fromProgram ? oes : alphaOes;
                float[] m = fromProgram ? matrix : alphaMatrix;
                for (int plane = 0; plane < 2; plane++) {
                    int program = plane == 0 ? uyvaColorProgram : uyvaAlphaProgram;
                    GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, alphaFbo[plane * 2]);
                    int pw = plane == 0 ? alphaW / 2 : alphaW / 4;
                    GLES20.glViewport(0, 0, pw, alphaH);
                    GLES20.glUseProgram(program);
                    setUniforms(program, alphaW, alphaH, tex, m);
                    // Шар без фону намальовано саме в розмір кадру NDI — без полів.
                    if (!fromProgram) GLES20.glUniform4f(GLES20.glGetUniformLocation(program, "uFit"), 0, 0, 1, 1);
                    GLES20.glUniform2f(GLES20.glGetUniformLocation(program, "uSize"), alphaW, alphaH);
                    GLES20.glUniform1f(GLES20.glGetUniformLocation(program, "uOpaque"), fromProgram ? 1f : 0f);
                    quad(program, -1, -1, 1, 1);
                    out.position(plane == 0 ? 0 : alphaW * 2 * alphaH);
                    GLES20.glReadPixels(0, 0, pw, alphaH, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, out);
                }
                out.position(0);
                GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0);
                alphaLast = alphaSlot;
                alphaSlot = 1 - alphaSlot;
                alphaVersion = version;
                long waited = (System.nanoTime() - t0) / 1000;
                if (waited > ndiWaitMaxUs) ndiWaitMaxUs = waited;
            }
            int senders = alphaSenders;
            for (int i = 0; i < 2; i++) if ((senders & (1 << i)) != 0) sink.uyva(i, alphaBuffers[alphaLast], alphaW, alphaH);
            alphaSent++;
        }
        gl.postAtTime(alphaTick, next);
    }

    private static int[] fbo(int w, int h) {
        int tex = newTexture(GLES20.GL_TEXTURE_2D);
        GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, w, h, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null);
        int[] f = new int[1];
        GLES20.glGenFramebuffers(1, f, 0);
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, f[0]);
        GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, tex, 0);
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0);
        return new int[] {f[0], tex};
    }

    long frames() { return frames; }

    int width() { return width; }

    int height() { return height; }

    // MARK: Кадри

    @Override
    public void onFrameAvailable(SurfaceTexture st) {
        // Уже в потоці відеокарти (обробник задано при створенні).
        if (st != texture) {
            // Шар без фону для NDI (його малює Ndi).
            if (st == alphaTexture) {
                try {
                    EGL14.eglMakeCurrent(dpy, pbuffer, pbuffer, ctx);
                    alphaTexture.updateTexImage();
                    alphaTexture.getTransformMatrix(alphaMatrix);
                    alphaHasFrame = true;
                    alphaFrames++;
                } catch (Throwable e) {
                    problem = String.valueOf(e.getMessage());
                }
                return;
            }
            // Кадр зали без фону.
            try {
                if (st != keyTexture) return;
                EGL14.eglMakeCurrent(dpy, pbuffer, pbuffer, ctx);
                keyTexture.updateTexImage();
                keyTexture.getTransformMatrix(keyMatrix);
                keyHasFrame = true;
                keyFrames++;
                if (keyHall) drawWindows();
            } catch (Throwable e) {
                problem = String.valueOf(e.getMessage());
            }
            return;
        }
        try {
            EGL14.eglMakeCurrent(dpy, pbuffer, pbuffer, ctx);
            texture.updateTexImage();
            texture.getTransformMatrix(matrix);
            hasFrame = true;
            frames++;
            Trace.step(3, "кадр на відеокарті");
            drawWindows();
        } catch (Throwable e) {
            problem = String.valueOf(e.getMessage());
        }
    }

    private void drawWindows() {
        boolean keyed = keyHall;
        if (!hasFrame && !(keyed && keyHasFrame)) return;
        for (Window win : windows) {
            if (!EGL14.eglMakeCurrent(dpy, win.egl, win.egl, ctx)) continue;
            EGL14.eglSwapInterval(dpy, 0);   // не чекати кадрової розгортки: інші виводи не мають від цього гальмувати
            drawOut(win.w, win.h, keyed);
            EGL14.eglSwapBuffers(dpy, win.egl);
        }
        EGL14.eglMakeCurrent(dpy, pbuffer, pbuffer, ctx);
    }

    private void encoderTick() {
        if (encoder == EGL14.EGL_NO_SURFACE) return;
        long now = System.nanoTime();
        if (encoderNextNs == 0 || Math.abs(now - encoderNextNs) > 3 * encoderPeriodNs) encoderNextNs = now;
        encoderNextNs += encoderPeriodNs;
        // Кодер не встигає — цей кадр пропустити: черга в кодері не росте, і затримка не накопичується.
        boolean keyed = keyLive;
        if ((hasFrame || keyed && keyHasFrame) && !LiveStream.encoderBehind() && EGL14.eglMakeCurrent(dpy, encoder, encoder, ctx)) {
            // Стенд: без очікування (новий кадр заступає ще не взятий кодером).
            if (encoderAsync) EGL14.eglSwapInterval(dpy, 0);
            drawOut(encoderW, encoderH, keyed);
            // Мітка часу — той самий годинник, що й у звуку: картинка й звук у приймачі збігаються.
            EGLExt.eglPresentationTimeANDROID(dpy, encoder, System.nanoTime());
            long t0 = System.nanoTime();
            EGL14.eglSwapBuffers(dpy, encoder);
            long waited = (System.nanoTime() - t0) / 1000;
            if (waited > encoderWaitMaxUs) encoderWaitMaxUs = waited;
            LiveStream.fed();
            Trace.step(4, "віддано кодеру");
            EGL14.eglMakeCurrent(dpy, pbuffer, pbuffer, ctx);
        }
        gl.postAtTime(encoderTick, SystemClock.uptimeMillis() + Math.max(0L, (encoderNextNs - System.nanoTime()) / 1_000_000L));
    }

    /// Номер кадру зали, з якого зроблено останній кадр NDI, і де він лежить.
    private long ndiFrame = -1;
    private int ndiLast = -1;

    private void ndiTick() {
        if (ndi == null) return;
        long period = ndiIdle ? 1_000_000_000L : ndiPeriodNs;
        long now = System.nanoTime();
        if (ndiNextNs == 0 || Math.abs(now - ndiNextNs) > 3 * period) ndiNextNs = now;
        ndiNextNs += period;
        if (hasFrame && ndiFrame == frames && ndiLast >= 0) {
            // Зал не змінився — той самий кадр ще раз, без читання з відеокарти (приймач чекає рівного темпу).
            UyvySink sink = ndi;
            if (sink != null) sink.uyvy(ndiBuffers[ndiLast], ndiW, ndiH, ndiLast);
        } else if (hasFrame) {
            long t0 = System.nanoTime();
            ndiFrame = frames;
            ndiLast = ndiSlot;
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbo);
            GLES20.glViewport(0, 0, ndiW / 2, ndiH);
            GLES20.glUseProgram(uyvyProgram);
            setUniforms(uyvyProgram, ndiW, ndiH);
            GLES20.glUniform2f(GLES20.glGetUniformLocation(uyvyProgram, "uSize"), ndiW, ndiH);
            quad(uyvyProgram, -1, -1, 1, 1);
            ByteBuffer out = ndiBuffers[ndiSlot];
            out.clear();
            GLES20.glReadPixels(0, 0, ndiW / 2, ndiH, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, out);
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0);
            UyvySink sink = ndi;
            if (sink != null) sink.uyvy(out, ndiW, ndiH, ndiSlot);
            ndiSlot = 1 - ndiSlot;
            long waited = (System.nanoTime() - t0) / 1000;
            if (waited > ndiWaitMaxUs) ndiWaitMaxUs = waited;
        }
        gl.postAtTime(ndiTick, SystemClock.uptimeMillis() + Math.max(0L, (ndiNextNs - System.nanoTime()) / 1_000_000L));
    }

    // MARK: Малювання

    /// Кадр (`tex` з матрицею `m`) у ціль w×h зі збереженням пропорцій; поля — кольором `fill` (чорні чи колір для ключа).
    private void drawFit(int w, int h, int tex, float[] m, int fill) {
        clear(w, h, fill);
        float k = Math.min((float) w / width, (float) h / height);
        float fw = width * k / w, fh = height * k / h;
        GLES20.glUseProgram(copyProgram);
        setUniforms(copyProgram, w, h, tex, m);
        quad(copyProgram, -fw, -fh, fw, fh);
    }

    private static void clear(int w, int h, int color) {
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0);
        GLES20.glViewport(0, 0, w, h);
        GLES20.glClearColor(((color >> 16) & 0xFF) / 255f, ((color >> 8) & 0xFF) / 255f, (color & 0xFF) / 255f, 1);
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
    }

    private void setUniforms(int program, int w, int h) { setUniforms(program, w, h, oes, matrix); }

    private void setUniforms(int program, int w, int h, int tex, float[] m) {
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, tex);
        GLES20.glUniform1i(GLES20.glGetUniformLocation(program, "sTex"), 0);
        GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(program, "uTexM"), 1, false, m, 0);
        // У шейдері UYVY та сама матриця — під іншим ім'ям: спільна змінна двох шейдерів з різною точністю
        // (висока у вершинному, середня у фрагментному) частина драйверів не збирає.
        int texF = GLES20.glGetUniformLocation(program, "uTexF");
        if (texF >= 0) GLES20.glUniformMatrix4fv(texF, 1, false, m, 0);
        // Для UYVY: де в кадрі NDI стоїть зала (частки, відлік згори) — поля чорні.
        float k = Math.min((float) w / width, (float) h / height);
        float fw = width * k / w, fh = height * k / h;
        int fit = GLES20.glGetUniformLocation(program, "uFit");
        if (fit >= 0) GLES20.glUniform4f(fit, (1 - fw) / 2, (1 - fh) / 2, (1 + fw) / 2, (1 + fh) / 2);
    }

    private final FloatBuffer quadData = ByteBuffer.allocateDirect(16 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer();

    private void quad(int program, float x0, float y0, float x1, float y1) {
        quadData.clear();
        quadData.put(new float[] {x0, y0, 0, 0, x1, y0, 1, 0, x0, y1, 0, 1, x1, y1, 1, 1});
        int pos = GLES20.glGetAttribLocation(program, "aPos"), tex = GLES20.glGetAttribLocation(program, "aTex");
        quadData.position(0);
        GLES20.glVertexAttribPointer(pos, 2, GLES20.GL_FLOAT, false, 16, quadData);
        GLES20.glEnableVertexAttribArray(pos);
        quadData.position(2);
        GLES20.glVertexAttribPointer(tex, 2, GLES20.GL_FLOAT, false, 16, quadData);
        GLES20.glEnableVertexAttribArray(tex);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
    }

    private static final String VERTEX = "attribute vec4 aPos; attribute vec4 aTex; uniform mat4 uTexM; varying vec2 vTex;"
        + "void main(){ gl_Position = aPos; vTex = (uTexM * aTex).xy; }";
    private static final String COPY = "#extension GL_OES_EGL_image_external : require\n"
        + "precision mediump float; uniform samplerExternalOES sTex; varying vec2 vTex;"
        + "void main(){ gl_FragColor = texture2D(sTex, vTex); }";
    /// Два сусідні пікселі кадру → один піксель RGBA з байтами U, Y0, V, Y1 (UYVY 4:2:2, BT.709, обмежений діапазон).
    /// Рядки — згори вниз уже в пам'яті (glReadPixels читає знизу): так NDI отримує кадр без перевертання.
    private static final String UYVY = "#extension GL_OES_EGL_image_external : require\n"
        // Висока точність у фрагментному шейдері в OpenGL ES 2 необов'язкова — де її немає, беремо середню.
        + "#ifdef GL_FRAGMENT_PRECISION_HIGH\nprecision highp float;\n#else\nprecision mediump float;\n#endif\n"
        + "uniform samplerExternalOES sTex; uniform mat4 uTexF; uniform vec2 uSize; uniform vec4 uFit; varying vec2 vTex;"
        + "vec3 px(float x, float y){"
        + "  vec2 img = vec2((x + 0.5) / uSize.x, (y + 0.5) / uSize.y);"
        + "  if (img.x < uFit.x || img.x > uFit.z || img.y < uFit.y || img.y > uFit.w) return vec3(0.0);"
        + "  vec2 p = vec2((img.x - uFit.x) / (uFit.z - uFit.x), 1.0 - (img.y - uFit.y) / (uFit.w - uFit.y));"
        + "  return texture2D(sTex, (uTexF * vec4(p, 0.0, 1.0)).xy).rgb; }"
        + "void main(){"
        + "  float x0 = floor(gl_FragCoord.x) * 2.0; float y = floor(gl_FragCoord.y);"
        + "  vec3 a = px(x0, y); vec3 b = px(x0 + 1.0, y); vec3 c = (a + b) * 0.5;"
        + "  float y0 = 16.0 + dot(a, vec3(46.559, 156.629, 15.812));"
        + "  float y1 = 16.0 + dot(b, vec3(46.559, 156.629, 15.812));"
        + "  float u = 128.0 + dot(c, vec3(-25.664, -86.336, 112.0));"
        + "  float v = 128.0 + dot(c, vec3(112.0, -101.730, -10.270));"
        + "  gl_FragColor = vec4(u, y0, v, y1) / 255.0; }";

    /// Колір прозорого кадру (UYVY 4:2:2, BT.709): як UYVY, але кольори шару — помножені на прозорість (так їх
    /// малює Android), а NDI чекає непомножених — ділимо назад. Кольори пари пікселів для U і V — середнє,
    /// зважене прозорістю (край літери не темнішає). `uOpaque` — основний кадр (відео): прозорість 1 у межах зали.
    private static final String UYVA_HEAD = "#extension GL_OES_EGL_image_external : require\n"
        + "#ifdef GL_FRAGMENT_PRECISION_HIGH\nprecision highp float;\n#else\nprecision mediump float;\n#endif\n"
        + "uniform samplerExternalOES sTex; uniform mat4 uTexF; uniform vec2 uSize; uniform vec4 uFit; uniform float uOpaque; varying vec2 vTex;"
        + "vec4 px(float x, float y){"
        + "  vec2 img = vec2((x + 0.5) / uSize.x, (y + 0.5) / uSize.y);"
        + "  if (img.x < uFit.x || img.x > uFit.z || img.y < uFit.y || img.y > uFit.w) return vec4(0.0);"
        + "  vec2 p = vec2((img.x - uFit.x) / (uFit.z - uFit.x), 1.0 - (img.y - uFit.y) / (uFit.w - uFit.y));"
        + "  vec4 c = texture2D(sTex, (uTexF * vec4(p, 0.0, 1.0)).xy);"
        + "  return uOpaque > 0.5 ? vec4(c.rgb, 1.0) : c; }";
    private static final String UYVA_COLOR = UYVA_HEAD
        + "vec3 straight(vec4 c){ return c.a > 0.0 ? clamp(c.rgb / c.a, 0.0, 1.0) : vec3(0.0); }"
        + "void main(){"
        + "  float x0 = floor(gl_FragCoord.x) * 2.0; float y = floor(gl_FragCoord.y);"
        + "  vec4 a = px(x0, y); vec4 b = px(x0 + 1.0, y);"
        + "  vec3 ca = straight(a); vec3 cb = straight(b);"
        + "  vec3 c = (a.a + b.a) > 0.0 ? clamp((a.rgb + b.rgb) / (a.a + b.a), 0.0, 1.0) : vec3(0.0);"
        + "  float y0 = 16.0 + dot(ca, vec3(46.559, 156.629, 15.812));"
        + "  float y1 = 16.0 + dot(cb, vec3(46.559, 156.629, 15.812));"
        + "  float u = 128.0 + dot(c, vec3(-25.664, -86.336, 112.0));"
        + "  float v = 128.0 + dot(c, vec3(112.0, -101.730, -10.270));"
        + "  gl_FragColor = vec4(u, y0, v, y1) / 255.0; }";
    /// Прозорість: чотири сусідні пікселі → один піксель RGBA (площина прозорості UYVA — байт на піксель).
    private static final String UYVA_ALPHA = UYVA_HEAD
        + "void main(){"
        + "  float x0 = floor(gl_FragCoord.x) * 4.0; float y = floor(gl_FragCoord.y);"
        + "  gl_FragColor = vec4(px(x0, y).a, px(x0 + 1.0, y).a, px(x0 + 2.0, y).a, px(x0 + 3.0, y).a); }";

    // MARK: EGL

    private void initEgl() {
        dpy = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
        int[] version = new int[2];
        if (!EGL14.eglInitialize(dpy, version, 0, version, 1)) throw new RuntimeException("eglInitialize");
        int[] attributes = {EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT, EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT | EGL14.EGL_PBUFFER_BIT,
            EGL_RECORDABLE_ANDROID, 1, EGL14.EGL_NONE};
        EGLConfig[] configs = new EGLConfig[1];
        int[] count = new int[1];
        if (!EGL14.eglChooseConfig(dpy, attributes, 0, configs, 0, 1, count, 0) || count[0] == 0) {
            attributes[attributes.length - 3] = EGL14.EGL_NONE;   // без «для кодера» — бодай вікна
            EGL14.eglChooseConfig(dpy, attributes, 0, configs, 0, 1, count, 0);
        }
        config = configs[0];
        ctx = EGL14.eglCreateContext(dpy, config, EGL14.EGL_NO_CONTEXT, new int[] {0x3098, 2, EGL14.EGL_NONE}, 0);
        pbuffer = EGL14.eglCreatePbufferSurface(dpy, config, new int[] {EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE}, 0);
        EGL14.eglMakeCurrent(dpy, pbuffer, pbuffer, ctx);
        renderer = GLES20.glGetString(GLES20.GL_VENDOR) + " " + GLES20.glGetString(GLES20.GL_RENDERER) + " · " + GLES20.glGetString(GLES20.GL_VERSION);
    }

    /// Відеокарта (для звіту про стан).
    static volatile String renderer = "";

    /// Найдовше очікування потоку відеокарти (мкс) від останнього запиту: віддача кадру кодеру й кадр NDI.
    /// Потік відеокарти один на все (зал на кабелі, NDI, кодер): якщо він чекає кодер, стоять усі.
    private static volatile long encoderWaitMaxUs, ndiWaitMaxUs;
    /// Подача кадрів кодеру без очікування — лише для стенда (prefb:encoderAsync=true). Заміряно 25.11 на емуляторі:
    /// очікування потоку відеокарти однакові (до 50–165 мс в обох режимах), затримка кодера без очікування — більша;
    /// тож типово — звичний режим.
    static volatile boolean encoderAsync = false;

    /// «кодер/NDI» у мс — найдовше від минулого запиту (для звіту й перевірок).
    static String waits() {
        String s = encoderWaitMaxUs / 1000 + "/" + ndiWaitMaxUs / 1000;
        encoderWaitMaxUs = 0;
        ndiWaitMaxUs = 0;
        return s;
    }

    private void releaseSurface(EGLSurface s) {
        if (s != null && s != EGL14.EGL_NO_SURFACE) {
            EGL14.eglMakeCurrent(dpy, pbuffer, pbuffer, ctx);
            EGL14.eglDestroySurface(dpy, s);
        }
    }

    private static int newTexture(int target) {
        int[] t = new int[1];
        GLES20.glGenTextures(1, t, 0);
        GLES20.glBindTexture(target, t[0]);
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
        return t[0];
    }

    private void makeFbo(int w, int h) {
        releaseFbo();
        fboTexture = newTexture(GLES20.GL_TEXTURE_2D);
        GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, w, h, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null);
        int[] f = new int[1];
        GLES20.glGenFramebuffers(1, f, 0);
        fbo = f[0];
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbo);
        GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, fboTexture, 0);
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0);
    }

    private void releaseFbo() {
        if (fbo != 0) GLES20.glDeleteFramebuffers(1, new int[] {fbo}, 0);
        if (fboTexture != 0) GLES20.glDeleteTextures(1, new int[] {fboTexture}, 0);
        fbo = fboTexture = 0;
    }

    private static int shader(int type, String source) {
        int s = GLES20.glCreateShader(type);
        GLES20.glShaderSource(s, source);
        GLES20.glCompileShader(s);
        int[] ok = new int[1];
        GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, ok, 0);
        if (ok[0] == 0) throw new RuntimeException("shader: " + GLES20.glGetShaderInfoLog(s));
        return s;
    }

    private static int program(String vertex, String fragment) {
        int p = GLES20.glCreateProgram();
        GLES20.glAttachShader(p, shader(GLES20.GL_VERTEX_SHADER, vertex));
        GLES20.glAttachShader(p, shader(GLES20.GL_FRAGMENT_SHADER, fragment));
        GLES20.glLinkProgram(p);
        int[] ok = new int[1];
        GLES20.glGetProgramiv(p, GLES20.GL_LINK_STATUS, ok, 0);
        if (ok[0] == 0) throw new RuntimeException("program: " + GLES20.glGetProgramInfoLog(p));
        return p;
    }

    /// Виконати в потоці відеокарти й дочекатися. `false` — не вдалось.
    private boolean onGl(Runnable job) { return onGl(3, job); }

    private boolean onGl(int seconds, Runnable job) {
        if (Looper.myLooper() == thread.getLooper()) {
            try {
                job.run();
                return true;
            } catch (Throwable e) {
                problem = String.valueOf(e.getMessage());
                return false;
            }
        }
        boolean[] ok = {false};
        CountDownLatch done = new CountDownLatch(1);
        gl.post(() -> {
            try {
                job.run();
                ok[0] = true;
            } catch (Throwable e) {
                problem = String.valueOf(e.getMessage());
            } finally {
                done.countDown();
            }
        });
        try {
            if (!done.await(seconds, TimeUnit.SECONDS) && problem.isEmpty()) problem = W.t("відеокарта не відповіла вчасно");
        } catch (InterruptedException ignored) { }
        return ok[0];
    }

    // MARK: Копії кадру на екранах

    /// Копія кадру зали у вікні (монітор оператора): TextureView, бо лежить серед інших видів,
    /// з округленими кутами й анімаціями. Сам нічого не малює — кадр кладе відеокарта.
    static final class Copy extends android.view.TextureView implements android.view.TextureView.SurfaceTextureListener {
        Copy(Context c) {
            super(c);
            setOpaque(true);
            setSurfaceTextureListener(this);
        }

        @Override
        public void onSurfaceTextureAvailable(SurfaceTexture st, int w, int h) { addWindow(st, w, h); }

        @Override
        public void onSurfaceTextureSizeChanged(SurfaceTexture st, int w, int h) { addWindow(st, w, h); }

        @Override
        public boolean onSurfaceTextureDestroyed(SurfaceTexture st) {
            removeWindow(st);
            return true;
        }

        @Override
        public void onSurfaceTextureUpdated(SurfaceTexture st) { }
    }

    /// Копія кадру на весь екран (зовнішній екран, зал на весь екран): SurfaceView — прямо в
    /// систему складання кадрів, без головного потоку взагалі.
    static final class Screen extends android.view.SurfaceView implements android.view.SurfaceHolder.Callback {
        Screen(Context c) {
            super(c);
            getHolder().addCallback(this);
        }

        @Override
        public void surfaceCreated(android.view.SurfaceHolder holder) { }

        @Override
        public void surfaceChanged(android.view.SurfaceHolder holder, int format, int w, int h) { addWindow(holder.getSurface(), w, h); }

        @Override
        public void surfaceDestroyed(android.view.SurfaceHolder holder) { removeWindow(holder.getSurface()); }
    }
}
