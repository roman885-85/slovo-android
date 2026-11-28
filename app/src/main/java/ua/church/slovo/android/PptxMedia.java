package ua.church.slovo.android;

import android.graphics.Bitmap;
import android.media.AudioAttributes;
import android.media.MediaMetadataRetriever;
import android.media.MediaPlayer;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Surface;

import java.io.File;

/// Звук чи ролик зі слайда презентації: свій MediaPlayer (програвач вкладки «Медіа» цим не займається), кадри
/// відео — через `VideoTap`.
///
/// Як на Mac (EmbeddedMedia): гучність слайда (`vol`) множиться на гучність програми; обрізка `p14:trim`, плавні
/// вхід і вихід `p14:fade`, повтор (`repeatCount="indefinite"`), «без звуку» (`mute`). Усе робиться з головного
/// потоку. MediaPlayer не вміє зупинятися в заданому місці, тож кінець обрізки стежиться таймером (кожні 80 мс).
final class PptxMedia implements MediaPlayer.OnPreparedListener, MediaPlayer.OnCompletionListener, MediaPlayer.OnErrorListener {

    private final Handler main = new Handler(Looper.getMainLooper());
    private final MediaPlayer player = new MediaPlayer();
    private final Pptx.Embed info;
    private final PptxFx.MediaNode node;
    private final float master;
    private VideoTap tap;
    private boolean prepared, wantPlay, released, playing;
    private double startAt;
    private long startedAt;
    /// Скільки слайдів іще лишилось звучати (`numSld`): на кожному новому слайді зменшується.
    int slidesLeft;
    final boolean hasVideo;
    String problem = "";

    private final Runnable watch = new Runnable() {
        @Override
        public void run() {
            if (released) return;
            tick();
            main.postDelayed(this, 80);
        }
    };

    /// Чому останній файл не відкрився (для перевірок і журналу).
    static volatile String failure = "";

    /// `null`, коли файл не відкрився.
    static PptxMedia open(File file, Pptx.Embed info, PptxFx.MediaNode node) {
        try {
            return new PptxMedia(file, info, node);
        } catch (Throwable e) {
            failure = e.toString();
            android.util.Log.w("SlovoPptx", "вставлений файл не відкрився: " + e);
            return null;
        }
    }

    String diag() {
        VideoTap t = tap;
        return (hasVideo ? "відео" : "звук") + (prepared ? " готове" : " не готове") + (playing ? ", грає" : ", не грає") + ", позиція " + Math.round(position() * 10) / 10.0
            + (t == null ? "" : ", кадрів від відео " + t.available() + ", намальовано " + t.frames() + (t.problem.isEmpty() ? "" : ", збій: " + t.problem));
    }

