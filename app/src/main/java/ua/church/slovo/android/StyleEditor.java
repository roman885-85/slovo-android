package ua.church.slovo.android;

import android.widget.LinearLayout;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.Arrays;

/// Редактор вигляду слайда: шрифт, кольори, тло, розміщення.
///
/// Угорі — зразок слайда, який змінюється одразу; те, що вже в залі, теж
/// перемальовується негайно, тож вигляд можна підбирати просто на екрані.
final class StyleEditor {

    private static final String[] COLOR_NAMES = {"Білий", "Жовтий", "Золотий", "Блакитний", "Світло-зелений", "Рожевий",
        "Сірий", "Чорний", "Темно-синій", "Синій", "Темно-зелений", "Бордовий", "Фіолетовий", "Темно-сірий",
        "Зелений екран (для трансляції)", "Синій екран (для трансляції)"};
    private static final int[] COLORS = {0xFFFFFFFF, 0xFFFFE46B, 0xFFFFD27F, 0xFF9FC1FF, 0xFF8FE3A8, 0xFFFFB3C7,
        0xFFC8CDD4, 0xFF000000, 0xFF0B1E3A, 0xFF123A7A, 0xFF0E2A1B, 0xFF3A0E16, 0xFF1B1030, 0xFF1A1D22,
        0xFF00B140, 0xFF0047BB};

    private StyleEditor() { }

    interface Setter { void set(int value); }

    static void open(MainActivity a, int kind, String title, Runnable closed) {
        Style st = Style.get(kind).copy();
        LinearLayout root = Ui.col(a);
        root.setBackgroundColor(Ui.BG);
        MainActivity.RatioFrame frame = new MainActivity.RatioFrame(a);
        frame.setBackground(Ui.round(0xFF000000, 14));
        frame.setClipToOutline(true);
        MainActivity.PreviewView sample = new MainActivity.PreviewView(a);
        frame.addView(sample, Ui.fill());
        root.addView(frame, Ui.lp(Ui.FILL, Ui.WRAP, 0, 12, 4, 12, 4));
        Form form = new Form(a);
        root.addView(form.scroll(), Ui.lp(Ui.FILL, 0, 1));

        Runnable apply = () -> {
            Style.save(kind, st);
            sample.set(sampleSlide(kind));
            Stage.changed();
            form.refresh();
        };
        sample.set(sampleSlide(kind));

        form.heading(W.t("Текст"));
        number(a, form, W.t("Розмір тексту, % висоти"), () -> st.size, v -> st.size = v, new float[] {4, 5, 6, 7, 7.5f, 8, 8.5f, 9, 10, 11, 12, 13, 14, 16, 18}, apply);
        color(a, form, W.t("Колір тексту"), () -> st.textColor, v -> st.textColor = v, apply);
        form.row(W.t("Шрифт"), () -> fontName(st.font), () -> {
            String[] ids = {"sans", "serif", "condensed", "mono"};
            String[] names = {W.t("Звичайний"), W.t("Із засічками"), W.t("Вузький"), W.t("Моноширинний")};
            Ui.pick(a, W.t("Шрифт"), names, Arrays.asList(ids).indexOf(st.font), i -> {
                st.font = ids[i];
                apply.run();
            });
        });
        flag(form, W.t("Жирний"), () -> st.bold, () -> st.bold = !st.bold, apply);
        flag(form, W.t("Тінь"), () -> st.shadow, () -> st.shadow = !st.shadow, apply);
        flag(form, W.t("Контур"), () -> st.outline, () -> st.outline = !st.outline, apply);
        flag(form, W.t("Великі літери"), () -> st.caps, () -> st.caps = !st.caps, apply);
        choice(a, form, W.t("Вирівнювання"), new String[] {W.t("Ліворуч"), W.t("По центру"), W.t("Праворуч")}, () -> st.align, v -> st.align = v, apply);
        choice(a, form, W.t("По вертикалі"), new String[] {W.t("Згори"), W.t("Посередині"), W.t("Знизу")}, () -> st.valign, v -> st.valign = v, apply);
        number(a, form, W.t("Поля, % ширини"), () -> st.margin, v -> st.margin = Math.round(v), new float[] {2, 3, 4, 5, 6, 8, 10, 12, 15}, apply);

        if (kind == Style.CAPTION) {
            form.heading(W.t("Субтитри"));
            number(a, form, W.t("Рядків на екрані"), () -> st.lines, v -> st.lines = Math.round(v), new float[] {1, 2, 3, 4, 5, 6, 8}, apply);
            flag(form, W.t("Темна підкладка під текстом"), () -> st.band, () -> st.band = !st.band, apply);
        } else {
            form.heading(W.t("Заголовок"));
            choice(a, form, W.t("Місце заголовка"), new String[] {W.t("Згори"), W.t("Знизу"), W.t("Не показувати")}, () -> st.titlePos, v -> st.titlePos = v, apply);
            number(a, form, W.t("Розмір заголовка, % висоти"), () -> st.titleSize, v -> st.titleSize = v, new float[] {2.5f, 3, 3.6f, 4, 4.6f, 5, 6, 7}, apply);
            color(a, form, W.t("Колір заголовка"), () -> st.titleColor, v -> st.titleColor = v, apply);
        }

        form.heading(W.t("Тло"));
        color(a, form, W.t("Колір тла згори"), () -> st.bgTop, v -> st.bgTop = v, apply);
        color(a, form, W.t("Колір тла знизу"), () -> st.bgBottom, v -> st.bgBottom = v, apply);
        form.row(W.t("Картинка тла"), () -> st.bgImage.isEmpty() ? W.t("немає") : new File(st.bgImage).getName(), () -> pickBackground(a, st, apply));
        number(a, form, W.t("Затемнення картинки, %"), () -> st.dim, v -> st.dim = Math.round(v), new float[] {0, 10, 20, 30, 40, 45, 50, 60, 70, 80}, apply);

        form.button(W.t("Повернути початковий вигляд"), Ui.CARD2, () -> Ui.confirm(a, W.t("Скинути цей вигляд до початкового?"), () -> {
            st.read(Style.defaults(kind).json());
            apply.run();
        }));

        Ui.page(a, W.t("Вигляд слайдів") + " · " + title, root).setOnDismissListener(d -> {
            if (closed != null) closed.run();
        });
    }

