package ua.church.slovo.android;

import android.content.Context;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;

import java.util.ArrayList;

/// Сторінка налаштувань: розділи-картки з рядками «значок — назва — значення»
/// і справжніми перемикачами.
///
/// Кожен рядок сам знає, як показати своє значення, тож після будь-якої
/// зміни досить `refresh()` — і вся сторінка відповідає стану програми.
final class Form {

    interface Value { String get(); }

    final LinearLayout box;
    private final Context c;
    private LinearLayout card;
    private TextView cardHeading;
    private final ArrayList<Runnable> refreshers = new ArrayList<>();

    /// Що є на сторінці — для пошуку в налаштуваннях: рядок, його назва, картка й заголовок картки.
    private static final class Entry {
        View view;
        String text;
        LinearLayout card;
        TextView heading;
        boolean note;
    }

    private final ArrayList<Entry> entries = new ArrayList<>();

    Form(Context context) {
        c = context;
        box = Ui.col(c);
        box.setPadding(Ui.dp(10), 0, Ui.dp(10), Ui.dp(28));
    }

    ScrollView scroll() {
        ScrollView s = new ScrollView(c);
        s.setVerticalScrollBarEnabled(false);
        s.addView(box);
        return s;
    }

    /// Новий розділ: заголовок і картка під ним.
    void heading(String text) {
        TextView t = Ui.heading(c, text);
        t.setPadding(Ui.dp(10), Ui.dp(18), Ui.dp(10), Ui.dp(8));
        box.addView(t);
        card = Ui.card(c);
        card.setPadding(0, Ui.dp(4), 0, Ui.dp(4));
        box.addView(card);
        cardHeading = t;
    }

    /// Картка без заголовка (перелік розділів).
    void section() {
        card = Ui.card(c);
        card.setPadding(0, Ui.dp(4), 0, Ui.dp(4));
        box.addView(card, Ui.lp(Ui.FILL, Ui.WRAP, 0, 0, 10, 0, 0));
        cardHeading = null;
    }

    private void remember(View v, String text, boolean note) {
        Entry e = new Entry();
        e.view = v;
        e.text = text == null ? "" : text;
        e.card = card;
        e.heading = cardHeading;
        e.note = note;
        entries.add(e);
    }

    private LinearLayout target() {
        if (card == null) heading("");
        return card;
    }

    /// Пояснення дрібним шрифтом усередині картки.
    TextView note(String text) {
        TextView t = Ui.label(c, text, 13, Ui.DIM);
        t.setLineSpacing(Ui.dp(2), 1f);
        t.setPadding(Ui.dp(16), Ui.dp(8), Ui.dp(16), Ui.dp(10));
        target().addView(t);
        remember(t, text, true);
        return t;
    }

    private LinearLayout line(int icon, String title) {
        LinearLayout r = Ui.row(c);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(Ui.dp(14), Ui.dp(8), Ui.dp(14), Ui.dp(8));
        r.setMinimumHeight(Ui.dp(54));
        if (icon != 0) {
            ImageView i = Ui.image(c, icon, Ui.ACCENT, 20);
            i.setBackground(Ui.round(Ui.alpha(Ui.ACCENT, 0x22), 10));
            r.addView(i, Ui.lp(Ui.dp(36), Ui.dp(36), 0, 0, 0, 12, 0));
        }
        TextView name = Ui.label(c, title, 15.5f, Ui.TEXT);
        r.addView(name, Ui.lp(0, Ui.WRAP, 1));
        return r;
    }

    void row(String title, Value value, Runnable click) { row(0, title, value, click); }

    /// Рядок: значок, назва, значення праворуч; дотик відкриває вибір.
    /// Вузько (планшетна розкладка на телефоні, великий шрифт) — значення переходить під назву (`NameValue`).
    void row(int icon, String title, Value value, Runnable click) {
        LinearLayout r = line(icon, title);
        TextView name = (TextView) r.getChildAt(r.getChildCount() - 1);
        r.removeView(name);
        TextView val = Ui.label(c, "", 14, Ui.DIM);
        r.addView(new NameValue(c, name, val), Ui.lp(0, Ui.WRAP, 1));
        if (click != null) {
            r.setBackground(Ui.pressable(0x00000000, 12));
            r.setFocusable(true);
            r.setOnClickListener(v -> click.run());
            r.addView(Ui.image(c, R.drawable.ic_right, Ui.FAINT, 20), Ui.lp(Ui.dp(22), Ui.dp(22), 0));
        }
        target().addView(r);
        remember(r, title, false);
        if (value != null) {
            Runnable update = () -> {
                String text = value.get();
                val.setText(text);
                val.setVisibility(text == null || text.isEmpty() ? View.GONE : View.VISIBLE);
            };
            refreshers.add(update);
            update.run();
        }
    }

