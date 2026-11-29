package ua.church.slovo.android;

import android.view.View;
import android.view.WindowManager;

import java.io.File;

/// Вкладка «Налаштування» — розділами за родом налаштувань.
///
/// Перша сторінка — перелік розділів з поясненням, що в кожному, і пошук
/// над ним. Розділи: програма (мова, масштаб), слайди (шрифти, ефекти),
/// керування показом (дотик, клавіші, указка), екрани й приймачі, звук,
/// титри з мовлення, мережа й пульт, модулі, про програму.
final class SettingsPanel extends Panel {

    private Pages pages;

    SettingsPanel(MainActivity a) { super(a); }

    @Override
    String title() { return W.t("Налаштування"); }

    @Override
    String key() { return "settings"; }

    @Override
    int icon() { return R.drawable.ic_settings; }

    @Override
    View build() {
        pages = new Pages(a, true);
        if (!a.isWide()) pages.heading = title();
        // «Виводи» — окремий екран (кнопка «Виводи» вгорі), але шукають його й тут: першим рядком, щоб було видно,
        // куди він веде (власник не знав, де цей екран, і потрапляв туди лише випадково з рядка «Знайдені приймачі»).
        pages.addAction(R.drawable.ic_cast, W.t("Виводи"), () -> W.t("Куди йде показ: кабель, бездротові екрани, браузер, ефір, потік, NDI") + " · "
            + W.t("кнопка «Виводи» вгорі"), () -> a.openTab(a.outputs));
        // Найчастіше питане — адреса для браузера.
        pages.addAction(R.drawable.ic_link, W.t("Відкрити в браузері"), WebAccess::summary, () -> WebAccess.open(a));
        pages.add(R.drawable.ic_language, W.t("Програма"), () -> W.t("Мова, масштаб кнопок і написів, поворот екрана"), this::program);
        pages.add(R.drawable.ic_palette, W.t("Слайди, тло й ефекти"), () -> W.t("Шрифти, кольори й тло Біблії, пісень, тексту й титрів; тло порожнього екрана; ефекти переходу й закриття"), this::slides);
        pages.add(R.drawable.ic_play, W.t("Керування показом"), () -> W.t("Показ одним дотиком, клавіші гучності й клікер, указка й наближення"), this::control);
        pages.add(R.drawable.ic_cast, W.t("Екрани й приймачі"), () -> W.t("Роздільність зали, екран по кабелю, бездротові приймачі, відеокарта"), this::screens);
        pages.add(R.drawable.ic_volume, W.t("Звук"), () -> W.t("Плавний звук, звук у потоці й NDI"), this::sound);
        pages.add(R.drawable.ic_youtube, W.t("YouTube"), () -> W.t("Ролики через yt-dlp і його оновлення") + " · "
            + (YtDlp.enabled() ? YtDlp.status() : W.t("вимкнено")), this::youtube);
        YtDlp.listen(() -> { if (pages != null) pages.refresh(); });
        pages.add(R.drawable.ic_mic, W.t("Титри з мовлення"), () -> W.t("Поверх картинки чи на весь екран, коли стирати текст, чим розпізнавати"), this::captions);
        pages.add(R.drawable.ic_link, W.t("Мережа й пульт"), () -> W.t("Ім'я пристрою в мережі, код пульта"), this::network);
        pages.add(R.drawable.ic_extension, W.t("Модулі"), () -> W.t("Переклади Біблії, пісенники, фони; оновлення"), this::modules);
        pages.add(R.drawable.ic_info, W.t("Про програму"), () -> App.version(), this::about);
        return pages.view();
    }

    @Override
    void shown() {
        if (pages != null) pages.refresh();
    }

    @Override
    boolean back() { return pages != null && pages.back(); }

    /// Пошук у налаштуваннях (стенд).
    void find(String text) {
        view();
        pages.find(text);
    }

    /// Відкрити розділ одразу (наприклад, «Титри з мовлення» з вкладки титрів).
    void open(String title) {
        view();
        pages.show(title);
    }

    // MARK: Розділи

