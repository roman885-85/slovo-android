package ua.church.slovo.android;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Matrix;
import android.net.Uri;
import android.util.LruCache;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;

/// Картинки з файлів і сховищ Android: розкодування зі зменшенням і невеликий запас.
///
/// Фото з телефона — 12–50 Мп; у залі потрібно щонайбільше 1920 точок по
/// довшій стороні. Розкодовуємо одразу зменшеним — інакше пам'ять кінчається
/// на третьому фото.
final class Images {

    private static Context app;
    private static final LruCache<String, Bitmap> cache = new LruCache<String, Bitmap>(48 * 1024 * 1024) {
        @Override
        protected int sizeOf(String key, Bitmap value) { return value.getByteCount(); }
    };

    private Images() { }

    static void init(Context context) { app = context.getApplicationContext(); }

    /// Картинка із запасу або з файла (повільно — не з головного потоку для великих фото).
    static Bitmap cached(String uri, int maxSide) {
        if (uri == null || uri.isEmpty()) return null;
        String key = maxSide + "|" + uri;
        Bitmap b = cache.get(key);
        if (b != null && !b.isRecycled()) return b;
        b = load(uri, maxSide);
        if (b != null) cache.put(key, b);
        return b;
    }

    static InputStream open(String uri) throws Exception {
        if (uri.startsWith("/")) return new FileInputStream(new File(uri));
        Uri u = Uri.parse(uri);
        if ("file".equals(u.getScheme())) return new FileInputStream(new File(u.getPath()));
        return app.getContentResolver().openInputStream(u);
    }

    static Bitmap load(String uri, int maxSide) {
        try {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            try (InputStream in = open(uri)) { BitmapFactory.decodeStream(in, null, bounds); }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null;
            int sample = 1;
            while (Math.max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxSide) sample *= 2;
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = sample;
            Bitmap b;
            try (InputStream in = open(uri)) { b = BitmapFactory.decodeStream(in, null, opts); }
            if (b == null) return null;
            int turn = orientation(uri);
            int longest = Math.max(b.getWidth(), b.getHeight());
            if (turn != 0 || longest > maxSide) {
                Matrix m = new Matrix();
                if (longest > maxSide) {
                    float k = (float) maxSide / longest;
                    m.postScale(k, k);
                }
                if (turn != 0) m.postRotate(turn);
                Bitmap fixed = Bitmap.createBitmap(b, 0, 0, b.getWidth(), b.getHeight(), m, true);
                if (fixed != b) b.recycle();
                b = fixed;
            }
            return b;
        } catch (Throwable error) {
            android.util.Log.w("SlovoImages", "не відкрилась картинка " + uri + ": " + error);
            return null;
        }
    }

    /// Поворот знімка за позначкою камери (EXIF): без нього вертикальні фото лежать на боці.
    private static int orientation(String uri) {
        try (InputStream in = open(uri)) {
            android.media.ExifInterface exif;
            if (android.os.Build.VERSION.SDK_INT >= 24) {
                exif = new android.media.ExifInterface(in);
            } else {
                if (!uri.startsWith("/")) return 0;
                exif = new android.media.ExifInterface(uri);
            }
            int o = exif.getAttributeInt(android.media.ExifInterface.TAG_ORIENTATION, 1);
            return o == 6 ? 90 : o == 3 ? 180 : o == 8 ? 270 : 0;
        } catch (Throwable error) {
            return 0;
        }
    }
}
