package ua.church.slovo.android;

import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.Socket;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Locale;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;

/// Живий потік (сторінка `/tv`, кадри по WebSocket → MSE, ≈0,2 с) і для телевізорів, які «Слово» знаходить як DLNA чи
/// AirPlay. Ті протоколи грають потік вбудованим програвачем із запасом у секунди (DLNA — буває 10–20 с), а сторінку
/// з кодом вони відкрити не можуть. Тому:
/// - той самий телевізор має ще й Chromecast (Android TV, Google TV, Xiaomi, Philips, Sony, TCL…) — показуємо через нього;
/// - Samsung (Tizen) і LG (webOS) — відкриваємо сторінку у вбудованому браузері телевізора їхнім пультовим протоколом
///   (як Home Assistant: samsungtvws, aiowebostv). Перший раз телевізор питає дозволу — натиснути «Дозволити» пультом;
/// - не вийшло — звичайний показ DLNA.
final class LiveTv {
    private LiveTv() { }

    /// Живий потік на телевізорах увімкнено (той самий вимикач, що й для Chromecast).
    static boolean on() { return Prefs.b("castLive", true); }

    /// Chromecast на тій самій адресі, що й цей приймач DLNA чи AirPlay (той самий телевізор).
    static Outputs.Device castOnSameHost(Outputs.Device d) {
        for (Outputs.Device c : Outputs.devices) {
            if (c != d && Outputs.CAST.equals(c.kind) && c.host.equals(d.host)) return c;
        }
        return null;
    }

    /// Чий телевізор (з опису DLNA): "samsung", "lg" чи "" — невідомо. Стенд: `prefs:tvBrand=…`.
    static String brand(Outputs.Device d) {
        String forced = Prefs.s("tvBrand", "");
        if (!forced.isEmpty()) return forced;
        String m = (d.model + " " + d.name).toLowerCase(Locale.ROOT);
        if (m.contains("samsung")) return "samsung";
        if (m.contains("lg electronics") || m.contains("webos") || m.startsWith("lg ")) return "lg";
        return "";
    }

    // MARK: Браузер телевізора

    /// Показ живого потоку у вбудованому браузері Samsung чи LG; не вийшло — `fallback` (звичайний DLNA).
    static final class BrowserSession implements Outputs.Session, Outputs.Streaming {
        private final Outputs.Device device;
        private final Outputs.Session fallback;
        private final String brand;
        private volatile boolean usingFallback, closed;

        BrowserSession(Outputs.Device d, String brand, Outputs.Session fallback) {
            device = d;
            this.brand = brand;
            this.fallback = fallback;
        }

        @Override
        public void open() throws Exception {
            try {
                show();
            } catch (Exception e) {
                if (closed) throw e;
                Outputs.note(device, "браузер телевізора: " + e.getMessage() + " — показую звичайним потоком DLNA");
                closeBrowser();
                usingFallback = true;
                fallback.open();
            }
        }

        private void show() throws Exception {
            String url = Server.address() + "tv";
            long sent = System.currentTimeMillis();
            Outputs.note(device, "живий потік: відкриваю у браузері телевізора (" + brand + ") " + url);
            if ("samsung".equals(brand)) samsungOpen(url); else lgOpen(url);
            device.state = W.t("підключаюся…");
            Outputs.changed();
            long until = System.currentTimeMillis() + 20_000;
            while (!closed && !Outputs.tvOpenedSince(device.host, sent) && System.currentTimeMillis() < until) Thread.sleep(200);
            if (!Outputs.tvOpenedSince(device.host, sent)) throw new Exception("сторінку не відкрито за 20 с");
            until = System.currentTimeMillis() + 15_000;
            while (!closed && !Outputs.tvPlayingSince(device.host, sent) && System.currentTimeMillis() < until) Thread.sleep(200);
            if (!Outputs.tvPlayingSince(device.host, sent)) throw new Exception("сторінка відкрилась, але картинки за 15 с нема");
            Outputs.note(device, "живий потік іде (браузер телевізора)");
            Thread watch = new Thread(this::watch, "slovo-tv-browser");
            watch.setDaemon(true);
            watch.start();
        }