    private void program(Form f) {
        f.heading(W.t("Мова"));
        f.row(R.drawable.ic_language, W.t("Мова інтерфейсу"), () -> "auto".equals(Prefs.s("lang", "auto")) ? W.t("Як у пристрою") + " (" + W.NAMES[W.lang] + ")" : W.NAMES[W.lang], () -> {
            String[] names = new String[W.NAMES.length + 1];
            names[0] = W.t("Як у пристрою");
            System.arraycopy(W.NAMES, 0, names, 1, W.NAMES.length);
            int checked = "auto".equals(Prefs.s("lang", "auto")) ? 0 : W.lang + 1;
            Ui.pick(a, W.t("Мова інтерфейсу"), names, checked, i -> {
                Prefs.put("lang", i == 0 ? "auto" : W.CODES[i - 1]);
                a.relanguage();
            });
        });

        f.heading(W.t("Екран"));
        f.row(R.drawable.ic_fullscreen, W.t("Масштаб інтерфейсу"), () -> {
            int chosen = Prefs.i("uiScale", 0);
            String value = chosen == 0 ? W.t("Авто") + " · " + Math.round(UiScale.auto(a) * 100) + " %" : chosen + " %";
            return value + " (" + UiScale.dpi(a) + " dpi)";
        }, () -> {
            String[] names = new String[UiScale.CHOICES.length];
            int checked = 0;
            for (int i = 0; i < names.length; i++) {
                names[i] = UiScale.CHOICES[i] == 0 ? W.t("Авто") + " (" + Math.round(UiScale.auto(a) * 100) + " %)" : UiScale.CHOICES[i] + " %";
                if (UiScale.CHOICES[i] == Prefs.i("uiScale", 0)) checked = i;
            }
            Ui.pick(a, W.t("Масштаб інтерфейсу"), names, checked, i -> {
                Prefs.put("uiScale", UiScale.CHOICES[i]);
                a.recreate();
            });
        });
        f.row(R.drawable.ic_slides, W.t("Розкладка екрана"), () -> new String[] {W.t("Авто") + " · " + (a.isTablet() ? W.t("планшет") : W.t("телефон")), W.t("Телефон"), W.t("Планшет")}[Prefs.i("layoutMode", 0)], () ->
            Ui.pick(a, W.t("Розкладка екрана"), new String[] {W.t("Авто (за пристроєм)"), W.t("Телефон"), W.t("Планшет")}, Prefs.i("layoutMode", 0), i -> {
                Prefs.put("layoutMode", i);
                a.recreate();
            }));
        f.row(R.drawable.ic_repeat, W.t("Положення екрана"), () -> new String[] {W.t("Авто (за поворотом)"), W.t("Вертикально"), W.t("Горизонтально")}[Prefs.i("orientation", 0)], () ->
            Ui.pick(a, W.t("Положення екрана"), new String[] {W.t("Авто (за поворотом)"), W.t("Вертикально"), W.t("Горизонтально")}, Prefs.i("orientation", 0), i -> {
                Prefs.put("orientation", i);
                a.applyOrientation();
                pages.refresh();
            }));
        f.note(W.t("«Авто» підбирає розмір кнопок і написів під екран пристрою. Якщо все задрібне чи завелике — виберіть відсотки вручну: менше число вміщує більше, більше — робить усе крупнішим."));
        f.toggle(R.drawable.ic_freeze, W.t("Не гасити екран"), "keepScreen", true, () -> {
            if (Prefs.b("keepScreen", true)) a.getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            else a.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        });
    }

