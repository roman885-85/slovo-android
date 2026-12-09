package ua.church.slovo.android;

import android.content.Context;
import android.content.Intent;
import android.media.MediaRouter;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.net.wifi.WifiManager;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.MulticastSocket;
import java.net.Socket;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedList;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;

/// Бездротові приймачі: Chromecast, телевізори з DLNA й AirPlay, екрани Miracast.
///
/// Програма шукає їх сама, поки працює: одразу після запуску, далі раз на
/// дві хвилини, а поки відкрито «Виводи» → «Бездротові екрани» — кожні
/// 15 секунд; ще й слухає, як телевізори DLNA самі повідомляють про себе.
/// Як саме шукаємо — у `Discovery` (mDNS, SSDP); паралельно — пошук силами
/// Android (NsdManager), бо на деяких телефонах він бачить те, чого не
/// бачимо ми, і навпаки. Miracast шукає лише сам Android: його екрани
/// беремо зі списку Android (MediaRouter), а підключений Miracast стає
/// звичайним другим екраном, на який `Displays` виводить зал.
///
/// Показати можна трьома способами (налаштування «Що показують приймачі»):
///  • «Кадри й відео» — приймач забирає з нашого сервера кадр зали
///    (`/frame.jpg`) чи файл відео (`/media`); слайди змінюються за
///    частку секунди, але YouTube і титри поверх відео туди не потрапляють;
///  • «Потік зали» — той самий кадр зали, що йде в NDI, відео H.264 зі
///    звуком: HLS (`/live.m3u8`) для Chromecast і AirPlay, безперервний
///    MPEG-TS (`/live.ts`) для DLNA. Видно все, що бачить зал, але із
///    затримкою кілька секунд (приймачі накопичують запас);
///  • «Сторінка зали» (лише Chromecast) — приймач відкриває сторінку зали.
///
/// Приймач, на якому вже показували, програма пам'ятає й наступного разу
/// підключається до нього знову сама (налаштування «Знову підключатися до
/// знайомих»). Підключитись можна й за адресою чи ім'ям — коли пошук
/// пристрою не бачить (інша підмережа, гостьовий Wi-Fi).
final class Outputs implements Stage.Listener, Stage.FocusListener, Media.Listener {

    static final String CAST = Discovery.CAST, DLNA = Discovery.DLNA, AIRPLAY = Discovery.AIRPLAY, MIRACAST = "Miracast";

    /// Що показують приймачі.
    static final int MODE_FRAMES = 0, MODE_PAGE = 1, MODE_STREAM = 2;

    static final class Device {
        String kind = "", name = "", host = "", id = "", model = "", uid = "";
        int port;
        /// DLNA: адреса керування відтворенням і переліку форматів.
        String control = "", connection = "";
        boolean connected;
        /// Чи показує картинку (колонки, що вміють лише звук, у переліку не показуємо).
        boolean video = true;
        /// Додано вручну (за адресою) — не зникає, навіть якщо пошук його не бачить.
        boolean manual;
        /// На ньому вже показували — пам'ятаємо між запусками; `on` — показував, коли «Слово» закрили.
        boolean remembered, on;
        /// Коли востаннє бачили в мережі (0 — цього запуску ще ні).
        long seen;
        String state = "";
        /// Chromecast, потік зали: скільки секунд екран телевізора відстає від ефіру (-1 — не знаємо); міряє сам приймач.
        volatile double latency = -1;
        /// Затримку виміряно від кадру в кодері до екрана (живий потік); інакше — лише відставання приймача HLS від краю
        /// свого потоку, справжня затримка більша (приймач ще тримає запас).
        volatile boolean latencyExact;
        Session session;
        /// Miracast: маршрут Android.
        Object route;
        private boolean autoTried;
        /// Повторні підключення після обриву (щоб не крутитись без кінця).
        private long lostWindow;
        private int lostCount;
    }

    /// Розмова з одним приймачем.
    interface Session {
        void open() throws Exception;
        /// Показати те, що зараз у залі.
        void push() throws Exception;
        /// Стан відтворення змінився (пауза, перемотування).
        void media() throws Exception;
        void close();
    }

    static final ArrayList<Device> devices = new ArrayList<>();
    static Runnable onChange;
    /// Чи йде зараз пошук і коли закінчився останній.
    static volatile boolean scanning;
    static volatile long lastScan;
    /// Розділ «Бездротові екрани» відкрито — шукати частіше.
    static volatile boolean watching;

    private static final Outputs I = new Outputs();
    private static final Handler main = new Handler(Looper.getMainLooper());
    private static final ExecutorService pool = Executors.newCachedThreadPool();
    private static Context app;
    private static NsdManager nsd;
    private static WifiManager.MulticastLock lock;
    private static final ArrayList<NsdManager.DiscoveryListener> listeners = new ArrayList<>();
    private static final LinkedList<NsdServiceInfo> toResolve = new LinkedList<>();
    private static boolean resolving;
    private static volatile boolean started;
    private static volatile boolean rescanNow;
    private static MulticastSocket notify;
    private static MediaRouter router;

    private Outputs() { }

    // MARK: Пошук

    static void start(Context context) {
        if (started) return;
        started = true;
        app = context.getApplicationContext();
        Stage.add((Stage.Listener) I);
        Stage.add((Stage.FocusListener) I);
        Media.I.add(I);
        try {
            WifiManager wifi = (WifiManager) app.getSystemService(Context.WIFI_SERVICE);
            if (wifi != null) {
                lock = wifi.createMulticastLock("slovo");
                lock.setReferenceCounted(false);
                lock.acquire();
            }
        } catch (Exception ignored) { }
        load();
        startNsd();
        startRoutes();
        Thread loop = new Thread(Outputs::loop, "slovo-find");
        loop.setDaemon(true);
        loop.start();
        Thread listen = new Thread(Outputs::listenNotify, "slovo-ssdp-notify");
        listen.setDaemon(true);
        listen.start();
    }

    static void stop() {
        if (!started) return;
        started = false;
        Stage.remove((Stage.Listener) I);
        Stage.remove((Stage.FocusListener) I);
        Media.I.remove(I);
        for (Device d : new ArrayList<>(devices)) if (d.session != null) close(d);
        stopNsd();
        try { if (router != null) router.removeCallback(routes); } catch (Exception ignored) { }
        try { if (notify != null) notify.close(); } catch (Exception ignored) { }
        try { if (lock != null) lock.release(); } catch (Exception ignored) { }
    }

    /// Шукати зараз (кнопка «Шукати знову», відкрили розділ).
    static void rescan() {
        rescanNow = true;
        if (nsd != null) {
            stopNsd();
            startNsd();
        }
    }

    /// Пошук по колу: одразу, далі раз на 2 хв, а поки розділ відкрито — раз на 15 с.
    private static void loop() {
        while (started) {
            MainActivity a = MainActivity.self;
            boolean open = watching && a != null && a.active == a.outputs;
            long period = open ? 15_000 : 120_000;
            if (rescanNow || System.currentTimeMillis() - lastScan >= period) {
                rescanNow = false;
                scanOnce();
            }
            try { Thread.sleep(500); } catch (InterruptedException e) { return; }
        }
    }

    private static void scanOnce() {
        String ip = Server.ip();
        if (ip.isEmpty()) {
            lastScan = System.currentTimeMillis();
            return;
        }
        scanning = true;
        changed();
        InetAddress local = Discovery.local(ip);
        Discovery.Sink sink = f -> main.post(() -> merge(f, false));
        Thread m = new Thread(() -> Discovery.mdns(local, null, 3000, sink, Discovery.SVC_CAST, Discovery.SVC_AIRPLAY), "slovo-mdns-find");
        m.start();
        Discovery.ssdp(local, null, 3500, sink);
        try { m.join(4000); } catch (InterruptedException ignored) { }
        scanning = false;
        lastScan = System.currentTimeMillis();
        main.post(Outputs::expire);
        changed();
    }

    /// Телевізори DLNA самі оголошують себе (NOTIFY) — слухаємо, щоб бачити їх і між пошуками.
    private static void listenNotify() {
        java.util.HashMap<String, Long> recent = new java.util.HashMap<>();
        try {
            MulticastSocket s = new MulticastSocket(null);
            s.setReuseAddress(true);
            s.bind(new InetSocketAddress(1900));
            s.joinGroup(InetAddress.getByName("239.255.255.250"));
            notify = s;
            byte[] buf = new byte[4096];
            while (started) {
                DatagramPacket p = new DatagramPacket(buf, buf.length);
                s.receive(p);
                String text = new String(buf, 0, p.getLength(), StandardCharsets.UTF_8);
                if (!text.startsWith("NOTIFY")) continue;
                String nt = Discovery.header(text, "nt"), nts = Discovery.header(text, "nts");
                if (!nt.contains("MediaRenderer") && !nt.contains("AVTransport")) continue;
                if (nts.contains("byebye")) {
                    String usn = Discovery.header(text, "usn");
                    main.post(() -> gone(usn));
                    continue;
                }
                String location = Discovery.header(text, "location");
                if (location.isEmpty()) continue;
                Long last = recent.get(location);
                if (last != null && System.currentTimeMillis() - last < 60_000) continue;
                recent.put(location, System.currentTimeMillis());
                pool.execute(() -> {
                    Discovery.Found f = Discovery.describe(location);
                    if (f != null) main.post(() -> merge(f, false));
                });
            }
        } catch (Exception ignored) {
            // порт 1900 зайнятий чи мережі немає — лишається пошук запитами
        }
    }

    /// Телевізор попрощався (вимкнули) — прибрати, якщо на ньому зараз не показуємо.
    private static void gone(String usn) {
        for (Device d : new ArrayList<>(devices)) {
            if (!d.kind.equals(DLNA) || d.uid.isEmpty() || !usn.contains(d.uid) || d.session != null) continue;
            if (d.remembered || d.manual) d.seen = 0; else devices.remove(d);
            changed();
        }
    }

    /// Хто давно не відповідав (вимкнули, пішов з мережі) — прибрати з переліку.
    private static void expire() {
        long now = System.currentTimeMillis();
        boolean any = false;
        for (Device d : new ArrayList<>(devices)) {
            if (d.kind.equals(MIRACAST) || d.session != null || d.seen == 0 || now - d.seen < 6 * 60_000) continue;
            if (d.remembered || d.manual) d.seen = 0; else devices.remove(d);
            any = true;
        }
        if (any) changed();
    }

    // MARK: Пошук силами Android

    private static void startNsd() {
        try {
            nsd = (NsdManager) app.getSystemService(Context.NSD_SERVICE);
            discover("_googlecast._tcp.");
            discover("_airplay._tcp.");
        } catch (Exception ignored) { }
    }

