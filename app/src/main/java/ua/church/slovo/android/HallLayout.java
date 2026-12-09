package ua.church.slovo.android;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Color;
import android.graphics.SurfaceTexture;
import android.view.Gravity;
import android.view.Surface;
import android.view.TextureView;
import android.view.View;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;

import java.util.ArrayList;

/// Зал: шар відео, шар YouTube, поверх — кадр слайда, титри й указка.
///
/// Зазвичай зал один — «програма» (Program.java) на невидимому екрані, а всі
/// виводи (екран по кабелю, монітор у вікні, зал на весь екран, потік H.264,
/// NDI) показують копію її кадру з відеокарти. Коли відеокарта програми не
/// дала, кожен вивід малює свій зал, як раніше: звук і відео грає лише один —
/// «головний», найстарший за рангом, а решта показують копію кадрів відео.
@SuppressLint("ViewConstructor")
final class HallLayout extends FrameLayout implements Stage.Listener, Stage.FocusListener, TextureView.SurfaceTextureListener {

    /// Ранг: зовнішній екран головніший за показ на весь екран, той — за потік H.264, а потік — за монітор у вікні.
    /// Головний вивід грає відео сам; решта показують його копію (дзеркало кадрів).
    static final int MONITOR = 1, STREAM = 2, FULLSCREEN = 3, EXTERNAL = 4, PROGRAM = 5;
    /// Зал без фону на другому невидимому екрані «програми» (Program.java): лише слайди, титри, указка й наближення
    /// на рівному кольорі — для виводів, де вибрано «Без фону». Відео тут немає: його «програма» бере з основного кадру.
    /// У виборі головного виводу не бере участі.
    static final int KEYED = 6;

    private static final ArrayList<HallLayout> all = new ArrayList<>();
    private static final ArrayList<HallLayout> keyedAll = new ArrayList<>();
    private static HallLayout primary;

    final int rank;
    final HallView slides;
    /// Усі шари зали разом: наближення зсуває й розтягує цю рамку цілком.
    private final FrameLayout box;
    private final PointerView pointer;
    private final CaptionView caption;
    private TextureView video;
    private Surface surface;
    private WebView web;
    private String webVideo = "";
    private boolean attached;
    /// Копія відео головного виводу — коли цей вивід не головний.
    private android.widget.ImageView mirror;
    private android.graphics.Bitmap mirrorFrame;
    private boolean mirroring;
    private final Runnable mirrorTick = this::mirrorTick;