        /// Сторінка перестала слати заміри (браузер закрили пультом, телевізор вимкнули) — показ закінчено.
        private void watch() {
            while (!closed) {
                try { Thread.sleep(3000); } catch (InterruptedException e) { return; }
                if (closed) return;
                if (!Outputs.tvPlayingSince(device.host, System.currentTimeMillis() - 20_000)) {
                    Outputs.note(device, "браузер телевізора більше не показує живий потік");
                    Outputs.lost(device, this, true);
                    return;
                }
            }
        }

        @Override
        public boolean streaming() {
            return !usingFallback || fallback instanceof Outputs.Streaming && ((Outputs.Streaming) fallback).streaming();
        }

        @Override
        public void push() throws Exception {
            if (usingFallback) fallback.push();   // живий потік несе все сам
        }

        @Override
        public void media() throws Exception {
            if (usingFallback) fallback.media();
        }

        @Override
        public void close() {
            closed = true;
            if (usingFallback) fallback.close();
            else closeBrowser();
        }

        private void closeBrowser() {
            try {
                if ("samsung".equals(brand)) {
                    HttpURLConnection c = (HttpURLConnection) new URL("http://" + device.host + ":8001/api/v2/applications/org.tizen.browser").openConnection();
                    c.setRequestMethod("DELETE");
                    c.setConnectTimeout(2000);
                    c.setReadTimeout(2000);
                    c.getResponseCode();
                    c.disconnect();
                } else {
                    Ws w = lgConnect();
                    lgRegister(w);
                    w.send(new JSONObject().put("type", "request").put("id", "close_1").put("uri", "ssap://system.launcher/close")
                        .put("payload", new JSONObject().put("id", "com.webos.app.browser")).toString());
                    w.close();
                }
            } catch (Exception ignored) {
                // телевізор уже вимкнено чи браузер закрито — нічого
            }
        }

        // MARK: Samsung (Tizen 2016+): wss://:8002 (ws://:8001 — старіші), подія ed.apps.launch — як samsungtvws.open_browser

        private void samsungOpen(String url) throws Exception {
            String name = Base64.encodeToString("Слово".getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP);
            String token = Prefs.s("tvToken." + device.host, "");
            String path = "/api/v2/channels/samsung.remote.control?name=" + URLEncoder.encode(name, "UTF-8")
                + (token.isEmpty() ? "" : "&token=" + URLEncoder.encode(token, "UTF-8"));
            Ws w;
            try {
                w = Ws.open(device, 8002, true, path);
            } catch (Exception e) {
                w = Ws.open(device, 8001, false, path);
            }
            try {
                long until = System.currentTimeMillis() + 45_000;
                boolean asked = false;
                while (true) {
                    if (System.currentTimeMillis() > until) throw new Exception("телевізор не відповів на дозвіл");
                    if (!asked && token.isEmpty()) {
                        asked = true;
                        device.state = W.t("дозвольте «Слову» на телевізорі (пультом)");
                        Outputs.changed();
                    }
                    JSONObject m = new JSONObject(w.read());
                    String event = m.optString("event");
                    if ("ms.channel.connect".equals(event)) {
                        String t = m.optJSONObject("data") == null ? "" : m.optJSONObject("data").optString("token");
                        if (!t.isEmpty()) Prefs.put("tvToken." + device.host, t);
                        break;
                    }
                    if ("ms.channel.unauthorized".equals(event) || "ms.channel.timeOut".equals(event)) {
                        throw new Exception("телевізор не дозволив керування («" + event + "»)");
                    }
                }
                w.send(new JSONObject().put("method", "ms.channel.emit").put("params", new JSONObject()
                    .put("event", "ed.apps.launch").put("to", "host").put("data", new JSONObject()
                        .put("appId", "org.tizen.browser").put("action_type", "NATIVE_LAUNCH").put("metaTag", url))).toString());
                Thread.sleep(300);
            } finally {
                w.close();
            }
        }

