package ua.church.slovo.android;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Typeface;
import android.os.Build;
import android.view.Gravity;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/// «Відкрити в браузері»: як дивитися зал і керувати «Словом» з будь-якого
/// пристрою — телевізора, комп'ютера, планшета, — просто набравши адресу
/// телефона в браузері. Нічого ставити не треба.
///
/// Сторінка показує адресу великими літерами (з ім'ям — не змінюється, і
/// цифрову — для старих пристроїв) і QR-код: планшет чи телефон відкриває
/// її наведенням камери. Через браузер приходить усе, що бачить зал: слайди
/// з ефектами, фото, відео й YouTube зі звуком, звук під слайдом, титри,
/// указка й наближення.
final class WebAccess {

    private WebAccess() { }

    /// Адреса сторінки зали коротко (для підпису в меню); порожньо — немає мережі.
    static String summary() {
        String byName = Names.host().isEmpty() ? "" : "http://" + Names.host() + ":" + Server.port();
        String byIp = Server.ip().isEmpty() ? "" : "http://" + Server.ip() + ":" + Server.port();
        if (byIp.isEmpty()) return W.t("пристрій не в мережі — підключіться до Wi-Fi");
        return byName.isEmpty() ? byIp : byIp + "  ·  " + byName;
    }

    static void open(MainActivity a) {
        LinearLayout box = Ui.col(a);
        box.setPadding(Ui.dp(16), Ui.dp(4), Ui.dp(16), Ui.dp(28));
        String ip = Server.ip();
        if (ip.isEmpty() || Server.port() == 0) {
            box.addView(Ui.empty(a, R.drawable.ic_link, W.t("Пристрій не в мережі"),
                W.t("Підключіть телефон до Wi-Fi зали (того самого, що й телевізор чи комп'ютер) — і тут з'явиться адреса."), null, null));
            Ui.page(a, W.t("Відкрити в браузері"), box);
            return;
        }
        String byIp = "http://" + ip + ":" + Server.port();
        String byName = Names.host().isEmpty() ? "" : "http://" + Names.host() + ":" + Server.port();

        TextView lead = Ui.label(a, W.t("У браузері телевізора, комп'ютера чи планшета в тій самій мережі Wi-Fi наберіть адресу:"), 15, Ui.DIM);
        lead.setLineSpacing(Ui.dp(2), 1f);
        box.addView(lead, Ui.lp(Ui.FILL, Ui.WRAP, 0, 0, 4, 0, 10));
        box.addView(address(a, byIp, W.t("цифрова — працює на будь-якому пристрої")));
        if (!byName.isEmpty()) box.addView(address(a, byName, W.t("з ім'ям — не змінюється, коли роутер видасть інші цифри (Windows 10+, Mac, iPhone, нові Android)")));

        // QR — для планшета чи телефона: навести камеру.
        LinearLayout qrCard = Ui.card(a);
        qrCard.setGravity(Gravity.CENTER_HORIZONTAL);
        qrCard.setPadding(Ui.dp(12), Ui.dp(14), Ui.dp(12), Ui.dp(12));
        ImageView qr = new ImageView(a);
        qr.setImageBitmap(bitmap(Qr.encode(byIp + "/"), 8));
        qr.setScaleType(ImageView.ScaleType.FIT_CENTER);
        qrCard.addView(qr, Ui.lp(Ui.dp(200), Ui.dp(200), 0));
        TextView qrNote = Ui.label(a, W.t("Планшет чи телефон: наведіть камеру на код — відкриється зал."), 13, Ui.DIM);
        qrNote.setGravity(Gravity.CENTER);
        qrCard.addView(qrNote, Ui.lp(Ui.FILL, Ui.WRAP, 0, 0, 8, 0, 0));
        box.addView(qrCard, Ui.lp(Ui.FILL, Ui.WRAP, 0, 0, 12, 0, 12));

        LinearLayout buttons = Ui.row(a);
        buttons.addView(Ui.button(a, R.drawable.ic_copy, W.t("Скопіювати"), Ui.CARD2, () -> copy(a, byIp + "/")), Ui.lp(0, Ui.dp(48), 1, 0, 0, 4, 0));
        buttons.addView(Ui.button(a, R.drawable.ic_share, W.t("Надіслати"), Ui.CARD2, () -> a.startActivity(Intent.createChooser(
            new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, W.t("Зал «Слова»:") + " " + byIp + "/"
                + (byName.isEmpty() ? "" : "\n" + byName + "/") + "\n" + W.t("Пульт:") + " " + byIp + "/remote"), W.t("Надіслати адресу")))),
            Ui.lp(0, Ui.dp(48), 1, 4, 0, 0, 0));
        box.addView(buttons);

