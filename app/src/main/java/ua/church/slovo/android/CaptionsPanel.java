package ua.church.slovo.android;

import android.Manifest;
import android.content.Intent;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONObject;

import java.io.File;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/// Розділ «Титри»: текст із мовлення — на екран.
///
/// Як показувати — вибирає оператор:
///  • «Поверх картинки» (звичайно) — титри лягають смугою внизу поверх того,
///    що вже в залі (вірш, фото, відео, презентація), і нічого не закривають;
///  • «На весь екран» — титри окремим слайдом, як раніше.
/// Кнопки: «Показати» вмикає мікрофон і титри; «Сховати» прибирає титри із
/// зали, але текст лишається й мікрофон слухає далі (можна показати знову);
/// «Стоп» зупиняє мікрофон; «Очистити» стирає розпізнаний текст — і в залі,
/// і в програмі.
///
///  • «Наживо» — мікрофон слухає, сказане одразу з'являється субтитрами в
///    залі; повний текст лишається в програмі, його можна зберегти.
///  • «За заготовкою» — проповідь чи переклад підготовлено заздалегідь; у
///    залі йде чистий текст заготовки, а розпізнавання лише стежить за
///    мовцем і само гортає фрази (гортати можна й стрілками).
///
/// Програма щоразу починає з «Наживо» (режим не запам'ятовується — лише текст заготовки).
/// У «За заготовкою» це видно написом у картці мікрофона, а що чує мікрофон — рядком «Чую: …»;
/// «Очистити» там спорожнює зал до того, як оператор сам покаже фразу.
///
/// «Очистити» ВИДАЛЯЄ весь розпізнаний текст — із зали, з вікна програми й з
/// пам'яті (нічого прихованого не лишається), і перезапускає розпізнавання:
/// рушій (особливо Whisper і Vosk) тримає в собі недоказану фразу, і без
/// перезапуску вона приходила за секунду-дві вже після «Очистити» — текст
/// «повертався». Усе, що старий рушій надішле після натиску, відкидається.
/// Те саме — само, коли мовець замовк на вибраний час («Стирати: через 10 с тиші»).
///
/// Мова (УКР / РУС / ENG / DEU) перемикається на льоту — для служінь двома
/// мовами. Рушій — системний, Whisper через інтернет або Vosk без інтернету.
final class CaptionsPanel extends Panel implements Speech.Sink {

    private Speech.Engine engine;
    private boolean listening;
    private String lang = Prefs.s("speechLang", "uk");
    private int kind = Prefs.i("speechEngine", Speech.SYSTEM);
    /// «За заготовкою». Щоразу програма починає з «Наживо»: раніше режим запам'ятовувався, і після випадкового
    /// «У заготовку» в зал роками йшов старий текст, а сказане — ні (власник 26.11: «отображает только старый
    /// запомненный текст … а новый не выводится»). Заготовка (сам текст) зберігається, режим — лише до закриття.
    private boolean prepared;

    // Наживо
    private final StringBuilder transcript = new StringBuilder();
    private String partial = "";
    /// Хто зараз приймає текст від рушія. Після «Очистити» — новий; що надішле попередній, відкидається.
    private Speech.Sink live, stale;
    /// Звідки в залі починається текст (після нового запуску мікрофона старе в зал не повертається).
    private int shownFrom;
    /// Що вже було в недоказаній фразі, коли стирали: ці слова в залі не повертаються.
    private String clearedPartial = "";
    /// Заготовка: фразу стерто — до наступної фрази в залі порожньо.
    private boolean blankPhrase;
    /// Стерти сказане, коли мовець довго мовчить.
    /// Діє й після «Стоп»: текст лишається в залі, доки не мине вибраний час тиші (чи «Сховати», «Очистити»).
    private final Runnable clearBySilence = () -> {
        if (onScreen()) clearScreen();
    };

    // Заготовка
    private final ArrayList<String> phrases = new ArrayList<>();
    private final ArrayList<String[]> phraseWords = new ArrayList<>();
    private int at;
    private int heardWords, holdUntil;

    private TextView engineBtn, micBtn, hideBtn, stopBtn, clearBtn, clearTimeBtn, stateLabel, liveText, modeLive, modePrepared, modeNote, heardLabel;
    private final TextView[] langBtns = new TextView[5];
    private LevelBar level;
    private LinearLayout liveBox, preparedBox;
    private ScrollView liveScroll;
    private ListView phraseList;
    private TextView followChip, hallChip;

    private final Ui.Rows<String> rows = new Ui.Rows<String>() {
        @Override
        String title(String s) { return s; }

        @Override
        String badge(String s) { return String.valueOf(items.indexOf(s) + 1); }
    };

    CaptionsPanel(MainActivity a) {
        super(a);
        setPrepared(Prefs.s("speechText", ""));
    }

    @Override
    String title() { return W.t("Титри з мовлення"); }

    @Override
    String nav() { return W.t("Титри"); }

    @Override
    int icon() { return R.drawable.ic_mic; }

    @Override
    String key() { return "captions"; }

