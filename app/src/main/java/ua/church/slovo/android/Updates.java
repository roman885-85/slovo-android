package ua.church.slovo.android;

import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/// Оновлення програми з GitHub — з відкритого сховища roman885-85/slovo-android (вкладка Releases).
///
/// Як і «Слово» для комп'ютера: програма сама питає про нову версію під час запуску (якщо від минулої перевірки
/// минула година) і кожні 3 години, поки відкрита; вимикається в «Налаштування» → «Про програму». Нова версія —
/// смужка вгорі головного екрана, нічого не перекриває (служба йде далі). Дотик — що нового й кнопки: «Оновити
/// зараз», «Пізніше» (про ту саму версію — не раніше ніж за добу), «Пропустити цю версію». З меню — питає завжди.
///
/// Пакет завантажується з GitHub, перевіряється (та сама програма, та сама версія, той самий підпис) і ставиться
/// системним встановлювачем Android (PackageInstaller): Android сам питає «Оновити?», налаштування й модулі
/// лишаються. Уперше Android попросить дозволити «Слову» встановлювати програми — програма відкриє цей перемикач.
final class Updates {

    private Updates() { }

    static final String REPO = "roman885-85/slovo-android";
    static final String PAGE = "https://github.com/" + REPO + "/releases/latest";
    private static final String API = "https://api.github.com/repos/" + REPO + "/releases/latest";
    private static final String ACTION = "ua.church.slovo.android.UPDATE_STATUS";
    private static final long HOUR = 3600_000L, EVERY = 3 * HOUR, LATER = 24 * HOUR;

    /// Випуск на GitHub.
    static final class Release {
        String version = "", notes = "", apk = "", page = PAGE;
        long size;
    }

    /// Новіша за встановлену версія (якщо знайдено).
    static volatile Release found;
    /// Що сталося під час останньої перевірки — для «Про програму» і звіту.
    static volatile String state = "";
    private static volatile boolean busy;
    private static BroadcastReceiver receiver;

    /// Перевіряти самостійно (типово так).
    static boolean auto() { return Prefs.b("updateAuto", true); }

    /// Звідки брати відомості про випуск: GitHub (для стенда — свою адресу, `prefs:updateApi=…`).
    private static String api() {
        String own = Prefs.s("updateApi", "");
        return own.isEmpty() ? API : own;
    }

    // MARK: Перевірка

    /// Під час запуску й щогодини таймером головного екрана: перевірити, якщо пора (і якщо не вимкнено).
    static void tick(MainActivity a) {
        if (!auto() || busy) return;
        long last = Prefs.l("updateChecked", 0), now = System.currentTimeMillis();
        boolean first = !startedThisRun;
        startedThisRun = true;
        // Під час запуску — якщо минула година; поки відкрита — кожні 3 години.
        if (now - last < (first ? HOUR : EVERY) && now >= last) return;
        check(a, false);
    }

    private static boolean startedThisRun;

    /// Перевірити зараз. `manual` — з меню: сказати результат і показати навіть відкладену чи пропущену версію.
    static void check(MainActivity a, boolean manual) {
        if (busy) return;
        busy = true;
        if (manual) a.status(W.t("Перевіряю оновлення…"));
        new Thread(() -> {
            Release r = null;
            String problem = "";
            try {
                r = latest();
            } catch (Exception e) {
                problem = String.valueOf(e.getMessage());
            }
            Release got = r;
            String error = problem;
            a.main.post(() -> {
                busy = false;
                Prefs.put("updateChecked", System.currentTimeMillis());
                if (manual) a.status("");
                if (got == null) {
                    state = W.t("не вдалося перевірити: ") + error;
                    if (manual) Ui.info(a, W.t("Оновлення"), state + "\n\n" + W.t("Перевірте інтернет або завантажте нову версію вручну:") + "\n" + PAGE);
                    return;
                }
                boolean newer = compare(got.version, App.version()) > 0 && !got.apk.isEmpty();
                found = newer ? got : null;
                state = newer ? W.f("є нова версія %s", got.version) : W.f("встановлено найновішу (%s)", App.version());
                android.util.Log.i("SlovoUpdate", "перевірка: на GitHub " + got.version + ", тут " + App.version() + (newer ? " — є новіша" : ""));
                a.showUpdate(shouldOffer(got, manual) ? found : null);
                if (manual && !newer) Ui.toast(a, W.f("Встановлено найновішу версію (%s)", App.version()));
                if (manual && newer) offer(a, got);
            });
        }, "slovo-update").start();
    }

    /// Чи показувати смужку: нова, не пропущена й не відкладена (з меню — завжди).
    private static boolean shouldOffer(Release r, boolean manual) {
        if (compare(r.version, App.version()) <= 0 || r.apk.isEmpty()) return false;
        if (manual) return true;
        if (r.version.equals(Prefs.s("updateSkip", ""))) return false;
        return System.currentTimeMillis() >= Prefs.l("updateLater." + r.version, 0);
    }