        // MARK: LG (webOS): wss://:3001 (ws://:3000 — старіші), ssap://system.launcher/open — як aiowebostv

        private Ws lgConnect() throws Exception {
            try {
                return Ws.open(device, 3001, true, "/");
            } catch (Exception e) {
                return Ws.open(device, 3000, false, "/");
            }
        }

        private void lgRegister(Ws w) throws Exception {
            String key = Prefs.s("tvKey." + device.host, "");
            JSONObject payload = lgManifest();
            if (!key.isEmpty()) payload.put("client-key", key);
            w.send(new JSONObject().put("type", "register").put("id", "register_0").put("payload", payload).toString());
            long until = System.currentTimeMillis() + 45_000;
            while (System.currentTimeMillis() < until) {
                JSONObject m = new JSONObject(w.read());
                String type = m.optString("type");
                if ("registered".equals(type)) {
                    String k = m.optJSONObject("payload") == null ? "" : m.optJSONObject("payload").optString("client-key");
                    if (!k.isEmpty()) Prefs.put("tvKey." + device.host, k);
                    return;
                }
                if ("response".equals(type) && m.optJSONObject("payload") != null && "PROMPT".equals(m.optJSONObject("payload").optString("pairingType"))) {
                    device.state = W.t("дозвольте «Слову» на телевізорі (пультом)");
                    Outputs.changed();
                }
                if ("error".equals(type)) throw new Exception("телевізор не дозволив керування (" + m.optString("error") + ")");
            }
            throw new Exception("телевізор не відповів на дозвіл");
        }

        private void lgOpen(String url) throws Exception {
            Ws w = lgConnect();
            try {
                lgRegister(w);
                w.send(new JSONObject().put("type", "request").put("id", "open_1").put("uri", "ssap://system.launcher/open")
                    .put("payload", new JSONObject().put("target", url)).toString());
                long until = System.currentTimeMillis() + 10_000;
                while (System.currentTimeMillis() < until) {
                    JSONObject m = new JSONObject(w.read());
                    if (!"open_1".equals(m.optString("id"))) continue;
                    JSONObject p = m.optJSONObject("payload");
                    if ("error".equals(m.optString("type")) || p != null && !p.optBoolean("returnValue", true)) {
                        throw new Exception("телевізор не відкрив браузер (" + m.optString("error", p == null ? "" : p.optString("errorText")) + ")");
                    }
                    return;
                }
            } finally {
                w.close();
            }
        }