    @Override
    View build() {
        LinearLayout root = Ui.col(a);

        LinearLayout top = Ui.row(a);
        top.setPadding(Ui.dp(8), Ui.dp(2), Ui.dp(8), 0);
        engineBtn = Ui.button(a, R.drawable.ic_settings, "", Ui.CARD2, this::settings);
        engineBtn.setMaxLines(1);
        top.addView(engineBtn, Ui.lp(0, Ui.dp(46), 1, 3));
        root.addView(top);

        // Мова розпізнавання — перемикається на льоту.
        LinearLayout langs = Ui.row(a);
        langs.setPadding(Ui.dp(8), 0, Ui.dp(8), 0);
        for (int i = 0; i < 5; i++) {
            int index = i;
            String name = i < 4 ? Speech.LANG_NAMES[i] : W.t("Авто");
            langBtns[i] = Ui.button(a, name, Ui.CARD2, () -> setLanguage(index < 4 ? Speech.LANGS[index] : "auto"));
            langBtns[i].setTextSize(14);
            langBtns[i].setPadding(0, 0, 0, 0);
            langs.addView(langBtns[i], Ui.lp(0, Ui.dp(44), 1, 3));
        }
        root.addView(langs);

        // Мікрофон: велика кнопка, рівень і стан.
        LinearLayout micCard = Ui.card(a);
        micCard.setPadding(Ui.dp(10), Ui.dp(10), Ui.dp(10), Ui.dp(10));
        // «Показати» (мікрофон і титри), «Сховати» (титри із зали; текст і мікрофон лишаються), «Стоп» (мікрофон).
        LinearLayout pair = Ui.row(a);
        micBtn = Ui.primary(a, R.drawable.ic_mic, "", () -> {
            if (!showOwn()) a.show();
        });
        micBtn.setMaxLines(1);
        hideBtn = Ui.button(a, R.drawable.ic_hide, W.t("Сховати"), Ui.CARD2, this::hide);
        hideBtn.setMaxLines(1);
        hideBtn.setPadding(Ui.dp(4), 0, Ui.dp(4), 0);
        stopBtn = Ui.button(a, R.drawable.ic_stop, W.t("Стоп"), Ui.CARD2, this::stopAll);
        stopBtn.setMaxLines(1);
        stopBtn.setPadding(Ui.dp(4), 0, Ui.dp(4), 0);
        pair.addView(micBtn, Ui.lp(0, Ui.dp(54), 1.35f, 0, 0, 3, 0));
        pair.addView(hideBtn, Ui.lp(0, Ui.dp(54), 1, 3, 0, 3, 0));
        pair.addView(stopBtn, Ui.lp(0, Ui.dp(54), 0.85f, 3, 0, 0, 0));
        micCard.addView(pair, Ui.lp(Ui.FILL, Ui.WRAP, 0));
        // Стерти розпізнаний текст: зараз (кнопка) або сам після паузи (вибір часу).
        LinearLayout erase = Ui.row(a);
        clearBtn = Ui.button(a, R.drawable.ic_delete, W.t("Очистити"), Ui.CARD2, this::clearScreen);
        clearBtn.setMaxLines(1);
        clearTimeBtn = Ui.button(a, R.drawable.ic_timer, "", Ui.CARD2, () -> pickClear(a, this::labels));
        clearTimeBtn.setMaxLines(1);
        erase.addView(clearBtn, Ui.lp(0, Ui.dp(46), 1, 0, 8, 4, 0));
        erase.addView(clearTimeBtn, Ui.lp(0, Ui.dp(46), 1.3f, 4, 8, 0, 0));
        micCard.addView(erase, Ui.lp(Ui.FILL, Ui.WRAP, 0));
        level = new LevelBar(a);
        micCard.addView(level, Ui.lp(Ui.FILL, Ui.dp(6), 0, 2, 9, 2, 5));
        stateLabel = Ui.label(a, "", 13, Ui.DIM);
        stateLabel.setLineSpacing(Ui.dp(2), 1f);
        micCard.addView(stateLabel);
        LinearLayout chips = Ui.row(a);
        hallChip = Ui.chip(a, R.drawable.ic_slides, "", this::switchOverlay);
        followChip = Ui.chip(a, R.drawable.ic_next, "", () -> {
            Prefs.put("speechFollow", !Prefs.b("speechFollow", true));
            labels();
        });
        chips.addView(hallChip, Ui.lp(Ui.WRAP, Ui.dp(36), 0, 0, 8, 7, 0));
        chips.addView(followChip, Ui.lp(Ui.WRAP, Ui.dp(36), 0, 0, 8, 0, 0));
        micCard.addView(chips);
        // «За заготовкою» — у залі не сказане: щоб цього не можна було не помітити.
        modeNote = Ui.label(a, W.t("Режим «За заготовкою»: у залі — фрази заготовки, а не сказане; мікрофон лише гортає їх. Щоб у залі було сказане — «Наживо»."), 13, Ui.WARN);
        modeNote.setLineSpacing(Ui.dp(2), 1f);
        micCard.addView(modeNote, Ui.lp(Ui.FILL, Ui.WRAP, 0, 0, 8, 0, 0));
        root.addView(micCard, Ui.lp(Ui.FILL, Ui.WRAP, 0, 11, 4, 11, 4));

        LinearLayout modes = Ui.row(a);
        modes.setPadding(Ui.dp(8), 0, Ui.dp(8), 0);
        modeLive = Ui.button(a, W.t("Наживо"), Ui.CARD2, () -> setMode(false));
        modePrepared = Ui.button(a, W.t("За заготовкою"), Ui.CARD2, () -> setMode(true));
        modes.addView(modeLive, Ui.lp(0, Ui.dp(44), 1, 3));
        modes.addView(modePrepared, Ui.lp(0, Ui.dp(44), 1, 3));
        root.addView(modes);

        FrameLayout body = new FrameLayout(a);
        // Наживо: текст сказаного
        liveBox = Ui.col(a);
        liveScroll = new ScrollView(a);
        liveText = Ui.label(a, "", 16, Ui.TEXT);
        liveText.setLineSpacing(Ui.dp(4), 1f);
        liveText.setPadding(Ui.dp(18), Ui.dp(8), Ui.dp(18), Ui.dp(8));
        liveText.setTextIsSelectable(true);
        liveScroll.addView(liveText);
        LinearLayout liveTools = Ui.row(a);
        liveTools.setPadding(Ui.dp(8), 0, Ui.dp(8), Ui.dp(6));
        liveTools.addView(Ui.button(a, R.drawable.ic_share, W.t("Зберегти"), Ui.CARD2, this::share), Ui.lp(0, Ui.dp(44), 1, 3));
        liveTools.addView(Ui.button(a, R.drawable.ic_edit, W.t("У заготовку"), Ui.CARD2, () -> {
            setPrepared(transcript.toString());
            setMode(true);
        }), Ui.lp(0, Ui.dp(44), 1.2f, 3));

        liveBox.addView(liveScroll, Ui.lp(Ui.FILL, 0, 1));
        liveBox.addView(liveTools);
        // Заготовка: фрази списком
        preparedBox = Ui.col(a);
        phraseList = Ui.list(a, rows);
        phraseList.setOnItemClickListener((p, v, i, id) -> {
            boolean again = at == i;
            at = i;
            blankPhrase = false;
            rows.select(i);
            a.select(this, again);
        });
        // Що чує мікрофон (у зал не йде — лише видно, що розпізнавання працює).
        heardLabel = Ui.label(a, "", 13, Ui.DIM);
        heardLabel.setMaxLines(2);
        heardLabel.setEllipsize(android.text.TextUtils.TruncateAt.START);
        heardLabel.setPadding(Ui.dp(18), Ui.dp(4), Ui.dp(18), Ui.dp(4));
        preparedBox.addView(heardLabel);
        LinearLayout prepTools = Ui.row(a);
        prepTools.setPadding(Ui.dp(8), 0, Ui.dp(8), Ui.dp(6));
        prepTools.addView(Ui.button(a, R.drawable.ic_edit, W.t("Текст"), Ui.CARD2, this::editPrepared), Ui.lp(0, Ui.dp(44), 1, 3));
        prepTools.addView(Ui.button(a, R.drawable.ic_folder, W.t("З файла"), Ui.CARD2, this::preparedFromFile), Ui.lp(0, Ui.dp(44), 1, 3));
        prepTools.addView(Ui.button(a, R.drawable.ic_audio, W.t("Із запису"), Ui.CARD2, this::preparedFromAudio), Ui.lp(0, Ui.dp(44), 1.1f, 3));
        preparedBox.addView(phraseList, Ui.lp(Ui.FILL, 0, 1));
        preparedBox.addView(prepTools);
        body.addView(liveBox, Ui.fill());
        body.addView(preparedBox, Ui.fill());
        root.addView(body, Ui.lp(Ui.FILL, 0, 1));

        rows.set(phrases);
        rows.select(at);
        labels();
        showLive();
        return root;
    }

