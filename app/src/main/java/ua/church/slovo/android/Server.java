package ua.church.slovo.android;

import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONObject;

import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/// Маленький веб-сервер програми — основа всіх мережевих виводів.
///
///  • `/`            — сторінка зали для будь-якого браузера: телевізор, ноутбук
///                     біля проектора, джерело «Браузер» в OBS для трансляції;
///  • `/frame.jpg`   — поточний кадр (його ж беруть Chromecast, DLNA й AirPlay);
///  • `/stream.mjpg` — потік кадрів MJPEG для VLC, OBS та відеомікшерів;
///  • `/media`       — відео чи звук, що зараз грає (з перемотуванням);
///  • `/remote`      — пульт у браузері іншого телефона;
///  • `/yt`          — обгортка вбудованого програвача YouTube для шару зали.
///
/// Слухає всі адреси пристрою: програма працює в локальній мережі зали.
/// Керувати показом через `/cmd` можна лише з кодом, якщо його задано.
final class Server implements Stage.Listener, Stage.FocusListener, Media.Listener {

    interface Commands { String run(String action, Map<String, String> query); }

    /// Хто виконує команди пульта — головне вікно.
    static Commands commands;

    private static final Server I = new Server();
    private static Context app;

    static Context context() { return app; }
    private static ServerSocket socket;
    private static volatile int port;
    private static final ExecutorService pool = Executors.newCachedThreadPool();
    private static final Handler main = new Handler(Looper.getMainLooper());
    private static final Object change = new Object();
    private static volatile int mediaSeq = 1;

    private static byte[] frame;
    private static String frameKey = "";

    private Server() { }

    static int port() { return port; }

    static synchronized void start(Context context) {
        if (socket != null) return;
        app = context.getApplicationContext();
        int wanted = Prefs.i("webPort", 8090);
        for (int p = wanted; p < wanted + 20 && socket == null; p++) {
            try {
                ServerSocket s = new ServerSocket();
                s.setReuseAddress(true);
                s.bind(new java.net.InetSocketAddress(p));
                socket = s;
                port = p;
            } catch (Exception busy) {
                // зайнято — пробуємо наступний порт
            }
        }
        if (socket == null) return;
        Stage.add((Stage.Listener) I);
        Stage.add((Stage.FocusListener) I);
        Media.I.add(I);
        Thread t = new Thread(Server::accept, "slovo-web");
        t.setDaemon(true);
        t.start();
    }

    @Override
    public void onStage() { wake(); }

    @Override
    public void onFocus(boolean zoomChanged) { wake(); }

    @Override
    public void onMedia() {
        mediaSeq++;
        wake();
    }

    private static void wake() {
        synchronized (change) { change.notifyAll(); }
    }

    /// Адреса сторінки зали для інших пристроїв; порожньо — мережі немає.
    static String address() {
        // Стенд: адреса, через яку телевізор дістає телефон (посередник на Mac перед емулятором).
        String pub = Prefs.s("publicAddr", "");
        if (!pub.isEmpty()) return pub;
        String ip = ip();
        return ip.isEmpty() || port == 0 ? "" : "http://" + ip + ":" + port + "/";
    }

