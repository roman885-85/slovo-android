package ua.church.slovo.android;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.view.Display;
import android.view.View;

/// Вкладка «Виводи»: куди йде показ — розділами.
///
///  • «Екран по кабелю» — HDMI, USB-C, DisplayPort: Android підключає сам,
///    зал відкривається на них автоматично;
///  • «Бездротові екрани» — Chromecast, телевізори з DLNA й AirPlay, Miracast:
///    програма шукає їх сама, підключитися можна й за адресою чи ім'ям;
///  • «Браузер і пульт» — сторінка зали для будь-якого екрана з браузером,
///    OBS, потік MJPEG, пульт;
///  • «Потік H.264» — RTSP, SRT, HTTP для програм трансляції;
///  • «NDI» — для vMix, OBS, Wirecast у тій самій мережі.
final class OutputsPanel extends Panel {

    private Pages pages;

    OutputsPanel(MainActivity a) { super(a); }

    @Override
    String title() { return W.t("Виводи"); }

    @Override
    String key() { return "outputs"; }

    @Override
    int icon() { return R.drawable.ic_cast; }

    static String cable() { return W.t("Екран по кабелю"); }

    static String wireless() { return W.t("Бездротові екрани"); }

    static String browser() { return W.t("Браузер і пульт"); }

    static String stream() { return W.t("Потік H.264"); }

    static String broadcast() { return W.t("Ефір: YouTube, Facebook, RTMP"); }

    /// Куди вести ефір: назва, адреса сервера (RTMPS — де сервіс його дає).
    private static final String[][] SERVICES = {
        {"YouTube", "rtmps://a.rtmps.youtube.com:443/live2"},
        {"Facebook", "rtmps://live-api-s.facebook.com:443/rtmp/"},
        {"Twitch", "rtmp://live.twitch.tv/app"},
        {"Restream", "rtmp://live.restream.io/live"},
    };

    private static String broadcastState() {
        if (!Prefs.b("rtmpOn", false)) return W.t("вимкнено") + (Prefs.s("rtmpUrl", "").isEmpty() ? "" : " · " + service());
        LiveStream l = LiveStream.current();
        String st = l == null ? "" : l.rtmpState();
        return service() + " · " + (st.isEmpty() ? W.t("запускаю…") : st);
    }

    /// Назва сервісу за адресою (або сама адреса).
    private static String service() {
        String url = Prefs.s("rtmpUrl", "");
        for (String[] s : SERVICES) if (url.equals(s[1])) return s[0];
        return url.isEmpty() ? W.t("не вибрано") : url.replaceAll("^rtmps?://", "").replaceAll("/.*$", "");
    }

    @Override
    View build() {
        pages = new Pages(a, false);
        if (!a.isWide()) pages.heading = title();
        // Хто зараз бере зал — перелік з адресами (той самий, що й дотик до «Приймачів: N» угорі).
        pages.addAction(R.drawable.ic_cast, W.t("Хто підключений"), () -> {
            int n = Who.viewers(a);
            return n > 0 ? W.f("глядачів: %d", n) + " · " + W.t("екрани, приймачі, NDI, потік, браузер") : W.t("нікого, крім цього екрана");
        }, () -> Who.show(a));
        pages.addAction(R.drawable.ic_link, W.t("Відкрити в браузері"), WebAccess::summary, () -> WebAccess.open(a));
        pages.addAction(R.drawable.ic_fullscreen, W.t("Роздільність зали"), () -> Program.hallName() + " · " + W.t("кадр для екрана, NDI, потоку й приймачів"),
            () -> pickResolution(a, this::rebuild));
        pages.add(R.drawable.ic_black, cable(), this::cableSummary, this::cablePage);
        pages.add(R.drawable.ic_cast, wireless(), () -> W.t("Chromecast, телевізори (DLNA), AirPlay, Miracast") + " · " + Outputs.summary(), this::wirelessPage);
        pages.add(R.drawable.ic_link, browser(), () -> {
            String url = Names.url("http", Server.port(), "/");
            return url.isEmpty() ? W.t("пристрій не в мережі") : W.t("будь-який екран з браузером, OBS, пульт") + " · " + url;
        }, this::browserPage);
        pages.add(R.drawable.ic_youtube, broadcast(), OutputsPanel::broadcastState, this::broadcastPage);
        pages.add(R.drawable.ic_media, stream(), () -> W.t("OBS, vMix, Wirecast, VLC, IPTV") + " · " + streamState(), this::streamPage);
        pages.add(R.drawable.ic_slides, "NDI", () -> W.t("vMix, OBS, Wirecast у тій самій мережі") + " · " + ndiState(), this::ndiPage);
        pages.onPage = () -> {
            Outputs.watching = a.active == this && wireless().equals(pages.current());
            if (Outputs.watching && System.currentTimeMillis() - Outputs.lastScan > 10_000) Outputs.rescan();
        };
        a.displays.onChange = () -> a.main.post(this::rebuild);
        Outputs.onChange = () -> a.main.post(this::rebuild);
        LiveStream.onChange = () -> a.main.post(() -> {
            if (pages != null) pages.refresh();
            a.refreshButtons();
        });
        Ndi.onChange = () -> a.main.post(() -> {
            if (pages != null) pages.refresh();
            a.refreshButtons();
        });
        return pages.view();
    }

    @Override
    void shown() {
        if (pages == null) return;
        pages.rebuild();
        Outputs.watching = wireless().equals(pages.current());
    }

    @Override
    boolean back() {
        if (pages != null && pages.back()) return true;
        Outputs.watching = false;
        return false;
    }

    /// Відкрити вкладку одразу на розділі (з налаштувань, з головного екрана).
    void openPage(String title) {
        a.openTab(this);
        view();
        pages.show(title);
    }

    /// Склад рядків змінився (знайшовся приймач, підключили екран) — перебудувати відкритий розділ.
    private void rebuild() {
        if (pages == null) return;
        if (a.active != this) Outputs.watching = false;
        pages.rebuild();
    }

    private void fill() { rebuild(); }

    private String cableSummary() {
        Display[] ds = a.displays.list();
        if (ds.length == 0) return W.t("HDMI, USB-C, DisplayPort") + " · " + W.t("не підключено");
        int shown = 0;
        for (Display d : ds) if (a.displays.showing(d)) shown++;
        return W.f("підключено: %d", ds.length) + (shown > 0 ? " · " + W.t("зал показано") : "");
    }

    private static String streamState() {
        LiveStream l = LiveStream.current();
        if (l == null) return W.t("вимкнено");
        String trouble = l.problems();
        if (!trouble.isEmpty()) return trouble;
        return W.f("%d кбіт/с · приймачів: %d", l.kbpsNow(), l.receivers());
    }

    private static String ndiState() {
        if (!Ndi.available()) return W.t("недоступно");
        if (!Ndi.problem.isEmpty()) return Ndi.problem;
        if (!Ndi.on()) return W.t("вимкнено");
        return Ndi.connections > 0 ? W.f("дивляться: %d", Ndi.connections) : W.t("передає, ніхто не дивиться");
    }

