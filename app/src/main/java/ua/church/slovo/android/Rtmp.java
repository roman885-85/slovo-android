package ua.church.slovo.android;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayDeque;

import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/// Ефір по RTMP / RTMPS: «Слово» саме надсилає потік зали на YouTube, Facebook,
/// Restream, Twitch, VK чи свій сервер (nginx-rtmp, OBS-сервер, vMix) — без
/// комп'ютера між ними.
///
/// Протокол — за відкритим описом Adobe RTMP 1.0 і FLV 10: рукостискання,
/// повідомлення шматками (chunk stream), команди AMF0 (connect, releaseStream,
/// FCPublish, createStream, publish), далі мітка «onMetaData» і кадри FLV:
/// H.264 (AVCDecoderConfigurationRecord + NAL із довжинами) і AAC (AudioSpecificConfig
/// + сирі кадри). RTMPS — те саме всередині TLS (Facebook дозволяє лише його).
///
/// Кадри йдуть через чергу окремим потоком: повільний інтернет не гальмує
/// кодер. Не встигає мережа — черга скидається до наступного ключового кадру
/// (затримка не росте). Обрив — нове підключення раз на 5 с, доки ефір увімкнено.
final class Rtmp {

    interface Host {
        byte[] sps();
        byte[] pps();
        int width();
        int height();
        int fps();
        int kbps();
        boolean sound();
        void requestKeyFrame();
    }

    private final Host host;
    private final String url, key;
    private volatile boolean running;
    private Thread thread;
    private volatile String state = "";
    volatile String problem = "";
    private volatile long sentBytes, rateBytes, rateAt;
    private volatile int kbpsNow;

    private static final class Packet {
        int type;        // 8 — звук, 9 — відео
        int time;        // мс від початку
        byte[] body;
        boolean key;
    }

    private final ArrayDeque<Packet> queue = new ArrayDeque<>();
    private int queued;
    private boolean needKey = true;
    private long startUs = -1;

    Rtmp(Host host, String url, String key) {
        this.host = host;
        this.url = url.trim();
        this.key = key.trim();
    }

    void start() {
        running = true;
        thread = new Thread(this::loop, "slovo-rtmp");
        thread.start();
    }

    void stop() {
        running = false;
        synchronized (queue) { queue.notifyAll(); }
        Socket s = socket;
        try { if (s != null) s.close(); } catch (Exception ignored) { }
    }

    /// Стан для «Виводів»: «підключаюся…», «в ефірі · 850 кбіт/с», причина збою.
    String state() {
        if (!problem.isEmpty()) return problem;
        return state.equals("live") ? W.f("в ефірі · %d кбіт/с", kbpsNow) : state;
    }

    boolean live() { return state.equals("live") && problem.isEmpty(); }

    // MARK: Кадри від кодера

    void video(byte[] annexB, long ptsUs, boolean keyframe) {
        if (!live()) return;
        ByteArrayOutputStream b = new ByteArrayOutputStream(annexB.length + 16);
        b.write(keyframe ? 0x17 : 0x27);
        b.write(1);                       // NAL
        b.write(0);
        b.write(0);
        b.write(0);                       // зсув показу — 0 (без B-кадрів)
        for (int[] n : TsMuxer.nals(annexB)) {
            int type = annexB[n[0]] & 0x1F;
            if (type == 7 || type == 8 || type == 9) continue;   // SPS/PPS ідуть окремо, AUD — не треба
            b.write(n[1] >>> 24);
            b.write(n[1] >>> 16);
            b.write(n[1] >>> 8);
            b.write(n[1]);
            b.write(annexB, n[0], n[1]);
        }
        if (b.size() <= 5) return;
        offer(9, ptsUs, b.toByteArray(), keyframe);
    }

    void audio(byte[] raw, long ptsUs) {
        if (!live()) return;
        byte[] body = new byte[raw.length + 2];
        body[0] = (byte) 0xAF;            // AAC, 44 кГц+ / 16 біт / стерео (для AAC завжди так)
        body[1] = 1;                      // сирий кадр
        System.arraycopy(raw, 0, body, 2, raw.length);
        offer(8, ptsUs, body, false);
    }