    private void labels() {
        if (engineBtn == null) return;
        String[] engines = {W.t("Розпізнає: система Android"), W.t("Розпізнає: Whisper (інтернет)"), W.t("Розпізнає: Vosk (без інтернету)")};
        Ui.setText(engineBtn, engines[kind]);
        for (int i = 0; i < 5; i++) {
            String code = i < 4 ? Speech.LANGS[i] : "auto";
            boolean on = code.equals(lang);
            langBtns[i].setBackground(Ui.ripple(on ? Ui.gradient(Ui.ACCENT, Ui.ACCENT2, 12) : Ui.round(Ui.CARD2, 12), 12));
            langBtns[i].setTextColor(on ? 0xFFFFFFFF : Ui.TEXT);
            // «Авто» вміє лише Whisper: решті рушіїв мову треба назвати.
            langBtns[i].setVisibility(i == 4 && kind != Speech.WHISPER ? View.GONE : View.VISIBLE);
        }
        boolean onAir = listening && (overlay() ? Stage.captionOn : a.liveSource == this);
        Ui.setText(micBtn, onAir ? W.t("Показується") : listening ? W.t("Показати титри") : W.t("Показати"));
        micBtn.setBackground(Ui.ripple(onAir ? Ui.round(Ui.LIVE, 16) : Ui.gradient(Ui.ACCENT, Ui.ACCENT2, 16), 16));
        stopBtn.setAlpha(listening ? 1f : 0.45f);
        hideBtn.setAlpha(onAir || Stage.captionOn || a.liveSource == this ? 1f : 0.45f);
        Ui.setText(clearTimeBtn, W.t("Стирати: ") + clearName());
        modeLive.setBackground(Ui.ripple(!prepared ? Ui.outlined(Ui.SELECT, Ui.ACCENT, 12) : Ui.round(Ui.CARD2, 12), 12));
        modePrepared.setBackground(Ui.ripple(prepared ? Ui.outlined(Ui.SELECT, Ui.ACCENT, 12) : Ui.round(Ui.CARD2, 12), 12));
        liveBox.setVisibility(prepared ? View.GONE : View.VISIBLE);
        preparedBox.setVisibility(prepared ? View.VISIBLE : View.GONE);
        Ui.chipState(hallChip, overlay() ? W.t("Поверх картинки") : W.t("На весь екран"), overlay(), Ui.ACCENT);
        Ui.chipState(followChip, W.t("Гортати за мовцем"), Prefs.b("speechFollow", true), Ui.GREEN);
        followChip.setVisibility(prepared ? View.VISIBLE : View.GONE);
        modeNote.setVisibility(prepared ? View.VISIBLE : View.GONE);
        heardLabel.setVisibility(prepared && listening ? View.VISIBLE : View.GONE);
        if (!listening && stateLabel.getText().length() == 0) {
            stateLabel.setText(prepared
                ? W.t("У залі — текст заготовки; мікрофон лише стежить за мовцем і гортає фрази.")
                : overlay()
                    ? W.t("«Показати» — сказане ляже титрами поверх того, що в залі. Мову можна перемикати, не зупиняючи мікрофона.")
                    : W.t("«Показати» — сказане з'явиться титрами на весь екран. Мову можна перемикати, не зупиняючи мікрофона."));
        }
    }

    // MARK: Мікрофон

    private void start() {
        if (lang.equals("auto") && kind != Speech.WHISPER) lang = "uk";
        engine = Speech.make(kind, a, newSink());
        listening = true;
        heardWords = 0;
        holdUntil = 0;
        // Новий початок — у залі лише те, що скажуть відтепер.
        shownFrom = transcript.length();
        clearedPartial = "";
        stateLabel.setTextColor(Ui.DIM);
        stateLabel.setText("");
        engine.start(lang);
        labels();
    }

    /// Титри поверх картинки (а не окремим слайдом).
    boolean overlay() { return Prefs.b("captionOverlay", true); }

