package ua.church.slovo.android;

import android.app.Dialog;
import android.os.SystemClock;
import android.view.Display;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/// «Хто підключений» — хто зараз бере зал: екрани, бездротові приймачі, NDI, потік H.264 (RTSP, SRT,
/// MPEG-TS, HLS, UDP, ефір), сторінка зали, кадри й MJPEG, пульт.
///
/// Відкривається дотиком до «Екранів: N · Приймачів: N» угорі головного екрана й до рядків стану у
/// «Виводах» (власник 26.11: «при нажатии на приймачи с количеством клиентов не отображается список
/// подключенных клиентов, вместо этого открываются настройки»). Налаштування — кнопкою внизу сторінки.
///
/// Довгі з'єднання (RTSP, SRT, MPEG-TS) знають самі сервери. Короткі запити (сторінка зали питає стан
/// щонайдовше раз на 20 с, HLS — щосекунди, кадри — на кожен слайд) записує `hit`: глядач «тут», поки
/// запити приходять. NDI адрес приймачів не повідомляє — лише скільки їх.
final class Who {

    private Who() { }

    static final String PAGE = "page", FRAMES = "frames", MJPEG = "mjpeg", HLS = "hls", REMOTE = "remote";

    /// «вид|адреса» → {перший запит, останній запит} (мс від запуску системи).
    private static final ConcurrentHashMap<String, long[]> recent = new ConcurrentHashMap<>();

    /// Запит від глядача: сторінка зали, HLS, кадр, MJPEG, пульт.
    static void hit(String kind, String ip) {
        if (ip == null || ip.isEmpty()) return;
        long now = SystemClock.elapsedRealtime();
        long[] t = recent.get(kind + "|" + ip);
        if (t == null) recent.put(kind + "|" + ip, new long[] {now, now});
        else t[1] = now;
    }

    /// Скільки чекати наступного запиту, перш ніж вважати, що глядач пішов.
    private static long window(String kind) {
        switch (kind) {
            case PAGE: return 30_000;     // сторінка чекає зміни до 20 с
            case REMOTE: return 30_000;
            case HLS: return 12_000;      // перелік — щосекунди-дві
            case MJPEG: return 6_000;     // кадр щонайменше раз на секунду
            default: return 20_000;       // кадри — на кожен слайд і повтором
        }
    }

    /// Хто з коротких запитів ще тут: адреса → з якого часу.
    private static List<String[]> alive(String kind) {
        long now = SystemClock.elapsedRealtime();
        ArrayList<String[]> out = new ArrayList<>();
        for (Map.Entry<String, long[]> e : recent.entrySet()) {
            String key = e.getKey();
            if (now - e.getValue()[1] > Math.max(60_000, window(key.substring(0, key.indexOf('|'))))) {
                recent.remove(key);
                continue;
            }
            if (!key.startsWith(kind + "|") || now - e.getValue()[1] > window(kind)) continue;
            out.add(new String[] {key.substring(kind.length() + 1), since(e.getValue()[0])});
        }
        return out;
    }

    private static String since(long at) {
        long s = (SystemClock.elapsedRealtime() - at) / 1000;
        return s < 60 ? W.f("%d с", s) : s < 3600 ? W.f("%d хв", s / 60) : W.f("%d год %d хв", s / 3600, s / 60 % 60);
    }

    /// Рядок переліку: що це, хто і як.
    static final class Row {
        final String group, title, detail;
        final int icon;
        /// Глядач зали (рахується в «Приймачів: N»); екрани й пульт — ні.
        final boolean viewer;
        final Runnable open;

        Row(String group, int icon, String title, String detail, boolean viewer, Runnable open) {
            this.group = group;
            this.icon = icon;
            this.title = title;
            this.detail = detail;
            this.viewer = viewer;
            this.open = open;
        }
    }

    /// Усі, хто зараз підключений. Лише з головного потоку (екрани й перелік приймачів живуть там).
    static List<Row> rows(MainActivity a) { return rows(a, true); }