    private void offer(int type, long ptsUs, byte[] body, boolean key) {
        synchronized (queue) {
            if (startUs < 0) {
                if (type != 9 || !key) return;   // ефір починається з ключового кадру
                startUs = ptsUs;
            }
            if (type == 9 && needKey) {
                if (!key) return;
                needKey = false;
            }
            if (queued > 3 * 1024 * 1024) {
                // Інтернет не встигає — скинути чергу й почати з наступного ключового кадру.
                queue.clear();
                queued = 0;
                needKey = true;
                host.requestKeyFrame();
                return;
            }
            Packet p = new Packet();
            p.type = type;
            p.time = (int) Math.max(0, (ptsUs - startUs) / 1000);
            p.body = body;
            p.key = key;
            queue.add(p);
            queued += body.length;
            queue.notifyAll();
        }
    }

    // MARK: Підключення

    private volatile Socket socket;
    private OutputStream out;
    private DataInputStream in;
    private int chunkOut = 128, chunkIn = 128;
    private int streamId = 1;
    private long receivedBytes, ackWindow = 2_500_000, lastAck;

    private void loop() {
        while (running) {
            try {
                session();
            } catch (Exception e) {
                if (!running) break;
                problem = W.t("ефір обірвався: ") + brief(e) + (stage.isEmpty() || stage.equals("live") ? "" : " [" + stage + "]");
                log("обрив на кроці " + stage + ": " + e);
                state = "";
                LiveStream.changed();
            } finally {
                Socket s = socket;
                socket = null;
                try { if (s != null) s.close(); } catch (Exception ignored) { }
            }
            for (int i = 0; i < 50 && running; i++) {
                try { Thread.sleep(100); } catch (InterruptedException e) { return; }
            }
        }
    }

    private static String brief(Exception e) {
        String m = e.getMessage();
        return m == null || m.isEmpty() ? e.getClass().getSimpleName() : m;
    }

    /// Що саме робили, коли обірвалось (для пояснення й журналу).
    private volatile String stage = "";

    private static void log(String text) { android.util.Log.i("SlovoRtmp", text); }

