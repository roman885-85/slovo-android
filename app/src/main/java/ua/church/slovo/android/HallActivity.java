package ua.church.slovo.android;

import android.app.Activity;
import android.graphics.Typeface;
import android.os.Bundle;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/// Зал на весь екран самого пристрою.
///
/// Для телевізора чи приставки з Android (програма стоїть просто на них, а
/// керують з пульта в браузері телефона), для телефона, підключеного кабелем
/// у режимі дублювання, і щоб просто глянути, як виглядає слайд.
///
/// Дотики — як на картці «Зал»: палець веде указку, щипок наближає, подвійний
/// дотик наближає в точку чи повертає вихідний вигляд; ще короткий дотик у
/// правій половині — далі, у лівій — назад. Після будь-якого дотику на кілька
/// секунд з'являється смужка з «Вийти» й «Вихідний вигляд» і сама ховається
/// (на телевізорі її не видно людям). «Назад» теж виходить.
public final class HallActivity extends Activity implements Stage.FocusListener {

    private View hall;
    private LinearLayout bar;
    private TextView unzoom;
    private final Runnable hideBar = () -> bar.animate().alpha(0f).setDuration(250).withEndAction(() -> bar.setVisibility(View.GONE)).start();

    /// Той самий масштаб інтерфейсу, що й у головному вікні: Ui.dp спільний для обох вікон.
    @Override
    protected void attachBaseContext(android.content.Context base) {
        super.attachBaseContext(base);
        android.content.res.Configuration change = UiScale.override(base);
        if (change != null) applyOverrideConfiguration(change);
    }

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        Ui.init(this);
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(0xFF000000);
        // Копія кадру «програми» з відеокарти; без неї — свій зал, як раніше.
        hall = Program.get() != null ? new Program.Screen(this) : new HallLayout(this, HallLayout.FULLSCREEN);
        root.addView(hall, Ui.fill());
        View pad = new View(this);
        FocusTouch touch = new FocusTouch(this, (x, y) -> {
            MainActivity m = MainActivity.self;
            if (m != null) m.stepLive(x >= 0.5f ? 1 : -1);
        });
        pad.setOnTouchListener((v, e) -> {
            // Смужка видна, поки палець на екрані, і ще 3 с після того.
            if (e.getActionMasked() == MotionEvent.ACTION_DOWN || e.getActionMasked() == MotionEvent.ACTION_UP) showBar();
            return touch.onTouch(v, e);
        });
        root.addView(pad, Ui.fill());

        bar = Ui.row(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(Ui.dp(8), Ui.dp(8), Ui.dp(8), Ui.dp(8));
        TextView exit = barButton("✕  " + W.t("Вийти"));
        exit.setOnClickListener(v -> finish());
        unzoom = barButton("↺  " + W.t("Вихідний вигляд"));
        unzoom.setOnClickListener(v -> Stage.resetFocus());
        bar.addView(exit, Ui.lp(Ui.WRAP, Ui.dp(44), 0, 0, 0, 8, 0));
        bar.addView(unzoom, Ui.lp(Ui.WRAP, Ui.dp(44), 0));
        root.addView(bar, new FrameLayout.LayoutParams(Ui.WRAP, Ui.WRAP, Gravity.TOP | Gravity.START));
        setContentView(root);
        immersive();
        onFocus(true);
        showBar();
    }

    private TextView barButton(String text) {
        TextView b = Ui.label(this, text, 14, 0xFFFFFFFF);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setGravity(Gravity.CENTER);
        b.setPadding(Ui.dp(16), 0, Ui.dp(16), 0);
        b.setBackground(Ui.ripple(Ui.round(0xCC1C2230, 22), 22));
        b.setClickable(true);
        b.setFocusable(true);
        return b;
    }

    private void showBar() {
        bar.removeCallbacks(hideBar);
        bar.animate().cancel();
        bar.setVisibility(View.VISIBLE);
        bar.setAlpha(1f);
        bar.postDelayed(hideBar, 3000);
    }

    @Override
    protected void onStart() {
        super.onStart();
        Stage.add((Stage.FocusListener) this);
    }

    @Override
    protected void onStop() {
        Stage.remove((Stage.FocusListener) this);
        super.onStop();
    }

    @Override
    public void onFocus(boolean zoomChanged) {
        if (zoomChanged) unzoom.setVisibility(Stage.zoom > 1.001f ? View.VISIBLE : View.GONE);
    }

    @SuppressWarnings("deprecation")
    private void immersive() {
        hall.setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
            | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
            | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
    }

    @Override
    public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        if (focused) immersive();
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        MainActivity m = MainActivity.self;
        if (m != null && e.getAction() == KeyEvent.ACTION_DOWN) {
            switch (e.getKeyCode()) {
                case KeyEvent.KEYCODE_DPAD_RIGHT:
                case KeyEvent.KEYCODE_DPAD_DOWN:
                case KeyEvent.KEYCODE_DPAD_CENTER:
                case KeyEvent.KEYCODE_ENTER:
                case KeyEvent.KEYCODE_SPACE:
                    m.stepLive(1);
                    return true;
                case KeyEvent.KEYCODE_DPAD_LEFT:
                case KeyEvent.KEYCODE_DPAD_UP:
                    m.stepLive(-1);
                    return true;
                default:
                    if (m.handleKey(e.getKeyCode(), false)) return true;
                    break;
            }
        }
        return super.dispatchKeyEvent(e);
    }
}
