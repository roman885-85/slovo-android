package ua.church.slovo.android;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Map;

/// Головне вікно оператора.
///
/// Угорі — передпоказ і живий екран зали, під ними кнопки показу, далі
/// вкладки. На широкому екрані (планшет, телевізор) вкладки ліворуч, а
/// передпоказ, зал і кнопки — стовпчиком праворуч.
///
/// Порядок роботи — як у «Слові»: дотик вибирає й показує в передпоказі,
/// «Показати» (або другий дотик до вибраного) виводить у зал; стрілки
/// гортають те, що в залі.
public final class MainActivity extends Activity implements Stage.Listener, Stage.FocusListener, Media.Listener, Server.Commands {

    static MainActivity self;

    final ArrayList<Panel> panels = new ArrayList<>();
    final Handler main = new Handler(Looper.getMainLooper());
    Panel active;
    /// Вкладка, з якої взято передпоказ, і вкладка, з якої взято те, що в залі.
    Panel source, liveSource;
    Slide preview;
    Displays displays;

    private PreviewView previewView;
    private FrameLayout content;
    private LinearLayout nav;
    private TextView showBtn, hideBtn, textChip, freezeChip, autoChip, liveTitle, previewTitle, livePill, statusPill, banner, updateBar;
    /// Запропонована нова версія (лишається й після перебудови екрана — зміни мови).
    private Updates.Release offeredUpdate;
    /// Згорнуті екрани: смужка з тим, що в залі й далі, — і кнопка розгорнути (завжди на виду).
    private TextView stripLive, stripNext;
    /// Підказка «звук у NDI/потік не дозволено — торкніться»: інакше людина не знає, чому звуку немає.
    private TextView soundHint;
    private View liveBorder, previewBorder, outputsBtn, settingsBtn;
    private TextView unzoomBtn;
    private LinearLayout monitorsBox;

    // Автопоказ і План
    boolean auto;
    int planIndex = -1;
    boolean planRunning;
    private final Runnable autoTick = this::autoStep;

    BiblePanel bible;
    SongsPanel songs;
    TextPanel text;
    ImagesPanel images;
    MediaPanel media;
    DeckPanel deck;
    CaptionsPanel captions;
    PlanPanel plan;
    OutputsPanel outputs;
    SettingsPanel settings;

