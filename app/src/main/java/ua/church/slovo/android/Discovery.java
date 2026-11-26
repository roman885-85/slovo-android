package ua.church.slovo.android;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.DatagramPacket;
import java.net.HttpURLConnection;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.MulticastSocket;
import java.net.NetworkInterface;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

/// Пошук приймачів у мережі — без бібліотек Google чи Apple, лише відкриті
/// протоколи (і без нічого з Android, тож перевіряється й на комп'ютері).
///
///  • mDNS / DNS-SD (RFC 6762, 6763): «хто тут _googlecast._tcp?» —
///    Chromecast, телевізори з Chromecast усередині, Google TV;
///    «_airplay._tcp?» — Apple TV, телевізори й програми з AirPlay. Питаємо
///    з власного порту — пристрої відповідають прямо нам (так звана «одноразова
///    відповідь»), тож не треба займати порт 5353, який тримає Android.
///  • SSDP (UPnP): «хто тут MediaRenderer?» — телевізори Samsung, LG, Sony,
///    Philips, приставки з DLNA; потім читаємо опис пристрою (XML), звідки
///    беремо назву й адресу керування відтворенням (AVTransport).
///  • за адресою чи ім'ям: питаємо саме цей пристрій тими самими способами,
///    а якщо мовчить — пробуємо порти: 8009 (Chromecast), 7000 (AirPlay).
///
/// Що знайдено, віддаємо в `Sink` рядком `Found`; що з ним робити — вирішує
/// `Outputs`.
final class Discovery {

    static final String CAST = "Chromecast", DLNA = "DLNA", AIRPLAY = "AirPlay";

    static final String SVC_CAST = "_googlecast._tcp.local", SVC_AIRPLAY = "_airplay._tcp.local";

    /// Знайдений приймач.
    static final class Found {
        String kind = "", name = "", host = "", model = "";
        /// Стала мітка пристрою (Chromecast id, AirPlay deviceid, UPnP UDN) — щоб упізнати його й з іншою адресою.
        String uid = "";
        int port;
        /// DLNA: адреси керування відтворенням і переліку форматів.
        String control = "", connection = "";
        /// Чи вміє показувати картинку (а не лише звук: колонки Google Home, HomePod).
        boolean video = true;

        @Override
        public String toString() {
            return kind + " «" + name + "» " + host + ":" + port + (model.isEmpty() ? "" : " " + model) + (video ? "" : " [лише звук]")
                + (uid.isEmpty() ? "" : " uid=" + uid) + (control.isEmpty() ? "" : " control=" + control);
        }
    }

    interface Sink { void found(Found f); }

    private Discovery() { }

    // MARK: Мережа

    /// Адреса цього пристрою в локальній мережі (IPv4), щоб питати саме через Wi-Fi, а не мобільний інтернет.
    static InetAddress local(String ip) {
        try {
            return ip == null || ip.isEmpty() ? null : InetAddress.getByName(ip);
        } catch (Exception e) {
            return null;
        }
    }

    private static MulticastSocket socket(InetAddress local, int ttl) throws Exception {
        MulticastSocket s = new MulticastSocket(0);
        s.setTimeToLive(ttl);
        if (local != null) {
            try {
                NetworkInterface ni = NetworkInterface.getByInetAddress(local);
                if (ni != null) s.setNetworkInterface(ni);
            } catch (Exception ignored) { }
        }
        return s;
    }

    // MARK: mDNS