    HallLayout(Context context, int rank) {
        super(context);
        this.rank = rank;
        setBackgroundColor(Color.BLACK);
        box = new FrameLayout(context);
        addView(box, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        slides = new HallView(context);
        box.addView(slides, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        caption = new CaptionView(context);
        addView(caption, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        pointer = new PointerView(context);
        addView(pointer, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        applyKeyedHere();
    }

    // MARK: Без фону

    /// Чи малювати цей зал без фону: другий екран «програми» — завжди; потік без «програми» — за «Без фону» потоку;
    /// екрани без «програми» (кабель, на весь екран, монітор) — за «Без фону» зали; сама «програма» — завжди з фоном.
    private boolean keyedNow() {
        switch (rank) {
            case KEYED: return true;
            case PROGRAM: return false;
            case STREAM: return Keying.on(Keying.LIVE);
            default: return Keying.on(Keying.HALL);
        }
    }

    private void applyKeyedHere() {
        boolean k = keyedNow();
        setBackgroundColor(k ? Keying.color() : Color.BLACK);
        if (slides.keyed != k) {
            slides.keyed = k;
            slides.redraw();
        }
    }

    /// «Без фону» чи колір змінили — застосувати до всіх залів. Лише з головного потоку.
    static void applyKeyed() {
        for (HallLayout h : new ArrayList<>(all)) h.applyKeyedHere();
        for (HallLayout h : new ArrayList<>(keyedAll)) h.applyKeyedHere();
    }

    // MARK: Указка й наближення

    @Override
    public void onFocus(boolean zoomChanged) {
        if (zoomChanged) applyZoom(true);
        pointer.invalidate();
        caption.check();
    }

    /// Титри поверх картинки (Stage.caption): над слайдом і відео, не наближуються.
    private static final class CaptionView extends View {
        private int drawnSeq = -1;

        CaptionView(Context c) { super(c); }

        void check() {
            if (drawnSeq != Stage.captionSeq) invalidate();
        }

        @Override
        protected void onDraw(android.graphics.Canvas c) {
            drawnSeq = Stage.captionSeq;
            Render.caption(c, getWidth(), getHeight(), Stage.visibleCaption());
        }
    }

    /// Розтягнути й зсунути шари зали під наближення; `smooth` — плавно, як у «Слові» (0,28 с).
    private void applyZoom(boolean smooth) {
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        float z = Stage.zoom;
        float tx = z <= 1.001f ? 0 : w / 2f - Stage.zoomX * w * z, ty = z <= 1.001f ? 0 : h / 2f - Stage.zoomY * h * z;
        box.setPivotX(0);
        box.setPivotY(0);
        box.animate().cancel();
        if (smooth && isShown()) {
            box.animate().scaleX(z).scaleY(z).translationX(tx).translationY(ty).setDuration(280).start();
        } else {
            box.setScaleX(z);
            box.setScaleY(z);
            box.setTranslationX(tx);
            box.setTranslationY(ty);
        }
    }

    /// Світла цятка указки поверх усіх шарів; розмір не залежить від наближення.
    private static final class PointerView extends View {
        private final android.graphics.Paint paint = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);

        PointerView(Context c) { super(c); }

        @Override
        protected void onDraw(android.graphics.Canvas c) {
            if (Stage.pointX < 0) return;
            drawPointer(c, getWidth(), getHeight(), paint);
        }
    }

    /// Намалювати указку в кадрі заданого розміру (також для кадру мережі).
    static void drawPointer(android.graphics.Canvas c, int w, int h, android.graphics.Paint paint) {
        if (Stage.pointX < 0) return;
        float x = Stage.pointX * w, y = Stage.pointY * h;
        float r = h * (Prefs.i("pointerSize", 2) == 1 ? 0.014f : Prefs.i("pointerSize", 2) == 3 ? 0.034f : 0.022f);
        int color = Prefs.i("pointerColor", 0xFFFF3B30);
        paint.setStyle(android.graphics.Paint.Style.FILL);
        paint.setColor((color & 0x00FFFFFF) | 0x40000000);
        c.drawCircle(x, y, r * 2.1f, paint);
        paint.setColor(color);
        c.drawCircle(x, y, r, paint);
        paint.setStyle(android.graphics.Paint.Style.STROKE);
        paint.setStrokeWidth(Math.max(2f, r * 0.22f));
        paint.setColor(0xFFFFFFFF);
        c.drawCircle(x, y, r, paint);
    }

    static HallLayout primary() { return primary; }

    /// Чи є куди показувати відео, крім маленького монітора у вікні.
    static boolean hasBigHall() { return primary != null && primary.rank > MONITOR; }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        attached = true;
        if (rank == KEYED) {
            keyedAll.add(this);
            Stage.add((Stage.Listener) this);
            Stage.add((Stage.FocusListener) this);
            applyKeyedHere();
            sync();
            return;
        }
        all.add(this);
        Stage.add((Stage.Listener) this);
        Stage.add((Stage.FocusListener) this);
        elect();
    }

    @Override
    protected void onDetachedFromWindow() {
        attached = false;
        if (rank == KEYED) {
            keyedAll.remove(this);
            Stage.remove((Stage.Listener) this);
            Stage.remove((Stage.FocusListener) this);
            super.onDetachedFromWindow();
            return;
        }
        all.remove(this);
        Stage.remove((Stage.Listener) this);
        Stage.remove((Stage.FocusListener) this);
        dropMedia();
        if (web != null) {
            box.removeView(web);
            web.destroy();
            web = null;
        }
        if (primary == this) primary = null;
        elect();
        super.onDetachedFromWindow();
    }

    /// Вибрати головний вивід заново — коли вивід з'явився чи зник.
    private static void elect() {
        HallLayout best = null;
        for (HallLayout h : all) if (best == null || h.rank >= best.rank) best = h;
        if (best == primary) {
            if (primary != null) primary.sync();
            return;
        }
        HallLayout old = primary;
        primary = best;
        if (old != null && old.attached) old.sync();
        if (primary != null) primary.sync();
    }

    @Override
    public void onStage() { sync(); }

    /// Привести шари у відповідність до того, що в залі.
    void sync() {
        if (rank == KEYED) {
            // Відео й YouTube тут немає — на їхньому місці прозоро (колір зали).
            if (slides.overMedia) {
                slides.overMedia = false;
                slides.redraw();
            }
            slides.refresh(true);
            return;
        }
        boolean mine = primary == this;
        Slide s = Stage.shown();
        // Ролик YouTube через yt-dlp — наш програвач, тобто те саме, що відео з файла (Media.streamShown).
        boolean asVideo = s.kind == Slide.VIDEO || Media.streamShown(s);
        // Не головний вивід показує відео копією кадрів головного (вбудований YouTube так не скопіювати — там заглушка).
        boolean mirrored = !mine && asVideo && primary != null;
        boolean over = mine || mirrored;
        if (slides.overMedia != over) {
            slides.overMedia = over;
            slides.redraw();
        }
        setMirroring(mirrored);
        boolean wantVideo = mine && asVideo;
        boolean wantWeb = mine && s.kind == Slide.YOUTUBE && !asVideo;
        if (wantVideo) {
            ensureVideo();
            video.setVisibility(VISIBLE);
            fitVideo();
            if (surface != null) Media.I.setSurface(surface, this);
        } else {
            if (video != null) video.setVisibility(GONE);
            Media.I.releaseSurface(this);
        }
        if (wantWeb) {
            ensureWeb();
            web.setVisibility(VISIBLE);
            if (!s.youtube.equals(webVideo)) {
                webVideo = s.youtube;
                int from = (int) Media.I.ytStart;
                // Сторінка-обгортка йде з https-адресою програми (як «Referer» програми, якого вимагає YouTube),
                // а не з http://127.0.0.1: з тієї YouTube відмовляв багатьом роликам помилкою 150 («власник заборонив
                // показ поза YouTube»), хоча вбудовувати їх можна (Linkin Park, Rick Astley — 28.11.2026).
                web.loadDataWithBaseURL("https://" + getContext().getPackageName(), WebPages.youtube(s.youtube, true, from),
                    "text/html", "utf-8", null);
            }
        } else if (web != null) {
            if (!webVideo.isEmpty()) {
                webVideo = "";
                web.loadUrl("about:blank");
            }
            web.setVisibility(GONE);
        }
        slides.refresh(true);
    }

    // MARK: Копія відео

    private void setMirroring(boolean on) {
        if (on == mirroring) return;
        mirroring = on;
        removeCallbacks(mirrorTick);
        if (on) {
            if (mirror == null) {
                mirror = new android.widget.ImageView(getContext());
                mirror.setScaleType(android.widget.ImageView.ScaleType.FIT_XY);
                box.addView(mirror, 0, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
            }
            mirror.setVisibility(VISIBLE);
            post(mirrorTick);
        } else if (mirror != null) {
            mirror.setVisibility(GONE);
            mirror.setImageBitmap(null);
            if (mirrorFrame != null) mirrorFrame.recycle();
            mirrorFrame = null;
        }
    }

    private void mirrorTick() {
        if (!mirroring || !attached) return;
        // Потоку — повний кадр і його частота; монітору у вікні — дрібний і рідше (бережемо головний потік).
        boolean stream = rank == STREAM;
        int w = Math.min(getWidth(), stream ? 1280 : 480), h = Math.max(2, w * 9 / 16);
        android.graphics.Bitmap frame = w > 2 ? videoFrame(w, h) : null;
        if (frame != null) {
            mirror.setImageBitmap(frame);
            if (mirrorFrame != null) mirrorFrame.recycle();
            mirrorFrame = frame;
        }
        postDelayed(mirrorTick, stream ? 1000 / Math.max(5, LiveStream.fpsSetting()) : 100);
    }

    private void dropMedia() {
        setMirroring(false);
        Media.I.releaseSurface(this);
        if (surface != null) {
            surface.release();
            surface = null;
        }
    }

    // MARK: Відео

    private void ensureVideo() {
        if (video != null) return;
        video = new TextureView(getContext());
        video.setSurfaceTextureListener(this);
        box.addView(video, 0, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT, Gravity.CENTER));
    }

    /// Відео цілком у кадрі, зі збереженням пропорцій.
    void fitVideo() {
        if (video == null) return;
        int w = getWidth(), h = getHeight(), vw = Media.I.videoW, vh = Media.I.videoH;
        LayoutParams lp = (LayoutParams) video.getLayoutParams();
        if (w <= 0 || h <= 0 || vw <= 0 || vh <= 0) {
            lp.width = LayoutParams.MATCH_PARENT;
            lp.height = LayoutParams.MATCH_PARENT;
        } else if ((long) vw * h > (long) vh * w) {
            lp.width = w;
            lp.height = Math.max(1, (int) ((long) w * vh / vw));
        } else {
            lp.height = h;
            lp.width = Math.max(1, (int) ((long) h * vw / vh));
        }
        lp.gravity = Gravity.CENTER;
        video.setLayoutParams(lp);
    }

    /// Кадр відео, що зараз грає на головному виводі, вписаний у чорний кадр w×h; `null` — відео на екрані немає.
    static android.graphics.Bitmap videoFrame(int w, int h) {
        HallLayout hall = primary;
        if (hall == null || hall.video == null || hall.video.getVisibility() != VISIBLE || !hall.video.isAvailable()) return null;
        int vw = Media.I.videoW, vh = Media.I.videoH;
        if (vw <= 0 || vh <= 0) return null;
        int fw = w, fh = Math.max(2, (int) ((long) w * vh / vw));
        if (fh > h) {
            fh = h;
            fw = Math.max(2, (int) ((long) h * vw / vh));
        }
        android.graphics.Bitmap picture = hall.video.getBitmap(fw, fh);
        if (picture == null) return null;
        if (fw == w && fh == h) return picture;
        android.graphics.Bitmap frame = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888);
        android.graphics.Canvas c = new android.graphics.Canvas(frame);
        c.drawColor(Color.BLACK);
        c.drawBitmap(picture, (w - fw) / 2f, (h - fh) / 2f, null);
        picture.recycle();
        return frame;
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldW, int oldH) {
        super.onSizeChanged(w, h, oldW, oldH);
        applyZoom(false);
        post(this::fitVideo);
    }

    @Override
    public void onSurfaceTextureAvailable(SurfaceTexture texture, int width, int height) {
        surface = new Surface(texture);
        Slide s = Stage.shown();
        if (primary == this && (s.kind == Slide.VIDEO || Media.streamShown(s))) Media.I.setSurface(surface, this);
    }

    @Override
    public void onSurfaceTextureSizeChanged(SurfaceTexture texture, int width, int height) { }

    @Override
    public boolean onSurfaceTextureDestroyed(SurfaceTexture texture) {
        dropMedia();
        return true;
    }

    @Override
    public void onSurfaceTextureUpdated(SurfaceTexture texture) { }

    // MARK: YouTube

    /// Офіційний вбудований програвач YouTube — як у «Слові» для комп'ютера:
    /// сторінка-обгортка зі свого 127.0.0.1 (сторінку «з рядка» YouTube не
    /// приймає), керування і стан — через їхній IFrame Player API.
    @SuppressLint({"SetJavaScriptEnabled", "AddJavascriptInterface"})
    private void ensureWeb() {
        if (web != null) return;
        web = new WebView(getContext());
        web.setBackgroundColor(Color.BLACK);
        WebSettings ws = web.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setDomStorageEnabled(true);
        ws.setMediaPlaybackRequiresUserGesture(false);
        web.setWebViewClient(new WebViewClient());
        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onConsoleMessage(android.webkit.ConsoleMessage m) {
                android.util.Log.i("SlovoWeb", rank + ": " + m.message());
                return true;
            }
        });
        web.addJavascriptInterface(new Bridge(), "slovo");
        web.setFocusable(false);
        if (rank == PROGRAM || rank == STREAM) {
            // Зал на невидимому екрані: на справжніх телефонах WebView виносить кадри відео в окремий
            // системний шар (SurfaceControl) — у кадр невидимого екрана він не потрапляє, і з YouTube лишається
            // тільки звук. Шар у пам'яті відеокарти вимикає це (HWUI дає WebView шари лише без isLayer —
            // WebViewFunctorManager.cpp), і відео малюється разом зі сторінкою. На емуляторі цих шарів немає.
            web.setLayerType(View.LAYER_TYPE_HARDWARE, null);
        }
        web.setVisibility(GONE);
        box.addView(web, video == null ? 0 : 1, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
    }