    /// Лише тло: для Біблії, пісень, тексту, субтитрів (`kind`) чи порожнього екрана (`BLANK_SCREEN`).
    static final int BLANK_SCREEN = -1;

    static void openBackground(MainActivity a, int kind, String title, Runnable closed) {
        boolean empty = kind == BLANK_SCREEN;
        Style st = (empty ? Style.blank() : Style.get(kind)).copy();
        LinearLayout root = Ui.col(a);
        root.setBackgroundColor(Ui.BG);
        MainActivity.RatioFrame frame = new MainActivity.RatioFrame(a);
        frame.setBackground(Ui.round(0xFF000000, 14));
        frame.setClipToOutline(true);
        MainActivity.PreviewView sample = new MainActivity.PreviewView(a);
        frame.addView(sample, Ui.fill());
        root.addView(frame, Ui.lp(Ui.FILL, Ui.WRAP, 0, 12, 4, 12, 4));
        Form form = new Form(a);
        root.addView(form.scroll(), Ui.lp(Ui.FILL, 0, 1));
        Runnable apply = () -> {
            if (empty) Style.saveBlank(st); else Style.save(kind, st);
            sample.set(empty ? new Slide() : sampleSlide(kind));
            Stage.changed();
            form.refresh();
        };
        sample.set(empty ? new Slide() : sampleSlide(kind));

        form.heading(W.t("Картинка тла"));
        LinearLayout grid = Ui.col(a);
        grid.setPadding(Ui.dp(10), Ui.dp(6), Ui.dp(10), Ui.dp(6));
        Runnable[] redraw = new Runnable[1];
        Runnable chosen = () -> {
            apply.run();
            redraw[0].run();
        };
        redraw[0] = () -> fillGrid(a, grid, st, chosen);
        redraw[0].run();
        form.add(grid);
        number(a, form, W.t("Затемнення картинки, %"), () -> st.dim, v -> st.dim = Math.round(v), new float[] {0, 10, 20, 30, 40, 45, 50, 60, 70, 80}, chosen);

        form.heading(W.t("Колір (коли без картинки)"));
        color(a, form, W.t("Колір тла згори"), () -> st.bgTop, v -> st.bgTop = v, chosen);
        color(a, form, W.t("Колір тла знизу"), () -> st.bgBottom, v -> st.bgBottom = v, chosen);
        form.note(W.t("Однакові кольори — суцільне тло; різні — плавний перехід згори вниз."));
        form.note(empty
            ? W.t("Це бачить зал, коли нічого не показано: на початку, після «Сховати», між пунктами Плану. Зручно поставити логотип церкви чи спокійну картинку. Кнопка «Чорний екран» однаково дає справжній чорний.")
            : W.t("Картинка лягає під текст на весь екран; затемнення — щоб текст читався. Свої картинки — «З файла на пристрої», готові — модуль «Фони» з GitHub."));
        if (empty) {
            form.button(W.t("Чорне тло, як раніше"), Ui.CARD2, () -> {
                st.bgTop = 0xFF000000;
                st.bgBottom = 0xFF000000;
                st.bgImage = "";
                st.dim = 0;
                chosen.run();
            });
        } else {
            form.button(W.t("Повернути початкове тло"), Ui.CARD2, () -> {
                Style d = Style.defaults(kind);
                st.bgTop = d.bgTop;
                st.bgBottom = d.bgBottom;
                st.bgImage = d.bgImage;
                st.dim = d.dim;
                chosen.run();
            });
        }
        Ui.page(a, title, root).setOnDismissListener(d -> {
            if (closed != null) closed.run();
        });
    }

