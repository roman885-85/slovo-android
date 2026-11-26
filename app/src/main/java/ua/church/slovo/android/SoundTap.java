package ua.church.slovo.android;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioPlaybackCaptureConfiguration;
import android.media.AudioRecord;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/// Звук програми — для потоку H.264 і NDI: те, що грає «Слово» (відео, аудіо,
/// ролик YouTube), без мікрофона й без звуків інших програм.
///
/// Android віддає звук програми лише з Android 10 і лише з дозволом, який
/// Android називає «запис або трансляція екрана» (MediaProjection): екран при
/// цьому не записується — беремо тільки звук «Слова» (AudioPlaybackCapture,
/// лише наш процес). Дозвіл діє до закриття програми; після перезапуску Android
/// питає знову.
///
/// Звук — 48 кГц, стерео, 16 біт, шматками по 20 мс; мітка часу — той самий
/// годинник (System.nanoTime), що й у кадрів, — тож картинка й звук у приймачі
/// збігаються.
final class SoundTap {

    static final int RATE = 48_000, CHANNELS = 2, CHUNK = 960;   // 20 мс
    static final int REQUEST = 51;

    private static final Handler main = new Handler(Looper.getMainLooper());
    private static int resultCode;
    private static Intent resultData;
    private static MediaProjection projection;
    private static AudioRecord record;
    private static Thread thread;
    private static volatile boolean running;
    private static boolean askedThisRun;
    /// Що діється: порожньо — усе гаразд або ще не вмикали.
    static volatile String problem = "";
    static volatile long chunks;
    /// Найгучніший відлік останньої секунди (0…32767) — щоб видно було, чи є в захопленому звуці щось, крім тиші.
    static volatile int peak;
    private static int peakNow, peakChunks;
    static Runnable onChange;

    private SoundTap() { }

    static boolean supported() { return Build.VERSION.SDK_INT >= 29; }

    static boolean running() { return running; }

    /// Чи потрібен звук зараз: увімкнено в налаштуваннях і є куди його слати.
    static boolean wanted() {
        return Prefs.b("liveSound", true) && LiveStream.wanted() || Prefs.b("ndiSound", true) && Prefs.b("ndi", false);
    }

    /// Увімкнули потік чи NDI — попросити дозвіл, якщо звук потрібен (раз за запуск без натиску).
    static void auto(Activity a) {
        if (!supported() || running || askedThisRun || !wanted()) return;
        if (Prefs.i("licenseAccepted", 0) < LicenseScreen.VERSION) return;   // спершу ліцензія
        ask(a);
    }

    /// Людина щойно ввімкнула NDI чи потік: спитати дозволу на звук (навіть якщо вже питали цього запуску).
    static void outputTurnedOn(Activity a) {
        if (!supported() || running || !wanted()) return;
        askedThisRun = false;
        auto(a);
    }

    /// Короткий стан для «Виводів» і підказки на головному екрані.
    static String state() {
        if (!supported()) return W.t("потрібен Android 10 або новіший");
        if (running) return W.t("береться");
        if (!problem.isEmpty()) return problem + " — " + W.t("торкніться, щоб дозволити");
        return W.t("немає дозволу — торкніться");
    }

    /// Вимкнули потік і NDI (або звук) — відпустити дозвіл.
    static void sync() {
        if (running && !wanted()) stop();
    }

    /// Попросити дозвіл (кнопка «Дозволити звук»).
    static void ask(Activity a) {
        if (!supported()) return;
        askedThisRun = true;
        if (!(a instanceof MainActivity)) return;
        ((MainActivity) a).withPermission(android.Manifest.permission.RECORD_AUDIO, () -> {
            MediaProjectionManager m = (MediaProjectionManager) a.getSystemService(Context.MEDIA_PROJECTION_SERVICE);
            Intent i;
            if (Build.VERSION.SDK_INT >= 34) {
                // Лише «весь екран»: вибір окремої програми звуку не дає.
                i = m.createScreenCaptureIntent(android.media.projection.MediaProjectionConfig.createConfigForDefaultDisplay());
            } else {
                i = m.createScreenCaptureIntent();
            }
            try {
                a.startActivityForResult(i, REQUEST);
            } catch (Exception e) {
                failed(W.t("Android не показав вікна дозволу: ") + e.getMessage());
            }
        });
    }

    /// Відповідь вікна дозволу.
    static void answer(Context c, int code, Intent data) {
        if (code != Activity.RESULT_OK || data == null) {
            failed(W.t("дозволу на звук не дано — потік і NDI йдуть без звуку"));
            return;
        }
        resultCode = code;
        resultData = data;
        // Спершу служба має оголосити себе «проекцією» — потім можна брати дозвіл (begin).
        KeepService.startProjection(c);
    }

    static void failed(String why) {
        problem = why;
        changed();
    }