    /// Назва й значення рядка: поруч, коли назва вміщається цілими словами, а значення — не ширше половини рядка;
    /// інакше значення — під назвою. Раніше значення брало скільки хотіло (до 200 dp), і на вузькому екрані назва
    /// стискалась до літери в рядку («М / о / в / а …», «Масшт / аб інте / рфейсу»).
    static final class NameValue extends android.view.ViewGroup {
        private final TextView name, val;
        private boolean stacked;

        NameValue(Context c, TextView name, TextView val) {
            super(c);
            this.name = name;
            this.val = val;
            addView(name);
            addView(val);
        }

        private static float longestWord(TextView t) {
            float max = 0;
            for (String w : t.getText().toString().split("\\s+")) max = Math.max(max, t.getPaint().measureText(w));
            return max;
        }

        @Override
        protected void onMeasure(int ws, int hs) {
            int w = MeasureSpec.getSize(ws);
            int gap = Ui.dp(10);
            boolean valOn = val.getVisibility() != GONE && val.getText().length() > 0;
            int any = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED);
            if (!valOn) {
                val.measure(MeasureSpec.makeMeasureSpec(0, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.EXACTLY));
                name.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.AT_MOST), any);
                stacked = false;
                setMeasuredDimension(w, name.getMeasuredHeight());
                return;
            }
            int valMax = Math.min(Ui.dp(200), w / 2);
            val.measure(MeasureSpec.makeMeasureSpec(valMax, MeasureSpec.AT_MOST), any);
            int nameRoom = w - val.getMeasuredWidth() - gap;
            stacked = longestWord(name) > nameRoom || longestWord(val) > valMax;
            if (!stacked) {
                // Поруч, але назва чи значення — у три й більше рядки: під назвою читається краще.
                name.measure(MeasureSpec.makeMeasureSpec(nameRoom, MeasureSpec.AT_MOST), any);
                stacked = name.getLineCount() > 2 || val.getLineCount() > 2;
            }
            int want = stacked ? Gravity.START : Gravity.END;
            if ((val.getGravity() & Gravity.HORIZONTAL_GRAVITY_MASK) != (want & Gravity.HORIZONTAL_GRAVITY_MASK)) val.setGravity(want);
            if (stacked) {
                name.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.AT_MOST), any);
                val.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.AT_MOST), any);
                setMeasuredDimension(w, name.getMeasuredHeight() + Ui.dp(2) + val.getMeasuredHeight());
            } else {
                name.measure(MeasureSpec.makeMeasureSpec(nameRoom, MeasureSpec.AT_MOST), any);
                setMeasuredDimension(w, Math.max(name.getMeasuredHeight(), val.getMeasuredHeight()));
            }
        }

        @Override
        protected void onLayout(boolean changed, int l, int t, int r, int b) {
            int w = r - l, h = b - t;
            int nh = name.getMeasuredHeight(), vh = val.getVisibility() == GONE ? 0 : val.getMeasuredHeight();
            if (stacked) {
                name.layout(0, 0, name.getMeasuredWidth(), nh);
                val.layout(0, nh + Ui.dp(2), val.getMeasuredWidth(), nh + Ui.dp(2) + vh);
            } else {
                name.layout(0, (h - nh) / 2, name.getMeasuredWidth(), (h - nh) / 2 + nh);
                if (vh > 0) val.layout(w - val.getMeasuredWidth(), (h - vh) / 2, w, (h - vh) / 2 + vh);
            }
        }
    }

    void toggle(String title, String pref, boolean fallback, Runnable changed) { toggle(0, title, pref, fallback, changed); }

    /// Перемикач, що живе в налаштуваннях під ключем `pref`.
    void toggle(int icon, String title, String pref, boolean fallback, Runnable changed) {
        LinearLayout r = line(icon, title);
        Switch s = new Switch(c);
        s.setChecked(Prefs.b(pref, fallback));
        s.setClickable(false);
        s.setFocusable(false);
        r.addView(s, Ui.lp(Ui.WRAP, Ui.WRAP, 0));
        r.setBackground(Ui.pressable(0x00000000, 12));
        r.setFocusable(true);
        r.setOnClickListener(v -> {
            Prefs.put(pref, !Prefs.b(pref, fallback));
            s.setChecked(Prefs.b(pref, fallback));
            if (changed != null) changed.run();
            refresh();
        });
        target().addView(r);
        remember(r, title, false);
        refreshers.add(() -> s.setChecked(Prefs.b(pref, fallback)));
    }

    interface Look { Style get(); }

    /// Рядок з мініатюрою тла праворуч (замість назви файла): видно, яке тло стоїть.
    void swatch(int icon, String title, Look look, Runnable click) {
        LinearLayout r = line(icon, title);
        StyleEditor.Swatch view = new StyleEditor.Swatch(c);
        view.show(look.get());
        r.addView(view, Ui.lp(Ui.dp(64), Ui.dp(36), 0, 8, 0, 4, 0));
        if (click != null) {
            r.setBackground(Ui.pressable(0x00000000, 12));
            r.setFocusable(true);
            r.setOnClickListener(v -> click.run());
            r.addView(Ui.image(c, R.drawable.ic_right, Ui.FAINT, 20), Ui.lp(Ui.dp(22), Ui.dp(22), 0));
        }
        target().addView(r);
        remember(r, title, false);
        refreshers.add(() -> view.show(look.get()));
    }

    /// Додаткові слова для пошуку до останнього рядка («фон» до «Тло», «логотип» до тла порожнього екрана).
    void tag(String words) {
        if (!entries.isEmpty()) entries.get(entries.size() - 1).text += " " + words;
    }

    /// Рядок у два поверхи: назва й під нею пояснення (розділ налаштувань, знайдений приймач).
    void entry(int icon, String title, Value below, Runnable click) {
        LinearLayout r = Ui.row(c);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(Ui.dp(14), Ui.dp(10), Ui.dp(14), Ui.dp(10));
        r.setMinimumHeight(Ui.dp(62));
        if (icon != 0) {
            ImageView i = Ui.image(c, icon, Ui.ACCENT, 22);
            i.setBackground(Ui.round(Ui.alpha(Ui.ACCENT, 0x22), 12));
            r.addView(i, Ui.lp(Ui.dp(40), Ui.dp(40), 0, 0, 0, 12, 0));
        }
        LinearLayout texts = Ui.col(c);
        TextView name = Ui.label(c, title, 16, Ui.TEXT);
        name.setTypeface(Ui.MEDIUM);
        texts.addView(name);
        TextView sub = Ui.label(c, "", 13, Ui.DIM);
        sub.setLineSpacing(Ui.dp(1), 1f);
        texts.addView(sub, Ui.lp(Ui.FILL, Ui.WRAP, 0, 0, 2, 0, 0));
        r.addView(texts, Ui.lp(0, Ui.WRAP, 1));
        if (click != null) {
            r.setBackground(Ui.pressable(0x00000000, 12));
            r.setFocusable(true);
            r.setOnClickListener(v -> click.run());
            r.addView(Ui.image(c, R.drawable.ic_right, Ui.FAINT, 20), Ui.lp(Ui.dp(22), Ui.dp(22), 0, 8, 0, 0, 0));
        }
        target().addView(r);
        remember(r, title, false);
        if (below != null) {
            Runnable update = () -> {
                String text = below.get();
                sub.setText(text);
                sub.setVisibility(text == null || text.isEmpty() ? View.GONE : View.VISIBLE);
            };
            refreshers.add(update);
            update.run();
        } else {
            sub.setVisibility(View.GONE);
        }
    }

    /// Пошук: лишити видимими рядки, де в назві є `query` (без пояснень), і картки з ними. Повертає, скільки знайдено.
    int filter(String query) {
        String q = query == null ? "" : query.trim().toLowerCase(java.util.Locale.ROOT);
        java.util.HashSet<View> shownCards = new java.util.HashSet<>();
        int found = 0;
        for (Entry e : entries) {
            boolean hit = q.isEmpty() || !e.note && e.text.toLowerCase(java.util.Locale.ROOT).contains(q)
                || e.heading != null && !e.note && e.heading.getText().toString().toLowerCase(java.util.Locale.ROOT).contains(q);
            e.view.setVisibility(hit ? View.VISIBLE : View.GONE);
            if (hit) {
                if (e.card != null) shownCards.add(e.card);
                if (!e.note) found++;
            }
        }
        for (Entry e : entries) {
            boolean show = shownCards.contains(e.card);
            if (e.card != null) e.card.setVisibility(show ? View.VISIBLE : View.GONE);
            if (e.heading != null) e.heading.setVisibility(show ? View.VISIBLE : View.GONE);
        }
        return found;
    }

    void button(String title, int color, Runnable click) {
        TextView b = Ui.button(c, title, color, click);
        target().addView(b, Ui.lp(Ui.FILL, Ui.WRAP, 0, 12, 8, 12, 8));
    }

    /// Довільний вид усередині поточної картки.
    void add(View v) { target().addView(v); }

    void refresh() {
        for (Runnable r : refreshers) r.run();
    }

    void clear() {
        box.removeAllViews();
        refreshers.clear();
        entries.clear();
        card = null;
        cardHeading = null;
    }
}
