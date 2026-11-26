package ua.church.slovo.android;

import java.util.concurrent.CopyOnWriteArrayList;

/// SRT для живого потоку: MPEG-TS пакетами по 1316 байт через libsrt (Haivision, MPL 2.0).
///
/// SRT зроблено саме для відео по ненадійних мережах: загублений пакет приймач
/// перепитує, і той приходить знову — але не пізніше заданої затримки (120 мс
/// типово); що запізнилось, скидається, тож затримка не росте. Для Wi-Fi це
/// найкращий із поширених протоколів. Приймають OBS, vMix, Wirecast, VLC, ffmpeg.
///
/// Два режими, як у самих програм трансляції:
///  • «Приймачі підключаються» (listener): телефон слухає порт, програма
///    трансляції підключається до `srt://<телефон>:9000` (режим caller);
///  • «Підключитися до приймача» (caller): телефон сам шле потік на адресу
///    програми, що слухає (vMix «SRT Listener», Wirecast, OBS з `mode=listener`).
final class Srt {

    private static boolean tried, loaded;

    private static native int nativeListen(int port, int latencyMs);
    private static native int nativeAccept(int listener);
    private static native int nativeConnect(String host, int port, int latencyMs, String streamId);
    private static native int nativeSend(int socket, byte[] data, int offset, int length);
    private static native long[] nativeStats(int socket);
    private static native String nativePeer(int socket);
    private static native void nativeClose(int socket);
    private static native String nativeVersion();

    static synchronized boolean available() {
        if (!tried) {
            tried = true;
            try {
                System.loadLibrary("slovosrt");
                loaded = true;
            } catch (Throwable missing) {
                loaded = false;
            }
        }
        return loaded;
    }

    static String version() {
        try {
            return available() ? nativeVersion() : "";
        } catch (Throwable e) {
            return "";
        }
    }

    private static final class Client {
        final int socket;
        final String peer;
        volatile boolean needsKey = true;

        Client(int socket) {
            this.socket = socket;
            String p;
            try { p = nativePeer(socket); } catch (Throwable e) { p = ""; }
            peer = p;
        }
    }

    private final RtspServer.Host host;
    private final int port, latency;
    private final String target, streamId;
    private final CopyOnWriteArrayList<Client> clients = new CopyOnWriteArrayList<>();
    private volatile boolean running;
    private int listener = -1;
    private volatile String problem = "";

    /// `target` — «host:port» для режиму caller; порожньо — слухати `port`.
    Srt(RtspServer.Host host, int port, int latency, String target, String streamId) {
        this.host = host;
        this.port = port;
        this.latency = latency;
        this.target = target == null ? "" : target.trim();
        this.streamId = streamId == null ? "" : streamId.trim();
    }

    boolean caller() { return !target.isEmpty(); }

    String problem() { return problem; }

    int clients() { return clients.size(); }

    /// Хто приймає (адреси) — для «Хто підключений».
    java.util.List<String> who() {
        java.util.ArrayList<String> out = new java.util.ArrayList<>();
        for (Client c : clients) out.add(c.peer.isEmpty() ? "?" : c.peer);
        return out;
    }

    void start() {
        if (!available()) {
            problem = W.t("у цій збірці немає бібліотеки SRT");
            return;
        }
        running = true;
        Thread t = new Thread(caller() ? this::call : this::listen, "slovo-srt");
        t.setDaemon(true);
        t.start();
    }

    void stop() {
        running = false;
        if (listener >= 0) nativeClose(listener);
        listener = -1;
        for (Client c : clients) nativeClose(c.socket);
        clients.clear();
    }

    private void listen() {
        listener = nativeListen(port, latency);
        if (listener < 0) {
            problem = W.f("порт %d зайнятий", port);
            return;
        }
        problem = "";
        while (running) {
            int s = nativeAccept(listener);
            if (s < 0) return;   // слухача закрито
            clients.add(new Client(s));
            host.requestKeyFrame();
        }
    }

    /// Режим caller: підключатися до приймача й відновлювати зв'язок, коли він обірвався.
    private void call() {
        String h = target;
        int p = 9000;
        int colon = target.lastIndexOf(':');
        if (colon > 0) {
            h = target.substring(0, colon);
            try { p = Integer.parseInt(target.substring(colon + 1)); } catch (NumberFormatException ignored) { }
        }
        h = h.replaceFirst("(?i)^srt://", "");
        while (running) {
            if (clients.isEmpty()) {
                int s = nativeConnect(h, p, latency, streamId);
                if (s >= 0) {
                    problem = "";
                    clients.add(new Client(s));
                    host.requestKeyFrame();
                } else {
                    problem = W.f("приймач %s не відповідає — пробую ще", target);
                }
            }
            try { Thread.sleep(2000); } catch (InterruptedException e) { return; }
        }
    }

    /// Пакети MPEG-TS одного кадру (кратні 188). `keyframe` — кадр починається з таблиць і ключового кадру.
    synchronized void ts(byte[] data, boolean keyframe) {
        for (Client c : clients) {
            if (c.needsKey) {
                if (!keyframe) continue;
                c.needsKey = false;
            }
            for (int at = 0; at < data.length; at += 1316) {
                int n = nativeSend(c.socket, data, at, Math.min(1316, data.length - at));
                if (n < 0) {
                    // Зв'язок утрачено — приймач пішов.
                    nativeClose(c.socket);
                    clients.remove(c);
                    break;
                }
                if (n == 0) {
                    // Черга відправлення повна (мережа не встигає): решту кадру скинути, почати з ключового.
                    c.needsKey = true;
                    host.requestKeyFrame();
                    break;
                }
            }
        }
    }

    /// Стан першого приймача: адреса, затримка мережі, утрачено й повторено пакетів, швидкість.
    String stats() {
        for (Client c : clients) {
            long[] v = nativeStats(c.socket);
            return W.f("%s · мережа %d мс · повторено %d · скинуто %d", c.peer.isEmpty() ? "?" : c.peer, (int) v[0], (int) v[2], (int) v[3]);
        }
        return "";
    }
}
