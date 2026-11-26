package ua.church.slovo.android;

import android.app.Application;

import java.io.File;

/// Програма в цілому: запускає те, що живе довше за вікно, — налаштування,
/// бібліотеку перекладів і пісенників, програвач і веб-сервер.
public final class App extends Application {

    static App I;
    static Library library;

    @Override
    public void onCreate() {
        super.onCreate();
        I = this;
        Prefs.init(this);
        Ui.init(this);
        W.init();
        Images.init(this);
        Media.I.init(this);
        library = new Library(this);
        Server.start(this);
    }

    static String version() {
        try {
            return I.getPackageManager().getPackageInfo(I.getPackageName(), 0).versionName;
        } catch (Exception e) {
            return "?";
        }
    }

    /// Тека даних програми: плани, тексти, завантажені модулі.
    static File dir(String name) {
        File f = new File(I.getFilesDir(), name);
        //noinspection ResultOfMethodCallIgnored
        f.mkdirs();
        return f;
    }
}