    private void slides(Form f) {
        f.heading(W.t("Вигляд слайдів"));
        String[] kinds = {W.t("Біблія"), W.t("Пісні"), W.t("Текст"), W.t("Субтитри")};
        for (int k = 0; k < Style.KINDS; k++) {
            int kind = k;
            f.row(R.drawable.ic_palette, kinds[k], () -> Math.round(Style.get(kind).size * 10) / 10f + " %", () -> StyleEditor.open(a, kind, kinds[kind], pages::refresh));
        }
        f.note(W.t("Шрифт, розмір, колір, тло, тінь і розміщення тексту — окремо для кожного роду слайдів."));

        f.heading(W.t("Тло (фон)"));
        String[] backgrounds = {W.t("Тло Біблії"), W.t("Тло пісень"), W.t("Тло тексту"), W.t("Тло субтитрів")};
        for (int k = 0; k < Style.KINDS; k++) {
            int kind = k;
            f.swatch(R.drawable.ic_image, backgrounds[k], () -> Style.get(kind),
                () -> StyleEditor.openBackground(a, kind, backgrounds[kind], pages::refresh));
            f.tag("фон картинка background");
        }
        f.swatch(R.drawable.ic_black, W.t("Тло порожнього екрана"), Style::blank,
            () -> StyleEditor.openBackground(a, StyleEditor.BLANK_SCREEN, W.t("Тло порожнього екрана"), pages::refresh));
        f.tag("фон логотип заставка пустой background logo");
        f.note(W.t("Тло — колір, перехід двох кольорів або картинка: своя з пристрою чи з модуля «Фони» (GitHub). Порожній екран — що бачить зал, коли нічого не показано, наприклад логотип церкви."));

        f.heading(W.t("Перехід між слайдами"));
        f.row(R.drawable.ic_effects, W.t("Ефект переходу"), () -> W.t(HallView.NAMES[Math.min(Prefs.i("effect", HallView.FADE), HallView.NAMES.length - 1)]), () -> StyleEditor.pickEffect(a, pages::refresh));
        f.row(R.drawable.ic_timer, W.t("Тривалість ефекту"), () -> Prefs.i("effectMs", HallView.DEFAULT_MS) + " " + W.t("мс"), () -> StyleEditor.pickMs(a, W.t("Тривалість ефекту, мс"), "effectMs", pages::refresh));
        f.row(R.drawable.ic_close, W.t("Ефект закриття"), StyleEditor::closeEffectName, () -> StyleEditor.pickCloseEffect(a, pages::refresh));
        f.row(R.drawable.ic_timer, W.t("Тривалість закриття"), () -> Prefs.i("effectCloseMs", HallView.DEFAULT_CLOSE_MS) + " " + W.t("мс"), () -> StyleEditor.pickMs(a, W.t("Тривалість закриття, мс"), "effectCloseMs", pages::refresh));
        f.note(W.t("Перехід — як один слайд змінює інший. Закриття — як зал порожніє після «Сховати». Ефекти не залежать від того, чи вимкнено анімації в самому телефоні. Свій ефект можна дати фото (у вкладці «Зображення») і кожному рядку Плану."));
    }

    private void control(Form f) {
        f.heading(W.t("Показ"));
        f.toggle(R.drawable.ic_play, W.t("Показувати одним дотиком"), "oneTap", false, null);
        f.note(W.t("Вимкнено: перший дотик — у передпоказ, другий або «Показати» — у зал. Увімкнено: дотик одразу показує в залі."));
        f.toggle(R.drawable.ic_volume, W.t("Гортати клавішами гучності"), "volumeKeys", true, null);
        f.note(W.t("Клавіші гучності телефона гортають слайди — зручно тримати пристрій у руці й не дивитись на екран. Поки грає відео чи звук, вони міняють гучність. Працюють також клікер для презентацій і клавіатура: PageDown / PageUp — далі й назад, F5 — показати, B — сховати."));

        f.heading(W.t("Указка й наближення"));
        f.row(R.drawable.ic_freeze, W.t("Розмір указки"), () -> new String[] {"", W.t("мала"), W.t("середня"), W.t("велика")}[Prefs.i("pointerSize", 2)], () ->
            Ui.pick(a, W.t("Розмір указки"), new String[] {W.t("мала"), W.t("середня"), W.t("велика")}, Prefs.i("pointerSize", 2) - 1, i -> {
                Prefs.put("pointerSize", i + 1);
                pages.refresh();
            }));
        f.row(R.drawable.ic_palette, W.t("Колір указки"), () -> {
            int c = Prefs.i("pointerColor", 0xFFFF3B30);
            return c == 0xFF34C759 ? W.t("зелений") : c == 0xFFFFD60A ? W.t("жовтий") : c == 0xFF0A84FF ? W.t("синій") : W.t("червоний");
        }, () -> {
            int[] colors = {0xFFFF3B30, 0xFF34C759, 0xFFFFD60A, 0xFF0A84FF};
            Ui.pick(a, W.t("Колір указки"), new String[] {W.t("червоний"), W.t("зелений"), W.t("жовтий"), W.t("синій")}, -1, i -> {
                Prefs.put("pointerColor", colors[i]);
                pages.refresh();
            });
        });
        f.row(R.drawable.ic_search, W.t("Наближення подвійним дотиком"), () -> "×" + Prefs.i("zoomStep", 250) / 100f, () -> {
            String[] names = {"×1.5", "×2", "×2.5", "×3", "×4"};
            int[] steps = {150, 200, 250, 300, 400};
            Ui.pick(a, W.t("Наближення подвійним дотиком"), names, -1, i -> {
                Prefs.put("zoomStep", steps[i]);
                pages.refresh();
            });
        });
        f.note(W.t("На картці «Зал» і в залі на весь екран: один палець — указка, щипок двома пальцями — наблизити чи віддалити, подвійний дотик — наблизити в це місце або повернути вихідний вигляд. На весь екран ще й короткий дотик праворуч — далі, ліворуч — назад. Те саме вміє пульт у браузері."));
    }