    /// Останній випуск з GitHub: версія (з назви мітки «v1.2.3»), що нового, адреса пакета для Android.
    static Release latest() throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(api()).openConnection();
        c.setConnectTimeout(12000);
        c.setReadTimeout(20000);
        c.setRequestProperty("Accept", "application/vnd.github+json");
        c.setRequestProperty("User-Agent", "Slovo-Android/" + App.version());
        int code = c.getResponseCode();
        String body;
        try (InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream()) {
            body = in == null ? "" : new String(ModuleReaders.readAll(in), StandardCharsets.UTF_8);
        } finally {
            c.disconnect();
        }
        if (code == 404) throw new Exception(W.t("на GitHub ще немає випусків"));
        if (code == 403 || code == 429) throw new Exception(W.t("GitHub просить зачекати (забагато запитів) — спробую пізніше"));
        if (code != 200) throw new Exception(W.f("GitHub відповів %d", code));
        JSONObject o = new JSONObject(body);
        Release r = new Release();
        r.version = o.optString("tag_name").replaceFirst("^[vV]", "").trim();
        r.notes = o.optString("body").trim();
        r.page = o.optString("html_url", PAGE);
        JSONArray assets = o.optJSONArray("assets");
        for (int i = 0; assets != null && i < assets.length(); i++) {
            JSONObject f = assets.getJSONObject(i);
            String name = f.optString("name").toLowerCase(java.util.Locale.ROOT);
            if (name.endsWith(".apk")) {
                r.apk = f.optString("browser_download_url");
                r.size = f.optLong("size");
                break;
            }
        }
        if (r.version.isEmpty()) throw new Exception(W.t("у випуску немає номера версії"));
        return r;
    }

    /// Порівняти версії «1.2.10» і «1.2.9» за числами (не за буквами).
    static int compare(String x, String y) {
        String[] a = x.split("[^0-9]+"), b = y.split("[^0-9]+");
        for (int i = 0; i < Math.max(a.length, b.length); i++) {
            long p = i < a.length && !a[i].isEmpty() ? Long.parseLong(a[i]) : 0, q = i < b.length && !b[i].isEmpty() ? Long.parseLong(b[i]) : 0;
            if (p != q) return p < q ? -1 : 1;
        }
        return 0;
    }

    // MARK: Пропозиція

    /// Що нового й кнопки.
    static void offer(MainActivity a, Release r) {
        String notes = r.notes.length() > 2500 ? r.notes.substring(0, 2500) + "…" : r.notes;
        String text = W.f("Нова версія %s (зараз %s).", r.version, App.version())
            + (r.size > 0 ? " " + W.f("Розмір — %d МБ.", Math.max(1, Math.round(r.size / 1048576f))) : "")
            + "\n\n" + W.t("Налаштування, модулі, план і бібліотека лишаються. Під час оновлення програма закриється на кілька секунд — краще не під час служіння.")
            + "\n\n" + W.t("Google Play Protect може запропонувати перевірити програму, бо її немає в Play Маркеті: «Докладніше» → «Установити без перевірки» (або «Перевірити» — тоді пакет піде на перевірку в Google).")
            + (notes.isEmpty() ? "" : "\n\n" + W.t("Що нового:") + "\n" + notes.replace("\r", ""));
        String[] actions = {W.t("Оновити зараз"), W.t("Пізніше"), W.t("Пропустити цю версію"), W.t("Відкрити сторінку випуску")};
        Ui.menu(a, W.t("Оновлення «Слова»"), text, actions, i -> {
            if (i == 0) {
                install(a, r);
            } else if (i == 1) {
                Prefs.put("updateLater." + r.version, System.currentTimeMillis() + LATER);
                a.showUpdate(null);
            } else if (i == 2) {
                Prefs.put("updateSkip", r.version);
                a.showUpdate(null);
            } else {
                try {
                    a.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(r.page)));
                } catch (Exception e) {
                    Ui.info(a, W.t("Оновлення"), r.page);
                }
            }
        });
    }

    // MARK: Встановлення

    /// Завантажити, перевірити й передати системному встановлювачу.
    static void install(MainActivity a, Release r) {
        if (busy) return;
        if (Build.VERSION.SDK_INT >= 26 && !a.getPackageManager().canRequestPackageInstalls()) {
            Ui.confirm(a, W.t("Android має дозволити «Слову» встановлювати оновлення. Відкрити цей перемикач? Увімкніть його й поверніться — і натисніть «Оновити» ще раз."), () -> {
                try {
                    a.startActivity(new Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + a.getPackageName())));
                } catch (Exception e) {
                    Ui.info(a, W.t("Оновлення"), W.t("Відкрийте налаштування Android → Програми → «Слово» → «Встановлення невідомих програм» і дозвольте."));
                }
            });
            return;
        }
        busy = true;
        a.status(W.f("Оновлення %s: завантажую…", r.version));
        new Thread(() -> {
            String problem = "";
            File apk = new File(new File(a.getCacheDir(), "update"), "Slovo-Android-" + r.version.replaceAll("[^0-9A-Za-z.]", "") + ".apk");
            try {
                //noinspection ResultOfMethodCallIgnored
                apk.getParentFile().mkdirs();
                Modules.download(r.apk, apk, note -> a.main.post(() -> a.status(W.f("Оновлення %s: ", r.version) + note)), r.size);
                verify(a, apk, r.version);
                a.main.post(() -> a.status(W.f("Оновлення %s: передаю встановлювачу Android…", r.version)));
                commit(a, apk);
            } catch (Exception e) {
                problem = String.valueOf(e.getMessage());
                //noinspection ResultOfMethodCallIgnored
                apk.delete();
            }
            String error = problem;
            a.main.post(() -> {
                busy = false;
                a.status("");
                if (!error.isEmpty()) {
                    state = W.t("оновлення не вдалося: ") + error;
                    Ui.info(a, W.t("Оновлення"), state + "\n\n" + W.t("Можна завантажити пакет вручну:") + "\n" + r.page);
                }
            });
        }, "slovo-update-install").start();
    }

    /// Пакет — та сама програма, тієї самої версії й з тим самим підписом (чужий чи пошкоджений не ставимо).
    @SuppressWarnings("deprecation")
    private static void verify(Context c, File apk, String version) throws Exception {
        PackageManager pm = c.getPackageManager();
        int flags = Build.VERSION.SDK_INT >= 28 ? PackageManager.GET_SIGNING_CERTIFICATES : PackageManager.GET_SIGNATURES;
        PackageInfo got = pm.getPackageArchiveInfo(apk.getPath(), flags);
        if (got == null) throw new Exception(W.t("завантажений файл — не пакет Android (пошкоджено?)"));
        if (!c.getPackageName().equals(got.packageName)) throw new Exception(W.t("у пакеті інша програма"));
        if (compare(got.versionName == null ? "" : got.versionName, version) != 0) {
            throw new Exception(W.f("у пакеті версія %s, а не %s", got.versionName, version));
        }
        if (Build.VERSION.SDK_INT >= 28) {
            PackageInfo mine = pm.getPackageInfo(c.getPackageName(), PackageManager.GET_SIGNING_CERTIFICATES);
            if (got.signingInfo != null && mine.signingInfo != null
                && !Arrays.equals(got.signingInfo.getApkContentsSigners(), mine.signingInfo.getApkContentsSigners())) {
                throw new Exception(W.t("пакет підписано іншим ключем — його не можна поставити поверх цієї програми"));
            }
        }
    }

    /// Передати пакет системному встановлювачу (Android сам спитає «Оновити?»).
    private static void commit(MainActivity a, File apk) throws Exception {
        listen(a);
        PackageInstaller installer = a.getPackageManager().getPackageInstaller();
        PackageInstaller.SessionParams params = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        params.setAppPackageName(a.getPackageName());
        params.setSize(apk.length());
        int id = installer.createSession(params);
        try (PackageInstaller.Session session = installer.openSession(id)) {
            try (InputStream in = new FileInputStream(apk); OutputStream out = session.openWrite("slovo.apk", 0, apk.length())) {
                byte[] buffer = new byte[65536];
                int n;
                while ((n = in.read(buffer)) > 0) out.write(buffer, 0, n);
                session.fsync(out);
            }
            // FLAG_MUTABLE (Android 12+): встановлювач дописує в намір стан і вікно підтвердження.
            int mutable = Build.VERSION.SDK_INT >= 31 ? 0x02000000 : 0;
            PendingIntent done = PendingIntent.getBroadcast(a, id, new Intent(ACTION).setPackage(a.getPackageName()),
                PendingIntent.FLAG_UPDATE_CURRENT | mutable);
            session.commit(done.getIntentSender());
        }
    }

    /// Відповіді встановлювача: «потрібне підтвердження людини» — показати його вікно; помилка — сказати.
    private static synchronized void listen(MainActivity a) {
        if (receiver != null) return;
        Context app = a.getApplicationContext();
        receiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                int status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, -999);
                String message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
                android.util.Log.i("SlovoUpdate", "встановлювач: стан " + status + (message == null ? "" : " · " + message));
                if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
                    Intent confirm = intent.getParcelableExtra(Intent.EXTRA_INTENT);
                    if (confirm != null) {
                        confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                        try {
                            context.startActivity(confirm);
                        } catch (Exception e) {
                            state = W.t("оновлення не вдалося: ") + e.getMessage();
                        }
                    }
                } else if (status != PackageInstaller.STATUS_SUCCESS) {
                    state = W.t("оновлення не встановлено: ") + (message == null ? String.valueOf(status) : message);
                    Ui.toast(context, state);
                }
            }
        };
        IntentFilter filter = new IntentFilter(ACTION);
        if (Build.VERSION.SDK_INT >= 33) app.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED);
        else app.registerReceiver(receiver, filter);
    }
}