    private void session() throws Exception {
        stage = "connect";
        state = W.t("підключаюся…");
        LiveStream.changed();
        // rtmp[s]://сервер[:порт]/програма[/…] і ключ; ключ можна вписати й у кінець адреси.
        String address = url, stream = key;
        if (stream.isEmpty()) {
            int slash = address.lastIndexOf('/');
            if (slash > address.indexOf("://") + 3) {
                stream = address.substring(slash + 1);
                address = address.substring(0, slash);
            }
        }
        while (address.endsWith("/")) address = address.substring(0, address.length() - 1);
        if (stream.isEmpty()) throw new IOException(W.t("не вписано ключ потоку"));
        URI u = new URI(address);
        boolean tls = "rtmps".equalsIgnoreCase(u.getScheme());
        if (!tls && !"rtmp".equalsIgnoreCase(u.getScheme())) throw new IOException(W.t("адреса має починатися з rtmp:// або rtmps://"));
        int port = u.getPort() > 0 ? u.getPort() : tls ? 443 : 1935;
        String app = u.getRawPath() == null ? "" : u.getRawPath().replaceAll("^/+", "");
        if (u.getRawQuery() != null) app += "?" + u.getRawQuery();
        String tcUrl = address;

        Socket plain = new Socket();
        plain.connect(new InetSocketAddress(u.getHost(), port), 10_000);
        Socket s = plain;
        if (tls) {
            s = ((SSLSocketFactory) SSLSocketFactory.getDefault()).createSocket(plain, u.getHost(), port, true);
            ((SSLSocket) s).startHandshake();
        }
        s.setTcpNoDelay(true);
        s.setSoTimeout(15_000);
        socket = s;
        out = new java.io.BufferedOutputStream(s.getOutputStream(), 64 * 1024);
        in = new DataInputStream(new java.io.BufferedInputStream(s.getInputStream()));
        chunkOut = 128;
        chunkIn = 128;
        receivedBytes = 0;
        lastAck = 0;

        stage = "handshake";
        handshake();
        stage = "connect-command";
        log("рукостискання пройшло");
        // Більші шматки — менше накладних байтів.
        sendMessage(2, 1, 0, 0, new byte[] {0, 0, 0x10, 0});
        chunkOut = 4096;

        Amf c = new Amf().string("connect").number(1).object()
            .key("app").string(app).key("type").string("nonprivate").key("flashVer").string("FMLE/3.0 (compatible; Slovo)")
            .key("tcUrl").string(tcUrl).end();
        sendMessage(3, 20, 0, 0, c.bytes());
        expectResult(1, "connect");
        stage = "createStream";
        log("connect прийнято");

        sendMessage(3, 20, 0, 0, new Amf().string("releaseStream").number(2).nul().string(stream).bytes());
        sendMessage(3, 20, 0, 0, new Amf().string("FCPublish").number(3).nul().string(stream).bytes());
        sendMessage(3, 20, 0, 0, new Amf().string("createStream").number(4).nul().bytes());
        Object[] created = expectResult(4, "createStream");
        streamId = created.length > 3 && created[3] instanceof Double ? (int) (double) (Double) created[3] : 1;
        sendMessage(4, 20, 0, streamId, new Amf().string("publish").number(5).nul().string(stream).string("live").bytes());
        stage = "publish";
        waitPublish();
        stage = "metadata";
        log("publish прийнято, потік " + streamId);

        // Опис потоку й параметри декодерів.
        Amf meta = new Amf().string("@setDataFrame").string("onMetaData").array()
            .key("width").number(host.width()).key("height").number(host.height())
            .key("videocodecid").number(7).key("videodatarate").number(host.kbps()).key("framerate").number(host.fps());
        if (host.sound()) {
            meta.key("audiocodecid").number(10).key("audiodatarate").number(LiveStream.AUDIO_KBPS)
                .key("audiosamplerate").number(SoundTap.RATE).key("audiosamplesize").number(16).key("stereo").bool(true);
        }
        meta.key("encoder").string("Slovo for Android").end();
        sendMessage(5, 18, 0, streamId, meta.bytes());
        // Кодер щойно запустився (ефір увімкнули разом із потоком) — дочекатися його параметрів, а не обривати ефір.
        byte[] sps = host.sps(), pps = host.pps();
        long until = System.currentTimeMillis() + 10_000;
        while ((sps == null || pps == null || sps.length < 4) && running && System.currentTimeMillis() < until) {
            try { Thread.sleep(100); } catch (InterruptedException e) { break; }
            drainIncoming();
            sps = host.sps();
            pps = host.pps();
        }
        if (sps == null || pps == null || sps.length < 4) throw new IOException(W.t("кодер ще не дав параметрів H.264"));
        sendMessage(6, 9, 0, streamId, avcConfig(sps, pps));
        if (host.sound()) sendMessage(4, 8, 0, streamId, new byte[] {(byte) 0xAF, 0, 0x11, (byte) 0x90});   // AAC-LC, 48 кГц, стерео
        out.flush();

        synchronized (queue) {
            queue.clear();
            queued = 0;
            needKey = true;
            startUs = -1;
        }
        problem = "";
        state = "live";
        stage = "live";
        rateAt = System.currentTimeMillis();
        rateBytes = 0;
        host.requestKeyFrame();
        LiveStream.changed();
        s.setSoTimeout(5000);   // далі читаємо лише те, що вже прийшло

        while (running) {
            Packet p;
            synchronized (queue) {
                if (queue.isEmpty()) queue.wait(200);
                p = queue.poll();
                if (p != null) queued -= p.body.length;
            }
            drainIncoming();
            if (p == null) {
                out.flush();
                continue;
            }
            sendMessage(p.type == 9 ? 6 : 4, p.type, p.time, streamId, p.body);
            if (queue.isEmpty()) out.flush();
            long now = System.currentTimeMillis();
            if (now - rateAt >= 2000) {
                kbpsNow = (int) (rateBytes * 8 / Math.max(1, now - rateAt));
                rateBytes = 0;
                rateAt = now;
                LiveStream.changed();
            }
        }
        // Чемно закінчити ефір.
        try {
            sendMessage(3, 20, 0, 0, new Amf().string("FCUnpublish").number(6).nul().string(stream).bytes());
            sendMessage(3, 20, 0, 0, new Amf().string("deleteStream").number(7).nul().number(streamId).bytes());
            out.flush();
        } catch (Exception ignored) { }
    }