    private void screens(Form f) {
        f.heading(W.t("Кадр зали"));
        f.row(R.drawable.ic_fullscreen, W.t("Роздільність зали"), Program::hallName, () -> OutputsPanel.pickResolution(a, pages::refresh));
        f.tag("разрешение розмір resolution 1080 720 4K");
        f.note(W.t("Одна роздільність на все: екран по кабелю, NDI, потік H.264 і кадри для приймачів (мережею — не більше 1920×1080). «Авто» бере розмір підключеного екрана. Більша роздільність — чіткіша картинка, але важча для Wi-Fi й старих пристроїв."));

        f.heading(W.t("Екран по кабелю (HDMI, USB-C, DisplayPort)"));
        f.toggle(R.drawable.ic_black, W.t("Показувати зал на зовнішньому екрані"), "externalDisplay", true, () -> a.displays.sync());
        f.toggle(R.drawable.ic_info, W.t("Питати, коли підключено екран"), "externalAsk", true, null);
        f.row(R.drawable.ic_cast, W.t("Підключені екрани"), () -> {
            android.view.Display[] ds = a.displays.list();
            if (ds.length == 0) return W.t("немає");
            StringBuilder b = new StringBuilder();
            for (android.view.Display d : ds) {
                if (b.length() > 0) b.append("; ");
                b.append(Displays.describe(d)).append(a.displays.showing(d) ? " · " + W.t("зал") : "");
            }
            return b.toString();
        }, null);
        f.note(W.t("Кабель дає найкращу картинку без затримки. Підходять: USB-C з виводом відео (DisplayPort Alt Mode — більшість флагманів Samsung, Pixel 8 і новіші, багато планшетів; Samsung DeX), перехідник USB-C → HDMI, старі телефони з MHL, а також бездротовий екран (Miracast). Щойно Android бачить екран, «Слово» пропонує вивести на нього зал. Якщо екран не з'являється — пристрій не вміє виводити відео через свій роз'єм."));

        f.heading(W.t("Бездротові приймачі"));
        f.row(R.drawable.ic_cast, W.t("Що показують приймачі"), () -> OutputsPanel.modeName(), () -> OutputsPanel.pickMode(a, pages::refresh));
        f.toggle(R.drawable.ic_repeat, W.t("Знову підключатися до знайомих"), "receiversAuto", true, null);
        f.row(R.drawable.ic_right, W.t("Знайдені приймачі — відкрити у «Виводах»"), () -> Outputs.summary(), () -> a.outputs.openPage(OutputsPanel.wireless()));
        f.note(W.t("«Слово» само шукає в мережі Chromecast, телевізори з DLNA й AirPlay, а Android — бездротові екрани Miracast. Знайдене — у «Виводи» → «Бездротові екрани»."));

        f.heading(W.t("Відеокарта"));
        f.toggle(R.drawable.ic_effects, W.t("Єдиний кадр зали на відеокарті"), "gpuProgram", true, () ->
            Ui.info(a, W.t("Відеокарта"), W.t("Зміниться після перезапуску «Слова».")));
        f.row(R.drawable.ic_info, W.t("Стан"), () -> Program.get() != null ? W.f("працює · %s", Program.get().width() + "×" + Program.get().height())
            : Program.lastProblem.isEmpty() ? W.t("вимкнено") : Program.lastProblem, null);
        f.note(W.t("Зал малюється один раз, а екран по кабелю, монітор у вікні, зал на весь екран, NDI й потік H.264 беруть копію готового кадру з відеокарти — без затримок і з однаковою картинкою скрізь. Вимикайте, лише якщо на якомусь пристрої картинка виводів неправильна."));
    }

