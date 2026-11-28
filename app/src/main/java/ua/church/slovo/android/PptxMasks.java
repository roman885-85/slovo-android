package ua.church.slovo.android;

import android.graphics.Path;
import android.graphics.RectF;

/// Маски відкриття: яка частина прямокутника вже видна на кроці `progress` (0…1).
///
/// Одні й ті самі маски — у переході слайда (`<p:wipe>`, `<p:split>`, `<p:circle>`…) і в ефектах входу чи виходу
/// об'єкта (`animEffect filter="wipe(left)"`). Перенесено зі «Слова» для Mac (PPTXMasks). Система координат
/// прямокутника — Y униз, як у Canvas. «Рамка» (маска зменшується до центру) — контур прямокутник + фігура з
/// правилом «парний-непарний», тож у середині дірка.
final class PptxMasks {

    private PptxMasks() { }

    static Path region(PptxFx.Mask mask, float raw, RectF r) {
        float p = Math.max(0f, Math.min(1f, raw));
        Path path = new Path();
        path.setFillType(Path.FillType.EVEN_ODD);
        if (p <= 0f) return path;
        if (p >= 1f) {
            path.addRect(r, Path.Direction.CW);
            return path;
        }
        switch (mask.kind) {
            case PptxFx.Mask.WIPE:
                switch (mask.side) {
                    case PptxFx.LEFT:
                        path.addRect(r.left, r.top, r.left + r.width() * p, r.bottom, Path.Direction.CW);
                        break;
                    case PptxFx.RIGHT:
                        path.addRect(r.right - r.width() * p, r.top, r.right, r.bottom, Path.Direction.CW);
                        break;
                    case PptxFx.TOP:
                        path.addRect(r.left, r.top, r.right, r.top + r.height() * p, Path.Direction.CW);
                        break;
                    case PptxFx.BOTTOM:
                        path.addRect(r.left, r.bottom - r.height() * p, r.right, r.bottom, Path.Direction.CW);
                        break;
                    default: {
                        // Кутова смуга: півплощина, що росте від кута.
                        double[] travel = PptxFx.travel(mask.side);
                        float cornerX = travel[0] > 0 ? r.left : r.right, cornerY = travel[1] > 0 ? r.top : r.bottom;
                        float reach = (r.width() + r.height()) * p;
                        halfPlane(cornerX, cornerY, travel, reach, r, path);
                    }
                }
                break;
            case PptxFx.Mask.SPLIT:
                if (mask.vertical) {
                    // Вертикальна лінія розколу: смуги розходяться вздовж X.
                    float w = r.width() * p;
                    if (mask.outward) {
                        path.addRect(r.centerX() - w / 2, r.top, r.centerX() + w / 2, r.bottom, Path.Direction.CW);
                    } else {
                        path.addRect(r.left, r.top, r.left + w / 2, r.bottom, Path.Direction.CW);
                        path.addRect(r.right - w / 2, r.top, r.right, r.bottom, Path.Direction.CW);
                    }
                } else {
                    float h = r.height() * p;
                    if (mask.outward) {
                        path.addRect(r.left, r.centerY() - h / 2, r.right, r.centerY() + h / 2, Path.Direction.CW);
                    } else {
                        path.addRect(r.left, r.top, r.right, r.top + h / 2, Path.Direction.CW);
                        path.addRect(r.left, r.bottom - h / 2, r.right, r.bottom, Path.Direction.CW);
                    }
                }
                break;
            case PptxFx.Mask.BLINDS: {
                int count = 6;
                for (int index = 0; index < count; index++) {
                    if (mask.vertical) {
                        float cell = r.width() / count;
                        path.addRect(r.left + index * cell, r.top, r.left + index * cell + cell * p, r.bottom, Path.Direction.CW);
                    } else {
                        float cell = r.height() / count;
                        path.addRect(r.left, r.top + index * cell, r.right, r.top + index * cell + cell * p, Path.Direction.CW);
                    }
                }
                break;
            }
            case PptxFx.Mask.BOX: {
                float q = mask.outward ? p : 1 - p;
                if (!mask.outward) path.addRect(r, Path.Direction.CW);
                path.addRect(r.centerX() - r.width() * q / 2, r.centerY() - r.height() * q / 2,
                    r.centerX() + r.width() * q / 2, r.centerY() + r.height() * q / 2, Path.Direction.CW);
                break;
            }
            case PptxFx.Mask.CIRCLE: {
                float radius = (float) Math.hypot(r.width(), r.height()) / 2 * (mask.outward ? p : 1 - p);
                if (!mask.outward) path.addRect(r, Path.Direction.CW);
                path.addCircle(r.centerX(), r.centerY(), radius, Path.Direction.CW);
                break;
            }
            case PptxFx.Mask.DIAMOND: {
                float q = mask.outward ? p : 1 - p;
                if (!mask.outward) path.addRect(r, Path.Direction.CW);
                path.moveTo(r.centerX() - r.width() * q, r.centerY());
                path.lineTo(r.centerX(), r.centerY() - r.height() * q);
                path.lineTo(r.centerX() + r.width() * q, r.centerY());
                path.lineTo(r.centerX(), r.centerY() + r.height() * q);
                path.close();
                break;
            }
            case PptxFx.Mask.PLUS: {
                float q = mask.outward ? p : 1 - p;
                if (!mask.outward) {
                    // Усе, крім хреста: чотири кути навколо нього.
                    float halfW = r.width() * q / 2, halfH = r.height() * q / 2;
                    path.addRect(r.left, r.top, r.centerX() - halfW, r.centerY() - halfH, Path.Direction.CW);
                    path.addRect(r.centerX() + halfW, r.top, r.right, r.centerY() - halfH, Path.Direction.CW);
                    path.addRect(r.left, r.centerY() + halfH, r.centerX() - halfW, r.bottom, Path.Direction.CW);
                    path.addRect(r.centerX() + halfW, r.centerY() + halfH, r.right, r.bottom, Path.Direction.CW);
                } else {
                    // Хрест із двох смуг, що перетинаються; союз без «дірки» в перетині — окремі частини.
                    float halfW = r.width() * q / 2, halfH = r.height() * q / 2;
                    path.addRect(r.left, r.centerY() - halfH, r.right, r.centerY() + halfH, Path.Direction.CW);
                    path.addRect(r.centerX() - halfW, r.top, r.centerX() + halfW, r.centerY() - halfH, Path.Direction.CW);
                    path.addRect(r.centerX() - halfW, r.centerY() + halfH, r.centerX() + halfW, r.bottom, Path.Direction.CW);
                }
                break;
            }
            case PptxFx.Mask.WEDGE: {
                float radius = (float) Math.hypot(r.width(), r.height());
                RectF oval = new RectF(r.centerX() - radius, r.centerY() - radius, r.centerX() + radius, r.centerY() + radius);
                path.moveTo(r.centerX(), r.centerY());
                path.arcTo(oval, -90f - p * 180f, p * 360f);
                path.close();
                break;
            }
            case PptxFx.Mask.WHEEL: {
                float radius = (float) Math.hypot(r.width(), r.height());
                RectF oval = new RectF(r.centerX() - radius, r.centerY() - radius, r.centerX() + radius, r.centerY() + radius);
                int spokes = Math.max(1, mask.spokes);
                for (int index = 0; index < spokes; index++) {
                    float start = -90f + index * 360f / spokes;
                    path.moveTo(r.centerX(), r.centerY());
                    path.arcTo(oval, start, p * 360f / spokes);
                    path.close();
                }
                break;
            }
            case PptxFx.Mask.CHECKER: {
                int columns = 8, rows = 6;
                float cw = r.width() / columns, ch = r.height() / rows;
                for (int row = 0; row < rows; row++) {
                    for (int column = 0; column < columns; column++) {
                        boolean odd = (row + column) % 2 == 1;
                        float local = odd ? Math.max(0f, p * 2 - 1) : Math.min(1f, p * 2);
                        if (local <= 0f) continue;
                        float x = r.left + column * cw, y = r.top + row * ch;
                        if (mask.vertical) path.addRect(x, y, x + cw, y + ch * local, Path.Direction.CW);
                        else path.addRect(x, y, x + cw * local, y + ch, Path.Direction.CW);
                    }
                }
                break;
            }
            case PptxFx.Mask.BARS: {
                int count = 24;
                for (int index = 0; index < count; index++) {
                    double threshold = hash(index, 0) * 0.7;
                    float local = (float) Math.max(0, Math.min(1, (p - threshold) / 0.3));
                    if (local <= 0f) continue;
                    if (mask.vertical) {
                        float cell = r.width() / count;
                        path.addRect(r.left + index * cell, r.top, r.left + index * cell + cell, r.top + r.height() * local, Path.Direction.CW);
                    } else {
                        float cell = r.height() / count;
                        path.addRect(r.left, r.top + index * cell, r.left + r.width() * local, r.top + index * cell + cell, Path.Direction.CW);
                    }
                }
                break;
            }
            default: {
                // Розчинення: випадкові клітинки, що з'являються по одній; кожна клітинка — навіки в одному місці.
                int columns = 32, rows = 18;
                float cw = r.width() / columns, ch = r.height() / rows;
                for (int row = 0; row < rows; row++) {
                    for (int column = 0; column < columns; column++) {
                        if (hash(column, row) < p) {
                            float x = r.left + column * cw, y = r.top + row * ch;
                            path.addRect(x, y, x + cw + 0.5f, y + ch + 0.5f, Path.Direction.CW);
                        }
                    }
                }
                break;
            }
        }
        return path;
    }

