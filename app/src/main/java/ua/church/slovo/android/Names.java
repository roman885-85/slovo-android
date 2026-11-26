package ua.church.slovo.android;

import android.content.Context;
import android.net.wifi.WifiManager;

import java.io.ByteArrayOutputStream;
import java.net.DatagramPacket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.MulticastSocket;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/// Ім'я пристрою в мережі — «slovo-android» замість «localhost» і голих адрес.
///
///  • NDI: джерело видно як «SLOVO-ANDROID (Slovo)» (Ndi.machineName);
///  • адреси сторінок і потоків: `http://slovo-android.local:8080/` — працює на
///    Mac, iPhone, Windows 10+, Linux і новіших Android; поруч завжди показуємо й
///    числову адресу (старі пристрої імен .local не знають).
///
/// Ім'я .local відповідає маленький відповідач mDNS (RFC 6762): на питання «хто
/// такий slovo-android.local?» шле свою адресу IPv4. Якщо в мережі вже є такий
/// (два пристрої з «Словом»), бере «slovo-android-2» і далі. Ім'я змінюється в
/// налаштуваннях («Ім'я пристрою в мережі»).
final class Names {

    private static final String GROUP = "224.0.0.251";
    private static final int PORT = 5353;
    private static volatile String taken = "";
    private static volatile boolean running;
    private static Thread thread;
    private static MulticastSocket socket;
    private static WifiManager.MulticastLock lock;

    private Names() { }

    /// Ім'я, як його задано в налаштуваннях: латиниця, цифри й дефіс.
    static String device() {
        String raw = Prefs.s("deviceName", "slovo-android").trim().toLowerCase(Locale.ROOT);
        StringBuilder b = new StringBuilder();
        for (char ch : raw.toCharArray()) {
            if (ch >= 'a' && ch <= 'z' || ch >= '0' && ch <= '9') b.append(ch);
            else if ((ch == '-' || ch == ' ' || ch == '_' || ch == '.') && b.length() > 0 && b.charAt(b.length() - 1) != '-') b.append('-');
        }
        String name = b.toString().replaceAll("-+$", "");
        if (name.length() > 40) name = name.substring(0, 40);
        return name.isEmpty() ? "slovo-android" : name;
    }

    /// Ім'я .local, яке зараз відповідає (порожньо — відповідач не працює).
    static String host() { return taken.isEmpty() ? "" : taken + ".local"; }

    /// Адреса з ім'ям для людей: `http://slovo-android.local:8080/`; немає імені — числова.
    static String url(String scheme, int port, String path) {
        String h = host();
        if (h.isEmpty()) h = Server.ip();
        if (h.isEmpty()) return "";
        return scheme + "://" + h + (port > 0 ? ":" + port : "") + path;
    }

    static synchronized void start(Context context) {
        if (running) return;
        running = true;
        try {
            WifiManager wifi = (WifiManager) context.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            lock = wifi.createMulticastLock("slovo-mdns");
            lock.setReferenceCounted(false);
            lock.acquire();
        } catch (Throwable ignored) { }
        thread = new Thread(Names::serve, "slovo-mdns");
        thread.setDaemon(true);
        thread.start();
    }

    static synchronized void stop() {
        running = false;
        taken = "";
        if (socket != null) socket.close();
        try { if (lock != null) lock.release(); } catch (Throwable ignored) { }
    }

    /// Ім'я змінили в налаштуваннях — оголосити нове.
    static void restart(Context context) {
        stop();
        Thread t = thread;
        if (t != null) {
            try { t.join(1500); } catch (InterruptedException ignored) { }
        }
        start(context);
    }

    private static void serve() {
        try {
            MulticastSocket s = new MulticastSocket(null);
            s.setReuseAddress(true);
            s.bind(new InetSocketAddress(PORT));
            s.setTimeToLive(255);
            InetAddress group = InetAddress.getByName(GROUP);
            s.joinGroup(group);
            socket = s;
            String base = device();
            // Перевірка (RFC 6762, 8.1): чи не зайняте ім'я іншим пристроєм — тоді «-2», «-3»…
            String name = base;
            for (int n = 2; n < 10 && running; n++) {
                if (!probe(s, group, name)) break;
                name = base + "-" + n;
            }
            taken = name;
            byte[] ip = myIp();
            for (int i = 0; i < 2 && running; i++) {
                send(s, group, answer(0, name, ip));   // оголосити себе
                Thread.sleep(1000);
            }
            byte[] buf = new byte[1500];
            while (running) {
                DatagramPacket p = new DatagramPacket(buf, buf.length);
                s.receive(p);
                if (asksFor(buf, p.getLength(), taken)) {
                    ip = myIp();
                    if (ip != null) send(s, group, answer(id(buf), taken, ip));
                }
            }
        } catch (Throwable e) {
            // Порт зайнятий іншою службою чи мережі немає — тоді лишаються числові адреси.
            android.util.Log.i("SlovoNames", "mDNS: " + e);
        } finally {
            taken = "";
            if (socket != null) socket.close();
            socket = null;
        }
    }

    private static byte[] myIp() {
        try {
            String ip = Server.ip();
            return ip.isEmpty() ? null : InetAddress.getByName(ip).getAddress();
        } catch (Exception e) {
            return null;
        }
    }

