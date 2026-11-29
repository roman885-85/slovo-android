package ua.church.slovo.android;

import android.content.Context;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.view.Surface;

import java.util.ArrayList;

/// Програвач відео й звуку — один на всю програму.
///
/// Грає файли з пристрою (content://, file://) і мережеві потоки (http, HLS).
/// Картинку віддає головному виводу зали (`HallLayout`), звук — динаміку
/// пристрою. Ролики YouTube — через yt-dlp цим самим програвачем (YtDlp: повна
/// картинка в NDI, потоці й на екранах), а коли так не вийшло — вбудованим
/// програвачем YouTube у шарі зали; тут тоді лише його стан.
final class Media implements MediaPlayer.OnPreparedListener, MediaPlayer.OnCompletionListener,
    MediaPlayer.OnErrorListener, MediaPlayer.OnVideoSizeChangedListener {

    static final Media I = new Media();

    interface Listener { void onMedia(); }

    private final ArrayList<Listener> listeners = new ArrayList<>();
    private final Handler main = new Handler(Looper.getMainLooper());

    private MediaPlayer mp;
    private Context app;
    String uri = "";
    String title = "";
    boolean isVideo;
    boolean prepared;
    private boolean wantPlay;
    int videoW, videoH;
    String error = "";
    /// Що робити, коли доріжка скінчилась (наступна, повтор) — ставить власник списку.
    Runnable onEnd;

    private Surface surface;
    private Object surfaceOwner;
    private float volume = 1f;
    private float ramp = 1f;
    private Runnable ramping;

    // YouTube
    boolean youtube;
    String ytId = "";
    volatile double ytPos, ytDur;
    double ytStart;
    private int ytState = -1;
    /// Ролик YouTube іде через yt-dlp нашим програвачем (картинка — як відео з файла), а не вбудованим.
    boolean ytStream;
    /// Чим грає ролик: «yt-dlp · 720p» або чому вбудований програвач YouTube — для панелі медіа.
    String ytVia = "";
    private int ytTicket;
    /// Потік від yt-dlp уже є, програвач його відкриває (інше чекання й інша причина, якщо не вийде).
    private boolean ytOpening;

    /// Стан програвача YouTube (для перевірок): −1 не почато, 0 кінець, 1 грає, 2 пауза, 3 буферизація, 5 готовий.
    int youtubeState() { return ytState; }

    private Media() { }

    void init(Context context) {
        app = context.getApplicationContext();
        volume = Prefs.i("volume", 100) / 100f;
    }

    void add(Listener l) { if (!listeners.contains(l)) listeners.add(l); }
    void remove(Listener l) { listeners.remove(l); }

    private void changed() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post(this::changed);
            return;
        }
        for (Listener l : new ArrayList<>(listeners)) l.onMedia();
    }

    // MARK: Файли й потоки

    /// Відкрити файл чи потік. `video` — показувати картинку в залі.
    void open(String address, String name, boolean video, boolean autoplay) {
        stop();
        title = name == null ? "" : name;
        isVideo = video;
        wantPlay = autoplay;
        error = "";
        startPlayer(address, null);
        changed();
    }

    private void startPlayer(String address, java.util.Map<String, String> headers) {
        uri = address;
        try {
            mp = new MediaPlayer();
            mp.setAudioStreamType(AudioManager.STREAM_MUSIC);
            mp.setOnPreparedListener(this);
            mp.setOnCompletionListener(this);
            mp.setOnErrorListener(this);
            mp.setOnVideoSizeChangedListener(this);
            if (address.startsWith("/")) mp.setDataSource(address);
            else if (headers != null && !headers.isEmpty()) mp.setDataSource(app, Uri.parse(address), headers);
            else mp.setDataSource(app, Uri.parse(address));
            if (surface != null && isVideo) mp.setSurface(surface);
            mp.prepareAsync();
        } catch (Exception e) {
            error = String.valueOf(e.getMessage());
            release();
            if (ytStream) main.post(() -> embed(W.t("програвач не відкрив потік yt-dlp")));
        }
    }

    @Override
    public void onPrepared(MediaPlayer player) {
        if (player != mp) return;
        prepared = true;
        videoW = player.getVideoWidth();
        videoH = player.getVideoHeight();
        if (ytStream) {
            try {
                if (ytStart > 0) player.seekTo((int) (ytStart * 1000));
            } catch (Exception ignored) { }
            ytVia = "yt-dlp" + (videoH > 0 ? " · " + videoH + "p" : "");
        }
        applyVolume();
        if (wantPlay) startWithFade();
        fitHall();
        changed();
    }

    @Override
    public void onCompletion(MediaPlayer player) {
        if (player != mp || !prepared) return;
        changed();
        Runnable next = onEnd;
        if (next != null) main.post(next);
    }

    @Override
    public boolean onError(MediaPlayer player, int what, int extra) {
        if (player != mp) return true;
        if (ytStream) {
            // Потік yt-dlp урвався чи не відкрився — ролик далі вбудованим програвачем YouTube, з того самого місця.
            int at = position();
            if (at > 0) ytStart = at / 1000.0;
            YtDlp.forget(ytId);
            YtDlp.suspect();
            embed(W.f("потік yt-dlp не грає (MediaPlayer %d/%d)", what, extra));
            return true;
        }
        error = "MediaPlayer " + what + "/" + extra;
        release();
        changed();
        return true;
    }

    @Override
    public void onVideoSizeChanged(MediaPlayer player, int width, int height) {
        videoW = width;
        videoH = height;
        // HLS називає розмір картинки вже після «готовий» — тоді й підпис «yt-dlp · 720p».
        if (ytStream && height > 0) ytVia = "yt-dlp · " + height + "p";
        fitHall();
    }

    private void fitHall() {
        HallLayout h = HallLayout.primary();
        if (h != null) h.post(h::fitVideo);
    }

    private void release() {
        if (ramping != null) main.removeCallbacks(ramping);
        ramping = null;
        if (mp != null) {
            try { mp.release(); } catch (Exception ignored) { }
        }
        mp = null;
        prepared = false;
    }

    /// Зупинити й закрити все — і файл, і YouTube.
    void stop() {
        release();
        if (youtube) HallLayout.youtube("player.stopVideo()");
        youtube = false;
        ytStream = false;
        ytOpening = false;
        ytVia = "";
        ytTicket++;
        ytId = "";
        ytPos = ytDur = ytStart = 0;
        ytState = -1;
        uri = "";
        title = "";
        isVideo = false;
        wantPlay = false;
        videoW = videoH = 0;
        changed();
    }

    boolean loaded() { return youtube || mp != null; }

    boolean playing() {
        if (youtube) return ytState == 1 || ytState == 3;
        try {
            return mp != null && prepared && mp.isPlaying();
        } catch (Exception e) {
            return false;
        }
    }

    void play() {
        if (youtube) {
            HallLayout.youtube("player.playVideo()");
            return;
        }
        wantPlay = true;
        if (mp != null && prepared) startWithFade();
        changed();
    }

    void pause() {
        if (youtube) {
            HallLayout.youtube("player.pauseVideo()");
            return;
        }
        wantPlay = false;
        if (mp == null || !prepared) return;
        if (Prefs.b("mediaFade", true) && playing()) {
            fade(0f, () -> {
                try { if (mp != null) mp.pause(); } catch (Exception ignored) { }
                changed();
            });
        } else {
            try { mp.pause(); } catch (Exception ignored) { }
            changed();
        }
    }

    void toggle() {
        if (playing()) pause(); else play();
    }

    private void startWithFade() {
        try {
            if (Prefs.b("mediaFade", true)) {
                ramp = 0f;
                applyVolume();
                mp.start();
                fade(1f, null);
            } else {
                ramp = 1f;
                applyVolume();
                mp.start();
            }
        } catch (Exception e) {
            error = String.valueOf(e.getMessage());
        }
        changed();
    }

    /// Плавно довести гучність до `target` за ~0,5 с — «з ефектом» замість клацання.
    private void fade(float target, Runnable done) {
        if (ramping != null) main.removeCallbacks(ramping);
        ramping = new Runnable() {
            @Override
            public void run() {
                float step = 0.1f;
                ramp = target > ramp ? Math.min(target, ramp + step) : Math.max(target, ramp - step);
                applyVolume();
                if (Math.abs(ramp - target) < 0.001f) {
                    ramping = null;
                    if (done != null) done.run();
                    if (target == 0f) ramp = 1f;
                } else {
                    main.postDelayed(this, 45);
                }
            }
        };
        main.post(ramping);
    }

    private void applyVolume() {
        try {
            if (mp != null) mp.setVolume(volume * ramp, volume * ramp);
        } catch (Exception ignored) { }
    }

    int volumePercent() { return Math.round(volume * 100); }

    void setVolume(int percent) {
        volume = Math.max(0, Math.min(100, percent)) / 100f;
        Prefs.put("volume", Math.round(volume * 100));
        applyVolume();
        if (youtube) HallLayout.youtube("player.setVolume(" + Math.round(volume * 100) + ")");
    }

    /// Місце відтворення й тривалість, мс.
    int position() {
        if (youtube) return (int) (ytPos * 1000);
        try {
            return mp != null && prepared ? mp.getCurrentPosition() : 0;
        } catch (Exception e) {
            return 0;
        }
    }

    int duration() {
        if (youtube) return (int) (ytDur * 1000);
        try {
            return mp != null && prepared ? Math.max(0, mp.getDuration()) : 0;
        } catch (Exception e) {
            return 0;
        }
    }

    void seekTo(int ms) {
        if (youtube) {
            HallLayout.youtube("player.seekTo(" + (ms / 1000.0) + ", true)");
            ytPos = ms / 1000.0;
            return;
        }
        try {
            if (mp != null && prepared) mp.seekTo(Math.max(0, ms));
        } catch (Exception ignored) { }
        changed();
    }

    // MARK: Картинка відео

    void setSurface(Surface s, Object owner) {
        if (surface == s) return;
        surface = s;
        surfaceOwner = owner;
        try {
            if (mp != null) mp.setSurface(s);
        } catch (Exception ignored) { }
    }

    void releaseSurface(Object owner) {
        if (surfaceOwner != owner) return;
        surface = null;
        surfaceOwner = null;
        try {
            if (mp != null) mp.setSurface(null);
        } catch (Exception ignored) { }
    }

    // MARK: YouTube

    /// Ролик YouTube у залі: через yt-dlp нашим програвачем, коли можна; інакше (чи не встиг за
    /// YtDlp.WAIT_MS, чи потік не відкрився) — вбудованим програвачем YouTube у шарі зали.
    void openYoutube(String id, String name, double startAt) {
        stop();
        error = "";
        ytId = id;
        title = name == null ? "" : name;
        ytStart = startAt;
        ytPos = startAt;
        isVideo = true;
        if (!YtDlp.usable()) {
            embed(YtDlp.whyNot());
            return;
        }
        ytStream = true;
        wantPlay = true;
        final int ticket = ytTicket;
        YtDlp.Stream ready = YtDlp.cached(id);
        if (ready != null) {
            playStream(ready);
        } else {
            ytVia = W.t("yt-dlp дістає ролик…");
            YtDlp.resolve(id, (stream, problem) -> {
                if (ticket != ytTicket || !ytStream) return;
                if (stream != null) playStream(stream);
                else embed(W.f("yt-dlp: %s", problem));
            });
        }
        // Зал не має стояти чорним: yt-dlp не встиг чи програвач не відкрив потік — вбудований програвач,
        // а yt-dlp дошукує в фоні для наступного разу.
        main.postDelayed(() -> {
            if (ticket == ytTicket && ytStream && !ytOpening) embed(W.f("yt-dlp не встиг за %d с", YtDlp.WAIT_MS / 1000));
        }, YtDlp.WAIT_MS);
        changed();
        Stage.changed();
    }

    private void playStream(YtDlp.Stream s) {
        release();
        if (title.isEmpty()) title = s.title;
        ytVia = W.t("yt-dlp: відкриваю потік…");
        ytOpening = true;
        final int ticket = ytTicket;
        main.postDelayed(() -> {
            if (ticket == ytTicket && ytStream && !prepared) {
                YtDlp.forget(ytId);
                embed(W.f("потік yt-dlp не відкрився за %d с", YtDlp.OPEN_MS / 1000));
            }
        }, YtDlp.OPEN_MS);
        startPlayer(s.url, s.headers);
        changed();
        Stage.changed();
    }

    /// Ролик — вбудованим програвачем YouTube (шар зали); `why` — чому не через yt-dlp.
    private void embed(String why) {
        if (ytId.isEmpty()) return;
        release();
        ytStream = false;
        ytOpening = false;
        ytTicket++;
        youtube = true;
        ytPos = ytStart;
        ytVia = why == null || why.isEmpty() ? W.t("вбудований програвач YouTube") : W.f("вбудований програвач YouTube — %s", why);
        android.util.Log.i("SlovoYtDlp", "embed " + ytId + ": " + why);
        changed();
        Stage.changed();
    }

    /// Чи показує зал цей слайд YouTube нашим програвачем (як відео з файла). Ще до відкриття ролика
    /// (зал оновлюється раніше, ніж панель відкриє ролик) — так, якщо yt-dlp готовий: інакше на мить
    /// завантажився б вбудований програвач.
    static boolean streamShown(Slide s) {
        if (s == null || s.kind != Slide.YOUTUBE) return false;
        Media m = I;
        if (s.youtube.equals(m.ytId)) return m.ytStream;
        return YtDlp.usable();
    }

    /// Ролик YouTube у залі — будь-яким програвачем.
    boolean onYoutube() { return youtube || ytStream; }

    /// Стан програвача YouTube: −1 не почато, 0 кінець, 1 грає, 2 пауза, 3 буферизація.
    void youtubeState(int value) {
        main.post(() -> {
            if (!youtube) return;
            boolean ended = value == 0 && ytState != 0;
            ytState = value;
            if (value == 1) {
                error = "";
                HallLayout.youtube("player.setVolume(" + Math.round(volume * 100) + ")");
            }
            changed();
            if (ended && onEnd != null) onEnd.run();
        });
    }

    void youtubeError(int value) {
        main.post(() -> {
            if (!youtube) return;
            // 100 — ролик вилучено; 101/150 — власник заборонив вбудовування; 5 — помилка програвача.
            error = "YouTube " + value;
            changed();
        });
    }
}