    /// Тло словами: «картинка «x.jpg»», «перехід кольорів», «колір», «чорне».
    static String describeBackground(Style st) {
        if (!st.bgImage.isEmpty()) return W.f("картинка «%s»", new File(st.bgImage).getName());
        if (st.bgTop != st.bgBottom) return W.t("перехід двох кольорів");
        if (st.bgTop == 0xFF000000) return W.t("чорне");
        for (int i = 0; i < COLORS.length; i++) if (COLORS[i] == st.bgTop) return W.t(COLOR_NAMES[i]);
        return String.format("#%06X", st.bgTop & 0xFFFFFF);
    }

    private static Slide sampleSlide(int kind) {
        switch (kind) {
            case Style.BIBLE:
                return Slide.text(kind, W.t("Івана 3:16"), W.t("Так бо полюбив Бог світ, що Сина свого єдинородного дав, щоб кожен, віруючий в Него, не погиб, а мав життє вічнє."), "UA_Kulish");
            case Style.SONG:
                return Slide.text(kind, W.t("12. Великий Бог"), W.t("Великий Бог! Коли на світ погляну,\nНа все, що Ти створив Своїм слівцем"), W.t("Куплет 1"));
            case Style.CAPTION:
                return Slide.text(kind, "", W.t("Так звучать субтитри з мовлення: слова з'являються на екрані одразу, щойно їх сказано."), "");
            default:
                return Slide.text(kind, W.t("Оголошення"), W.t("У неділю після служіння — спільний обід. Запрошуємо всіх!"), "");
        }
    }

    private static String fontName(String id) {
        switch (id) {
            case "serif": return W.t("Із засічками");
            case "condensed": return W.t("Вузький");
            case "mono": return W.t("Моноширинний");
            default: return W.t("Звичайний");
        }
    }

    interface Float { float get(); }
    interface FloatSet { void set(float value); }
    interface Int { int get(); }
    interface Bool { boolean get(); }

    private static void number(MainActivity a, Form form, String title, Float get, FloatSet set, float[] options, Runnable apply) {
        form.row(title, () -> trim(get.get()), () -> {
            String[] names = new String[options.length];
            int checked = -1;
            for (int i = 0; i < options.length; i++) {
                names[i] = trim(options[i]);
                if (Math.abs(options[i] - get.get()) < 0.01f) checked = i;
            }
            Ui.pick(a, title, names, checked, i -> {
                set.set(options[i]);
                apply.run();
            });
        });
    }

    private static String trim(float v) {
        return v == Math.round(v) ? String.valueOf(Math.round(v)) : String.valueOf(v);
    }