    /// Вибір роздільності зали: одна на всі виводи.
    static void pickResolution(MainActivity a, Runnable done) {
        String[] names = new String[Program.HEIGHTS.length];
        int checked = 0;
        for (int i = 0; i < names.length; i++) {
            int h = Program.HEIGHTS[i];
            names[i] = h == 0 ? W.t("Авто — за підключеним екраном і виводами")
                : h == 540 ? "960×540 — " + W.t("для слабкого Wi-Fi")
                : h == 720 ? "1280×720 (HD)"
                : h == 1080 ? "1920×1080 (Full HD)"
                : h == 1440 ? "2560×1440 — " + W.t("лише екран по кабелю")
                : "3840×2160 (4K) — " + W.t("лише екран по кабелю");
            if (h == Prefs.i("hallH", 0)) checked = i;
        }
        Ui.pick(a, W.t("Роздільність зали"), names, checked, i -> {
            Program.setHall(a, Program.HEIGHTS[i]);
            if (a.displays != null) a.displays.sync();
            if (done != null) done.run();
        });
    }

    /// «Що показують приймачі» словами.
    static String modeName() {
        int m = Outputs.mode();
        return m == Outputs.MODE_STREAM ? W.t("потік зали") : m == Outputs.MODE_PAGE ? W.t("сторінку зали (Chromecast)") : W.t("кадри й відео");
    }

    static void pickMode(android.content.Context c, Runnable done) {
        String[] names = {
            W.t("Кадри й відео — слайди за мить, але без ефектів; YouTube — потоком"),
            W.t("Сторінку зали — лише Chromecast, через відкритий приймач DashCast"),
            W.t("Потік зали (типово) — усе, що бачить зал: ефекти, тло, відео, YouTube; на Chromecast — живий, ≈0,2 с"),
        };
        Ui.pick(c, W.t("Що показують приймачі"), names, Outputs.mode(), i -> {
            Prefs.put("castMode", i);
            Outputs.modeChanged();
            if (done != null) done.run();
        });
    }

    // MARK: Без фону

    /// «Без фону» для одного виводу: перемикач, а коли ввімкнено й формат прозорості не має (`alpha` — має) —
    /// рядок «Колір замість фону».
    private void noBg(Form f, String which, String title, boolean alpha) {
        f.toggle(R.drawable.ic_hide, title, which, false, () -> {
            Keying.apply(a, which);
            a.main.post(this::rebuild);
        });
        if (Keying.on(which) && !alpha) f.row(R.drawable.ic_effects, W.t("Колір замість фону"), Keying::colorName, this::pickKeyColor);
    }

    private void pickKeyColor() {
        String[] names = new String[Keying.COLORS.length];
        int checked = 0;
        for (int i = 0; i < names.length; i++) {
            names[i] = W.t(Keying.COLOR_NAMES[i]);
            if (Keying.COLORS[i] == Keying.color()) checked = i;
        }
        Ui.pick(a, W.t("Колір замість фону"), names, checked, i -> {
            Keying.setColor(a, Keying.COLORS[i]);
            pages.refresh();
        });
    }

    /// Пояснення для виводів без прозорості (H.264, JPEG, екран по кабелю).
    private static String keyNote() {
        return W.t("Без фону лишається те, що показують: текст слайда, титри, указка, картинка, відео. У цьому форматі прозорості не буває (у H.264 і JPEG немає такого каналу), тому замість фону — рівний колір: в OBS додайте до джерела фільтр «Luma Key» (для чорного) чи «Chroma Key» (для зеленого чи синього), у vMix — «Key», в ATEM — Luma чи Chroma Key. Справді прозорі — NDI і сторінка зали в браузері.");
    }

    // MARK: Розділи

    private void cablePage(Form f) {
        f.heading(W.t("Підключені екрани"));
        Display[] displays = a.displays.list();
        if (displays.length == 0) {
            f.note(W.t("Зовнішнього екрана не підключено. Підключіть монітор чи проектор кабелем HDMI або USB-C (якщо пристрій уміє виводити зображення) чи бездротовий екран — зал відкриється на ньому сам."));
        }
        for (Display d : displays) {
            f.row(R.drawable.ic_black, Displays.describe(d), () -> a.displays.showing(d) ? W.t("зал показано") : W.t("вимкнено"), null);
        }
        f.toggle(R.drawable.ic_play, W.t("Зал на зовнішньому екрані"), "externalDisplay", true, () -> a.displays.sync());
        f.row(R.drawable.ic_fullscreen, W.t("Роздільність зали"), Program::hallName, () -> pickResolution(a, this::rebuild));
        noBg(f, Keying.HALL, W.t("Без фону"), false);
        if (Keying.on(Keying.HALL)) f.note(W.t("Зал (екран по кабелю, Miracast, зал на весь екран і монітор у вікні) — без тла слайдів, на рівному кольорі: для відеомікшера, що накладає текст на камеру (ATEM, Roland — Luma чи Chroma Key). Інші виводи — кожен зі своїм «Без фону».") + "\n\n" + keyNote());
        f.toggle(R.drawable.ic_info, W.t("Питати, коли підключено екран"), "externalAsk", true, null);
        f.note(W.t("Кабель дає найкращу картинку без затримки. Підходять: USB-C з виводом відео (DisplayPort Alt Mode — більшість флагманів Samsung, Pixel 8 і новіші, багато планшетів; Samsung DeX), перехідник USB-C → HDMI, старі телефони з MHL, а також бездротовий екран (Miracast). Щойно Android бачить екран, «Слово» пропонує вивести на нього зал. Якщо екран не з'являється — пристрій не вміє виводити відео через свій роз'єм."));

        f.heading(W.t("Цей пристрій"));
        f.row(R.drawable.ic_fullscreen, W.t("Зал на весь цей екран"), () -> "", () -> a.startActivity(new Intent(a, HallActivity.class)));
        f.note(W.t("Для телевізора чи приставки з Android: поставте програму на них, відкрийте зал на весь екран, а керуйте з пульта в браузері телефона."));
    }

