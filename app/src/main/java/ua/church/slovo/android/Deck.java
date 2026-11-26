package ua.church.slovo.android;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.pdf.PdfRenderer;
import android.net.Uri;
import android.os.ParcelFileDescriptor;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.Locale;

/// Презентація: документ зі сторінками, кожну з яких можна намалювати картинкою.
///
/// PDF малює сам Android (PdfRenderer), PowerPoint — наш розбір PPTX
/// (`Pptx`), перенесений зі «Слова» для комп'ютера.
abstract class Deck {

    String name = "";
    String uri = "";

    abstract int count();

    /// Сторінка картинкою, довша сторона — близько `maxSide` точок. Повільно: викликати з фону.
    abstract Bitmap page(int index, int maxSide);

    void close() { }

    /// Відкрити документ за адресою. Формат — за назвою файла й типом.
    static Deck open(Context c, String uri, String name) throws Exception {
        String lower = name.toLowerCase(Locale.ROOT);
        String mime = "";
        try {
            if (uri.startsWith("content:")) mime = String.valueOf(c.getContentResolver().getType(Uri.parse(uri)));
        } catch (Exception ignored) { }
        Deck d;
        if (lower.endsWith(".pdf") || mime.equals("application/pdf")) {
            d = new PdfDeck(c, uri);
        } else if (lower.matches(".*\\.(pptx|ppsx|potx|pptm|ppsm)$") || mime.contains("presentationml")) {
            d = new Pptx(copy(c, uri, "deck.pptx"));
        } else if (lower.endsWith(".ppt") || lower.endsWith(".odp") || lower.endsWith(".key")) {
            throw new Exception(W.t("Старий PowerPoint (.ppt), Keynote й OpenDocument не читаються. Збережіть презентацію як PDF або .pptx"));
        } else {
            throw new Exception(W.t("Підходять презентації PDF і PowerPoint (.pptx)"));
        }
        d.name = name;
        d.uri = uri;
        return d;
    }

    /// Копія файла в теці програми: PdfRenderer і ZIP потребують справжнього файла.
    static File copy(Context c, String uri, String as) throws Exception {
        if (uri.startsWith("/")) return new File(uri);
        File target = new File(c.getCacheDir(), as);
        try (InputStream in = Images.open(uri); FileOutputStream out = new FileOutputStream(target)) {
            byte[] buffer = new byte[65536];
            int n;
            while ((n = in.read(buffer)) > 0) out.write(buffer, 0, n);
        }
        return target;
    }

    /// PDF: сторінки малює система.
    static final class PdfDeck extends Deck {
        private final PdfRenderer renderer;
        private final ParcelFileDescriptor descriptor;

        PdfDeck(Context c, String uri) throws Exception {
            File file = copy(c, uri, "deck.pdf");
            descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY);
            try {
                renderer = new PdfRenderer(descriptor);
            } catch (Exception e) {
                descriptor.close();
                throw new Exception(W.t("PDF не відкрився: файл пошкоджено або він під паролем"));
            }
        }

        @Override
        int count() { return renderer.getPageCount(); }

        @Override
        synchronized Bitmap page(int index, int maxSide) {
            if (index < 0 || index >= renderer.getPageCount()) return null;
            // PdfRenderer тримає відкритою лише одну сторінку — тому synchronized.
            PdfRenderer.Page page = renderer.openPage(index);
            try {
                float k = (float) maxSide / Math.max(page.getWidth(), page.getHeight());
                int w = Math.max(1, Math.round(page.getWidth() * k)), h = Math.max(1, Math.round(page.getHeight() * k));
                Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
                new Canvas(b).drawColor(Color.WHITE);
                page.render(b, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
                return b;
            } finally {
                page.close();
            }
        }

        @Override
        synchronized void close() {
            try { renderer.close(); } catch (Exception ignored) { }
            try { descriptor.close(); } catch (Exception ignored) { }
        }
    }
}