    /// Просте рукостискання RTMP: C0+C1 → S0+S1+S2 → C2 (луна S1).
    private void handshake() throws IOException {
        byte[] c1 = new byte[1536];
        new SecureRandom().nextBytes(c1);
        for (int i = 0; i < 8; i++) c1[i] = 0;
        out.write(3);
        out.write(c1);
        out.flush();
        int version = in.read();
        if (version < 0) throw new IOException(W.t("сервер закрив з'єднання"));
        byte[] s1 = new byte[1536];
        in.readFully(s1);
        byte[] s2 = new byte[1536];
        in.readFully(s2);
        out.write(s1);
        out.flush();
    }

    private static byte[] avcConfig(byte[] sps, byte[] pps) {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        b.write(0x17);
        b.write(0);           // послідовність параметрів
        b.write(0);
        b.write(0);
        b.write(0);
        b.write(1);           // версія запису
        b.write(sps[1]);
        b.write(sps[2]);
        b.write(sps[3]);
        b.write(0xFF);        // довжини NAL — 4 байти
        b.write(0xE1);        // один SPS
        b.write(sps.length >>> 8);
        b.write(sps.length);
        b.write(sps, 0, sps.length);
        b.write(1);           // один PPS
        b.write(pps.length >>> 8);
        b.write(pps.length);
        b.write(pps, 0, pps.length);
        return b.toByteArray();
    }

    // MARK: Шматки

    /// Повідомлення шматками: перший — повний заголовок (тип 0), далі — однобайтові (тип 3).
    private void sendMessage(int csid, int type, int time, int stream, byte[] body) throws IOException {
        boolean extended = time >= 0xFFFFFF;
        int stamp = extended ? 0xFFFFFF : time;
        out.write(csid & 0x3F);
        out.write(stamp >>> 16);
        out.write(stamp >>> 8);
        out.write(stamp);
        out.write(body.length >>> 16);
        out.write(body.length >>> 8);
        out.write(body.length);
        out.write(type);
        out.write(stream);
        out.write(stream >>> 8);
        out.write(stream >>> 16);
        out.write(stream >>> 24);
        if (extended) writeInt(time);
        for (int at = 0; at < body.length; at += chunkOut) {
            if (at > 0) {
                out.write(0xC0 | (csid & 0x3F));
                if (extended) writeInt(time);
            }
            out.write(body, at, Math.min(chunkOut, body.length - at));
        }
        sentBytes += body.length;
        rateBytes += body.length;
    }

    private void writeInt(int v) throws IOException {
        out.write(v >>> 24);
        out.write(v >>> 16);
        out.write(v >>> 8);
        out.write(v);
    }

    /// Вхідні повідомлення: шматки збираються в повідомлення за номером потоку шматків.
    private final java.util.HashMap<Integer, int[]> headers = new java.util.HashMap<>();
    private final java.util.HashMap<Integer, ByteArrayOutputStream> partial = new java.util.HashMap<>();

    private static final class Message {
        int type;
        byte[] body;
    }

