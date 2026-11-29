package ua.church.slovo.android;

import android.text.Editable;
import android.text.TextWatcher;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;

/// Налаштування й виводи — розділами, а не однією довгою сторінкою.
///
/// Перша сторінка — перелік розділів: значок, назва й під нею, що всередині
/// (або стан: «вимкнено», «показує на 2»). Дотик відкриває розділ; стрілка
/// вгорі чи «Назад» повертає до переліку. Над переліком — пошук: слово з
/// назви налаштування («звук», «указка», «ім'я») показує всі такі рядки
/// з усіх розділів одразу, і їх можна міняти просто в результатах.
final class Pages {

    interface Builder { void build(Form f); }

    private static final class Page {
        int icon;
        String title;
        Form.Value summary;
        Builder builder;
        /// Рядок-дія на першій сторінці (одразу вибір, без власної сторінки).
        Runnable action;
    }

    private final MainActivity a;
    private final boolean searchable;
    private final ArrayList<Page> pages = new ArrayList<>();
    private FrameLayout root;
    private View homeView;
    private Form home;
    private EditText search;
    private Form found;
    private ScrollView foundView;
    private TextView nothing;
    private Page open;
    private Form openForm;
    private View openView;
    /// Розділ відкрито або закрито — хто хоче знати (вивід «Бездротові екрани» шукає частіше, поки відкритий).
    Runnable onPage;

    /// Заголовок над переліком («Виводи», «Налаштування»): на телефоні екран відкривається поверх решти, і
    /// без назви незрозуміло, де ти. `null` — без заголовка (на широкому екрані назва стоїть у стовпчику розділів).
    String heading;

    Pages(MainActivity activity, boolean searchable) {
        a = activity;
        this.searchable = searchable;
    }

    void add(int icon, String title, Form.Value summary, Builder builder) {
        Page p = new Page();
        p.icon = icon;
        p.title = title;
        p.summary = summary;
        p.builder = builder;
        pages.add(p);
    }

    /// Рядок на першій сторінці, що не відкриває розділ, а одразу щось робить (вибір роздільності).
    void addAction(int icon, String title, Form.Value summary, Runnable action) {
        Page p = new Page();
        p.icon = icon;
        p.title = title;
        p.summary = summary;
        p.action = action;
        pages.add(p);
    }

    View view() {
        root = new FrameLayout(a);
        LinearLayout col = Ui.col(a);
        if (heading != null) {
            TextView h = Ui.label(a, heading, 20, Ui.TEXT);
            h.setTypeface(Ui.MEDIUM);
            h.setMaxLines(1);
            h.setEllipsize(TextUtils.TruncateAt.END);
            h.setGravity(Gravity.CENTER_VERTICAL);
            col.addView(h, Ui.lp(Ui.FILL, Ui.dp(42), 0, 18, 2, 12, 0));
        }
        if (searchable) {
            search = Ui.search(a, W.t("Пошук у налаштуваннях"));
            search.addTextChangedListener(new TextWatcher() {
                @Override
                public void beforeTextChanged(CharSequence s, int st, int c, int af) { }

                @Override
                public void onTextChanged(CharSequence s, int st, int b, int c) { }

                @Override
                public void afterTextChanged(Editable s) { searchFor(s.toString()); }
            });
            col.addView(search, Ui.lp(Ui.FILL, Ui.dp(48), 0, 12, 6, 12, 0));
        }
        home = new Form(a);
        home.section();
        for (Page p : pages) home.entry(p.icon, p.title, p.summary, p.action != null ? p.action : () -> show(p));
        FrameLayout body = new FrameLayout(a);
        body.addView(home.scroll(), Ui.fill());
        if (searchable) {
            found = new Form(a);
            foundView = found.scroll();
            foundView.setVisibility(View.GONE);
            body.addView(foundView, Ui.fill());
            nothing = Ui.label(a, W.t("Такого налаштування немає. Спробуйте інше слово — наприклад, «звук», «шрифт», «указка»."), 14, Ui.DIM);
            nothing.setGravity(Gravity.CENTER);
            nothing.setPadding(Ui.dp(28), Ui.dp(40), Ui.dp(28), 0);
            nothing.setVisibility(View.GONE);
            body.addView(nothing, new FrameLayout.LayoutParams(Ui.FILL, Ui.WRAP, Gravity.TOP));
        }
        col.addView(body, Ui.lp(Ui.FILL, 0, 1));
        homeView = col;
        root.addView(homeView, Ui.fill());
        return root;
    }