    /// Спитати мережу (або один пристрій, якщо `target` не порожній) про служби й чекати відповідей `ms` мілісекунд.
    static void mdns(InetAddress local, String target, int ms, Sink sink, String... services) {
        Mdns answers = new Mdns();
        try (MulticastSocket s = socket(local, 255)) {
            byte[] query = query(0x5A17, services, 12);
            InetAddress to = InetAddress.getByName(target == null || target.isEmpty() ? "224.0.0.251" : target);
            long until = System.currentTimeMillis() + ms;
            long nextAsk = 0;
            int asked = 0;
            byte[] buf = new byte[9000];
            while (System.currentTimeMillis() < until) {
                if (asked < 2 && System.currentTimeMillis() >= nextAsk) {
                    // Двічі: на Wi-Fi пакети груповій адресі губляться частіше за звичайні.
                    s.send(new DatagramPacket(query, query.length, to, 5353));
                    asked++;
                    nextAsk = System.currentTimeMillis() + 700;
                }
                s.setSoTimeout((int) Math.max(1, Math.min(200, until - System.currentTimeMillis())));
                DatagramPacket p = new DatagramPacket(buf, buf.length);
                try {
                    s.receive(p);
                } catch (SocketTimeoutException e) {
                    continue;
                }
                answers.read(buf, p.getLength(), p.getAddress());
                for (Found f : answers.complete()) sink.found(f);
            }
        } catch (Exception ignored) {
            // мережі немає чи групові пакети заборонені — лишаються інші способи
        }
    }

    /// Адреса пристрою на ім'я «щось.local» (mDNS); порожньо — ніхто не відповів.
    static String resolveLocal(InetAddress local, String name, int ms) {
        String host = name.toLowerCase(Locale.ROOT).endsWith(".local") ? name : name + ".local";
        try (MulticastSocket s = socket(local, 255)) {
            ByteArrayOutputStream q = new ByteArrayOutputStream();
            q.write(new byte[] {0x5A, 0x18, 0, 0, 0, 1, 0, 0, 0, 0, 0, 0});
            writeName(q, host);
            q.write(new byte[] {0, 1, 0, 1});
            byte[] query = q.toByteArray();
            InetAddress group = InetAddress.getByName("224.0.0.251");
            long until = System.currentTimeMillis() + ms;
            int asked = 0;
            long nextAsk = 0;
            byte[] buf = new byte[9000];
            while (System.currentTimeMillis() < until) {
                if (asked < 2 && System.currentTimeMillis() >= nextAsk) {
                    s.send(new DatagramPacket(query, query.length, group, 5353));
                    asked++;
                    nextAsk = System.currentTimeMillis() + 600;
                }
                s.setSoTimeout((int) Math.max(1, Math.min(200, until - System.currentTimeMillis())));
                DatagramPacket p = new DatagramPacket(buf, buf.length);
                try {
                    s.receive(p);
                } catch (SocketTimeoutException e) {
                    continue;
                }
                Mdns m = new Mdns();
                m.read(buf, p.getLength(), p.getAddress());
                String ip = m.address.get(host.toLowerCase(Locale.ROOT));
                if (ip != null) return ip;
            }
        } catch (Exception ignored) { }
        return "";
    }

    /// Питання mDNS: записи PTR для кожної служби.
    private static byte[] query(int id, String[] services, int type) throws Exception {
        ByteArrayOutputStream q = new ByteArrayOutputStream();
        q.write(new byte[] {(byte) (id >> 8), (byte) id, 0, 0, 0, (byte) services.length, 0, 0, 0, 0, 0, 0});
        for (String svc : services) {
            writeName(q, svc);
            q.write(new byte[] {0, (byte) type, 0, 1});
        }
        return q.toByteArray();
    }

    private static void writeName(ByteArrayOutputStream out, String name) {
        for (String part : name.split("\\.")) {
            if (part.isEmpty()) continue;
            byte[] bytes = part.getBytes(StandardCharsets.UTF_8);
            out.write(bytes.length);
            out.write(bytes, 0, bytes.length);
        }
        out.write(0);
    }