    /// Масштаб інтерфейсу діє на все вікно разом із вікнами-запитаннями.
    @Override
    protected void attachBaseContext(Context base) {
        super.attachBaseContext(base);
        Configuration change = UiScale.override(base);
        if (change != null) applyOverrideConfiguration(change);
    }

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        self = this;
        Ui.init(this);
        if (Prefs.b("keepScreen", true)) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        applyOrientation();
        // Спершу «програма» — єдиний кадр зали на відеокарті; з неї беруть кадр усі виводи, і картка «Зал»
        // теж (тому — до побудови вікна: інакше картка малювала б зал удруге, процесором, і гортання гальмувало).
        Program.apply(this);
        makePanels();
        buildShell();
        Stage.add((Stage.Listener) this);
        Stage.add((Stage.FocusListener) this);
        Media.I.add(this);
        Server.commands = this;
        Names.start(this);
        displays = new Displays(this);
        displays.start();
        Outputs.start(this);
        Ndi.apply(this);
        LiveStream.apply(this);
        KeepService.start(this);
        firstRun();
        // Звук програми в потік і NDI — Android питає дозволу (раз за запуск).
        SoundTap.onChange = () -> {
            MainActivity a = self;
            if (a == null) return;
            a.refreshButtons();
            if (a.active == a.outputs || a.active == a.settings) a.active.shown();
        };
        main.postDelayed(() -> SoundTap.auto(this), 1500);
        if (Prefs.i("licenseAccepted", 0) < LicenseScreen.VERSION) LicenseScreen.show(this, true);
        handleIntent(getIntent());
    }

    @Override
    protected void onResume() {
        super.onResume();
        // Інше вікно (зал на весь екран) могло переналаштувати розміри інтерфейсу — повернути свої.
        Ui.init(this);
        main.removeCallbacks(pillTick);
        main.postDelayed(pillTick, 3000);
        main.removeCallbacks(updateTick);
        main.postDelayed(updateTick, 8000);
    }

    @Override
    protected void onPause() {
        super.onPause();
        main.removeCallbacks(pillTick);
        main.removeCallbacks(updateTick);
    }

    private void makePanels() {
        panels.clear();
        panels.add(bible = new BiblePanel(this));
        panels.add(songs = new SongsPanel(this));
        panels.add(text = new TextPanel(this));
        panels.add(images = new ImagesPanel(this));
        panels.add(media = new MediaPanel(this));
        panels.add(deck = new DeckPanel(this));
        panels.add(captions = new CaptionsPanel(this));
        panels.add(plan = new PlanPanel(this));
        panels.add(outputs = new OutputsPanel(this));
        panels.add(settings = new SettingsPanel(this));
        if (active == null) active = bible;
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        handleIntent(intent);
    }

    /// «Поділитися» посиланням з YouTube чи браузера — у список медіа.
    private void handleIntent(Intent intent) {
        if (intent == null) return;
        if (Intent.ACTION_SEND.equals(intent.getAction())) {
            String shared = intent.getStringExtra(Intent.EXTRA_TEXT);
            if (shared != null && !shared.trim().isEmpty()) {
                openTab(media);
                media.addLink(shared.trim());
            }
            intent.setAction(Intent.ACTION_MAIN);
        }
        // Для перевірок без дотиків: adb … --es tab songs
        String tab = intent.getStringExtra("tab");
        if (tab != null) {
            for (Panel p : panels) if (p.key().equals(tab)) openTab(p);
            intent.removeExtra("tab");
        }
        String probe = intent.getStringExtra("probe");
        if (probe != null) {
            intent.removeExtra("probe");
            Probe.run(this, probe, intent);
        }
    }

    /// Перший запуск (імпорт перекладу з пакета, тека Inbox) — один раз на процес: якщо вікно
    /// перестворилось посеред імпорту (змінили масштаб), другий імпорт поверх першого псував бібліотеку.
    private static boolean firstRunStarted;

    private void firstRun() {
        if (firstRunStarted) {
            ModulesScreen.autoCheck(this);
            return;
        }
        firstRunStarted = true;
        new Thread(() -> {
            String[] last = {""};
            Modules.firstRun(getApplicationContext(), note -> {
                last[0] = note;
                main.post(() -> {
                    if (self != null) self.status(note);
                });
            });
            android.util.Log.i("SlovoFirstRun", "готово; останнє: " + last[0] + "; перекладів " + App.library.modules(Library.BIBLE).size());
            main.post(() -> {
                // Помилку лишаємо на виду (рядок «…не прочитався: …»), звичайний хід — ховаємо.
                MainActivity a = self;
                if (a == null) return;
                if (!last[0].contains(":")) a.status("");
                a.bible.reload();
                a.songs.reload();
                ModulesScreen.autoCheck(a);
            });
        }, "slovo-first-run").start();
    }

    @Override
    protected void onDestroy() {
        Stage.remove((Stage.Listener) this);
        Stage.remove((Stage.FocusListener) this);
        Media.I.remove(this);
        if (Server.commands == this) Server.commands = null;
        main.removeCallbacks(autoTick);
        if (displays != null) displays.stop();
        if (isFinishing()) {
            captions.stop();
            Outputs.stop();
            Ndi.stop();
            LiveStream.shutdown();
            Media.I.stop();
            SoundTap.stop();
            Program.stop();
            Names.stop();
            KeepService.stop(this);
        }
        if (self == this) self = null;
        super.onDestroy();
    }

    @Override
    public void onConfigurationChanged(Configuration config) {
        super.onConfigurationChanged(config);
        Ui.init(this);
        // Вкладки будуються наново під новий розмір; їхній стан живе в полях, не у видах.
        for (Panel p : panels) p.forget();
        buildShell();
    }

    /// Положення екрана: за датчиком, лише вертикально або лише горизонтально.
    void applyOrientation() {
        int pick = Prefs.i("orientation", 0);
        setRequestedOrientation(pick == 1 ? android.content.pm.ActivityInfo.SCREEN_ORIENTATION_USER_PORTRAIT
            : pick == 2 ? android.content.pm.ActivityInfo.SCREEN_ORIENTATION_USER_LANDSCAPE
            : android.content.pm.ActivityInfo.SCREEN_ORIENTATION_USER);
    }

    // MARK: Розкладка

    /// Широка розкладка (планшет, телевізор, телефон лежачи): розділи ліворуч, зал праворуч.
    ///
    /// «Налаштування» → «Розкладка екрана»: **Авто** (планшет — коротша сторона від 600 dp, у будь-якому положенні;
    /// телефон лежачи — як і раніше, коли екран широкий), **Телефон** (завжди одна колонка) чи **Планшет**
    /// (завжди: розділи стовпчиком ліворуч; зал поруч зі списком, якщо ширини вистачає, інакше — над списком).
    ///
    /// Раніше «Планшет» діяв лише від 480 dp ширини — на телефоні стоячи (360 dp) перемикач нічого не міняв.
    private boolean wide() {
        android.util.DisplayMetrics m = getResources().getDisplayMetrics();
        float w = m.widthPixels / m.density, h = m.heightPixels / m.density;
        int mode = Prefs.i("layoutMode", 0);
        if (mode == 1) return false;
        if (mode == 2) return true;
        boolean tablet = getResources().getConfiguration().smallestScreenWidthDp >= 600 && w >= 600;
        return tablet || w >= 640 && w > h * 1.15f;
    }

    /// Зал (картки й кнопки показу) — праворуч від списку: стовпчик розділів, список і зал поруч уміщаються.
    /// Ні — зал стоїть над списком, як на телефоні (планшетна розкладка на вузькому екрані).
    private boolean beside() { return wide() && widthDp() >= 560; }

    /// Чи список має широке місце — вкладки питають, щоб ставити списки поруч.
    boolean isWide() { return beside(); }

    /// Чи зараз планшетна розкладка (стовпчик розділів ліворуч) — для підпису в налаштуваннях.
    boolean isTablet() { return wide(); }

    private float widthDp() {
        android.util.DisplayMetrics m = getResources().getDisplayMetrics();
        return m.widthPixels / m.density;
    }

    private float heightDp() {
        android.util.DisplayMetrics m = getResources().getDisplayMetrics();
        return m.heightPixels / m.density;
    }

    /// Скласти вікно наново: під поворот, розмір, масштаб і мову.
    void buildShell() {
        boolean wide = wide(), beside = beside();
        LinearLayout root = Ui.col(this);
        root.setBackgroundColor(Ui.BG);
        root.setFitsSystemWindows(true);
        content = new FrameLayout(this);
        nav = wide ? Ui.col(this) : Ui.row(this);
        nav.setBackgroundColor(0xFF10141B);
        LinearLayout stage = buildStage(beside);
        stageView = stage;

        root.addView(topBar(), Ui.lp(Ui.FILL, Ui.dp(wide ? 52 : 44), 0));
        banner = Ui.label(this, "", 13, Ui.TEXT);
        banner.setBackgroundColor(Ui.alpha(Ui.ACCENT, 0x40));
        banner.setPadding(Ui.dp(16), Ui.dp(6), Ui.dp(16), Ui.dp(6));
        banner.setVisibility(View.GONE);
        root.addView(banner, Ui.lp(Ui.FILL, Ui.WRAP, 0));
        // Нова версія на GitHub — смужка, що нічого не перекриває; дотик — що нового й «Оновити».
        updateBar = Ui.label(this, "", 13.5f, 0xFFFFFFFF);
        updateBar.setBackground(Ui.ripple(Ui.gradient(Ui.ACCENT, Ui.ACCENT2, 0), 0));
        updateBar.setPadding(Ui.dp(16), Ui.dp(8), Ui.dp(16), Ui.dp(8));
        updateBar.setClickable(true);
        updateBar.setVisibility(View.GONE);
        root.addView(updateBar, Ui.lp(Ui.FILL, Ui.WRAP, 0));
        showUpdate(offeredUpdate);
        soundHint = Ui.label(this, "", 12.5f, Ui.TEXT);
        soundHint.setMaxLines(1);
        soundHint.setEllipsize(android.text.TextUtils.TruncateAt.END);
        soundHint.setBackground(Ui.ripple(Ui.round(Ui.alpha(Ui.WARN, 0x40), 0), 0));
        soundHint.setPadding(Ui.dp(16), Ui.dp(5), Ui.dp(16), Ui.dp(5));
        soundHint.setClickable(true);
        soundHint.setFocusable(true);
        soundHint.setOnClickListener(v -> SoundTap.ask(this));
        soundHint.setVisibility(View.GONE);
        root.addView(soundHint, Ui.lp(Ui.FILL, Ui.WRAP, 0));
        if (wide) {
            LinearLayout body = Ui.row(this);
            android.widget.ScrollView rail = new android.widget.ScrollView(this);
            rail.setBackgroundColor(0xFF10141B);
            rail.setVerticalScrollBarEnabled(false);
            rail.addView(nav);
            body.addView(rail, Ui.lp(Ui.dp(beside ? 86 : 76), Ui.FILL, 0));
            if (beside) {
                body.addView(content, Ui.lp(0, Ui.FILL, 1.5f));
                stage.setBackgroundColor(0xFF0E1218);
                body.addView(stage, Ui.lp(0, Ui.FILL, 1f));
            } else {
                // Вузький екран у планшетній розкладці: зал над списком, розділи — стовпчиком ліворуч.
                LinearLayout column = Ui.col(this);
                column.addView(stage, Ui.lp(Ui.FILL, Ui.WRAP, 0));
                column.addView(content, Ui.lp(Ui.FILL, 0, 1));
                body.addView(column, Ui.lp(0, Ui.FILL, 1));
            }
            root.addView(body, Ui.lp(Ui.FILL, 0, 1));
        } else {
            root.addView(stage, Ui.lp(Ui.FILL, Ui.WRAP, 0));
            root.addView(content, Ui.lp(Ui.FILL, 0, 1));
            View edge = new View(this);
            edge.setBackgroundColor(Ui.LINE);
            root.addView(edge, Ui.lp(Ui.FILL, Ui.dp(1), 0));
            root.addView(nav, Ui.lp(Ui.FILL, Ui.dp(56), 0));
        }
        setContentView(root);
        fillNav();
        openTab(active);
        refreshButtons();
    }

    /// Верхня смуга: знак програми, стан виводів, «Виводи» й «Налаштування».
    private View topBar() {
        LinearLayout bar = Ui.row(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(Ui.dp(14), 0, Ui.dp(6), 0);
        android.widget.ImageView mark = Ui.image(this, R.drawable.ic_bible, 0xFFFFFFFF, 18);
        mark.setBackground(Ui.gradient(Ui.ACCENT, Ui.ACCENT2, 9));
        bar.addView(mark, Ui.lp(Ui.dp(30), Ui.dp(30), 0));
        TextView name = Ui.label(this, W.t("Слово"), 19, Ui.TEXT);
        name.setTypeface(Typeface.DEFAULT_BOLD);
        name.setPadding(Ui.dp(10), 0, Ui.dp(10), 0);
        bar.addView(name, Ui.lp(Ui.WRAP, Ui.WRAP, 0));
        // Стан виводів займає лише те, що лишилось: довгий («Екранів: 1 · Приймачів: 1», великий шрифт телефона)
        // скорочується «…», а не виштовхує «Виводи» й шестерню за край екрана.
        FrameLayout pillBox = new FrameLayout(this);
        bar.addView(pillBox, Ui.lp(0, Ui.FILL, 1));
        statusPill = Ui.label(this, "", 12.5f, Ui.DIM);
        statusPill.setTypeface(Ui.MEDIUM);
        statusPill.setMaxLines(1);
        statusPill.setEllipsize(android.text.TextUtils.TruncateAt.END);
        statusPill.setGravity(Gravity.CENTER_VERTICAL);
        statusPill.setPadding(Ui.dp(12), 0, Ui.dp(12), 0);
        statusPill.setClickable(true);
        statusPill.setFocusable(true);
        // Дотик — хто саме підключений (адреси, протоколи); налаштування — кнопкою внизу тієї сторінки.
        statusPill.setOnClickListener(v -> showWho());
        FrameLayout.LayoutParams pillLp = new FrameLayout.LayoutParams(Ui.WRAP, Ui.dp(32), Gravity.END | Gravity.CENTER_VERTICAL);
        pillLp.setMargins(Ui.dp(6), 0, Ui.dp(4), 0);
        pillBox.addView(statusPill, pillLp);
        // «Виводи» — кнопка з підписом, а не голий значок: власник не знав, що за нею — екран, куди йде показ
        // (кабель, бездротові екрани, браузер, потік, NDI). Шестерня — звична й без підпису.
        TextView out = Ui.label(this, "", 13.5f, Ui.TEXT);
        out.setTypeface(Ui.MEDIUM);
        out.setMaxLines(1);
        out.setGravity(Gravity.CENTER_VERTICAL);
        out.setPadding(Ui.dp(10), 0, Ui.dp(13), 0);
        out.setText(Ui.withIcon(this, R.drawable.ic_cast, Ui.TEXT, 20, W.t("Виводи")));
        out.setContentDescription(W.t("Виводи"));
        out.setClickable(true);
        out.setFocusable(true);
        out.setOnClickListener(v -> openTab(outputs));
        outputsBtn = out;
        settingsBtn = Ui.iconButton(this, R.drawable.ic_settings, 0x00000000, () -> openTab(settings));
        bar.addView(outputsBtn, Ui.lp(Ui.WRAP, Ui.dp(36), 0, 0, 0, 4, 0));
        bar.addView(settingsBtn, Ui.lp(Ui.dp(42), Ui.dp(42), 0));
        // На вузькому телефоні назва програми, стан і підписана кнопка «Виводи» разом не вміщаються — лишається знак.
        android.util.DisplayMetrics m = getResources().getDisplayMetrics();
        if (m.widthPixels / m.density < 420) name.setVisibility(View.GONE);
        return bar;
    }

    /// Блок показу: картки «Далі» (передпоказ) і «Зал», кнопки «Показати» й «Сховати», ряд плиток.
    ///
    /// Нічого не ховається за краєм: плитки стоять рівним рядом на всю ширину (без прокрутки),
    /// а згорнуті картки лишають смужку «Зал · Далі» з кнопкою «Екрани» — розгорнути назад.
    private LinearLayout buildStage(boolean wide) {
        LinearLayout stage = Ui.col(this);
        stage.setPadding(Ui.dp(10), Ui.dp(2), Ui.dp(10), Ui.dp(wide ? 8 : 4));
        boolean stack = wide && heightDp() >= 600;

        previewView = new PreviewView(this);
        previewView.set(preview);
        previewView.setOnClickListener(v -> show());
        // Монітор — копія кадру зали з відеокарти (той самий кадр, що бачать люди); без неї — свій зал.
        View monitor = Program.get() != null ? new Program.Copy(this) : new HallLayout(this, HallLayout.MONITOR);
        previewTitle = Ui.label(this, "", 11.5f, Ui.TEXT);
        liveTitle = Ui.label(this, "", 11.5f, Ui.TEXT);
        TextView nextPill = pill(W.t("Далі"), Ui.WARN);
        livePill = pill(W.t("Зал"), Ui.LIVE);
        View previewCard = monitorCard(previewView, nextPill, previewTitle, true, stack);
        View liveCard = monitorCard(monitor, livePill, liveTitle, false, stack);

        monitorsBox = stack ? Ui.col(this) : Ui.row(this);
        if (stack) {
            // Картки ділять висоту, що лишилась над кнопками, і тримають 16:9 — нічого не обрізається.
            monitorsBox.setGravity(Gravity.CENTER_HORIZONTAL);
            monitorsBox.addView(liveCard, Ui.lp(Ui.WRAP, 0, 1, 0, 4, 0, 4));
            monitorsBox.addView(previewCard, Ui.lp(Ui.WRAP, 0, 1, 0, 4, 0, 6));
        } else {
            monitorsBox.addView(previewCard, Ui.lp(0, Ui.WRAP, 1, 0, 4, 4, 6));
            monitorsBox.addView(liveCard, Ui.lp(0, Ui.WRAP, 1, 4, 4, 0, 6));
        }
        // Обидва варіанти в розкладці, видно один (applyFold): картки або смужка «Зал · Далі».
        stage.addView(monitorsBox, stack ? Ui.lp(Ui.FILL, 0, 1) : Ui.lp(Ui.FILL, Ui.WRAP, 0));
        strip = foldedStrip();
        stage.addView(strip, Ui.lp(Ui.FILL, Ui.WRAP, 0, 0, 4, 0, 8));
        stripSpacer = new View(this);
        if (stack) stage.addView(stripSpacer, Ui.lp(Ui.FILL, 0, 1));

        // Показати / Сховати і крок назад-уперед.
        LinearLayout actions = Ui.row(this);
        actions.setGravity(Gravity.CENTER_VERTICAL);
        int rowH = wide ? 54 : 46;   // на телефоні рядок «Показати» нижчий: головне місце — списку розділу
        // Вузький зал (планшетна розкладка на телефоні — поруч стовпчик розділів): стрілки вужчі, «Сховати» без значка,
        // інакше підпис стискався до «Схова…».
        boolean narrow = !wide && widthDp() - (wide() ? 76 : 0) < 360;
        int arrowW = wide ? 52 : narrow ? 40 : 46;
        actions.addView(Ui.iconButton(this, R.drawable.ic_left, Ui.CARD2, () -> stepLive(-1)), Ui.lp(Ui.dp(arrowW), Ui.dp(rowH), 0));
        showBtn = Ui.primary(this, R.drawable.ic_play, W.t("Показати"), this::show);
        showBtn.setAllCaps(true);
        showBtn.setLetterSpacing(0.04f);
        showBtn.setMaxLines(1);
        actions.addView(showBtn, Ui.lp(0, Ui.dp(rowH), 1.6f, 6, 0, 0, 0));
        hideBtn = Ui.button(this, narrow ? 0 : R.drawable.ic_close, W.t("Сховати"), Ui.CARD2, this::hideHall);
        hideBtn.setMaxLines(1);
        hideBtn.setPadding(Ui.dp(narrow ? 4 : 6), 0, Ui.dp(narrow ? 4 : 6), 0);
        actions.addView(hideBtn, Ui.lp(0, Ui.dp(rowH), 1f, 6, 0, 6, 0));
        actions.addView(Ui.iconButton(this, R.drawable.ic_right, Ui.CARD2, () -> stepLive(1)), Ui.lp(Ui.dp(arrowW), Ui.dp(rowH), 0));
        stage.addView(actions, Ui.lp(Ui.FILL, Ui.WRAP, 0, 0, 2, 0, wide ? 8 : 6));

        // Кнопки під «Показати» за умовчанням сховані: довга вузька кнопка «Меню» розсуває їх, а повторний дотик
        // (тепер вона зветься «Сховати меню») задвигає назад. Усередині — плитки рівними рядами, без прокрутки.
        menuBar = Ui.button(this, R.drawable.ic_down, W.t("Меню"), Ui.CARD, this::toggleTools);
        menuBar.setMinHeight(0);
        menuBar.setPadding(Ui.dp(12), 0, Ui.dp(12), 0);
        menuBar.setMaxLines(1);
        stage.addView(menuBar, Ui.lp(Ui.FILL, Ui.dp(wide ? 32 : 28), 0, 0, 0, 0, 0));
        toolsBox = Ui.col(this);
        // На планшеті місця вдосталь — плитки видно одразу (кнопкою «Сховати меню» їх можна прибрати); на телефоні — сховані.
        if (!toolsInit) {
            toolsOpen = Prefs.b("toolsOpen", wide);
            toolsInit = true;
        }
        textChip = Ui.tool(this, R.drawable.ic_hide, W.t("Без тексту"), () -> Stage.setNoText(!Stage.noText));
        freezeChip = Ui.tool(this, R.drawable.ic_freeze, W.t("Стоп-кадр"), () -> Stage.setFrozen(!Stage.frozen));
        autoChip = Ui.tool(this, R.drawable.ic_timer, W.t("Авто"), this::autoDialog);
        TextView addChip = Ui.tool(this, R.drawable.ic_plan_add, W.t("У План"), this::addToPlan);
        fold = Ui.tool(this, R.drawable.ic_up, W.t("Екрани"), this::toggleMonitors);
        // Вигляд слайдів і ефекти — під рукою, а не лише в налаштуваннях.
        TextView lookChip = Ui.tool(this, R.drawable.ic_palette, W.t("Вигляд"), () -> StyleEditor.quick(this, styleKind()));
        TextView fxChip = Ui.tool(this, R.drawable.ic_effects, W.t("Ефекти"), () -> StyleEditor.effects(this));
        View[] all = {textChip, freezeChip, autoChip, addChip, lookChip, fxChip, fold};
        // Один ряд, якщо стовпчик залу досить широкий (приблизно 60 dp на плитку); інакше — два (чотири й три).
        android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
        // `wide` тут — зал поруч зі списком; у планшетній розкладці на вузькому екрані зал над списком, поруч зі стовпчиком розділів.
        float stageDp = wide ? (dm.widthPixels / dm.density - 86) / 2.5f : dm.widthPixels / dm.density - (wide() ? 76 : 0);
        int perRow = stageDp >= 420 ? all.length : 4;
        for (int from = 0; from < all.length; from += perRow) {
            int end = Math.min(from + perRow, all.length);
            LinearLayout tools = Ui.row(this);
            for (int i = from; i < end; i++) {
                tools.addView(all[i], Ui.lp(0, Ui.dp(beside() ? 56 : 52), 1, i == from ? 0 : 3, 0, i == end - 1 ? 0 : 3, 0));
            }
            toolsBox.addView(tools, Ui.lp(Ui.FILL, Ui.WRAP, 0, 0, from == 0 ? 0 : 6, 0, 0));
        }
        stage.addView(toolsBox, Ui.lp(Ui.FILL, Ui.WRAP, 0, 0, 6, 0, 0));
        setTools(toolsOpen, false);
        applyFold();
        return stage;
    }

    /// Блок показу (картки, «Показати», «Меню»); на телефоні у «Виводах» і «Налаштуваннях» його немає — лише сама сторінка.
    private View stageView;
    private TextView menuBar;
    private LinearLayout toolsBox;
    private boolean toolsOpen;
    private boolean toolsInit;
    private final android.animation.ValueAnimator[] toolsAnim = new android.animation.ValueAnimator[1];
    private final android.animation.ValueAnimator[] monitorsAnim = new android.animation.ValueAnimator[1];

    private void toggleTools() {
        setTools(!toolsOpen, true);
        Prefs.put("toolsOpen", toolsOpen);   // вибір лишається; без нього — на планшеті відкрито, на телефоні сховано
    }

    /// Розсунути чи задвинути плитки «Без тексту», «Стоп-кадр», «Авто», «У План», «Вигляд», «Ефекти», «Екрани».
    private void setTools(boolean open, boolean animate) {
        toolsOpen = open;
        menuBar.setTag(open ? R.drawable.ic_up : R.drawable.ic_down);
        Ui.setText(menuBar, open ? W.t("Сховати меню") : W.t("Меню"));
        slide(toolsBox, open, animate, toolsAnim);
    }

    /// Плавно розсунути (`open`) чи задвинути блок: висота й прозорість змінюються за 220 мс; без анімації — одразу.
    /// Блок із вагою (розкладка планшета: картки ділять висоту) не анімується — там висоту веде сама розкладка.
    private void slide(View box, boolean open, boolean animate, android.animation.ValueAnimator[] holder) {
        if (holder[0] != null) holder[0].cancel();
        android.view.ViewGroup.LayoutParams lp = box.getLayoutParams();
        View parent = (View) box.getParent();
        int width = parent == null ? 0 : parent.getWidth() - parent.getPaddingLeft() - parent.getPaddingRight();
        boolean weighted = lp instanceof LinearLayout.LayoutParams && ((LinearLayout.LayoutParams) lp).weight > 0;
        if (!animate || width <= 0 || lp == null || weighted) {
            box.setVisibility(open ? View.VISIBLE : View.GONE);
            box.setAlpha(1f);
            if (lp != null && !weighted) lp.height = android.view.ViewGroup.LayoutParams.WRAP_CONTENT;
            return;
        }
        box.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        int full = box.getMeasuredHeight();
        int from = open ? 0 : box.getHeight();
        if (open) {
            lp.height = 0;
            box.setVisibility(View.VISIBLE);
        }
        android.animation.ValueAnimator a = android.animation.ValueAnimator.ofInt(from, open ? full : 0);
        holder[0] = a;
        a.setDuration(220);
        a.setInterpolator(new android.view.animation.DecelerateInterpolator());
        a.addUpdateListener(v -> {
            lp.height = (int) v.getAnimatedValue();
            box.setAlpha(full == 0 ? 1f : Math.max(0f, Math.min(1f, (float) lp.height / full)));
            box.setLayoutParams(lp);
        });
        boolean[] cancelled = {false};
        a.addListener(new android.animation.AnimatorListenerAdapter() {
            @Override
            public void onAnimationCancel(android.animation.Animator animation) { cancelled[0] = true; }

            @Override
            public void onAnimationEnd(android.animation.Animator animation) {
                if (cancelled[0]) return;
                lp.height = android.view.ViewGroup.LayoutParams.WRAP_CONTENT;
                box.setAlpha(1f);
                box.setVisibility(open ? View.VISIBLE : View.GONE);
                box.setLayoutParams(lp);
            }
        });
        a.start();
    }

    /// Якого роду слайди показує відкритий розділ — «Вигляд» відкривається одразу на ньому.
    private int styleKind() {
        return active == songs ? Style.SONG : active == text ? Style.TEXT : active == captions ? Style.CAPTION : Style.BIBLE;
    }

    /// Вигляд змінили — перемалювати передпоказ тим самим слайдом.
    void refreshPreview() {
        if (previewView != null) previewView.set(preview);
    }

    private View strip, stripSpacer;
    private TextView fold;
    /// Картки розгорнуто вручну на вкладці, де вони звичайно згорнуті (налаштування й виводи на телефоні).
    /// Вибір запам'ятовується (раніше скидався при кожній зміні вкладки, і картки в «Виводах» і «Налаштуваннях»
    /// щоразу зникали знову).
    private boolean openedHere() { return Prefs.b("monitorsHere", false); }

    /// Чи згорнуті картки зараз: за вибором людини, а на телефоні у «Виводах» і «Налаштуваннях» — завжди
    /// (там потрібне місце для довгих списків), поки їх не розгорнути кнопкою «Екрани».
    private boolean folded() {
        if (!Prefs.b("monitors", true)) return true;
        return !beside() && (active == outputs || active == settings) && !openedHere();
    }

    private void applyFold() { applyFold(false); }

    /// `animate` — після дотику до «Екрани»: картки плавно згортаються до смужки й розгортаються назад.
    private void applyFold(boolean animate) {
        if (monitorsBox == null || strip == null) return;
        boolean f = folded();
        fold.setTag(f ? R.drawable.ic_down : R.drawable.ic_up);
        Ui.toolState(fold, W.t("Екрани"), f, Ui.ACCENT);
        stripSpacer.setVisibility(f ? View.VISIBLE : View.GONE);
        strip.animate().cancel();
        if (animate) {
            if (f) {
                // Картки задвигаються, а смужка «Зал · Далі» з'являється на їхньому місці.
                strip.setAlpha(0f);
                strip.setVisibility(View.VISIBLE);
                strip.animate().alpha(1f).setDuration(220).start();
            } else {
                strip.animate().alpha(0f).setDuration(120).withEndAction(() -> {
                    strip.setVisibility(View.GONE);
                    strip.setAlpha(1f);
                }).start();
            }
            slide(monitorsBox, !f, true, monitorsAnim);
            return;
        }
        strip.setAlpha(1f);
        strip.setVisibility(f ? View.VISIBLE : View.GONE);
        slide(monitorsBox, !f, false, monitorsAnim);
    }

    /// Згорнути чи розгорнути картки «Далі» й «Зал» — коли на малому екрані потрібне місце для списку.
    private void toggleMonitors() {
        boolean f = folded();
        if (!beside() && (active == outputs || active == settings) && Prefs.b("monitors", true)) {
            Prefs.put("monitorsHere", f);   // тут картки згорнуті самі — розгортаємо; вибір лишається, поки його не змінять
        } else {
            Prefs.put("monitors", f);
        }
        applyFold(true);
        if (!folded()) previewView.post(() -> previewView.set(preview));
    }

    /// Смужка замість згорнутих карток: що в залі, що далі — і «Екрани ▾», щоб розгорнути.
    private View foldedStrip() {
        LinearLayout strip = Ui.row(this);
        strip.setGravity(Gravity.CENTER_VERTICAL);
        strip.setPadding(Ui.dp(10), Ui.dp(6), Ui.dp(6), Ui.dp(6));
        strip.setBackground(Ui.pressable(Ui.CARD, 12));
        strip.setClickable(true);
        strip.setFocusable(true);
        strip.setOnClickListener(v -> toggleMonitors());
        LinearLayout texts = Ui.col(this);
        stripLive = Ui.label(this, "", 12.5f, Ui.TEXT);
        stripLive.setMaxLines(1);
        stripLive.setEllipsize(android.text.TextUtils.TruncateAt.END);
        stripNext = Ui.label(this, "", 12, Ui.DIM);
        stripNext.setMaxLines(1);
        stripNext.setEllipsize(android.text.TextUtils.TruncateAt.END);
        texts.addView(stripLive);
        texts.addView(stripNext);
        strip.addView(texts, Ui.lp(0, Ui.WRAP, 1));
        TextView open = Ui.label(this, "", 12.5f, Ui.ACCENT);
        open.setText(Ui.withIcon(this, R.drawable.ic_down, Ui.ACCENT, 16, W.t("Екрани")));
        open.setPadding(Ui.dp(8), 0, Ui.dp(4), 0);
        strip.addView(open, Ui.lp(Ui.WRAP, Ui.WRAP, 0));
        return strip;
    }

    private TextView pill(String text, int color) {
        TextView t = Ui.label(this, text, 10.5f, 0xFFFFFFFF);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setAllCaps(true);
        t.setLetterSpacing(0.08f);
        t.setBackground(Ui.round(color, 9));
        t.setPadding(Ui.dp(8), Ui.dp(2), Ui.dp(8), Ui.dp(2));
        return t;
    }

    /// Картка-монітор 16:9: кольорова рамка, під нею — пігулка стану й назва слайда.
    /// Підпис стоїть під кадром, а не на ньому: титри внизу кадру мають бути видно цілком.
    private View monitorCard(View inner, TextView pill, TextView title, boolean isPreview, boolean stack) {
        FrameLayout border = new FrameLayout(this);
        border.setPadding(Ui.dp(2), Ui.dp(2), Ui.dp(2), Ui.dp(2));
        RatioFrame f = new RatioFrame(this);
        f.setBackground(Ui.round(0xFF000000, 11));
        f.setClipToOutline(true);
        f.addView(inner, Ui.fill());
        if (!isPreview) {
            // Картка «Зал» — ще й пульт указки та наближення: палець веде указку, щипок наближає.
            View pad = new View(this);
            pad.setOnTouchListener(new FocusTouch(this));
            f.addView(pad, Ui.fill());
            android.widget.ImageView full = Ui.iconButton(this, R.drawable.ic_fullscreen, 0x99000000, () -> startActivity(new Intent(this, HallActivity.class)));
            full.setImageDrawable(Ui.icon(this, R.drawable.ic_fullscreen, 0xFFFFFFFF, 18));
            full.setContentDescription(W.t("Зал на весь екран"));
            FrameLayout.LayoutParams fp = new FrameLayout.LayoutParams(Ui.dp(32), Ui.dp(32), Gravity.TOP | Gravity.END);
            fp.setMargins(0, Ui.dp(5), Ui.dp(5), 0);
            f.addView(full, fp);
            unzoomBtn = Ui.label(this, "", 11.5f, 0xFFFFFFFF);
            unzoomBtn.setTypeface(Ui.MEDIUM);
            unzoomBtn.setBackground(Ui.ripple(Ui.round(0xE0FF5A5F, 14), 14));
            unzoomBtn.setPadding(Ui.dp(10), Ui.dp(5), Ui.dp(10), Ui.dp(5));
            unzoomBtn.setOnClickListener(v -> Stage.resetFocus());
            unzoomBtn.setVisibility(Stage.zoom > 1.001f ? View.VISIBLE : View.GONE);
            FrameLayout.LayoutParams up = new FrameLayout.LayoutParams(Ui.WRAP, Ui.WRAP, Gravity.TOP | Gravity.START);
            up.setMargins(Ui.dp(6), Ui.dp(6), 0, 0);
            f.addView(unzoomBtn, up);
        }
        border.addView(f, new FrameLayout.LayoutParams(Ui.FILL, Ui.WRAP, Gravity.CENTER));
        // Підпис під карткою: пігулка стану й назва слайда.
        LinearLayout caption = Ui.row(this);
        caption.setGravity(Gravity.CENTER_VERTICAL);
        caption.setPadding(Ui.dp(2), Ui.dp(3), Ui.dp(2), 0);
        caption.addView(pill, Ui.lp(Ui.WRAP, Ui.WRAP, 0));
        title.setMaxLines(1);
        title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        title.setPadding(Ui.dp(7), 0, 0, 0);
        caption.addView(title, Ui.lp(0, Ui.WRAP, 1));
        LinearLayout card = Ui.col(this);
        card.setGravity(Gravity.CENTER_HORIZONTAL);
        card.addView(border, stack ? Ui.lp(Ui.WRAP, 0, 1) : Ui.lp(Ui.FILL, Ui.WRAP, 0));
        card.addView(caption, Ui.lp(Ui.FILL, Ui.WRAP, 0));
        if (isPreview) previewBorder = border; else liveBorder = border;
        return card;
    }

    /// Розділи: на телефоні — смуга внизу, на широкому екрані — стовпчик ліворуч.
    private void fillNav() {
        nav.removeAllViews();
        boolean rail = nav.getOrientation() == LinearLayout.VERTICAL;
        for (Panel p : panels) {
            boolean side = p == outputs || p == settings;
            if (side && !rail) continue;
            boolean on = p == active;
            LinearLayout item = Ui.col(this);
            item.setGravity(Gravity.CENTER);
            item.setClickable(true);
            item.setFocusable(true);
            item.setBackground(Ui.pressable(0x00000000, 14));
            android.widget.ImageView icon = Ui.image(this, p.icon(), on ? Ui.ACCENT : Ui.DIM, 22);
            icon.setBackground(on ? Ui.round(Ui.alpha(Ui.ACCENT, 0x2E), 15) : null);
            item.addView(icon, Ui.lp(Ui.dp(rail ? 56 : 46), Ui.dp(30), 0));
            TextView t = Ui.label(this, p.nav(), rail ? 11.5f : 10.5f, on ? Ui.TEXT : Ui.DIM);
            t.setTypeface(on ? Ui.MEDIUM : Typeface.DEFAULT);
            t.setMaxLines(1);
            t.setGravity(Gravity.CENTER);
            t.setPadding(0, Ui.dp(3), 0, 0);
            if (rail) {
                // Підпис у стовпчику — цілим словом: довгий («Налаштування», німецькі назви) — дрібніше, а не «Налаштуван».
                float room = Ui.dp(beside() ? 86 - 12 : 76 - 12), need = t.getPaint().measureText(p.nav());
                if (need > room) t.setTextSize(Math.max(7f, 11.5f * room / need));
            }
            item.addView(t, Ui.lp(Ui.FILL, Ui.WRAP, 0));
            item.setOnClickListener(v -> openTab(p));
            if (rail) nav.addView(item, Ui.lp(Ui.FILL, Ui.dp(66), 0, 4, side && p == outputs ? 14 : 2, 4, 2));
            else nav.addView(item, Ui.lp(0, Ui.FILL, 1, 1, 3, 1, 3));
        }
        if (outputsBtn != null) {
            // Кнопка «Виводи» — з плашкою завжди (видно, що це кнопка); відкрита — підсвічена.
            outputsBtn.setBackground(Ui.ripple(Ui.round(active == outputs ? Ui.alpha(Ui.ACCENT, 0x55) : Ui.alpha(Ui.ACCENT, 0x24), 18), 18));
            settingsBtn.setBackground(Ui.ripple(Ui.round(active == settings ? Ui.alpha(Ui.ACCENT, 0x38) : 0x00000000, 23), 23));
        }
    }

    /// Звідки прийшли у «Виводи» чи «Налаштування»: «Назад» повертає туди (з «Виводів», відкритих із налаштувань, —
    /// у той самий розділ налаштувань), а не питає «Закрити «Слово»?». Звичайна вкладка — шлях спочатку.
    private final java.util.ArrayDeque<Panel> cameFrom = new java.util.ArrayDeque<>();

    void openTab(Panel p) {
        if (p == null) return;
        if (p == outputs || p == settings) {
            if (active != null && active != p) {
                cameFrom.remove(p);
                cameFrom.push(active);
            }
        } else {
            cameFrom.clear();
        }
        showTab(p);
    }

    private void showTab(Panel p) {
        View focus = getCurrentFocus();
        if (focus instanceof EditText) Ui.hideKeyboard(focus);
        active = p;
        fillNav();
        View v = p.view();
        ViewGroup parent = (ViewGroup) v.getParent();
        if (parent != null) parent.removeView(v);
        content.removeAllViews();
        content.addView(v, Ui.fill());
        v.setAlpha(0f);
        v.animate().alpha(1f).setDuration(140).start();
        p.shown();
        // «Виводи» й «Налаштування» на телефоні — на весь екран: решта (картки, кнопки показу, меню) там не потрібна.
        if (stageView != null) stageView.setVisibility(!beside() && (p == outputs || p == settings) ? View.GONE : View.VISIBLE);
        applyFold();
        refreshButtons();
    }

    /// Мову змінили: усе будується наново тими самими даними.
    void relanguage() {
        W.init();
        for (Panel p : panels) p.forget();
        buildShell();
    }

    /// Смужка стану під верхньою смугою (хід імпорту, пошук, завантаження).
    void status(String note) {
        if (banner == null) return;
        banner.setText(note == null ? "" : note);
        banner.setVisibility(note == null || note.isEmpty() ? View.GONE : View.VISIBLE);
    }

    // MARK: Передпоказ і зал

    /// Вкладка змінила вибір. Перший дотик — у передпоказ; другий дотик до
    /// того самого (`again`) або режим «одним дотиком» — одразу в зал. Якщо
    /// ця вкладка вже в залі й увімкнено «зал іде за вибором» — теж у зал.
    void select(Panel p, boolean again) {
        source = p;
        preview = p.current();
        if (previewView != null) previewView.set(preview);
        refreshButtons();
        if (preview == null) return;
        if (again || Prefs.b("oneTap", false)) show();
    }

    /// Передпоказ → зал.
    void show() {
        // Титри поверх картинки й «Показати» на вкладці «План» (запуск Плану) показуються по-своєму;
        // рядок, який сам відкрив План, — звичайним показом.
        if (!planShowing && active != null && active.showOwn()) return;
        if (source == null || preview == null) {
            Panel p = active;
            Slide s = p == null ? null : p.current();
            if (s == null) {
                // Звук не має слайда: «Показати» просто запускає його під тим, що вже в залі.
                if (p != null) p.playWithoutSlide();
                return;
            }
            source = p;
            preview = s;
        }
        // Оператор показав не те, що зараз веде План: План віддає керування. Інакше в кінці пісні (чи вірша) стрілка
        // або автопоказ перескочили б на наступний рядок Плану — і в залі знову були б вірші, що йшли перед піснею.
        if (planRunning && !planShowing && !drivesPlan(source)) {
            stopPlan();
            Ui.toast(this, W.t("План зупинено: показ вручну"));
        }
        liveSource = source;
        // Свій ефект Плану діє, поки План веде показ; інакше — свій ефект вкладки (фото).
        int effect = planRunning ? Plan.current().effect : -1;
        Stage.effectOverride = effect >= 0 ? effect : source.effect();
        Slide s = preview;
        History.add(source, s);
        if (Stage.frozen) Stage.setFrozen(false);
        Stage.show(s);
        source.wentLive();
        restartAuto();
    }

    /// Рядок Плану, що йде в зал зараз (`openPlanItem`), — не ручний показ.
    private boolean planShowing;

    /// Чи вкладка показує саме той рядок, на якому стоїть План.
    private boolean drivesPlan(Panel p) {
        Plan pl = Plan.current();
        if (p == null || planIndex < 0 || planIndex >= pl.items.size()) return false;
        Plan.Item now = p.item(), cur = pl.items.get(planIndex);
        return now != null && now.kind.equals(cur.kind) && now.title.equals(cur.title);
    }

    /// «Сховати»: прибрати з зали те, що показано (вкладка титрів ховає титри й зупиняє мікрофон).
    void hideHall() {
        if (active != null && active.hide()) return;
        clearHall();
    }

    /// Очистити зал: слайд, відео чи звук; автопоказ і План зупиняються.
    void clearHall() {
        if (auto) setAuto(false);
        if (planRunning) stopPlan();
        if (Media.I.playing() || !Media.I.title.isEmpty()) Media.I.stop();
        if (Stage.frozen) Stage.setFrozen(false);
        liveSource = null;
        Stage.clear();
    }

    /// Стрілки й пульт: крок у тому, що в залі (нічого не в залі — у передпоказі).
    void stepLive(int delta) {
        Panel p = liveSource != null ? liveSource : source != null ? source : active;
        if (p == null) return;
        // Спершу крок усередині слайда (анімація презентації): клацання з'їдає його, а не веде на інший слайд.
        if (p == liveSource && p.stepInside(delta)) {
            restartAuto();
            return;
        }
        if (p.step(delta)) {
            source = p;
            preview = p.current();
            if (previewView != null) previewView.set(preview);
            if (p == liveSource && preview != null) {
                Stage.show(preview);
                p.wentLive();
                restartAuto();
            }
        } else if (planRunning && delta > 0) {
            planNext(1);
        } else if (planRunning && delta < 0) {
            planNext(-1);
        }
    }

    @Override
    public void onStage() {
        // Кадр анімації презентації (тридцять на секунду): кнопки й частота NDI від нього не міняються.
        if (Stage.live != null && Stage.live.frame) return;
        refreshButtons();
        Ndi.tune();
    }

    @Override
    public void onMedia() { refreshButtons(); }

    /// Наближення ввімкнено — на картці «Зал» з'являється кнопка повернення вихідного вигляду.
    private boolean captionShown;

    @Override
    public void onFocus(boolean zoomChanged) {
        if (Stage.captionOn != captionShown) {
            captionShown = Stage.captionOn;
            refreshButtons();
        }
        if (unzoomBtn == null || !zoomChanged) return;
        boolean on = Stage.zoom > 1.001f;
        unzoomBtn.setVisibility(on ? View.VISIBLE : View.GONE);
        if (on) unzoomBtn.setText(W.f("↺ Вихідний вигляд · ×%s", String.valueOf(Math.round(Stage.zoom * 10) / 10f)));
    }

    void refreshButtons() {
        if (textChip == null) return;
        Ui.toolState(textChip, W.t("Без тексту"), Stage.noText, Ui.WARN);
        Ui.toolState(freezeChip, W.t("Стоп-кадр"), Stage.frozen, Ui.ACCENT);
        Ui.toolState(autoChip, auto ? W.f("Авто %d с", autoSeconds()) : W.t("Авто"), auto, Ui.GREEN);
        boolean onAir = Stage.live != null && !Stage.black;
        liveBorder.setBackground(Ui.round(onAir ? Ui.LIVE : Ui.CARD3, 13));
        previewBorder.setBackground(Ui.round(preview != null ? Ui.WARN : Ui.CARD3, 13));
        livePill.setText(Stage.black ? W.t("Чорний екран") : Stage.frozen ? W.t("Стоп-кадр") : W.t("Зал"));
        livePill.setBackground(Ui.round(onAir ? Ui.LIVE : 0xFF4A5568, 9));
        String onStage = Stage.live == null ? W.t("нічого не показано") : Stage.live.label;
        if (Stage.captionOn) onStage = onStage + " · " + W.t("титри");
        liveTitle.setText(onStage);
        previewTitle.setText(preview == null ? W.t("виберіть, що показати") : preview.label);
        if (stripLive != null) {
            stripLive.setText(Ui.withIcon(this, R.drawable.ic_black, onAir ? Ui.LIVE : Ui.DIM, 14,
                (Stage.black ? W.t("Чорний екран") : W.t("Зал")) + ": " + onStage));
            stripNext.setText(W.t("Далі") + ": " + (preview == null ? "—" : preview.label));
        }
        if (images != null) images.refreshShow();
        // Звук у NDI чи потоці потрібен, а дозволу немає — сказати й дати кнопку.
        boolean noSound = SoundTap.supported() && SoundTap.wanted() && !SoundTap.running();
        soundHint.setVisibility(noSound ? View.VISIBLE : View.GONE);
        if (noSound) soundHint.setText(Ui.withIcon(this, R.drawable.ic_volume, Ui.WARN, 16,
            W.t("Немає звуку в NDI й потоці — торкніться, щоб дозволити.")));
        // Що зробить «Показати» / «Сховати» на цій вкладці.
        // «Сховати» на вкладці «Титри» ховає титри (і зупиняє мікрофон), на решті — очищає зал.
        hideBtn.setAlpha(Stage.live != null || Stage.captionOn || Media.I.playing() ? 1f : 0.55f);
        updatePill();
    }

    /// Раз на 3 с — «Приймачів: N» угорі (глядачі сторінки, HLS і кадрів приходять і йдуть без інших подій).
    private final Runnable pillTick = new Runnable() {
        @Override
        public void run() {
            if (statusPill != null) updatePill();
            main.postDelayed(this, 3000);
        }
    };

    private String pillText = "";

    /// Стан виводів у верхній смузі: скільки екранів і приймачів показують зал.
    private void updatePill() {
        int screens = 0, receivers = 0;
        if (displays != null) for (android.view.Display d : displays.list()) if (displays.showing(d)) screens++;
        // Глядачі зали: приймачі, NDI, потік, сторінка й кадри — ті самі, що в переліку «Хто підключений».
        receivers = Who.viewers(this);
        boolean out = screens + receivers > 0;
        String text = out ? (screens > 0 ? W.f("Екранів: %d", screens) : "") + (screens > 0 && receivers > 0 ? " · " : "")
            + (receivers > 0 ? W.f("Приймачів: %d", receivers) : "") : W.t("Лише цей екран");
        // Те саме, що вже написано, — не чіпати: кожне оновлення — перемальовування смужки (раз на 3 с — зайве).
        if (text.equals(pillText)) return;
        pillText = text;
        statusPill.setText(Ui.withIcon(this, R.drawable.ic_black, out ? Ui.GREEN : Ui.DIM, 15, text));
        statusPill.setTextColor(out ? Ui.GREEN : Ui.DIM);
        statusPill.setBackground(Ui.ripple(Ui.round(out ? Ui.alpha(Ui.GREEN, 0x26) : Ui.CARD2, 16), 16));
    }

    /// «Хто підключений» — з верхньої смужки, з «Виводів» і зі стенда.
    void showWho() { Who.show(this); }

    /// Смужка «Нова версія …» (`null` — сховати).
    void showUpdate(Updates.Release r) {
        offeredUpdate = r;
        if (updateBar == null) return;
        if (r == null) {
            updateBar.setVisibility(View.GONE);
            return;
        }
        updateBar.setText(Ui.withIcon(this, R.drawable.ic_download, 0xFFFFFFFF, 16, W.f("Нова версія «Слова» — %s. Торкніться, щоб оновити", r.version)));
        updateBar.setOnClickListener(v -> Updates.offer(this, r));
        updateBar.setVisibility(View.VISIBLE);
    }

    /// Оновлення: перевірити, якщо пора (раз на годину питаємо — чи не минули 3 години від минулої перевірки).
    private final Runnable updateTick = new Runnable() {
        @Override
        public void run() {
            Updates.tick(MainActivity.this);
            // yt-dlp для роликів YouTube: поставити (Python — один раз) і звірити з GitHub раз на добу, через Wi-Fi.
            YtDlp.tick(MainActivity.this);
            main.postDelayed(this, 3600_000L);
        }
    };

    // MARK: Автопоказ

    int autoSeconds() {
        if (planRunning) {
            Plan p = Plan.current();
            if (planIndex >= 0 && planIndex < p.items.size() && p.items.get(planIndex).seconds > 0) return p.items.get(planIndex).seconds;
            return p.seconds;
        }
        return Math.max(1, Prefs.i("autoSec", 8));
    }

    /// Вікно автопоказу: інтервал і повтор по колу.
    private void autoDialog() {
        String[] items = {
            auto ? W.t("Вимкнути автопоказ") : W.t("Увімкнути автопоказ"),
            W.f("Інтервал: %d с", Prefs.i("autoSec", 8)),
            Prefs.b("autoLoop", true) ? W.t("Після останнього: спочатку (по колу)") : W.t("Після останнього: зупинитись"),
        };
        Ui.menu(this, W.t("Автопоказ"), items, which -> {
            if (which == 0) {
                setAuto(!auto);
            } else if (which == 1) {
                String[] secs = {"3", "5", "8", "10", "15", "20", "30", "45", "60", "120"};
                Ui.pick(this, W.t("Інтервал, секунд"), secs, -1, i -> {
                    Prefs.put("autoSec", Integer.parseInt(secs[i]));
                    restartAuto();
                    refreshButtons();
                });
            } else {
                Prefs.put("autoLoop", !Prefs.b("autoLoop", true));
            }
        });
    }

    void setAuto(boolean on) {
        auto = on;
        restartAuto();
        refreshButtons();
    }

    void restartAuto() {
        main.removeCallbacks(autoTick);
        if (!auto || liveSource == null) return;
        if (liveSource.endsItself()) return;   // відео й звук ведуть далі самі, коли скінчаться
        main.postDelayed(autoTick, autoSeconds() * 1000L);
    }

    private void autoStep() {
        if (!auto || liveSource == null) return;
        Panel p = liveSource;
        if (p.stepInside(1)) {
            restartAuto();
            return;
        }
        boolean moved = p.step(1);
        if (!moved) {
            if (planRunning) {
                planNext(1);
                return;
            }
            if (Prefs.b("autoLoop", true)) moved = p.rewind();
        }
        if (moved) {
            source = p;
            preview = p.current();
            if (previewView != null) previewView.set(preview);
            if (preview != null) {
                Stage.show(preview);
                p.wentLive();
            }
            restartAuto();
        } else {
            setAuto(false);
        }
    }

    /// Доріжка (відео, звук, YouTube) скінчилась сама — що далі, вирішує План чи вкладка.
    void mediaEnded() {
        if (planRunning) {
            Plan p = Plan.current();
            if (p.repeat == Plan.REPEAT_ONE) {
                openPlanItem(planIndex, true);
                return;
            }
            if (p.auto || auto) planNext(1);
        }
    }

    // MARK: План

    private void addToPlan() {
        Panel p = source != null ? source : active;
        Plan.Item it = p == null ? null : p.item();
        if (it == null) {
            Ui.toast(this, W.t("Спершу виберіть, що додати до Плану"));
            return;
        }
        Plan pl = Plan.current();
        pl.items.add(it);
        pl.save();
        plan.refresh();
        Ui.toast(this, W.f("Додано до Плану: %s", it.title));
    }

    Panel panel(String key) {
        for (Panel p : panels) if (p.key().equals(key)) return p;
        return null;
    }

    /// Відкрити рядок Плану; `live` — одразу в зал.
    boolean openPlanItem(int index, boolean live) {
        Plan pl = Plan.current();
        if (index < 0 || index >= pl.items.size()) return false;
        Plan.Item it = pl.items.get(index);
        Panel p = panel(it.kind);
        planIndex = index;
        plan.refresh();
        if (p == null || !p.open(it)) {
            Ui.toast(this, W.f("Не вдалося відкрити: %s", it.title));
            return false;
        }
        source = p;
        preview = p.current();
        if (previewView != null) previewView.set(preview);
        if (live && preview != null) {
            planShowing = true;
            try {
                show();
            } finally {
                planShowing = false;
            }
        }
        return true;
    }

    /// Наступний (попередній) рядок Плану з урахуванням повтору.
    void planNext(int delta) {
        Plan pl = Plan.current();
        int n = pl.items.size();
        if (n == 0) return;
        int next = planIndex + delta;
        if (next >= n) {
            if (pl.repeat == Plan.REPEAT_ALL) next = 0;
            else {
                stopPlan();
                return;
            }
        }
        if (next < 0) next = pl.repeat == Plan.REPEAT_ALL ? n - 1 : 0;
        // Рядок, що не відкрився (файл зник), пропускаємо, але не ходимо колом вічно.
        for (int tries = 0; tries < n; tries++) {
            if (openPlanItem(next, true)) return;
            next += delta >= 0 ? 1 : -1;
            if (next >= n || next < 0) break;
        }
    }

    void startPlan(int from) {
        Plan pl = Plan.current();
        if (pl.items.isEmpty()) return;
        planRunning = true;
        auto = pl.auto;
        if (!openPlanItem(Math.max(0, Math.min(from, pl.items.size() - 1)), true)) planNext(1);
        refreshButtons();
        plan.refresh();
    }

    void stopPlan() {
        planRunning = false;
        if (Plan.current().auto) auto = false;
        main.removeCallbacks(autoTick);
        refreshButtons();
        plan.refresh();
    }

    // MARK: Клавіші (клікер для презентацій, клавіатура, пульт телевізора)

    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        if (e.getAction() == KeyEvent.ACTION_DOWN && handleKey(e.getKeyCode(), getCurrentFocus() instanceof EditText)) return true;
        if (e.getAction() == KeyEvent.ACTION_UP && isShowKey(e.getKeyCode(), getCurrentFocus() instanceof EditText)) return true;
        return super.dispatchKeyEvent(e);
    }

    private boolean isShowKey(int code, boolean typing) {
        switch (code) {
            case KeyEvent.KEYCODE_PAGE_DOWN:
            case KeyEvent.KEYCODE_PAGE_UP:
            case KeyEvent.KEYCODE_MEDIA_NEXT:
            case KeyEvent.KEYCODE_MEDIA_PREVIOUS:
            case KeyEvent.KEYCODE_F5:
            case KeyEvent.KEYCODE_F12:
                return true;
            case KeyEvent.KEYCODE_VOLUME_DOWN:
            case KeyEvent.KEYCODE_VOLUME_UP:
                // Клавіші гучності гортають слайди; поки грає відео чи звук — як завжди, міняють гучність.
                return Prefs.b("volumeKeys", true) && !Media.I.playing();
            case KeyEvent.KEYCODE_B:
            case KeyEvent.KEYCODE_PERIOD:
                return !typing;
            default:
                return false;
        }
    }

    /// Клавіші показу. Стрілки не чіпаємо: на телевізорі ними ходять по кнопках.
    boolean handleKey(int code, boolean typing) {
        if (!isShowKey(code, typing)) return false;
        switch (code) {
            case KeyEvent.KEYCODE_PAGE_DOWN:
            case KeyEvent.KEYCODE_MEDIA_NEXT:
            case KeyEvent.KEYCODE_VOLUME_DOWN:
                stepLive(1);
                break;
            case KeyEvent.KEYCODE_PAGE_UP:
            case KeyEvent.KEYCODE_MEDIA_PREVIOUS:
            case KeyEvent.KEYCODE_VOLUME_UP:
                stepLive(-1);
                break;
            case KeyEvent.KEYCODE_F5:
                show();
                break;
            default:
                // B й «.» на клікері — «сховати» (окремої кнопки «Чорний екран» більше немає).
                hideHall();
                break;
        }
        return true;
    }

    @Override
    public void onBackPressed() {
        if (active != null && active.back()) return;
        if (!cameFrom.isEmpty()) {
            showTab(cameFrom.pop());
            return;
        }
        Ui.confirm(this, W.t("Закрити «Слово»? Показ у залі припиниться."), this::finish);
    }

    // MARK: Пульт у браузері

    @Override
    public String run(String action, Map<String, String> query) {
        switch (action) {
            case "next": stepLive(1); break;
            case "prev": stepLive(-1); break;
            case "show": show(); break;
            case "black": hideHall(); break;   // старі сторінки пульта
            case "notext": Stage.setNoText(!Stage.noText); break;
            case "freeze": Stage.setFrozen(!Stage.frozen); break;
            case "clear": clearHall(); break;
            case "hide": hideHall(); break;
            case "clearcaption": captions.clearScreen(); break;
            case "plannext": if (planRunning) planNext(1); else startPlan(Math.max(0, planIndex + 1)); break;
            case "planprev": if (planRunning) planNext(-1); else startPlan(Math.max(0, planIndex - 1)); break;
            case "playpause": Media.I.toggle(); break;
            case "pointer":
                try {
                    Stage.setPointer(Float.parseFloat(query.get("x")), Float.parseFloat(query.get("y")));
                    if ("1".equals(query.get("up"))) Stage.releasePointer();
                } catch (Exception ignored) { }
                break;
            case "zoom":
                try {
                    float z = Float.parseFloat(query.get("z"));
                    if (z <= 1f) Stage.resetFocus();
                    else Stage.setZoom(z, Float.parseFloat(query.get("x")), Float.parseFloat(query.get("y")));
                } catch (Exception ignored) { }
                break;
            default: break;
        }
        String title = Stage.black ? W.t("Чорний екран") : Stage.live == null ? "" : Stage.live.label;
        return "{\"ok\":true,\"zoom\":" + Stage.zoom + ",\"title\":" + org.json.JSONObject.quote(title) + "}";
    }

    // MARK: Вибір файлів (вікно Android)

    interface Picked { void on(Intent data); }

    private final ArrayList<Picked> waiting = new ArrayList<>();

    /// Відкрити системне вікно вибору файлів. Дозвіл на файл лишається й після перезапуску.
    void pickFiles(String[] mimes, boolean many, Picked done) {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType(mimes.length == 1 ? mimes[0] : "*/*");
        if (mimes.length > 1) i.putExtra(Intent.EXTRA_MIME_TYPES, mimes);
        i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, many);
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        waiting.add(done);
        try {
            startActivityForResult(i, 100 + waiting.size() - 1);
        } catch (Exception e) {
            waiting.remove(done);
            Ui.toast(this, W.t("На пристрої немає програми для вибору файлів"));
        }
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == SoundTap.REQUEST) {
            SoundTap.answer(this, result, data);
            return;
        }
        int index = request - 100;
        if (index < 0 || index >= waiting.size()) return;
        Picked done = waiting.get(index);
        waiting.set(index, null);
        if (result == RESULT_OK && data != null && done != null) done.on(data);
    }

    /// Адреси вибраних файлів із закріпленим дозволом на читання.
    ArrayList<String> uris(Intent data) {
        ArrayList<String> out = new ArrayList<>();
        if (data.getClipData() != null) {
            for (int i = 0; i < data.getClipData().getItemCount(); i++) out.add(String.valueOf(data.getClipData().getItemAt(i).getUri()));
        } else if (data.getData() != null) {
            out.add(String.valueOf(data.getData()));
        }
        for (String u : out) {
            try {
                getContentResolver().takePersistableUriPermission(android.net.Uri.parse(u), Intent.FLAG_GRANT_READ_URI_PERMISSION);
            } catch (Exception ignored) { }
        }
        return out;
    }

    /// Назва файла за адресою сховища.
    String fileName(String uri) {
        if (uri.startsWith("/")) return new java.io.File(uri).getName();
        try (android.database.Cursor c = getContentResolver().query(android.net.Uri.parse(uri),
                new String[] {android.provider.OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst() && c.getString(0) != null) return c.getString(0);
        } catch (Exception ignored) { }
        String last = android.net.Uri.parse(uri).getLastPathSegment();
        return last == null ? uri : last;
    }

    // MARK: Дозволи

    private Runnable granted;

    void withPermission(String permission, Runnable then) {
        if (android.os.Build.VERSION.SDK_INT < 23 || checkSelfPermission(permission) == android.content.pm.PackageManager.PERMISSION_GRANTED) {
            then.run();
            return;
        }
        granted = then;
        requestPermissions(new String[] {permission}, 7);
    }

    @Override
    public void onRequestPermissionsResult(int request, String[] permissions, int[] results) {
        Runnable then = granted;
        granted = null;
        if (request == 7 && results.length > 0 && results[0] == android.content.pm.PackageManager.PERMISSION_GRANTED && then != null) then.run();
        else if (request == 7) Ui.toast(this, W.t("Без дозволу це не працюватиме. Дозвіл можна дати в налаштуваннях Android."));
    }

    // MARK: Дрібні види

    /// Рамка зі сталим відношенням сторін 16:9.
    static final class RatioFrame extends FrameLayout {
        RatioFrame(Context c) { super(c); }

        @Override
        protected void onMeasure(int widthSpec, int heightSpec) {
            int w = MeasureSpec.getSize(widthSpec), h = MeasureSpec.getSize(heightSpec);
            int hMode = MeasureSpec.getMode(heightSpec);
            // Висота не обмежена — беремо всю ширину; обмежена — вписуємо 16:9 у те, що дали.
            int fitW = hMode == MeasureSpec.UNSPECIFIED || h <= 0 ? w : Math.min(w, h * 16 / 9);
            super.onMeasure(MeasureSpec.makeMeasureSpec(fitW, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(fitW * 9 / 16, MeasureSpec.EXACTLY));
        }
    }

    /// Передпоказ: слайд, який піде в зал після «Показати».
    static final class PreviewView extends View {
        private Slide slide;
        private Bitmap frame;

        PreviewView(Context c) {
            super(c);
            setFocusable(true);
        }

        void set(Slide s) {
            slide = s;
            render();
        }

        @Override
        protected void onSizeChanged(int w, int h, int oldW, int oldH) { render(); }

        private void render() {
            int w = getWidth(), h = getHeight();
            if (w <= 0 || h <= 0) return;
            if (frame == null || frame.getWidth() != w || frame.getHeight() != h) {
                frame = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            }
            Render.draw(new Canvas(frame), w, h, slide, false);
            invalidate();
        }

        @Override
        protected void onDraw(Canvas c) {
            if (frame != null) c.drawBitmap(frame, 0, 0, null);
        }
    }
}