    /// Для перевірок: завантажити в шар YouTube головного виводу іншу сторінку (з `base` — як сторінку цього походження).
    static void debugLoad(String url, String base) {
        HallLayout h = primary;
        if (h == null || h.web == null) return;
        if (base == null || base.isEmpty()) {
            h.web.loadUrl(url);
            return;
        }
        new Thread(() -> {
            try (java.io.InputStream in = new java.net.URL(url).openStream(); java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream()) {
                byte[] buffer = new byte[16384];
                int n;
                while ((n = in.read(buffer)) > 0) out.write(buffer, 0, n);
                String html = out.toString("UTF-8");
                h.post(() -> h.web.loadDataWithBaseURL(base, html, "text/html", "utf-8", null));
            } catch (Exception ignored) { }
        }).start();
    }

    /// Команда програвачу YouTube головного виводу: «player.pauseVideo()» тощо.
    static void youtube(String js) {
        HallLayout h = primary;
        if (h == null || h.web == null || h.webVideo.isEmpty()) return;
        h.web.evaluateJavascript("try{" + js + "}catch(e){}", null);
    }

    private static final class Bridge {
        @JavascriptInterface
        public void time(double current, double duration) {
            Media.I.ytPos = current;
            Media.I.ytDur = duration;
        }

        @JavascriptInterface
        public void state(int value) { Media.I.youtubeState(value); }

        @JavascriptInterface
        public void error(int value) {
            Media.I.youtubeError(value);
            // Програвач не завантажився (немає мережі) — наступне «Показати» того самого ролика має завантажити наново.
            if (value == -1) {
                HallLayout h = primary;
                if (h != null) h.post(() -> h.webVideo = "");
            }
        }
    }

    /// Для показу на весь екран: щоб системні клавіші не забирав шар YouTube.
    View focusTarget() { return slides; }
}