    private static void stopNsd() {
        for (NsdManager.DiscoveryListener l : listeners) {
            try { nsd.stopServiceDiscovery(l); } catch (Exception ignored) { }
        }
        listeners.clear();
    }

    private static void discover(String type) {
        NsdManager.DiscoveryListener l = new NsdManager.DiscoveryListener() {
            @Override
            public void onStartDiscoveryFailed(String t, int code) { }

            @Override
            public void onStopDiscoveryFailed(String t, int code) { }

            @Override
            public void onDiscoveryStarted(String t) { }

            @Override
            public void onDiscoveryStopped(String t) { }

            @Override
            public void onServiceFound(NsdServiceInfo info) {
                // Android до 14 розв'язує лише одну службу за раз — ставимо в чергу.
                synchronized (toResolve) { toResolve.add(info); }
                resolveNext();
            }

            @Override
            public void onServiceLost(NsdServiceInfo info) { }
        };
        listeners.add(l);
        nsd.discoverServices(type, NsdManager.PROTOCOL_DNS_SD, l);
    }

    private static void resolveNext() {
        NsdServiceInfo next;
        synchronized (toResolve) {
            if (resolving || toResolve.isEmpty()) return;
            next = toResolve.removeFirst();
            resolving = true;
        }
        String wanted = next.getServiceType() != null && next.getServiceType().contains("airplay") ? AIRPLAY : CAST;
        try {
            nsd.resolveService(next, new NsdManager.ResolveListener() {
                @Override
                public void onResolveFailed(NsdServiceInfo info, int code) { done(); }

                @Override
                public void onServiceResolved(NsdServiceInfo info) {
                    try {
                        Discovery.Found f = new Discovery.Found();
                        f.host = info.getHost().getHostAddress();
                        f.port = info.getPort();
                        HashMap<String, String> txt = new HashMap<>();
                        Map<String, byte[]> raw = info.getAttributes();
                        if (raw != null) {
                            for (Map.Entry<String, byte[]> e : raw.entrySet()) {
                                txt.put(e.getKey().toLowerCase(Locale.ROOT), e.getValue() == null ? "" : new String(e.getValue(), StandardCharsets.UTF_8));
                            }
                        }
                        Discovery.fill(f, wanted, info.getServiceName(), txt);
                        if (f.host.contains(":")) return;   // лише IPv4 — так само, як і наш сервер
                        main.post(() -> merge(f, false));
                    } catch (Exception ignored) {
                    } finally {
                        done();
                    }
                }

                private void done() {
                    synchronized (toResolve) { resolving = false; }
                    resolveNext();
                }
            });
        } catch (Exception e) {
            synchronized (toResolve) { resolving = false; }
        }
    }

    // MARK: Miracast (бездротові екрани Android)

    private static final MediaRouter.Callback routes = new MediaRouter.SimpleCallback() {
        @Override
        public void onRouteAdded(MediaRouter r, MediaRouter.RouteInfo info) { syncRoutes(); }

        @Override
        public void onRouteRemoved(MediaRouter r, MediaRouter.RouteInfo info) { syncRoutes(); }

        @Override
        public void onRouteChanged(MediaRouter r, MediaRouter.RouteInfo info) { syncRoutes(); }

        @Override
        public void onRouteSelected(MediaRouter r, int type, MediaRouter.RouteInfo info) { syncRoutes(); }

        @Override
        public void onRouteUnselected(MediaRouter r, int type, MediaRouter.RouteInfo info) { syncRoutes(); }
    };

    private static void startRoutes() {
        try {
            router = (MediaRouter) app.getSystemService(Context.MEDIA_ROUTER_SERVICE);
            // Активний пошук Android дозволяє лише системним програмам; решті — те, що він уже знайшов.
            router.addCallback(MediaRouter.ROUTE_TYPE_LIVE_VIDEO, routes, MediaRouter.CALLBACK_FLAG_PERFORM_ACTIVE_SCAN);
            syncRoutes();
        } catch (Exception ignored) {
            router = null;
        }
    }

    /// Екрани Miracast, які бачить Android, — у перелік приймачів.
    private static void syncRoutes() {
        if (router == null) return;
        try {
            MediaRouter.RouteInfo def = router.getDefaultRoute();
            MediaRouter.RouteInfo selected = router.getSelectedRoute(MediaRouter.ROUTE_TYPE_LIVE_VIDEO);
            ArrayList<String> present = new ArrayList<>();
            for (int i = 0; i < router.getRouteCount(); i++) {
                MediaRouter.RouteInfo r = router.getRouteAt(i);
                if (r == def || (r.getSupportedTypes() & MediaRouter.ROUTE_TYPE_LIVE_VIDEO) == 0) continue;
                String name = String.valueOf(r.getName(app));
                String id = MIRACAST + "|" + name;
                present.add(id);
                Device d = null;
                for (Device known : devices) if (known.id.equals(id)) d = known;
                if (d == null) {
                    d = new Device();
                    d.kind = MIRACAST;
                    d.id = id;
                    d.name = name;
                    devices.add(d);
                }
                d.route = r;
                d.seen = System.currentTimeMillis();
                d.connected = r == selected;
                CharSequence status = r.getStatus();
                d.state = r.isConnecting() ? W.t("підключаюся…") : d.connected ? W.t("показує") : status == null ? "" : status.toString();
                d.model = r.isEnabled() ? "" : W.t("недоступний");
            }
            for (Device d : new ArrayList<>(devices)) if (d.kind.equals(MIRACAST) && !present.contains(d.id)) devices.remove(d);
            changed();
        } catch (Exception ignored) { }
    }

    /// Підключити чи відключити екран Miracast; не дав Android — відкрити його власне вікно трансляції.
    private static void toggleRoute(Device d) {
        MediaRouter.RouteInfo r = (MediaRouter.RouteInfo) d.route;
        try {
            if (d.connected) {
                router.selectRoute(MediaRouter.ROUTE_TYPE_LIVE_VIDEO, router.getDefaultRoute());
                return;
            }
            router.selectRoute(MediaRouter.ROUTE_TYPE_LIVE_VIDEO, r);
            d.state = W.t("підключаюся…");
            changed();
            main.postDelayed(() -> {
                if (router.getSelectedRoute(MediaRouter.ROUTE_TYPE_LIVE_VIDEO) != r && !r.isConnecting()) {
                    d.state = W.t("Android не дав підключити з програми — виберіть екран у вікні Android");
                    changed();
                    castSettings();
                }
            }, 4000);
        } catch (Exception e) {
            castSettings();
        }
    }

    /// Власне вікно Android «Трансляція» / «Бездротовий екран» (Samsung — Smart View у шторці).
    static boolean castSettings() {
        MainActivity a = MainActivity.self;
        Context c = a != null ? a : app;
        for (String action : new String[] {"android.settings.CAST_SETTINGS", "android.settings.WIFI_DISPLAY_SETTINGS"}) {
            try {
                Intent i = new Intent(action);
                if (a == null) i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                c.startActivity(i);
                return true;
            } catch (Exception ignored) { }
        }
        return false;
    }

    // MARK: Перелік

    /// Знайдене — у перелік: новий приймач додаємо, знайомий оновлюємо (адреса могла змінитись).
    static Device merge(Discovery.Found f, boolean manual) {
        if (!f.kind.equals(CAST) && !f.kind.equals(DLNA) && !f.kind.equals(AIRPLAY)) return null;
        Device d = null;
        for (Device known : devices) {
            if (!known.kind.equals(f.kind)) continue;
            boolean same = !f.uid.isEmpty() && f.uid.equalsIgnoreCase(known.uid)
                || f.kind.equals(DLNA) && !f.control.isEmpty() && f.control.equals(known.control);
            if (same) {
                d = known;
                break;
            }
        }
        // Chromecast і AirPlay: одна адреса й порт — той самий пристрій. «id» телевізора міняється (оновлення, скидання),
        // і в пам'яті лишався запис зі старим — у переліку той самий «Підвал» стояв двічі. DLNA на одній адресі буває кілька.
        for (int i = 0; d == null && i < devices.size(); i++) {
            Device known = devices.get(i);
            if (known.kind.equals(f.kind) && known.host.equals(f.host) && (known.port == f.port || known.port <= 0 || f.port <= 0)
                && (!f.kind.equals(DLNA) || known.uid.isEmpty() || f.uid.isEmpty())) d = known;
        }
        // Запис без «id» (додано за адресою, старий випуск) і той самий телевізор з іншою адресою (роутер видав нову, кабель
        // замість Wi-Fi) — той самий пристрій: назва й модель збігаються. Інакше старий лишався в переліку й пробував
        // підключитись на мертву адресу.
        for (int i = 0; d == null && i < devices.size() && f.kind.equals(CAST) && !f.uid.isEmpty() && !f.name.isEmpty(); i++) {
            Device known = devices.get(i);
            if (known.kind.equals(CAST) && known.uid.isEmpty() && known.session == null
                && known.name.equals(f.name) && known.model.equals(f.model)) d = known;
        }
        boolean fresh = d == null;
        if (fresh) {
            d = new Device();
            devices.add(d);
        }
        d.kind = f.kind;
        if (d.session == null) {
            d.host = f.host;
            if (f.port > 0) d.port = f.port;
            if (!f.control.isEmpty()) d.control = f.control;
            if (!f.connection.isEmpty()) d.connection = f.connection;
        }
        if (!f.name.isEmpty() && (!f.name.equals(f.host) || d.name.isEmpty())) d.name = f.name;
        if (!f.model.isEmpty()) d.model = f.model;
        if (!f.uid.isEmpty()) d.uid = f.uid;
        d.video = f.video;
        d.manual |= manual;
        boolean wasAway = d.seen == 0;
        d.seen = System.currentTimeMillis();
        d.id = d.kind + "|" + (!d.uid.isEmpty() ? d.uid.toLowerCase(Locale.ROOT) : d.kind.equals(DLNA) ? d.control : d.host + ":" + d.port);
        if (!d.kind.equals(DLNA)) dropTwins(d);
        if (d.remembered && wasAway) save();
        if (fresh || wasAway) changed();
        reconnect(d);
        return d;
    }

    /// Інші записи з тією ж адресою й портом, на яких не показуємо, — застарілі копії цього приймача.
    private static void dropTwins(Device keep) {
        boolean removed = false;
        for (Device other : new ArrayList<>(devices)) {
            if (other == keep || !other.kind.equals(keep.kind) || other.session != null
                || !other.host.equals(keep.host) || other.port != keep.port) continue;
            keep.remembered |= other.remembered;
            keep.on |= other.on;
            keep.manual |= other.manual;
            devices.remove(other);
            removed = true;
        }
        if (removed) {
            save();
            changed();
        }
    }

