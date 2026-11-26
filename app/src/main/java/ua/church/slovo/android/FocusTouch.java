package ua.church.slovo.android;

import android.content.Context;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.view.ViewConfiguration;

/// Указка й наближення пальцями — на картці «Зал» у вікні оператора і в залі на весь екран.
///
///  • один палець — указка: світла цятка там, де торкнулися, на всіх виводах;
///  • два пальці щипком — наблизити чи віддалити; двома пальцями ж зсунути;
///  • подвійний дотик — наблизити в це місце або повернути вихідний вигляд.
///
/// У залі на весь екран (`tap` задано) короткий дотик гортає слайди, тож указка
/// з'являється, коли палець рушив або затримався, — інакше кожне гортання
/// блимало б цяткою в залі.
///
/// Точки рахуються в частках кадру зали. Коли на екрані копія «програми» з
/// іншими пропорціями (зал 16:10 на картці 16:9), кадр стоїть з полями — дотик
/// перераховується саме в кадр, і цятка стає там, де палець.
final class FocusTouch implements View.OnTouchListener {

    interface Tap { void tap(float fractionX, float fractionY); }

    private final ScaleGestureDetector scale;
    private final GestureDetector taps;
    private final Tap tap;
    private final int slop;
    private View view;
    private boolean pinching, pointing;
    private float lastX, lastY, downX, downY;

    FocusTouch(Context c) { this(c, null); }

    FocusTouch(Context c, Tap onTap) {
        tap = onTap;
        slop = ViewConfiguration.get(c).getScaledTouchSlop();
        scale = new ScaleGestureDetector(c, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override
            public boolean onScaleBegin(ScaleGestureDetector d) {
                pinching = true;
                lastX = d.getFocusX();
                lastY = d.getFocusY();
                Stage.setPointer(-1f, -1f);
                return true;
            }

            @Override
            public boolean onScale(ScaleGestureDetector d) {
                float[] f = frame();
                float w = Math.max(1, f[2]), h = Math.max(1, f[3]);
                float fx = (d.getFocusX() - f[0]) / w, fy = (d.getFocusY() - f[1]) / h;
                float z = Stage.zoom, next = Math.max(1f, Math.min(6f, z * d.getScaleFactor()));
                // Точка кадру під пальцями лишається під пальцями: і за щипка, і за зсуву.
                float contentX = Stage.zoomX + ((lastX - f[0]) / w - 0.5f) / z, contentY = Stage.zoomY + ((lastY - f[1]) / h - 0.5f) / z;
                Stage.setZoom(next, contentX - (fx - 0.5f) / next, contentY - (fy - 0.5f) / next);
                lastX = d.getFocusX();
                lastY = d.getFocusY();
                return true;
            }
        });
        taps = new GestureDetector(c, new GestureDetector.SimpleOnGestureListener() {
            @Override
            public boolean onDoubleTap(MotionEvent e) {
                if (Stage.zoom > 1.001f) {
                    Stage.resetFocus();
                } else {
                    float z = Prefs.i("zoomStep", 250) / 100f;
                    Stage.setPointer(-1f, -1f);
                    Stage.setZoom(z, fx(e.getX()), fy(e.getY()));
                }
                return true;
            }

            @Override
            public boolean onSingleTapConfirmed(MotionEvent e) {
                if (onTap != null && !pointing) onTap.tap(fx(e.getX()), fy(e.getY()));
                return true;
            }

            @Override
            public void onLongPress(MotionEvent e) {
                // Палець затримався — це указка, не гортання.
                if (pinching || view == null) return;
                pointing = true;
                Stage.setPointer(fx(e.getX()), fy(e.getY()));
            }
        });
        taps.setIsLongpressEnabled(onTap != null);
    }

    /// Де на виді стоїть кадр зали: x, y, ширина, висота.
    private float[] frame() {
        float w = view == null ? 1 : view.getWidth(), h = view == null ? 1 : view.getHeight();
        Program p = Program.get();
        if (p == null || p.width() <= 0 || p.height() <= 0) return new float[] {0, 0, w, h};
        float k = Math.min(w / p.width(), h / p.height());
        float fw = p.width() * k, fh = p.height() * k;
        return new float[] {(w - fw) / 2f, (h - fh) / 2f, fw, fh};
    }

    private float fx(float x) {
        float[] f = frame();
        return Math.max(0f, Math.min(1f, (x - f[0]) / Math.max(1, f[2])));
    }

    private float fy(float y) {
        float[] f = frame();
        return Math.max(0f, Math.min(1f, (y - f[1]) / Math.max(1, f[3])));
    }

    @Override
    public boolean onTouch(View v, MotionEvent e) {
        view = v;
        int action = e.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            downX = e.getX();
            downY = e.getY();
            pinching = false;
            pointing = tap == null;
        }
        scale.onTouchEvent(e);
        taps.onTouchEvent(e);
        if (e.getPointerCount() > 1) pinching = true;
        if (!pinching && !pointing && action == MotionEvent.ACTION_MOVE
            && Math.hypot(e.getX() - downX, e.getY() - downY) > slop) {
            pointing = true;
        }
        if (!pinching && pointing && (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_MOVE)) {
            Stage.setPointer(fx(e.getX()), fy(e.getY()));
        }
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            if (!pinching && pointing) Stage.releasePointer();
        }
        return true;
    }
}