    private void switchOverlay() {
        boolean wasShown = Stage.captionOn || a.liveSource == this;
        if (overlay()) Stage.showCaption(false);
        else if (a.liveSource == this) a.clearHall();
        Prefs.put("captionOverlay", !overlay());
        if (wasShown && listening) showOwn();
        labels();
    }

    /// «Показати»: увімкнути мікрофон (якщо ще ні) і вивести титри.
    @Override
    boolean showOwn() {
        if (!listening) {
            a.withPermission(Manifest.permission.RECORD_AUDIO, () -> {
                start();
                if (!showOwn()) a.show();
            });
            return true;
        }
        blankPhrase = false;
        if (overlay()) {
            Stage.setCaption(text());
            Stage.showCaption(true);
            labels();
            return true;
        }
        // На весь екран — звичайним слайдом через головне вікно.
        a.source = this;
        a.preview = current();
        labels();
        return false;
    }

    /// «Сховати»: прибрати титри із зали. Текст лишається, мікрофон слухає далі — «Показати» поверне титри.
    @Override
    boolean hide() {
        if (Stage.captionOn) Stage.showCaption(false);
        if (a.liveSource == this) a.clearHall();
        labels();
        a.refreshButtons();
        return true;
    }

    /// «Стоп»: зупинити мікрофон. Титри лишаються в залі — прибирають їх лише «Сховати», «Очистити» чи «Стирати:
    /// через … с тиші» (власник 26.11: «при нажатии стоп текст исчезает; текст должен исчезать только по кнопке
    /// сховати или очистить или по таймеру»). Недоказана фраза стає фразою й лишається на екрані.
    void stopAll() {
        stop();
        push();
        labels();
        a.refreshButtons();
    }

    void stop() {
        if (engine != null) engine.stop();
        engine = null;
        if (!listening) return;
        listening = false;
        if (!partial.isEmpty()) phrase(partial);
        if (level != null) level.set(0);
        if (stateLabel != null) {
            stateLabel.setText("");
            labels();
        }
    }

    /// Змінити мову на льоту: рушій перезапускається одразу з новою.
    private void setLanguage(String code) {
        lang = code;
        Prefs.put("speechLang", code);
        if (listening && engine != null) {
            engine.stop();
            engine = Speech.make(kind, a, newSink());
            engine.start(lang);
        }
        labels();
    }

    /// Новий приймач тексту від рушія; усі попередні після цього мовчать (їхній текст — уже стертий).
    private Speech.Sink newSink() {
        Speech.Sink[] self = new Speech.Sink[1];
        self[0] = new Speech.Sink() {
            @Override
            public void partial(String text) {
                if (live == self[0]) CaptionsPanel.this.partial(text);
            }

            @Override
            public void phrase(String text) {
                if (live == self[0]) CaptionsPanel.this.phrase(text);
            }

            @Override
            public void state(String note, boolean failed) {
                if (live == self[0]) CaptionsPanel.this.state(note, failed);
            }

            @Override
            public void level(float value) {
                if (live == self[0]) CaptionsPanel.this.level(value);
            }
        };
        stale = live;
        live = self[0];
        return self[0];
    }

    private void setMode(boolean toPrepared) {
        prepared = toPrepared;
        stateLabel.setText("");
        labels();
        a.select(this, false);
    }

    @Override
    public void partial(String text) {
        if (!listening) return;
        partial = text.equals("…") && !partial.isEmpty() ? partial : text;
        heardNow();
        if (prepared) {
            heard(partial);
            if (!text.equals("…")) follow(text, false);
            return;
        }
        showLive();
        push();
    }

    /// Заготовка: показати оператору, що чує мікрофон.
    private void heard(String text) {
        if (heardLabel == null) return;
        String t = text == null || text.equals("…") ? "" : text.trim();
        heardLabel.setText(t.isEmpty() ? W.t("Чую: …") : W.t("Чую: ") + t);
    }

    @Override
    public void phrase(String text) {
        partial = "";
        if (text == null || text.trim().isEmpty()) return;
        heardNow();
        if (prepared) {
            heard(text);
            follow(text, true);
            return;
        }
        String said = text.trim();
        if (!clearedPartial.isEmpty()) {
            // Фразу почали до «Очистити» — лишається тільки її продовження.
            int skip = commonWords(clearedPartial, said);
            said = said.substring(skip).trim();
            clearedPartial = "";
        }
        if (!said.isEmpty()) {
            if (transcript.length() > 0) transcript.append(' ');
            transcript.append(said);
        }
        showLive();
        push();
    }

    // MARK: Стерти сказане з екрана

    /// Мовець говорить — відкласти «стерти після паузи».
    private void heardNow() {
        a.main.removeCallbacks(clearBySilence);
        int seconds = Prefs.i("captionClearSec", 0);
        if (seconds > 0) a.main.postDelayed(clearBySilence, seconds * 1000L);
    }

    /// Чи є зараз у залі сказане (щоб не стирати порожнє).
    private boolean onScreen() {
        if (prepared) return !blankPhrase && !phrases.isEmpty();
        return !hallText().trim().isEmpty();
    }

    /// «Очистити»: видалити весь розпізнаний текст (із зали, з вікна, з пам'яті) і почати з чистого.
    void clearScreen() {
        a.main.removeCallbacks(clearBySilence);
        if (prepared) {
            blankPhrase = true;
        } else {
            transcript.setLength(0);
            partial = "";
            clearedPartial = "";
            shownFrom = 0;
            // Рушій ще тримає недоказану фразу — перезапуск, щоб сказане до натиску вже не повернулось.
            Speech.Sink sink = newSink();
            if (listening && engine != null) {
                engine.stop();
                engine = Speech.make(kind, a, sink);
                engine.start(lang);
            }
            showLive();
        }
        push();
        if (a.liveSource == this && !overlay()) a.refreshButtons();
    }