    private void sound(Form f) {
        f.heading(W.t("Відтворення"));
        f.toggle(R.drawable.ic_audio, W.t("Плавний початок і кінець звуку"), "mediaFade", true, null);
        f.note(W.t("Відео й аудіо починаються й зупиняються плавно, без різкого клацання в динаміках."));

        f.heading(W.t("Звук у потоці й NDI"));
        f.toggle(R.drawable.ic_audio, W.t("Звук у потоці H.264"), "liveSound", true, () -> {
            LiveStream.restart(a);
            SoundTap.sync();
        });
        f.toggle(R.drawable.ic_audio, W.t("Звук у NDI"), "ndiSound", true, SoundTap::sync);
        f.row(R.drawable.ic_volume, W.t("Звук програми"), () -> !SoundTap.supported() ? W.t("потрібен Android 10 або новіший")
            : SoundTap.running() ? W.t("береться") : !SoundTap.problem.isEmpty() ? SoundTap.problem : W.t("немає дозволу — торкніться"), () -> {
                if (SoundTap.supported() && !SoundTap.running()) SoundTap.ask(a);
            });
        f.note(W.t("У потік і NDI йде те, що грає «Слово»: відео, аудіо, YouTube. Мікрофон і звуки інших програм не потрапляють. Android дає звук програми лише з дозволу, який він називає «запис або трансляція екрана», — екран при цьому не записується; дозвіл питається після кожного запуску. Старі приймачі NDI 4 зі звуком від NDI 6 можуть не показати й картинки — тоді вимкніть «Звук у NDI»."));
    }

    /// Ролики YouTube: через yt-dlp (наш програвач — повна картинка скрізь) чи вбудованим програвачем.
    private void youtube(Form f) {
        f.heading(W.t("Відтворення роликів"));
        f.toggle(R.drawable.ic_youtube, W.t("Ролики YouTube — через yt-dlp"), "ytdlpOn", true, () -> {
            if (YtDlp.enabled()) YtDlp.checkNow();
        });
        f.note(W.t("Через yt-dlp ролик іде програвачем «Слова», як відео з файла: повна картинка в залі, на екрані по кабелю, у NDI, потоці й приймачах, без помилки «власник заборонив показ поза YouTube». Якщо yt-dlp не встиг (15 с), не дістав ролик або потік обірвався — ролик сам переходить на вбудований програвач YouTube з того самого місця. Чим грає ролик — видно під назвою у вкладці «Медіа»."));
        f.row(R.drawable.ic_info, W.t("Стан"), YtDlp::status, null);
        f.toggle(R.drawable.ic_refresh, W.t("Оновлювати yt-dlp самостійно"), "ytdlpAuto", true, null);
        f.row(R.drawable.ic_download, W.t("Перевірити й оновити зараз"), () -> "", () -> {
            YtDlp.checkNow();
            pages.refresh();
        });
        f.note(W.t("yt-dlp — вільна програма (github.com/yt-dlp/yt-dlp). «Слово» тримає свою копію й раз на добу через Wi-Fi звіряє її з останнім випуском: новіший завантажує, перевіряє суму SHA-256 і підміняє — YouTube міняється часто, і старий yt-dlp перестає діставати ролики. Для yt-dlp потрібен Python: «Слово» один раз завантажує офіційну збірку з python.org (≈ 25 МБ, через Wi-Fi). Працює на 64-бітних пристроях з Android 7 і новішим; на інших ролики грає вбудований програвач YouTube."));
    }

    private void captions(Form f) {
        f.heading(W.t("Як показувати"));
        f.toggle(R.drawable.ic_slides, W.t("Титри поверх картинки"), "captionOverlay", true, null);
        f.note(W.t("Увімкнено: сказане лягає смугою внизу поверх того, що в залі. Вимкнено: титри окремим слайдом на весь екран."));
        f.row(R.drawable.ic_timer, W.t("Стирати розпізнаний текст"), CaptionsPanel::clearName, () -> CaptionsPanel.pickClear(a, pages::refresh));
        f.note(W.t("Коли мовець замовк на вибраний час, розпізнаний текст стирається — із зали й з вікна програми, і наступна фраза починається з чистого. Стерти будь-коли — кнопка «Очистити» у вкладці «Титри»; сховати титри, не стираючи тексту, — «Сховати». Усе сказане за сеанс можна зберегти кнопкою «Зберегти», навіть стерте."));
        f.toggle(R.drawable.ic_next, W.t("Гортати заготовку за мовцем"), "speechFollow", true, null);

        f.heading(W.t("Розпізнавання"));
        f.row(R.drawable.ic_mic, W.t("Чим розпізнавати"), CaptionsPanel::engineName, () -> a.captions.openSettings());
    }

