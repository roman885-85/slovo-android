package ua.church.slovo.apitest;

import android.content.Context;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.widget.FrameLayout;
import android.widget.LinearLayout;

/**
 * Зразок для самоперевірки tools/check-api.py (у програму не входить, збирається лише сценарієм
 * tools/check-api-test.py для мінімуму API 21).
 *
 * Позначка наприкінці рядка каже, що мусить показати перевірка саме про цей рядок:
 * «✗» — виклик без перевірки версії, «✓» — виклик за перевіркою. Рядок без позначки не має
 * згадуватись узагалі. Один випадок — один метод.
 */
public class Sample {
    static boolean flag;

    // MARK: Що взагалі знаходиться

    static void method(LinearLayout v, Drawable d) {
        v.setForeground(d); // ✗
    }

    /// У FrameLayout цей самий метод є з API 1 — не згадувати.
    static void oldMethod(FrameLayout v, Drawable d) {
        v.setForeground(d);
    }

    static Object constructor() throws Exception {
        return new android.media.ExifInterface((java.io.InputStream) null); // ✗
    }

    static Object oldConstructor() throws Exception {
        return new android.media.ExifInterface("x");
    }

    static Object field(android.content.pm.PackageInfo p) {
        return p.signingInfo; // ✗
    }

    static boolean type(Object o) {
        return o instanceof android.graphics.drawable.Icon; // ✗
    }

    static Object lambdaType() {
        java.util.function.Consumer<String> c = s -> flag = true; // ✗
        return c;
    }

    static Runnable methodReference(LinearLayout v) {
        return v::cancelDragAndDrop; // ✗
    }

    static void caught(Runnable r) {
        try {
            r.run(); // ✗
        } catch (java.io.UncheckedIOException e) {
            flag = true;
        }
    }

    // MARK: Успадковане через свої класи

    static class Own extends LinearLayout {
        Own(Context c) { super(c); }

        void inside(Drawable d) {
            setForeground(d); // ✗
        }
    }

    static void onOwn(Own o, Drawable d) {
        o.setForeground(d); // ✗
    }

    static class Overrides extends LinearLayout {
        Overrides(Context c) { super(c); }

        @Override
        public void setForeground(Drawable d) {
            flag = true;
        }

        void viaSuper(Drawable d) {
            super.setForeground(d); // ✗
        }
    }

    /// Метод перевизначено в нашому класі — викликається наш, не згадувати.
    static void onOverrides(Overrides o, Drawable d) {
        o.setForeground(d);
    }

    static class Deeper extends Overrides {
        Deeper(Context c) { super(c); }

        void inside(Drawable d) {
            setForeground(d);
        }
    }

    /// Клас, якого на старому Android немає серед предків, — окремий рядок «клас успадковує».
    static class NewParent extends android.media.AudioDeviceCallback { // ✗
    }

    // MARK: Перевірка версії

    static void guarded(LinearLayout v, Drawable d) {
        if (Build.VERSION.SDK_INT >= 23) v.setForeground(d); // ✓
    }

    static void greater(LinearLayout v, Drawable d) {
        if (Build.VERSION.SDK_INT > 22) v.setForeground(d); // ✓
    }

    static void reversed(LinearLayout v, Drawable d) {
        if (23 <= Build.VERSION.SDK_INT) v.setForeground(d); // ✓
    }

    static void equal(LinearLayout v, Drawable d) {
        if (Build.VERSION.SDK_INT == 23) v.setForeground(d); // ✓
    }

    static void earlyReturn(LinearLayout v, Drawable d) {
        if (Build.VERSION.SDK_INT < 23) return;
        v.setForeground(d); // ✓
    }

    static void elseBranch(LinearLayout v, Drawable d) {
        if (Build.VERSION.SDK_INT < 23) flag = true;
        else v.setForeground(d); // ✓
    }

    static void both(LinearLayout v, Drawable d) {
        if (Build.VERSION.SDK_INT >= 23 && flag) v.setForeground(d); // ✓
    }

    static Object ternary(LinearLayout v) {
        return Build.VERSION.SDK_INT >= 23 ? v.getForeground() : null; // ✓
    }

    static void loop(LinearLayout[] all, Drawable d) {
        for (LinearLayout v : all) {
            if (Build.VERSION.SDK_INT < 23) continue;
            v.setForeground(d); // ✓
        }
    }

    static void switched(int x, LinearLayout v, Drawable d) {
        switch (x) {
            case 0:
                flag = true;
                break;
            case 1:
                if (Build.VERSION.SDK_INT >= 23) v.setForeground(d); // ✓
                break;
            case 2:
                v.setForeground(d); // ✗
                break;
            default:
                break;
        }
    }

    // MARK: Перевірка є, але не рятує

    static void smallerNumber(LinearLayout v, Drawable d) {
        if (Build.VERSION.SDK_INT >= 22) v.setForeground(d); // ✗
    }

    static void wrongBranch(LinearLayout v, Drawable d) {
        if (Build.VERSION.SDK_INT < 23) v.setForeground(d); // ✗
    }

    static void either(LinearLayout v, Drawable d) {
        if (Build.VERSION.SDK_INT >= 23 || flag) v.setForeground(d); // ✗
    }

    static void afterBlock(LinearLayout v, Drawable d) {
        if (Build.VERSION.SDK_INT >= 23) flag = true;
        v.setForeground(d); // ✗
    }

    /// Перевірку, сховану в змінну, сценарій не бачить — її треба писати прямо.
    static void viaVariable(LinearLayout v, Drawable d) {
        boolean modern = Build.VERSION.SDK_INT >= 23;
        if (modern) v.setForeground(d); // ✗
    }

    static void handler(LinearLayout v, Drawable d) {
        try {
            if (Build.VERSION.SDK_INT >= 23) v.setForeground(d); // ✓
            flag = true;
        } catch (RuntimeException e) {
            v.setForeground(d); // ✗
        }
    }

    // MARK: Перевірка в місці виклику

    static void callsHelper(LinearLayout v, Drawable d) {
        if (Build.VERSION.SDK_INT >= 23) helper(v, d);
    }

    private static void helper(LinearLayout v, Drawable d) {
        v.setForeground(d); // ✓
        deeper(v);
    }

    private static void deeper(LinearLayout v) {
        v.getForeground(); // ✓
    }

    static void callsLeaky(LinearLayout v, Drawable d) {
        if (Build.VERSION.SDK_INT >= 23) leaky(v, d);
        else if (flag) leaky(v, d);
    }

    private static void leaky(LinearLayout v, Drawable d) {
        v.setForeground(d); // ✗
    }

    /// Не приватний метод може викликати будь-хто — перевірка в одному з місць виклику не рахується.
    static void callsOpen(LinearLayout v, Drawable d) {
        if (Build.VERSION.SDK_INT >= 23) open(v, d);
    }

    static void open(LinearLayout v, Drawable d) {
        v.setForeground(d); // ✗
    }

    static void lambdaGuarded(LinearLayout v, Drawable d) {
        if (Build.VERSION.SDK_INT >= 23) v.post(() -> v.setForeground(d)); // ✓
    }

    static void lambdaOpen(LinearLayout v, Drawable d) {
        v.post(() -> v.setForeground(d)); // ✗
    }

    /// Безіменний клас за перевіркою: його метод відкритий, тож рахується з мінімуму (обережно, із запасом).
    static void anonymous(LinearLayout v, Drawable d) {
        if (Build.VERSION.SDK_INT >= 23) {
            v.post(new Runnable() {
                @Override
                public void run() {
                    v.setForeground(d); // ✗
                }
            });
        }
    }
}