    private PptxMedia(File file, Pptx.Embed info, PptxFx.MediaNode node) throws Exception {
        this.info = info;
        this.node = node;
        this.master = Prefs.i("volume", 100) / 100f;
        hasVideo = info.video;
        slidesLeft = Math.max(1, node == null ? 1 : node.slides);
        player.setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(info.video ? AudioAttributes.CONTENT_TYPE_MOVIE : AudioAttributes.CONTENT_TYPE_MUSIC).build());
        player.setOnPreparedListener(this);
        player.setOnCompletionListener(this);
        player.setOnErrorListener(this);
        if (info.video) {
            // Кадри потрібні картинкою розміру ролика (але не більше 960 по довшій стороні — далі їх усе одно стискають до рамки).
            int w = 960, h = 540;
            MediaMetadataRetriever retriever = new MediaMetadataRetriever();
            try {
                retriever.setDataSource(file.getPath());
                int vw = Integer.parseInt(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH));
                int vh = Integer.parseInt(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT));
                String turn = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION);
                if (turn != null && (turn.equals("90") || turn.equals("270"))) {
                    int swap = vw;
                    vw = vh;
                    vh = swap;
                }
                float k = Math.min(1f, 960f / Math.max(vw, vh));
                w = Math.round(vw * k);
                h = Math.round(vh * k);
            } catch (Throwable ignored) {
            } finally {
                try { retriever.release(); } catch (Throwable ignored) { }
            }
            tap = new VideoTap(w, h);
            Surface surface = tap.surface();
            if (surface == null) {
                problem = "відеокарта не дала поверхні: " + tap.problem;
                tap.release();
                tap = null;
            } else {
                player.setSurface(surface);
            }
        }
        player.setDataSource(file.getPath());
        player.prepareAsync();
        applyVolume(1f);
    }

    @Override
    public void onPrepared(MediaPlayer mp) {
        if (released) return;
        prepared = true;
        if (wantPlay) begin();
    }

    @Override
    public void onCompletion(MediaPlayer mp) {
        if (released) return;
        if (node != null && node.loops) {
            restart();
        } else {
            playing = false;
        }
    }

    @Override
    public boolean onError(MediaPlayer mp, int what, int extra) {
        problem = "MediaPlayer " + what + "/" + extra;
        playing = false;
        return true;
    }

    boolean isPlaying() {
        if (released) return false;
        if (!prepared) return wantPlay;
        try {
            return playing && player.isPlaying();
        } catch (Throwable e) {
            return false;
        }
    }

    /// Поточна позиція в секундах від початку файла.
    double position() {
        try {
            return prepared && !released ? player.getCurrentPosition() / 1000.0 : startAt;
        } catch (Throwable e) {
            return 0;
        }
    }

    /// `playFrom(offset)`: з початку відрізка плюс зсув.
    void play(double offsetSeconds) {
        if (released) return;
        startAt = Math.max(0, info.trimStart + offsetSeconds);
        wantPlay = true;
        if (prepared) begin();
    }

    /// Підготовлений ролик щойно став: почати з потрібного місця.
    private void begin() {
        try {
            if (startAt > 0.01) player.seekTo((int) Math.round(startAt * 1000));
            player.start();
            playing = true;
            startedAt = SystemClock.uptimeMillis();
            applyVolume(info.fadeIn > 0.01 ? 0f : 1f);
            main.removeCallbacks(watch);
            main.post(watch);
        } catch (Throwable e) {
            problem = String.valueOf(e);
        }
    }

    private void restart() {
        try {
            player.seekTo((int) Math.round(info.trimStart * 1000));
            player.start();
            playing = true;
            startedAt = SystemClock.uptimeMillis();
        } catch (Throwable e) {
            problem = String.valueOf(e);
        }
    }

    void resume() {
        if (released) return;
        wantPlay = true;
        if (!prepared) return;
        try {
            player.start();
            playing = true;
            main.removeCallbacks(watch);
            main.post(watch);
        } catch (Throwable e) {
            problem = String.valueOf(e);
        }
    }

    void pause() {
        wantPlay = false;
        if (released || !prepared) return;
        try {
            if (player.isPlaying()) player.pause();
        } catch (Throwable ignored) {
        }
        playing = false;
    }

    void togglePause() {
        if (isPlaying()) pause();
        else resume();
    }

    void stop() {
        if (released) return;
        released = true;
        main.removeCallbacks(watch);
        try { player.setOnCompletionListener(null); } catch (Throwable ignored) { }
        try { player.reset(); } catch (Throwable ignored) { }
        try { player.release(); } catch (Throwable ignored) { }
        if (tap != null) tap.release();
        tap = null;
        playing = false;
    }

    /// Кадр ролика; `null` — звук чи відео ще не дало жодного.
    Bitmap frame() {
        VideoTap t = tap;
        return t == null ? null : t.frame();
    }

    long frames() { return tap == null ? 0 : tap.frames(); }

    /// Кінець обрізки, повтор і плавні вхід та вихід звуку.
    private void tick() {
        if (!prepared || !playing) return;
        try {
            double now = player.getCurrentPosition() / 1000.0;
            double end = info.trimEnd > 0 ? info.trimEnd : -1;
            if (end > 0 && now >= end - 0.02) {
                if (node != null && node.loops) restart();
                else {
                    player.pause();
                    playing = false;
                }
                return;
            }
            float factor = 1f;
            if (info.fadeIn > 0.01) factor = Math.min(factor, (float) Math.min(1.0, (SystemClock.uptimeMillis() - startedAt) / 1000.0 / info.fadeIn));
            if (info.fadeOut > 0.01) {
                double left = (end > 0 ? end : player.getDuration() / 1000.0) - now;
                if (left < info.fadeOut) factor = Math.min(factor, (float) Math.max(0, left / info.fadeOut));
            }
            applyVolume(factor);
        } catch (Throwable ignored) {
        }
    }

    private void applyVolume(float factor) {
        float v = node != null && node.muted ? 0f : (float) ((node == null ? 1 : node.volume) * master) * factor;
        try {
            player.setVolume(v, v);
        } catch (Throwable ignored) {
        }
    }
}