    private void network(Form f) {
        f.heading(W.t("Мережа"));
        f.row(R.drawable.ic_edit, W.t("Ім'я пристрою в мережі"), () -> Names.device()
            + (Names.host().isEmpty() ? "" : " · " + Names.host()), () ->
            Ui.prompt(a, W.t("Ім'я пристрою (латиниця, цифри, дефіс)"), Names.device(), false, v -> {
                Prefs.put("deviceName", v.trim().isEmpty() ? "slovo-android" : v.trim());
                Names.restart(a);
                pages.refresh();
                Ui.info(a, W.t("Ім'я пристрою"), W.f("Сторінки й потоки тепер за адресою %s. У NDI нове ім'я з'явиться після перезапуску «Слова».", Names.device() + ".local"));
            }));
        f.note(W.t("Під цим ім'ям пристрій видно в NDI («SLOVO-ANDROID (Slovo)»), а сторінки й потоки відкриваються за адресою slovo-android.local — без цифр. Два пристрої зі «Словом» в одній мережі — дайте їм різні імена."));

        f.heading(W.t("Пульт у браузері"));
        f.row(R.drawable.ic_edit, W.t("Код пульта"), () -> Prefs.s("remotePin", "").isEmpty() ? W.t("без коду") : "••••", () ->
            Ui.prompt(a, W.t("Код пульта (порожньо — без коду)"), Prefs.s("remotePin", ""), false, pin -> {
                Prefs.put("remotePin", pin.trim());
                pages.refresh();
            }));
        f.row(R.drawable.ic_link, W.t("Адреса пульта"), () -> Names.url("http", Server.port(), "/remote"), null);
        f.note(W.t("Відкрийте адресу пульта в браузері телефона чи планшета в тій самій мережі — і гортайте слайди звідти."));
    }

    private void modules(Form f) {
        f.heading(W.t("Модулі"));
        f.row(R.drawable.ic_extension, W.t("Переклади, пісенники, фони"), () -> App.library.modules(Library.BIBLE).size() + " + " + App.library.modules(Library.SONGS).size(),
            () -> ModulesScreen.open(a));
        f.toggle(R.drawable.ic_refresh, W.t("Перевіряти оновлення щодня"), "modulesCheck", true, null);
        f.toggle(R.drawable.ic_download, W.t("Оновлювати автоматично"), "modulesAuto", false, null);
        f.note(W.t("Модулі беруться з GitHub — з того самого каталогу ресурсів, що й у «Слова» для комп'ютера. Файли з пристрою теж підходять: zip «Цитати з Біблії», MyBible .SQLite3, пісенники .songbook і .vbm."));
        f.row(R.drawable.ic_folder, W.t("Тека для модулів з комп'ютера"), () -> "Inbox", () -> {
            File inbox = Modules.inbox(a);
            Ui.info(a, "Inbox", (inbox == null ? "—" : inbox.getPath()) + "\n\n"
                + W.t("Покладіть сюди файли модулів кабелем або файловим менеджером — під час наступного запуску програма забере їх сама."));
        });
    }

    private void about(Form f) {
        f.heading(W.t("Про програму"));
        f.row(R.drawable.ic_info, W.t("Версія"), App::version, null);
        // Оновлення — з відкритого сховища на GitHub (там і вихідний код).
        f.row(R.drawable.ic_download, W.t("Перевірити оновлення"), () -> Updates.state.isEmpty() ? "GitHub · " + Updates.REPO : Updates.state, () -> {
            Updates.check(a, true);
        });
        f.toggle(R.drawable.ic_refresh, W.t("Перевіряти оновлення самостійно"), "updateAuto", true, null);
        f.note(W.t("Програма питає GitHub про нову версію під час запуску (якщо від минулої перевірки минула година) і кожні 3 години, поки відкрита. Нова версія — смужка вгорі головного екрана; оновлюється лише тоді, коли ви натиснете «Оновити зараз», — Android спитає підтвердження, налаштування й модулі лишаються."));
        f.row(R.drawable.ic_link, W.t("Сторінка програми на GitHub"), () -> "github.com/" + Updates.REPO, () -> {
            try {
                a.startActivity(new android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse("https://github.com/" + Updates.REPO)));
            } catch (Exception e) {
                Ui.info(a, "GitHub", "https://github.com/" + Updates.REPO);
            }
        });
        f.row(R.drawable.ic_text, W.t("Ліцензійна угода"), () -> "", () -> LicenseScreen.show(a, false));
        f.row(R.drawable.ic_share, W.t("Надіслати звіт про стан"), () -> "", () -> Report.send(a));
        f.note(W.t("Коли щось працює не так, як треба, — надішліть звіт розробникові: у ньому видно, як саме працює програма на цьому телефоні (відеокарта, шлях NDI, затримка кодера, приймачі). Особистого в ньому немає."));
    }
}
