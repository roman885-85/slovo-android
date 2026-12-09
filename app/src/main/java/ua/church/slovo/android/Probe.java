package ua.church.slovo.android;

import android.content.Intent;
import android.provider.Settings;
import android.util.Log;
import android.view.Display;

import org.json.JSONArray;
import org.json.JSONObject;

/// Перевірки без дотиків — для стенда з емулятором.
///
/// Кирилицю через `adb input` не набрати, а дотики на емуляторі ненадійні,
/// тож програма приймає команди наміром:
///
///   adb shell am start -n ua.church.slovo.android/.MainActivity --es probe "go:Ів 3:16;;show;;state"
///
/// Команди через «;;»: go:<адреса>, text:<заголовок>|<текст>, song:<запит>,
/// link:<посилання>, image:<файл>, media:<файл>, deck:<файл>, tab:<ключ>, show, next, prev, black, notext, freeze,
/// auto:<секунд>, effect:<номер>, scale:<відсотки, 0 — авто>, lang:<код>, plan:add, plan:start, plan:stop,
/// deckpage:<номер сторінки з 1> (вибрати й показати в залі), fxcheck:<файл .pptx> (самоперевірка ефектів презентації), gfxcheck:<файл .pptx> (таблиці, діаграми, SmartArt),
/// fxwatch:<мс>[,<ім'я>] (порахувати кадри, що прийшли в зал за цей час, і зберегти їх мініатюрами fx-<ім'я>-N.jpg в теці
/// файлів програми; наступні кроки йдуть, не чекаючи), state. Стан пишеться в журнал Android з міткою SlovoProbe.
///
/// Діє лише на пристрої з увімкненим налагодженням USB — на звичайному
/// телефоні інша програма цими командами показом не покерує.
final class Probe {

    private Probe() { }

    /// Сторож стенда: головний потік завис довше 3 с — записати в журнал (SlovoWatch), що робить він і всі інші потоки.
    /// Вмикається з першою командою перевірки; у звичайній роботі його немає.
    private static boolean watching;

    private static void watch() {
        if (watching) return;
        watching = true;
        Thread dog = new Thread(() -> {
            android.os.Handler h = new android.os.Handler(android.os.Looper.getMainLooper());
            boolean reported = false;
            while (true) {
                final boolean[] ran = {false};
                h.post(() -> ran[0] = true);
                try { Thread.sleep(3000); } catch (InterruptedException e) { return; }
                if (ran[0]) {
                    reported = false;
                    continue;
                }
                if (reported) continue;
                reported = true;
                StringBuilder b = new StringBuilder("головний потік завис > 3 с\n");
                for (java.util.Map.Entry<Thread, StackTraceElement[]> e : Thread.getAllStackTraces().entrySet()) {
                    Thread t = e.getKey();
                    if (e.getValue().length == 0) continue;
                    String top = e.getValue()[0].toString();
                    boolean interesting = t == android.os.Looper.getMainLooper().getThread() || t.getState() == Thread.State.BLOCKED
                        || t.getName().startsWith("slovo") || top.contains("wait") || top.contains("park");
                    if (!interesting) continue;
                    b.append("== ").append(t.getName()).append(" (").append(t.getState()).append(")\n");
                    StackTraceElement[] st = e.getValue();
                    for (int i = 0; i < Math.min(14, st.length); i++) b.append("   ").append(st[i]).append('\n');
                }
                for (String part : b.toString().split("(?<=\n)(?===)")) Log.w("SlovoWatch", part);
            }
        }, "slovo-watchdog");
        dog.setDaemon(true);
        dog.start();
    }

    static void run(MainActivity a, String script, Intent intent) {
        if (Settings.Global.getInt(a.getContentResolver(), Settings.Global.ADB_ENABLED, 0) != 1) return;
        watch();
        String[] steps = script.split(";;");
        runFrom(a, steps, 0);
    }

