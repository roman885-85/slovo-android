package ua.church.slovo.android;

import android.app.Presentation;
import android.content.Context;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Display;
import android.view.Surface;

import java.io.OutputStream;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.concurrent.CopyOnWriteArrayList;

/// Живий потік H.264 — для програм трансляції, яким потрібен поток з мінімальною
/// затримкою й малою смугою: OBS, vMix, Wirecast, VLC, ffmpeg, апаратні декодери.
///
/// Як зроблено: кадр зали з «програми» (Program.java — зал на невидимому екрані,
/// кадр на відеокарті) відеокарта ж копіює у вхід апаратного кодера H.264 рівно
/// з частотою потоку. Так у потік потрапляє все, що бачать люди, — слайди з
/// ефектами переходу, відео, ролик YouTube, указка, наближення й титри — і
/// процесор майже не працює. (Без «програми» — свій невидимий екран, як раніше.) Кодер налаштовано на малу затримку:
/// без B-кадрів, кадр виходить одразу, ключовий кадр — раз на 2 с і на вимогу,
/// коли під'єднався новий приймач. Нерухомий слайд кодер повторює крихітними
/// кадрами: смуга — десятки кілобіт на секунду.
///
/// Один кодер — три протоколи разом (кожна програма бере свій):
///  • RTSP  `rtsp://<пристрій>:8554/slovo` — як IP-камера; найширша сумісність;
///  • SRT   `srt://<пристрій>:9000` — найкраще для Wi-Fi: перепитує загублене;
///  • HTTP  `http://<пристрій>:8090/live.ts` — MPEG-TS для VLC і OBS.
///
/// Звук — те, що грає «Слово» (SoundTap, Android 10+, з дозволу), кодер AAC-LC
/// 48 кГц стерео; поки звуку немає (дозволу не дали, Android старший), доріжка
/// звуку йде тишею — приймачі не перебудовуються, коли звук з'явиться.
final class LiveStream implements RtspServer.Host, Rtmp.Host {

    static final int AUDIO_KBPS = 128;
    /// Для телевізорів DLNA: живий потік без перемотування, передається безперервно.
    static final String DLNA_FEATURES = "DLNA.ORG_OP=00;DLNA.ORG_CI=0;DLNA.ORG_FLAGS=01700000000000000000000000000000";
    /// Те саме, але «живе джерело»: прапорець SP (відправник задає темп, 0x80000000) — за правилами DLNA телевізор
    /// має грати в міру надходження, а не копичити запас; разом із заголовком realTimeInfo (найбільше відставання
    /// 0,5 с). Чи послухає конкретний телевізор — залежить від нього; вимикається в «Бездротових екранах».
    static final String DLNA_LIVE_FEATURES = "DLNA.ORG_OP=00;DLNA.ORG_CI=0;DLNA.ORG_FLAGS=81700000000000000000000000000000";

    /// Чи позначати потік для телевізорів DLNA як живий (типово так).
    static boolean dlnaLive() { return Prefs.b("dlnaLive", true); }

    static String dlnaFeatures() { return dlnaLive() ? DLNA_LIVE_FEATURES : DLNA_FEATURES; }

    /// Потік потрібен приймачам («Що показують приймачі» → «Потік зали»), навіть якщо сам потік H.264 у «Виводах» вимкнено.
    static volatile boolean forReceivers;