        /// Опис «програми» для пари з LG — підписаний маніфест LG Remote App, яким користуються відкриті клієнти
        /// (aiowebostv, Apache-2.0; LG Connect SDK).
        private static JSONObject lgManifest() throws Exception {
            String sig = "eyJhbGdvcml0aG0iOiJSU0EtU0hBMjU2Iiwia2V5SWQiOiJ0ZXN0LXNpZ25pbmctY2VydCIsInNpZ25hdHVyZVZlcnNpb24iOjF9.hrVRgjCwXVvE2OOSpDZ58hR"
                + "+59aFNwYDyjQgKk3auukd7pcegmE2CzPCa0bJ0ZsRAcKkCTJrWo5iDzNhMBWRyaMOv5zWSrthlf7G128qvIlpMT0YNY+n/FaOHE73uLrS/g7swl3/qH/BGFG2Hu4"
                + "RlL48eb3lLKqTt2xKHdCs6Cd4RMfJPYnzgvI4BNrFUKsjkcu+WD4OO2A27Pq1n50cMchmcaXadJhGrOqH5YmHdOCj5NSHzJYrsW0HPlpuAx/ECMeIZYDh6RMqaFM"
                + "2DXzdKX9NmmyqzJ3o/0lkk/N97gfVRLW5hA29yeAwaCViZNCP8iC9aO0q9fQojoa7NQnAtw==";
            String[] perms = {"LAUNCH", "LAUNCH_WEBAPP", "APP_TO_APP", "CLOSE", "TEST_OPEN", "TEST_PROTECTED", "CONTROL_AUDIO",
                "CONTROL_DISPLAY", "CONTROL_INPUT_JOYSTICK", "CONTROL_INPUT_MEDIA_RECORDING", "CONTROL_INPUT_MEDIA_PLAYBACK",
                "CONTROL_INPUT_TV", "CONTROL_POWER", "CONTROL_TV_SCREEN", "READ_APP_STATUS", "READ_CURRENT_CHANNEL",
                "READ_INPUT_DEVICE_LIST", "READ_NETWORK_STATE", "READ_RUNNING_APPS", "READ_TV_CHANNEL_LIST", "WRITE_NOTIFICATION_TOAST",
                "READ_POWER_STATE", "READ_COUNTRY_INFO", "CONTROL_INPUT_TEXT", "CONTROL_MOUSE_AND_KEYBOARD", "READ_INSTALLED_APPS", "READ_SETTINGS"};
            String[] signedPerms = {"TEST_SECURE", "CONTROL_INPUT_TEXT", "CONTROL_MOUSE_AND_KEYBOARD", "READ_INSTALLED_APPS", "READ_LGE_SDX",
                "READ_NOTIFICATIONS", "SEARCH", "WRITE_SETTINGS", "WRITE_NOTIFICATION_ALERT", "CONTROL_POWER", "READ_CURRENT_CHANNEL",
                "READ_RUNNING_APPS", "READ_UPDATE_INFO", "UPDATE_FROM_REMOTE_APP", "READ_LGE_TV_INPUT_EVENTS", "READ_TV_CURRENT_TIME"};
            JSONObject signed = new JSONObject().put("appId", "com.lge.test").put("created", "20140509")
                .put("localizedAppNames", new JSONObject().put("", "LG Remote App"))
                .put("localizedVendorNames", new JSONObject().put("", "LG Electronics"))
                .put("permissions", new JSONArray(signedPerms)).put("serial", "2f930e2d2cfe083771f68e4fe7bb07").put("vendorId", "com.lge");
            JSONObject manifest = new JSONObject().put("appVersion", "1.1").put("manifestVersion", 1)
                .put("permissions", new JSONArray(perms))
                .put("signatures", new JSONArray().put(new JSONObject().put("signature", sig).put("signatureVersion", 1)))
                .put("signed", signed);
            return new JSONObject().put("forcePairing", false).put("manifest", manifest).put("pairingType", "PROMPT");
        }
    }

    // MARK: Найпростіший клієнт WebSocket (текстові кадри) для пультових протоколів телевізорів

    static final class Ws {
        private final Socket socket;
        private final InputStream in;
        private final OutputStream out;
        private final SecureRandom random = new SecureRandom();

        private Ws(Socket socket) throws Exception {
            this.socket = socket;
            in = socket.getInputStream();
            out = socket.getOutputStream();
        }

        static Ws open(Outputs.Device d, int port, boolean tls, String path) throws Exception {
            // Одна спроба: відмова — такого порту в цього телевізора нема (пробуємо інший), а не погана мережа.
            Socket s = new Socket();
            try {
                s.connect(new java.net.InetSocketAddress(d.host, port), 4000);
            } catch (Exception e) {
                s.close();
                throw e;
            }
            if (tls) {
                // Телевізори підписують сертифікат самі — перевіряти нічим; мережа локальна.
                SSLContext ctx = SSLContext.getInstance("TLS");
                ctx.init(null, new TrustManager[] {Discovery.trustAll()}, new SecureRandom());
                SSLSocket ssl = (SSLSocket) ctx.getSocketFactory().createSocket(s, d.host, port, true);
                ssl.startHandshake();
                s = ssl;
            }
            s.setSoTimeout(50_000);
            Ws w = new Ws(s);
            byte[] nonce = new byte[16];
            w.random.nextBytes(nonce);
            w.out.write(("GET " + path + " HTTP/1.1\r\nHost: " + d.host + ":" + port + "\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n"
                + "Sec-WebSocket-Key: " + Base64.encodeToString(nonce, Base64.NO_WRAP) + "\r\nSec-WebSocket-Version: 13\r\n\r\n")
                .getBytes(StandardCharsets.US_ASCII));
            w.out.flush();
            ByteArrayOutputStream head = new ByteArrayOutputStream();
            int b, state = 0;
            while (state < 4 && (b = w.in.read()) >= 0) {
                head.write(b);
                state = b == (state % 2 == 0 ? '\r' : '\n') ? state + 1 : b == '\r' ? 1 : 0;
                if (head.size() > 8192) break;
            }
            String status = head.toString("ISO-8859-1");
            if (!status.startsWith("HTTP/1.1 101")) {
                w.close();
                throw new Exception("телевізор відмовив у з'єднанні (" + status.split("\r\n", 2)[0] + ")");
            }
            return w;
        }