    private void wirelessPage(Form f) {
        // Miracast — на самому верху: програма не бачить його екранів сама (Android дозволяє шукати їх лише власному вікну),
        // а це найживіший спосіб — телефон і телевізор з'єднуються напряму, без роутера й Wi-Fi зали, затримка ~0,2 с.
        f.heading(W.t("Miracast — живий екран без роутера"));
        f.row(R.drawable.ic_cast, W.t("Вибрати екран Miracast у вікні Android"), () -> W.t("напряму з телевізором, затримка ~0,2 с"), () -> {
            if (!Outputs.castSettings()) Ui.info(a, W.t("Miracast"), W.t("На цьому пристрої немає вікна бездротового екрана. На Samsung — «Smart View» у шторці; на Pixel Miracast немає — беріть Chromecast."));
        });
        f.note(W.t("«Слово» само не бачить екранів Miracast: Android дозволяє шукати їх лише власному вікну («Трансляція», «Smart View», «Бездротовий екран»). Виберіть там телевізор — і зал піде на нього живою плавною картинкою, без роутера й слабкого Wi-Fi. Телевізор має вміти Miracast (у багатьох Android TV його немає)."));

        // Chromecast: живий потік (сторінка через DashCast, ~0,2 с) чи HLS у стандартному приймачі (секунди запасу, зі звуком).
        f.toggle(R.drawable.ic_cast, W.t("Живий потік на телевізори (≈0,2 с)"), "castLive", true, Outputs::modeChanged);
        f.toggle(R.drawable.ic_cast, W.t("Картинка по WebRTC (UDP) — пробно"), "liveRtc", false, Outputs::modeChanged);
        f.note(W.t("WebRTC — це UDP з вимірюванням мережі: на Wi-Fi, що то відпускає, то душить, картинка не застигає «слайдами», як на TCP (WebSocket). Поки що пробно й вимкнено: на деяких телевізорах картинка не складається — тоді за 7 с телевізор сам перейде на WebSocket. Звук іде окремо, WebSocket-ом."));
        f.note(W.t("Телевізор відкриває сторінку «Слова» й грає картинку зі звуком одразу, як вони виходять, — затримка близько 0,2 с, плавно, без накопичення. Chromecast — через власний приймач «Church Cast» (заставка з емблемою церкви); телевізор, знайдений як DLNA чи AirPlay, — через Chromecast того самого телевізора, а Samsung і LG — у їхньому браузері (перший раз дозвольте «Слову» пультом). Не вийшло за 15–20 с — «Слово» саме покаже звичайним потоком (затримка секунди). Вимкнено — завжди звичайний потік."));
        f.row(R.drawable.ic_fullscreen, W.t("Якість трансляції"), LiveStream::qualityName, () ->
            Ui.pick(a, W.t("Якість трансляції"), LiveStream.qualityNames(), LiveStream.quality(), i -> {
                LiveStream.setQuality(a, i);
                fill();
            }));
        f.row(R.drawable.ic_volume, W.t("Звук на телевізорах"), () -> {
            LiveStream l = LiveStream.current();
            return l != null ? l.soundState() : SoundTap.running() ? W.t("береться") : SoundTap.state();
        }, () -> {
            if (SoundTap.supported() && !SoundTap.running()) SoundTap.ask(a);
        });
        f.note(W.t("Типово — найвища якість: 1080p, до 8 Мбіт/с. Нерухомі слайди важать мало; на слабкому Wi-Fi «Слово» саме знижує швидкість до тієї, яку мережа пропускає, і повертає, щойно мережа дозволяє. Звук — те, що грає «Слово» (відео, пісні, YouTube); перший раз Android попросить дозволу."));

        f.heading(W.t("Знайдено в мережі"));
        f.row(R.drawable.ic_refresh, Outputs.scanning ? W.t("Шукаю…") : W.t("Шукати знову"), () -> {
            if (Outputs.scanning) return "";
            if (Outputs.lastScan == 0) return "";
            return W.f("перевірено о %s", android.text.format.DateFormat.format("HH:mm:ss", Outputs.lastScan).toString());
        }, Outputs::rescan);
        java.util.ArrayList<Outputs.Device> list = Outputs.shown();
        if (list.isEmpty()) {
            f.note(Server.ip().isEmpty()
                ? W.t("Пристрій не в мережі. Підключіться до Wi-Fi зали — і пошук почнеться сам.")
                : W.t("Поки нікого не знайдено. Приймач (Chromecast, телевізор, Apple TV) має бути ввімкнений і в тій самій мережі Wi-Fi, що й цей пристрій. Гостьовий Wi-Fi часто не пускає пристрої один до одного — тоді підключіться за адресою."));
        }
        for (Outputs.Device d : list) {
            f.entry(icon(d), d.name.isEmpty() ? d.host : d.name, () -> describe(d), () -> deviceMenu(d));
        }
        f.row(R.drawable.ic_add, W.t("Підключити за адресою або ім'ям"), () -> "", this::askAddress);
        f.note(W.t("Програма сама шукає приймачі, поки працює: Chromecast і телевізори з Chromecast, телевізори з DLNA (Samsung, LG, Sony, Philips), Apple TV та інші з AirPlay. Дотик — показувати на ньому зал; ще дотик — відключити. Колонки без екрана в переліку не показуються."));

        f.heading(W.t("Як показувати"));
        f.row(R.drawable.ic_slides, W.t("Що показують приймачі"), OutputsPanel::modeName, () -> pickMode(a, this::rebuild));
        f.toggle(R.drawable.ic_timer, W.t("Телевізори DLNA: потік як живе джерело"), "dlnaLive", true, () -> {
            for (Outputs.Device d : new java.util.ArrayList<>(Outputs.devices)) {
                if (d.session != null && Outputs.DLNA.equals(d.kind) && Outputs.modeOf(d) == Outputs.MODE_STREAM) Outputs.reopen(d);
            }
        });
        f.note(W.t("Потік для телевізора DLNA позначено як живий (за правилами DLNA телевізор тоді не має копичити запас). Затримку все одно задає сам телевізор: якщо вона й далі 5–10 с — торкніться телевізора в переліку → «Показувати на ньому кадрами» (миттєво, без ефектів) або підключіть його кабелем чи Miracast. Якщо з цим перемикачем телевізор не показує потоку — вимкніть його."));
        f.row(R.drawable.ic_fullscreen, W.t("Роздільність зали"), Program::hallName, () -> pickResolution(a, this::rebuild));
        int mode = Outputs.mode();
        String which = mode == Outputs.MODE_STREAM ? Keying.LIVE : mode == Outputs.MODE_PAGE ? Keying.WEB : Keying.FRAMES;
        noBg(f, which, W.t("Без фону"), which.equals(Keying.WEB));
        if (Keying.on(which)) f.note(mode == Outputs.MODE_STREAM ? W.t("Це те саме «Без фону», що й у потоку H.264 та ефіру: кодер на всіх один.")
            : mode == Outputs.MODE_PAGE ? W.t("Це те саме «Без фону», що й у сторінки зали в браузері.")
            : W.t("Це те саме «Без фону», що й у кадрів JPEG і MJPEG."));
        f.toggle(R.drawable.ic_repeat, W.t("Знову підключатися до знайомих"), "receiversAuto", true, null);
        if (Outputs.anyRemembered()) {
            f.row(R.drawable.ic_delete, W.t("Забути знайомі приймачі"), () -> "", () -> Ui.confirm(a, W.t("Забути всі приймачі, на яких уже показували?"), () -> {
                for (Outputs.Device d : new java.util.ArrayList<>(Outputs.devices)) if (d.remembered) Outputs.forget(d);
            }));
        }
        f.note(W.t("«Потік зали» (типово): телевізор грає один безперервний потік — те саме, що бачить зал, з ефектами, тлом, відео, YouTube, титрами й звуком; затримка 3–8 с (приймач накопичує запас). «Кадри й відео»: кожен слайд — окрема картинка, з'являється за мить, але ефектів немає, а деякі телевізори на кожному новому кадрі на мить гаснуть. Для екрана в самій залі найкраще кабель, Miracast або NDI."));

        f.row(R.drawable.ic_text, W.t("Журнал приймачів"), () -> "", this::journal);
        f.row(R.drawable.ic_share, W.t("Надіслати звіт про стан"), () -> "", () -> Report.send(a));
        f.note(W.t("Якщо телевізор чи Chromecast показує не те або відключається — у журналі видно, що програма йому сказала й що він відповів. Текст можна скопіювати й надіслати розробникові."));

        f.heading(W.t("Miracast (бездротовий екран Android)"));
        f.row(R.drawable.ic_cast, W.t("Відкрити трансляцію екрана Android"), () -> "", () -> {
            if (!Outputs.castSettings()) Ui.info(a, W.t("Miracast"), W.t("На цьому пристрої немає вікна бездротового екрана. На Samsung — «Smart View» у шторці; на Pixel Miracast немає — беріть Chromecast."));
        });
        f.note(W.t("Miracast підключає сам Android: виберіть телевізор у його вікні (на Samsung — «Smart View» у шторці). Щойно екран підключиться, «Слово» запропонує вивести на нього зал — без затримки потоку. Знайдені Android екрани Miracast з'являються й у переліку вище."));

        f.heading(W.t("AirPlay"));
        f.note(W.t("AirPlay без парування приймають старі Apple TV і програми-приймачі. Нові Apple TV і телевізори з AirPlay 2 вимагають парування, яке вміють лише пристрої Apple, — для них беріть DLNA того самого телевізора, Chromecast або NDI-приймач на Apple TV."));
    }