    private static void send(MulticastSocket s, InetAddress group, byte[] data) throws Exception {
        if (data != null) s.send(new DatagramPacket(data, data.length, group, PORT));
    }

    /// Спитати мережу про ім'я й послухати чверть секунди: чи відповів хтось інший.
    private static boolean probe(MulticastSocket s, InetAddress group, String name) throws Exception {
        ByteArrayOutputStream q = new ByteArrayOutputStream();
        q.write(new byte[] {0, 0, 0, 0, 0, 1, 0, 0, 0, 0, 0, 0});
        writeName(q, name + ".local");
        q.write(new byte[] {0, 1, 0, 1});
        send(s, group, q.toByteArray());
        byte[] mine = myIp();
        long until = System.currentTimeMillis() + 300;
        byte[] buf = new byte[1500];
        int old = s.getSoTimeout();
        try {
            while (System.currentTimeMillis() < until) {
                s.setSoTimeout((int) Math.max(1, until - System.currentTimeMillis()));
                DatagramPacket p = new DatagramPacket(buf, buf.length);
                try {
                    s.receive(p);
                } catch (java.net.SocketTimeoutException e) {
                    break;
                }
                boolean fromMe = mine != null && java.util.Arrays.equals(p.getAddress().getAddress(), mine);
                if (!fromMe && answers(buf, p.getLength(), name)) return true;
            }
        } finally {
            s.setSoTimeout(old);
        }
        return false;
    }

    private static int id(byte[] b) { return ((b[0] & 0xFF) << 8) | (b[1] & 0xFF); }

    /// Чи це питання (не відповідь) про наше ім'я, запис A чи «будь-що».
    private static boolean asksFor(byte[] b, int len, String name) {
        if (len < 12 || (b[2] & 0x80) != 0 || name.isEmpty()) return false;
        int questions = ((b[4] & 0xFF) << 8) | (b[5] & 0xFF);
        int[] at = {12};
        for (int i = 0; i < questions && at[0] < len; i++) {
            String q = readName(b, len, at);
            if (q == null || at[0] + 4 > len) return false;
            int type = ((b[at[0]] & 0xFF) << 8) | (b[at[0] + 1] & 0xFF);
            at[0] += 4;
            if (q.equalsIgnoreCase(name + ".local") && (type == 1 || type == 255)) return true;
        }
        return false;
    }

    /// Чи це відповідь із записом про наше ім'я (хтось уже так зветься).
    private static boolean answers(byte[] b, int len, String name) {
        if (len < 12 || (b[2] & 0x80) == 0) return false;
        int questions = ((b[4] & 0xFF) << 8) | (b[5] & 0xFF), records = ((b[6] & 0xFF) << 8) | (b[7] & 0xFF);
        int[] at = {12};
        for (int i = 0; i < questions; i++) {
            if (readName(b, len, at) == null) return false;
            at[0] += 4;
        }
        for (int i = 0; i < records && at[0] < len; i++) {
            String n = readName(b, len, at);
            if (n == null || at[0] + 10 > len) return false;
            int rdlen = ((b[at[0] + 8] & 0xFF) << 8) | (b[at[0] + 9] & 0xFF);
            at[0] += 10 + rdlen;
            if (n.equalsIgnoreCase(name + ".local")) return true;
        }
        return false;
    }

    private static String readName(byte[] b, int len, int[] at) {
        StringBuilder out = new StringBuilder();
        int p = at[0], jumps = 0;
        boolean jumped = false;
        while (p < len) {
            int n = b[p] & 0xFF;
            if (n == 0) {
                p++;
                break;
            }
            if ((n & 0xC0) == 0xC0) {
                if (p + 1 >= len || ++jumps > 10) return null;
                if (!jumped) at[0] = p + 2;
                jumped = true;
                p = ((n & 0x3F) << 8) | (b[p + 1] & 0xFF);
                continue;
            }
            if (p + 1 + n > len) return null;
            if (out.length() > 0) out.append('.');
            out.append(new String(b, p + 1, n, StandardCharsets.UTF_8));
            p += 1 + n;
        }
        if (!jumped) at[0] = p;
        return out.toString();
    }

    private static void writeName(ByteArrayOutputStream out, String name) {
        for (String part : name.split("\\.")) {
            byte[] bytes = part.getBytes(StandardCharsets.UTF_8);
            out.write(bytes.length);
            out.write(bytes, 0, bytes.length);
        }
        out.write(0);
    }

    /// Відповідь: запис A «ім'я.local → адреса», TTL 2 хв, «замінити старе» (cache-flush).
    private static byte[] answer(int id, String name, byte[] ip) {
        if (ip == null) return null;
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(0);   // у mDNS номер відповіді — нуль
        out.write(0);
        out.write(new byte[] {(byte) 0x84, 0, 0, 0, 0, 1, 0, 0, 0, 0}, 0, 10);
        writeName(out, name + ".local");
        out.write(new byte[] {0, 1, (byte) 0x80, 1, 0, 0, 0, 120, 0, 4}, 0, 10);
        out.write(ip, 0, 4);
        return out.toByteArray();
    }
}