    private Message readMessage() throws IOException {
        while (true) {
            int first = readByte();
            int fmt = first >>> 6, csid = first & 0x3F;
            if (csid == 0) csid = 64 + readByte();
            else if (csid == 1) csid = 64 + readByte() + readByte() * 256;
            int[] h = headers.get(csid);
            if (h == null) h = new int[4];   // час, довжина, тип, потік
            if (fmt <= 2) {
                int ts = read24();
                if (fmt <= 1) {
                    h[1] = read24();
                    h[2] = readByte();
                    if (fmt == 0) h[3] = readByte() | readByte() << 8 | readByte() << 16 | readByte() << 24;
                }
                if (ts == 0xFFFFFF) ts = in.readInt();
                h[0] = ts;
            }
            headers.put(csid, h);
            ByteArrayOutputStream buf = partial.get(csid);
            if (buf == null) partial.put(csid, buf = new ByteArrayOutputStream());
            int left = h[1] - buf.size();
            int n = Math.min(chunkIn, left);
            byte[] piece = new byte[n];
            in.readFully(piece);
            count(n);
            buf.write(piece, 0, n);
            if (buf.size() >= h[1]) {
                partial.remove(csid);
                Message m = new Message();
                m.type = h[2];
                m.body = buf.toByteArray();
                handleControl(m);
                return m;
            }
        }
    }

    private int readByte() throws IOException {
        int b = in.read();
        if (b < 0) throw new IOException(W.t("сервер закрив з'єднання"));
        count(1);
        return b;
    }

    private int read24() throws IOException { return readByte() << 16 | readByte() << 8 | readByte(); }

    private void count(int n) throws IOException {
        receivedBytes += n;
        if (receivedBytes - lastAck >= ackWindow / 2) {
            lastAck = receivedBytes;
            byte[] ack = {(byte) (receivedBytes >>> 24), (byte) (receivedBytes >>> 16), (byte) (receivedBytes >>> 8), (byte) receivedBytes};
            sendMessage(2, 3, 0, 0, ack);
        }
    }

    /// Службові повідомлення сервера: розмір шматка, вікно, «пінг».
    private void handleControl(Message m) throws IOException {
        byte[] b = m.body;
        if (m.type == 1 && b.length >= 4) chunkIn = ((b[0] & 0x7F) << 24) | ((b[1] & 0xFF) << 16) | ((b[2] & 0xFF) << 8) | (b[3] & 0xFF);
        else if (m.type == 5 && b.length >= 4) ackWindow = ((b[0] & 0xFFL) << 24) | ((b[1] & 0xFF) << 16) | ((b[2] & 0xFF) << 8) | (b[3] & 0xFF);
        else if (m.type == 4 && b.length >= 6 && b[1] == 6) {
            // Пінг сервера — відповісти тим самим часом.
            byte[] pong = new byte[6];
            pong[1] = 7;
            System.arraycopy(b, 2, pong, 2, 4);
            sendMessage(2, 4, 0, 0, pong);
            out.flush();
        }
    }

    /// Дочекатися відповіді на команду: _result — значення; _error — виняток із поясненням сервера.
    private Object[] expectResult(double transaction, String what) throws IOException {
        out.flush();   // команди лежать у буфері — без цього сервер їх не побачить, і обидва чекатимуть
        long until = System.currentTimeMillis() + 15_000;
        while (System.currentTimeMillis() < until) {
            Message m = readMessage();
            log("← тип " + m.type + ", " + m.body.length + " байт" + (m.type == 20 ? ": " + java.util.Arrays.toString(Amf.read(m.body)) : ""));
            if (m.type != 20) continue;
            Object[] v = Amf.read(m.body);
            if (v.length < 2 || !(v[1] instanceof Double) || (Double) v[1] != transaction) continue;
            if ("_result".equals(v[0])) return v;
            if ("_error".equals(v[0])) throw new IOException(W.f("сервер відмовив (%s): %s", what, describe(v)));
        }
        throw new IOException(W.f("сервер не відповів на %s", what));
    }

    /// Дочекатися «NetStream.Publish.Start»; відмова (неправильний ключ, зайнятий потік) — виняток.
    private void waitPublish() throws IOException {
        out.flush();
        long until = System.currentTimeMillis() + 15_000;
        while (System.currentTimeMillis() < until) {
            Message m = readMessage();
            if (m.type != 20) continue;
            Object[] v = Amf.read(m.body);
            if (v.length == 0 || !"onStatus".equals(v[0])) {
                if (v.length > 0 && "_error".equals(v[0])) throw new IOException(W.t("сервер не прийняв ключ потоку: ") + describe(v));
                continue;
            }
            String text = describe(v);
            if (text.contains("Publish.Start")) return;
            if (text.contains("BadName") || text.contains("Rejected") || text.contains("Failed") || text.contains("error")) {
                throw new IOException(W.t("сервер не прийняв ключ потоку: ") + text);
            }
        }
        throw new IOException(W.t("сервер не почав прийом потоку"));
    }