    /// Кроки йдуть по одному з паузою: частина дій (пошук, розкодування картинки) доробляється у фоні.
    private static void runFrom(MainActivity a, String[] steps, int at) {
        if (at >= steps.length) return;
        String step = steps[at].trim();
        long wait = 350;
        try {
            int cut = step.indexOf(':');
            String name = cut < 0 ? step : step.substring(0, cut), arg = cut < 0 ? "" : step.substring(cut + 1);
            switch (name) {
                case "go":
                    a.openTab(a.bible);
                    a.bible.go(arg);
                    break;
                case "text": {
                    int bar = arg.indexOf('|');
                    a.openTab(a.text);
                    a.text.set(bar < 0 ? "" : arg.substring(0, bar), (bar < 0 ? arg : arg.substring(bar + 1)).replace("\\n", "\n"));
                    break;
                }
                case "songbook":
                    a.openTab(a.songs);
                    a.songs.use(arg);
                    break;
                case "song":
                    a.openTab(a.songs);
                    a.songs.probe(arg);
                    wait = 900;
                    break;
                case "link":
                    a.openTab(a.media);
                    a.media.addLink(arg);
                    break;
                case "image":
                    a.openTab(a.images);
                    a.images.probe(arg);
                    wait = 1500;
                    break;
                case "media":
                    a.openTab(a.media);
                    a.media.probe(arg);
                    break;
                case "deck":
                    a.openTab(a.deck);
                    a.deck.probe(arg);
                    wait = 2500;
                    break;
                case "deckpage":
                    // deckpage:3 — відкрити сторінку 3 відкритої презентації й показати її в залі (як «Показати»).
                    a.openTab(a.deck);
                    a.deck.probePage(Integer.parseInt(arg) - 1);
                    wait = 1200;
                    break;
                case "fxcheck":
                    // fxcheck:/шлях/fx-effects.pptx — розбір, стан, малювання, переходи, маски й morph на цьому пристрої.
                    PptxCheck.run(arg);
                    wait = 500;
                    break;
                case "gfxcheck":
                    // gfxcheck:/шлях/graphics.pptx — таблиці, діаграми й SmartArt: числа, пікселі й картинки слайдів (PptxCheck.graphics).
                    PptxCheck.graphics(arg);
                    wait = 500;
                    break;
                case "fxwatch":
                    // fxwatch:1500 — скільки різних кадрів прийшло в зал за 1,5 с (кадри анімації, переходу, ролика).
                    wait = 60;   // не чекаємо: наступні кроки (next, deckpage) ідуть, поки рахуються кадри
                    watchFrames(a, Integer.parseInt(arg.split(",")[0]), arg.contains(",") ? arg.substring(arg.indexOf(',') + 1) : "");
                    break;
                case "ytload": {
                    // ytload:<адреса сторінки>[|<базова адреса>] — для дослідів із YouTube: свою сторінку в шар YouTube
                    int bar = arg.indexOf('|');
                    HallLayout.debugLoad(bar < 0 ? arg : arg.substring(0, bar), bar < 0 ? "" : arg.substring(bar + 1));
                    wait = 8000;
                    break;
                }
                case "deckurl": {
                    // deckurl:http://10.0.2.2:8000/файл.pptx — завантажити презентацію зі стенда в теку програми й відкрити
                    // (читати з /sdcard програмі без дозволу не можна).
                    String url = arg;
                    new Thread(() -> {
                        try {
                            java.io.File f = new java.io.File(a.getCacheDir(), "probe-" + Math.abs(url.hashCode()) + url.substring(url.lastIndexOf('.')));
                            try (java.io.InputStream in = new java.net.URL(url).openStream(); java.io.FileOutputStream out = new java.io.FileOutputStream(f)) {
                                byte[] buffer = new byte[65536];
                                int n;
                                while ((n = in.read(buffer)) > 0) out.write(buffer, 0, n);
                            }
                            a.main.post(() -> {
                                a.openTab(a.deck);
                                a.deck.probe(f.getPath());
                            });
                        } catch (Exception e) {
                            Log.i("SlovoProbe", "{\"deckurl\":" + JSONObject.quote(String.valueOf(e)) + "}");
                        }
                    }).start();
                    wait = 5000;
                    break;
                }
                case "receiver": {
                    // receiver:AirPlay,10.0.2.2:7000 — додати приймач і підключитись
                    String[] v = arg.split(",", 2);
                    Outputs.addManual(v[0], v[1]);
                    a.main.postDelayed(() -> {
                        for (Outputs.Device d : Outputs.devices) if (d.kind.equals(v[0]) && !d.connected) Outputs.toggle(d);
                    }, 800);
                    wait = 6000;
                    break;
                }
                case "voskmodel":
                    a.openTab(a.captions);
                    a.captions.downloadModel(arg, () -> { });
                    break;
                case "voskfile": {
                    String[] v = arg.split(",", 2);
                    a.openTab(a.captions);
                    a.captions.offlineFromAudio(v[1], v[0]);
                    break;
                }
                case "module": {
                    // module:songbook:englishworship — поставити ресурс із каталогу GitHub за його номером
                    String id = arg;
                    new Thread(() -> {
                        String report;
                        try {
                            java.util.List<Modules.Item> catalog = Modules.fetchCatalog();
                            Modules.Item found = null;
                            for (Modules.Item it : catalog) if (it.id.equals(id)) found = it;
                            if (found == null) throw new Exception("немає в каталозі (усього " + catalog.size() + ")");
                            Modules.install(a, found, note -> { });
                            report = "{\"module\":" + JSONObject.quote(id) + ",\"catalog\":" + catalog.size() + ",\"installed\":" + Modules.installed(found)
                                + ",\"version\":" + JSONObject.quote(Modules.installedVersion(id)) + ",\"updates\":" + Modules.updates(catalog) + "}";
                        } catch (Exception e) {
                            report = "{\"module\":" + JSONObject.quote(id) + ",\"error\":" + JSONObject.quote(String.valueOf(e.getMessage())) + "}";
                        }
                        String line = report;
                        a.main.post(() -> {
                            Log.i("SlovoProbe", line);
                            a.bible.reload();
                            a.songs.reload();
                        });
                    }).start();
                    wait = 9000;
                    break;
                }
                case "tab":
                    for (Panel p : a.panels) if (p.key().equals(arg)) a.openTab(p);
                    break;
                case "license":
                    Prefs.put("licenseAccepted", arg.equals("reset") ? 0 : LicenseScreen.VERSION);
                    break;
                case "ndi":
                    // ndi:on / ndi:off / ndi:keyed / ndi:solid
                    if (arg.equals("keyed") || arg.equals("solid")) {
                        Prefs.put("ndiKey", arg.equals("keyed"));
                        Ndi.restart(a);
                    } else if (arg.equals("cpu") || arg.equals("gpu")) {
                        // ndi:cpu — як на телефоні, де відеокарта кадру не дала: основне джерело малює процесор
                        Prefs.put("ndiForceCpu", arg.equals("cpu"));
                        Ndi.restart(a);
                    } else if (arg.equals("wifi") || arg.equals("full")) {
                        Prefs.put("ndiWifi", arg.equals("wifi"));
                        Ndi.restart(a);
                    } else if (arg.startsWith("fps")) Prefs.put("ndiFps", Integer.parseInt(arg.substring(3)));
                    else Prefs.put("ndi", arg.equals("on"));
                    Ndi.apply(a);
                    wait = 2500;
                    break;
                case "live": {
                    // live:on / live:off / live:w1280 / live:kbps1000 / live:fps25 / live:gop2 / live:caller:host:port / live:listener / live:latency120
                    if (arg.equals("on") || arg.equals("off")) Prefs.put("live", arg.equals("on"));
                    else if (arg.startsWith("w")) Prefs.put("liveW", Integer.parseInt(arg.substring(1)));
                    else if (arg.startsWith("kbps")) Prefs.put("liveKbps", Integer.parseInt(arg.substring(4)));
                    else if (arg.startsWith("fps")) Prefs.put("liveFps", Integer.parseInt(arg.substring(3)));
                    else if (arg.startsWith("gop")) Prefs.put("liveGop", Integer.parseInt(arg.substring(3)));
                    else if (arg.startsWith("latency")) Prefs.put("srtLatency", Integer.parseInt(arg.substring(7)));
                    else if (arg.equals("baseline") || arg.equals("high")) Prefs.put("liveBaseline", arg.equals("baseline"));
                    else if (arg.startsWith("caller:")) {
                        Prefs.put("srtCaller", true);
                        Prefs.put("srtTarget", arg.substring(7));
                    } else if (arg.equals("listener")) Prefs.put("srtCaller", false);
                    if (arg.equals("on") || arg.equals("off")) LiveStream.apply(a); else LiveStream.restart(a);
                    wait = 2500;
                    break;
                }
                case "mark":
                    // Мітка часу пристрою — для заміру затримки потоку: mark;;black
                    Log.i("SlovoProbe", "{\"mark\":" + System.currentTimeMillis() + "}");
                    break;
                case "hall": a.startActivity(new Intent(a, HallActivity.class)); break;
                case "sound":
                    // sound:ask — попросити дозвіл на звук програми (вікно Android); sound:stop
                    if (arg.equals("stop")) SoundTap.stop();
                    else if (arg.equals("dump")) SoundTap.dumpStart(new java.io.File(a.getExternalFilesDir(null), "test/tap.raw"));
                    else SoundTap.ask(a);
                    wait = 2000;
                    break;
                case "say":
                    // say:<фраза> — ніби мовець сказав (титри наживо); saypart:<початок фрази>
                    a.captions.probeSay(arg, false, false);
                    break;
                case "saypart": a.captions.probeSay(arg, true, false); break;
                case "saystale": a.captions.probeSay(arg, false, true); break;
                case "captionshow":
                    a.openTab(a.captions);
                    a.captions.showOwn();
                    break;
                case "captionclear": a.captions.clearScreen(); break;
                case "captionstop": a.captions.stopAll(); break;
                case "updatecheck":
                    // updatecheck — перевірити оновлення, як з меню (updatecheck:auto — як самостійно, без діалогу).
                    if (arg.equals("auto")) {
                        Prefs.put("updateChecked", 0L);
                        Updates.tick(a);
                    } else {
                        Updates.check(a, true);
                    }
                    wait = 4000;
                    break;
                case "updateinstall":
                    if (Updates.found != null) Updates.install(a, Updates.found);
                    break;
                case "captionmode":
                    // captionmode:live — «Наживо»; captionmode:prepared,<фраза|фраза> — «За заготовкою» з цим текстом.
                    a.openTab(a.captions);
                    a.captions.probeMode(arg.startsWith("prepared"), arg.contains(",") ? arg.substring(arg.indexOf(',') + 1) : "");
                    break;
                case "who":
                    // who — відкрити «Хто підключений» (як дотик до «Приймачів: N» угорі).
                    a.showWho();
                    break;
                case "clearsec": Prefs.put("captionClearSec", Integer.parseInt(arg)); break;
                case "castmode":
                    Prefs.put("castMode", Integer.parseInt(arg));
                    Outputs.modeChanged();
                    break;
                case "devmode": {
                    // devmode:DLNA=0 — свій спосіб показу для приймачів цього виду (0 кадри, 2 потік, -1 як для всіх)
                    String[] v = arg.split("=", 2);
                    for (Outputs.Device d : new java.util.ArrayList<>(Outputs.devices)) {
                        if (d.kind.equals(v[0])) Outputs.setModeOf(d, Integer.parseInt(v[1]));
                    }
                    break;
                }
                case "connect": {
                    // connect:10.0.2.2 — знайти за адресою й показати, що знайдено; connect:DLNA@10.0.2.2 — ще й підключити
                    int sign = arg.indexOf('@');
                    String kind = sign > 0 ? arg.substring(0, sign) : "", where = sign > 0 ? arg.substring(sign + 1) : arg;
                    Outputs.lookup(where, (found, problem) -> {
                        StringBuilder b = new StringBuilder();
                        for (Outputs.Device d : found) {
                            b.append(d.kind).append(" «").append(d.name).append("» ").append(d.host).append(':').append(d.port).append("; ");
                            if (d.kind.equals(kind) && d.session == null) Outputs.toggle(d);
                        }
                        Log.i("SlovoProbe", "{\"lookup\":" + JSONObject.quote(b.toString()) + ",\"problem\":" + JSONObject.quote(problem) + "}");
                    });
                    wait = 9000;
                    break;
                }
                case "found": {
                    // found:Chromecast|назва|модель|id|адреса|порт — удати, що пошук знайшов приймач (для стенда).
                    String[] v = arg.split("\\|", -1);
                    Discovery.Found f = new Discovery.Found();
                    f.kind = v[0];
                    f.name = v[1];
                    f.model = v[2];
                    f.uid = v[3];
                    f.host = v[4];
                    f.port = Integer.parseInt(v[5]);
                    Outputs.merge(f, false);
                    break;
                }
                case "disconnect":
                    for (Outputs.Device d : new java.util.ArrayList<>(Outputs.devices)) if (d.session != null) Outputs.toggle(d);
                    break;
                case "outputs": a.outputs.openPage(arg); break;
                case "stylebg": {
                    // stylebg:0,<шлях> — картинка тла для роду слайдів (0 Біблія, 1 пісні, 2 текст, 3 титри); stylebg:0, — без картинки
                    String[] v = arg.split(",", 2);
                    int kind = Integer.parseInt(v[0]);
                    Style st = Style.get(kind).copy();
                    st.bgImage = v.length > 1 ? v[1] : "";
                    Style.save(kind, st);
                    Stage.changed();
                    break;
                }
                case "blankbg": {
                    // blankbg:#1B3A6B — тло порожнього екрана кольором; blankbg:#1B3A6B,#000000 — переходом; blankbg: — чорне
                    Style st = Style.blank().copy();
                    String[] v = arg.split(",");
                    st.bgImage = "";
                    st.bgTop = arg.isEmpty() ? 0xFF000000 : 0xFF000000 | Integer.parseInt(v[0].replace("#", ""), 16);
                    st.bgBottom = v.length > 1 ? 0xFF000000 | Integer.parseInt(v[1].replace("#", ""), 16) : st.bgTop;
                    Style.saveBlank(st);
                    Stage.changed();
                    break;
                }
                case "nobg": {
                    // nobg:hall=1 / nobg:ndi=0 / nobg:live=1 / nobg:web=1 / nobg:frames=1 / nobg:off (усі) / nobg:color=#00FF00
                    String[] v = arg.split("=", 2);
                    if (v[0].equals("off")) {
                        for (String k : new String[] {Keying.HALL, Keying.NDI, Keying.LIVE, Keying.WEB, Keying.FRAMES}) {
                            if (Keying.on(k)) Keying.set(a, k, false);
                        }
                    } else if (v[0].equals("color")) {
                        Keying.setColor(a, 0xFF000000 | Integer.parseInt(v[1].replace("#", ""), 16));
                    } else {
                        String k = v[0].equals("hall") ? Keying.HALL : v[0].equals("ndi") ? Keying.NDI : v[0].equals("live") ? Keying.LIVE
                            : v[0].equals("web") ? Keying.WEB : Keying.FRAMES;
                        Keying.set(a, k, v[1].equals("1"));
                    }
                    wait = 2500;
                    break;
                }
                case "prefb": {
                    // prefb:externalAsk=false — логічне налаштування (для стенда)
                    String[] v = arg.split("=", 2);
                    Prefs.put(v[0], Boolean.parseBoolean(v[1]));
                    if (v[0].equals("encoderAsync")) Program.encoderAsync = Boolean.parseBoolean(v[1]);
                    break;
                }
                case "prefs": {
                    // prefs:updateApi=http://10.0.2.2:8766/latest.json — рядкове налаштування (для стенда); prefs:updateApi= — прибрати
                    String[] v = arg.split("=", 2);
                    Prefs.put(v[0], v.length > 1 ? v[1] : "");
                    break;
                }
                case "prefi": {
                    // prefi:effectMs=2000 — числове налаштування (для стенда)
                    String[] v = arg.split("=", 2);
                    Prefs.put(v[0], Integer.parseInt(v[1]));
                    break;
                }
                case "hide": a.hideHall(); break;
                case "ytdlp":
                    // ytdlp:check — поставити/оновити yt-dlp зараз; ytdlp:tick — як за розкладом; ytdlp:forget — забути потоки.
                    if (arg.equals("tick")) YtDlp.tick(a);
                    else if (arg.equals("forget")) YtDlp.forget(Media.I.ytId);
                    else YtDlp.checkNow();
                    break;
                case "bgadd": {
                    // bgadd:<шлях до картинки> — покласти картинку в теку фонів (стенд)
                    java.io.File from = new java.io.File(arg), to = new java.io.File(Modules.backgrounds(), from.getName());
                    try (java.io.InputStream in = new java.io.FileInputStream(from); java.io.OutputStream out = new java.io.FileOutputStream(to)) {
                        byte[] buffer = new byte[65536];
                        int n;
                        while ((n = in.read(buffer)) > 0) out.write(buffer, 0, n);
                    }
                    break;
                }
                case "hallres":
                    Program.setHall(a, Integer.parseInt(arg));
                    break;
                case "look": StyleEditor.quick(a, Style.BIBLE); break;
                case "web": WebAccess.open(a); break;
                case "trace": Trace.on = arg.equals("on"); break;
                case "report":
                    // Звіт про стан — у журнал (як побачить розробник)
                    for (String line : Report.text(a).split("\n")) Log.i("SlovoReport", line);
                    break;
                case "rtmp": {
                    // rtmp:rtmp://10.0.2.2:1935/live|ключ — увімкнути ефір; rtmp:off
                    if (arg.equals("off")) {
                        Prefs.put("rtmpOn", false);
                    } else {
                        String[] v = arg.split("\\|", 2);
                        Prefs.put("rtmpUrl", v[0]);
                        Prefs.put("rtmpKey", v.length > 1 ? v[1] : "");
                        Prefs.put("rtmpOn", true);
                    }
                    LiveStream.restart(a);
                    wait = 4000;
                    break;
                }
                case "udp":
                    // udp:10.0.2.2:5004 — MPEG-TS по UDP; udp:off
                    if (arg.equals("off")) Prefs.put("udpOn", false);
                    else {
                        Prefs.put("udpTarget", arg);
                        Prefs.put("udpOn", true);
                    }
                    LiveStream.restart(a);
                    wait = 3000;
                    break;
                case "fx": StyleEditor.effects(a); break;
                case "bg": StyleEditor.openBackground(a, arg.equals("blank") ? StyleEditor.BLANK_SCREEN : Integer.parseInt(arg), "Тло", null); break;
                case "find":
                    a.openTab(a.settings);
                    a.settings.find(arg);
                    break;
                case "settings":
                    a.openTab(a.settings);
                    if (!arg.isEmpty()) a.settings.open(arg);
                    break;
                case "caption":
                    // caption:<текст> — титри поверх; caption: — сховати.
                    Stage.setCaption(arg);
                    Stage.showCaption(!arg.isEmpty());
                    break;
                case "show": a.show(); break;
                case "next": a.stepLive(1); break;
                case "prev": a.stepLive(-1); break;
                case "black": Stage.setBlack(!Stage.black); break;
                case "notext": Stage.setNoText(!Stage.noText); break;
                case "freeze": Stage.setFrozen(!Stage.frozen); break;
                case "auto":
                    if (!arg.isEmpty() && !arg.equals("0")) Prefs.put("autoSec", Integer.parseInt(arg));
                    a.setAuto(!arg.equals("0"));
                    break;
                case "effect": Prefs.put("effect", Integer.parseInt(arg)); break;
                case "zoom": {
                    String[] v = arg.split(",");
                    if (v.length < 3) Stage.resetFocus();
                    else Stage.setZoom(Float.parseFloat(v[0]), Float.parseFloat(v[1]), Float.parseFloat(v[2]));
                    break;
                }
                case "pointer": {
                    String[] v = arg.split(",");
                    if (v.length < 2) Stage.setPointer(-1f, -1f);
                    else Stage.setPointer(Float.parseFloat(v[0]), Float.parseFloat(v[1]));
                    break;
                }
                case "orientation":
                    Prefs.put("orientation", Integer.parseInt(arg));
                    a.applyOrientation();
                    wait = 1500;
                    break;
                case "scale":
                    Prefs.put("uiScale", Integer.parseInt(arg));
                    a.recreate();
                    return;
                case "lang":
                    Prefs.put("lang", arg);
                    a.relanguage();
                    break;
                case "plan":
                    if (arg.equals("start")) a.startPlan(0);
                    else if (arg.equals("stop")) a.stopPlan();
                    else if (arg.equals("clear")) {
                        Plan.current().items.clear();
                        Plan.current().save();
                        a.plan.refresh();
                    } else if (arg.startsWith("repeat")) {
                        Plan.current().repeat = Integer.parseInt(arg.substring(6));
                    } else if (arg.startsWith("auto")) {
                        Plan.current().auto = true;
                        Plan.current().seconds = Integer.parseInt(arg.substring(4));
                    } else {
                        Plan.Item it = (a.source != null ? a.source : a.active).item();
                        if (it != null) {
                            Plan.current().items.add(it);
                            Plan.current().save();
                            a.plan.refresh();
                        }
                    }
                    break;
                case "wait":
                    wait = Long.parseLong(arg);
                    break;
                case "state":
                    Log.i("SlovoProbe", state(a).toString());
                    break;
                default:
                    Log.i("SlovoProbe", "{\"unknown\":\"" + name + "\"}");
                    break;
            }
        } catch (Throwable e) {
            Log.i("SlovoProbe", "{\"error\":" + JSONObject.quote(step + ": " + e) + "}");
        }
        a.main.postDelayed(() -> runFrom(a, steps, at + 1), wait);
    }