    /// Знайомий приймач знову в мережі — показувати на ньому, як минулого разу.
    private static void reconnect(Device d) {
        if (!d.remembered || !d.on || d.autoTried || d.session != null || !d.video || !Prefs.b("receiversAuto", true)) return;
        d.autoTried = true;
        toggle(d);
    }

    /// Коротко для налаштувань і заголовка розділу: скільки знайдено й на скількох показуємо.
    static String summary() {
        int found = 0, on = 0, known = 0;
        for (Device d : devices) {
            if (!d.video) continue;
            if (d.seen > 0 || d.connected) found++;
            else if (d.remembered) known++;
            if (d.connected) on++;
        }
        if (on > 0) return W.f("показує на %d з %d", on, found);
        if (found > 0) return W.f("знайдено: %d", found);
        if (known > 0 && !scanning) return W.f("знайомих: %d, зараз не видно", known);
        if (scanning || lastScan == 0) return W.t("шукаю…");
        return W.t("поки нікого не знайдено");
    }

    /// Приймачі для переліку: спершу ті, що показують, далі знайомі, далі решта; колонки без екрана — ні.
    static ArrayList<Device> shown() {
        ArrayList<Device> out = new ArrayList<>();
        for (int pass = 0; pass < 3; pass++) {
            for (Device d : devices) {
                if (!d.video && !d.connected) continue;
                int rank = d.connected ? 0 : d.remembered ? 1 : 2;
                if (rank == pass) out.add(d);
            }
        }
        return out;
    }