    private static String describe(Object[] v) {
        for (Object o : v) {
            if (o instanceof java.util.Map) {
                Object code = ((java.util.Map<?, ?>) o).get("code"), text = ((java.util.Map<?, ?>) o).get("description");
                return (code == null ? "" : code) + (text == null ? "" : " " + text);
            }
        }
        return "";
    }

    /// Прочитати, що прийшло, не чекаючи (сокет — з дуже коротким очікуванням).
    private void drainIncoming() throws IOException {
        try {
            while (in.available() > 0) readMessage();
        } catch (java.net.SocketTimeoutException ignored) { }
    }

    // MARK: AMF0

    static final class Amf {
        private final ByteArrayOutputStream b = new ByteArrayOutputStream();

        Amf number(double v) {
            b.write(0);
            long bits = Double.doubleToLongBits(v);
            for (int i = 7; i >= 0; i--) b.write((int) (bits >>> (i * 8)));
            return this;
        }

        Amf bool(boolean v) {
            b.write(1);
            b.write(v ? 1 : 0);
            return this;
        }

        Amf string(String s) {
            byte[] bytes = s.getBytes(StandardCharsets.UTF_8);
            b.write(2);
            b.write(bytes.length >>> 8);
            b.write(bytes.length);
            b.write(bytes, 0, bytes.length);
            return this;
        }

        Amf nul() {
            b.write(5);
            return this;
        }

        Amf object() {
            b.write(3);
            return this;
        }

        /// Масив ECMA (для onMetaData); довжина — підказка, читачі на неї не зважають.
        Amf array() {
            b.write(8);
            b.write(0);
            b.write(0);
            b.write(0);
            b.write(0);
            return this;
        }

        Amf key(String k) {
            byte[] bytes = k.getBytes(StandardCharsets.UTF_8);
            b.write(bytes.length >>> 8);
            b.write(bytes.length);
            b.write(bytes, 0, bytes.length);
            return this;
        }

        Amf end() {
            b.write(0);
            b.write(0);
            b.write(9);
            return this;
        }

        byte[] bytes() { return b.toByteArray(); }

        /// Розібрати значення AMF0 (рядки, числа, логічні, null, об'єкти й масиви ECMA).
        static Object[] read(byte[] data) {
            java.util.ArrayList<Object> out = new java.util.ArrayList<>();
            int[] at = {0};
            try {
                while (at[0] < data.length) out.add(value(data, at));
            } catch (Exception ignored) { }
            return out.toArray();
        }

        private static Object value(byte[] d, int[] at) {
            int type = d[at[0]++] & 0xFF;
            switch (type) {
                case 0: {
                    long bits = 0;
                    for (int i = 0; i < 8; i++) bits = bits << 8 | (d[at[0]++] & 0xFF);
                    return Double.longBitsToDouble(bits);
                }
                case 1: return d[at[0]++] != 0;
                case 2: return text(d, at);
                case 3:
                case 8: {
                    if (type == 8) at[0] += 4;
                    java.util.HashMap<String, Object> map = new java.util.HashMap<>();
                    while (at[0] + 2 < d.length) {
                        if (d[at[0]] == 0 && d[at[0] + 1] == 0 && d[at[0] + 2] == 9) {
                            at[0] += 3;
                            break;
                        }
                        String k = text(d, at);
                        map.put(k, value(d, at));
                    }
                    return map;
                }
                case 5:
                case 6: return null;
                default: throw new IllegalStateException("AMF " + type);
            }
        }

        private static String text(byte[] d, int[] at) {
            int n = (d[at[0]] & 0xFF) << 8 | (d[at[0] + 1] & 0xFF);
            String s = new String(d, at[0] + 2, n, StandardCharsets.UTF_8);
            at[0] += 2 + n;
            return s;
        }
    }
}