    /// `screens` — і екрани (для лічильника глядачів вони не потрібні).
    private static List<Row> rows(MainActivity a, boolean screens) {
        ArrayList<Row> out = new ArrayList<>();
        Runnable cable = () -> a.outputs.openPage(OutputsPanel.cable());
        Runnable wireless = () -> a.outputs.openPage(OutputsPanel.wireless());
        Runnable stream = () -> a.outputs.openPage(OutputsPanel.stream());
        Runnable browser = () -> a.outputs.openPage(OutputsPanel.browser());
        Runnable ndi = () -> a.outputs.openPage("NDI");
        Runnable broadcast = () -> a.outputs.openPage(OutputsPanel.broadcast());

        String screensGroup = W.t("Екрани");
        if (screens && a.displays != null) {
            for (Display d : a.displays.list()) {
                boolean showing = a.displays.showing(d);
                out.add(new Row(screensGroup, R.drawable.ic_black, d.getName(),
                    showing ? W.t("показує зал") : W.t("підключено, зал не показано"), false, cable));
            }
        }

        // Адреси бездротових приймачів: їхні запити (потік, кадри) — у їхньому ж рядку, а не окремим глядачем.
        HashSet<String> devices = new HashSet<>();
        String receivers = W.t("Бездротові приймачі");
        for (Outputs.Device d : new ArrayList<>(Outputs.devices)) {
            if (!d.connected) continue;
            devices.add(d.host);
            StringBuilder detail = new StringBuilder(d.kind);
            if (!d.host.isEmpty()) detail.append(" · ").append(d.host);
            String takes = takes(d.host);
            if (!takes.isEmpty()) detail.append(" · ").append(takes);
            if (!d.state.isEmpty()) detail.append(" · ").append(d.state);
            out.add(new Row(receivers, R.drawable.ic_cast, d.name, detail.toString(), true, wireless));
        }

        if (Ndi.on()) {
            String group = "NDI";
            out.add(new Row(group, R.drawable.ic_slides, "«" + Prefs.s("ndiName", "Slovo") + "»",
                Ndi.connections > 0 ? W.f("дивляться: %d", Ndi.connections) : W.t("передає, ніхто не дивиться"), false, ndi));
            if (Ndi.keySource()) {
                out.add(new Row(group, R.drawable.ic_slides, "«" + Ndi.keyName() + "»",
                    Ndi.keyConnections > 0 ? W.f("дивляться: %d", Ndi.keyConnections) : W.t("передає, ніхто не дивиться"), false, ndi));
            }
        }

        LiveStream live = LiveStream.current();
        String streamGroup = W.t("Потік H.264");
        if (live != null) {
            for (String c : live.rtspWho()) out.add(new Row(streamGroup, R.drawable.ic_media, "RTSP", c, true, stream));
            for (String c : live.srtWho()) out.add(new Row(streamGroup, R.drawable.ic_media, "SRT", c, true, stream));
            for (String c : live.httpWho()) {
                if (devices.contains(c.split(" ")[0])) continue;
                out.add(new Row(streamGroup, R.drawable.ic_media, "HTTP (MPEG-TS)", c, true, stream));
            }
            for (String[] c : alive(HLS)) {
                if (devices.contains(c[0])) continue;
                out.add(new Row(streamGroup, R.drawable.ic_media, "HLS", c[0] + " · " + W.f("%s тому підключився", c[1]), true, stream));
            }
            String udp = live.udpState();
            if (!udp.isEmpty()) out.add(new Row(streamGroup, R.drawable.ic_media, W.t("MPEG-TS по UDP"), udp, true, stream));
            String rtmp = live.rtmpState();
            if (!rtmp.isEmpty()) out.add(new Row(W.t("Ефір"), R.drawable.ic_youtube, W.t("Ефір RTMP"), rtmp, live.rtmpLive(), broadcast));
        }

        String web = W.t("Браузер");
        for (String[] c : alive(PAGE)) {
            if (devices.contains(c[0])) continue;
            out.add(new Row(web, R.drawable.ic_link, W.t("Сторінка зали"), c[0] + " · " + W.f("відкрита %s", c[1]), true, browser));
        }
        for (String[] c : alive(MJPEG)) {
            if (devices.contains(c[0])) continue;
            out.add(new Row(web, R.drawable.ic_image, "MJPEG", c[0], true, browser));
        }
        for (String[] c : alive(FRAMES)) {
            if (devices.contains(c[0])) continue;
            out.add(new Row(web, R.drawable.ic_image, W.t("Кадри JPEG"), c[0], true, browser));
        }
        for (String[] c : alive(REMOTE)) {
            out.add(new Row(web, R.drawable.ic_settings, W.t("Пульт"), c[0] + " · " + W.f("відкритий %s", c[1]), false, browser));
        }
        return out;
    }