    private static void color(MainActivity a, Form form, String title, Int get, Setter set, Runnable apply) {
        form.row(title, () -> {
            for (int i = 0; i < COLORS.length; i++) if (COLORS[i] == get.get()) return W.t(COLOR_NAMES[i]);
            return String.format("#%06X", get.get() & 0xFFFFFF);
        }, () -> {
            String[] names = new String[COLORS.length + 1];
            int checked = -1;
            for (int i = 0; i < COLORS.length; i++) {
                names[i] = W.t(COLOR_NAMES[i]);
                if (COLORS[i] == get.get()) checked = i;
            }
            names[COLORS.length] = W.t("Свій колір (#RRGGBB)…");
            Ui.pick(a, title, names, checked, i -> {
                if (i < COLORS.length) {
                    set.set(COLORS[i]);
                    apply.run();
                    return;
                }
                Ui.prompt(a, "#RRGGBB", String.format("#%06X", get.get() & 0xFFFFFF), false, hex -> {
                    try {
                        set.set(0xFF000000 | Integer.parseInt(hex.trim().replace("#", ""), 16));
                        apply.run();
                    } catch (Exception e) {
                        Ui.toast(a, W.t("Колір пишеться так: #1E2A3A"));
                    }
                });
            });
        });
    }

    private static void flag(Form form, String title, Bool get, Runnable flip, Runnable apply) {
        form.row(title, () -> get.get() ? W.t("так") : W.t("ні"), () -> {
            flip.run();
            apply.run();
        });
    }

    private static void choice(MainActivity a, Form form, String title, String[] names, Int get, Setter set, Runnable apply) {
        form.row(title, () -> names[Math.max(0, Math.min(names.length - 1, get.get()))], () ->
            Ui.pick(a, title, names, get.get(), i -> {
                set.set(i);
                apply.run();
            }));
    }

    /// Картинка тла — вибір з мініатюр (вікно знизу): для повного редактора вигляду.
    private static void pickBackground(MainActivity a, Style st, Runnable apply) {
        LinearLayout grid = Ui.col(a);
        grid.setPadding(Ui.dp(12), 0, Ui.dp(12), Ui.dp(12));
        android.widget.ScrollView scroll = new android.widget.ScrollView(a);
        scroll.addView(grid);
        android.app.Dialog[] sheet = new android.app.Dialog[1];
        fillGrid(a, grid, st, () -> {
            apply.run();
            if (sheet[0] != null) sheet[0].dismiss();
        });
        sheet[0] = Ui.sheet(a, W.t("Картинка тла"), scroll);
    }

    private static boolean isPicture(File f) {
        String n = f.getName().toLowerCase(java.util.Locale.ROOT);
        return f.isFile() && (n.endsWith(".jpg") || n.endsWith(".jpeg") || n.endsWith(".png") || n.endsWith(".webp") || n.endsWith(".bmp") || n.endsWith(".gif"));
    }

    /// Сітка мініатюр: «Без картинки», усі картинки з теки фонів (завантажені з GitHub чи додані раніше),
    /// «З файла» й «Ще фони». Вибрана — в рамці. Дотик одразу ставить тло (`chosen`).
    private static void fillGrid(MainActivity a, LinearLayout grid, Style st, Runnable chosen) {
        grid.removeAllViews();
        File[] files = Modules.backgrounds().listFiles();
        java.util.ArrayList<File> pictures = new java.util.ArrayList<>();
        if (files != null) {
            Arrays.sort(files);
            for (File f : files) if (isPicture(f)) pictures.add(f);
        }
        android.util.DisplayMetrics m = a.getResources().getDisplayMetrics();
        int columns = m.widthPixels / m.density >= 600 ? 5 : 3;
        java.util.ArrayList<android.view.View> cells = new java.util.ArrayList<>();
        // Без картинки: видно кольори тла.
        Style plain = st.copy();
        plain.bgImage = "";
        cells.add(cell(a, plain, 0, W.t("Без картинки"), st.bgImage.isEmpty(), () -> {
            st.bgImage = "";
            chosen.run();
        }));
        for (File f : pictures) {
            Style look = new Style();
            look.bgImage = f.getPath();
            look.dim = 0;
            cells.add(cell(a, look, 0, "", f.getPath().equals(st.bgImage), () -> {
                st.bgImage = f.getPath();
                chosen.run();
            }));
        }
        cells.add(cell(a, null, R.drawable.ic_add, W.t("З файла"), false, () -> a.pickFiles(new String[] {"image/*"}, false, data -> {
            try {
                String uri = a.uris(data).get(0);
                File target = new File(Modules.backgrounds(), a.fileName(uri));
                try (InputStream in = Images.open(uri); FileOutputStream out = new FileOutputStream(target)) {
                    byte[] buffer = new byte[65536];
                    int n;
                    while ((n = in.read(buffer)) > 0) out.write(buffer, 0, n);
                }
                st.bgImage = target.getPath();
                chosen.run();
            } catch (Exception e) {
                Ui.toast(a, W.t("Картинка не відкрилась"));
            }
        })));
        cells.add(cell(a, null, R.drawable.ic_download, W.t("Ще фони"), false, () -> ModulesScreen.open(a)));
        LinearLayout row = null;
        for (int i = 0; i < cells.size(); i++) {
            if (i % columns == 0) {
                row = Ui.row(a);
                grid.addView(row, Ui.lp(Ui.FILL, Ui.WRAP, 0, 0, 0, 0, 6));
            }
            row.addView(cells.get(i), Ui.lp(0, Ui.WRAP, 1, 3));
        }
        // Доповнити останній ряд порожніми місцями, щоб клітинки не розтяглись.
        for (int i = cells.size(); i % columns != 0; i++) row.addView(new android.view.View(a), Ui.lp(0, 1, 1, 3));
    }