    /// Півплощина від кута: усе, де (x−cx)·tx + (y−cy)·ty ≤ reach, обрізане прямокутником.
    private static void halfPlane(float cornerX, float cornerY, double[] travel, float reach, RectF r, Path path) {
        float[][] corners = {{r.left, r.top}, {r.right, r.top}, {r.right, r.bottom}, {r.left, r.bottom}};
        float[][] output = new float[8][];
        int n = 0;
        for (int index = 0; index < corners.length; index++) {
            float[] current = corners[index], next = corners[(index + 1) % corners.length];
            double dc = (current[0] - cornerX) * travel[0] + (current[1] - cornerY) * travel[1] - reach;
            double dn = (next[0] - cornerX) * travel[0] + (next[1] - cornerY) * travel[1] - reach;
            if (dc <= 0) output[n++] = current;
            if ((dc < 0 && dn > 0) || (dc > 0 && dn < 0)) {
                double t = dc / (dc - dn);
                output[n++] = new float[] {(float) (current[0] + (next[0] - current[0]) * t), (float) (current[1] + (next[1] - current[1]) * t)};
            }
        }
        if (n == 0) return;
        path.moveTo(output[0][0], output[0][1]);
        for (int i = 1; i < n; i++) path.lineTo(output[i][0], output[i][1]);
        path.close();
    }

    /// Стійке «випадкове» число 0…1 з двох цілих: щоб кадр за кадром маска не мерехтіла.
    static double hash(int a, int b) {
        long x = (a * 73_856_093L) ^ (b * 19_349_663L) ^ 0x9E3779B97F4A7C15L;
        x = (x ^ (x >>> 30)) * 0xBF58476D1CE4E5B9L;
        x = (x ^ (x >>> 27)) * 0x94D049BB133111EBL;
        x ^= x >>> 31;
        // Залишок беззнакового 64-бітного числа від ділення на 10 000 (Long.remainderUnsigned — лише з Android 8):
        // x = 2h + b, тож x mod 10000 = 2·(h mod 5000) + b.
        long rest = 2 * ((x >>> 1) % 5000L) + (x & 1L);
        return rest / 10_000.0;
    }
}