    /// Що бере приймач за цією адресою (з його запитів).
    private static String takes(String host) {
        if (host == null || host.isEmpty()) return "";
        LiveStream live = LiveStream.current();
        if (live != null) for (String c : live.httpWho()) if (c.startsWith(host + " ")) return W.t("бере потік (MPEG-TS)");
        for (String[] c : alive(HLS)) if (c[0].equals(host)) return W.t("бере потік (HLS)");
        for (String[] c : alive(FRAMES)) if (c[0].equals(host)) return W.t("бере кадри");
        for (String[] c : alive(PAGE)) if (c[0].equals(host)) return W.t("відкрив сторінку зали");
        return "";
    }

    /// Скільки глядачів (без екранів і пульта) — для «Приймачів: N» угорі.
    static int viewers(MainActivity a) {
        int n = Ndi.on() ? Ndi.connections + (Ndi.keySource() ? Ndi.keyConnections : 0) : 0;
        for (Row r : rows(a, false)) if (r.viewer) n++;
        return n;
    }

    /// Одним рядком — для звіту про стан.
    static String summary(MainActivity a) {
        StringBuilder b = new StringBuilder();
        for (Row r : rows(a)) {
            if (b.length() > 0) b.append("; ");
            b.append(r.title).append(" (").append(r.detail).append(')');
        }
        return b.length() == 0 ? W.t("нікого") : b.toString();
    }

    static JSONArray probe(MainActivity a) {
        JSONArray out = new JSONArray();
        try {
            for (Row r : rows(a)) out.put(new JSONObject().put("group", r.group).put("title", r.title).put("detail", r.detail).put("viewer", r.viewer));
        } catch (Exception ignored) { }
        return out;
    }

    // MARK: Сторінка

    /// Сторінка «Хто підключений»; оновлюється щосекунди, поки відкрита.
    static void show(MainActivity a) {
        Form form = new Form(a);
        Dialog[] page = new Dialog[1];
        Runnable[] fill = new Runnable[1];
        String[] last = {""};
        fill[0] = () -> {
            List<Row> rows = rows(a);
            // Перебудовувати лише тоді, коли склад змінився: інакше дотик до рядка губиться.
            StringBuilder sig = new StringBuilder();
            for (Row r : rows) sig.append(r.group).append(r.title).append(r.detail).append('\n');
            if (!sig.toString().equals(last[0])) {
                last[0] = sig.toString();
                form.clear();
                String group = null;
                for (Row r : rows) {
                    if (!r.group.equals(group)) {
                        group = r.group;
                        form.heading(group);
                    }
                    String detail = r.detail;
                    form.entry(r.icon, r.title, () -> detail, () -> {
                        if (page[0] != null) page[0].dismiss();
                        r.open.run();
                    });
                }
                if (rows.isEmpty()) {
                    form.heading(W.t("Нікого"));
                    form.note(W.t("Зал зараз бачить лише цей екран: жоден екран, приймач, NDI, потік чи браузер не підключений."));
                }
                form.heading(W.t("Як це рахується"));
                form.note(W.t("«Приймачів» угорі — усі, хто зараз бере зал: бездротові приймачі, глядачі NDI, потоку, сторінки зали й кадрів. NDI не повідомляє адрес — лише скільки дивляться. Сторінка зали, HLS і кадри — короткі запити: глядач зникає з переліку за 10–30 с після того, як закрив."));
                form.button(W.t("Налаштування виводів"), Ui.ACCENT, () -> {
                    if (page[0] != null) page[0].dismiss();
                    a.openTab(a.outputs);
                });
            }
            if (page[0] != null && page[0].isShowing()) a.main.postDelayed(fill[0], 1000);
        };
        fill[0].run();
        page[0] = Ui.page(a, W.t("Хто підключений"), form.scroll());
        page[0].setOnDismissListener(d -> a.main.removeCallbacks(fill[0]));
        a.main.postDelayed(fill[0], 1000);
    }
}