        void send(String text) throws Exception {
            byte[] p = text.getBytes(StandardCharsets.UTF_8);
            ByteArrayOutputStream f = new ByteArrayOutputStream(p.length + 14);
            f.write(0x81);
            if (p.length < 126) f.write(0x80 | p.length);
            else if (p.length < 65536) {
                f.write(0x80 | 126);
                f.write(p.length >> 8);
                f.write(p.length);
            } else {
                f.write(0x80 | 127);
                for (int i = 7; i >= 0; i--) f.write((int) ((long) p.length >> (8 * i)));
            }
            byte[] mask = new byte[4];
            random.nextBytes(mask);
            f.write(mask);
            for (int i = 0; i < p.length; i++) f.write(p[i] ^ mask[i & 3]);
            synchronized (out) {
                out.write(f.toByteArray());
                out.flush();
            }
        }

        /// Наступне текстове повідомлення (на ping відповідає сам).
        String read() throws Exception {
            ByteArrayOutputStream msg = new ByteArrayOutputStream();
            while (true) {
                int b0 = must(in.read()), b1 = must(in.read());
                int op = b0 & 0x0F;
                long len = b1 & 0x7F;
                if (len == 126) len = (must(in.read()) << 8) | must(in.read());
                else if (len == 127) {
                    len = 0;
                    for (int i = 0; i < 8; i++) len = (len << 8) | must(in.read());
                }
                byte[] mask = null;
                if ((b1 & 0x80) != 0) {
                    mask = new byte[4];
                    for (int i = 0; i < 4; i++) mask[i] = (byte) must(in.read());
                }
                if (len > 1 << 20) throw new Exception("завелике повідомлення");
                byte[] p = new byte[(int) len];
                for (int at = 0; at < p.length; ) {
                    int n = in.read(p, at, p.length - at);
                    if (n < 0) throw new java.io.EOFException();
                    at += n;
                }
                if (mask != null) for (int i = 0; i < p.length; i++) p[i] ^= mask[i & 3];
                if (op == 8) throw new java.io.EOFException("телевізор закрив з'єднання");
                if (op == 9) {
                    // ping → pong з тим самим вмістом
                    ByteArrayOutputStream f = new ByteArrayOutputStream();
                    f.write(0x8A);
                    f.write(0x80 | p.length);
                    byte[] m = new byte[4];
                    random.nextBytes(m);
                    f.write(m);
                    for (int i = 0; i < p.length; i++) f.write(p[i] ^ m[i & 3]);
                    synchronized (out) {
                        out.write(f.toByteArray());
                        out.flush();
                    }
                    continue;
                }
                if (op == 10) continue;
                msg.write(p);
                if ((b0 & 0x80) != 0 && (op == 1 || op == 0)) return msg.toString("UTF-8");
            }
        }

        private static int must(int b) throws Exception {
            if (b < 0) throw new java.io.EOFException();
            return b;
        }

        void close() {
            try { socket.close(); } catch (Exception ignored) { }
        }
    }
}