    /// Клітинка сітки: мініатюра (або значок дії) з підписом; вибрана — в рамці.
    private static android.view.View cell(MainActivity a, Style look, int icon, String caption, boolean selected, Runnable click) {
        MainActivity.RatioFrame frame = new MainActivity.RatioFrame(a);
        frame.setBackground(Ui.round(Ui.CARD2, 10));
        frame.setClipToOutline(true);
        if (look != null) {
            Swatch swatch = new Swatch(a);
            swatch.show(look);
            frame.addView(swatch, Ui.fill());
        } else {
            android.widget.ImageView i = Ui.image(a, icon, Ui.ACCENT, 26);
            android.widget.FrameLayout.LayoutParams at = new android.widget.FrameLayout.LayoutParams(Ui.dp(30), Ui.dp(30), android.view.Gravity.CENTER_HORIZONTAL | android.view.Gravity.TOP);
            at.topMargin = Ui.dp(8);
            frame.addView(i, at);
        }
        if (!caption.isEmpty()) {
            android.widget.TextView t = Ui.label(a, caption, 11.5f, 0xFFFFFFFF);
            t.setGravity(android.view.Gravity.CENTER);
            t.setMaxLines(1);
            t.setPadding(Ui.dp(2), Ui.dp(2), Ui.dp(2), Ui.dp(3));
            if (look != null) t.setBackgroundColor(0x99000000);
            frame.addView(t, new android.widget.FrameLayout.LayoutParams(Ui.FILL, Ui.WRAP, android.view.Gravity.BOTTOM));
        }
        if (selected) {
            android.view.View ring = new android.view.View(a);
            android.graphics.drawable.GradientDrawable stroke = Ui.round(0x00000000, 10);
            stroke.setStroke(Ui.dp(3), Ui.ACCENT);
            ring.setBackground(stroke);
            frame.addView(ring, Ui.fill());
            android.widget.ImageView check = Ui.image(a, R.drawable.ic_check, 0xFFFFFFFF, 16);
            check.setBackground(Ui.round(Ui.ACCENT, 11));
            android.widget.FrameLayout.LayoutParams at = new android.widget.FrameLayout.LayoutParams(Ui.dp(22), Ui.dp(22), android.view.Gravity.END | android.view.Gravity.TOP);
            at.setMargins(0, Ui.dp(5), Ui.dp(5), 0);
            frame.addView(check, at);
        }
        frame.setClickable(true);
        frame.setFocusable(true);
        frame.setForeground(Ui.pressable(0x00000000, 10));
        frame.setOnClickListener(v -> click.run());
        return frame;
    }

    /// Мініатюра тла: картинка (зменшена, розкодовується у фоні) із затемненням або кольори.
    static final class Swatch extends android.view.View {
        private Style style;
        private android.graphics.Bitmap image;
        private String loaded = "";
        private final android.graphics.Paint paint = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);

        Swatch(android.content.Context c) {
            super(c);
            setBackground(Ui.round(0xFF000000, 8));
            setClipToOutline(true);
        }

        void show(Style st) {
            style = st;
            String path = st.bgImage;
            if (!path.equals(loaded)) {
                loaded = path;
                image = null;
                if (!path.isEmpty()) {
                    new Thread(() -> {
                        android.graphics.Bitmap b = Images.cached(path, 320);
                        post(() -> {
                            if (path.equals(loaded)) {
                                image = b;
                                invalidate();
                            }
                        });
                    }).start();
                }
            }
            invalidate();
        }

