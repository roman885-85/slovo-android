package ua.church.slovo.android;

import android.content.Context;
import android.net.ConnectivityManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.cert.Certificate;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.zip.GZIPInputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/// Ролики YouTube через yt-dlp — як у «Слові» для Mac (YouTubeResolver, YouTubeToolUpdater).
///
/// yt-dlp (github.com/yt-dlp/yt-dlp, вільна, Unlicense) дістає прямі доріжки ролика, і він іде НАШИМ
/// програвачем, як відео з файла: повною картинкою в залі, на екрані по кабелю, у NDI, потоці й приймачах,
/// без обмежень вбудованого програвача (помилки 150/101, «відео недоступне», чорне в NDI).
/// Немає yt-dlp, він не впорався чи наш програвач не відкрив потік — ролик сам іде вбудованим програвачем
/// YouTube (Media.openYoutube → embed), з того самого місця.
///
/// Що потрібно і звідки:
///   • Python — офіційна збірка python.org для Android (3.14, arm64 і x86_64). Програма завантажує її сама
///     (≈ 23 МБ, один раз, через Wi-Fi), звіряє суму SHA-256 (вписана тут) і розпаковує в теку даних.
///     Виконувати Android дозволяє лише файли з пакета, тому в пакеті — запускач `libslovopy.so`
///     (native/slovo_python.c), що відкриває libpython звідси.
///   • yt-dlp — своя копія, яку програма ОНОВЛЮЄ САМА: раз на добу (у фоні, через Wi-Fi) звіряє з останнім
///     випуском сховища yt-dlp; новіший — завантажує, звіряє SHA-256 з `SHA2-256SUMS` того самого випуску й
///     підміняє. YouTube міняється щотижня, і старий yt-dlp перестає діставати ролики. Невдача з роликом —
///     звірка позачергово (не частіше ніж раз на годину).
///   • QuickJS-ng — рушій JavaScript у пакеті (`libqjs.so`): без нього yt-dlp з листопада 2025 YouTube не відкриває.
///
/// Потік: свої HLS-доріжки YouTube (картинка H.264 потрібної висоти + окремий звук) — збірним плейлистом
/// з нашого сервера (`/ytplay.m3u8`), MediaPlayer Android грає таку пару сам; трансляції — їхнім HLS;
/// інакше — склеєний формат (360p зі звуком).
final class YtDlp {

    private YtDlp() { }

    // MARK: Що й звідки

    static final String PY_VERSION = "3.14.10";
    private static final String PY_LIB = "libpython3.14.so";
    private static final String PY_STDLIB = "python3.14";
    /// ABI Android → архітектура в назві файла python.org → SHA-256 архіву python-3.14.10-<арх>-linux-android.tar.gz.
    private static final String[][] PY = {
        {"arm64-v8a", "aarch64", "423c80b957330cf0ebb92b9b20f2294c292144a441bdb0ceb8c69d14928e569b"},
        {"x86_64", "x86_64", "6ebda1fc3f28efc5861cad397254e8ce5d81ba4f83a3cb6a0c124c3826a0e14c"},
    };
    private static final String RELEASES = "https://github.com/yt-dlp/yt-dlp/releases";
    private static final String AGENT = "Slovo-Android-ytdlp/1";
    /// Скільки чекати yt-dlp, поки зал чорний: далі — вбудований програвач, а yt-dlp дошукує для наступного разу.
    static final int WAIT_MS = 15_000;
    /// Скільки чекати, поки наш програвач відкриє готовий потік (HLS) — далі теж вбудований програвач.
    static final int OPEN_MS = 20_000;

    static boolean enabled() { return Prefs.b("ytdlpOn", true); }
    static boolean autoUpdate() { return Prefs.b("ytdlpAuto", true); }