    static void changed() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post(Outputs::changed);
            return;
        }
        if (onChange != null) onChange.run();
    }

    // MARK: Знайомі приймачі

    private static void load() {
        try {
            JSONArray list = new JSONArray(Prefs.s("receivers", "[]"));
            for (int i = 0; i < list.length(); i++) {
                JSONObject o = list.getJSONObject(i);
                Device d = new Device();
                d.kind = o.optString("kind");
                d.name = o.optString("name");
                d.host = o.optString("host");
                d.port = o.optInt("port");
                d.control = o.optString("control");
                d.connection = o.optString("connection");
                d.model = o.optString("model");
                d.uid = o.optString("uid");
                d.manual = o.optBoolean("manual");
                d.on = o.optBoolean("on");
                d.remembered = true;
                d.id = d.kind + "|" + (!d.uid.isEmpty() ? d.uid.toLowerCase(Locale.ROOT) : d.kind.equals(DLNA) ? d.control : d.host + ":" + d.port);
                devices.add(d);
            }
        } catch (Exception ignored) { }
        // Додані вручну пошук може й не побачити — їх пробуємо одразу.
        main.postDelayed(() -> {
            for (Device d : new ArrayList<>(devices)) if (d.manual && d.seen == 0) reconnect(d);
        }, 3000);
    }

    private static void save() {
        JSONArray list = new JSONArray();
        try {
            for (Device d : devices) {
                if (!d.remembered || d.kind.equals(MIRACAST)) continue;
                list.put(new JSONObject().put("kind", d.kind).put("name", d.name).put("host", d.host).put("port", d.port)
                    .put("control", d.control).put("connection", d.connection).put("model", d.model).put("uid", d.uid)
                    .put("manual", d.manual).put("on", d.on));
            }
        } catch (Exception ignored) { }
        Prefs.put("receivers", list.toString());
    }

    /// Забути приймач: більше не підключатися самому й не тримати в переліку, коли його не видно.
    static void forget(Device d) {
        if (d.session != null) close(d);
        d.remembered = false;
        d.on = false;
        d.manual = false;
        if (d.seen == 0) devices.remove(d);
        save();
        changed();
    }

    static boolean anyRemembered() {
        for (Device d : devices) if (d.remembered) return true;
        return false;
    }

    // MARK: За адресою чи ім'ям

    interface Found { void on(ArrayList<Device> devices, String problem); }

    /// Знайти приймач за адресою («192.168.1.50», «tv.local», «samsung-tv:8009») чи назвою з переліку.
    static void lookup(String typed, Found done) {
        String raw = typed.trim();
        if (raw.isEmpty()) return;
        // Спершу — серед уже знайдених за назвою.
        ArrayList<Device> byName = new ArrayList<>();
        boolean address = raw.matches("(?i)([a-z]+://)?\\d{1,3}(\\.\\d{1,3}){3}(:\\d+)?(/.*)?");
        for (Device d : devices) {
            if (address || !d.video || d.name.equals(d.host)) continue;   // цифрову адресу завжди перевіряємо наново
            if (d.name.equalsIgnoreCase(raw) || raw.length() >= 3 && d.name.toLowerCase(Locale.ROOT).contains(raw.toLowerCase(Locale.ROOT))) byName.add(d);
        }
        if (!byName.isEmpty()) {
            done.on(byName, "");
            return;
        }
        String a = raw.replaceAll("^[a-zA-Z]+://", "");
        int slash = a.indexOf('/');
        String path = slash >= 0 ? a.substring(slash) : "";
        if (slash >= 0) a = a.substring(0, slash);
        int colon = a.lastIndexOf(':');
        String host = colon > 0 ? a.substring(0, colon) : a;
        int port;
        try {
            port = colon > 0 ? Integer.parseInt(a.substring(colon + 1)) : 0;
        } catch (NumberFormatException e) {
            port = 0;
        }
        String name = host, url = raw.startsWith("http") ? raw : "", wantedPath = path;
        int wantedPort = port;
        pool.execute(() -> {
            InetAddress local = Discovery.local(Server.ip());
            String ip = name;
            if (!name.matches("\\d{1,3}(\\.\\d{1,3}){3}")) {
                ip = "";
                if (name.toLowerCase(Locale.ROOT).endsWith(".local") || !name.contains(".")) ip = Discovery.resolveLocal(local, name, 2500);
                if (ip.isEmpty()) {
                    try {
                        ip = InetAddress.getByName(name).getHostAddress();
                    } catch (Exception ignored) { }
                }
            }
            if (ip.isEmpty()) {
                String why = W.f("Пристрою з ім'ям «%s» у мережі не знайшлося.", name);
                main.post(() -> done.on(new ArrayList<>(), why));
                return;
            }
            ArrayList<Discovery.Found> found = new ArrayList<>();
            if (!url.isEmpty() && !wantedPath.isEmpty() && !wantedPath.equals("/")) {
                // Повна адреса опису DLNA — читаємо її.
                Discovery.Found d = Discovery.describe(url.replace("//" + name, "//" + ip));
                if (d != null) found.add(d);
            }
            if (found.isEmpty()) found.addAll(Discovery.probe(local, ip, wantedPort));
            String shownIp = ip;
            main.post(() -> {
                ArrayList<Device> out = new ArrayList<>();
                for (Discovery.Found f : found) {
                    if (f.name.equals(f.host) && !name.equals(shownIp)) f.name = name;
                    Device d = merge(f, true);
                    if (d != null && !out.contains(d)) out.add(d);
                }
                done.on(out, out.isEmpty() ? W.f("За адресою %s не відповів ні Chromecast, ні DLNA, ні AirPlay.", shownIp) : "");
            });
        });
    }

    /// Додати приймач за адресою без перевірки (для стенда: probe receiver:AirPlay,10.0.2.2:7000).
    static void addManual(String kind, String address) {
        String a = address.trim().replaceAll("^https?://", "").replaceAll("/+$", "");
        if (a.isEmpty()) return;
        if (DLNA.equals(kind)) {
            String location = address.trim().startsWith("http") ? address.trim() : "http://" + a;
            pool.execute(() -> {
                Discovery.Found f = Discovery.describe(location);
                if (f != null) main.post(() -> merge(f, true));
            });
            return;
        }
        Discovery.Found f = new Discovery.Found();
        f.kind = kind;
        int colon = a.lastIndexOf(':');
        f.host = colon > 0 ? a.substring(0, colon) : a;
        try {
            f.port = colon > 0 ? Integer.parseInt(a.substring(colon + 1)) : CAST.equals(kind) ? 8009 : 7000;
        } catch (NumberFormatException e) {
            f.port = 0;
        }
        f.name = f.host;
        merge(f, true);
    }

    // MARK: Підключення

    /// Типово — «Потік зали»: телевізор грає один безперервний потік, без перезавантаження на кожному слайді
    /// (на багатьох телевізорах DLNA кожен новий кадр — це чорний проміжок чи «зникнення» картинки), і в ньому є
    /// все: ефекти, тло, відео, YouTube, титри, звук. «Кадри й відео» — на вибір, коли важлива мить, а не повнота.
    static int mode() { return Prefs.i("castMode", MODE_STREAM); }

    /// Чи показує цей приймач потоком (сторінку вміє лише Chromecast; решта тоді — кадрами).
    /// Для кожного приймача можна вибрати окремо («потоком» чи «кадрами») — інакше як вибрано для всіх.
    private static boolean streams(Device d) { return modeOf(d) == MODE_STREAM; }

    /// Як показувати саме на цьому приймачі: свій вибір або спільний («Що показують приймачі»).
    static int modeOf(Device d) {
        int own = Prefs.i("castMode." + d.id, -1);
        return own == MODE_STREAM || own == MODE_FRAMES ? own : mode();
    }

    /// Вибрати для приймача «потоком» чи «кадрами» (-1 — як для всіх); підключений — перепідключити по-новому.
    static void setModeOf(Device d, int m) {
        Prefs.put("castMode." + d.id, m);
        reopen(d);
    }

    /// Підключений приймач — перепідключити (змінились налаштування того, як на ньому показувати).
    static void reopen(Device d) {
        if (d.session != null) {
            close(d);
            toggle(d);
        }
        changed();
    }

    static void toggle(Device d) {
        if (d.kind.equals(MIRACAST)) {
            toggleRoute(d);
            return;
        }
        if (d.session != null) {
            close(d);
            d.on = false;
            save();
            return;
        }
        if (Server.address().isEmpty()) {
            d.state = W.t("немає мережі");
            changed();
            return;
        }
        boolean stream = streams(d);
        if (stream) useStream(true);
        // Живий потік (≈0,2 с) і для телевізорів, знайдених як DLNA чи AirPlay: той самий телевізор має Chromecast — через
        // нього; Samsung чи LG — у їхньому браузері; інакше — як уміє сам протокол (секунди запасу).
        boolean live = stream && LiveTv.on();
        Device sameCast = live && !CAST.equals(d.kind) ? LiveTv.castOnSameHost(d) : null;
        // Той самий телевізор уже показує через Chromecast під іншою своєю назвою (Chromecast ↔ DLNA/AirPlay) — друге
        // підключення лише перебило б перше.
        if (CAST.equals(d.kind) || sameCast != null) {
            for (Device o : devices) {
                if (o != d && o.session instanceof CastSession && o.host.equals(d.host)) {
                    d.state = W.f("цей телевізор уже показує — через «%s»", o.kind + " " + o.name);
                    note(d, "той самий телевізор уже показує через " + o.kind + " «" + o.name + "» — друге підключення не роблю");
                    changed();
                    return;
                }
            }
        }
        String brand = live && sameCast == null && DLNA.equals(d.kind) ? LiveTv.brand(d) : "";
        Session s = CAST.equals(d.kind) ? new CastSession(d, stream, 0)
            : sameCast != null ? new CastSession(d, stream, sameCast.port > 0 ? sameCast.port : 8009)
            : !brand.isEmpty() ? new LiveTv.BrowserSession(d, brand, new DlnaSession(d, stream))
            : DLNA.equals(d.kind) ? new DlnaSession(d, stream) : new AirPlaySession(d, stream);
        boolean livePage = live && (CAST.equals(d.kind) || sameCast != null || !brand.isEmpty());
        d.session = s;
        d.state = W.t("підключаюся…");
        changed();
        pool.execute(() -> {
            try {
                if (stream) {
                    // Потік має вже йти: приймач одразу просить перші шматки.
                    long until = System.currentTimeMillis() + 6000;
                    while (!LiveStream.on() && System.currentTimeMillis() < until) Thread.sleep(100);
                    if (!LiveStream.on()) throw new Exception(W.t("потік зали не запустився"));
                    // Перші шматки HLS — ще до того, як приймач їх попросить (Chromecast не чекає довго).
                    // Живому потоку шматки HLS не потрібні (лише запасному шляхові, а він почне й сам).
                    if (!d.kind.equals(DLNA) && !livePage) {
                        until = System.currentTimeMillis() + 10_000;
                        while (LiveStream.hlsSeconds() < 3.5 && System.currentTimeMillis() < until) Thread.sleep(200);
                    }
                }
                if (sameCast != null) note(d, "той самий телевізор має Chromecast (" + sameCast.name + ") — живий потік через нього");
                note(d, "підключаюся (" + (stream ? "потік зали" + (DLNA.equals(d.kind) ? (LiveStream.dlnaLive() ? ", живий" : ", звичайний") : "") : mode() == MODE_PAGE ? "сторінка зали" : "кадри й відео") + ") " + d.host + ":" + d.port + (d.model.isEmpty() ? "" : " · " + d.model));
                s.open();
                s.push();
                note(d, "показує");
                d.connected = true;
                d.state = "";
                d.remembered = true;
                d.on = true;
                main.post(Outputs::save);
            } catch (Exception e) {
                note(d, "не вдалося: " + e);
                s.close();
                d.session = null;
                d.connected = false;
                d.state = W.t("не вдалося: ") + brief(e);
                main.post(Outputs::streamIfNeeded);
            }
            changed();
        });
    }

    /// Chromecast: з'єднання обірвалось. Приймач сам закрив показ (пультом увімкнули інше) — не відбираємо екран назад;
    /// обрив мережі — підключаємось знову (не більше трьох разів за дві хвилини).
    static void lost(Device d, Session s, boolean byReceiver) {
        main.post(() -> {
            if (d.session != s) return;
            d.session = null;
            d.connected = false;
            pool.execute(s::close);
            boolean again = false;
            if (byReceiver) {
                note(d, "приймач закрив показ");
                d.state = W.t("приймач закрив показ");
                d.on = false;
                d.autoTried = true;
                save();
            } else {
                long now = System.currentTimeMillis();
                if (now - d.lostWindow > 120_000) {
                    d.lostWindow = now;
                    d.lostCount = 0;
                }
                again = d.on && ++d.lostCount <= 3;
                note(d, "зв'язок обірвався" + (again ? " — підключаюся знову" : ""));
                d.state = W.t("зв'язок втрачено: ") + W.t("з'єднання закрито");
                d.autoTried = !again;
            }
            if (again) main.postDelayed(() -> {
                if (d.session == null && d.on) toggle(d);
            }, 3000);
            else streamIfNeeded();
            changed();
        });
    }

    /// З'єднання з приймачем (Chromecast, AirPlay): три спроби — телевізор на слабкому чи перевантаженому Wi-Fi не завжди
    /// відповідає з першого разу («No route to host»); не вийшло — зрозуміле повідомлення замість тексту Java.
    static Socket connectLan(Device d, int port) throws Exception {
        for (int attempt = 1; ; attempt++) {
            Socket s = new Socket();
            try {
                s.connect(new InetSocketAddress(d.host, port), 7000);
                return s;
            } catch (java.io.IOException e) {
                try { s.close(); } catch (Exception ignored) { }
                note(d, "спроба " + attempt + ": " + e);
                if (attempt >= 3) {
                    throw new Exception(W.f("телефон не дістає до %s. Перевірте: обидва в одній мережі Wi-Fi, на роутері вимкнено «ізоляцію клієнтів», приймач не надто далеко від роутера", d.host));
                }
                Thread.sleep(2000);
            }
        }
    }

    private static String brief(Exception e) {
        String m = e.getMessage();
        return m == null || m.isEmpty() ? e.getClass().getSimpleName() : m;
    }

    private static void close(Device d) {
        Session s = d.session;
        d.session = null;
        d.connected = false;
        d.state = "";
        if (s != null) pool.execute(s::close);
        streamIfNeeded();
        changed();
    }

    /// Змінили «Що показують приймачі» — підключені перепідключаються по-новому.
    static void modeChanged() {
        for (Device d : new ArrayList<>(devices)) {
            if (d.session == null || d.kind.equals(MIRACAST)) continue;
            close(d);
            toggle(d);
        }
        streamIfNeeded();
    }

    /// Потік зали потрібен, поки хоч один приймач показує потоком.
    static void streamIfNeeded() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post(Outputs::streamIfNeeded);
            return;
        }
        boolean any = false;
        for (Device d : devices) {
            if (d.session instanceof Streaming && ((Streaming) d.session).streaming()) any = true;
        }
        // Живий потік відкрито в браузері (`/tv`) без приймача в переліку — теж потрібен.
        LiveStream l = LiveStream.current();
        if (l != null && l.wsClients() > 0) any = true;
        useStream(any);
    }

    /// Сторінка `/tv` під'єдналась по WebSocket — потік зали має йти (браузер будь-якого екрана, телевізор).
    static void wantStream() {
        main.post(() -> useStream(true));
    }

    private static void useStream(boolean on) {
        if (LiveStream.forReceivers == on) return;
        LiveStream.forReceivers = on;
        MainActivity a = MainActivity.self;
        // Кадр зали — не менший за кадр потоку (без зовнішнього екрана: інакше 1280×720 розтягувалось би до 1080p).
        Program.apply(a != null ? a : app);
        LiveStream.apply(a != null ? a : app);
        SoundTap.sync();
        if (on && a != null) SoundTap.outputTurnedOn(a);
    }

    interface Streaming { boolean streaming(); }

    /// Приймач на зв'язку, але відмовився показати саме це (не той формат, зайнятий попереднім) — це не обрив.
    static final class Refused extends Exception {
        Refused(String why) { super(why); }
    }

    // MARK: Журнал розмови з приймачами

    private static final ArrayList<String> journal = new ArrayList<>();
    private static volatile long lastPlaylistNote;

    /// Записати рядок у журнал (видно у «Бездротові екрани» → «Журнал приймачів»): що сказали приймачу й що він відповів.
    static void note(Device d, String text) {
        String line = android.text.format.DateFormat.format("HH:mm:ss", System.currentTimeMillis()) + " " + (d == null ? "" : d.kind + " «" + d.name + "»: ") + text;
        synchronized (journal) {
            journal.add(line);
            while (journal.size() > 400) journal.remove(0);
        }
        android.util.Log.i("SlovoOut", line);
    }

    /// Приймач прийшов по кадр, відео чи потік — теж у журнал (так видно, чи дійшов він до нас і що просив).
    static void noteRequest(String from, String method, String path, Map<String, String> headers) {
        Device who = null;
        for (Device d : new ArrayList<>(devices)) if (d.host.equals(from) && (d.session != null || who == null)) who = d;
        if (who == null) return;
        // Перелік HLS приймач перечитує щосекунди — у журнал раз на 20 с.
        if (path.equals("/live.m3u8")) {
            long now = System.currentTimeMillis();
            if (now - lastPlaylistNote < 20_000) return;
            lastPlaylistNote = now;
        }
        String range = headers.get("range"), agent = headers.get("user-agent");
        // Заголовки DLNA телевізора — щоб з журналу було видно, чого він просив (живе джерело, перемотування, режим).
        StringBuilder dlna = new StringBuilder();
        for (String h : new String[] {"getcontentfeatures.dlna.org", "realtimeinfo.dlna.org", "transfermode.dlna.org", "timeseekrange.dlna.org"}) {
            if (headers.containsKey(h)) dlna.append(" ").append(h.replace(".dlna.org", "")).append("=").append(headers.get(h));
        }
        note(who, "← " + method + " " + path + (range == null ? "" : " [" + range + "]") + dlna + (agent == null ? "" : " · " + (agent.length() > 60 ? agent.substring(0, 60) : agent)));
    }

    static String journalText() {
        StringBuilder b = new StringBuilder();
        synchronized (journal) {
            for (String line : journal) b.append(line).append('\n');
        }
        return b.toString();
    }

    @Override
    public void onStage() {
        // Кадри анімації презентації приймачам кадрами не шлемо (тридцять запитів на секунду) — лише остаточну картинку.
        if (Stage.live != null && Stage.live.frame) return;
        each(true);
    }

    private static final Runnable zoomPush = () -> each(true);

    /// Наближення змінилось — приймачам потрібен новий кадр; чекаємо, доки рух пальців уляжеться.
    @Override
    public void onFocus(boolean zoomChanged) {
        if (!zoomChanged) return;
        main.removeCallbacks(zoomPush);
        main.postDelayed(zoomPush, 400);
    }

    @Override
    public void onMedia() { each(false); }

    private static void each(boolean stage) {
        for (Device d : new ArrayList<>(devices)) {
            Session s = d.session;
            if (s == null || !d.connected) continue;
            pool.execute(() -> {
                try {
                    synchronized (s) {
                        if (stage) s.push(); else s.media();
                    }
                    if (!d.state.isEmpty() && d.session == s) {
                        d.state = "";
                        changed();
                    }
                } catch (Refused e) {
                    // Приймач на зв'язку, але цього не показав (формат, зайнятий) — лишаємось підключені: наступний слайд спробуємо знову.
                    d.state = brief(e);
                    note(d, "не показано: " + brief(e));
                    changed();
                } catch (Exception e) {
                    note(d, "зв'язок втрачено: " + e);
                    d.state = W.t("зв'язок втрачено: ") + brief(e);
                    d.connected = false;
                    d.session = null;
                    s.close();
                    d.autoTried = false;   // з'явиться знову в мережі — підключимось
                    streamIfNeeded();
                    changed();
                }
            });
        }
    }

    // MARK: Що віддати приймачу

    /// Адреса того, що зараз у залі, для приймача: кадр або відео.
    private static final class Now {
        String url, mime;
        boolean video;
        double position;
        boolean playing;
        /// Відео в залі, але ще не почалось (адреси файла ще немає) — нічого не слати, дочекатися (без заставки).
        boolean pending;
        /// Те, чого кадром не передати (YouTube), — показати потоком зали.
        boolean stream;
    }

    /// Адреса потоку зали: HLS для Chromecast і AirPlay, безперервний MPEG-TS для DLNA.
    private static String streamUrl(boolean hls) {
        return Server.address() + (hls ? "live.m3u8" : "live.ts");
    }

    // MARK: Живий потік на Chromecast (сторінка /tv через DashCast)

    /// Коли яка адреса востаннє відкрила сторінку `/tv`.
    private static final java.util.concurrent.ConcurrentHashMap<String, Long> tvOpened = new java.util.concurrent.ConcurrentHashMap<>();

    /// Коли яка адреса востаннє прислала замір із живою картинкою (сторінка грає).
    private static final java.util.concurrent.ConcurrentHashMap<String, Long> tvPlaying = new java.util.concurrent.ConcurrentHashMap<>();

    /// Сторінку живого потоку відкрили з адреси `host` (Server).
    static void tvSeen(String host) { tvOpened.put(host, System.currentTimeMillis()); }

    static boolean tvOpenedSince(String host, long t) { return since(tvOpened, host, t); }

    static boolean tvPlayingSince(String host, long t) { return since(tvPlaying, host, t); }

    /// Чи було щось від приймача після `since`. На стенді (посередник на Mac) адреса не збігається — тоді будь-яка.
    private static boolean since(java.util.Map<String, Long> seen, String host, long since) {
        Long at = seen.get(host);
        if (at != null && at >= since) return true;
        if (Prefs.s("publicAddr", "").isEmpty()) return false;
        for (Long t : seen.values()) if (t >= since) return true;
        return false;
    }

    /// Заміри сторінки на телевізорі (раз на 2 с): затримка від кадру в кодері до екрана, пропущені кадри.
    /// Останній замір сторінки (для звіту й стенда).
    static volatile String tvLast = "";

    static void tvStat(String host, Map<String, String> q) {
        if (q.containsKey("evt")) {
            android.util.Log.i("SlovoTv", host + " " + q.get("evt"));
            return;
        }
        tvLast = host + " " + new java.util.TreeMap<>(q);
        double lat;
        try { lat = Double.parseDouble(q.get("lat")) / 1000.0; } catch (Exception e) { return; }
        if (lat < 0) return;
        tvPlaying.put(host, System.currentTimeMillis());
        boolean stand = !Prefs.s("publicAddr", "").isEmpty();
        for (Device d : devices) {
            if (!d.connected || MIRACAST.equals(d.kind) || !(d.host.equals(host) || stand)) continue;
            boolean show = d.latency < 0 || Math.abs(d.latency - lat) >= 0.05;
            d.latency = lat;
            d.latencyExact = true;
            if (show) main.post(Outputs::changed);
        }
    }

    /// Увімкнути потік зали (з потоку сесії) і дочекатися, доки він піде; для HLS — ще й перших шматків.
    private static void ensureStream(boolean hls) throws Exception {
        if (!LiveStream.on() || !LiveStream.forReceivers) main.post(() -> useStream(true));
        long until = System.currentTimeMillis() + 6000;
        while (!LiveStream.on() && System.currentTimeMillis() < until) Thread.sleep(100);
        if (!LiveStream.on()) throw new Refused(W.t("потік зали не запустився"));
        if (hls) {
            until = System.currentTimeMillis() + 10_000;
            while (LiveStream.hlsSeconds() < 3.5 && System.currentTimeMillis() < until) Thread.sleep(200);
        }
    }

    private static Now now() {
        Now n = new Now();
        Slide s = Stage.shown();
        Media m = Media.I;
        String base = Server.address();
        if (s.kind == Slide.VIDEO && m.uri.isEmpty()) {
            n.pending = true;
            n.url = "";
            return n;
        }
        if (s.kind == Slide.YOUTUBE) {
            n.stream = true;
            n.url = "";
            return n;
        }
        if (s.kind == Slide.VIDEO) {
            n.video = true;
            n.url = m.uri.startsWith("http") ? m.uri : base + "media?k=" + Math.abs(m.uri.hashCode());
            n.mime = Server.mime(m.uri);
            if (n.mime.equals("application/octet-stream")) n.mime = "video/mp4";
            n.position = m.position() / 1000.0;
            n.playing = m.playing() || !m.prepared;
        } else {
            // Телевізорам — завжди 1920×1080: малу картинку багато телевізорів показують у її розмірі посередині,
            // а не на весь екран. Текст при цьому малюється у 1920, а не розтягується.
            n.url = base + "frame.jpg?w=1920&seq=" + Stage.seq + "&z=" + Stage.zoomSeq;
            n.mime = "image/jpeg";
        }
        return n;
    }

    // MARK: Chromecast (CASTv2)

    private static final class CastSession implements Session, Streaming {
        private static final String NS_CONNECTION = "urn:x-cast:com.google.cast.tp.connection",
            NS_HEARTBEAT = "urn:x-cast:com.google.cast.tp.heartbeat", NS_RECEIVER = "urn:x-cast:com.google.cast.receiver",
            NS_MEDIA = "urn:x-cast:com.google.cast.media", NS_DASH = "urn:x-cast:com.madmod.dashcast";
        /// Стандартний приймач медіа Google і відкритий приймач «DashCast» (показує будь-яку сторінку).
        private static final String APP_MEDIA = "CC1AD845", APP_PAGE = "84912283";
        /// Власний приймач «Church Cast» (Google Cast SDK Developer Console; сторінка — tools/church-cast/church-cast.html на
        /// сайті церкви): одразу показує заставку «Church Cast» з емблемою й переходить на сторінку `/tv` телефона — без
        /// заставки DashCast. Зареєстровано 09.12.2026 (опубліковано, без показу в каталозі), сторінка
        /// https://baptist.com.ua/church-cast.html; стенд: `prefs:churchCastApp=…` (порожньо — одразу DashCast).
        static final String APP_CHURCH = "A582223D";
        private static final String NS_CHURCH = "urn:x-cast:ua.church.slovo";

        private final Device device;
        private final boolean stream;
        private SSLSocket socket;
        private OutputStream out;
        private volatile boolean alive;
        private volatile String transport = "";
        private volatile int mediaSession = -1;
        private int request = 1;
        private boolean page;
        private String loaded = "";
        private boolean loadedPlaying;
        private String lastPlayer = "";
        /// YouTube у режимі кадрів показано потоком — потік лишається потрібним, поки підключено.
        private volatile boolean borrowed;
        /// Закриваємо самі (не обрив) і чи приймач сам закрив показ.
        private volatile boolean closing, endedByReceiver;
        /// Повторні завантаження після помилки приймача (не більше п'яти за дві хвилини).
        private long retryWindow;
        private int retries;
        /// Затримка екрана від ефіру: стільки секунд відстає приймач, коли пора перемотати його до ефіру; відстань, на яку
        /// ставимо його від краю (збільшується, якщо після перемотування він завис на буферизації).
        private static final double LAG_LIMIT = 7.5;
        private double edgeMargin = 3;
        /// Живий потік: сторінка `/tv` через DashCast (~0,2 с) замість HLS у стандартному приймачі (секунди запасу).
        private volatile boolean live;
        /// Сторінку відкрито: DashCast віддав екран сторінці, його з'єднання закриється — це не кінець показу.
        private volatile boolean liveShown;
        /// Яку програму запущено на приймачі (її з'єднання й беремо).
        private volatile String wantApp = "";
        /// Куди слати адресу сторінки: власний приймач «Church Cast» чи DashCast.
        private String pageNs = NS_DASH;
        /// Приймач відповів LAUNCH_ERROR — програму не запущено, не чекати.
        private volatile boolean launchFailed;
        private long seekAt, bufferingAt;
        private int lagPolls;

        /// Порт Chromecast, коли приймач у переліку — DLNA чи AirPlay того самого телевізора (0 — порт самого приймача).
        private final int castPort;

        CastSession(Device d, boolean stream, int castPort) {
            device = d;
            this.stream = stream;
            this.castPort = castPort;
        }

        @Override
        public boolean streaming() { return stream || borrowed; }

        @Override
        public void open() throws Exception {
            page = !stream && Prefs.i("castMode." + device.id, -1) != MODE_FRAMES && mode() == MODE_PAGE;
            live = stream && Prefs.b("castLive", true);
            SSLContext tls = SSLContext.getInstance("TLS");
            // Chromecast підписує сертифікат сам — перевіряти його нічим; мережа локальна.
            tls.init(null, new TrustManager[] {Discovery.trustAll()}, new SecureRandom());
            int port = castPort > 0 ? castPort : device.port > 0 ? device.port : 8009;
            Socket plain = connectLan(device, port);
            socket = (SSLSocket) tls.getSocketFactory().createSocket(plain, device.host, port, true);
            socket.startHandshake();
            out = socket.getOutputStream();
            alive = true;
            Thread reader = new Thread(this::read, "slovo-cast");
            reader.setDaemon(true);
            reader.start();
            send(NS_CONNECTION, "receiver-0", new JSONObject().put("type", "CONNECT"));
            if (live) {
                // Спершу власний приймач «Church Cast» (наша заставка від першої миті), далі DashCast (сторонній,
                // зі своєю заставкою на мить), а не запустився й він — потік HLS.
                String church = Prefs.s("churchCastApp", APP_CHURCH);
                boolean launched = false;
                if (!church.isEmpty()) {
                    try {
                        launch(church);
                        pageNs = NS_CHURCH;
                        launched = true;
                    } catch (Exception e) {
                        if (!alive) throw e;
                        note(device, "приймач Church Cast не запустився — пробую DashCast");
                        transport = "";
                    }
                }
                // Стенд: `prefs:castLiveApp=…` — інший приймач (неіснуючий — перевірити перехід на HLS).
                if (!launched) try {
                    String app = Prefs.s("castLiveApp", "");
                    launch(app.isEmpty() ? APP_PAGE : app);
                    pageNs = NS_DASH;
                } catch (Exception e) {
                    if (!alive) throw e;
                    note(device, "DashCast не запустився — показую потоком HLS (затримка секунди)");
                    live = false;
                    transport = "";
                }
            }
            if (!live) {
                launch(page ? APP_PAGE : APP_MEDIA);
                device.state = "";
            }
            if (page) {
                send(NS_DASH, transport, new JSONObject().put("url", Server.address() + "?sound=1").put("force", true).put("reload", false));
            }
            if (live) {
                long sent = System.currentTimeMillis();
                String url = Server.address() + "tv";
                note(device, "живий потік: відкриваю на телевізорі сторінку " + url + (NS_CHURCH.equals(pageNs) ? " (Church Cast)" : " (DashCast)"));
                // Адресу — одразу: поки потік запускається, на телевізорі вже наша заставка, а не заставка приймача.
                send(pageNs, transport, new JSONObject().put("url", url).put("force", true).put("reload", false));
                ensureStream(false);
                long wait = sent + 15_000, again = sent + 1500;
                while (alive && !since(tvOpened, device.host, sent) && System.currentTimeMillis() < wait) {
                    // Сторінка «Church Cast» вантажиться з сайту 1–3 с і до того повідомлень не приймає — повторюємо адресу,
                    // поки телевізор не відкриє /tv (DashCast — ні: на повтор він перезавантажив би сторінку).
                    if (NS_CHURCH.equals(pageNs) && System.currentTimeMillis() >= again) {
                        send(pageNs, transport, new JSONObject().put("url", url));
                        again = System.currentTimeMillis() + 1500;
                    }
                    Thread.sleep(200);
                }
                String failed = "";
                if (since(tvOpened, device.host, sent)) {
                    liveShown = true;
                    note(device, "сторінку відкрито — чекаю на картинку");
                    // Сторінка відкрилась, але картинки нема (браузер телевізора не грає H.264 через MSE, потік не дійшов).
                    wait = System.currentTimeMillis() + 15_000;
                    while (alive && !since(tvPlaying, device.host, sent) && System.currentTimeMillis() < wait) Thread.sleep(200);
                    if (!since(tvPlaying, device.host, sent)) failed = "сторінка відкрилась, але картинки за 15 с нема";
                } else {
                    failed = "сторінку не відкрито за 15 с";
                }
                if (!alive) throw new Exception(W.t("з'єднання закрито"));
                if (failed.isEmpty()) {
                    note(device, "живий потік іде");
                } else {
                    // Телевізор не показав живий потік — показуємо звичайним потоком HLS.
                    note(device, failed + " — показую потоком HLS (затримка секунди)");
                    live = false;
                    liveShown = false;
                    transport = "";
                    launch(APP_MEDIA);
                    device.state = "";
                }
            }
            Thread beat = new Thread(() -> {
                int tick = 0;
                while (alive) {
                    try {
                        Thread.sleep(1000);
                        tick++;
                        if (tick % 5 == 0) send(NS_HEARTBEAT, "receiver-0", new JSONObject().put("type", "PING"));
                        // Раз на 3 с питаємо, де приймач у потоці: з цього видно справжню затримку й можна перемотати до ефіру.
                        if (tick % 3 == 0 && (stream || borrowed) && mediaSession >= 0 && !transport.isEmpty())
                            send(NS_MEDIA, transport, new JSONObject().put("type", "GET_STATUS").put("mediaSessionId", mediaSession).put("requestId", request++));
                    } catch (Exception e) {
                        alive = false;
                    }
                }
            }, "slovo-cast-beat");
            beat.setDaemon(true);
            beat.start();
        }

        @Override
        public void push() throws Exception {
            if (!alive) throw new Exception(W.t("з'єднання закрито"));
            if (page) return;   // сторінка зали оновлюється сама
            if (stream) {
                // Потік зали один на весь показ: що б не змінилось у залі, він це вже несе.
                if (live || !loaded.isEmpty()) return;
                loaded = streamUrl(true);
                JSONObject media = new JSONObject().put("contentId", loaded).put("contentUrl", loaded)
                    .put("contentType", "application/x-mpegURL").put("streamType", "LIVE")
                    .put("hlsSegmentFormat", "ts").put("hlsVideoSegmentFormat", "mpeg2_ts")
                    .put("metadata", new JSONObject().put("metadataType", 0).put("title", W.t("Слово") + " · " + Names.device()));
                note(device, "LOAD " + loaded);
                send(NS_MEDIA, transport, new JSONObject().put("type", "LOAD").put("requestId", request++).put("media", media).put("autoplay", true));
                return;
            }
            Now n = now();
            if (n.pending) return;
            if (n.stream) {
                // YouTube кадром не передати — показуємо потоком зали, поки він у залі.
                if (loaded.equals(streamUrl(true))) return;
                borrowed = true;
                ensureStream(true);
                loaded = streamUrl(true);
                JSONObject media = new JSONObject().put("contentId", loaded).put("contentUrl", loaded)
                    .put("contentType", "application/x-mpegURL").put("streamType", "LIVE").put("hlsSegmentFormat", "ts").put("hlsVideoSegmentFormat", "mpeg2_ts");
                note(device, "LOAD " + loaded + " (YouTube потоком)");
                send(NS_MEDIA, transport, new JSONObject().put("type", "LOAD").put("requestId", request++).put("media", media).put("autoplay", true));
                return;
            }
            if (n.url.equals(loaded)) return;
            loaded = n.url;
            loadedPlaying = n.playing;
            JSONObject media = new JSONObject().put("contentId", n.url).put("contentType", n.mime)
                .put("streamType", n.video ? "BUFFERED" : "NONE");
            JSONObject load = new JSONObject().put("type", "LOAD").put("requestId", request++).put("media", media)
                .put("autoplay", !n.video || n.playing).put("currentTime", n.video ? n.position : 0);
            mediaSession = -1;
            note(device, "LOAD " + n.url + " (" + n.mime + ")");
            send(NS_MEDIA, transport, load);
        }

        @Override
        public void media() throws Exception {
            if (page || stream || !alive) return;
            Now n = now();
            if (n.pending) return;
            if (!n.video || !n.url.equals(loaded)) {
                push();
                return;
            }
            if (mediaSession < 0 || n.playing == loadedPlaying) return;
            loadedPlaying = n.playing;
            send(NS_MEDIA, transport, new JSONObject().put("type", n.playing ? "PLAY" : "PAUSE")
                .put("mediaSessionId", mediaSession).put("requestId", request++));
            if (n.playing) send(NS_MEDIA, transport, new JSONObject().put("type", "SEEK").put("currentTime", n.position)
                .put("mediaSessionId", mediaSession).put("requestId", request++));
        }

        @Override
        public void close() {
            closing = true;
            try {
                if (alive) send(NS_RECEIVER, "receiver-0", new JSONObject().put("type", "STOP").put("requestId", request++));
            } catch (Exception ignored) { }
            alive = false;
            try { if (socket != null) socket.close(); } catch (Exception ignored) { }
        }

        /// Запустити на приймачі програму `app` і під'єднатися до неї.
        private void launch(String app) throws Exception {
            wantApp = app;
            launchFailed = false;
            send(NS_RECEIVER, "receiver-0", new JSONObject().put("type", "LAUNCH").put("appId", app).put("requestId", request++));
            long until = System.currentTimeMillis() + 15000;
            while (transport.isEmpty() && alive && !launchFailed && System.currentTimeMillis() < until) Thread.sleep(100);
            if (transport.isEmpty()) throw new Exception(W.t("приймач не запустив програму показу"));
            send(NS_CONNECTION, transport, new JSONObject().put("type", "CONNECT"));
        }

        /// Затримка екрана за станом приймача: кінець «живого вікна» мінус те місце, яке він зараз показує. Приймач Chromecast сам
        /// накопичує запас і не наздоганяє ефір (15 с і більше) — тож, коли відстає понад межу, перемотуємо до ефіру.
        private void lag(JSONObject status, String player) {
            JSONObject range = status.optJSONObject("liveSeekableRange");
            if (range == null || !range.has("end") || !status.has("currentTime")) return;
            double end = range.optDouble("end"), at = status.optDouble("currentTime");
            if (Double.isNaN(end) || Double.isNaN(at) || end <= 0) return;
            double lag = Math.max(0, end - at);
            if (!"PLAYING".equals(player)) {
                lagPolls = 0;
                return;
            }
            device.latency = lag;
            device.latencyExact = false;
            changed();
            long now = System.currentTimeMillis();
            if (lag <= LAG_LIMIT) {
                lagPolls = 0;
                return;
            }
            // Двічі підряд (≈6 с) і не частіше, ніж раз на 25 с: кожне перемотування — коротка пауза на буферизацію.
            if (++lagPolls < 2 || now - seekAt < 25_000) return;
            // Після попереднього перемотування завис на буферизації — наступного разу ставимо його далі від краю.
            if (bufferingAt > seekAt && seekAt > 0 && bufferingAt - seekAt < 12_000) edgeMargin = Math.min(9, edgeMargin + 1.5);
            seekAt = now;
            lagPolls = 0;
            double to = Math.max(range.optDouble("start", 0), end - edgeMargin);
            note(device, "затримка " + Math.round(lag) + " с — перемотую до ефіру (запас " + edgeMargin + " с)");
            try {
                send(NS_MEDIA, transport, new JSONObject().put("type", "SEEK").put("mediaSessionId", mediaSession)
                    .put("requestId", request++).put("currentTime", to).put("resumeState", "PLAYBACK_START"));
            } catch (Exception ignored) { }
        }

        /// Приймач не зміг показати (мережа, запас потоку вичерпано) — завантажити ще раз, а не лишати порожній екран.
        private void retry(String why) {
            long now = System.currentTimeMillis();
            if (now - retryWindow > 120_000) {
                retryWindow = now;
                retries = 0;
            }
            if (!alive || ++retries > 5) {
                note(device, "помилка показу (" + why + ") — більше не пробую");
                return;
            }
            note(device, "помилка показу (" + why + ") — завантажую знову, спроба " + retries);
            main.postDelayed(() -> pool.execute(() -> {
                synchronized (CastSession.this) {
                    if (!alive || device.session != CastSession.this) return;
                    loaded = "";
                    mediaSession = -1;
                    try {
                        push();
                    } catch (Exception e) {
                        note(device, "не вдалося: " + e);
                    }
                }
            }), 2000);
        }

        // Повідомлення CastMessage (protobuf): версія, звідки, кому, простір назв, тип, рядок.
        private synchronized void send(String namespace, String destination, JSONObject payload) throws Exception {
            ByteArrayOutputStream body = new ByteArrayOutputStream();
            body.write(0x08);
            body.write(0);
            string(body, 0x12, "sender-0");
            string(body, 0x1A, destination);
            string(body, 0x22, namespace);
            body.write(0x28);
            body.write(0);
            string(body, 0x32, payload.toString());
            byte[] data = body.toByteArray();
            byte[] frame = new byte[data.length + 4];
            frame[0] = (byte) (data.length >>> 24);
            frame[1] = (byte) (data.length >>> 16);
            frame[2] = (byte) (data.length >>> 8);
            frame[3] = (byte) data.length;
            System.arraycopy(data, 0, frame, 4, data.length);
            out.write(frame);
            out.flush();
        }

        private static void string(ByteArrayOutputStream to, int tag, String value) {
            byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
            to.write(tag);
            int n = bytes.length;
            while (n > 0x7F) {
                to.write((n & 0x7F) | 0x80);
                n >>>= 7;
            }
            to.write(n);
            to.write(bytes, 0, bytes.length);
        }

        private void read() {
            try {
                DataInputStream in = new DataInputStream(socket.getInputStream());
                while (alive) {
                    int length = in.readInt();
                    if (length <= 0 || length > 1 << 20) break;
                    byte[] data = new byte[length];
                    in.readFully(data);
                    String namespace = "", payload = "", source = "";
                    int at = 0;
                    while (at < data.length) {
                        int tag = data[at++] & 0xFF, field = tag >> 3, wire = tag & 7;
                        if (wire == 0) {
                            while (at < data.length && (data[at++] & 0x80) != 0) { /* пропускаємо число */ }
                        } else if (wire == 2) {
                            int n = 0, shift = 0;
                            while (at < data.length) {
                                int b = data[at++] & 0xFF;
                                n |= (b & 0x7F) << shift;
                                shift += 7;
                                if ((b & 0x80) == 0) break;
                            }
                            if (at + n > data.length) break;
                            String value = new String(data, at, n, StandardCharsets.UTF_8);
                            at += n;
                            if (field == 2) source = value;
                            else if (field == 4) namespace = value;
                            else if (field == 6) payload = value;
                        } else {
                            break;
                        }
                    }
                    handle(namespace, payload, source);
                }
            } catch (Exception ignored) {
            } finally {
                alive = false;
                if (!closing) lost(device, this, endedByReceiver);
            }
        }

        private void handle(String namespace, String payload, String source) {
            try {
                if (payload.isEmpty()) return;
                JSONObject o = new JSONObject(payload);
                String type = o.optString("type");
                if (NS_HEARTBEAT.equals(namespace) && "PING".equals(type)) {
                    send(NS_HEARTBEAT, "receiver-0", new JSONObject().put("type", "PONG"));
                } else if ("RECEIVER_STATUS".equals(type)) {
                    JSONObject status = o.optJSONObject("status");
                    JSONArray apps = status == null ? null : status.optJSONArray("applications");
                    boolean pageRuns = false;
                    for (int i = 0; apps != null && i < apps.length(); i++) {
                        JSONObject app = apps.getJSONObject(i);
                        String id = app.optString("appId");
                        if (id.equals(APP_PAGE) || id.equals(wantApp)) pageRuns = true;
                        if (!liveShown && id.equals(wantApp)) transport = app.optString("transportId");
                    }
                    // Живий потік: на телевізорі запустили інше (чи вимкнули показ) — це кінець, не обрив.
                    if (live && liveShown && status != null && !pageRuns) {
                        note(device, "на телевізорі закрили живий потік");
                        endedByReceiver = true;
                        alive = false;
                        try { socket.close(); } catch (Exception ignored) { }
                    }
                } else if ("MEDIA_STATUS".equals(type)) {
                    JSONArray status = o.optJSONArray("status");
                    if (status != null && status.length() > 0) {
                        JSONObject first = status.getJSONObject(0);
                        mediaSession = first.optInt("mediaSessionId", mediaSession);
                        String player = first.optString("playerState"), idle = first.optString("idleReason");
                        if (!player.equals(lastPlayer) || !idle.isEmpty()) note(device, "стан: " + player + (idle.isEmpty() ? "" : " (" + idle + ")"));
                        if ("BUFFERING".equals(player) && !"BUFFERING".equals(lastPlayer)) bufferingAt = System.currentTimeMillis();
                        lastPlayer = player;
                        if (stream || borrowed) lag(first, player);
                        if ("ERROR".equals(idle)) {
                            device.state = W.t("Chromecast не зміг це відтворити");
                            changed();
                            retry("ERROR");
                        } else if ("FINISHED".equals(idle) && (stream || borrowed)) {
                            retry("потік скінчився");   // живий потік не має закінчуватись
                        } else if ("PLAYING".equals(player) && !device.state.isEmpty()) {
                            device.state = "";
                            changed();
                        }
                    }
                } else if ("LOAD_FAILED".equals(type) || "LOAD_CANCELLED".equals(type) || "INVALID_REQUEST".equals(type)) {
                    note(device, type + " " + payload);
                    // «Скасовано» — це коли нове завантаження замінило попереднє: не помилка.
                    if (!"LOAD_CANCELLED".equals(type)) {
                        device.state = W.t("Chromecast не зміг це відтворити");
                        changed();
                    }
                    if ("LOAD_FAILED".equals(type)) retry(type);
                } else if ("LAUNCH_ERROR".equals(type)) {
                    launchFailed = true;
                    note(device, "LAUNCH_ERROR " + payload);
                    device.state = W.t("приймач не запустив програму показу");
                } else if ("CLOSE".equals(type) && !source.isEmpty() && !source.equals("receiver-0") && !source.equals(transport)
                    && !(live && liveShown)) {
                    // Закрилось з'єднання програми, яку ми вже замінили (DashCast → HLS) — показ триває.
                    note(device, "закрито попереднє з'єднання " + source + " — показ триває");
                } else if ("CLOSE".equals(type) && live && liveShown) {
                    // DashCast віддав екран сторінці живого потоку й закрив своє з'єднання — показ триває.
                    note(device, "DashCast передав екран сторінці (з'єднання сторінки закрито — це нормально)");
                } else if ("CLOSE".equals(type)) {
                    endedByReceiver = true;
                    alive = false;
                    try { socket.close(); } catch (Exception ignored) { }
                }
            } catch (Exception ignored) { }
        }
    }

    // MARK: DLNA / UPnP

    private static final class DlnaSession implements Session, Streaming {
        private final Device device;
        private final boolean stream;
        private String loaded = "";
        private boolean loadedPlaying = true;
        /// Які формати бере телевізор (порожньо — не сказав).
        private String formats = "";
        /// Телевізор не бере нову адресу, поки показує попередню, — тоді спершу зупиняємо (з'ясовується з першої відмови).
        private boolean stopFirst;
        /// Телевізор уміє перемикати без зупинки: «наступне» (SetNextAVTransportURI + Next) — без чорного проміжку.
        private boolean useNext, noNext;
        /// YouTube у режимі кадрів показано потоком.
        private volatile boolean borrowed;

        DlnaSession(Device d, boolean stream) {
            device = d;
            this.stream = stream;
        }

        @Override
        public boolean streaming() { return stream || borrowed; }

        @Override
        public void open() throws Exception {
            formats = Discovery.protocolInfo(device.connection).toLowerCase(Locale.ROOT);
            note(device, "бере: " + (formats.isEmpty() ? "не сказав" : formats.length() > 300 ? formats.substring(0, 300) + "…" : formats));
            if (!stream && !formats.isEmpty() && !formats.contains("image/jpeg")) {
                throw new Exception(W.t("телевізор не бере картинок через DLNA — виберіть «Що показують приймачі» → «Потік зали»"));
            }
        }

        @Override
        public void push() throws Exception {
            if (stream) {
                if (!loaded.isEmpty()) return;
                String url = streamUrl(false);
                // Тип запису — той, що телевізор сам назвав; не назвав — найпоширеніший для MPEG-TS.
                load(url, didlStream(url));
                return;
            }
            Now n = now();
            if (n.pending) return;
            if (n.stream) {
                // YouTube кадром не передати — показуємо потоком зали (MPEG-TS), поки він у залі.
                if (loaded.equals(streamUrl(false))) return;
                borrowed = true;
                ensureStream(false);
                String url = streamUrl(false);
                load(url, didlStream(url));
                return;
            }
            if (n.url.equals(loaded)) return;
            String upnpClass = n.video ? "object.item.videoItem" : "object.item.imageItem.photo";
            String profile = n.video ? "" : "DLNA.ORG_PN=JPEG_LRG;";
            String didl = "<DIDL-Lite xmlns=\"urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/\" xmlns:dc=\"http://purl.org/dc/elements/1.1/\""
                + " xmlns:upnp=\"urn:schemas-upnp-org:metadata-1-0/upnp/\"><item id=\"1\" parentID=\"0\" restricted=\"1\">"
                + "<dc:title>Slovo</dc:title><upnp:class>" + upnpClass + "</upnp:class>"
                + "<res protocolInfo=\"http-get:*:" + n.mime + ":" + profile + "DLNA.ORG_OP=01;DLNA.ORG_FLAGS=01700000000000000000000000000000\">"
                + escape(n.url) + "</res></item></DIDL-Lite>";
            loadedPlaying = true;
            load(n.url, didl);
        }

        /// Опис потоку зали для телевізора: тип запису — той, що він сам назвав; не назвав — найпоширеніший для MPEG-TS.
        private String didlStream(String url) {
            String mime = formats.contains("video/mp2t") ? "video/mp2t" : formats.contains("video/vnd.dlna.mpeg-tts") ? "video/vnd.dlna.mpeg-tts" : "video/mpeg";
            return "<DIDL-Lite xmlns=\"urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/\" xmlns:dc=\"http://purl.org/dc/elements/1.1/\""
                + " xmlns:upnp=\"urn:schemas-upnp-org:metadata-1-0/upnp/\"><item id=\"1\" parentID=\"0\" restricted=\"1\">"
                + "<dc:title>" + escape(W.t("Слово") + " · " + Names.device()) + "</dc:title><upnp:class>object.item.videoItem.videoBroadcast</upnp:class>"
                + "<res protocolInfo=\"http-get:*:" + mime + ":" + LiveStream.dlnaFeatures() + "\">"
                + escape(url) + "</res></item></DIDL-Lite>";
        }

        /// «Наступне» без зупинки: телевізор сам перемикається з того, що показує, на нове. `true` — вийшло.
        private boolean next(String url, String didl) throws Exception {
            String fault = call("SetNextAVTransportURI", "<NextURI>" + escape(url) + "</NextURI><NextURIMetaData>" + escape(didl) + "</NextURIMetaData>");
            if (fault == null) fault = call("Next", "");
            if (fault == null) {
                note(device, "перемкнув без зупинки (Next)");
                return true;
            }
            return false;
        }

        /// Дати телевізору нову адресу й запустити показ. Телевізори поводяться по-різному: один бере нову
        /// адресу просто поверх попередньої, інший — лише після «Stop»; «Play» одразу після нової адреси
        /// дехто відхиляє, поки ще «переходить». Тому: пробуємо навпростець, на відмову — зупиняємо й повторюємо.
        private void load(String url, String didl) throws Exception {
            String arguments = "<CurrentURI>" + escape(url) + "</CurrentURI><CurrentURIMetaData>" + escape(didl) + "</CurrentURIMetaData>";
            boolean showing = !loaded.isEmpty();
            loaded = "";
            if (useNext && showing) {
                if (next(url, didl)) {
                    loaded = url;
                    return;
                }
                useNext = false;
                noNext = true;
            }
            if (stopFirst) halt();
            String fault = call("SetAVTransportURI", arguments);
            if (fault != null && !stopFirst) {
                // Відмова — телевізор ще показує попереднє. Спершу — «наступне» без зупинки (без чорного проміжку);
                // не вміє — зупинити й повторити, і далі з цим телевізором так і працювати.
                if (showing && !noNext && next(url, didl)) {
                    useNext = true;
                    loaded = url;
                    return;
                }
                noNext = true;
                stopFirst = true;
                note(device, "нова адреса поверх попередньої не пройшла (" + fault + ") — далі спершу Stop");
                halt();
                fault = call("SetAVTransportURI", arguments);
            }
            if (fault != null) throw new Refused(W.f("телевізор не взяв кадр: %s", fault));
            fault = call("Play", "<Speed>1</Speed>");
            if (fault != null) {
                // Ще «переходить» на нову адресу — дочекатися й повторити.
                waitWhile("TRANSITIONING", 3000);
                Thread.sleep(250);
                fault = call("Play", "<Speed>1</Speed>");
            }
            if (fault != null) {
                String state = transportState();
                // Картинку дехто показує й без «Play» (стан уже PLAYING чи PAUSED_PLAYBACK) — це не відмова.
                if (!state.contains("PLAYING") && !state.contains("PAUSED")) throw new Refused(W.f("телевізор не почав показ: %s", fault));
            }
            loaded = url;
        }

        /// Зупинити показ і дочекатися, доки телевізор справді зупиниться.
        private void halt() throws Exception {
            call("Stop", "");
            long until = System.currentTimeMillis() + 2000;
            while (System.currentTimeMillis() < until) {
                String state = transportState();
                if (state.isEmpty() || state.contains("STOPPED") || state.contains("NO_MEDIA")) break;
                Thread.sleep(150);
            }
        }

        private void waitWhile(String state, int ms) throws Exception {
            long until = System.currentTimeMillis() + ms;
            while (System.currentTimeMillis() < until && transportState().contains(state)) Thread.sleep(200);
        }

        @Override
        public void media() throws Exception {
            if (stream) return;
            Now n = now();
            if (n.pending || n.stream) return;
            if (!n.video || !n.url.equals(loaded)) {
                push();
                return;
            }
            if (n.playing == loadedPlaying) return;
            loadedPlaying = n.playing;
            if (n.playing) call("Play", "<Speed>1</Speed>"); else call("Pause", "");
        }

        @Override
        public void close() {
            try { call("Stop", ""); } catch (Exception ignored) { }
        }

        private String transportState() {
            try {
                String[] answer = soap("GetTransportInfo", "");
                return Integer.parseInt(answer[0]) >= 400 ? "" : tagOf(answer[1], "CurrentTransportState");
            } catch (Exception e) {
                return "";
            }
        }

        /// Дія AVTransport. `null` — прийнято; інакше — чим телевізор відмовив («701 Transition not available»).
        /// Немає зв'язку з телевізором — виняток (це вже обрив, а не відмова).
        private String call(String action, String arguments) throws Exception {
            String[] answer = soap(action, arguments);
            int code = Integer.parseInt(answer[0]);
            if (code < 400) {
                note(device, action + " → " + code);
                return null;
            }
            String error = tagOf(answer[1], "errorCode"), text = tagOf(answer[1], "errorDescription");
            String fault = (error.isEmpty() ? "HTTP " + code : error) + (text.isEmpty() ? "" : " " + text);
            note(device, action + " → відмова " + fault);
            return fault;
        }

        /// Один запит SOAP: {код HTTP, тіло відповіді}.
        private String[] soap(String action, String arguments) throws Exception {
            String body = "<?xml version=\"1.0\" encoding=\"utf-8\"?><s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\""
                + " s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\"><s:Body><u:" + action
                + " xmlns:u=\"urn:schemas-upnp-org:service:AVTransport:1\"><InstanceID>0</InstanceID>" + arguments
                + "</u:" + action + "></s:Body></s:Envelope>";
            HttpURLConnection c = (HttpURLConnection) new URL(device.control).openConnection();
            c.setConnectTimeout(5000);
            c.setReadTimeout(12000);
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "text/xml; charset=\"utf-8\"");
            c.setRequestProperty("SOAPACTION", "\"urn:schemas-upnp-org:service:AVTransport:1#" + action + "\"");
            byte[] data = body.getBytes(StandardCharsets.UTF_8);
            c.setFixedLengthStreamingMode(data.length);
            try (OutputStream o = c.getOutputStream()) { o.write(data); }
            int code = c.getResponseCode();
            String text = "";
            try (InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream()) {
                if (in != null) {
                    ByteArrayOutputStream out = new ByteArrayOutputStream();
                    byte[] buf = new byte[4096];
                    int n;
                    while ((n = in.read(buf)) > 0 && out.size() < 65536) out.write(buf, 0, n);
                    text = out.toString("UTF-8");
                }
            } catch (Exception ignored) {
            } finally {
                c.disconnect();
            }
            return new String[] {String.valueOf(code), text};
        }

        private static String tagOf(String xml, String name) {
            int a = xml.indexOf("<" + name + ">");
            int b = a < 0 ? -1 : xml.indexOf("</" + name + ">", a);
            return a < 0 || b < 0 ? "" : xml.substring(a + name.length() + 2, b).trim();
        }

        private static String escape(String s) {
            return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
        }
    }

    // MARK: AirPlay (старий відкритий протокол)

    private static final class AirPlaySession implements Session, Streaming {
        private final Device device;
        private final boolean stream;
        private volatile boolean borrowed;
        private final String sessionId = UUID.randomUUID().toString();
        private Socket socket;
        private String loaded = "";
        private boolean video, loadedPlaying;

        AirPlaySession(Device d, boolean stream) {
            device = d;
            this.stream = stream;
        }

        @Override
        public boolean streaming() { return stream || borrowed; }

        @Override
        public void open() throws Exception {
            socket = connectLan(device, device.port > 0 ? device.port : 7000);
            socket.setSoTimeout(10000);
        }

        @Override
        public void push() throws Exception {
            if (stream) {
                if (!loaded.isEmpty()) return;
                loaded = streamUrl(true);
                video = true;
                String body = "Content-Location: " + loaded + "\nStart-Position: 0.0\n";
                expect(request("POST", "/play", "text/parameters", body.getBytes(StandardCharsets.UTF_8)));
                return;
            }
            Now n = now();
            if (n.pending) return;
            if (n.stream) {
                if (loaded.equals(streamUrl(true))) return;
                borrowed = true;
                ensureStream(true);
                loaded = streamUrl(true);
                video = true;
                String body = "Content-Location: " + loaded + "\nStart-Position: 0.0\n";
                expect(request("POST", "/play", "text/parameters", body.getBytes(StandardCharsets.UTF_8)));
                return;
            }
            if (n.url.equals(loaded)) return;
            loaded = n.url;
            if (n.video) {
                video = true;
                loadedPlaying = n.playing;
                String body = "Content-Location: " + n.url + "\nStart-Position: 0.0\n";
                expect(request("POST", "/play", "text/parameters", body.getBytes(StandardCharsets.UTF_8)));
                return;
            }
            if (video) {
                request("POST", "/stop", null, new byte[0]);
                video = false;
            }
            // Фото приймач бере тілом запиту й тримає на екрані, поки відкрите з'єднання.
            expect(request("PUT", "/photo", "image/jpeg", Server.frame(1920)));   // на весь екран телевізора
        }

        @Override
        public void media() throws Exception {
            if (stream) return;
            Now n = now();
            if (n.pending || n.stream) return;
            if (!n.video || !n.url.equals(loaded)) {
                push();
                return;
            }
            if (n.playing == loadedPlaying) return;
            loadedPlaying = n.playing;
            request("POST", "/rate?value=" + (n.playing ? "1.000000" : "0.000000"), null, new byte[0]);
            if (n.playing) request("POST", "/scrub?position=" + n.position, null, new byte[0]);
        }

        @Override
        public void close() {
            try { request("POST", "/stop", null, new byte[0]); } catch (Exception ignored) { }
            try { if (socket != null) socket.close(); } catch (Exception ignored) { }
        }

        private void expect(int code) throws Exception {
            if (code == 200) return;
            if (code == 401 || code == 403 || code == 470 || code == 453) {
                throw new Exception(W.t("приймач вимагає парування AirPlay 2 — його вміють лише пристрої Apple; виберіть DLNA цього ж телевізора або NDI"));
            }
            throw new Exception(W.f("приймач відповів %d", code));
        }

        /// Один запит тим самим з'єднанням; повертає код відповіді.
        private int request(String method, String path, String type, byte[] body) throws Exception {
            StringBuilder head = new StringBuilder();
            head.append(method).append(' ').append(path).append(" HTTP/1.1\r\n");
            head.append("User-Agent: AirPlay/320.20\r\nX-Apple-Session-ID: ").append(sessionId).append("\r\n");
            if ("/photo".equals(path)) head.append("X-Apple-AssetKey: ").append(UUID.randomUUID()).append("\r\nX-Apple-Transition: Dissolve\r\n");
            if (type != null) head.append("Content-Type: ").append(type).append("\r\n");
            head.append("Content-Length: ").append(body.length).append("\r\n\r\n");
            OutputStream out = socket.getOutputStream();
            out.write(head.toString().getBytes(StandardCharsets.US_ASCII));
            out.write(body);
            out.flush();
            InputStream in = socket.getInputStream();
            ByteArrayOutputStream answer = new ByteArrayOutputStream();
            int state = 0, b;
            while ((b = in.read()) >= 0) {
                answer.write(b);
                state = b == '\r' ? (state == 2 ? 3 : 1) : b == '\n' ? (state == 1 ? 2 : state == 3 ? 4 : 0) : 0;
                if (state == 4) break;
            }
            String text = answer.toString("UTF-8");
            int length = 0;
            for (String line : text.split("\r\n")) {
                if (line.toLowerCase().startsWith("content-length:")) length = Integer.parseInt(line.substring(15).trim());
            }
            while (length-- > 0 && in.read() >= 0) { /* тіло відповіді не потрібне */ }
            String[] first = text.split(" ");
            int code = first.length > 1 ? Integer.parseInt(first[1].trim()) : 0;
            note(device, method + " " + path + " → " + code);
            return code;
        }
    }
}