        @Override
        protected void onDraw(android.graphics.Canvas c) {
            if (style == null) return;
            int w = getWidth(), h = getHeight();
            if (!style.bgImage.isEmpty()) {
                if (image != null) Render.picture(c, w, h, image, true);
                if (style.dim > 0) c.drawColor(android.graphics.Color.argb(Math.min(255, style.dim * 255 / 100), 0, 0, 0));
                return;
            }
            paint.setShader(new android.graphics.LinearGradient(0, 0, 0, h, style.bgTop, style.bgBottom, android.graphics.Shader.TileMode.CLAMP));
            c.drawRect(0, 0, w, h, paint);
        }
    }

    // MARK: Ефекти

    static String closeEffectName() {
        int e = Prefs.i("effectClose", HallView.FADE);
        return e < 0 ? W.t("як перехід") : W.t(HallView.NAMES[Math.min(e, HallView.NAMES.length - 1)]);
    }

    static void pickEffect(android.content.Context c, Runnable done) {
        String[] names = new String[HallView.NAMES.length];
        for (int i = 0; i < names.length; i++) names[i] = W.t(HallView.NAMES[i]);
        Ui.pick(c, W.t("Ефект переходу"), names, Prefs.i("effect", HallView.FADE), i -> {
            Prefs.put("effect", i);
            if (done != null) done.run();
        });
    }

    static void pickCloseEffect(android.content.Context c, Runnable done) {
        String[] names = new String[HallView.NAMES.length + 1];
        names[0] = W.t("Як перехід між слайдами");
        for (int i = 0; i < HallView.NAMES.length; i++) names[i + 1] = W.t(HallView.NAMES[i]);
        Ui.pick(c, W.t("Ефект закриття"), names, Prefs.i("effectClose", HallView.FADE) + 1, i -> {
            Prefs.put("effectClose", i - 1);
            if (done != null) done.run();
        });
    }

    static void pickMs(android.content.Context c, String title, String pref, Runnable done) {
        String[] ms = {"150", "250", "350", "450", "600", "800", "1200", "2000"};
        Ui.pick(c, title, ms, Arrays.asList(ms).indexOf(String.valueOf(Prefs.i(pref, pref.equals("effectMs") ? HallView.DEFAULT_MS : HallView.DEFAULT_CLOSE_MS))), i -> {
            Prefs.put(pref, Integer.parseInt(ms[i]));
            if (done != null) done.run();
        });
    }

    /// Плитка «Ефекти» на головному екрані: перехід і закриття — під рукою.
    static void effects(MainActivity a) {
        Form form = new Form(a);
        form.box.setPadding(Ui.dp(10), 0, Ui.dp(10), Ui.dp(8));
        form.section();
        form.row(R.drawable.ic_effects, W.t("Ефект переходу"), () -> W.t(HallView.NAMES[Math.min(Prefs.i("effect", HallView.FADE), HallView.NAMES.length - 1)]), () -> pickEffect(a, form::refresh));
        form.row(R.drawable.ic_timer, W.t("Тривалість переходу"), () -> Prefs.i("effectMs", HallView.DEFAULT_MS) + " " + W.t("мс"), () -> pickMs(a, W.t("Тривалість ефекту, мс"), "effectMs", form::refresh));
        form.row(R.drawable.ic_close, W.t("Ефект закриття"), StyleEditor::closeEffectName, () -> pickCloseEffect(a, form::refresh));
        form.row(R.drawable.ic_timer, W.t("Тривалість закриття"), () -> Prefs.i("effectCloseMs", HallView.DEFAULT_CLOSE_MS) + " " + W.t("мс"), () -> pickMs(a, W.t("Тривалість закриття, мс"), "effectCloseMs", form::refresh));
        form.toggle(R.drawable.ic_audio, W.t("Плавний початок і кінець звуку"), "mediaFade", true, null);
        form.note(W.t("Перехід — як один слайд змінює інший. Закриття — як зал порожніє після «Сховати» чи «Чорний екран». Свій ефект можна дати фото й кожному рядку Плану."));
        Ui.sheet(a, W.t("Ефекти"), form.scroll());
    }

    // MARK: Вигляд — під рукою

    /// Плитка «Вигляд» на головному екрані: розмір і колір тексту, тло — для того, що показує відкритий розділ.
    static void quick(MainActivity a, int startKind) {
        int[] kind = {startKind};
        String[] kinds = {W.t("Біблія"), W.t("Пісні"), W.t("Текст"), W.t("Субтитри")};
        LinearLayout root = Ui.col(a);
        LinearLayout tabs = Ui.row(a);
        tabs.setPadding(Ui.dp(12), 0, Ui.dp(12), Ui.dp(4));
        android.widget.TextView[] tabBtns = new android.widget.TextView[Style.KINDS];
        Form form = new Form(a);
        form.box.setPadding(Ui.dp(10), 0, Ui.dp(10), Ui.dp(8));
        Runnable[] fill = new Runnable[1];
        for (int k = 0; k < Style.KINDS; k++) {
            int index = k;
            tabBtns[k] = Ui.button(a, kinds[k], Ui.CARD2, () -> {
                kind[0] = index;
                fill[0].run();
            });
            tabBtns[k].setTextSize(13.5f);
            tabBtns[k].setPadding(0, 0, 0, 0);
            tabBtns[k].setMaxLines(1);
            tabs.addView(tabBtns[k], Ui.lp(0, Ui.dp(42), 1, 3));
        }
        root.addView(tabs);
        root.addView(form.scroll(), Ui.lp(Ui.FILL, Ui.WRAP, 0));
        fill[0] = () -> {
            int k = kind[0];
            for (int i = 0; i < Style.KINDS; i++) {
                boolean on = i == k;
                tabBtns[i].setBackground(Ui.ripple(on ? Ui.outlined(Ui.SELECT, Ui.ACCENT, 12) : Ui.round(Ui.CARD2, 12), 12));
            }
            form.clear();
            form.section();
            Runnable save = () -> {
                Style.save(k, Style.get(k));
                Stage.changed();
                a.refreshPreview();
                form.refresh();
            };
            // Розмір тексту: менше / більше одним дотиком.
            float[] sizes = {4, 5, 6, 7, 7.5f, 8, 8.5f, 9, 10, 11, 12, 13, 14, 16, 18};
            LinearLayout sizeRow = Ui.row(a);
            sizeRow.setGravity(android.view.Gravity.CENTER_VERTICAL);
            sizeRow.setPadding(Ui.dp(14), Ui.dp(6), Ui.dp(10), Ui.dp(6));
            android.widget.TextView sizeLabel = Ui.label(a, "", 15.5f, Ui.TEXT);
            Runnable showSize = () -> sizeLabel.setText(W.t("Розмір тексту") + " · " + trim(Style.get(k).size) + " %");
            showSize.run();
            sizeRow.addView(sizeLabel, Ui.lp(0, Ui.WRAP, 1));
            android.widget.TextView minus = Ui.button(a, "A−", Ui.CARD2, () -> {
                Style cur = Style.get(k);
                for (int i = sizes.length - 1; i >= 0; i--) {
                    if (sizes[i] < cur.size - 0.01f) {
                        cur.size = sizes[i];
                        break;
                    }
                }
                save.run();
                showSize.run();
            });
            android.widget.TextView plus = Ui.button(a, "A+", Ui.CARD2, () -> {
                Style cur = Style.get(k);
                for (float size : sizes) {
                    if (size > cur.size + 0.01f) {
                        cur.size = size;
                        break;
                    }
                }
                save.run();
                showSize.run();
            });
            sizeRow.addView(minus, Ui.lp(Ui.dp(64), Ui.dp(44), 0, 0, 0, 6, 0));
            sizeRow.addView(plus, Ui.lp(Ui.dp(64), Ui.dp(44), 0));
            form.add(sizeRow);
            color(a, form, W.t("Колір тексту"), () -> Style.get(k).textColor, v -> Style.get(k).textColor = v, save);
            form.swatch(R.drawable.ic_image, W.t("Тло") + " · " + kinds[k], () -> Style.get(k), () -> openBackground(a, k, W.t("Тло") + " · " + kinds[k], form::refresh));
            form.swatch(R.drawable.ic_black, W.t("Тло порожнього екрана"), Style::blank, () -> openBackground(a, BLANK_SCREEN, W.t("Тло порожнього екрана"), form::refresh));
            form.row(R.drawable.ic_palette, W.t("Усе про вигляд: шрифт, тінь, вирівнювання…"), () -> "", () -> open(a, k, kinds[k], form::refresh));
        };
        fill[0].run();
        Ui.sheet(a, W.t("Вигляд слайдів"), root);
    }
}