        Form f = new Form(a);
        f.box.setPadding(0, 0, 0, 0);
        f.heading(W.t("Що відкривається"));
        f.entry(R.drawable.ic_fullscreen, W.t("Зал") + " — " + byIp + "/", () -> W.t("Те, що бачить зал: слайди з ефектами, фото, відео й YouTube, звук під слайдом, титри, указка й наближення. Дотик чи «OK» на пульті телевізора — на весь екран і зі звуком."), () -> copy(a, byIp + "/"));
        f.entry(R.drawable.ic_copy, W.t("Пульт") + " — " + byIp + "/remote", () -> W.t("Керувати показом з іншого телефона чи планшета: далі, назад, показати, сховати, указка."), () -> copy(a, byIp + "/remote"));
        f.entry(R.drawable.ic_media, W.t("Для програм трансляції"), () -> W.t("OBS: джерело «Браузер» з адресою зали; потоки RTSP, SRT, HLS — у «Виводи» → «Потік H.264»."), null);
        f.note(W.t("Пристрій з браузером має бути в тій самій мережі, що й телефон. Гостьовий Wi-Fi часто не пускає пристрої один до одного. Звук браузер вмикає лише після дотику — так заведено в усіх браузерах."));
        box.addView(f.box);

        ScrollView scroll = new ScrollView(a);
        scroll.addView(box);
        Ui.page(a, W.t("Відкрити в браузері"), scroll);
    }

    /// Адреса великими літерами; дотик — скопіювати.
    private static LinearLayout address(MainActivity a, String url, String note) {
        LinearLayout card = Ui.card(a);
        card.setPadding(Ui.dp(14), Ui.dp(12), Ui.dp(14), Ui.dp(12));
        TextView big = Ui.label(a, url.replace("http://", ""), 23, Ui.TEXT);
        big.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
        big.setTextIsSelectable(false);
        card.addView(big);
        TextView small = Ui.label(a, note, 12.5f, Ui.DIM);
        card.addView(small, Ui.lp(Ui.FILL, Ui.WRAP, 0, 0, 3, 0, 0));
        card.setClickable(true);
        // Передній план у LinearLayout є лише з Android 6 (View.setForeground — API 23; на Android 5 виклик
        // валив програму, щойно відкривали «Відкрити в браузері»). Там хвиля дотику лягає поверх тла картки.
        if (Build.VERSION.SDK_INT >= 23) card.setForeground(Ui.pressable(0x00000000, 16));
        else card.setBackground(Ui.ripple(Ui.round(Ui.CARD, 16), 16));
        card.setOnClickListener(v -> copy(a, url + "/"));
        LinearLayout wrap = Ui.col(a);
        wrap.addView(card, Ui.lp(Ui.FILL, Ui.WRAP, 0, 0, 0, 0, 8));
        return wrap;
    }

    private static void copy(Context c, String text) {
        ClipboardManager cm = (ClipboardManager) c.getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("Slovo", text));
        Ui.toast(c, W.f("Скопійовано: %s", text));
    }

    /// Модулі QR — у картинку з білим полем навколо (камери без поля код не бачать).
    static Bitmap bitmap(boolean[][] m, int scale) {
        if (m == null) return Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888);
        int quiet = 4, side = (m.length + quiet * 2) * scale;
        int[] px = new int[side * side];
        for (int y = 0; y < side; y++) {
            for (int x = 0; x < side; x++) {
                int mx = x / scale - quiet, my = y / scale - quiet;
                boolean on = mx >= 0 && my >= 0 && mx < m.length && my < m.length && m[my][mx];
                px[y * side + x] = on ? 0xFF000000 : 0xFFFFFFFF;
            }
        }
        return Bitmap.createBitmap(px, side, side, Bitmap.Config.ARGB_8888);
    }
}