    /// Скільки перших символів `phrase` — ті самі слова, що вже були в `before` (порівнюємо цілими словами).
    private static int commonWords(String before, String phrase) {
        String[] was = before.trim().split("\\s+"), now = phrase.split("\\s+");
        int words = 0;
        while (words < was.length && words < now.length && Library.fold(was[words]).equals(Library.fold(now[words]))) words++;
        if (words == 0) return 0;
        int at = 0;
        for (int w = 0; w < words; w++) {
            at = phrase.indexOf(now[w], at) + now[w].length();
        }
        while (at < phrase.length() && phrase.charAt(at) == ' ') at++;
        return at;
    }

    /// Що зараз має бути в залі в режимі «Наживо»: сказане після останнього стирання.
    private String hallText() {
        String said = transcript.length() > shownFrom ? transcript.substring(Math.min(shownFrom, transcript.length())).trim() : "";
        String now = partial.isEmpty() || partial.equals("…") ? "" : partial;
        if (!clearedPartial.isEmpty() && !now.isEmpty()) now = now.substring(Math.min(now.length(), commonWords(clearedPartial, now)));
        return (said + (now.isEmpty() ? "" : (said.isEmpty() ? "" : " ") + now)).trim();
    }

    /// Налаштування «Стирати сказане з екрана» словами.
    static String clearName() {
        int seconds = Prefs.i("captionClearSec", 0);
        return seconds <= 0 ? W.t("лише вручну") : W.f("через %d с тиші", seconds);
    }

    static void pickClear(android.content.Context c, Runnable done) {
        int[] values = {0, 3, 5, 8, 10, 15, 20, 30, 60};
        String[] names = new String[values.length];
        int checked = 0;
        for (int i = 0; i < values.length; i++) {
            names[i] = values[i] == 0 ? W.t("Лише вручну — кнопкою «Очистити»") : W.f("Через %d с тиші", values[i]);
            if (values[i] == Prefs.i("captionClearSec", 0)) checked = i;
        }
        Ui.pick(c, W.t("Стирати розпізнаний текст"), names, checked, i -> {
            Prefs.put("captionClearSec", values[i]);
            if (done != null) done.run();
        });
    }

    /// Рушій розпізнавання словами (для налаштувань).
    static String engineName() {
        String[] engines = {W.t("система Android"), W.t("Whisper (інтернет)"), W.t("Vosk (без інтернету)")};
        return engines[Math.max(0, Math.min(2, Prefs.i("speechEngine", Speech.SYSTEM)))];
    }

    /// Налаштування розпізнавання (з розділу налаштувань «Титри з мовлення»).
    void openSettings() { settings(); }

    /// Стенд: ніби мовець сказав фразу чи її початок (без мікрофона) — через того ж приймача, що й рушій.
    /// `stale` — ніби її надіслав рушій, що працював до «Очистити» (має бути відкинуто).
    void probeSay(String text, boolean partialOnly, boolean fromStale) {
        if (!listening) {
            listening = true;
            shownFrom = transcript.length();
            clearedPartial = "";
            if (live == null) newSink();
            if (stateLabel != null) labels();
        }
        Speech.Sink to = fromStale ? stale : live;
        if (to == null) return;
        if (partialOnly) to.partial(text); else to.phrase(text);
    }

    /// Стенд: що зараз у вікні титрів (повний розпізнаний текст).
    String probeText() { return transcript.toString(); }

    /// Стенд: режим «За заготовкою» (`text` — її текст; порожній — лишити той, що є) чи «Наживо».
    void probeMode(boolean toPrepared, String text) {
        if (toPrepared && text != null && !text.isEmpty()) setPrepared(text.replace("|", "\n"));
        prepared = toPrepared;
        if (stateLabel != null) labels();
    }

    boolean probePrepared() { return prepared; }

    /// Для звіту про стан.
    String modeName() { return prepared ? W.t("за заготовкою") : W.t("наживо"); }

    @Override
    public void state(String note, boolean failed) {
        if (stateLabel == null || !listening && !failed) return;
        stateLabel.setText(note);
        stateLabel.setTextColor(failed ? Ui.WARN : Ui.DIM);
        if (failed && engine instanceof Speech.Mic && !((Speech.Mic) engine).running) {
            listening = false;
            labels();
        }
    }

    @Override
    public void level(float value) {
        if (level != null) level.set(listening ? value : 0);
    }

    private void showLive() {
        if (liveText == null) return;
        String now = partial.isEmpty() || partial.equals("…") ? "" : partial;
        if (!clearedPartial.isEmpty() && !now.isEmpty()) now = now.substring(Math.min(now.length(), commonWords(clearedPartial, now)));
        String shown = (transcript + (now.isEmpty() ? "" : (transcript.length() > 0 ? " " : "") + now)).trim();
        liveText.setText(shown.isEmpty() ? W.t("Тут з'явиться текст сказаного.") : shown);
        liveText.setTextColor(shown.isEmpty() ? Ui.FAINT : Ui.TEXT);
        liveScroll.post(() -> liveScroll.fullScroll(View.FOCUS_DOWN));
    }

    /// Оновити титри в залі: поверх картинки — завжди (видно, лише коли показані); на весь екран — якщо в залі цей розділ.
    private void push() {
        if (overlay()) {
            Stage.setCaption(text());
            return;
        }
        if (a.liveSource != this) return;
        Slide s = current();
        if (s != null) Stage.update(s);
    }

    /// Що зараз у титрах: хвіст сказаного або фраза заготовки.
    private String text() {
        Slide s = current();
        return s == null ? "" : s.text.trim();
    }

    // MARK: Джерело слайдів

    @Override
    Slide current() {
        String text;
        if (prepared) {
            if (phrases.isEmpty()) return null;
            text = blankPhrase ? " " : phrases.get(Math.max(0, Math.min(at, phrases.size() - 1)));
        } else {
            // У зал іде хвіст сказаного після останнього стирання: решту обріже вигляд «Субтитри» (скільки рядків тримати).
            String all = hallText();
            text = all.length() > 420 ? all.substring(all.indexOf(' ', all.length() - 420) + 1) : all;
            if (text.trim().isEmpty()) text = " ";
        }
        Slide s = Slide.text(Style.CAPTION, "", text, "");
        s.instant = !prepared;
        s.label = W.t("Титри з мовлення");
        return s;
    }