    /// Відповіді mDNS, зібрані з кількох пакетів: записи PTR, SRV, TXT і A.
    static final class Mdns {
        /// служба → примірники
        final HashMap<String, HashSet<String>> instances = new HashMap<>();
        /// примірник → {вузол, порт}
        final HashMap<String, Object[]> srv = new HashMap<>();
        final HashMap<String, Map<String, String>> txt = new HashMap<>();
        /// вузол (у нижньому регістрі) → IPv4
        final HashMap<String, String> address = new HashMap<>();
        /// примірник → хто відповів (якщо запису A не прислали)
        final HashMap<String, String> sender = new HashMap<>();
        private final HashSet<String> reported = new HashSet<>();

        void read(byte[] b, int len, InetAddress from) {
            if (len < 12 || (b[2] & 0x80) == 0) return;   // лише відповіді
            int questions = u16(b, 4);
            int records = u16(b, 6) + u16(b, 8) + u16(b, 10);
            int[] at = {12};
            for (int i = 0; i < questions; i++) {
                if (readName(b, len, at) == null) return;
                at[0] += 4;
            }
            for (int i = 0; i < records && at[0] < len; i++) {
                String name = readName(b, len, at);
                if (name == null || at[0] + 10 > len) return;
                int type = u16(b, at[0]);
                int rdlen = u16(b, at[0] + 8);
                int data = at[0] + 10;
                if (data + rdlen > len) return;
                String key = name.toLowerCase(Locale.ROOT);
                if (type == 12) {                    // PTR: служба → примірник
                    int[] p = {data};
                    String instance = readName(b, len, p);
                    if (instance != null) {
                        HashSet<String> set = instances.get(key);
                        if (set == null) instances.put(key, set = new HashSet<>());
                        set.add(instance);
                        if (from instanceof Inet4Address) sender.put(instance.toLowerCase(Locale.ROOT), from.getHostAddress());
                    }
                } else if (type == 33 && rdlen > 6) { // SRV: пріоритет, вага, порт, вузол
                    int port = u16(b, data + 4);
                    int[] p = {data + 6};
                    String target = readName(b, len, p);
                    if (target != null) srv.put(key, new Object[] {target.toLowerCase(Locale.ROOT), port});
                    if (from instanceof Inet4Address) sender.put(key, from.getHostAddress());
                } else if (type == 16) {             // TXT: рядки «ключ=значення»
                    HashMap<String, String> map = new HashMap<>();
                    int p = data;
                    while (p < data + rdlen) {
                        int n = b[p] & 0xFF;
                        if (p + 1 + n > data + rdlen) break;
                        String kv = new String(b, p + 1, n, StandardCharsets.UTF_8);
                        int eq = kv.indexOf('=');
                        if (eq > 0) map.put(kv.substring(0, eq).toLowerCase(Locale.ROOT), kv.substring(eq + 1));
                        else if (!kv.isEmpty()) map.put(kv.toLowerCase(Locale.ROOT), "");
                        p += 1 + n;
                    }
                    txt.put(key, map);
                } else if (type == 1 && rdlen == 4) { // A
                    address.put(key, (b[data] & 0xFF) + "." + (b[data + 1] & 0xFF) + "." + (b[data + 2] & 0xFF) + "." + (b[data + 3] & 0xFF));
                }
                at[0] = data + rdlen;
            }
        }

        /// Примірники, про які вже відомо все потрібне і яких ще не віддавали.
        ArrayList<Found> complete() {
            ArrayList<Found> out = new ArrayList<>();
            for (Map.Entry<String, HashSet<String>> e : instances.entrySet()) {
                String service = e.getKey();
                // Інші служби (для перевірки на комп'ютері) — під назвою служби; Outputs їх не бере.
                String kind = service.startsWith("_googlecast") ? CAST : service.startsWith("_airplay") ? AIRPLAY : service;
                for (String instance : e.getValue()) {
                    String key = instance.toLowerCase(Locale.ROOT);
                    if (reported.contains(key)) continue;
                    Object[] s = srv.get(key);
                    Map<String, String> t = txt.get(key);
                    if (s == null || t == null) continue;
                    String ip = address.get((String) s[0]);
                    if (ip == null) ip = sender.get(key);
                    if (ip == null) continue;
                    reported.add(key);
                    Found f = new Found();
                    f.host = ip;
                    f.port = (Integer) s[1];
                    String label = instance.length() > service.length() + 1 ? instance.substring(0, instance.length() - service.length() - 1) : instance;
                    fill(f, kind, label, t);
                    out.add(f);
                }
            }
            return out;
        }
    }