    /// Кадри в залі за `ms` мілісекунд: скільки різних слайдів-кадрів змінилось, скільки з них анімаційні (`frame`) і яким був
    /// зелений канал посередині кадру (за ним видно, що відео в слайді справді йде).
    private static void watchFrames(MainActivity a, int ms, String save) {
        final java.io.File folder = a.getExternalFilesDir(null);
        final long until = android.os.SystemClock.uptimeMillis() + ms;
        final int[] counts = new int[3];   // змін слайда, з них кадрів анімації, різних за відбитком
        final java.util.HashSet<Long> seen = new java.util.HashSet<>();
        final int[] green = {255, 0};
        final Slide[] last = {Stage.live};
        final long[] firstAt = {0};
        Runnable tick = new Runnable() {
            @Override
            public void run() {
                Slide now = Stage.live;
                if (now != last[0]) {
                    last[0] = now;
                    counts[0]++;
                    if (now != null && now.frame) counts[1]++;
                    if (now != null && now.bitmap != null && !now.bitmap.isRecycled()) {
                        android.graphics.Bitmap b = now.bitmap;
                        long hash = 17;
                        for (int i = 1; i < 8; i++) {
                            for (int j = 1; j < 6; j++) hash = hash * 31 + b.getPixel(b.getWidth() * i / 8, b.getHeight() * j / 6);
                        }
                        if (seen.add(hash)) {
                            counts[2]++;
                            if (!save.isEmpty() && folder != null && counts[2] <= 60) {
                                try (java.io.FileOutputStream out = new java.io.FileOutputStream(new java.io.File(folder, "fx-" + save + "-" + (counts[2] < 10 ? "0" : "") + counts[2] + ".jpg"))) {
                                    android.graphics.Bitmap small = android.graphics.Bitmap.createScaledBitmap(b, 320, Math.max(1, 320 * b.getHeight() / b.getWidth()), true);
                                    small.compress(android.graphics.Bitmap.CompressFormat.JPEG, 80, out);
                                    small.recycle();
                                } catch (Throwable ignored) { }
                            }
                        }
                        int g = android.graphics.Color.green(b.getPixel(b.getWidth() / 2, b.getHeight() / 2));
                        green[0] = Math.min(green[0], g);
                        green[1] = Math.max(green[1], g);
                    }
                }
                if (android.os.SystemClock.uptimeMillis() < until) {
                    a.main.postDelayed(this, 8);
                    return;
                }
                Log.i("SlovoProbe", "{\"fxwatch\":{\"ms\":" + ms + ",\"changes\":" + counts[0] + ",\"animFrames\":" + counts[1] + ",\"distinct\":" + counts[2]
                    + ",\"centerGreenMin\":" + (green[0] == 255 && green[1] == 0 ? -1 : green[0]) + ",\"centerGreenMax\":" + green[1] + "}}");
            }
        };
        a.main.post(tick);
    }