    @Override
    boolean step(int delta) {
        if (!prepared) return false;
        int next = at + (delta > 0 ? 1 : -1);
        if (next < 0 || next >= phrases.size()) return false;
        at = next;
        blankPhrase = false;
        holdUntil = heardWords + 2;
        rows.select(at);
        if (phraseList != null) phraseList.smoothScrollToPosition(at);
        return true;
    }

    @Override
    boolean rewind() {
        if (!prepared || phrases.isEmpty()) return false;
        at = 0;
        blankPhrase = false;
        rows.select(0);
        return true;
    }

    @Override
    Plan.Item item() {
        if (!prepared || phrases.isEmpty()) return null;
        Plan.Item it = new Plan.Item();
        it.kind = key();
        it.title = "💬 " + Slide.firstLine(phrases.get(0));
        try {
            it.data = new JSONObject().put("text", Prefs.s("speechText", ""));
        } catch (Exception ignored) { }
        return it;
    }

    @Override
    boolean open(Plan.Item it) {
        view();
        setPrepared(it.data.optString("text"));
        prepared = true;
        labels();
        return !phrases.isEmpty();
    }

    // MARK: Заготовка

    /// Розбити заготовку на фрази: рядок — фраза; довгий рядок ділимо за реченнями.
    void setPrepared(String text) {
        Prefs.put("speechText", text == null ? "" : text);
        phrases.clear();
        phraseWords.clear();
        for (String line : (text == null ? "" : text).replace("\r", "").split("\n")) {
            String t = line.trim();
            if (t.isEmpty()) continue;
            if (t.length() <= 150) {
                phrases.add(t);
                continue;
            }
            StringBuilder part = new StringBuilder();
            for (String sentence : t.split("(?<=[.!?…;])\\s+")) {
                if (part.length() > 0 && part.length() + sentence.length() > 150) {
                    phrases.add(part.toString().trim());
                    part.setLength(0);
                }
                part.append(sentence).append(' ');
            }
            if (part.toString().trim().length() > 0) phrases.add(part.toString().trim());
        }
        for (String p : phrases) phraseWords.add(Library.fold(p).split(" "));
        at = 0;
        blankPhrase = false;
        rows.set(phrases);
        rows.select(0);
    }

    private void editPrepared() {
        Ui.prompt(a, W.t("Текст заготовки: рядок — одна фраза на екрані"), Prefs.s("speechText", ""), true, text -> {
            setPrepared(text);
            a.select(this, false);
        });
    }

    private void preparedFromFile() {
        a.pickFiles(new String[] {"text/plain", "text/*", "application/octet-stream"}, false, data -> {
            try (InputStream in = Images.open(a.uris(data).get(0))) {
                setPrepared(ModuleReaders.decode(ModuleReaders.readAll(in), StandardCharsets.UTF_8));
                a.select(this, false);
            } catch (Exception e) {
                Ui.toast(a, W.t("Файл не прочитався як текст"));
            }
        });
    }

    /// Заготовка із запису: звуковий файл іде у Whisper цілком і повертається текстом.
    private void preparedFromAudio() {
        String voskLang = lang.equals("auto") ? "uk" : lang;
        // Є Vosk із моделлю цієї мови — розпізнаємо на самому пристрої, без мережі й ключів.
        if ((kind == Speech.VOSK || Prefs.s("whisperKey", "").trim().isEmpty()) && Speech.Vosk.available() && Speech.Vosk.model(voskLang) != null) {
            a.pickFiles(new String[] {"audio/*", "video/*"}, false, data -> offlineFromAudio(a.uris(data).get(0), voskLang));
            return;
        }
        if (Prefs.s("whisperKey", "").trim().isEmpty()) {
            Ui.info(a, W.t("Із запису"), W.t("Запис розпізнає або Vosk без інтернету (завантажте модель мови), або Whisper через інтернет (потрібен ключ сервісу). Те й те — у налаштуваннях розпізнавання, кнопка вгорі."));
            return;
        }
        a.pickFiles(new String[] {"audio/*", "video/mp4"}, false, data -> {
            String uri = a.uris(data).get(0);
            String name = a.fileName(uri);
            a.status(W.f("Розпізнаю «%s»…", name));
            String language = lang;
            new Thread(() -> {
                String text = "", error = "";
                try (InputStream in = Images.open(uri)) {
                    byte[] audio = ModuleReaders.readAll(in);
                    if (audio.length > 24 * 1024 * 1024) throw new Exception(W.t("запис більший за 24 МБ — сервіс такого не бере; поділіть його на частини"));
                    text = Speech.Whisper.recognize(audio, name.replaceAll("[^A-Za-z0-9.]", "_"), Server.mime(name.toLowerCase()), language);
                } catch (Exception e) {
                    error = String.valueOf(e.getMessage());
                }
                String got = text, problem = error;
                a.main.post(() -> {
                    a.status("");
                    if (!problem.isEmpty()) {
                        Ui.toast(a, W.t("Запис не розпізнано: ") + problem);
                        return;
                    }
                    // Речення — по рядку, щоб кожне стало фразою на екрані.
                    setPrepared(got.replaceAll("(?<=[.!?…])\\s+", "\n"));
                    a.select(this, false);
                });
            }).start();
        });
    }