    /// Назва, модель і що вміє — із записів TXT служби (однаково для mDNS і для пошуку силами Android).
    static void fill(Found f, String kind, String label, Map<String, String> t) {
        f.kind = kind;
        if (kind.equals(CAST)) {
            f.name = t.containsKey("fn") && !t.get("fn").isEmpty() ? t.get("fn") : label;
            f.model = t.containsKey("md") ? t.get("md") : "";
            f.uid = t.containsKey("id") ? t.get("id") : "";
            // ca — що вміє пристрій; біт 0 — виводить відео (колонки Google Home його не мають).
            String ca = t.get("ca");
            if (ca != null && !ca.isEmpty()) {
                try {
                    f.video = (Long.parseLong(ca.trim()) & 1) != 0;
                } catch (NumberFormatException ignored) { }
            }
        } else if (kind.equals(AIRPLAY)) {
            f.name = label;
            f.model = t.containsKey("model") ? t.get("model") : "";
            f.uid = t.containsKey("deviceid") ? t.get("deviceid") : "";
            // features — біти можливостей; біт 0 — відео (HomePod і колонки його не мають).
            String features = t.get("features");
            if (features != null && !features.isEmpty()) {
                try {
                    String low = features.split(",")[0].trim().toLowerCase(Locale.ROOT).replace("0x", "");
                    f.video = (Long.parseLong(low, 16) & 1) != 0;
                } catch (NumberFormatException ignored) { }
            }
        } else {
            f.name = label;
        }
    }

    private static int u16(byte[] b, int at) { return ((b[at] & 0xFF) << 8) | (b[at + 1] & 0xFF); }