    /// Адреса пристрою в локальній мережі (Wi-Fi чи кабель).
    static String ip() {
        try {
            String fallback = "";
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!ni.isUp() || ni.isLoopback()) continue;
                for (InetAddress a : Collections.list(ni.getInetAddresses())) {
                    if (!(a instanceof Inet4Address) || a.isLoopbackAddress()) continue;
                    String name = ni.getName();
                    if (name.startsWith("wlan") || name.startsWith("eth") || name.startsWith("ap")) return a.getHostAddress();
                    if (fallback.isEmpty()) fallback = a.getHostAddress();
                }
            }
            return fallback;
        } catch (Exception e) {
            return "";
        }
    }

    private static void accept() {
        while (true) {
            try {
                Socket client = socket.accept();
                pool.execute(() -> serve(client));
            } catch (Exception e) {
                return;
            }
        }
    }

    // MARK: Запит

    private static void serve(Socket client) {
        try {
            client.setSoTimeout(30000);
            InputStream in = client.getInputStream();
            ByteArrayOutputStream head = new ByteArrayOutputStream();
            int state = 0, b;
            while (head.size() < 16384 && (b = in.read()) >= 0) {
                head.write(b);
                state = b == '\r' ? (state == 2 ? 3 : 1) : b == '\n' ? (state == 1 ? 2 : state == 3 ? 4 : 0) : 0;
                if (state == 4) break;
            }
            String[] lines = head.toString("UTF-8").split("\r\n");
            String[] first = lines[0].split(" ");
            if (first.length < 2) {
                client.close();
                return;
            }
            Map<String, String> headers = new HashMap<>();
            for (int i = 1; i < lines.length; i++) {
                int cut = lines[i].indexOf(':');
                if (cut > 0) headers.put(lines[i].substring(0, cut).trim().toLowerCase(), lines[i].substring(cut + 1).trim());
            }
            String target = first[1], path = target;
            Map<String, String> query = new HashMap<>();
            int q = target.indexOf('?');
            if (q >= 0) {
                path = target.substring(0, q);
                for (String pair : target.substring(q + 1).split("&")) {
                    int eq = pair.indexOf('=');
                    if (eq > 0) query.put(pair.substring(0, eq), URLDecoder.decode(pair.substring(eq + 1), "UTF-8"));
                }
            }
            OutputStream out = new BufferedOutputStream(client.getOutputStream(), 65536);
            // Приймач прийшов по кадр, відео чи потік — у журнал приймачів (шматки HLS не пишемо: їх щосекунди).
            String from = client.getInetAddress().getHostAddress();
            if (path.equals("/frame.jpg") || path.equals("/media") || path.equals("/live.ts") || path.equals("/live.m3u8") || path.equals("/tv")) {
                Outputs.noteRequest(from, first[0], path, headers);
            }
            // Хто дивиться (для «Хто підключений»): сторінка зали, HLS, кадри, MJPEG, пульт.
            {
                switch (path) {
                    case "/": case "/index.html": case "/hall": case "/state": case "/frame.png": case "/tv":
                        // Пульт теж питає /state — його вже записано як пульт.
                        Who.hit("remote".equals(query.get("from")) ? Who.REMOTE : Who.PAGE, from);
                        break;
                    case "/live.m3u8": Who.hit(Who.HLS, from); break;
                    case "/frame.jpg": Who.hit("remote".equals(query.get("from")) ? Who.REMOTE : Who.FRAMES, from); break;
                    case "/stream.mjpg": Who.hit(Who.MJPEG, from); break;
                    case "/remote": case "/cmd": Who.hit(Who.REMOTE, from); break;
                    default: break;
                }
            }
            route(first[0], path, query, headers, out, client);
            out.flush();
        } catch (Exception ignored) {
            // браузер закрив з'єднання — звичайна річ
        } finally {
            try { client.close(); } catch (Exception ignored) { }
        }
    }

    private static void route(String method, String path, Map<String, String> query, Map<String, String> headers,
                              OutputStream out, Socket client) throws Exception {
        switch (path) {
            case "/":
            case "/index.html":
            case "/hall": {
                // «?bg=0» — без фону завжди, «?bg=1» — з фоном завжди; без нього — як вибрано («Сторінка зали без фону»).
                String bg = query.get("bg");
                boolean forced = "0".equals(bg) || "1".equals(bg);
                boolean keyed = forced ? "0".equals(bg) : Keying.on(Keying.WEB);
                send(out, "200 OK", "text/html; charset=utf-8", WebPages.hall(keyed, forced).getBytes(StandardCharsets.UTF_8));
                break;
            }
            case "/remote":
                send(out, "200 OK", "text/html; charset=utf-8", WebPages.remote().getBytes(StandardCharsets.UTF_8));
                break;
            case "/ytplay.m3u8": {
                // Збірний плейлист ролика YouTube для нашого програвача (YtDlp): картинка й звук — доріжками YouTube.
                String list = YtDlp.playlist(query.get("k"));
                if (list == null) send(out, "404 Not Found", "text/plain", new byte[0]);
                else send(out, "200 OK", "application/vnd.apple.mpegurl", list.getBytes(StandardCharsets.UTF_8));
                break;
            }
            case "/ytweb":
                send(out, "200 OK", "text/html; charset=utf-8", WebPages.youtubeFrame().getBytes(StandardCharsets.UTF_8));
                break;
            case "/yt":
                String id = query.get("v");
                if (id == null || !id.matches("[A-Za-z0-9_-]{11}")) {
                    send(out, "404 Not Found", "text/plain", new byte[0]);
                    break;
                }
                int from = 0;
                try { from = Integer.parseInt(query.get("t")); } catch (Exception ignored) { }
                send(out, "200 OK", "text/html; charset=utf-8",
                    WebPages.youtube(id, "1".equals(query.get("autoplay")), from).getBytes(StandardCharsets.UTF_8));
                break;
            case "/live.ts":
                LiveStream.serveHttp(out, client, "HEAD".equals(method), headers);
                break;
            case "/tv":
                // Живий потік зали для телевізора (Chromecast через DashCast): сторінка + кадри по WebSocket.
                Outputs.tvSeen(client.getInetAddress().getHostAddress());
                // Написи заставки «Church Cast» — мовою програми.
                send(out, "200 OK", "text/html; charset=utf-8", new String(asset("tv/tv.html"), StandardCharsets.UTF_8)
                    .replace("{{connecting}}", html(W.t("Підключаюся до «Слова»…")))
                    .replace("{{waiting}}", html(W.t("Чекаю на картинку зали…")))
                    .replace("{{lost}}", html(W.t("Зв'язок із «Словом» перервався — під'єднуюсь знову…")))
                    .replace("{{tapSound}}", html(W.t("Торкніться, щоб увімкнути звук")))
                    .getBytes(StandardCharsets.UTF_8));
                break;
            case "/tv-logo.png":
                // Емблема церкви для заставки «Church Cast» на телевізорі.
                send(out, "200 OK", "image/png", asset("tv/logo.png"));
                break;
            case "/jmuxer.min.js":
                send(out, "200 OK", "application/javascript", asset("tv/jmuxer.min.js"));
                break;
            case "/time":
                send(out, "200 OK", "text/plain", String.valueOf(System.currentTimeMillis()).getBytes(StandardCharsets.US_ASCII));
                break;
            case "/tvstat":
                Outputs.tvStat(client.getInetAddress().getHostAddress(), query);
                send(out, "200 OK", "text/plain", new byte[0]);
                break;
            case "/rtc/offer":
                // Живий потік по WebRTC (UDP): телефон пропонує з'єднання, сторінка /tv відповідає на /rtc/answer.
                try {
                    send(out, "200 OK", "application/json", LiveStream.rtcOffer(app, client.getInetAddress().getHostAddress()).getBytes(StandardCharsets.UTF_8));
                } catch (Throwable t) {
                    android.util.Log.w("SlovoRtc", "пропозиція не вийшла: " + t);
                    send(out, "503 Service Unavailable", "text/plain; charset=utf-8", String.valueOf(t.getMessage()).getBytes(StandardCharsets.UTF_8));
                }
                break;
            case "/rtc/answer": {
                int len = 0;
                try { len = Math.max(0, Math.min(65536, Integer.parseInt(headers.containsKey("content-length") ? headers.get("content-length") : "0"))); } catch (Exception ignored) { }
                byte[] body = new byte[len];
                int got = 0, n;
                java.io.InputStream in = client.getInputStream();
                while (got < len && (n = in.read(body, got, len - got)) > 0) got += n;
                try {
                    RtcOut.answer(query.get("id"), new String(body, 0, got, StandardCharsets.UTF_8), client.getInetAddress().getHostAddress());
                    send(out, "200 OK", "text/plain", new byte[0]);
                } catch (Throwable t) {
                    android.util.Log.w("SlovoRtc", "відповідь не прийнято: " + t);
                    send(out, "409 Conflict", "text/plain; charset=utf-8", String.valueOf(t.getMessage()).getBytes(StandardCharsets.UTF_8));
                }
                break;
            }
            case "/live.ws":
                LiveStream.serveWs(client, headers.get("sec-websocket-key"), out, "0".equals(query.get("video")));
                break;
            case "/live.m3u8": {
                String list = LiveStream.hlsPlaylist(client.getInetAddress().getHostAddress());
                if (list == null) send(out, "503 Service Unavailable", "text/plain; charset=utf-8", W.t("Потік зали ще не готовий").getBytes(StandardCharsets.UTF_8));
                else send(out, "200 OK", "application/vnd.apple.mpegurl", list.getBytes(StandardCharsets.UTF_8));
                break;
            }
            case "/caption.png":
                send(out, "200 OK", "image/png", caption(width(query)));
                break;
            case "/frame.png":
                // Кадр сторінки зали без фону: прозорий PNG (наближення, указку й титри сторінка кладе сама).
                send(out, "200 OK", "image/png", plainPng(width(query)));
                break;
            case "/frame.jpg": {
                byte[] jpeg = "1".equals(query.get("plain")) ? plainFrame(width(query)) : frame(width(query), keyed(query, Keying.FRAMES));
                // Телевізори DLNA спершу питають лише заголовки (HEAD) і «можливості» кадру.
                String dlna = headers.containsKey("getcontentfeatures.dlna.org")
                    ? "contentFeatures.dlna.org: DLNA.ORG_PN=JPEG_LRG;DLNA.ORG_OP=01;DLNA.ORG_CI=0;DLNA.ORG_FLAGS=00D00000000000000000000000000000\r\ntransferMode.dlna.org: Interactive\r\n" : "";
                send(out, "200 OK", "image/jpeg", jpeg, dlna, "HEAD".equals(method));
                break;
            }
            case "/stream.mjpg":
                mjpeg(out, width(query), keyed(query, Keying.FRAMES), client);
                break;
            case "/state":
                send(out, "200 OK", "application/json; charset=utf-8", state(query.get("since")).getBytes(StandardCharsets.UTF_8));
                break;
            case "/media":
                media(out, headers.get("range"), "HEAD".equals(method), headers.containsKey("getcontentfeatures.dlna.org"));
                break;
            case "/cmd":
                send(out, "200 OK", "application/json; charset=utf-8", command(query).getBytes(StandardCharsets.UTF_8));
                break;
            case "/info":
                send(out, "200 OK", "application/json; charset=utf-8",
                    ("{\"app\":\"slovo-android\",\"version\":\"" + App.version() + "\"}").getBytes(StandardCharsets.UTF_8));
                break;
            default:
                if (path.startsWith("/hls/") && path.endsWith(".ts")) {
                    byte[] seg = null;
                    long age = -1;
                    try {
                        int seq = Integer.parseInt(path.substring(5, path.length() - 3));
                        age = LiveStream.hlsAge(seq);
                        seg = LiveStream.hlsSegment(seq);
                    } catch (NumberFormatException ignored) { }
                    if (seg != null) {
                        long t0 = System.currentTimeMillis();
                        send(out, "200 OK", "video/mp2t", seg);
                        // Скільки мережа віддавала шматок: чекаємо, доки приймач закриє з'єднання (прочитав усе) — з цього
                        // кодер зменшує швидкість, коли Wi-Fi слабкий, замість зупинок у приймача.
                        try {
                            out.flush();
                            client.shutdownOutput();
                            client.setSoTimeout(5000);
                            client.getInputStream().read();
                        } catch (Exception ignored) { }
                        LiveStream.delivered(seg.length, System.currentTimeMillis() - t0);
                        LiveStream.requested(age, client.getInetAddress().getHostAddress());
                        break;
                    }
                }
                send(out, "404 Not Found", "text/plain; charset=utf-8", "404".getBytes(StandardCharsets.UTF_8));
                break;
        }
    }

    /// Текст для HTML (у тексті й атрибутах).
    private static String html(String t) {
        return t.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&#39;");
    }

    private static final java.util.concurrent.ConcurrentHashMap<String, byte[]> assets = new java.util.concurrent.ConcurrentHashMap<>();

    /// Файл із assets (кешується).
    private static byte[] asset(String name) throws Exception {
        byte[] b = assets.get(name);
        if (b != null) return b;
        try (java.io.InputStream in = App.I.getAssets().open(name)) {
            java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            for (int n; (n = in.read(buf)) > 0; ) o.write(buf, 0, n);
            b = o.toByteArray();
        }
        assets.put(name, b);
        return b;
    }

    private static void send(OutputStream out, String status, String type, byte[] body) throws Exception {
        send(out, status, type, body, "", false);
    }

    /// Відповідь із додатковими заголовками; `headOnly` — запит HEAD: лише заголовки, без тіла.
    private static void send(OutputStream out, String status, String type, byte[] body, String extra, boolean headOnly) throws Exception {
        String head = "HTTP/1.1 " + status + "\r\nContent-Type: " + type + "\r\nContent-Length: " + body.length
            + "\r\nCache-Control: no-store\r\nAccess-Control-Allow-Origin: *\r\n" + extra + "Connection: close\r\n\r\n";
        out.write(head.getBytes(StandardCharsets.US_ASCII));
        if (!headOnly) out.write(body);
    }

    /// Без фону: «bg=0» — так, «bg=1» — ні, інакше — як вибрано для виводу `which`.
    private static boolean keyed(Map<String, String> query, String which) {
        String bg = query.get("bg");
        return "0".equals(bg) || !"1".equals(bg) && Keying.on(which);
    }

    private static int width(Map<String, String> query) {
        try {
            int w = Integer.parseInt(query.get("w"));
            return Math.max(320, Math.min(3840, w));
        } catch (Exception e) {
            return Prefs.i("frameW", Render.REF_W);
        }
    }

    // MARK: Кадр

    /// Поточний кадр зали у JPEG. Малюється в головному потоці (там живуть
    /// слайд і вигляд), а стискається тут; один кадр на одну зміну зали.
    /// Кадр зали для мережі (MJPEG, приймачі, кадр JPEG). Малюється в потоці запиту, а не в головному:
    /// раніше кожен запит телевізора чи MJPEG зупиняв головний потік на десятки мілісекунд — і гортання
    /// гальмувало. Головний потік потрібен лише для кадру відео з файла (його дає вид відео).
    static byte[] frame(int w) { return frame(w, Keying.on(Keying.FRAMES)); }

    /// Те саме; `keyed` — без фону: те, що показують, на рівному кольорі (у JPEG прозорості немає).
    static byte[] frame(int w, boolean keyed) {
        int h = w * 9 / 16;
        String key = Stage.seq + "." + Stage.focusSeq + "." + Stage.captionSeq + "x" + w + (keyed ? "k" + Keying.color() : "");
        synchronized (frameLock) {
            synchronized (Server.class) {
                if (key.equals(frameKey) && frame != null) return frame;
            }
            Bitmap picture = null;
            if (Stage.shown().kind == Slide.VIDEO || Media.streamShown(Stage.shown())) {
                final Bitmap[] result = new Bitmap[1];
                CountDownLatch done = new CountDownLatch(1);
                main.post(() -> {
                    try {
                        // Наближення й указка — і в кадрі для мережі: глядач трансляції бачить те саме, що зал.
                        result[0] = Frames.compose(w, h, keyed, false);
                    } catch (Throwable ignored) {
                    } finally {
                        done.countDown();
                    }
                });
                try { done.await(3, TimeUnit.SECONDS); } catch (InterruptedException ignored) { }
                picture = result[0];
            } else {
                try {
                    picture = Frames.compose(w, h, keyed, false);
                } catch (Throwable ignored) { }
            }
            if (picture == null) return frame == null ? new byte[0] : frame;
            if (keyed) picture = onKeyColor(picture);
            ByteArrayOutputStream jpeg = new ByteArrayOutputStream(200000);
            picture.compress(Bitmap.CompressFormat.JPEG, Prefs.i("frameQuality", 88), jpeg);
            picture.recycle();
            synchronized (Server.class) {
                frame = jpeg.toByteArray();
                frameKey = key;
                return frame;
            }
        }
    }

    private static final Object frameLock = new Object(), plainLock = new Object();

    private static byte[] plain;
    private static String plainKey = "";

    /// Кадр без наближення й указки — для сторінки зали: їх вона показує сама, з плавним рухом.
    /// Титри на прозорому тлі — шар над кадром на сторінці зали.
    private static byte[] caption(int w) {
        int h = w * 9 / 16;
        String text = Stage.visibleCaption();
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        try {
            if (!text.isEmpty()) Render.caption(new android.graphics.Canvas(b), w, h, text);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            b.compress(Bitmap.CompressFormat.PNG, 100, out);
            return out.toByteArray();
        } finally {
            b.recycle();
        }
    }

    /// Прозорий кадр — на колір замість фону (JPEG прозорості не має).
    private static Bitmap onKeyColor(Bitmap clear) {
        Bitmap solid = Bitmap.createBitmap(clear.getWidth(), clear.getHeight(), Bitmap.Config.ARGB_8888);
        android.graphics.Canvas c = new android.graphics.Canvas(solid);
        c.drawColor(Keying.color());
        c.drawBitmap(clear, 0, 0, null);
        clear.recycle();
        return solid;
    }

    private static final Object pngLock = new Object();
    private static byte[] png;
    private static String pngKey = "";

    /// Кадр сторінки зали без фону — прозорий PNG (текст, картинка; відео сторінка грає сама під ним).
    private static byte[] plainPng(int w) {
        int h = w * 9 / 16;
        String key = Stage.seq + "x" + w;
        synchronized (pngLock) {
            if (key.equals(pngKey) && png != null) return png;
            Bitmap picture = null;
            try {
                picture = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
                Render.draw(new android.graphics.Canvas(picture), w, h, Stage.shown(), false, true);
                ByteArrayOutputStream out = new ByteArrayOutputStream(100000);
                picture.compress(Bitmap.CompressFormat.PNG, 100, out);
                png = out.toByteArray();
                pngKey = key;
            } catch (Throwable ignored) {
            } finally {
                if (picture != null) picture.recycle();
            }
            return png == null ? new byte[0] : png;
        }
    }

    private static byte[] plainFrame(int w) {
        int h = w * 9 / 16;
        String key = Stage.seq + "x" + w;
        synchronized (plainLock) {
            synchronized (Server.class) {
                if (key.equals(plainKey) && plain != null) return plain;
            }
            Bitmap picture = null;
            try {
                picture = Render.frame(Stage.shown(), w, h);   // у потоці запиту — головний потік не чекає
            } catch (Throwable ignored) { }
            if (picture == null) return plain == null ? new byte[0] : plain;
            ByteArrayOutputStream jpeg = new ByteArrayOutputStream(200000);
            picture.compress(Bitmap.CompressFormat.JPEG, Prefs.i("frameQuality", 88), jpeg);
            picture.recycle();
            synchronized (Server.class) {
                plain = jpeg.toByteArray();
                plainKey = key;
                return plain;
            }
        }
    }

    private static void mjpeg(OutputStream out, int w, boolean keyed, Socket client) throws Exception {
        client.setSoTimeout(0);
        out.write(("HTTP/1.1 200 OK\r\nContent-Type: multipart/x-mixed-replace; boundary=slovo\r\n"
            + "Cache-Control: no-store\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
        int sent = -1;
        while (true) {
            byte[] jpeg = frame(w, keyed);
            sent = Stage.seq + Stage.focusSeq * 100003;
            out.write(("--slovo\r\nContent-Type: image/jpeg\r\nContent-Length: " + jpeg.length + "\r\n\r\n")
                .getBytes(StandardCharsets.US_ASCII));
            out.write(jpeg);
            out.write("\r\n".getBytes(StandardCharsets.US_ASCII));
            out.flush();
            Who.hit(Who.MJPEG, client.getInetAddress().getHostAddress());
            // Кадр повторюємо щосекунди: приймач не вважає потік завислим, а новий глядач одразу бачить слайд.
            synchronized (change) {
                if (Stage.seq + Stage.focusSeq * 100003 == sent) change.wait(1000);
            }
            Thread.sleep(90);   // указка рухається часто — не частіше ніж десять кадрів на секунду
        }
    }

    // MARK: Стан для сторінки зали

    private static String state(String since) throws Exception {
        String now = Stage.seq + "." + mediaSeq + "." + Stage.focusSeq;
        if (since != null && since.equals(now)) {
            synchronized (change) {
                long until = System.currentTimeMillis() + 20000;
                while (since.equals(Stage.seq + "." + mediaSeq + "." + Stage.focusSeq)) {
                    long left = until - System.currentTimeMillis();
                    if (left <= 0) break;
                    change.wait(left);
                }
            }
        }
        Slide s = Stage.shown();
        JSONObject o = new JSONObject();
        o.put("seq", Stage.seq + "." + mediaSeq + "." + Stage.focusSeq);
        o.put("zoom", new JSONObject().put("z", Stage.zoom).put("x", Stage.zoomX).put("y", Stage.zoomY));
        if (Stage.pointX >= 0) {
            o.put("pointer", new JSONObject().put("x", Stage.pointX).put("y", Stage.pointY)
                .put("size", Prefs.i("pointerSize", 2)).put("color", String.format("#%06X", Prefs.i("pointerColor", 0xFFFF3B30) & 0xFFFFFF)));
        }
        o.put("frame", Stage.seq);
        String[] kinds = {"blank", "text", "image", "video", "youtube", "page"};
        o.put("kind", kinds[s.kind]);
        o.put("effect", s.instant ? 0 : Stage.effectFor(s));
        o.put("ms", Stage.effectMs(s));
        Media m = Media.I;
        if (s.kind == Slide.VIDEO && !m.uri.isEmpty()) {
            JSONObject v = new JSONObject();
            v.put("src", m.uri.startsWith("http") ? m.uri : "/media?k=" + Math.abs(m.uri.hashCode()));
            v.put("pos", m.position() / 1000.0);
            v.put("playing", m.playing());
            o.put("media", v);
        } else if (s.kind == Slide.YOUTUBE) {
            JSONObject v = new JSONObject();
            v.put("id", s.youtube);
            v.put("pos", m.position() / 1000.0);
            v.put("playing", m.playing());
            o.put("yt", v);
        } else if (!m.uri.isEmpty() && !m.youtube && m.prepared && m.videoW == 0) {
            // Звук під слайдом (пісня, фонограма) — браузер грає його теж.
            JSONObject v = new JSONObject();
            v.put("src", m.uri.startsWith("http") ? m.uri : "/media?k=" + Math.abs(m.uri.hashCode()));
            v.put("pos", m.position() / 1000.0);
            v.put("playing", m.playing());
            o.put("audio", v);
        }
        // Титри поверх картинки — окремим прозорим шаром (кадр сторінки зали — без них).
        o.put("cap", Stage.visibleCaption().isEmpty() ? 0 : Stage.captionSeq);
        // «Сторінка зали без фону» змінили — сторінка без «?bg=» перезавантажиться сама.
        o.put("nobg", Keying.on(Keying.WEB));
        return o.toString();
    }

    // MARK: Файл медіа

    static String mime(String uri) {
        String type = null;
        try {
            if (uri.startsWith("content:")) type = app.getContentResolver().getType(Uri.parse(uri));
        } catch (Exception ignored) { }
        if (type != null) return type;
        String u = uri.toLowerCase();
        if (u.endsWith(".mp4") || u.endsWith(".m4v")) return "video/mp4";
        if (u.endsWith(".webm")) return "video/webm";
        if (u.endsWith(".mkv")) return "video/x-matroska";
        if (u.endsWith(".mov")) return "video/quicktime";
        if (u.endsWith(".mp3")) return "audio/mpeg";
        if (u.endsWith(".m4a") || u.endsWith(".aac")) return "audio/mp4";
        if (u.endsWith(".wav")) return "audio/wav";
        if (u.endsWith(".ogg") || u.endsWith(".oga")) return "audio/ogg";
        if (u.endsWith(".flac")) return "audio/flac";
        if (u.endsWith(".jpg") || u.endsWith(".jpeg")) return "image/jpeg";
        if (u.endsWith(".png")) return "image/png";
        return "application/octet-stream";
    }

    /// Те, що зараз грає, — іншим пристроям: сторінці зали, Chromecast, DLNA, AirPlay.
    private static void media(OutputStream out, String range, boolean headOnly, boolean dlna) throws Exception {
        String uri = Media.I.uri;
        if (uri.isEmpty() || uri.startsWith("http")) {
            send(out, "404 Not Found", "text/plain", new byte[0]);
            return;
        }
        long length;
        InputStream in;
        if (uri.startsWith("/") || uri.startsWith("file:")) {
            File f = new File(uri.startsWith("/") ? uri : Uri.parse(uri).getPath());
            length = f.length();
            in = new FileInputStream(f);
        } else {
            AssetFileDescriptor afd = app.getContentResolver().openAssetFileDescriptor(Uri.parse(uri), "r");
            if (afd == null) {
                send(out, "404 Not Found", "text/plain", new byte[0]);
                return;
            }
            length = afd.getLength();
            in = afd.createInputStream();
        }
        try {
            long start = 0, end = length - 1;
            boolean partial = false;
            if (range != null && range.startsWith("bytes=") && length > 0) {
                String[] parts = range.substring(6).split("-", 2);
                try {
                    if (!parts[0].isEmpty()) start = Long.parseLong(parts[0].trim());
                    if (parts.length > 1 && !parts[1].trim().isEmpty()) end = Math.min(end, Long.parseLong(parts[1].trim()));
                    partial = true;
                } catch (NumberFormatException ignored) { }
            }
            StringBuilder head = new StringBuilder();
            head.append(partial ? "HTTP/1.1 206 Partial Content\r\n" : "HTTP/1.1 200 OK\r\n");
            head.append("Content-Type: ").append(mime(uri)).append("\r\n");
            head.append("Accept-Ranges: bytes\r\nAccess-Control-Allow-Origin: *\r\nConnection: close\r\n");
            if (dlna) head.append("contentFeatures.dlna.org: DLNA.ORG_OP=01;DLNA.ORG_CI=0;DLNA.ORG_FLAGS=01700000000000000000000000000000\r\ntransferMode.dlna.org: Streaming\r\n");
            if (length > 0) {
                head.append("Content-Length: ").append(end - start + 1).append("\r\n");
                if (partial) head.append("Content-Range: bytes ").append(start).append('-').append(end).append('/').append(length).append("\r\n");
            }
            head.append("\r\n");
            out.write(head.toString().getBytes(StandardCharsets.US_ASCII));
            if (headOnly) return;
            long skip = start;
            while (skip > 0) {
                long done = in.skip(skip);
                if (done <= 0) break;
                skip -= done;
            }
            byte[] buffer = new byte[65536];
            long left = length > 0 ? end - start + 1 : Long.MAX_VALUE;
            int n;
            while (left > 0 && (n = in.read(buffer, 0, (int) Math.min(buffer.length, left))) > 0) {
                out.write(buffer, 0, n);
                left -= n;
            }
        } finally {
            in.close();
        }
    }

    // MARK: Пульт у браузері

    private static String command(Map<String, String> query) throws Exception {
        String pin = Prefs.s("remotePin", "");
        if (!pin.isEmpty() && !pin.equals(query.get("pin"))) return "{\"ok\":false,\"error\":\"pin\"}";
        String action = query.get("do");
        if (action == null) action = "status";
        final String act = action;
        final String[] result = {"{\"ok\":false}"};
        CountDownLatch done = new CountDownLatch(1);
        main.post(() -> {
            try {
                Commands c = commands;
                if (c != null) result[0] = c.run(act, query);
            } catch (Throwable error) {
                result[0] = "{\"ok\":false,\"error\":\"" + String.valueOf(error.getMessage()).replace('"', '\'') + "\"}";
            } finally {
                done.countDown();
            }
        });
        done.await(5, TimeUnit.SECONDS);
        return result[0];
    }
}