    /// Розпізнати запис на самому пристрої (Vosk) і зробити з нього заготовку.
    void offlineFromAudio(String uri, String language) {
        String name = a.fileName(uri);
        a.status(W.f("Розпізнаю «%s»…", name));
        new Thread(() -> {
            String text = "", error = "";
            try {
                int[] shown = {-1};
                text = Speech.Vosk.transcribe(a, uri, language, new Speech.Sink() {
                    @Override
                    public void partial(String t) { }

                    @Override
                    public void phrase(String t) { }

                    @Override
                    public void state(String note, boolean failed) { }

                    @Override
                    public void level(float done) {
                        int percent = Math.round(done * 100);
                        if (percent == shown[0]) return;
                        shown[0] = percent;
                        a.main.post(() -> a.status(W.f("Розпізнаю «%s»…", name) + " " + percent + " %"));
                    }
                });
            } catch (Throwable e) {
                error = String.valueOf(e.getMessage());
            }
            String got = text, problem = error;
            a.main.post(() -> {
                a.status("");
                android.util.Log.i("SlovoProbe", "{\"transcript\":" + JSONObject.quote(got) + ",\"error\":" + JSONObject.quote(problem) + "}");
                if (!problem.isEmpty()) {
                    Ui.toast(a, W.t("Запис не розпізнано: ") + problem);
                    return;
                }
                setPrepared(got);
                prepared = true;
                if (stateLabel != null) labels();
                a.select(this, false);
            });
        }).start();
    }

    /// Стежити за мовцем: знайти, яку фразу заготовки він зараз каже, і показати її.
    private void follow(String heard, boolean finished) {
        if (!Prefs.b("speechFollow", true) || phrases.isEmpty()) return;
        String[] all = Library.fold(heard).split(" ");
        int total = heardWords + all.length;
        if (finished) heardWords = total;
        if (total < holdUntil) return;
        String[] recent = all.length > 7 ? Arrays.copyOfRange(all, all.length - 7, all.length) : all;
        int best = -1, bestScore = 0;
        for (int i = at; i < Math.min(phrases.size(), at + 4); i++) {
            int score = overlap(recent, phraseWords.get(i));
            // Дальшу фразу беремо, лише коли вона схожа помітно більше за ближчу.
            if (score > bestScore + (i > at + 1 ? 1 : 0)) {
                bestScore = score;
                best = i;
            }
        }
        int target = at;
        if (best > at && bestScore >= 2) target = best;
        else if (tailSaid(recent, phraseWords.get(at)) && at + 1 < phrases.size()) target = at + 1;
        if (target == at) return;
        at = target;
        holdUntil = total + 2;
        rows.select(at);
        if (phraseList != null) phraseList.smoothScrollToPosition(at);
        // Після «Очистити» зал лишається порожнім, доки оператор сам не покаже фразу (дотик, стрілки, «Показати»):
        // раніше перша ж упізнана фраза повертала текст у зал — «очищене постійно з'являється».
        if (blankPhrase) return;
        a.select(this, false);
        push();
    }

    private static boolean same(String x, String y) {
        if (x.isEmpty() || y.isEmpty()) return false;
        if (x.equals(y)) return true;
        // Відмінки й закінчення: довгі слова з однаковим початком вважаємо тим самим словом.
        int n = Math.min(x.length(), y.length());
        if (n < 5) return false;
        int common = 0;
        while (common < n && x.charAt(common) == y.charAt(common)) common++;
        return common >= Math.max(4, n - 2);
    }

    private static int overlap(String[] heard, String[] phrase) {
        int score = 0;
        for (String h : heard) {
            if (h.length() < 3) continue;
            for (String p : phrase) {
                if (same(h, p)) {
                    score++;
                    break;
                }
            }
        }
        return score;
    }

    /// Чи пролунав кінець фрази: два її останні слова — серед щойно сказаних, у тому ж порядку.
    private static boolean tailSaid(String[] heard, String[] phrase) {
        if (phrase.length < 2 || heard.length < 2) return false;
        String last = phrase[phrase.length - 1], before = phrase[phrase.length - 2];
        for (int i = heard.length - 1; i >= 1; i--) {
            if (same(heard[i], last) && same(heard[i - 1], before)) return true;
        }
        return false;
    }