    /// Журнал розмови з приймачами: для пошуку причини, коли телевізор поводиться не так.
    private void journal() {
        String text = Outputs.journalText();
        android.widget.LinearLayout box = Ui.col(a);
        android.widget.LinearLayout tools = Ui.row(a);
        tools.setPadding(Ui.dp(10), Ui.dp(2), Ui.dp(10), Ui.dp(6));
        tools.addView(Ui.button(a, R.drawable.ic_copy, W.t("Скопіювати"), Ui.CARD2, () -> copy(text)), Ui.lp(0, Ui.dp(46), 1, 3));
        tools.addView(Ui.button(a, R.drawable.ic_share, W.t("Надіслати"), Ui.CARD2, () ->
            a.startActivity(Intent.createChooser(new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), W.t("Журнал приймачів")))), Ui.lp(0, Ui.dp(46), 1, 3));
        box.addView(tools);
        android.widget.ScrollView scroll = new android.widget.ScrollView(a);
        android.widget.TextView body = Ui.label(a, text.isEmpty() ? W.t("Журнал порожній: ще не підключались до жодного приймача.") : text, 12.5f, Ui.DIM);
        body.setTypeface(android.graphics.Typeface.MONOSPACE);
        body.setTextIsSelectable(true);
        body.setPadding(Ui.dp(14), Ui.dp(4), Ui.dp(14), Ui.dp(24));
        scroll.addView(body);
        box.addView(scroll, Ui.lp(Ui.FILL, 0, 1));
        Ui.page(a, W.t("Журнал приймачів"), box);
        scroll.post(() -> scroll.fullScroll(View.FOCUS_DOWN));
    }

    private static int icon(Outputs.Device d) {
        return d.kind.equals(Outputs.MIRACAST) ? R.drawable.ic_black : d.kind.equals(Outputs.DLNA) ? R.drawable.ic_media : R.drawable.ic_cast;
    }

    /// Під назвою приймача: що це, де й що з ним зараз.
    private static String describe(Outputs.Device d) {
        StringBuilder b = new StringBuilder(d.kind);
        if (!d.model.isEmpty() && !d.model.equals(d.name)) b.append(" · ").append(d.model);
        if (!d.host.isEmpty() && !d.kind.equals(Outputs.MIRACAST)) b.append(" · ").append(d.host);
        String state;
        if (d.connected) state = (d.state.isEmpty() ? W.t("показує зал") : d.state)
            + (d.latency >= 0 && d.state.isEmpty() ? " · " + W.t("затримка") + (d.latencyExact ? " " : " ≥ ") + (d.latency < 10
                ? String.format(java.util.Locale.ROOT, "%.1f", d.latency).replace('.', ',') : String.valueOf(Math.round(d.latency))) + " " + W.t("с") : "");
        else if (!d.state.isEmpty()) state = d.state;
        else if (d.seen == 0 && d.remembered) state = W.t("знайомий, зараз не видно в мережі");
        else state = W.t("торкніться, щоб показувати");
        return b + "\n" + state;
    }

    /// Дотик до приймача: підключити чи відключити; знайомий — ще й «Забути».
    private void deviceMenu(Outputs.Device d) {
        boolean miracast = d.kind.equals(Outputs.MIRACAST);
        if (!d.remembered || miracast) {
            Outputs.toggle(d);
            return;
        }
        String first = d.session != null ? W.t("Відключити") : W.t("Показувати на ньому зал");
        boolean stream = Outputs.modeOf(d) == Outputs.MODE_STREAM;
        // Свій спосіб для цього приймача: телевізор DLNA потоком копичить запас (затримка 5–10 с), кадрами — миттєво.
        String how = stream ? W.t("Показувати на ньому кадрами (миттєво, без ефектів)") : W.t("Показувати на ньому потоком (ефекти, звук; затримка телевізора)");
        Ui.menu(a, d.name, new String[] {first, how, W.t("Забути цей приймач")}, i -> {
            if (i == 0) Outputs.toggle(d);
            else if (i == 1) Outputs.setModeOf(d, stream ? Outputs.MODE_FRAMES : Outputs.MODE_STREAM);
            else Outputs.forget(d);
        });
    }

    /// Підключити за адресою чи ім'ям: програма сама з'ясує, що це за приймач.
    private void askAddress() {
        Ui.prompt(a, W.t("Адреса або ім'я приймача: 192.168.1.50, tv.local, «Вітальня»"), Prefs.s("lastReceiverAddress", ""), false, typed -> {
            if (typed.trim().isEmpty()) return;
            Prefs.put("lastReceiverAddress", typed.trim());
            a.status(W.f("Шукаю «%s»…", typed.trim()));
            Outputs.lookup(typed, (found, problem) -> {
                a.status("");
                if (found.isEmpty()) {
                    String page = Names.url("http", Server.port(), "/");
                    Ui.info(a, W.t("Приймача не знайдено"), problem + "\n\n"
                        + W.t("Перевірте адресу; приймач має бути ввімкнений і в тій самій мережі. Якщо це комп'ютер, телевізор чи приставка з браузером — відкрийте на ньому сторінку зали:") + "\n" + page);
                    return;
                }
                if (found.size() == 1) {
                    if (found.get(0).session == null) Outputs.toggle(found.get(0));
                    return;
                }
                String[] names = new String[found.size()];
                for (int i = 0; i < names.length; i++) names[i] = found.get(i).name + " · " + found.get(i).kind;
                Ui.menu(a, W.t("Знайдено кілька — на чому показувати?"), names, i -> {
                    if (found.get(i).session == null) Outputs.toggle(found.get(i));
                });
            });
        });
    }

    private void browserPage(Form f) {
        f.heading(W.t("Будь-який екран з браузером"));
        f.row(R.drawable.ic_fullscreen, W.t("Адреса великими літерами й QR-код"), () -> "", () -> WebAccess.open(a));
        String address = Server.address();
        if (address.isEmpty()) {
            f.note(W.t("Пристрій не в мережі. Підключіться до Wi-Fi зали — і тут з'явиться адреса."));
        } else {
            address(f, "http", Server.port(), "/", R.drawable.ic_link, W.t("Сторінка зали"));
            address(f, "http", Server.port(), "/remote", R.drawable.ic_copy, W.t("Пульт у браузері"));
            address(f, "http", Server.port(), "/tv", R.drawable.ic_media, W.t("Живий потік зали (≈0,2 с)"));
            f.note(W.f("Відкрийте адресу сторінки зали в браузері будь-якого пристрою в тій самій мережі: смарт-телевізор, ноутбук біля проектора, планшет, джерело «Браузер» в OBS для трансляції. Адреса з ім'ям (%s) не змінюється, коли роутер видасть пристрою іншу цифрову адресу; старі пристрої імен .local не знають — для них цифрова. Дотик до рядка копіює адресу.", Names.host().isEmpty() ? Names.device() + ".local" : Names.host()));
        }
        noBg(f, Keying.WEB, W.t("Сторінка зали без фону (прозора)"), true);
        if (!address.isEmpty()) {
            address(f, "http", Server.port(), "/?bg=0", R.drawable.ic_hide, W.t("Сторінка зали без фону — завжди"));
            address(f, "http", Server.port(), "/?bg=1", R.drawable.ic_image, W.t("Сторінка зали з фоном — завжди"));
        }
        f.note(W.t("Без фону сторінка прозора: у джерелі «Браузер» в OBS чи vMix текст слайдів і титри лягають просто на відео з камери (тло сторінки в OBS прозоре саме). У звичайному браузері прозоре видно як біле. Адреси з «?bg=0» і «?bg=1» не залежать від перемикача — так одна сторінка може йти з фоном на телевізор, а друга без фону в OBS."));

        f.heading(W.t("Кадри для програм"));
        if (!address.isEmpty()) {
            address(f, "http", Server.port(), "/stream.mjpg", R.drawable.ic_media, W.t("Потік MJPEG"));
            address(f, "http", Server.port(), "/frame.jpg", R.drawable.ic_image, W.t("Кадр JPEG"));
        }
        f.row(R.drawable.ic_fullscreen, W.t("Розмір кадру для мережі"), () -> Prefs.i("frameW", Render.REF_W) + "×" + Prefs.i("frameW", Render.REF_W) * 9 / 16, () -> {
            String[] names = {"960×540", "1280×720", "1920×1080"};
            int[] widths = {960, 1280, 1920};
            Ui.pick(a, W.t("Розмір кадру для мережі"), names, -1, i -> {
                Prefs.put("frameW", widths[i]);
                Stage.changed();
                fill();
            });
        });
        f.note(W.t("Потік MJPEG беруть VLC, OBS і відеомікшери."));
        noBg(f, Keying.FRAMES, W.t("Кадри й MJPEG без фону"), false);
        if (Keying.on(Keying.FRAMES)) f.note(W.t("Стосується й приймачів у режимі «Кадри й відео». Адреса з «?bg=1» (наприклад, /frame.jpg?bg=1) — завжди з фоном, «?bg=0» — завжди без.") + "\n\n" + keyNote());
    }

    private void broadcastPage(Form f) {
        f.heading(W.t("Прямий ефір"));
        f.toggle(R.drawable.ic_youtube, W.t("Вести ефір"), "rtmpOn", false, () -> {
            if (Prefs.b("rtmpOn", false) && (Prefs.s("rtmpUrl", "").isEmpty() || Prefs.s("rtmpKey", "").isEmpty() && !Prefs.s("rtmpUrl", "").matches(".*/[^/]{8,}$"))) {
                Prefs.put("rtmpOn", false);
                Ui.info(a, W.t("Ефір"), W.t("Спершу виберіть, куди вести ефір, і впишіть ключ потоку."));
                rebuild();
                return;
            }
            LiveStream.restart(a);
            SoundTap.sync();
            if (Prefs.b("rtmpOn", false)) SoundTap.outputTurnedOn(a);
            rebuild();
        });
        f.row(R.drawable.ic_info, W.t("Стан"), () -> {
            if (!Prefs.b("rtmpOn", false)) return W.t("вимкнено");
            LiveStream l = LiveStream.current();
            String st = l == null ? "" : l.rtmpState();
            return st.isEmpty() ? W.t("запускаю…") : st;
        }, () -> pages.refresh());
        f.row(R.drawable.ic_cast, W.t("Куди"), OutputsPanel::service, () -> {
            String[] names = new String[SERVICES.length + 1];
            for (int i = 0; i < SERVICES.length; i++) names[i] = SERVICES[i][0];
            names[SERVICES.length] = W.t("Свій сервер (адреса rtmp:// чи rtmps://)…");
            Ui.pick(a, W.t("Куди вести ефір"), names, -1, i -> {
                if (i < SERVICES.length) {
                    Prefs.put("rtmpUrl", SERVICES[i][1]);
                    restartBroadcast();
                } else {
                    Ui.prompt(a, W.t("Адреса сервера: rtmp://сервер/програма"), Prefs.s("rtmpUrl", ""), false, v -> {
                        Prefs.put("rtmpUrl", v.trim());
                        restartBroadcast();
                    });
                }
            });
        });
        f.row(R.drawable.ic_edit, W.t("Ключ потоку"), () -> Prefs.s("rtmpKey", "").isEmpty() ? W.t("не вписано") : "••••••" + tail(Prefs.s("rtmpKey", "")), () ->
            Ui.prompt(a, W.t("Ключ потоку (у YouTube Studio: «Почати трансляцію» → «Ключ трансляції»)"), Prefs.s("rtmpKey", ""), false, v -> {
                Prefs.put("rtmpKey", v.trim());
                restartBroadcast();
            }));
        f.note(W.t("Ефір іде просто з телефона, без комп'ютера: те саме, що бачить зал (слайди з ефектами, відео, YouTube, титри), і звук «Слова». Ключ потоку бере сервіс: YouTube Studio → «Трансляція»; Facebook → «Відео в ефірі» → «Програма для трансляції». Ключ зберігається лише на цьому пристрої."));

        f.heading(W.t("Якість ефіру"));
        f.row(R.drawable.ic_fullscreen, W.t("Розмір кадру"), () -> LiveStream.widthSetting() + "×" + LiveStream.widthSetting() * 9 / 16, () -> pickLiveSize());
        f.row(R.drawable.ic_download, W.t("Найбільша швидкість потоку"), () -> W.f("%d кбіт/с", LiveStream.kbpsSetting()), this::pickKbps);
        f.note(W.t("YouTube радить для 720p 1500–4000 кбіт/с, для 1080p — 3000–6000. Швидкість має бути меншою за вихідний інтернет церкви хоча б удвічі. На слайдах потік сам менший — нерухомий кадр важить мало. Ключовий кадр — раз на 2 с (так вимагають YouTube і Facebook)."));
        noBg(f, Keying.LIVE, W.t("Без фону"), false);
        if (Keying.on(Keying.LIVE)) f.note(W.t("Це те саме «Без фону», що й у потоку H.264 (RTSP, SRT, HLS, MPEG-TS) та приймачів «Потоком зали»: кодер на всіх один.") + "\n\n" + keyNote());
    }

    private static String tail(String key) { return key.length() <= 4 ? "" : key.substring(key.length() - 4); }

    private void restartBroadcast() {
        if (Prefs.b("rtmpOn", false)) LiveStream.restart(a);
        rebuild();
    }

    private void pickLiveSize() {
        String[] names = {"640×360", "960×540", "1280×720", "1920×1080"};
        int[] widths = {640, 960, 1280, 1920};
        Ui.pick(a, W.t("Розмір кадру"), names, -1, i -> {
            Prefs.put("liveW", widths[i]);
            LiveStream.restart(a);
            rebuild();
        });
    }

    private void pickKbps() {
        String[] names = {"300", "500", "800", "1000", "1500", "2500", "4000", "6000", "8000", "10000"};
        Ui.pick(a, W.t("Найбільша швидкість потоку, кбіт/с"), names, -1, i -> {
            Prefs.put("liveKbps", Integer.parseInt(names[i]));
            LiveStream.restart(a);
            rebuild();
        });
    }

    private void streamPage(Form f) {
        f.heading(W.t("Потік H.264: OBS, vMix, Wirecast, VLC"));
        f.toggle(R.drawable.ic_cast, W.t("Передавати потік H.264"), "live", false, () -> {
            LiveStream.apply(a);
            SoundTap.sync();
            if (Prefs.b("live", false)) SoundTap.outputTurnedOn(a);
            fill();
        });
        LiveStream live = LiveStream.current();
        String ip = Server.ip();
        // Wi-Fi телефона — потік на телевізор іде через нього; слабкий сигнал і 2,4 ГГц — головна причина зависань.
        f.row(R.drawable.ic_info, W.t("Wi-Fi цього телефона"), () -> {
            String w = NetInfo.wifi(a);
            return w.isEmpty() ? W.t("не підключено") : w + " · " + NetInfo.verdict(a);
        }, null);
        if (NetInfo.weak(a)) f.note(W.t("Слабкий Wi-Fi: потік на телевізор гальмуватиме. Підійдіть ближче до роутера, увімкніть 5 ГГц чи підключіть кабелем (USB-C → HDMI) або Miracast. «Слово» саме зменшує швидкість потоку, коли мережа не встигає."));
        if (live != null) {
            if (!Prefs.b("live", false) && LiveStream.forReceivers) f.note(W.t("Потік зараз увімкнено для бездротових приймачів («Потік зали»)."));
            f.row(R.drawable.ic_info, W.t("Стан"), OutputsPanel::streamState, () -> Who.show(a));
            if (!ip.isEmpty()) {
                address(f, "rtsp", Prefs.i("rtspPort", 8554), "/slovo", R.drawable.ic_link, "RTSP");
                if (!Prefs.b("srtCaller", false)) address(f, "srt", Prefs.i("srtPort", 9000), "", R.drawable.ic_link, "SRT");
                address(f, "http", Server.port(), "/live.ts", R.drawable.ic_link, "HTTP (MPEG-TS)");
                address(f, "http", Server.port(), "/live.m3u8", R.drawable.ic_link, "HLS");
            } else {
                f.note(W.t("Пристрій не в мережі. Підключіться до Wi-Fi зали — і тут з'являться адреси."));
            }
            f.row(R.drawable.ic_volume, W.t("Звук"), () -> {
                LiveStream l = LiveStream.current();
                return l == null ? "" : l.soundState();
            }, () -> {
                if (SoundTap.supported() && !SoundTap.running()) SoundTap.ask(a);
            });
            f.row(R.drawable.ic_text, W.t("Як підключити в програмі трансляції"), () -> "", this::howTo);
        }
        f.row(R.drawable.ic_fullscreen, W.t("Розмір кадру"), () -> LiveStream.widthSetting() + "×" + LiveStream.widthSetting() * 9 / 16, () -> {
            String[] names = {"640×360", "960×540", "1280×720", "1920×1080"};
            int[] widths = {640, 960, 1280, 1920};
            Ui.pick(a, W.t("Розмір кадру"), names, -1, i -> {
                Prefs.put("liveW", widths[i]);
                LiveStream.restart(a);
                fill();
            });
        });
        f.row(R.drawable.ic_download, W.t("Найбільша швидкість потоку"), () -> W.f("%d кбіт/с", LiveStream.kbpsSetting()), () -> {
            String[] names = {"300", "500", "800", "1000", "1500", "2500", "4000", "6000", "8000", "10000"};
            Ui.pick(a, W.t("Найбільша швидкість потоку, кбіт/с"), names, -1, i -> {
                Prefs.put("liveKbps", Integer.parseInt(names[i]));
                LiveStream.restart(a);
                fill();
            });
        });
        f.row(R.drawable.ic_timer, W.t("Кадрів на секунду"), () -> String.valueOf(LiveStream.fpsSetting()), () -> {
            String[] names = {"10", "15", "25", "30"};
            Ui.pick(a, W.t("Кадрів на секунду"), names, -1, i -> {
                Prefs.put("liveFps", Integer.parseInt(names[i]));
                LiveStream.restart(a);
                fill();
            });
        });
        f.row(R.drawable.ic_freeze, W.t("Ключовий кадр"), () -> W.f("раз на %d с", Prefs.i("liveGop", 2)), () -> {
            String[] names = {"1", "2", "4"};
            Ui.pick(a, W.t("Ключовий кадр, раз на … с"), names, -1, i -> {
                Prefs.put("liveGop", Integer.parseInt(names[i]));
                LiveStream.restart(a);
                fill();
            });
        });
        f.toggle(R.drawable.ic_check, W.t("Найширша сумісність (H.264 Baseline)"), "liveBaseline", false, () -> LiveStream.restart(a));
        f.toggle(R.drawable.ic_timer, W.t("Рівна швидкість потоку (менша затримка в приймачах)"), "liveCbr", true, () -> LiveStream.restart(a));
        noBg(f, Keying.LIVE, W.t("Без фону"), false);
        if (Keying.on(Keying.LIVE)) f.note(W.t("Стосується всіх, хто бере потік H.264: RTSP, SRT, HLS, HTTP, UDP, ефір RTMP і приймачі «Потоком зали» — кодер на всіх один. Коли в залі відео чи YouTube, у потоці — саме відео.") + "\n\n" + keyNote());
        // Справжній перемикач (раніше — рядок «лише TCP», який не було видно як вибір). Потік не перезапускаємо:
        // нове правило діє для наступних підключень, ті, хто вже дивиться, не відключаються.
        f.toggle(R.drawable.ic_cast, W.t("RTSP по UDP — менша затримка"), "rtspUdp", true, null);
        f.note(W.t("Увімкнено: приймач RTSP сам вибирає UDP (найменша затримка) чи TCP. Якщо брандмауер комп'ютера не пускає UDP (буває у Windows), VLC за 10 с, а OBS і vMix трохи згодом самі переходять на TCP. Вимкнено: лише TCP — надійніше крізь будь-яку мережу, але трохи більша затримка."));
        f.note(W.t("Потік найменший, коли на екрані слайди: нерухомий кадр кодер повторює крихітними кадрами — десятки кілобіт на секунду. Межу швидкості потік сягає лише на відео. Новий приймач одразу отримує ключовий кадр. Звук — те, що грає «Слово» (AAC 128 кбіт/с, з Android 10 і з дозволу); без дозволу доріжка звуку йде тишею."));

        f.heading(W.t("MPEG-TS по UDP (IPTV, VLC, декодери)"));
        f.toggle(R.drawable.ic_cast, W.t("Передавати MPEG-TS по UDP"), "udpOn", false, () -> {
            LiveStream.restart(a);
            SoundTap.sync();
            if (Prefs.b("udpOn", false)) SoundTap.outputTurnedOn(a);
            rebuild();
        });
        f.row(R.drawable.ic_edit, W.t("Адреса"), () -> Prefs.s("udpTarget", "239.255.0.1:5004"), () ->
            Ui.prompt(a, W.t("Адреса UDP: група 239.255.0.1:5004 (бачать усі) чи пристрій 192.168.1.50:5004"), Prefs.s("udpTarget", "239.255.0.1:5004"), false, v -> {
                Prefs.put("udpTarget", v.trim().isEmpty() ? "239.255.0.1:5004" : v.trim());
                if (Prefs.b("udpOn", false)) LiveStream.restart(a);
                rebuild();
            }));
        if (Prefs.b("udpOn", false)) f.row(R.drawable.ic_info, W.t("Стан"), () -> {
            LiveStream l = LiveStream.current();
            return l == null ? "" : l.udpState();
        }, () -> pages.refresh());
        f.note(W.t("Безперервний MPEG-TS без підтвердження прийому — як IPTV: VLC («udp://@239.255.0.1:5004»), ffplay, IPTV-приставки, апаратні декодери, vMix. Групова адреса (239.x.x.x) — потік бачать усі приймачі в мережі одразу; Wi-Fi роутер може групові пакети різати — тоді краще дріт або адреса одного пристрою."));

        f.heading(W.t("SRT (для Wi-Fi)"));
        if (!Srt.available()) {
            f.note(W.t("У цій збірці немає бібліотеки SRT. Лишаються RTSP і HTTP."));
        } else {
            f.row(R.drawable.ic_repeat, W.t("Хто підключається"), () -> Prefs.b("srtCaller", false) ? W.t("Слово — до приймача") : W.t("приймач — до Слова"), () ->
                Ui.pick(a, W.t("Хто підключається"), new String[] {W.t("Приймач підключається до Слова (OBS, vMix, Wirecast у режимі Caller)"),
                    W.t("Слово підключається до приймача (vMix «SRT Listener», OBS з mode=listener)")}, Prefs.b("srtCaller", false) ? 1 : 0, i -> {
                        Prefs.put("srtCaller", i == 1);
                        if (i == 1 && Prefs.s("srtTarget", "").isEmpty()) askTarget();
                        else {
                            LiveStream.restart(a);
                            fill();
                        }
                    }));
            if (Prefs.b("srtCaller", false)) {
                f.row(R.drawable.ic_edit, W.t("Адреса приймача"), () -> Prefs.s("srtTarget", "").isEmpty() ? W.t("не вписано") : Prefs.s("srtTarget", ""), this::askTarget);
            }
            f.row(R.drawable.ic_timer, W.t("Затримка SRT"), () -> W.f("%d мс", Prefs.i("srtLatency", 120)), () -> {
                String[] names = {"60", "120", "200", "400", "800"};
                Ui.pick(a, W.t("Затримка SRT, мс"), names, -1, i -> {
                    Prefs.put("srtLatency", Integer.parseInt(names[i]));
                    LiveStream.restart(a);
                    fill();
                });
            });
            if (live != null && live.srtClients() > 0) f.row(R.drawable.ic_info, W.t("Зв'язок SRT"), () -> {
                LiveStream l = LiveStream.current();
                return l == null ? "" : l.srtStats();
            }, () -> pages.refresh());
            f.note(W.t("Затримка SRT — скільки часу протокол має на те, щоб перепитати загублений пакет. 120 мс досить для доброго Wi-Fi; якщо картинка розсипається — 200–400 мс. Приймач бере більшу з двох затримок — свою чи нашу.") + "\n" + "libsrt " + Srt.version() + " · Haivision · MPL 2.0");
        }

    }

    private void ndiPage(Form f) {
        f.heading("NDI");
        if (!Ndi.available()) {
            f.note(Ndi.whyMissing() + " " + W.t("Зал у програму трансляції (OBS, vMix) можна завести потоком H.264, сторінкою зали або потоком MJPEG."));
        } else {
            f.toggle(R.drawable.ic_cast, W.t("Передавати зал у NDI"), "ndi", false, () -> {
                Ndi.apply(a);
                SoundTap.sync();
                if (Prefs.b("ndi", false)) SoundTap.outputTurnedOn(a);
                a.refreshButtons();
            });
            f.row(R.drawable.ic_info, W.t("Стан"), () -> !Ndi.problem.isEmpty() ? Ndi.problem : !Ndi.on() ? W.t("вимкнено")
                : (Ndi.connections > 0 ? W.f("дивляться: %d", Ndi.connections) : W.t("передає, ніхто не дивиться"))
                + (Ndi.gpuReady || Ndi.mainKeyed ? "" : "\n" + W.t("кадр малює процесор — YouTube у NDI не потрапить") + (Program.ndiProblem().isEmpty() ? "" : ": " + Program.ndiProblem())),
                () -> Who.show(a));
            f.row(R.drawable.ic_cast, W.t("Джерело в мережі"), () -> Names.device().toUpperCase(java.util.Locale.ROOT) + " (" + Prefs.s("ndiName", "Slovo") + ")", null);
            f.row(R.drawable.ic_effects, W.t("Звідки кадр"), () -> !Ndi.on() ? "" : Ndi.fast() ? W.t("відеокарта — з тлом, переходами й відео")
                : Ndi.mainKeyed && Ndi.alphaGpu ? W.t("відеокарта — без фону (прозоре тло), з переходами, відео й YouTube")
                : Ndi.mainKeyed ? W.t("процесор — без фону (прозоре тло), з переходами й відео, без YouTube")
                : W.t("процесор (відеокарта кадру не дала) — з тлом і переходами, без YouTube"), null);
            f.toggle(R.drawable.ic_hide, W.t("Основне джерело без фону (прозоре)"), Keying.NDI, false, () -> {
                Keying.apply(a, Keying.NDI);
                pages.refresh();
            });
            f.toggle(R.drawable.ic_volume, W.t("Звук у NDI"), "ndiSound", true, () -> {
                SoundTap.sync();
                if (Prefs.b("ndiSound", true)) SoundTap.outputTurnedOn(a);
            });
            f.row(R.drawable.ic_info, W.t("Звук програми"), () -> !Prefs.b("ndiSound", true) ? W.t("вимкнено") : SoundTap.state(), () -> {
                if (SoundTap.supported() && !SoundTap.running()) SoundTap.ask(a);
            });
            f.toggle(R.drawable.ic_download, W.t("Режим Wi-Fi: менший кадр, рівний потік"), "ndiWifi", false, () -> Ndi.restart(a));
            f.note(W.t("Повний NDI важкий для Wi-Fi. У цьому режимі кадр 640×360, 15 кадрів на секунду, без прозорості — як джерело «Слово Wi-Fi» у програмі для комп'ютера. Стиснений NDI HX потребує окремого NDI Advanced SDK і в цій збірці недоступний."));
            f.row(R.drawable.ic_edit, W.t("Назва джерела"), () -> Prefs.s("ndiName", "Slovo"), () ->
                Ui.prompt(a, W.t("Назва джерела NDI"), Prefs.s("ndiName", "Slovo"), false, name -> {
                    Prefs.put("ndiName", name.trim().isEmpty() ? "Slovo" : name.trim());
                    Ndi.restart(a);
                    pages.refresh();
                }));
            f.row(R.drawable.ic_fullscreen, W.t("Розмір кадру NDI"), () -> Prefs.i("ndiW", 1280) + "×" + Prefs.i("ndiW", 1280) * 9 / 16, () -> {
                String[] names = {"960×540", "1280×720", "1920×1080"};
                int[] widths = {960, 1280, 1920};
                Ui.pick(a, W.t("Розмір кадру NDI"), names, -1, i -> {
                    Prefs.put("ndiW", widths[i]);
                    Ndi.restart(a);
                    pages.refresh();
                });
            });
            f.row(R.drawable.ic_timer, W.t("Кадрів на секунду"), () -> String.valueOf(Prefs.i("ndiFps", 25)), () -> {
                String[] rates = {"5", "10", "15", "25", "30", "50", "60"};
                Ui.pick(a, W.t("Кадрів на секунду"), rates, java.util.Arrays.asList(rates).indexOf(String.valueOf(Prefs.i("ndiFps", 25))), i -> {
                    Prefs.put("ndiFps", Integer.parseInt(rates[i]));
                    Ndi.restart(a);
                    pages.refresh();
                });
            });
            f.toggle(R.drawable.ic_hide, W.t("Друге джерело: завжди без фону (для титрів поверх відео)"), "ndiKey", false, () -> Ndi.restart(a));
            if (Prefs.b("ndiKey", false)) {
                f.row(R.drawable.ic_cast, W.t("Друге джерело в мережі"), () -> Names.device().toUpperCase(java.util.Locale.ROOT) + " (" + Ndi.keyName() + ")"
                    + (Ndi.keyConnections > 0 ? " · " + W.f("дивляться: %d", Ndi.keyConnections) : ""), null);
            }
            f.note(W.t("У NDI йде те саме, що бачить зал: слайди з ефектами, відео, ролик YouTube, титри, указка й наближення, — кадр з відеокарти, без затримки. Звук — те, що грає «Слово» (з Android 10 і з дозволу). Основне джерело — з тлом і ефектами, а з «Без фону» — прозоре: текст слайдів, титри, картинки без тла, а коли в залі відео чи YouTube — саме відео. Друге джерело «… Key» (вмикається окремо) — завжди без фону: так можна мати в OBS чи vMix обидва — повне й прозоре. У режимі Wi-Fi прозорості немає. Приймач має бути в тій самій мережі.") + "\n\n"
                + W.t("NDI® — зареєстрована торгова марка Vizrt NDI AB. ndi.video") + (Ndi.version().isEmpty() ? "" : "\n" + Ndi.version()));
        }
    }

    /// Рядок з адресою: з ім'ям пристрою (slovo-android.local) і цифрова; дотик — скопіювати одну з двох.
    private void address(Form f, String scheme, int port, String path, int icon, String title) {
        String ip = Server.ip();
        String byIp = ip.isEmpty() ? "" : scheme + "://" + ip + ":" + port + path;
        String byName = Names.host().isEmpty() ? "" : scheme + "://" + Names.host() + ":" + port + path;
        f.row(icon, title, () -> byName.isEmpty() ? byIp : byName + "\n" + byIp, () -> {
            if (byName.isEmpty()) {
                copy(byIp);
                return;
            }
            Ui.menu(a, W.t("Скопіювати адресу"), new String[] {byName, byIp}, i -> copy(i == 0 ? byName : byIp));
        });
    }

    private void askTarget() {
        Ui.prompt(a, W.t("Адреса приймача SRT: 192.168.1.20:9000"), Prefs.s("srtTarget", ""), false, value -> {
            Prefs.put("srtTarget", value.trim());
            LiveStream.restart(a);
            fill();
        });
    }

    /// Як завести потік у поширені програми — коротко, з адресами цього пристрою.
    private void howTo() {
        String ip = Server.ip().isEmpty() ? "<IP>" : Server.ip();
        String rtsp = "rtsp://" + ip + ":" + Prefs.i("rtspPort", 8554) + "/slovo";
        String srt = "srt://" + ip + ":" + Prefs.i("srtPort", 9000);
        String http = "http://" + ip + ":" + Server.port() + "/live.ts";
        int latency = Prefs.i("srtLatency", 120);
        Ui.info(a, W.t("Як підключити"), W.t("OBS Studio") + "\n"
            + W.t("Джерело «Медіаджерело» → зняти «Локальний файл» → «Вхід»:") + "\n  " + srt + "?mode=caller&latency=" + latency * 1000 + "\n  "
            + W.t("або") + " " + rtsp + "\n"
            + W.t("«Мережева буферизація» — 0 МБ (найменша затримка).") + "\n\n"
            + "vMix\n" + W.t("Add Input → Stream / SRT → Type «SRT (Caller)»: Hostname") + " " + ip + ", Port " + Prefs.i("srtPort", 9000) + ", Latency " + latency + "\n"
            + W.t("або Type «RTSP» (TCP чи UDP):") + " " + rtsp + "\n\n"
            + "Wirecast\n" + W.t("«+» → «SRT» (режим Caller):") + " " + ip + ":" + Prefs.i("srtPort", 9000) + ", Latency " + latency + "\n"
            + W.t("або «Web Stream / IP-камера»:") + " " + rtsp + "\n\n"
            + "VLC\n" + W.t("Медіа → Відкрити мережевий потік:") + " " + srt + " " + W.t("або") + " " + rtsp + "\n\n"
            + "ffmpeg / ffplay\n" + "ffplay -fflags nobuffer -flags low_delay \"" + srt + "?latency=" + latency * 1000 + "\"\n\n"
            + W.t("Інше (Streamlabs, XSplit, реєстратори, апаратні декодери)") + "\n"
            + W.t("Шукайте джерело «RTSP / IP-камера», «SRT» або «MPEG-TS по HTTP»:") + " " + http + "\n\n"
            + W.t("Для найменшої затримки по Wi-Fi беріть SRT; RTSP по UDP — у дротовій або дуже добрій мережі. Пристрій і комп'ютер мають бути в одній мережі."));
    }

    private void copy(String text) {
        ClipboardManager cm = (ClipboardManager) a.getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("Slovo", text));
        Ui.toast(a, text.length() > 120 ? W.t("Скопійовано") : W.f("Скопійовано: %s", text));
    }

}