    /// Служба готова — взяти дозвіл і почати знімати звук. Викликає KeepService.
    @SuppressLint("MissingPermission")
    static void begin(Context service) {
        if (Build.VERSION.SDK_INT < 29 || running || resultData == null) return;
        try {
            MediaProjectionManager m = (MediaProjectionManager) service.getSystemService(Context.MEDIA_PROJECTION_SERVICE);
            projection = m.getMediaProjection(resultCode, resultData);
            resultData = null;   // дозвіл одноразовий
            if (projection == null) throw new IllegalStateException(W.t("Android не дав дозволу"));
            projection.registerCallback(new MediaProjection.Callback() {
                @Override
                public void onStop() {
                    // Користувач зупинив «трансляцію» в шторці Android.
                    if (running) {
                        stop();
                        failed(W.t("звук вимкнено в шторці Android"));
                    }
                }
            }, main);
            AudioPlaybackCaptureConfiguration config = new AudioPlaybackCaptureConfiguration.Builder(projection)
                .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                .addMatchingUsage(AudioAttributes.USAGE_GAME)
                .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                .build();
            AudioFormat format = new AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(RATE)
                .setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
                .build();
            int min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_STEREO, AudioFormat.ENCODING_PCM_16BIT);
            record = new AudioRecord.Builder()
                .setAudioFormat(format)
                .setBufferSizeInBytes(Math.max(min, CHUNK * CHANNELS * 2 * 4))
                .setAudioPlaybackCaptureConfig(config)
                .build();
            if (record.getState() != AudioRecord.STATE_INITIALIZED) throw new IllegalStateException(W.t("Android не відкрив звук програми"));
            record.startRecording();
            running = true;
            problem = "";
            thread = new Thread(SoundTap::loop, "slovo-sound");
            thread.setPriority(Thread.MAX_PRIORITY);
            thread.start();
            changed();
        } catch (Throwable e) {
            stop();
            failed(W.t("звук не вдалося взяти: ") + e.getMessage());
        }
    }

    static synchronized void stop() {
        running = false;
        Thread t = thread;
        thread = null;
        if (t != null) {
            try { t.join(500); } catch (InterruptedException ignored) { }
        }
        try { if (record != null) record.stop(); } catch (Throwable ignored) { }
        try { if (record != null) record.release(); } catch (Throwable ignored) { }
        record = null;
        try { if (projection != null) projection.stop(); } catch (Throwable ignored) { }
        projection = null;
        changed();
    }

    private static void loop() {
        int bytes = CHUNK * CHANNELS * 2;
        ByteBuffer buf = ByteBuffer.allocateDirect(bytes).order(ByteOrder.nativeOrder());
        byte[] pcm = new byte[bytes];
        long chunkUs = CHUNK * 1_000_000L / RATE;
        while (running) {
            AudioRecord r = record;
            if (r == null) break;
            int got = 0;
            while (got < bytes && running) {
                int n = r.read(pcm, got, bytes - got);
                if (n < 0) {
                    failed(W.t("звук програми обірвався"));
                    running = false;
                    break;
                }
                got += n;
            }
            if (got < bytes) break;
            // Мітка — коли цей шматок почав звучати: зараз мінус його тривалість.
            long ptsUs = System.nanoTime() / 1000 - chunkUs;
            buf.clear();
            buf.put(pcm);
            buf.flip();
            dump(pcm);
            for (int i = 0; i + 1 < bytes; i += 8) {
                int v = Math.abs((short) ((pcm[i] & 0xFF) | (pcm[i + 1] << 8)));
                if (v > peakNow) peakNow = v;
            }
            if (++peakChunks >= 50) {
                peak = peakNow;
                peakNow = 0;
                peakChunks = 0;
            }
            chunks++;
            Ndi.audio(buf, RATE, CHANNELS, CHUNK);
            buf.position(0);
            LiveStream.audio(buf, bytes, ptsUs);
        }
    }

    // MARK: Перевірка на стенді (probe sound:dump)

    private static java.io.FileOutputStream dumpTo;
    private static long dumpUntil;

    /// Записати сирий звук наступних 5 с у файл (лише для перевірки на стенді).
    static void dumpStart(java.io.File file) {
        try {
            dumpTo = new java.io.FileOutputStream(file);
            dumpUntil = System.currentTimeMillis() + 5000;
        } catch (Exception ignored) { }
    }

    private static void dump(byte[] pcm) {
        java.io.FileOutputStream out = dumpTo;
        if (out == null) return;
        try {
            out.write(pcm);
            if (System.currentTimeMillis() > dumpUntil) {
                dumpTo = null;
                out.close();
            }
        } catch (Exception ignored) { }
    }

    private static void changed() {
        main.post(() -> {
            if (onChange != null) onChange.run();
        });
    }
}