    /// Пошук по всіх розділах: сторінка з усіма налаштуваннями, де видно лише рядки зі словом.
    private void searchFor(String text) {
        String q = text.trim();
        if (q.isEmpty()) {
            foundView.setVisibility(View.GONE);
            nothing.setVisibility(View.GONE);
            home.box.setVisibility(View.VISIBLE);
            return;
        }
        if (found.box.getChildCount() == 0) {
            for (Page p : pages) {
                if (p.builder != null) {
                    p.builder.build(found);
                } else {
                    found.heading(p.title);
                    found.row(p.icon, p.title, p.summary, p.action);
                    found.tag("адреса адрес браузер web веб ip qr");
                }
            }
        }
        found.refresh();
        int n = found.filter(q);
        home.box.setVisibility(View.GONE);
        foundView.setVisibility(n > 0 ? View.VISIBLE : View.GONE);
        nothing.setVisibility(n > 0 ? View.GONE : View.VISIBLE);
    }

    /// Відкрити розділ.
    private void show(Page p) {
        if (search != null) Ui.hideKeyboard(search);
        open = p;
        openForm = new Form(a);
        p.builder.build(openForm);
        LinearLayout page = Ui.col(a);
        LinearLayout bar = Ui.row(a);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(Ui.dp(4), Ui.dp(2), Ui.dp(12), 0);
        bar.addView(Ui.iconButton(a, R.drawable.ic_back, 0x00000000, this::back), Ui.lp(Ui.dp(48), Ui.dp(48), 0));
        TextView t = Ui.label(a, p.title, 19, Ui.TEXT);
        t.setTypeface(Ui.MEDIUM);
        t.setMaxLines(2);
        t.setEllipsize(TextUtils.TruncateAt.END);
        t.setPadding(Ui.dp(6), 0, 0, 0);
        bar.addView(t, Ui.lp(0, Ui.WRAP, 1));
        page.addView(bar);
        page.addView(openForm.scroll(), Ui.lp(Ui.FILL, 0, 1));
        if (openView != null) root.removeView(openView);
        openView = page;
        root.addView(openView, Ui.fill());
        homeView.setVisibility(View.GONE);
        if (onPage != null) onPage.run();
    }

    /// Шукати слово (стенд і переходи з інших місць).
    void find(String text) {
        if (search == null) return;
        if (open != null) back();
        search.setText(text);
    }

    /// Відкрити розділ за назвою (з інших місць програми).
    void show(String title) {
        for (Page p : pages) {
            if (p.title.equals(title) && p.builder != null) {
                if (root == null) return;
                show(p);
                return;
            }
        }
    }

    /// Який розділ відкрито (порожньо — перелік).
    String current() { return open == null ? "" : open.title; }

    /// «Назад»: з розділу — до переліку; з пошуку — очистити пошук. `false` — вже на переліку.
    boolean back() {
        if (open != null) {
            root.removeView(openView);
            openView = null;
            open = null;
            openForm = null;
            homeView.setVisibility(View.VISIBLE);
            home.refresh();
            if (onPage != null) onPage.run();
            return true;
        }
        if (search != null && search.getText().length() > 0) {
            search.setText("");
            return true;
        }
        return false;
    }

    /// Оновити значення на видимій сторінці й підписи розділів.
    void refresh() {
        if (home != null) home.refresh();
        if (openForm != null) openForm.refresh();
        if (found != null && found.box.getChildCount() > 0) found.refresh();
    }

    /// Перебудувати відкритий розділ (змінився склад рядків: знайшовся приймач, увімкнули потік).
    void rebuild() {
        if (home != null) home.refresh();
        if (open == null || openForm == null) return;
        ScrollView scroll = (ScrollView) openForm.box.getParent();
        int y = scroll == null ? 0 : scroll.getScrollY();
        openForm.clear();
        open.builder.build(openForm);
        if (scroll != null) scroll.post(() -> scroll.scrollTo(0, y));
    }

    /// Пошук бачив старі рядки — після зміни мови чи складу будуємо їх наново.
    void forgetSearch() {
        if (found != null) found.clear();
    }
}