    private static volatile LiveStream I;
    private static final Handler main = new Handler(Looper.getMainLooper());
    /// Запуск і зупинка кодера — в окремому потоці, по черзі. MediaCodec.start/stop/release триває часом секунди
    /// (на емуляторі й на частині телефонів); з головного потоку це «заморожувало» кнопки при кожному вмиканні
    /// потоку, ефіру, UDP чи зміні роздільності.
    private static final java.util.concurrent.ExecutorService control = java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "slovo-live-control");
        t.setDaemon(true);
        return t;
    });
    static Runnable onChange;

    final int width, height, fps, kbps, gop;
    private final boolean baseline;
    private MediaCodec codec;
    private Surface input;
    private VirtualDisplay display;
    private Presentation presentation;
    /// Кадри дає «програма» (відеокарта), а не свій невидимий екран.
    private boolean fromProgram;
    private volatile boolean running;
    private volatile byte[] sps, pps;
    private final TsMuxer ts;
    /// Доріжка звуку в потоці (налаштування «Звук у потоці й NDI»).
    private final boolean sound;
    private MediaCodec aac;
    private final Object audioLock = new Object();
    private Thread silence;
    private volatile long lastPcmUs;
    private long audioBaseUs, audioSamples;
    /// Спільний початок відліку для картинки й звуку: монотонний годинник і настінний (для RTCP).
    private long originUs, originWallMs;
    private RtspServer rtsp;
    private Srt srt;
    /// Ефір на YouTube, Facebook чи свій сервер (RTMP / RTMPS).
    private Rtmp rtmp;
    /// MPEG-TS по UDP: IPTV-приставки, VLC, апаратні декодери (одна адреса чи група).
    private Udp udp;
    private final CopyOnWriteArrayList<HttpClient> http = new CopyOnWriteArrayList<>();
    /// Сторінки `/tv` (Chromecast через DashCast), що беруть кадри по WebSocket.
    private final CopyOnWriteArrayList<WsClient> ws = new CopyOnWriteArrayList<>();
    /// Шматки для Chromecast і Apple TV.
    private final Hls hls = new Hls();
    private long lastPts = -1, lastKeyRequest, lastKeyUs;
    private volatile long lagSum, lagCount, lagMax;

    /// Кадри, віддані кодеру й отримані з нього. Коли в кодері вже лежить кілька кадрів, новий не подаємо:
    /// раніше вони копичились у його черзі, і затримка в усіх протоколах росла до секунд. Але й не тримаємо
    /// довше ~0,1 с: кодер може сам пропускати кадри (лічильники розходяться) — тоді просто звіряємо їх.
    private static volatile long fedFrames, outFrames, skipSinceUs;
    /// Коли потік розбору кодера востаннє обійшов коло (мкс): давно — він стоїть, і кадрів кодеру не подаємо.
    private static volatile long drainBeatUs;

    /// Відеокарта віддала кадр кодеру.
    static void fed() { fedFrames++; }

    /// Чи пропустити цей кадр (кодер ще не розібрав попередні).
    static boolean encoderBehind() {
        long now = System.nanoTime() / 1000;
        if (fedFrames - outFrames <= 2) {
            skipSinceUs = 0;
            return false;
        }
        // Розбір кодера стоїть (вивід чогось чекає) — не подавати: кодер не візьме кадр, і відеокарта
        // застрягла б разом із ним (а з нею — NDI, зал на кабелі й кнопки програми).
        if (now - drainBeatUs > 300_000) return true;
        if (skipSinceUs == 0) skipSinceUs = now;
        if (now - skipSinceUs > 100_000) {
            outFrames = fedFrames - 1;   // кодер сам пропустив кадри — звірити й подавати далі
            skipSinceUs = 0;
            return false;
        }
        return true;
    }

    /// Затримка в кодері, мс: середня й найбільша від останнього запиту (для перевірок).
    String encoderLag() {
        long n = Math.max(1, lagCount);
        String r = (lagSum / n / 1000) + "/" + (lagMax / 1000);
        lagSum = 0;
        lagCount = 0;
        lagMax = 0;
        return r;
    }
    private volatile long frames, bytes, rateBytes, rateAt;
    private volatile int kbpsNow;
    volatile String problem = "";
    private String encoderName = "";

    private LiveStream(int width, int fps, int kbps, int gop, boolean baseline, boolean sound) {
        this.sound = sound;
        ts = new TsMuxer(sound);
        this.width = width;
        this.height = width * 9 / 16;
        this.fps = fps;
        this.kbps = kbps;
        this.gop = gop;
        this.baseline = baseline;
    }

    static boolean on() { return I != null && I.running; }

    // MARK: Захист від повільної мережі (швидкість потоку сама підлаштовується)

    /// Найменша швидкість, до якої опускаємось, кбіт/с.
    private static final int MIN_KBPS = 250;
    /// Швидкість кодера зараз, кбіт/с (не вище вибраної межі `kbps`).
    private volatile int rateKbps;
    private double deliveredEwma;
    private long rateChangedAt;

    /// Приймач забрав шматок HLS: `bytes` за `ms` мс (від початку відповіді до закриття з'єднання приймачем). Якщо мережа ледве
    /// встигає — зменшуємо швидкість кодера (картинка простіша, але без зупинок), якщо вільно й давно — повертаємо.
    static void delivered(long bytes, long ms) {
        LiveStream s = I;
        if (s != null) s.adapt(bytes, ms);
    }

    private synchronized void adapt(long bytes, long ms) {
        if (!running || codec == null || bytes < 32 * 1024 || ms < 20) return;
        double kbit = bytes * 8.0 / ms;   // кбіт/с, яким мережа віддала шматок (разом із затримкою відповіді — трохи занижено)
        deliveredEwma = deliveredEwma == 0 ? kbit : deliveredEwma * 0.6 + kbit * 0.4;
        android.util.Log.d("SlovoAbr", "шматок " + bytes / 1024 + " КБ за " + ms + " мс = " + (int) kbit + " кбіт/с; середнє " + (int) deliveredEwma + "; кодер " + (rateKbps == 0 ? kbps : rateKbps));
        long now = System.currentTimeMillis();
        int cur = rateKbps == 0 ? kbps : rateKbps;
        int want = cur;
        if (deliveredEwma < cur * 1.6) want = Math.max(MIN_KBPS, (int) (deliveredEwma / 2.2));   // ледве встигає — запас удвічі
        else if (deliveredEwma > cur * 4 && cur < kbps && now - rateChangedAt > 8000 && lagEwma < 5000) want = Math.min(kbps, (int) (cur * 1.25));
        if (want == cur || want > cur && now - rateChangedAt < 8000) return;
        setRate(cur, want, "мережа віддає ≈ " + (int) deliveredEwma);
    }

    /// Швидкість кодера зараз (для «Виводів» і стенда).
    int rateNow() { return rateKbps == 0 ? kbps : rateKbps; }

    /// Кадрів на секунду потоку: типово 30 — ролики йдуть 30 (чи 60) к/с, а від 25 приймач отримує кожен шостий кадр двічі
    /// (мікрозупинки; так само, як у NDI).
    static int fpsSetting() { return Prefs.i("liveFps", 30); }

    /// Найбільша швидкість потоку, кбіт/с. Не вибрана вручну — від розміру кадру: раніше завжди 1000, і на 1080p картинка
    /// розпливалась, а текст двоївся (1000 кбіт/с на 1920×1080 — 0,02 біта на піксель). Слайди й так майже нічого не важать
    /// (нерухомий кадр кодер повторює крихітними кадрами), межа сягається лише на відео й ефектах.
    /// Типово — найвища якість (1080p, до 8 Мбіт/с; з ефіром RTMP — до 6, як радить YouTube): нерухомі слайди й так
    /// важать мало, а на слабкій мережі кодер сам знижує швидкість до тієї, яку вона пропускає.
    static int kbpsSetting() {
        if (Prefs.has("liveKbps")) return Prefs.i("liveKbps", 8000);
        int w = widthSetting();
        return w >= 1900 ? (Prefs.b("rtmpOn", false) ? 6000 : 8000) : w >= 1200 ? 2500 : w >= 900 ? 1500 : 800;
    }

    /// Ширина кадру потоку (висота — 16:9). Типово 1920 — 1080p.
    static int widthSetting() { return Prefs.i("liveW", 1920); }

    /// «Якість трансляції» одним вибором: ширина кадру й найбільша швидкість (кбіт/с). Кодер один на всіх (телевізори,
    /// RTSP/SRT/HLS, ефір RTMP), тож це ті самі «Розмір кадру» й «Найбільша швидкість потоку».
    static final int[][] QUALITY = {{1920, 8000}, {1920, 5000}, {1280, 2500}, {960, 1200}};

    static String[] qualityNames() {
        return new String[] {W.t("Найвища — 1080p, до 8 Мбіт/с"), W.t("Висока — 1080p, до 5 Мбіт/с"),
            W.t("Середня — 720p, до 2,5 Мбіт/с"), W.t("Економна — 540p, до 1,2 Мбіт/с")};
    }

    /// Котра з «Якостей» зараз (-1 — розмір і швидкість вибрано окремо).
    static int quality() {
        int w = widthSetting(), k = kbpsSetting();
        for (int i = 0; i < QUALITY.length; i++) if (QUALITY[i][0] == w && QUALITY[i][1] == k) return i;
        return -1;
    }

    static String qualityName() {
        int q = quality();
        int w = widthSetting();
        return q >= 0 ? qualityNames()[q] : W.f("своя: %d×%d, до %d кбіт/с", w, w * 9 / 16, kbpsSetting());
    }

    static void setQuality(Context context, int i) {
        Prefs.put("liveW", QUALITY[i][0]);
        Prefs.put("liveKbps", QUALITY[i][1]);
        Program.apply(context);
        restart(context);
    }

    /// Чи потрібен потік: сам потік H.264, приймачі «Потоком зали», ефір RTMP чи MPEG-TS по UDP.
    static boolean wanted() {
        return Prefs.b("live", false) || forReceivers || Prefs.b("rtmpOn", false) || Prefs.b("udpOn", false);
    }

    static LiveStream current() { return I; }

    /// Увімкнути чи вимкнути за налаштуванням «live» (з будь-якого потоку; робиться у своєму, по черзі).
    static void apply(Context context) {
        control.execute(() -> applyNow(context));
    }

    private static void applyNow(Context context) {
        boolean want = wanted();
        if (want && I == null) {
            LiveStream s = new LiveStream(effectiveWidth(), fpsSetting(), kbpsSetting(),
                Prefs.i("liveGop", 2), Prefs.b("liveBaseline", false), Prefs.b("liveSound", true));
            I = s;
            s.start(context);
        } else if (!want && I != null) {
            I.stop();
            I = null;
        }
        changed();
    }

    /// Програму закривають: зупинити потік, не чіпаючи налаштування (наступного запуску він знову ввімкнеться).
    static void shutdown() {
        control.execute(() -> {
            if (I != null) {
                I.stop();
                I = null;
            }
        });
    }

    /// Розмір кадру, який мережа змусила знизити (0 — немає): живе лише до перезапуску програми чи зміни налаштувань
    /// власником. Власник вибрав 1080p, а Wi-Fi до телевізора не тягне навіть найменшу швидкість для нього — тоді
    /// лишаються самі ключові кадри («слайди раз на кілька секунд»), і єдине, що виправляє, — менший кадр.
    private static volatile int autoW;
    private static volatile long autoAt;
    private static volatile long autoUpMs = 300_000;
    private static final int[] LADDER = {1920, 1280, 960};

    static int effectiveWidth() {
        int w = widthSetting(), a = autoW;
        return a > 0 && a < w ? a : w;
    }

    /// Найменша швидкість для цієї ширини кадру (16:9) — те саме, що `wsFloorKbps`.
    private static int floorFor(int w, int fps) {
        return Math.max(MIN_KBPS, (int) ((long) w * (w * 9 / 16) * fps / 33_000));
    }

    /// Перезапустити з новими налаштуваннями (вибір власника скасовує автоматичне зниження розміру).
    static void restart(Context context) {
        autoW = 0;
        autoUpMs = 300_000;
        restartNow(context);
    }

    private static void restartNow(Context context) {
        control.execute(() -> {
            if (I != null) {
                I.stop();
                I = null;
            }
            applyNow(context);
        });
    }

    /// Те, що мусить іти в головному потоці (невидимий екран і вікно на ньому), — дочекатися.
    private static void onMain(Runnable r) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            r.run();
            return;
        }
        java.util.concurrent.CountDownLatch done = new java.util.concurrent.CountDownLatch(1);
        main.post(() -> {
            try { r.run(); } finally { done.countDown(); }
        });
        try { done.await(5, java.util.concurrent.TimeUnit.SECONDS); } catch (InterruptedException ignored) { }
    }

    static void changed() {
        main.post(() -> {
            if (onChange != null) onChange.run();
        });
    }

    // MARK: Запуск

    private void start(Context context) {
        originUs = System.nanoTime() / 1000;
        originWallMs = System.currentTimeMillis();
        try {
            codec = MediaCodec.createEncoderByType("video/avc");
            encoderName = codec.getName();
            MediaFormat format = format(true);
            try {
                codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            } catch (Exception refused) {
                // Кодер не прийняв профіль чи якийсь ключ — пробуємо найпростіший набір.
                codec.reset();
                codec.configure(format(false), null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            }
            input = codec.createInputSurface();
            codec.start();
            running = true;
            Thread drain = new Thread(this::drain, "slovo-live-encoder");
            drain.setPriority(Thread.MAX_PRIORITY);
            drain.start();

            if (Program.get() != null) {
                // Кадр зали з відеокарти — рівно з частотою потоку (нерухомий слайд повторюється сам).
                Program.setEncoder(input, width, height, fps);
                fromProgram = true;
            } else {
                DisplayManager dm = (DisplayManager) context.getSystemService(Context.DISPLAY_SERVICE);
                int dpi = Math.max(120, height * 213 / 720);
                display = dm.createVirtualDisplay("Slovo stream", width, height, dpi, input,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY);
                Throwable[] failed = new Throwable[1];
                onMain(() -> {
                    try {
                        presentation = hall(context, display.getDisplay(), fps);
                    } catch (Throwable e) {
                        failed[0] = e;
                    }
                });
                if (failed[0] != null) throw failed[0];
            }

            rtsp = new RtspServer(this, Prefs.i("rtspPort", 8554));
            rtsp.start();
            srt = new Srt(this, Prefs.i("srtPort", 9000), Prefs.i("srtLatency", 120),
                Prefs.b("srtCaller", false) ? Prefs.s("srtTarget", "") : "", Prefs.s("srtStreamId", ""));
            srt.start();
            if (Prefs.b("udpOn", false)) {
                udp = Udp.open(Prefs.s("udpTarget", "239.255.0.1:5004"), Prefs.i("udpTtl", 4));
                udp.host = this;
                requestKeyFrame();
            }
            if (sound) startAudio();
            if (Prefs.b("rtmpOn", false)) {
                rtmp = new Rtmp(this, Prefs.s("rtmpUrl", ""), Prefs.s("rtmpKey", ""));
                rtmp.start();
            }
            problem = "";
        } catch (Throwable e) {
            problem = W.t("кодер H.264 не запустився: ") + e.getMessage();
            stop();
        }
    }

    /// Зал на невидимому екрані (кодера H.264 чи NDI). Спершу без вікна програми (тоді вивід
    /// живе й поки вікно перебудовується), а якщо Android так не дасть — у межах вікна.
    /// `pulseFps` > 0 — додати невидимий «пульс», щоб екран оновлювався з цією частотою.
    static Presentation hall(Context context, Display d, int pulseFps) {
        Presentation p;
        try {
            p = new StreamPresentation(context.getApplicationContext(), d, pulseFps);
            p.show();
        } catch (Throwable noToken) {
            p = new StreamPresentation(context, d, pulseFps);
            p.show();
        }
        return p;
    }

    private static final class StreamPresentation extends Presentation {
        private final int pulseFps;

        StreamPresentation(Context outer, Display display, int pulseFps) {
            super(outer, display, R.style.Theme_Slovo_Hall);
            this.pulseFps = pulseFps;
        }

        @Override
        protected void onCreate(Bundle state) {
            super.onCreate(state);
            android.widget.FrameLayout root = new android.widget.FrameLayout(getContext());
            root.addView(new HallLayout(getContext(), HallLayout.STREAM), Ui.fill());
            if (pulseFps > 0) {
                root.addView(new Pulse(getContext(), pulseFps),
                    new android.widget.FrameLayout.LayoutParams(1, 1, android.view.Gravity.BOTTOM | android.view.Gravity.END));
            }
            setContentView(root);
        }
    }

    /// Один піксель у куті, що з частотою кадрів міняє яскравість на 1/255. Невидимий, але
    /// екран кодера щоразу оновлюється — і потік іде рівно навіть на нерухомому слайді.
    /// Без цього частина кодерів (повтор кадру в них одноразовий) замовкає, а приймачі
    /// вважають потік обірваним. Такий кадр-повтор важить десятки байт.
    private static final class Pulse extends android.view.View {
        private final long period;
        private boolean odd;
        private final Runnable tick = new Runnable() {
            @Override
            public void run() {
                odd = !odd;
                setBackgroundColor(odd ? 0xFF010101 : 0xFF000000);
                postDelayed(this, period);
            }
        };

        Pulse(Context c, int fps) {
            super(c);
            period = Math.max(10, 1000L / Math.max(1, fps));
        }

        @Override
        protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            post(tick);
        }

        @Override
        protected void onDetachedFromWindow() {
            removeCallbacks(tick);
            super.onDetachedFromWindow();
        }
    }

    private MediaFormat format(boolean extras) {
        MediaFormat f = MediaFormat.createVideoFormat("video/avc", width, height);
        f.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
        f.setInteger(MediaFormat.KEY_BIT_RATE, kbps * 1000);
        f.setInteger(MediaFormat.KEY_FRAME_RATE, fps);
        f.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, gop);
        // Нерухомий зал: кодер сам повторює останній кадр — потік рівний, а повтор коштує байти.
        f.setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 1_000_000L / fps);
        if (!extras) return f;
        // Рівна швидкість (CBR), якщо кодер уміє: на нерухомих слайдах VBR дає десятки кбіт/с, і приймачі, що
        // накопичують запас за обсягом (телевізори DLNA, OBS із «мережевою буферизацією», декодери), чекали секундами.
        f.setInteger(MediaFormat.KEY_BITRATE_MODE, cbr() ? MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR
            : MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR);
        if (Build.VERSION.SDK_INT >= 23) f.setInteger(MediaFormat.KEY_PRIORITY, 0);   // реальний час
        if (Build.VERSION.SDK_INT >= 29) {
            f.setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0);
            f.setFloat(MediaFormat.KEY_MAX_FPS_TO_ENCODER, fps);
            f.setInteger(MediaFormat.KEY_PREPEND_HEADER_TO_SYNC_FRAMES, 1);
            if (!baseline && supportsHigh()) {
                // High без B-кадрів: на 10–15 % менший потік за тієї ж якості, затримка та сама.
                f.setInteger(MediaFormat.KEY_PROFILE, MediaCodecInfo.CodecProfileLevel.AVCProfileHigh);
                f.setInteger(MediaFormat.KEY_LEVEL, width >= 1920 ? MediaCodecInfo.CodecProfileLevel.AVCLevel4
                    : MediaCodecInfo.CodecProfileLevel.AVCLevel31);
            }
        }
        if (Build.VERSION.SDK_INT >= 30) f.setInteger(MediaFormat.KEY_LATENCY, 1);
        if (Build.VERSION.SDK_INT >= 31) f.setInteger(MediaFormat.KEY_LOW_LATENCY, 1);
        return f;
    }

    /// Рівна швидкість: увімкнено (типово) і кодер її вміє.
    private boolean cbr() {
        if (!Prefs.b("liveCbr", true)) return false;
        try {
            return codec.getCodecInfo().getCapabilitiesForType("video/avc").getEncoderCapabilities()
                .isBitrateModeSupported(MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR);
        } catch (Exception e) {
            return false;
        }
    }

    /// Чи кодер справді працює з рівною швидкістю (для «Виводів» і звіту).
    boolean constantRate() { return codec != null && cbr(); }

    private boolean supportsHigh() {
        try {
            for (MediaCodecInfo.CodecProfileLevel level : codec.getCodecInfo().getCapabilitiesForType("video/avc").profileLevels) {
                if (level.profile == MediaCodecInfo.CodecProfileLevel.AVCProfileHigh) return true;
            }
        } catch (Exception ignored) { }
        return false;
    }

    private void stop() {
        // Порядок важливий. Спершу відключити подачу кадрів (відеокарта чи невидимий екран), поки потік кодера
        // ще розбирає готові кадри. Навпаки (раніше): розбір зупинявся першим, кодер переповнювався, відеокарта
        // назавжди застрягала, віддаючи йому кадр, а з нею — й головний потік, що чекав на відеокарту:
        // програма «зависала» при вмиканні чи вимиканні потоку, ефіру, UDP чи «Потоку зали» для приймачів.
        if (fromProgram && !Program.setEncoder(null, 0, 0, 0)) android.util.Log.w("SlovoLive", "відеокарта не відпустила кодер вчасно");
        fromProgram = false;
        try { if (presentation != null) presentation.dismiss(); } catch (Exception ignored) { }
        try { if (display != null) display.release(); } catch (Exception ignored) { }
        running = false;
        if (silence != null) silence.interrupt();
        synchronized (audioLock) {
            try {
                if (aac != null) {
                    aac.stop();
                    aac.release();
                }
            } catch (Exception ignored) { }
            aac = null;
        }
        try {
            if (codec != null) {
                codec.stop();
                codec.release();
            }
        } catch (Exception ignored) { }
        try { if (input != null) input.release(); } catch (Exception ignored) { }
        if (rtsp != null) rtsp.stop();
        if (srt != null) srt.stop();
        if (rtmp != null) rtmp.stop();
        if (udp != null) udp.close();
        for (HttpClient c : http) c.close();
        http.clear();
        for (WsClient c : ws) c.close();
        ws.clear();
    }

    // MARK: Кодер → протоколи

    private void drain() {
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        try {
            while (running) {
                drainBeatUs = System.nanoTime() / 1000;
                int index = codec.dequeueOutputBuffer(info, 20_000);
                if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    MediaFormat out = codec.getOutputFormat();
                    // Звично csd-0 = SPS, csd-1 = PPS; буває й обидва в csd-0 (тоді csd-1 немає) — беремо, що є.
                    if (!inbandOnly) {
                        if (out.containsKey("csd-0")) learn(bytes(out.getByteBuffer("csd-0")));
                        if (out.containsKey("csd-1")) learn(bytes(out.getByteBuffer("csd-1")));
                    }
                    continue;
                }
                if (index < 0) continue;
                ByteBuffer buffer = codec.getOutputBuffer(index);
                byte[] data = new byte[info.size];
                if (buffer != null && info.size > 0) {
                    buffer.position(info.offset);
                    buffer.get(data, 0, info.size);
                }
                codec.releaseOutputBuffer(index, false);
                boolean key = (info.flags & MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0;
                if ((info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) {
                    if (inbandOnly) {
                        // Стенд: кодер, що дає SPS/PPS лише всередині ключових кадрів (як телефон власника) — несемо їх туди.
                        heldConfig = data;
                        continue;
                    }
                    learn(data);
                    if (!hasSlice(data)) continue;
                }
                if (data.length == 0) continue;
                if (key && heldConfig != null) {
                    byte[] joined = new byte[heldConfig.length + data.length];
                    System.arraycopy(heldConfig, 0, joined, 0, heldConfig.length);
                    System.arraycopy(data, 0, joined, heldConfig.length, data.length);
                    data = joined;
                }
                // Деякі кодери (Xiaomi власника, 29.11) не дають SPS/PPS ні окремим буфером, ні в форматі — лише в
                // ключових кадрах. Без них RTSP не може описати потік (DESCRIBE → 503): беремо звідти.
                if (key) learn(data);
                deliver(data, info.presentationTimeUs, key);
            }
        } catch (Throwable e) {
            if (running) {
                problem = W.t("кодер H.264 зупинився: ") + e.getMessage();
                changed();
            }
        }
    }

    private void deliver(byte[] unit, long ptsUs, boolean keyframe) {
        if (lastPts >= 0 && ptsUs < lastPts && !baseline) {
            // Кодер усе ж видав B-кадри (мітки йдуть назад) — переходимо на Baseline, де їх не буває.
            Prefs.put("liveBaseline", true);
            main.post(() -> {
                MainActivity a = MainActivity.self;
                if (a != null) restart(a);
            });
            return;
        }
        lastPts = ptsUs;
        // Скільки кадр пролежав у кодері (від миті, коли відеокарта його віддала, до виходу з кодера).
        long lag = System.nanoTime() / 1000 - ptsUs;
        outFrames++;
        lagSum += lag;
        lagCount++;
        if (lag > lagMax) lagMax = lag;
        long pts90 = 90_000 + (ptsUs - originUs) * 9 / 100;
        frames++;
        bytes += unit.length;
        rateBytes += unit.length;
        long now = System.currentTimeMillis();
        if (now - rateAt >= 2000) {
            kbpsNow = (int) (rateBytes * 8 / Math.max(1, now - rateAt));
            rateBytes = 0;
            rateAt = now;
            wsRecover(now);
            for (WsClient c : ws) android.util.Log.d("SlovoWs", c.peer + " кодер " + kbpsNow + " (ціль " + rateNow() + ") кбіт/с · мережа віддає "
                + c.linkKbps + ", пропускає ≈ " + c.capKbps + " · ключовий кадр пишеться " + (int) c.keyMs + " мс · у черзі " + c.queued / 1024 + " КБ");
            changed();
        }
        rtsp.video(unit, pts90, keyframe, originWallMs + (ptsUs - originUs) / 1000);
        Trace.step(5, "вийшло з кодера" + (keyframe ? " (ключовий)" : ""));
        Rtmp r = rtmp;
        if (r != null) r.video(unit, ptsUs, keyframe);
        if (RtcOut.active()) RtcOut.video(annexB(unit, keyframe), ptsUs, keyframe);
        if (!ws.isEmpty()) {
            byte[] frame = wsFrame(unit, ptsUs, keyframe);
            for (WsClient c : ws) {
                if (c.videoOff) continue;
                // Сторінці обіцяли звук, а його понад 3 с нема (кодер звуку став) — MSE без звуку стоїть: хай під'єднається
                // наново вже без звуку.
                if (c.audio && now - Math.max(lastAudioMs, c.since) > 3000) c.close();
                else c.send(frame, keyframe);
            }
        }
        boolean hlsWanted = hls.wanted();
        boolean tsWanted = srt.clients() > 0 || !http.isEmpty() || hlsWanted || udp != null;
        if (!tsWanted) return;
        if (keyframe) lastKeyUs = ptsUs;
        // Шматки HLS — близько секунди (ключовий кадр щосекунди); телевізор DLNA починає з ключового кадру — частіше, менше чекати.
        else if (hlsWanted && ptsUs - lastKeyUs > 1_000_000 || dlnaWatching() && ptsUs - lastKeyUs > 500_000) requestKeyFrame();
        byte[] packets = ts.video(unit, pts90, keyframe);
        srt.ts(packets, keyframe);
        for (HttpClient c : http) c.send(packets, keyframe);
        if (hlsWanted) hls.video(packets, pts90, keyframe);
        Udp u = udp;
        if (u != null) u.send(packets, keyframe);
    }

    @Override
    public void requestKeyFrame() {
        long now = System.currentTimeMillis();
        if (now - lastKeyRequest < 300 || codec == null || !running) return;
        lastKeyRequest = now;
        try {
            Bundle b = new Bundle();
            b.putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0);
            codec.setParameters(b);
        } catch (Exception ignored) { }
    }

    @Override
    public boolean sound() { return sound && aac != null; }

    // MARK: Звук

    private void startAudio() {
        try {
            MediaFormat f = MediaFormat.createAudioFormat("audio/mp4a-latm", SoundTap.RATE, SoundTap.CHANNELS);
            f.setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC);
            f.setInteger(MediaFormat.KEY_BIT_RATE, AUDIO_KBPS * 1000);
            f.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, SoundTap.CHUNK * SoundTap.CHANNELS * 2 * 2);
            MediaCodec c = MediaCodec.createEncoderByType("audio/mp4a-latm");
            c.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            c.start();
            aac = c;
            // Поки звуку програми немає — тиша рівно в темпі часу: доріжка безперервна.
            silence = new Thread(this::silenceLoop, "slovo-live-silence");
            silence.start();
        } catch (Throwable e) {
            aac = null;
            problem = W.t("кодер звуку AAC не запустився: ") + e.getMessage();
        }
    }

    /// Шматок звуку програми (PCM 16 біт, 48 кГц, стерео) від SoundTap.
    static void audio(java.nio.ByteBuffer pcm, int bytes, long ptsUs) {
        LiveStream s = I;
        if (s == null || !s.running || s.aac == null) return;
        s.lastPcmUs = System.nanoTime() / 1000;
        s.feed(pcm, bytes, ptsUs);
    }

    private void silenceLoop() {
        int bytes = SoundTap.CHUNK * SoundTap.CHANNELS * 2;
        java.nio.ByteBuffer zeros = java.nio.ByteBuffer.allocateDirect(bytes);
        long chunkMs = SoundTap.CHUNK * 1000L / SoundTap.RATE;
        long next = System.nanoTime() / 1000;
        while (running) {
            long now = System.nanoTime() / 1000;
            if (now - lastPcmUs > 100_000) {
                zeros.clear();
                feed(zeros, bytes, now - chunkMs * 1000);
            }
            next += chunkMs * 1000;
            long sleep = (next - System.nanoTime() / 1000) / 1000;
            if (sleep < -200) next = System.nanoTime() / 1000;   // відстали (сон пристрою) — не доганяти
            try {
                if (sleep > 0) Thread.sleep(sleep);
            } catch (InterruptedException e) {
                return;
            }
        }
    }

    /// У кодер AAC. Мітки рахуються за кількістю відліків від прив'язки до годинника: рівні,
    /// без стрибків назад; відстали більш як на 0,1 с (тиша, пауза) — прив'язуємось наново.
    private void feed(java.nio.ByteBuffer pcm, int bytes, long ptsUs) {
        synchronized (audioLock) {
            MediaCodec c = aac;
            if (c == null) return;
            long expected = audioBaseUs + audioSamples * 1_000_000L / SoundTap.RATE;
            if (audioBaseUs == 0 || ptsUs - expected > 100_000) {
                audioBaseUs = Math.max(ptsUs, expected);
                audioSamples = 0;
                expected = audioBaseUs;
            } else if (expected - ptsUs > 200_000) {
                return;   // звуку більше, ніж часу (тиша наклалась на справжній) — цей шматок зайвий
            }
            try {
                int index = c.dequeueInputBuffer(10_000);
                if (index >= 0) {
                    java.nio.ByteBuffer in = c.getInputBuffer(index);
                    int n = 0;
                    if (in != null) {
                        in.clear();
                        n = Math.min(bytes, in.remaining());
                        java.nio.ByteBuffer src = pcm.duplicate();
                        src.limit(src.position() + n);
                        in.put(src);
                    }
                    c.queueInputBuffer(index, 0, n, expected, 0);
                    audioSamples += n / (SoundTap.CHANNELS * 2);
                }
                drainAudio(c);
            } catch (Throwable e) {
                if (running) problem = W.t("кодер звуку зупинився: ") + e.getMessage();
            }
        }
    }

    private void drainAudio(MediaCodec c) {
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        while (true) {
            int index = c.dequeueOutputBuffer(info, 0);
            if (index < 0) return;
            ByteBuffer out = c.getOutputBuffer(index);
            byte[] raw = new byte[info.size];
            if (out != null && info.size > 0) {
                out.position(info.offset);
                out.get(raw, 0, info.size);
            }
            c.releaseOutputBuffer(index, false);
            if ((info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0 || raw.length == 0) continue;
            deliverAudio(raw, info.presentationTimeUs);
        }
    }

    private void deliverAudio(byte[] raw, long ptsUs) {
        long since = ptsUs - originUs;
        if (since < 0) return;
        lastAudioMs = System.currentTimeMillis();
        if (!ws.isEmpty()) {
            byte[] frame = wsPacket(2, TsMuxer.adts(raw), ptsUs);
            for (WsClient c : ws) if (c.audio) c.sendAudio(frame);
        }
        bytes += raw.length;
        rateBytes += raw.length;
        audioFrames++;
        rtsp.audio(raw, (int) (since * 48 / 1000), originWallMs + since / 1000);
        Rtmp r = rtmp;
        if (r != null) r.audio(raw, ptsUs);
        boolean hlsWanted = hls.wanted();
        if (srt.clients() == 0 && http.isEmpty() && !hlsWanted && udp == null) return;
        byte[] packets = ts.audio(TsMuxer.adts(raw), 90_000 + since * 9 / 100);
        srt.ts(packets, false);
        for (HttpClient c : http) c.send(packets, false);
        if (hlsWanted) hls.audio(packets);
        Udp u = udp;
        if (u != null) u.send(packets, false);
    }

    /// Стан звуку для «Виводів»: звідки він і чи йде.
    String soundState() {
        if (!sound) return W.t("вимкнено");
        if (aac == null) return W.t("кодер звуку не запустився");
        if (SoundTap.running()) return W.f("звук програми · AAC %d кбіт/с", AUDIO_KBPS);
        return W.t("тиша — немає дозволу на звук програми");
    }

    private volatile long audioFrames;
    /// Коли кодер звуку востаннє віддав кадр (мс) — сторінкам зі звуком.
    private volatile long lastAudioMs;

    long audioFrames() { return audioFrames; }

    @Override
    public byte[] sps() { return sps; }

    @Override
    public byte[] pps() { return pps; }

    @Override
    public int fps() { return fps; }

    @Override
    public int width() { return width; }

    @Override
    public int height() { return height; }

    /// Стан ефіру RTMP для «Виводів»; порожньо — ефір вимкнено.
    String rtmpState() { return rtmp == null ? "" : rtmp.state(); }

    boolean rtmpLive() { return rtmp != null && rtmp.live(); }

    /// Стан MPEG-TS по UDP.
    String udpState() { return udp == null ? "" : udp.state(); }

    @Override
    public int kbps() { return kbps; }

    private static byte[] bytes(ByteBuffer b) {
        byte[] out = new byte[b.remaining()];
        b.get(out);
        return out;
    }

    /// NAL без стартового коду.
    /// Стенд (`prefb:liveInband=true`): удавати кодер, що віддає SPS/PPS лише в ключових кадрах.
    private final boolean inbandOnly = Prefs.b("liveInband", false);
    private byte[] heldConfig;

    /// SPS і PPS з будь-якого місця: опис формату (csd-0/csd-1), буфер налаштування чи сам ключовий кадр.
    /// Буфер без стартових кодів — це один NAL.
    private void learn(byte[] data) {
        if (data == null || data.length == 0) return;
        java.util.List<int[]> nals = TsMuxer.nals(data);
        if (nals.isEmpty()) {
            nals = new java.util.ArrayList<>();
            nals.add(new int[] {0, data.length});
        }
        boolean fresh = false;
        for (int[] n : nals) {
            if (n[1] <= 0) continue;
            int type = data[n[0]] & 0x1F;
            if (type != 7 && type != 8) continue;
            byte[] unit = java.util.Arrays.copyOfRange(data, n[0], n[0] + n[1]);
            if (type == 7 && !java.util.Arrays.equals(unit, sps)) {
                sps = unit;
                fresh = true;
            } else if (type == 8 && !java.util.Arrays.equals(unit, pps)) {
                pps = unit;
                fresh = true;
            }
        }
        if (fresh && sps != null && pps != null) ts.parameters(sps, pps);
    }

    /// Чи є в буфері сам кадр (NAL 1 чи 5), а не лише налаштування.
    private static boolean hasSlice(byte[] data) {
        for (int[] n : TsMuxer.nals(data)) {
            int type = data[n[0]] & 0x1F;
            if (n[1] > 0 && (type == 1 || type == 5)) return true;
        }
        return false;
    }

    // MARK: Стан

    int rtspClients() { return rtsp == null ? 0 : rtsp.clients(); }

    int srtClients() { return srt == null ? 0 : srt.clients(); }

    int httpClients() { return http.size(); }

    /// Чи бере потік телевізор DLNA.
    private boolean dlnaWatching() {
        for (HttpClient c : http) if (c.padBitsPerSecond > 0) return true;
        return false;
    }

    java.util.List<String> rtspWho() { return rtsp == null ? new java.util.ArrayList<>() : rtsp.who(); }

    java.util.List<String> srtWho() { return srt == null ? new java.util.ArrayList<>() : srt.who(); }

    /// Хто бере /live.ts: адреса й чи це телевізор DLNA.
    java.util.List<String> httpWho() {
        java.util.ArrayList<String> out = new java.util.ArrayList<>();
        for (HttpClient c : http) out.add(c.peer + (c.padBitsPerSecond > 0 ? " · DLNA" : ""));
        return out;
    }

    int receivers() { return rtspClients() + srtClients() + httpClients() + wsClients(); }

    int wsClients() { return ws.size(); }

    // MARK: Живий потік для телевізора (WebSocket, H.264 кадрами)

    /// Сторінка `/tv` (Chromecast через DashCast) бере кадри H.264 по WebSocket і грає їх через MSE (jMuxer): затримка на
    /// телевізорі ~0,2 с — так виводять живе відео на Chromecast go2rtc і WebRTC для Home Assistant. Стандартний приймач
    /// Chromecast грає лише HLS із запасом у секунди, наздогнати ефір він не вміє.
    static void serveWs(Socket socket, String key, OutputStream out, boolean noVideo) throws Exception {
        if (key == null || key.isEmpty()) return;
        String accept = android.util.Base64.encodeToString(java.security.MessageDigest.getInstance("SHA-1")
            .digest((key.trim() + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").getBytes(StandardCharsets.US_ASCII)), android.util.Base64.NO_WRAP);
        out.write(("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: " + accept
            + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
        out.flush();
        // Сторінка могла відкритись раніше, ніж запустився потік (чи відкрита в браузері без приймача): вмикаємо й чекаємо до 10 с.
        Outputs.wantStream();
        long until = System.currentTimeMillis() + 10_000;
        while ((I == null || !I.running) && System.currentTimeMillis() < until) Thread.sleep(200);
        LiveStream s = I;
        if (s == null || !s.running) return;
        socket.setSoTimeout(0);
        socket.setTcpNoDelay(true);
        // Малий буфер відправлення: на слабкому Wi-Fi кадри чекають у нашій черзі (звідки їх можна скинути), а не в
        // системному буфері на сотні КБ, де вони стали б секундами затримки.
        socket.setSendBufferSize(64 * 1024);
        java.net.InetAddress from = socket.getInetAddress();
        // Першим — текстове повідомлення: чи буде звук (AAC). Сторінка створює MSE з доріжкою звуку лише тоді, коли він
        // справді йде: доріжка без даних зупинила б і картинку. Звук програми без дозволу — тиша, але кадри AAC ідуть.
        // Потік щойно запущено цим підключенням — перший кадр звуку кодер віддає трохи згодом: чекаємо до 1,5 с.
        long soundUntil = System.currentTimeMillis() + 1500;
        while (s.sound() && System.currentTimeMillis() - s.lastAudioMs > 1000 && System.currentTimeMillis() < soundUntil) Thread.sleep(50);
        boolean audio = s.sound() && System.currentTimeMillis() - s.lastAudioMs < 2000;
        // Сторінка просить лише звук (`video=0`), коли збирається брати картинку по WebRTC (UDP); бібліотеки нема чи вимкнено —
        // картинка піде тут, як і раніше (`rtc:false`).
        boolean rtc = noVideo && Prefs.b("liveRtc", false) && Server.context() != null && RtcOut.ready(Server.context());
        byte[] hello = ("{\"audio\":" + audio + ",\"rate\":" + SoundTap.RATE + ",\"channels\":" + SoundTap.CHANNELS
            + ",\"width\":" + s.width + ",\"height\":" + s.height + ",\"rtc\":" + rtc + "}").getBytes(StandardCharsets.UTF_8);
        byte[] text = new byte[2 + hello.length];
        text[0] = (byte) 0x81;
        text[1] = (byte) hello.length;
        System.arraycopy(hello, 0, text, 2, hello.length);
        out.write(text);
        out.flush();
        WsClient c = new WsClient(out, from == null ? "?" : from.getHostAddress(), audio, rtc);
        java.io.InputStream in = socket.getInputStream();
        Thread reader = new Thread(() -> {
            try {
                byte[] b = new byte[512];
                while (in.read(b) >= 0) { /* сторінка нічого не шле; кінець — закрила */ }
            } catch (Exception ignored) { }
            c.close();
        }, "slovo-ws-read");
        reader.setDaemon(true);
        reader.start();
        if (s.ws.isEmpty() && !rtc) s.wsStart();
        s.ws.add(c);
        s.requestKeyFrame();
        changed();
        try {
            c.write();
        } finally {
            s.ws.remove(c);
            changed();
            Outputs.streamIfNeeded();
        }
    }

    /// Кадр для сторінки: заголовок WebSocket, 1 байт виду (1 — відео, 2 — звук), 8 байт мітки кадру (мс), 8 байт часу
    /// телефона (мс), далі кадр H.264 Annex-B чи AAC з заголовком ADTS.
    /// Ключовий кадр без SPS/PPS доповнюємо ними — сторінка може під'єднатися з будь-якого ключового кадру.
    private byte[] wsFrame(byte[] unit, long ptsUs, boolean keyframe) {
        return wsPacket(1, annexB(unit, keyframe), ptsUs);
    }

    /// Кадр H.264 Annex-B; ключовий без SPS/PPS доповнено ними (приймач може почати з будь-якого ключового кадру).
    private byte[] annexB(byte[] unit, boolean keyframe) {
        byte[] body = unit;
        if (keyframe && sps != null && pps != null) {
            boolean has = false;
            for (int[] n : TsMuxer.nals(unit)) if (n[1] > 0 && (unit[n[0]] & 0x1F) == 7) has = true;
            if (!has) {
                body = new byte[8 + sps.length + pps.length + unit.length];
                int at = 0;
                for (byte[] part : new byte[][] {sps, pps}) {
                    body[at + 3] = 1;
                    at += 4;
                    System.arraycopy(part, 0, body, at, part.length);
                    at += part.length;
                }
                System.arraycopy(unit, 0, body, at, unit.length);
            }
        }
        return body;
    }

    private byte[] wsPacket(int kind, byte[] body, long ptsUs) {
        int n = 17 + body.length;
        int head = n < 126 ? 2 : n < 65536 ? 4 : 10;
        byte[] f = new byte[head + n];
        f[0] = (byte) 0x82;
        if (n < 126) f[1] = (byte) n;
        else if (n < 65536) {
            f[1] = 126;
            f[2] = (byte) (n >> 8);
            f[3] = (byte) n;
        } else {
            f[1] = 127;
            for (int i = 0; i < 8; i++) f[2 + i] = (byte) ((long) n >> (56 - 8 * i));
        }
        f[head] = (byte) kind;
        java.nio.ByteBuffer.wrap(f, head + 1, 16).putDouble(ptsUs / 1000.0).putDouble(originWallMs + (ptsUs - originUs) / 1000.0);
        System.arraycopy(body, 0, f, head + 17, body.length);
        return f;
    }

    private volatile long wsDropAt, wsRaiseAt;
    /// Скільки рівної роботи чекати, перш ніж підняти швидкість: після скидання одразу за підняттям — удвічі довше (до хвилини).
    private volatile long wsHoldMs = 10_000;

    // MARK: Живий потік по WebRTC (UDP)

    /// Профіль і рівень H.264 із SPS нашого потоку — для SDP (`profile-level-id`); немає потоку — `null`.
    static String profileLevelId() {
        LiveStream s = I;
        byte[] x = s == null ? null : s.sps;
        if (x == null || x.length < 4) return null;
        return String.format(java.util.Locale.ROOT, "%02x%02x%02x", x[1] & 0xFF, x[2] & 0xFF, x[3] & 0xFF);
    }

    /// WebRTC просить новий ключовий кадр (приймач втратив кадр).
    static void keyFrame() {
        LiveStream s = I;
        if (s != null) s.requestKeyFrame();
    }

    /// Пропозиція WebRTC для сторінки телевізора: `{"id":…,"sdp":…}`.
    static String rtcOffer(Context ctx, String ip) throws Exception {
        Outputs.wantStream();
        long until = System.currentTimeMillis() + 10_000;
        while ((I == null || !I.running) && System.currentTimeMillis() < until) Thread.sleep(200);
        LiveStream s = I;
        if (s == null || !s.running) throw new IllegalStateException("потік зали ще не запущено");
        int start = Math.min(s.kbps, Math.max(START_WS_KBPS, s.rtcFloorKbps()));
        String[] r = RtcOut.offer(ctx, ip, s.width, s.height, s.kbps, start);
        s.rtcStart(start);
        return new org.json.JSONObject().put("id", r[0]).put("sdp", r[1]).toString();
    }

    private synchronized void rtcStart(int start) {
        int cur = rateKbps == 0 ? kbps : rateKbps;
        if (cur > start) setRate(cur, start, "старт WebRTC", false);
    }

    /// Нижня межа швидкості для WebRTC: утрати він лікує повтором і ключовим кадром, тож нижче, ніж для WebSocket.
    private int rtcFloorKbps() {
        return Math.max(MIN_KBPS, wsFloorKbps() / 3);
    }

    /// Оцінка мережі від WebRTC (GCC), кбіт/с: кодеру — 85 % від неї, не нижче межі й не вище вибраної в налаштуваннях.
    static void rtcRate(int targetKbps) {
        LiveStream s = I;
        if (s == null || targetKbps <= 0) return;
        s.rtcSet(targetKbps);
    }

    private synchronized void rtcSet(int targetKbps) {
        long now = System.currentTimeMillis();
        int want = Math.max(Math.min(rtcFloorKbps(), kbps), Math.min(kbps, (int) (targetKbps * 0.85)));
        int cur = rateKbps == 0 ? kbps : rateKbps;
        // Дрібні коливання оцінки не чіпаємо; різко вниз — одразу.
        if (want == cur || now - rateChangedAt < 700 || (Math.abs(want - cur) * 100 < cur * 8 && want > cur * 0.9)) return;
        setRate(cur, want, "WebRTC: мережа тягне ≈ " + targetKbps + " кбіт/с", false);
    }

    /// З'єднання WebRTC закрилось: лишився лише WebSocket — його керування швидкістю знову чинне.
    static void rtcClosed() {
        changed();
    }

    /// Найменша швидкість живого потоку для цього розміру кадру: нижче 0,03 біта на піксель 1080p — це майже самі ключові
    /// кадри («слайди раз на кілька секунд»); краще скидати кадри, ніж стискати до цього.
    private int wsFloorKbps() {
        return Math.max(MIN_KBPS, (int) ((long) width * height * fps / 33_000));
    }

    /// Сторінка не встигає (слабкий Wi-Fi): кадри скинуто — знижуємо швидкість кодера на чверть і не вище за третину
    /// пропускної здатності (`capKbps` — з періодів, коли черга не порожніла; ще не було — лише чверть): ключові кадри у
    /// кілька разів більші за середній, і вони мають поміститись у запас часу. Нижче `wsFloorKbps` не йдемо.
    private synchronized void wsPressure(int capKbps) {
        long now = System.currentTimeMillis();
        wsDropAt = now;
        if (now - wsRaiseAt < 20_000) wsHoldMs = Math.min(60_000, wsHoldMs * 2);
        int cur = rateKbps == 0 ? kbps : rateKbps;
        int floor = Math.min(wsFloorKbps(), kbps);
        if (cur <= floor) {
            wsAtFloor(now, capKbps);
            return;
        }
        if (now - rateChangedAt < 3000) return;
        int want = (int) (cur * 0.75);
        if (capKbps > 0) want = Math.min(want, capKbps / 3);
        setRate(cur, Math.max(floor, want), "телевізор не встигає брати живий потік, мережа пропускає ≈ " + capKbps, false);
    }

    private int floorHits;
    private long floorSince;

    /// Мережа не тримає навіть найменшу швидкість для цього розміру (скидання йдуть безперервно ≥ 5 разів за 8 с):
    /// зменшуємо кадр на один щабель (1080p → 720p → 540p), якщо цим потоком не користується ніхто, крім телевізорів
    /// на WebSocket і WebRTC (RTSP/SRT/RTMP/UDP чекають заданого розміру).
    private synchronized void wsAtFloor(long now, int capKbps) {
        if (now - floorSince > 8000) {
            floorSince = now;
            floorHits = 0;
        }
        if (++floorHits < 5) return;
        floorHits = 0;
        floorSince = now;
        Context c = Server.context();
        int next = 0;
        for (int w : LADDER) if (w < width) { next = w; break; }
        if (c == null || next == 0 || rtspClients() > 0 || srtClients() > 0 || Prefs.b("rtmpOn", false) || Prefs.b("udpOn", false)) return;
        long since = now - autoAt;
        if (autoAt > 0 && since < 120_000) autoUpMs = Math.min(1_800_000, autoUpMs * 2);   // щойно піднімали — і знову не вийшло
        autoAt = now;
        autoW = next;
        String why = W.f("Wi-Fi не тримає живий потік навіть на найменшій швидкості (≈ %d кбіт/с): розмір кадру %d → %d", capKbps, width, next);
        android.util.Log.i("SlovoAbr", why);
        Outputs.note(null, why);
        restartNow(c);
    }

    /// Було знижено розмір, і хвилин п'ять не було жодного скидання — пробуємо розмір вище (хіба що свіжа оцінка мережі
    /// каже, що не потягне); не вийде — наступна спроба вдвічі пізніше (до 30 хв).
    private void wsMaybeStepUp(long now) {
        int a = autoW;
        long hold = Prefs.has("autoUpMs") ? Prefs.i("autoUpMs", 300_000) : autoUpMs;   // стенд: `prefi:autoUpMs=20000`
        if (a == 0 || now - autoAt < hold || now - wsDropAt < hold || RtcOut.active()) return;
        int up = 0;
        for (int i = LADDER.length - 1; i >= 0; i--) if (LADDER[i] > width) { up = LADDER[i]; break; }
        if (up == 0) return;
        int cap = 0;
        for (WsClient c : ws) if (c.capKbps > 0 && now - c.capAt < 60_000) cap = cap == 0 ? c.capKbps : Math.min(cap, c.capKbps);
        Context c = Server.context();
        // Свіжа оцінка каже, що мережа не потягне, — не пробуємо; оцінки немає (черга не нагромаджувалась) — пробуємо.
        if (c == null || (cap > 0 && cap < 3 * floorFor(up, fps))) return;
        autoAt = now;
        autoW = up >= widthSetting() ? 0 : up;
        String why = W.f("Скидань кадрів давно не було — пробую більший розмір кадру: %d → %d", width, up);
        android.util.Log.i("SlovoAbr", why);
        Outputs.note(null, why);
        restartNow(c);
    }

    /// Стартова швидкість для сторінки `/tv`: з обережної, далі вгору, поки мережа тягне (як і для HLS), — а не одразу
    /// найвища, на якій ключові кадри забили б канал, поки не знизиться.
    private static final int START_WS_KBPS = 2500;

    private synchronized void wsStart() {
        int cur = rateKbps == 0 ? kbps : rateKbps;
        long now = System.currentTimeMillis();
        wsDropAt = now - wsHoldMs + 4000;   // перше підвищення — через кілька секунд рівної роботи
        int start = Math.max(START_WS_KBPS, wsFloorKbps());
        if (cur > start) setRate(cur, Math.min(kbps, start), "старт для сторінки живого потоку", false);
    }

    /// Живий потік іде без скидань — повертаємо швидкість (×1,4 раз на 4 с) до вибраної межі й не вище за 0,45 пропускної
    /// здатності, поки її оцінка свіжа (старша за 30 с — пробуємо вище).
    private volatile long wsSeenAt = System.currentTimeMillis();

    /// Автоматично знижений розмір кадру не мусить лишатись надовго й не для тих, хто його не просив: з'явився RTSP/SRT/ефір —
    /// вертаємо вибраний власником; телевізорів не було понад 10 хв — теж (наступного разу мережа може бути інша).
    private void wsAutoCheck(long now) {
        if (!ws.isEmpty()) wsSeenAt = now;
        if (autoW == 0) return;
        Context c = Server.context();
        boolean others = rtspClients() > 0 || srtClients() > 0 || Prefs.b("rtmpOn", false) || Prefs.b("udpOn", false);
        if (c != null && (others || (ws.isEmpty() && now - wsSeenAt > 600_000))) {
            autoW = 0;
            autoUpMs = 300_000;
            android.util.Log.i("SlovoAbr", "розмір кадру вертається до вибраного власником: " + widthSetting());
            restartNow(c);
        }
    }

    private void wsRecover(long now) {
        wsAutoCheck(now);
        if (!ws.isEmpty()) wsMaybeStepUp(now);
        if (RtcOut.active() || ws.isEmpty() || rateKbps == 0 || rateKbps >= kbps) return;
        if (now - wsDropAt > 120_000) wsHoldMs = 10_000;
        if (now - wsDropAt < wsHoldMs || now - rateChangedAt < 4000 || now - hlsSeenAt < 30_000) return;
        int want = Math.min(kbps, (int) (rateKbps * 1.4));
        int cap = 0;
        for (WsClient c : ws) if (c.capKbps > 0 && now - c.capAt < 30_000) cap = cap == 0 ? c.capKbps : Math.min(cap, c.capKbps);
        if (cap > 0 && want > cap * 0.45) return;
        wsRaiseAt = now;
        setRate(rateKbps, want, "живий потік іде рівно", false);
    }

    private static final class WsClient {
        /// Скільки кадр може пролежати в черзі, мс. Ключовий кадр 1080p на справжньому Wi-Fi пишеться сотні мілісекунд —
        /// межа в 400 мс скидала б усе, що за ним, і картинка оновлювалась би лише раз на ключовий кадр («слайди»). Тому
        /// межа йде за часом запису ключового кадру (×1,5 + 250 мс), не менше 400 й не більше 1500 мс.
        private static final long MIN_LAG_MS = 400, MAX_LAG_MS = 1500, HARD_LAG_MS = 3000;

        private static final class Item {
            final byte[] b;
            final long t;
            final boolean key;

            Item(byte[] b, long t, boolean key) {
                this.b = b;
                this.t = t;
                this.key = key;
            }
        }

        private final OutputStream out;
        final String peer;
        private final java.util.ArrayDeque<Item> queue = new java.util.ArrayDeque<>();
        private int queued;
        private volatile boolean open = true, needsKey = true;
        /// Сторінці сказано, що буде звук; перший ключовий кадр уже в черзі (звук — лише після нього).
        final boolean audio;
        /// Картинка не по WebSocket, а по WebRTC (UDP): сюди — лише звук.
        final boolean videoOff;
        private boolean started;
        final long since = System.currentTimeMillis();
        /// Скільки мережа справді віддає (кбіт/с за останню секунду запису) і яку пропускну здатність показали періоди,
        /// коли черга не порожніла (кбіт/с; 0 — ще не було черги); коли оцінку отримано.
        private volatile int linkKbps, capKbps;
        private volatile long capAt;
        /// Скільки мс пишеться ключовий кадр (згладжено).
        private volatile double keyMs;
        private long lastDropAt, lastKeyReqAt;

        WsClient(OutputStream out, String peer, boolean audio, boolean videoOff) {
            this.out = out;
            this.peer = peer;
            this.audio = audio;
            this.videoOff = videoOff;
            this.started = videoOff;
        }

        private long maxLag() {
            return (long) Math.max(MIN_LAG_MS, Math.min(MAX_LAG_MS, keyMs * 1.5 + 250));
        }

        /// Кадр звуку: у чергу після першого ключового кадру. Скидання черги через повільну мережу скидає й звук —
        /// разом із картинкою, тож вони не розходяться (сторінка рахує тривалість за мітками).
        void sendAudio(byte[] frame) {
            synchronized (queue) {
                if (!started || queued > 4 * 1024 * 1024) return;
                queue.add(new Item(frame, System.currentTimeMillis(), false));
                queued += frame.length;
                queue.notifyAll();
            }
        }

        void send(byte[] frame, boolean keyframe) {
            LiveStream s = I;
            long now = System.currentTimeMillis();
            boolean dropped = false;
            synchronized (queue) {
                if (needsKey && !keyframe) return;
                needsKey = false;
                started = true;
                queue.add(new Item(frame, now, keyframe));
                queued += frame.length;
                Item head = queue.peekFirst();
                long age = head == null ? 0 : now - head.t;
                if (age > maxLag() || queued > 4 * 1024 * 1024) {
                    dropped = true;
                    Item lastKey = null;
                    for (java.util.Iterator<Item> it = queue.descendingIterator(); it.hasNext(); ) {
                        Item x = it.next();
                        if (x.key) {
                            lastKey = x;
                            break;
                        }
                    }
                    if (lastKey != null && lastKey != head) {
                        // Перескочити на найновіший ключовий кадр у черзі: картинка наздоганяє одразу, без очікування нового.
                        while (queue.peekFirst() != lastKey) queued -= queue.pollFirst().b.length;
                    } else if (age > HARD_LAG_MS || queued > 4 * 1024 * 1024) {
                        // Зовсім відстали: скинути все, залишити лише поточний кадр, якщо він ключовий.
                        queue.clear();
                        queued = 0;
                        if (keyframe) {
                            queue.add(new Item(frame, now, true));
                            queued = frame.length;
                        } else {
                            needsKey = true;
                        }
                        requestKey(s, now, true);
                    } else {
                        // Ключовий кадр ще пишеться, а за ним уже нагромадились звичайні: просимо новий ключовий, очередь лишаємо.
                        requestKey(s, now, false);
                    }
                }
                queue.notifyAll();
            }
            // Скидання — не частіше разу на секунду для керування швидкістю (кадри йдуть по 30 на секунду).
            if (dropped && s != null && now - lastDropAt > 1000) {
                lastDropAt = now;
                s.wsPressure(capKbps);
            }
        }

        private void requestKey(LiveStream s, long now, boolean force) {
            if (s != null && (force || now - lastKeyReqAt > 700)) {
                lastKeyReqAt = now;
                s.requestKeyFrame();
            }
        }

        void write() throws Exception {
            long windowAt = System.currentTimeMillis(), windowBytes = 0;
            // Період безперервної роботи (черга не порожня): за нього видно, скільки мережа справді пропускає.
            long busyAt = 0, busyBytes = 0;
            // Стенд (`prefi:wsThrottleKbps=…`): удавати слабкий Wi-Fi — віддавати не швидше за стільки кбіт/с.
            int throttle = Prefs.i("wsThrottleKbps", 0);
            while (open) {
                Item f;
                long t0;
                synchronized (queue) {
                    if (queue.isEmpty()) {
                        long now = System.currentTimeMillis();
                        if (busyAt > 0 && now - busyAt >= 150 && busyBytes > 0) {
                            int c = (int) (busyBytes * 8 / (now - busyAt));
                            capKbps = capKbps == 0 || now - capAt > 30_000 ? c : (int) (capKbps * 0.6 + c * 0.4);
                            capAt = now;
                        }
                        busyAt = 0;
                        busyBytes = 0;
                        queue.wait(1000);
                    }
                    if (!open) break;
                    f = queue.pollFirst();
                    if (f == null) continue;
                    queued -= f.b.length;
                    t0 = System.currentTimeMillis();
                    if (busyAt == 0) busyAt = t0;
                }
                // Кадр за кадром: поки кадр пишеться, решта лишається в черзі — і видно, наскільки мережа відстає.
                out.write(f.b);
                out.flush();
                if (throttle > 0) Thread.sleep(Math.max(1, f.b.length * 8L / throttle));
                long now = System.currentTimeMillis();
                busyBytes += f.b.length;
                if (f.key) {
                    double d = now - t0;
                    keyMs = keyMs == 0 ? d : keyMs * 0.7 + d * 0.3;
                }
                windowBytes += f.b.length;
                if (now - windowAt >= 1000) {
                    linkKbps = (int) (windowBytes * 8 / (now - windowAt));
                    windowAt = now;
                    windowBytes = 0;
                }
            }
        }

        void close() {
            open = false;
            synchronized (queue) { queue.notifyAll(); }
        }
    }

    int kbpsNow() { return kbpsNow; }

    long frames() { return frames; }

    String encoder() { return encoderName + (sps != null && sps.length > 1 ? profileName(sps[1] & 0xFF) : ""); }

    private static String profileName(int idc) {
        return idc == 66 ? " · Baseline" : idc == 77 ? " · Main" : idc == 100 ? " · High" : " · " + idc;
    }

    String problems() {
        ArrayList<String> out = new ArrayList<>();
        if (!problem.isEmpty()) out.add(problem);
        if (rtsp != null && !rtsp.problem.isEmpty()) out.add("RTSP: " + rtsp.problem);
        if (srt != null && !srt.problem().isEmpty()) out.add("SRT: " + srt.problem());
        if (rtmp != null && !rtmp.problem.isEmpty()) out.add("RTMP: " + rtmp.problem);
        if (udp != null && !udp.problem.isEmpty()) out.add("UDP: " + udp.problem);
        return android.text.TextUtils.join("\n", out);
    }

    String srtStats() { return srt == null ? "" : srt.stats(); }

    boolean srtCaller() { return srt != null && srt.caller(); }

    // MARK: MPEG-TS по UDP

    /// TS-пакети по UDP, по сім в одній датаграмі (1316 байт — як у IPTV): VLC, ffplay, приставки,
    /// апаратні декодери. Адреса групи (239.x.x.x) — бачать усі в мережі; звичайна — лише той пристрій.
    ///
    /// Датаграми шле окремий потік з короткої черги. Раніше їх слав сам потік кодера, і коли мережа не встигала
    /// (Wi-Fi зайнятий, буфер повний), відправка чекала — разом із нею ставали кодер, відеокарта, NDI, усі потоки
    /// й головний потік програми. Тепер черга переповнилась — старе скидається, приймач чекає ключового кадру.
    static final class Udp {
        private volatile java.net.DatagramSocket socket;
        private java.net.InetAddress to;
        private int port;
        private byte[] buf = new byte[1316];
        private int n;
        private volatile long sent, dropped;
        volatile String problem = "";
        private String target = "";
        private final java.util.ArrayDeque<byte[]> out = new java.util.ArrayDeque<>();
        /// Не більше ~0,4 с потоку в черзі: більше — це вже затримка, а не запас.
        private static final int QUEUE_LIMIT = 192;
        private Thread sender;
        private LiveStream host;

        static Udp open(String target, int ttl) {
            Udp u = new Udp();
            u.target = target.trim();
            try {
                String t = u.target.replaceAll("^udp://@?", "");
                int colon = t.lastIndexOf(':');
                if (colon <= 0) throw new IllegalArgumentException(W.t("адреса пишеться так: 239.255.0.1:5004"));
                u.to = java.net.InetAddress.getByName(t.substring(0, colon));
                u.port = Integer.parseInt(t.substring(colon + 1));
                if (u.to.isMulticastAddress()) {
                    java.net.MulticastSocket m = new java.net.MulticastSocket();
                    m.setTimeToLive(Math.max(1, ttl));
                    try {
                        java.net.InetAddress local = java.net.InetAddress.getByName(Server.ip());
                        java.net.NetworkInterface ni = java.net.NetworkInterface.getByInetAddress(local);
                        if (ni != null) m.setNetworkInterface(ni);
                    } catch (Exception ignored) { }
                    u.socket = m;
                } else {
                    u.socket = new java.net.DatagramSocket();
                }
            } catch (Exception e) {
                u.problem = String.valueOf(e.getMessage());
            }
            if (u.socket != null) {
                u.sender = new Thread(u::sendLoop, "slovo-udp");
                u.sender.setDaemon(true);
                u.sender.start();
            }
            return u;
        }

        private void sendLoop() {
            while (socket != null) {
                byte[] d;
                synchronized (out) {
                    while (socket != null && out.isEmpty()) {
                        try { out.wait(500); } catch (InterruptedException e) { return; }
                    }
                    d = out.poll();
                }
                java.net.DatagramSocket s = socket;
                if (d == null || s == null) continue;
                try {
                    s.send(new java.net.DatagramPacket(d, d.length, to, port));
                    sent += d.length;
                    problem = "";
                } catch (Exception e) {
                    if (socket != null) problem = String.valueOf(e.getMessage());
                }
            }
        }

        /// Приймач починає з ключового кадру — до нього нічого не шлемо (інакше перші секунди — сміття).
        private boolean keyed;

        synchronized void send(byte[] packets, boolean keyframe) {
            if (socket == null) return;
            if (!keyed) {
                if (!keyframe) return;
                keyed = true;
            }
            for (int at = 0; at + 188 <= packets.length; at += 188) {
                System.arraycopy(packets, at, buf, n, 188);
                n += 188;
                if (n == buf.length) flush();
            }
        }

        /// Готова датаграма — у чергу (не чекаючи мережі).
        private void flush() {
            byte[] d = buf;
            buf = new byte[1316];
            int len = n;
            n = 0;
            if (len < d.length) d = java.util.Arrays.copyOf(d, len);
            synchronized (out) {
                if (out.size() >= QUEUE_LIMIT) {
                    // Мережа не встигає: не копичити затримку — скинути чергу й почати з ключового кадру.
                    dropped += out.size();
                    out.clear();
                    keyed = false;
                    LiveStream h = host;
                    if (h != null) h.requestKeyFrame();
                    return;
                }
                out.add(d);
                out.notify();
            }
        }

        /// Закрити, не чекаючи потоку відправлення (закрите гніздо перериває й відправку, що застрягла).
        void close() {
            java.net.DatagramSocket s = socket;
            socket = null;
            if (s != null) s.close();
            synchronized (out) {
                out.clear();
                out.notifyAll();
            }
        }

        String state() {
            if (!problem.isEmpty()) return problem;
            return "udp://" + (to != null && to.isMulticastAddress() ? "@" : "") + target.replaceAll("^udp://@?", "") + " · " + sent / 1024 / 1024 + " МБ"
                + (dropped > 0 ? " · " + W.f("скинуто %d (мережа не встигала)", (int) Math.min(Integer.MAX_VALUE, dropped)) : "");
        }
    }

    // MARK: HLS (Chromecast, Apple TV)

    /// Перелік шматків `/live.m3u8`; `null` — потік вимкнено або шматків ще немає.
    static String hlsPlaylist(String client) {
        LiveStream s = I;
        if (s == null || !s.running) return null;
        s.hlsStart();
        return s.hls.playlist(10_000, client);
    }

    /// Стартова швидкість для приймачів HLS (Chromecast): починаємо з обережної й підвищуємо, поки мережа тягне, — а не навпаки.
    /// Інакше на слабкому Wi-Fi перші ж важкі шматки (1,5–4 Мбіт/с) забивають канал, приймач відстає й уже не наздоганяє.
    private static final int START_KBPS = 700;
    private volatile long hlsSeenAt;

    private void hlsStart() {
        long now = System.currentTimeMillis();
        boolean fresh = now - hlsSeenAt > 30_000;
        hlsSeenAt = now;
        if (!fresh) return;
        int cur = rateKbps == 0 ? kbps : rateKbps;
        lagEwma = 0;
        deliveredEwma = 0;
        if (cur > START_KBPS) setRate(cur, START_KBPS, "старт для приймача HLS", false);
    }

    /// Вік шматка, мс (-1 — немає).
    static long hlsAge(int seq) {
        LiveStream s = I;
        return s == null ? -1 : s.hls.age(seq);
    }

    /// Приймач `client` забрав шматок віком `ageMs`: відстає — зменшуємо швидкість кодера, наздогнав — повертаємо.
    static void requested(long ageMs, String client) {
        LiveStream s = I;
        if (s == null || ageMs < 0) return;
        s.hls.behind(client, ageMs);
        s.lag(ageMs);
    }

    private double lagEwma;

    private synchronized void lag(long ageMs) {
        lagEwma = lagEwma == 0 ? ageMs : lagEwma * 0.5 + ageMs * 0.5;
        long now = System.currentTimeMillis();
        int cur = rateKbps == 0 ? kbps : rateKbps;
        int want = cur;
        if (lagEwma > Hls.BEHIND_MS && now - rateChangedAt > 4000) want = Math.max(MIN_KBPS, (int) (cur * 0.7));
        else if (lagEwma < 5000 && cur < kbps && now - rateChangedAt > 8000 && (deliveredEwma == 0 || deliveredEwma > cur * 2.5))
            want = Math.min(kbps, (int) (cur * 1.25));
        if (want != cur) setRate(cur, want, "приймач відстає від ефіру на " + (int) (lagEwma / 1000) + " с");
    }

    /// Змінити швидкість кодера на льоту.
    private void setRate(int cur, int want, String why) {
        setRate(cur, want, why, want < cur);
    }

    /// `catchUp` — після зниження через відставання віддавати всім лише свіже (старт із низької швидкості цього не потребує).
    private void setRate(int cur, int want, String why, boolean catchUp) {
        if (!running || codec == null) return;
        try {
            Bundle b = new Bundle();
            b.putInt(MediaCodec.PARAMETER_KEY_VIDEO_BITRATE, want * 1000);
            codec.setParameters(b);
            android.util.Log.i("SlovoAbr", "швидкість потоку " + cur + " → " + want + " кбіт/с (" + why + ")");
            rateKbps = want;
            rateChangedAt = System.currentTimeMillis();
            if (catchUp) hls.catchUpFor(15_000);
            changed();
        } catch (Exception ignored) { }
    }

    /// Шматок `/hls/<номер>.ts`; `null` — немає.
    static byte[] hlsSegment(int seq) {
        LiveStream s = I;
        return s == null ? null : s.hls.segment(seq);
    }

    /// Підготувати шматки HLS для приймача, якого зараз підключають; повертає, скільки готово.
    static int hlsWarm() {
        LiveStream s = I;
        if (s == null) return 0;
        s.hls.warm();
        return s.hls.ready();
    }

    /// Скільки секунд HLS уже нарізано (приймач підключаємо, коли є запас).
    static double hlsSeconds() {
        LiveStream s = I;
        if (s == null) return 0;
        s.hls.warm();
        return s.hls.seconds();
    }

    /// Чи забирає хтось шматки HLS (для «Виводів»).
    boolean hlsWatched() { return hls.wanted(); }

    // MARK: HTTP (MPEG-TS безперервним потоком)

    /// Запит `/live.ts` від сервера програми: віддавати потік, доки приймач не відключиться.
    static void serveHttp(OutputStream out, Socket socket, boolean head, java.util.Map<String, String> headers) throws Exception {
        LiveStream s = I;
        if (s == null || !s.running) {
            byte[] body = W.t("Потік H.264 вимкнено. Увімкніть його в «Слові»: «Виводи» → «Потік H.264».").getBytes(StandardCharsets.UTF_8);
            out.write(("HTTP/1.1 503 Service Unavailable\r\nContent-Type: text/plain; charset=utf-8\r\nContent-Length: " + body.length
                + "\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
            out.write(body);
            return;
        }
        socket.setSoTimeout(0);
        socket.setTcpNoDelay(true);
        // Телевізори DLNA питають про «можливості» потоку й спершу роблять HEAD.
        boolean asked = headers != null && (headers.containsKey("getcontentfeatures.dlna.org") || headers.containsKey("realtimeinfo.dlna.org"));
        String dlna = asked ? "contentFeatures.dlna.org: " + dlnaFeatures() + "\r\n"
            + (dlnaLive() ? "realTimeInfo.dlna.org: DLNA.ORG_TLAG=0.500\r\n" : "") : "";
        out.write(("HTTP/1.1 200 OK\r\nContent-Type: video/mp2t\r\nCache-Control: no-store\r\nAccess-Control-Allow-Origin: *\r\n"
            + "transferMode.dlna.org: Streaming\r\n" + dlna + "Connection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
        out.flush();
        if (head) return;
        HttpClient c = new HttpClient(out);
        java.net.InetAddress from = socket.getInetAddress();
        c.peer = from == null ? "?" : from.getHostAddress();
        // Телевізор DLNA: потік добивається порожніми пакетами до рівних кількох Мбіт/с — телевізор накопичує
        // запас за обсягом, і на нерухомих слайдах (десятки кбіт/с) чекав 15–20 с, перш ніж почати показ.
        String agent = headers == null ? "" : String.valueOf(headers.get("user-agent")).toLowerCase(java.util.Locale.ROOT);
        c.padBitsPerSecond = !dlna.isEmpty() || agent.contains("dlna") || agent.contains("upnp") ? Prefs.i("dlnaPadKbps", 6000) * 1000L : 0;
        s.http.add(c);
        s.requestKeyFrame();
        changed();
        try {
            c.write();
        } finally {
            s.http.remove(c);
            changed();
        }
    }

    private static final class HttpClient {
        private final OutputStream out;
        private final ArrayList<byte[]> queue = new ArrayList<>();
        private int queued;
        private volatile boolean open = true, needsKey = true;
        /// Добивати потік порожніми пакетами MPEG-TS до цієї швидкості (0 — ні).
        long padBitsPerSecond;
        /// Адреса приймача (для «Хто підключений»).
        String peer = "?";
        private static final byte[] NULL_PACKETS = nullPackets(64);

        private static byte[] nullPackets(int n) {
            byte[] b = new byte[188 * n];
            for (int i = 0; i < n; i++) {
                int at = i * 188;
                b[at] = 0x47;
                b[at + 1] = 0x1F;
                b[at + 2] = (byte) 0xFF;
                b[at + 3] = 0x10;
                java.util.Arrays.fill(b, at + 4, at + 188, (byte) 0xFF);
            }
            return b;
        }

        HttpClient(OutputStream out) { this.out = out; }

        void send(byte[] packets, boolean keyframe) {
            if (needsKey) {
                if (!keyframe) return;
                needsKey = false;
            }
            synchronized (queue) {
                if (queued > 1024 * 1024) {
                    // Не встигає — скинути чергу й почати з наступного ключового кадру (затримка не росте).
                    queue.clear();
                    queued = 0;
                    needsKey = true;
                    LiveStream s = I;
                    if (s != null) s.requestKeyFrame();
                    return;
                }
                queue.add(packets);
                queued += packets.length;
                queue.notifyAll();
            }
        }

        void write() throws Exception {
            ArrayList<byte[]> batch = new ArrayList<>();
            long since = System.nanoTime(), sent = 0;
            boolean burst = padBitsPerSecond > 0 && Prefs.i("dlnaBurstKb", 8192) > 0;
            while (open) {
                synchronized (queue) {
                    if (open && queue.isEmpty()) queue.wait(padBitsPerSecond > 0 ? 40 : 1000);
                    batch.addAll(queue);
                    queue.clear();
                    queued = 0;
                }
                for (byte[] b : batch) {
                    out.write(b);
                    sent += b.length;
                }
                boolean keyWritten = !batch.isEmpty();
                batch.clear();
                if (burst && keyWritten) {
                    burst = false;
                    burst();
                    since = System.nanoTime();
                    sent = 0;
                }
                if (padBitsPerSecond > 0 && !needsKey) {
                    // Скільки мало б піти за цей час на рівній швидкості — решту добити порожніми пакетами.
                    long due = (System.nanoTime() - since) / 1000 * padBitsPerSecond / 8_000_000L;
                    while (sent + NULL_PACKETS.length <= due) {
                        out.write(NULL_PACKETS);
                        sent += NULL_PACKETS.length;
                    }
                    if (System.nanoTime() - since > 5_000_000_000L) {
                        since = System.nanoTime();
                        sent = 0;
                    }
                }
                out.flush();
            }
        }

        /// Телевізор DLNA: одразу за першим ключовим кадром — «залп» порожніх пакетів, скільки телевізор бере не
        /// чекаючи (поки запис не почне гальмувати, до 8 МБ). Телевізор, що перед показом копичить запас за
        /// обсягом, наповнює його цим залпом за частку секунди й починає з того самого ключового кадру — замість
        /// секунд очікування. Телевізорові, що копичить запас за часом, залп не шкодить (у порожніх пакетів часу
        /// немає). Скільки взяв — у журнал приймачів: так видно, як саме буферизує телевізор власника.
        private void burst() throws Exception {
            out.flush();
            long limit = Prefs.i("dlnaBurstKb", 8192) * 1024L, done = 0, t0 = System.nanoTime(), slowAt = 0;
            while (open && done < limit) {
                long w0 = System.nanoTime();
                out.write(NULL_PACKETS);
                out.flush();
                done += NULL_PACKETS.length;
                // Запис загальмував — запас телевізора повний (далі TCP чекає, поки він прочитає).
                if (System.nanoTime() - w0 > 60_000_000L) {
                    slowAt = done;
                    break;
                }
                if (System.nanoTime() - t0 > 3_000_000_000L) break;
            }
            long ms = (System.nanoTime() - t0) / 1_000_000L;
            String line = W.f("залп після ключового кадру: %d КБ за %d мс", done / 1024, ms)
                + (slowAt > 0 ? " · " + W.t("далі телевізор не брав — запас повний") : "");
            Outputs.note(null, peer + " ← " + line);
        }

        void close() {
            open = false;
            synchronized (queue) { queue.notifyAll(); }
        }
    }
}
