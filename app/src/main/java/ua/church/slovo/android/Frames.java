package ua.church.slovo.android;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.PorterDuff;

/// Готовий кадр зали для виводів, що беруть картинку цілком: мережа й NDI.
///
/// У кадрі — те саме, що бачить зал: слайд, наближення, титри поверх і указка. З `video`
/// (кадр самого відео) — лише з головного потоку; без нього — з будь-якого.
final class Frames {

    private Frames() { }

    /// `keyed` — текстові слайди без тла, з прозорістю (титри поверх відео);
    /// `video` — для відео з файла брати кадр самого відео, а не заставку.
    static Bitmap compose(int w, int h, boolean keyed, boolean video) {
        Slide s = Stage.shown();
        Bitmap plain = video && (s.kind == Slide.VIDEO || Media.streamShown(s)) ? HallLayout.videoFrame(w, h) : null;
        if (plain == null) {
            plain = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            Render.draw(new Canvas(plain), w, h, s, false, keyed);
        }
        String caption = Stage.visibleCaption();
        if (Stage.zoom <= 1.001f && Stage.pointX < 0) {
            if (!caption.isEmpty()) Render.caption(new Canvas(plain), w, h, caption);
            return plain;
        }
        Bitmap focused = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(focused);
        if (keyed) c.drawColor(0, PorterDuff.Mode.CLEAR);
        float z = Stage.zoom;
        c.save();
        if (z > 1.001f) {
            c.translate(w / 2f - Stage.zoomX * w * z, h / 2f - Stage.zoomY * h * z);
            c.scale(z, z);
        }
        c.drawBitmap(plain, 0, 0, new Paint(Paint.FILTER_BITMAP_FLAG));
        c.restore();
        // Титри не наближуються — лежать поверх, як у залі.
        if (!caption.isEmpty()) Render.caption(c, w, h, caption);
        HallLayout.drawPointer(c, w, h, new Paint(Paint.ANTI_ALIAS_FLAG));
        plain.recycle();
        return focused;
    }
}