    static JSONObject state(MainActivity a) throws Exception {
        JSONObject o = new JSONObject();
        Slide s = Stage.shown();
        String[] kinds = {"blank", "text", "image", "video", "youtube", "page"};
        o.put("kind", kinds[s.kind]).put("title", s.title).put("footer", s.footer).put("label", s.label)
            .put("text", s.text.length() > 160 ? s.text.substring(0, 160) : s.text)
.put("zoom", Stage.zoom).put("pointer", Stage.pointX + "," + Stage.pointY)
            .put("black", Stage.black).put("noText", Stage.noText).put("frozen", Stage.frozen).put("seq", Stage.seq);
        o.put("preview", a.preview == null ? "" : a.preview.label);
        o.put("tab", a.active == null ? "" : a.active.key());
        o.put("lang", W.code());
        o.put("auto", a.auto).put("planRunning", a.planRunning).put("planIndex", a.planIndex).put("planSize", Plan.current().items.size());
        o.put("bibles", App.library.modules(Library.BIBLE).size()).put("songbooks", App.library.modules(Library.SONGS).size());
        JSONArray displays = new JSONArray();
        for (Display d : a.displays.list()) displays.put(Displays.describe(d) + (a.displays.showing(d) ? " [зал]" : ""));
        o.put("displays", displays);
        o.put("primaryHall", HallLayout.primary() == null ? 0 : HallLayout.primary().rank);
        Program pr = Program.get();
        o.put("program", pr == null ? new JSONObject().put("on", false).put("problem", Program.lastProblem)
            : new JSONObject().put("on", true).put("size", pr.width() + "x" + pr.height()).put("frames", pr.frames()).put("problem", Program.problem())
                .put("keyed", pr.keyedOpen()).put("keyFrames", pr.keyFrames()));
        o.put("nobg", Keying.summary());
        o.put("name", Names.host()).put("caption", Stage.visibleCaption()).put("captionText", a.captions.probeText())
            .put("captionPrepared", a.captions.probePrepared()).put("who", Who.probe(a))
            .put("update", new JSONObject().put("version", App.version()).put("state", Updates.state)
                .put("found", Updates.found == null ? "" : Updates.found.version));
        o.put("sound", new JSONObject().put("tap", SoundTap.running()).put("chunks", SoundTap.chunks).put("peak", SoundTap.peak).put("problem", SoundTap.problem)
            .put("ndiAudio", Ndi.audioFrames).put("ndiFast", Ndi.fast()));
        PresentationPlayer fx = a.deck.player;
        o.put("fx", new JSONObject().put("effects", PresentationPlayer.effects()).put("auto", PresentationPlayer.autoAdvance()).put("holding", fx.holding())
            .put("page", fx.hasDeck() ? fx.index() + 1 : 0).put("steps", fx.completed()).put("busy", fx.busy()).put("frames", fx.framesDelivered)
            .put("transitions", fx.transitionsRun).put("stepsRun", fx.stepsRun).put("last", fx.lastKind).put("playing", fx.playingMediaCount())
            .put("videoFrames", fx.videoFrames()).put("mediaProblem", fx.mediaProblem()).put("media", fx.mediaDiag()).put("side", fx.side));
        o.put("web", Server.address());
        o.put("ndi", new JSONObject().put("available", Ndi.available()).put("on", Ndi.on()).put("connections", Ndi.connections)
            .put("frames", Ndi.frames).put("problem", Ndi.problem).put("version", Ndi.version()).put("mainKeyed", Ndi.mainKeyed)
            .put("keyFrames", Ndi.keyFrames).put("keyConnections", Ndi.keyConnections).put("alphaGpu", Ndi.alphaGpu).put("alphaDrawn", Ndi.alphaDrawn)
            .put("alphaDrawMaxMs", Ndi.alphaDrawMaxMs).put("alphaComposeMaxMs", Ndi.alphaComposeMaxMs)
            .put("alphaTexFrames", Program.alphaCounts()[0]).put("alphaSent", Program.alphaCounts()[1]));
        o.put("license", Prefs.i("licenseAccepted", 0));
        LiveStream live = LiveStream.current();
        o.put("live", live == null ? JSONObject.NULL : new JSONObject().put("on", LiveStream.on()).put("size", live.width + "x" + live.height)
            .put("fps", live.fps).put("kbpsCap", live.kbps).put("rateNow", live.rateNow()).put("ws", live.wsClients()).put("kbpsNow", live.kbpsNow()).put("frames", live.frames())
            .put("rtsp", live.rtspClients()).put("srt", live.srtClients()).put("http", live.httpClients())
            .put("encoder", live.encoder()).put("problems", live.problems()).put("sound", live.soundState()).put("aac", live.audioFrames()).put("srtStats", live.srtStats()).put("srtLib", Srt.version())
            .put("hls", live.hlsWatched()).put("forReceivers", LiveStream.forReceivers).put("rtmp", live.rtmpState()).put("udp", live.udpState()).put("lagMs", live.encoderLag()).put("glWaitMs", Program.waits()));
        JSONArray receivers = new JSONArray();
        for (Outputs.Device d : Outputs.devices) receivers.put(d.kind + " " + d.name + " " + d.host + ":" + d.port + (d.connected ? " [показує]" : "")
            + (d.remembered ? " [знайомий" + (d.on ? ", увімкнений" : "") + "]" : "") + (d.state.isEmpty() ? "" : " — " + d.state));
        o.put("receivers", receivers);
        o.put("tv", Outputs.tvLast);
        o.put("castMode", Outputs.mode()).put("scan", Outputs.summary());
        Media m = Media.I;
        o.put("media", new JSONObject().put("title", m.title).put("playing", m.playing()).put("pos", m.position())
            .put("dur", m.duration()).put("youtube", m.youtube).put("ytStream", m.ytStream).put("ytVia", m.ytVia).put("ytState", m.youtubeState()).put("error", m.error).put("video", m.videoW + "x" + m.videoH));
        o.put("awake", Awake.state() + " · " + Awake.why());
        o.put("ytdlp", new JSONObject().put("ready", YtDlp.ready()).put("supported", YtDlp.supported())
            .put("version", YtDlp.toolVersion()).put("python", YtDlp.pythonReady()).put("busy", YtDlp.busy).put("status", YtDlp.status()));
        return o;
    }
}