    private void share() {
        String all = transcript.toString().trim();
        if (all.isEmpty()) {
            Ui.toast(a, W.t("Ще нічого не сказано"));
            return;
        }
        try {
            File out = new File(App.dir("transcripts"), android.text.format.DateFormat.format("yyyy-MM-dd_HH-mm", System.currentTimeMillis()) + ".txt");
            try (java.io.FileOutputStream f = new java.io.FileOutputStream(out)) { f.write(all.getBytes(StandardCharsets.UTF_8)); }
        } catch (Exception ignored) { }
        Intent send = new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, all);
        a.startActivity(Intent.createChooser(send, W.t("Зберегти текст")));
    }

    // MARK: Налаштування розпізнавання

    private void settings() {
        Form form = new Form(a);
        android.app.Dialog[] page = new android.app.Dialog[1];
        Runnable[] fill = new Runnable[1];
        fill[0] = () -> {
            form.clear();
            form.heading(W.t("Чим розпізнавати"));
            String[] names = {W.t("Система Android (Google)"), W.t("Whisper через інтернет"), W.t("Vosk без інтернету")};
            String[] notes = {
                W.t("Нічого налаштовувати не треба. Текст росте слово за словом. Без інтернету працює, якщо мову завантажено в налаштуваннях Google."),
                W.t("Найточніше. Фраза йде в сервіс після паузи й повертається текстом за частки секунди. Потрібен ключ (Groq дає безкоштовний)."),
                W.t("Працює зовсім без мережі на самому пристрої. Модель кожної мови завантажується один раз (40–130 МБ)."),
            };
            for (int i = 0; i < 3; i++) {
                int index = i;
                form.row(index == kind ? R.drawable.ic_check : R.drawable.ic_mic, names[i], () -> index == kind ? W.t("вибрано") : "", () -> {
                    boolean was = listening;
                    if (was) stop();
                    kind = index;
                    Prefs.put("speechEngine", kind);
                    labels();
                    fill[0].run();
                });
                form.note(notes[i]);
            }

            if (kind == Speech.SYSTEM) {
                form.heading(W.t("Система Android"));
                form.toggle(R.drawable.ic_download, W.t("Розпізнавати без мережі"), "speechOffline", false, null);
                form.note(W.t("Вмикайте, коли інтернету в залі немає. Мови без мережі завантажуються в налаштуваннях Android: «Google» → «Голосовий ввід» → «Офлайн-розпізнавання»."));
            } else if (kind == Speech.WHISPER) {
                form.heading("Whisper");
                form.row(R.drawable.ic_edit, W.t("Ключ сервісу"), () -> Prefs.s("whisperKey", "").isEmpty() ? W.t("не вписано") : "••••••", () ->
                    Ui.prompt(a, W.t("Ключ сервісу (Groq: console.groq.com → API Keys)"), Prefs.s("whisperKey", ""), false, v -> {
                        Prefs.put("whisperKey", v.trim());
                        form.refresh();
                    }));
                form.row(R.drawable.ic_link, W.t("Адреса сервісу"), () -> Prefs.s("whisperUrl", "https://api.groq.com/openai/v1"), () ->
                    Ui.prompt(a, W.t("Адреса сервісу (сумісного з OpenAI)"), Prefs.s("whisperUrl", "https://api.groq.com/openai/v1"), false, v -> {
                        Prefs.put("whisperUrl", v.trim().isEmpty() ? "https://api.groq.com/openai/v1" : v.trim());
                        form.refresh();
                    }));
                form.row(R.drawable.ic_extension, W.t("Модель"), () -> Prefs.s("whisperModel", "whisper-large-v3"), () -> {
                    String[] models = {"whisper-large-v3", "whisper-large-v3-turbo", "whisper-1"};
                    Ui.pick(a, W.t("Модель"), models, Arrays.asList(models).indexOf(Prefs.s("whisperModel", "whisper-large-v3")), i -> {
                        Prefs.put("whisperModel", models[i]);
                        form.refresh();
                    });
                });
                form.row(R.drawable.ic_timer, W.t("Пауза, що завершує фразу"), () -> Prefs.i("whisperPause", 600) + " " + W.t("мс"), () -> {
                    String[] ms = {"400", "600", "800", "1000", "1400"};
                    Ui.pick(a, W.t("Пауза, мс"), ms, -1, i -> {
                        Prefs.put("whisperPause", Integer.parseInt(ms[i]));
                        form.refresh();
                    });
                });
                form.note(W.t("Коротша пауза — текст з'являється швидше, але довгі речення ріжуться на частини. Звук іде в сервіс лише тоді, коли хтось говорить; тишу й шум програма відсіює сама."));
            } else {
                form.heading(W.t("Моделі мов Vosk"));
                if (!Speech.Vosk.available()) {
                    form.note(W.t("У цій збірці немає бібліотеки Vosk — рушій недоступний."));
                } else {
                    for (int i = 0; i < 4; i++) {
                        String code = Speech.LANGS[i];
                        String[] full = {"Українська", "Русский", "English", "Deutsch"};
                        boolean have = Speech.Vosk.model(code) != null;
                        form.row(have ? R.drawable.ic_check : R.drawable.ic_download, full[i],
                            () -> have ? W.t("завантажено") : W.f("завантажити, %d МБ", Speech.Vosk.modelSizeMb(code)), () -> {
                                if (have) {
                                    Ui.confirm(a, W.f("Вилучити модель мови «%s»?", code), () -> {
                                        ModuleReaders.deleteTree(Speech.Vosk.folder(code));
                                        fill[0].run();
                                    });
                                } else {
                                    downloadModel(code, fill[0]);
                                }
                            });
                    }
                    form.note(W.t("Моделі беруться з сайту Vosk (alphacephei.com) і лишаються на пристрої. Завантажуйте через Wi-Fi."));
                }
            }
        };
        fill[0].run();
        page[0] = Ui.page(a, W.t("Розпізнавання мовлення"), form.scroll());
    }

    void downloadModel(String code, Runnable done) {
        a.status(W.f("Модель мови «%s»: завантажую…", code));
        new Thread(() -> {
            File zip = new File(a.getCacheDir(), "vosk-" + code + ".zip");
            String error = "";
            try {
                Modules.download(Speech.Vosk.modelUrl(code), zip, note -> a.main.post(() -> a.status(W.f("Модель мови «%s»: ", code) + note)), 0);
                a.main.post(() -> a.status(W.f("Модель мови «%s»: розпаковую…", code)));
                ModuleReaders.deleteTree(Speech.Vosk.folder(code));
                ModuleReaders.unzip(zip, Speech.Vosk.folder(code));
                if (Speech.Vosk.model(code) == null) throw new Exception(W.t("в архіві немає моделі"));
            } catch (Exception e) {
                error = String.valueOf(e.getMessage());
                ModuleReaders.deleteTree(Speech.Vosk.folder(code));
            } finally {
                //noinspection ResultOfMethodCallIgnored
                zip.delete();
            }
            String problem = error;
            a.main.post(() -> {
                a.status("");
                android.util.Log.i("SlovoProbe", "{\"model\":\"" + code + "\",\"ready\":" + (Speech.Vosk.model(code) != null) + ",\"error\":" + JSONObject.quote(problem) + "}");
                if (!problem.isEmpty()) Ui.toast(a, W.t("Модель не завантажилась: ") + problem);
                done.run();
            });
        }).start();
    }

    /// Смужка рівня мікрофона.
    static final class LevelBar extends View {
        private float value;
        private final android.graphics.Paint paint = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);

        LevelBar(android.content.Context c) { super(c); }

        void set(float v) {
            value = value * 0.5f + v * 0.5f;
            invalidate();
        }

        @Override
        protected void onDraw(android.graphics.Canvas c) {
            float h = getHeight(), w = getWidth(), r = h / 2f;
            paint.setColor(Ui.CARD3);
            c.drawRoundRect(0, 0, w, h, r, r, paint);
            paint.setColor(value > 0.85f ? Ui.LIVE : Ui.GREEN);
            c.drawRoundRect(0, 0, Math.max(h, w * Math.min(1f, value)) * (value > 0.01f ? 1 : 0), h, r, r, paint);
        }
    }
}