    private static final Handler main = new Handler(Looper.getMainLooper());
    private static final ExecutorService work = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "slovo-ytdlp");
        t.setDaemon(true);
        return t;
    });
    private static final ExecutorService resolver = Executors.newFixedThreadPool(2, r -> {
        Thread t = new Thread(r, "slovo-ytdlp-run");
        t.setDaemon(true);
        return t;
    });

    // MARK: Стан

    /// Що зараз робимо («Завантажую Python… 40 %») — порожньо, коли нічого.
    static volatile String busy = "";
    /// Остання звірка/помилка — для рядка стану в налаштуваннях.
    private static volatile String note = "";
    private static final List<Runnable> listeners = new ArrayList<>();

    static synchronized void listen(Runnable r) { if (!listeners.contains(r)) listeners.add(r); }

    private static void changed() {
        main.post(() -> {
            List<Runnable> copy;
            synchronized (YtDlp.class) { copy = new ArrayList<>(listeners); }
            for (Runnable r : copy) r.run();
        });
    }

    private static File home() { return App.dir("ytdlp"); }
    private static File pyHome() { return new File(home(), "python"); }
    private static File pyLibDir() { return new File(pyHome(), "lib"); }
    private static File tool() { return new File(home(), "yt-dlp"); }
    private static File nativeDir() { return new File(App.I.getApplicationInfo().nativeLibraryDir); }
    private static File launcher() { return new File(nativeDir(), "libslovopy.so"); }
    private static File qjs() { return new File(nativeDir(), "libqjs.so"); }

    private static String[] pyEntry() {
        if (Build.VERSION.SDK_INT < 24) return null;
        for (String abi : Build.SUPPORTED_ABIS) {
            for (String[] p : PY) if (p[0].equals(abi)) return p;
        }
        return null;
    }

    /// Чи цей пристрій узагалі може (64-бітний процесор, Android 7+, запускачі в пакеті).
    static boolean supported() { return pyEntry() != null && launcher().exists() && qjs().exists(); }

    static boolean pythonReady() {
        File mark = new File(pyHome(), "slovo-python.txt");
        return mark.exists() && PY_VERSION.equals(read(mark).trim()) && new File(pyLibDir(), PY_LIB).exists();
    }

    static String toolVersion() {
        File v = new File(tool(), "slovo-version.txt");
        return v.exists() ? read(v).trim() : "";
    }

    static boolean ready() { return supported() && pythonReady() && !toolVersion().isEmpty(); }

    /// Чи йти через yt-dlp зараз: увімкнено, усе на місці.
    static boolean usable() { return enabled() && ready(); }

    /// Чому ролик іде вбудованим програвачем (для панелі медіа й налаштувань).
    static String whyNot() {
        if (!enabled()) return W.t("yt-dlp вимкнено в налаштуваннях");
        if (!supported()) return W.t("yt-dlp на цьому пристрої не працює (потрібні 64-бітний процесор і Android 7+)");
        if (!busy.isEmpty()) return busy;
        if (!pythonReady()) return W.t("yt-dlp ще не встановлено — завантажиться через Wi-Fi (≈ 25 МБ)");
        if (toolVersion().isEmpty()) return W.t("yt-dlp ще не завантажено");
        return "";
    }

    /// Рядок стану для налаштувань.
    static String status() {
        if (!supported()) return W.t("недоступно на цьому пристрої — ролики грає вбудований програвач YouTube");
        StringBuilder b = new StringBuilder();
        if (!busy.isEmpty()) b.append(busy);
        else if (ready()) b.append("yt-dlp ").append(toolVersion()).append(" · Python ").append(PY_VERSION);
        else b.append(whyNot());
        if (!note.isEmpty()) b.append(" · ").append(note);
        return b.toString();
    }

    // MARK: Встановлення й оновлення

    /// Під час запуску й час від часу: Python немає — поставити (через Wi-Fi); yt-dlp — звірити раз на добу.
    static void tick(Context context) {
        if (!enabled() || !supported()) return;
        boolean wifi = unmetered(context);
        boolean due = System.currentTimeMillis() - Prefs.l("ytdlpChecked", 0) > 24 * 3600_000L;
        if (!wifi) return;
        if (!pythonReady() || toolVersion().isEmpty() || autoUpdate() && due) maintain(false);
    }

    /// «Перевірити й оновити зараз» (будь-яка мережа).
    static void checkNow() { maintain(true); }

    /// Ролик не вийшов — може, YouTube змінився, а новий yt-dlp уже є: звірити позачергово (раз на годину).
    static void suspect() {
        if (!autoUpdate() || System.currentTimeMillis() - Prefs.l("ytdlpChecked", 0) < 3600_000L) return;
        maintain(false);
    }

    private static volatile boolean running;

    private static void maintain(boolean manual) {
        if (running || !supported()) return;
        running = true;
        work.execute(() -> {
            try {
                if (!pythonReady()) installPython();
                updateTool(manual);
            } catch (Exception e) {
                note = W.f("не вдалося: %s", String.valueOf(e.getMessage()));
                log("ytdlp: " + e);
            } finally {
                busy = "";
                running = false;
                changed();
            }
        });
    }

    private static void log(String text) { android.util.Log.i("SlovoYtDlp", text); }

    private static void say(String text) {
        busy = text;
        changed();
    }

    private static void installPython() throws Exception {
        String[] entry = pyEntry();
        if (entry == null) throw new Exception(W.t("немає збірки Python для цього процесора"));
        String name = "python-" + PY_VERSION + "-" + entry[1] + "-linux-android.tar.gz";
        String url = "https://www.python.org/ftp/python/" + PY_VERSION + "/" + name;
        File archive = new File(App.I.getCacheDir(), name);
        say(W.f("Завантажую Python %s…", PY_VERSION));
        download(url, archive, W.f("Завантажую Python %s…", PY_VERSION));
        if (!entry[2].equalsIgnoreCase(sha256(archive))) {
            //noinspection ResultOfMethodCallIgnored
            archive.delete();
            throw new Exception(W.t("сума SHA-256 Python не збігається — файл пошкоджено"));
        }
        say(W.t("Розпаковую Python…"));
        File tmp = new File(home(), "python.part");
        deleteTree(tmp);
        untarPython(archive, tmp);
        write(new File(tmp, "slovo-python.txt"), PY_VERSION);
        deleteTree(pyHome());
        if (!tmp.renameTo(pyHome())) throw new Exception(W.t("не вдалося перейменувати теку Python"));
        //noinspection ResultOfMethodCallIgnored
        archive.delete();
        log("ytdlp: Python " + PY_VERSION + " встановлено");
    }

    private static void updateTool(boolean manual) throws Exception {
        if (!manual && !toolVersion().isEmpty() && !autoUpdate()) return;
        say(W.t("Звіряю yt-dlp з GitHub…"));
        String latest = latestTag();
        String current = toolVersion();
        String stamp = new SimpleDateFormat("dd.MM HH:mm", Locale.ROOT).format(new Date());
        if (!current.isEmpty() && Updates.compare(current, latest) >= 0) {
            note = W.f("найновіший (перевірено %s)", stamp);
            Prefs.put("ytdlpChecked", System.currentTimeMillis());
            return;
        }
        say(W.f("Завантажую yt-dlp %s…", latest));
        File zipapp = new File(App.I.getCacheDir(), "yt-dlp-" + latest);
        String base = RELEASES + "/download/" + latest + "/";
        download(base + "yt-dlp", zipapp, W.f("Завантажую yt-dlp %s…", latest));
        String sums = new String(fetch(base + "SHA2-256SUMS"), StandardCharsets.UTF_8);
        String want = "";
        for (String line : sums.split("\n")) {
            String[] parts = line.trim().split("\\s+");
            if (parts.length == 2 && parts[1].equals("yt-dlp")) want = parts[0];
        }
        if (want.isEmpty() || !want.equalsIgnoreCase(sha256(zipapp))) {
            //noinspection ResultOfMethodCallIgnored
            zipapp.delete();
            throw new Exception(W.t("сума SHA-256 yt-dlp не збігається з SHA2-256SUMS"));
        }
        File tmp = new File(home(), "yt-dlp.part");
        deleteTree(tmp);
        unzipApp(zipapp, tmp);
        // Zipapp yt-dlp: зверху __main__.py, поруч пакет yt_dlp — запускаємо саму теку (python <тека>).
        if (!new File(tmp, "__main__.py").exists() || !new File(tmp, "yt_dlp/__init__.py").exists()) {
            throw new Exception(W.t("у yt-dlp немає __main__.py і yt_dlp"));
        }
        write(new File(tmp, "slovo-version.txt"), latest);
        deleteTree(tool());
        if (!tmp.renameTo(tool())) throw new Exception(W.t("не вдалося перейменувати теку yt-dlp"));
        //noinspection ResultOfMethodCallIgnored
        zipapp.delete();
        Prefs.put("ytdlpChecked", System.currentTimeMillis());
        note = current.isEmpty() ? W.f("завантажено %s", stamp) : W.f("оновлено з %s (%s)", current, stamp);
        log("ytdlp: yt-dlp " + latest);
        synchronized (cache) { cache.clear(); }
        // Перший запуск компілює модулі Python (__pycache__) — зробити це зараз, а не коли чекає зал.
        say(W.t("Готую yt-dlp до першого ролика…"));
        try {
            run(new String[] {tool().getAbsolutePath(), "--version"}, 120);
        } catch (Exception ignored) {
            // не завадить: скомпілює при першому ролику
        }
    }

    /// Останній випуск — з переадресації сторінки «latest» (без API GitHub і його обмежень).
    private static String latestTag() throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(RELEASES + "/latest").openConnection();
        c.setInstanceFollowRedirects(false);
        c.setConnectTimeout(20_000);
        c.setReadTimeout(20_000);
        c.setRequestProperty("User-Agent", AGENT);
        try {
            String location = c.getHeaderField("Location");
            int mark = location == null ? -1 : location.lastIndexOf("/tag/");
            if (mark < 0) throw new Exception(W.t("GitHub не назвав останній випуск yt-dlp"));
            return location.substring(mark + 5).trim();
        } finally {
            c.disconnect();
        }
    }

    // MARK: Отримати потік

    /// Що грати: адреса, назва, заголовки запиту (адреси доріжок прив'язані до того, хто питав).
    static final class Stream {
        String url = "";
        String title = "";
        boolean live;
        double duration;
        int height;
        String kind = "";
        final Map<String, String> headers = new HashMap<>();
        long until;
    }

    interface Result { void done(Stream stream, String problem); }

    private static final Map<String, Stream> cache = new HashMap<>();
    private static final Map<String, List<Result>> pending = new HashMap<>();
    private static final Map<String, String> playlists = new HashMap<>();

    /// Готовий потік ролика (адреси ще не прострочені) — одразу, без yt-dlp.
    static Stream cached(String id) {
        synchronized (cache) {
            Stream s = cache.get(id);
            if (s != null && System.currentTimeMillis() > s.until) {
                cache.remove(id);
                s = null;
            }
            return s;
        }
    }

    static void forget(String id) {
        synchronized (cache) { cache.remove(id); }
    }

    /// Ролик вибрали в «Далі» — дістати потік заздалегідь, щоб «Показати» пішло одразу.
    static void prefetch(String id) {
        if (id == null || !usable() || cached(id) != null) return;
        synchronized (cache) {
            if (pending.containsKey(id)) return;
        }
        resolve(id, (s, p) -> { });
    }

    /// Дістати потік у фоні; відповідь — на головному потоці.
    static void resolve(String id, Result result) {
        synchronized (cache) {
            List<Result> waiting = pending.get(id);
            if (waiting != null) {
                waiting.add(result);
                return;
            }
            waiting = new ArrayList<>();
            waiting.add(result);
            pending.put(id, waiting);
        }
        resolver.execute(() -> {
            Stream s = null;
            String problem = "";
            try {
                s = obtain(id);
                synchronized (cache) { cache.put(id, s); }
            } catch (Exception e) {
                problem = String.valueOf(e.getMessage());
                log("ytdlp " + id + ": " + problem);
                suspect();
            }
            List<Result> waiting;
            synchronized (cache) { waiting = pending.remove(id); }
            final Stream stream = s;
            final String why = problem;
            main.post(() -> {
                if (waiting != null) for (Result r : waiting) r.done(stream, why);
            });
        });
    }

    /// Спершу швидко: клієнт YouTube, що дає HLS-доріжки без завдань на JavaScript (visionos; на емуляторі
    /// 29 с замість 118 — QuickJS не потрібен). Не вийшло — звичайний прохід yt-dlp з його клієнтами й QuickJS:
    /// так зміни YouTube лагодить сам yt-dlp своїми оновленнями, а не ми.
    private static Stream obtain(String id) throws Exception {
        if (Prefs.b("ytdlpBreak", false)) throw new Exception("ytdlpBreak (стенд)");
        String url = "https://www.youtube.com/watch?v=" + id;
        String fast = Prefs.s("ytdlpFastClient", "visionos");
        long t0 = System.currentTimeMillis();
        if (!fast.isEmpty()) {
            try {
                Stream s = pick(describe(new String[] {"--extractor-args", "youtube:player_client=" + fast, url}, 120), id);
                if ("hls".equals(s.kind) || s.live) {
                    log(id + ": " + fast + " за " + (System.currentTimeMillis() - t0) / 1000 + " с, " + s.kind + " " + s.height + "p");
                    return s;
                }
            } catch (Exception e) {
                log(id + ": " + fast + " не дав потоку (" + e.getMessage() + ") — звичайний прохід");
            }
        }
        Stream s = pick(describe(new String[] {"--js-runtimes", "quickjs:" + qjs().getAbsolutePath(), url}, 240), id);
        log(id + ": yt-dlp за " + (System.currentTimeMillis() - t0) / 1000 + " с, " + s.kind + " " + s.height + "p");
        return s;
    }

    /// `yt-dlp -j …` → опис ролика (JSON).
    private static JSONObject describe(String[] extra, int seconds) throws Exception {
        String[] head = {tool().getAbsolutePath(), "-j", "--no-playlist", "--no-warnings", "--no-progress"};
        String[] all = new String[head.length + extra.length];
        System.arraycopy(head, 0, all, 0, head.length);
        System.arraycopy(extra, 0, all, head.length, extra.length);
        String json = run(all, seconds);
        return new JSONObject(json.substring(Math.max(0, json.indexOf('{'))));
    }

    /// Висота, під яку брати картинку: зал (роздільність кадру зали), не більше 1080.
    private static int wantHeight() {
        Program p = Program.get();
        int h = p != null ? p.height() : 1080;
        return Math.max(360, Math.min(1080, h));
    }

    private static Stream pick(JSONObject o, String id) throws Exception {
        Stream s = new Stream();
        s.title = o.optString("title", "");
        s.live = o.optBoolean("is_live", false);
        s.duration = o.optDouble("duration", 0);
        // Адреси YouTube чинні ~6 годин; беремо 4, щоб не почати ролик, який урветься.
        s.until = System.currentTimeMillis() + 4 * 3600_000L;
        String direct = o.optString("url", "");
        if (!direct.isEmpty() && has(o, "vcodec") && has(o, "acodec")) {
            // Трансляція чи склеєний формат — одна адреса з картинкою і звуком.
            s.url = direct;
            s.kind = o.optString("protocol", "");
            s.height = o.optInt("height", 0);
            headers(o, s);
            return s;
        }
        JSONArray formats = o.optJSONArray("formats");
        if (formats == null) throw new Exception(W.t("yt-dlp не дав доріжок"));
        JSONObject video = null, audio = null, muxed = null;
        int want = wantHeight();
        for (int i = 0; i < formats.length(); i++) {
            JSONObject f = formats.getJSONObject(i);
            String proto = f.optString("protocol", "");
            String vcodec = f.optString("vcodec", "none");
            String acodec = f.optString("acodec", "");
            if (f.optString("url", "").isEmpty()) continue;
            int h = f.optInt("height", 0);
            if (proto.startsWith("m3u8")) {
                if (vcodec.startsWith("avc1") && h > 0 && h <= 1080) {
                    // Найменша не нижча за зал; немає — найбільша.
                    int vh = video == null ? 0 : video.optInt("height", 0);
                    boolean better = video == null || (vh < want ? h > vh : h >= want && h < vh);
                    if (better) video = f;
                } else if (("none".equals(vcodec) || vcodec.isEmpty()) && h == 0) {
                    if (audio == null || f.optDouble("tbr", 0) > audio.optDouble("tbr", 0)
                        || f.optDouble("tbr", 0) == audio.optDouble("tbr", 0) && f.optString("format_id").compareTo(audio.optString("format_id")) > 0) {
                        audio = f;
                    }
                }
            } else if ("https".equals(proto) && vcodec.startsWith("avc1") && acodec.startsWith("mp4a")
                && "mp4".equals(f.optString("ext"))) {
                if (muxed == null || h > muxed.optInt("height", 0)) muxed = f;
            }
        }
        if (video != null && audio != null) {
            StringBuilder m = new StringBuilder();
            m.append("#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-INDEPENDENT-SEGMENTS\n");
            m.append("#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"zvuk\",NAME=\"zvuk\",DEFAULT=YES,AUTOSELECT=YES,URI=\"")
                .append(audio.getString("url")).append("\"\n");
            long bits = Math.round(video.optDouble("tbr", 2000) * 1000) + Math.round(Math.max(128, audio.optDouble("tbr", 128)) * 1000);
            // Один варіант — потрібної висоти: адаптивний вибір Android починає з найменшого й угору не йде
            // (перевірено 29.11: 6 варіантів → 144p усі 40 с; один 720p → 1280×720 одразу).
            m.append("#EXT-X-STREAM-INF:BANDWIDTH=").append(bits).append(",CODECS=\"").append(video.optString("vcodec"))
                .append(",mp4a.40.2\",RESOLUTION=").append(video.optInt("width")).append('x').append(video.optInt("height"))
                .append(",AUDIO=\"zvuk\"\n").append(video.getString("url")).append('\n');
            String key = id + Long.toHexString(System.nanoTime());
            synchronized (playlists) {
                playlists.clear();
                playlists.put(key, m.toString());
            }
            s.url = "http://127.0.0.1:" + Server.port() + "/ytplay.m3u8?k=" + key;
            s.kind = "hls";
            s.height = video.optInt("height", 0);
            return s;
        }
        if (muxed != null) {
            s.url = muxed.getString("url");
            s.kind = "mp4";
            s.height = muxed.optInt("height", 0);
            headers(muxed, s);
            return s;
        }
        throw new Exception(W.t("серед доріжок немає тих, що грає Android"));
    }

    private static boolean has(JSONObject o, String key) {
        String v = o.optString(key, "none");
        return !v.isEmpty() && !"none".equals(v);
    }

    private static void headers(JSONObject f, Stream s) {
        JSONObject h = f.optJSONObject("http_headers");
        if (h == null) return;
        for (java.util.Iterator<String> it = h.keys(); it.hasNext(); ) {
            String k = it.next();
            s.headers.put(k, h.optString(k));
        }
    }

    /// Збірний плейлист для нашого програвача (Server: /ytplay.m3u8?k=…).
    static String playlist(String key) {
        synchronized (playlists) { return key == null ? null : playlists.get(key); }
    }

    // MARK: Запуск Python

    /// `python -s <args>` з нашим Python і yt-dlp; повертає те, що надруковано. Помилка — останній рядок stderr.
    private static String run(String[] args, int seconds) throws Exception {
        String[] cmd = new String[args.length + 2];
        cmd[0] = launcher().getAbsolutePath();
        cmd[1] = "-s";
        System.arraycopy(args, 0, cmd, 2, args.length);
        ProcessBuilder pb = new ProcessBuilder(cmd);
        File tmp = new File(App.I.getCacheDir(), "ytdlp-tmp");
        //noinspection ResultOfMethodCallIgnored
        tmp.mkdirs();
        Map<String, String> env = pb.environment();
        env.put("SLOVO_PYLIB", new File(pyLibDir(), PY_LIB).getAbsolutePath());
        env.put("PYTHONHOME", pyHome().getAbsolutePath());
        env.put("PYTHONPATH", tool().getAbsolutePath());
        env.put("LD_LIBRARY_PATH", pyLibDir().getAbsolutePath());
        env.put("SSL_CERT_FILE", certificates().getAbsolutePath());
        env.put("TMPDIR", tmp.getAbsolutePath());
        env.put("HOME", home().getAbsolutePath());
        env.put("XDG_CACHE_HOME", new File(home(), "cache").getAbsolutePath());
        env.put("PYTHONUTF8", "1");
        env.put("PYTHONIOENCODING", "utf-8");
        pb.directory(home());
        Process p = pb.start();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        Thread a = pump(p.getInputStream(), out);
        Thread b = pump(p.getErrorStream(), err);
        // Process.waitFor(час) — лише з Android 8, а yt-dlp працює й на 7: чекаємо самі.
        long deadline = System.currentTimeMillis() + seconds * 1000L;
        int code;
        while (true) {
            try {
                code = p.exitValue();
                break;
            } catch (IllegalThreadStateException still) {
                if (System.currentTimeMillis() > deadline) {
                    p.destroy();
                    throw new Exception(W.f("yt-dlp не відповів за %d с", seconds));
                }
                Thread.sleep(100);
            }
        }
        a.join(5000);
        b.join(5000);
        if (code != 0) {
            String text = err.toString("UTF-8").trim();
            String last = text.isEmpty() ? "код " + code : text.substring(text.lastIndexOf('\n') + 1);
            throw new Exception(last.length() > 300 ? last.substring(0, 300) : last);
        }
        return out.toString("UTF-8");
    }

    private static Thread pump(InputStream in, ByteArrayOutputStream to) {
        Thread t = new Thread(() -> {
            byte[] buf = new byte[65536];
            try {
                int n;
                while ((n = in.read(buf)) > 0) to.write(buf, 0, n);
            } catch (Exception ignored) {
                // процес закінчився
            }
        }, "slovo-ytdlp-pipe");
        t.setDaemon(true);
        t.start();
        return t;
    }

    /// Сертифікати, яким довіряє Android (системні й додані людиною), — одним PEM для OpenSSL у Python.
    private static File certificates() {
        File f = new File(home(), "ca.pem");
        if (f.exists() && System.currentTimeMillis() - f.lastModified() < 7 * 24 * 3600_000L) return f;
        try {
            KeyStore ks = KeyStore.getInstance("AndroidCAStore");
            ks.load(null, null);
            StringBuilder b = new StringBuilder();
            for (Enumeration<String> e = ks.aliases(); e.hasMoreElements(); ) {
                Certificate c = ks.getCertificate(e.nextElement());
                if (c == null) continue;
                b.append("-----BEGIN CERTIFICATE-----\n")
                    .append(Base64.encodeToString(c.getEncoded(), Base64.DEFAULT))
                    .append("-----END CERTIFICATE-----\n");
            }
            write(f, b.toString());
        } catch (Exception e) {
            log("ytdlp ca: " + e);
        }
        return f;
    }

    // MARK: Файли й мережа

    private static boolean unmetered(Context context) {
        try {
            ConnectivityManager cm = (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
            return cm != null && cm.getActiveNetworkInfo() != null && cm.getActiveNetworkInfo().isConnected()
                && !cm.isActiveNetworkMetered();
        } catch (Exception e) {
            return false;
        }
    }

    private static HttpURLConnection open(String url) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(20_000);
        c.setReadTimeout(60_000);
        c.setRequestProperty("User-Agent", AGENT);
        int code = c.getResponseCode();
        if (code / 100 != 2) {
            c.disconnect();
            throw new Exception("HTTP " + code + " — " + url);
        }
        return c;
    }

    private static byte[] fetch(String url) throws Exception {
        HttpURLConnection c = open(url);
        try (InputStream in = c.getInputStream()) {
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) b.write(buf, 0, n);
            return b.toByteArray();
        } finally {
            c.disconnect();
        }
    }

    private static void download(String url, File to, String label) throws Exception {
        HttpURLConnection c = open(url);
        long total = c.getContentLength();
        File part = new File(to.getPath() + ".part");
        try (InputStream in = new BufferedInputStream(c.getInputStream()); OutputStream out = new FileOutputStream(part)) {
            byte[] buf = new byte[65536];
            long got = 0;
            int lastPct = -1;
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
                got += n;
                int pct = total > 0 ? (int) (got * 100 / total) : -1;
                if (pct != lastPct && pct >= 0 && pct % 5 == 0) {
                    lastPct = pct;
                    say(label + " " + pct + " %");
                }
            }
        } finally {
            c.disconnect();
        }
        if (!part.renameTo(to)) throw new Exception(W.f("не вдалося зберегти %s", to.getName()));
    }

    private static String sha256(File f) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        try (InputStream in = new FileInputStream(f)) {
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) md.update(buf, 0, n);
        }
        StringBuilder b = new StringBuilder();
        for (byte x : md.digest()) b.append(String.format(Locale.ROOT, "%02x", x));
        return b.toString();
    }

    /// Архів python.org (tar.gz, формат PAX): беремо лише `prefix/lib` — libpython, бібліотеки *_python.so
    /// (OpenSSL тощо) і стандартну бібліотеку без тестів, IDLE, tkinter і подібного (з 60 МБ лишається ≈ 23).
    private static void untarPython(File archive, File to) throws Exception {
        try (InputStream raw = new GZIPInputStream(new BufferedInputStream(new FileInputStream(archive), 65536), 65536)) {
            byte[] header = new byte[512];
            String paxPath = null;
            while (true) {
                if (!readFully(raw, header)) break;
                boolean empty = true;
                for (byte x : header) if (x != 0) { empty = false; break; }
                if (empty) break;
                String name = cstr(header, 0, 100);
                String prefix = cstr(header, 345, 155);
                if (!prefix.isEmpty() && "ustar".equals(cstr(header, 257, 5))) name = prefix + "/" + name;
                long size = Long.parseLong(cstr(header, 124, 12).trim().isEmpty() ? "0" : cstr(header, 124, 12).trim(), 8);
                char type = (char) header[156];
                long padded = (size + 511) / 512 * 512;
                if (type == 'x') {
                    byte[] data = readBytes(raw, (int) size);
                    skip(raw, padded - size);
                    paxPath = paxValue(new String(data, StandardCharsets.UTF_8), "path");
                    continue;
                }
                if (type == 'g' || type == 'L' || type == 'K') {
                    if (type == 'L') {
                        byte[] data = readBytes(raw, (int) size);
                        skip(raw, padded - size);
                        paxPath = cstr(data, 0, data.length);
                    } else {
                        skip(raw, padded);
                    }
                    continue;
                }
                if (paxPath != null) {
                    name = paxPath;
                    paxPath = null;
                }
                String rel = wanted(name);
                if (rel == null || type != '0' && type != 0) {
                    skip(raw, padded);
                    continue;
                }
                File out = new File(to, rel);
                if (!out.getCanonicalPath().startsWith(to.getCanonicalPath() + File.separator)) throw new Exception("tar: " + name);
                //noinspection ResultOfMethodCallIgnored
                out.getParentFile().mkdirs();
                try (OutputStream o = new FileOutputStream(out)) {
                    copy(raw, o, size);
                }
                skip(raw, padded - size);
            }
        }
        if (!new File(to, "lib/" + PY_LIB).exists()) throw new Exception(W.f("в архіві Python немає %s", PY_LIB));
    }

    /// Шлях у теці Python для файла з архіву або null — не потрібен.
    private static String wanted(String name) {
        String n = name.startsWith("./") ? name.substring(2) : name;
        if (!n.startsWith("prefix/lib/")) return null;
        String rel = n.substring("prefix/".length());
        String inLib = rel.substring("lib/".length());
        if (!inLib.contains("/")) {
            return inLib.equals(PY_LIB) || inLib.endsWith("_python.so") ? rel : null;
        }
        if (!inLib.startsWith(PY_STDLIB + "/")) return null;
        String std = inLib.substring(PY_STDLIB.length() + 1);
        for (String skip : new String[] {"test/", "idlelib/", "tkinter/", "turtledemo/", "ensurepip/", "pydoc_data/", "config-", "__phello__/"}) {
            if (std.startsWith(skip)) return null;
        }
        if (std.contains("/tests/") || std.contains("/__pycache__/")) return null;
        return rel;
    }

    /// yt-dlp випускається як zipapp: рядок `#!/usr/bin/env python3`, далі zip. Розпаковуємо в теку —
    /// так Python кешує скомпільовані модулі (__pycache__), і другий ролик дістається швидше.
    private static void unzipApp(File zipapp, File to) throws Exception {
        try (InputStream in = new BufferedInputStream(new FileInputStream(zipapp), 65536)) {
            in.mark(4096);
            byte[] head = new byte[4096];
            int got = in.read(head);
            int start = -1;
            for (int i = 0; i + 3 < got; i++) {
                if (head[i] == 'P' && head[i + 1] == 'K' && head[i + 2] == 3 && head[i + 3] == 4) {
                    start = i;
                    break;
                }
            }
            if (start < 0) throw new Exception(W.t("yt-dlp: це не zip"));
            in.reset();
            skip(in, start);
            try (ZipInputStream zip = new ZipInputStream(in)) {
                ZipEntry e;
                while ((e = zip.getNextEntry()) != null) {
                    if (e.isDirectory()) continue;
                    File out = new File(to, e.getName());
                    if (!out.getCanonicalPath().startsWith(to.getCanonicalPath() + File.separator)) throw new Exception("zip: " + e.getName());
                    //noinspection ResultOfMethodCallIgnored
                    out.getParentFile().mkdirs();
                    try (OutputStream o = new FileOutputStream(out)) {
                        byte[] buf = new byte[65536];
                        int n;
                        while ((n = zip.read(buf)) > 0) o.write(buf, 0, n);
                    }
                }
            }
        }
    }

    private static String paxValue(String records, String key) {
        for (String line : records.split("\n")) {
            int sp = line.indexOf(' ');
            int eq = line.indexOf('=');
            if (sp > 0 && eq > sp && line.substring(sp + 1, eq).equals(key)) return line.substring(eq + 1);
        }
        return null;
    }

    private static String cstr(byte[] b, int off, int len) {
        int end = off;
        while (end < off + len && end < b.length && b[end] != 0) end++;
        return new String(b, off, end - off, StandardCharsets.UTF_8);
    }

    private static boolean readFully(InputStream in, byte[] buf) throws Exception {
        int got = 0;
        while (got < buf.length) {
            int n = in.read(buf, got, buf.length - got);
            if (n < 0) return false;
            got += n;
        }
        return true;
    }

    private static byte[] readBytes(InputStream in, int n) throws Exception {
        byte[] b = new byte[n];
        if (!readFully(in, b)) throw new Exception("tar: обрізано");
        return b;
    }

    private static void skip(InputStream in, long n) throws Exception {
        byte[] buf = new byte[8192];
        while (n > 0) {
            int r = in.read(buf, 0, (int) Math.min(buf.length, n));
            if (r < 0) throw new Exception("tar: обрізано");
            n -= r;
        }
    }

    private static void copy(InputStream in, OutputStream out, long n) throws Exception {
        byte[] buf = new byte[65536];
        while (n > 0) {
            int r = in.read(buf, 0, (int) Math.min(buf.length, n));
            if (r < 0) throw new Exception("tar: обрізано");
            out.write(buf, 0, r);
            n -= r;
        }
    }

    private static String read(File f) {
        try (InputStream in = new FileInputStream(f)) {
            return new String(ModuleReaders.readAll(in), StandardCharsets.UTF_8);
        } catch (Exception e) {
            return "";
        }
    }

    private static void write(File f, String text) throws Exception {
        try (OutputStream o = new FileOutputStream(f)) {
            o.write(text.getBytes(StandardCharsets.UTF_8));
        }
    }

    private static void deleteTree(File f) {
        if (f == null || !f.exists()) return;
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) deleteTree(k);
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }
}