    static String readName(byte[] b, int len, int[] at) {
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
                if (p + 1 >= len || ++jumps > 20) return null;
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

    // MARK: SSDP (UPnP / DLNA)

    private static final String[] RENDERER = {"urn:schemas-upnp-org:device:MediaRenderer:1", "urn:schemas-upnp-org:service:AVTransport:1"};

    /// Спитати мережу (або один пристрій `target`) про програвачі DLNA; описи читаються паралельно.
    static void ssdp(InetAddress local, String target, int ms, Sink sink) {
        HashSet<String> seen = new HashSet<>();
        ArrayList<Thread> readers = new ArrayList<>();
        boolean direct = target != null && !target.isEmpty();
        try (MulticastSocket s = socket(local, 4)) {
            InetAddress to = InetAddress.getByName(direct ? target : "239.255.255.250");
            long until = System.currentTimeMillis() + ms;
            int asked = 0;
            long nextAsk = 0;
            byte[] buf = new byte[4096];
            while (System.currentTimeMillis() < until) {
                if (asked < 2 && System.currentTimeMillis() >= nextAsk) {
                    for (String st : RENDERER) {
                        String ask = "M-SEARCH * HTTP/1.1\r\nHOST: " + (direct ? target : "239.255.255.250") + ":1900\r\nMAN: \"ssdp:discover\"\r\n"
                            + (direct ? "" : "MX: 2\r\n") + "ST: " + st + "\r\nUSER-AGENT: Android UPnP/1.1 Slovo/1.0\r\n\r\n";
                        byte[] data = ask.getBytes(StandardCharsets.US_ASCII);
                        s.send(new DatagramPacket(data, data.length, to, 1900));
                    }
                    asked++;
                    nextAsk = System.currentTimeMillis() + 800;
                }
                s.setSoTimeout((int) Math.max(1, Math.min(200, until - System.currentTimeMillis())));
                DatagramPacket p = new DatagramPacket(buf, buf.length);
                try {
                    s.receive(p);
                } catch (SocketTimeoutException e) {
                    continue;
                }
                String location = header(new String(buf, 0, p.getLength(), StandardCharsets.UTF_8), "location");
                if (location.isEmpty() || !seen.add(location)) continue;
                Thread t = new Thread(() -> {
                    Found f = describe(location);
                    if (f != null) sink.found(f);
                }, "slovo-upnp");
                t.setDaemon(true);
                t.start();
                readers.add(t);
            }
        } catch (Exception ignored) { }
        for (Thread t : readers) {
            try { t.join(5000); } catch (InterruptedException ignored) { }
        }
    }

    /// Значення заголовка HTTP/SSDP (без урахування регістру); порожньо — немає.
    static String header(String message, String name) {
        for (String line : message.split("\r\n")) {
            int colon = line.indexOf(':');
            if (colon > 0 && line.substring(0, colon).trim().equalsIgnoreCase(name)) return line.substring(colon + 1).trim();
        }
        return "";
    }

    /// Прочитати опис пристрою UPnP; `null` — це не програвач (роутер, сховище).
    static Found describe(String location) {
        try {
            String xml = new String(get(location, 4000), StandardCharsets.UTF_8);
            int av = xml.indexOf("urn:schemas-upnp-org:service:AVTransport");
            if (av < 0) return null;
            // Програвач може бути вкладеним пристроєм (телевізор → «MediaRenderer»): назва — найближча перед службою.
            String before = xml.substring(0, av);
            Found f = new Found();
            f.kind = DLNA;
            f.name = last(before, "friendlyName");
            String maker = last(before, "manufacturer"), model = last(before, "modelName");
            f.model = (maker + " " + model).trim();
            f.uid = last(before, "UDN").replace("uuid:", "");
            int end = xml.indexOf("</service>", av);
            String control = tag(xml.substring(av, end < 0 ? xml.length() : end), "controlURL");
            if (control.isEmpty()) return null;
            URL base = new URL(location);
            String urlBase = tag(xml, "URLBase");
            if (!urlBase.isEmpty()) base = new URL(urlBase);
            f.control = new URL(base, control).toString();
            int cm = xml.indexOf("urn:schemas-upnp-org:service:ConnectionManager");
            if (cm >= 0) {
                int cmEnd = xml.indexOf("</service>", cm);
                String c = tag(xml.substring(cm, cmEnd < 0 ? xml.length() : cmEnd), "controlURL");
                if (!c.isEmpty()) f.connection = new URL(base, c).toString();
            }
            f.host = base.getHost();
            f.port = base.getPort() > 0 ? base.getPort() : 80;
            if (f.name.isEmpty()) f.name = f.model.isEmpty() ? f.host : f.model;
            f.name = unescape(f.name);
            f.model = unescape(f.model);
            return f;
        } catch (Exception e) {
            return null;
        }
    }

    private static String tag(String xml, String name) {
        int a = xml.indexOf("<" + name + ">");
        int b = a < 0 ? -1 : xml.indexOf("</" + name + ">", a);
        return a < 0 || b < 0 ? "" : xml.substring(a + name.length() + 2, b).trim();
    }

    /// Останнє входження тега в тексті (найближче до місця, де шукали).
    private static String last(String xml, String name) {
        int a = xml.lastIndexOf("<" + name + ">");
        int b = a < 0 ? -1 : xml.indexOf("</" + name + ">", a);
        return a < 0 || b < 0 ? "" : xml.substring(a + name.length() + 2, b).trim();
    }

    private static String unescape(String s) {
        return s.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'").replace("&amp;", "&");
    }

    static byte[] get(String url, int timeoutMs) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(timeoutMs);
        c.setReadTimeout(timeoutMs);
        c.setRequestProperty("User-Agent", "Slovo/1.0 UPnP/1.1");
        try (InputStream in = c.getInputStream()) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0 && out.size() < 1 << 20) out.write(buf, 0, n);
            return out.toByteArray();
        } finally {
            c.disconnect();
        }
    }

    /// DLNA: які формати бере програвач (GetProtocolInfo, рядок Sink); порожньо — не сказав.
    static String protocolInfo(String connection) {
        if (connection == null || connection.isEmpty()) return "";
        try {
            String body = "<?xml version=\"1.0\" encoding=\"utf-8\"?><s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\""
                + " s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\"><s:Body><u:GetProtocolInfo"
                + " xmlns:u=\"urn:schemas-upnp-org:service:ConnectionManager:1\"/></s:Body></s:Envelope>";
            HttpURLConnection c = (HttpURLConnection) new URL(connection).openConnection();
            c.setConnectTimeout(4000);
            c.setReadTimeout(5000);
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "text/xml; charset=\"utf-8\"");
            c.setRequestProperty("SOAPACTION", "\"urn:schemas-upnp-org:service:ConnectionManager:1#GetProtocolInfo\"");
            byte[] data = body.getBytes(StandardCharsets.UTF_8);
            c.setFixedLengthStreamingMode(data.length);
            c.getOutputStream().write(data);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            try (InputStream in = c.getInputStream()) {
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0 && out.size() < 1 << 20) out.write(buf, 0, n);
            } finally {
                c.disconnect();
            }
            return unescape(tag(out.toString("UTF-8"), "Sink"));
        } catch (Exception e) {
            return "";
        }
    }

    // MARK: За адресою чи ім'ям

    /// Що за приймач (чи кілька) на цій адресі: питаємо його mDNS і SSDP, а мовчить — пробуємо порти.
    static ArrayList<Found> probe(InetAddress local, String host, int port) {
        ArrayList<Found> out = new ArrayList<>();
        Sink add = f -> {
            synchronized (out) {
                for (Found known : out) if (known.kind.equals(f.kind) && known.host.equals(f.host) && known.port == f.port) return;
                out.add(f);
            }
        };
        Thread m = new Thread(() -> mdns(local, host, 1500, add, SVC_CAST, SVC_AIRPLAY));
        Thread u = new Thread(() -> ssdp(local, host, 1800, add));
        m.start();
        u.start();
        try {
            m.join(3000);
            u.join(8000);
        } catch (InterruptedException ignored) { }
        boolean cast = false, airplay = false;
        synchronized (out) {
            for (Found f : out) {
                cast |= f.kind.equals(CAST);
                airplay |= f.kind.equals(AIRPLAY);
            }
        }
        // Порт названо — пробуємо лише його; ні — звичні порти.
        if (!cast && (port <= 0 || port == 8009) && castAnswers(host, port > 0 ? port : 8009)) {
            Found f = new Found();
            f.kind = CAST;
            f.host = host;
            f.port = port > 0 ? port : 8009;
            f.name = castName(host);
            add.found(f);
        }
        if (!airplay && (port <= 0 || port == 7000 || port == 7100)) {
            Found f = airplayInfo(host, port > 0 ? port : 7000);
            if (f != null) add.found(f);
        }
        if (port > 0 && port != 8009 && port != 7000) {
            // Названо інший порт — може, це адреса опису DLNA (http://…:порт/…xml) чи веб-сервер програвача.
            Found d = describe("http://" + host + ":" + port + "/description.xml");
            if (d != null) add.found(d);
        }
        return out;
    }

    /// Назва Chromecast з його сторінки налаштувань (eureka_info); не відповів — адреса.
    static String castName(String host) {
        for (String url : new String[] {"http://" + host + ":8008/setup/eureka_info?params=name", "https://" + host + ":8443/setup/eureka_info?params=name"}) {
            try {
                HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
                if (c instanceof javax.net.ssl.HttpsURLConnection) {
                    SSLContext tls = SSLContext.getInstance("TLS");
                    tls.init(null, new TrustManager[] {trustAll()}, new SecureRandom());
                    ((javax.net.ssl.HttpsURLConnection) c).setSSLSocketFactory(tls.getSocketFactory());
                    ((javax.net.ssl.HttpsURLConnection) c).setHostnameVerifier((h, session) -> true);
                }
                c.setConnectTimeout(1500);
                c.setReadTimeout(2500);
                String json;
                try (InputStream in = c.getInputStream()) {
                    ByteArrayOutputStream out = new ByteArrayOutputStream();
                    byte[] buf = new byte[4096];
                    int n;
                    while ((n = in.read(buf)) > 0 && out.size() < 65536) out.write(buf, 0, n);
                    json = out.toString("UTF-8");
                } finally {
                    c.disconnect();
                }
                java.util.regex.Matcher m = java.util.regex.Pattern.compile("\"name\"\\s*:\\s*\"([^\"]+)\"").matcher(json);
                if (m.find()) return m.group(1);
            } catch (Exception ignored) { }
        }
        return host;
    }

    /// Чи відповідає на порті Chromecast (TLS-розмова CASTv2 починається).
    static boolean castAnswers(String host, int port) {
        try (Socket plain = new Socket()) {
            plain.connect(new InetSocketAddress(host, port), 1500);
            SSLContext tls = SSLContext.getInstance("TLS");
            tls.init(null, new TrustManager[] {trustAll()}, new SecureRandom());
            SSLSocket s = (SSLSocket) tls.getSocketFactory().createSocket(plain, host, port, true);
            s.setSoTimeout(2500);
            s.startHandshake();
            s.close();
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /// AirPlay відповідає на GET /info (новіші) чи /server-info (старші); `null` — це не AirPlay.
    static Found airplayInfo(String host, int port) {
        for (String path : new String[] {"/info", "/server-info"}) {
            try {
                HttpURLConnection c = (HttpURLConnection) new URL("http://" + host + ":" + port + path).openConnection();
                c.setConnectTimeout(1500);
                c.setReadTimeout(2500);
                c.setRequestProperty("User-Agent", "AirPlay/320.20");
                int code = c.getResponseCode();
                String server = c.getHeaderField("Server");
                c.disconnect();
                // Будь-яка відповідь з сервером AirTunes/AirPlay — це він (403 — просить парування, але це теж AirPlay).
                if (code > 0 && (code == 200 || server != null && server.toLowerCase(Locale.ROOT).contains("air"))) {
                    Found f = new Found();
                    f.kind = AIRPLAY;
                    f.host = host;
                    f.port = port;
                    f.name = host;
                    return f;
                }
            } catch (Exception ignored) { }
        }
        return null;
    }

    static X509TrustManager trustAll() {
        // Chromecast підписує сертифікат сам — перевіряти його нічим; мережа локальна.
        return new X509TrustManager() {
            @Override
            public void checkClientTrusted(X509Certificate[] chain, String type) { }

            @Override
            public void checkServerTrusted(X509Certificate[] chain, String type) { }

            @Override
            public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
        };
    }

    /// Перевірка на комп'ютері: `java Discovery [адреса]` — що видно в мережі (або на одній адресі).
    public static void main(String[] args) throws Exception {
        InetAddress local = args.length > 1 ? InetAddress.getByName(args[1]) : null;
        if (args.length > 0 && !args[0].equals("-")) {
            for (Found f : probe(local, args[0], args.length > 2 ? Integer.parseInt(args[2]) : 0)) System.out.println(f);
            return;
        }
        Sink print = f -> System.out.println(f);
        Thread m = new Thread(() -> mdns(local, null, 3000, print, SVC_CAST, SVC_AIRPLAY, "_companion-link._tcp.local"));
        m.start();
        ssdp(local, null, 3500, print);
        m.join();
    }
}
