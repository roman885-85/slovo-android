package ua.church.slovo.android;

import java.nio.charset.StandardCharsets;

/// QR-код для адреси сторінки зали — щоб планшет чи телефон відкрив її одним
/// наведенням камери, без набору цифр.
///
/// Найпростіший різновид стандарту (ISO/IEC 18004): байтовий режим, рівень
/// виправлення L, версії 1–6 (до 134 байт — для адреси досить), маска 0.
/// Порядок побудови — як у відомій відкритій реалізації Nayuki «QR Code
/// generator» (MIT), переписано тут коротко під одну задачу. Без Android —
/// перевіряється й на комп'ютері (`java … Qr <текст> <файл.png>`).
final class Qr {

    /// Дані й виправлення на версію (рівень L): {кодослів даних, блоків, кодослів виправлення на блок}.
    private static final int[][] L = {{19, 1, 7}, {34, 1, 10}, {55, 1, 15}, {80, 1, 20}, {108, 1, 26}, {136, 2, 18}};

    private Qr() { }

    /// Модулі коду: [рядок][стовпець], true — темний. `null` — текст задовгий.
    static boolean[][] encode(String text) {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        int version = 0;
        for (int v = 1; v <= L.length; v++) {
            if (4 + 8 + bytes.length * 8 <= L[v - 1][0] * 8) {
                version = v;
                break;
            }
        }
        if (version == 0) return null;
        int dataLen = L[version - 1][0], blocks = L[version - 1][1], ecLen = L[version - 1][2];

        // Біти: режим «байти» (0100), довжина (8 біт), байти, кінець, доповнення.
        Bits b = new Bits(dataLen * 8);
        b.put(4, 4);
        b.put(bytes.length, 8);
        for (byte x : bytes) b.put(x & 0xFF, 8);
        b.put(0, Math.min(4, dataLen * 8 - b.n));
        b.put(0, (8 - b.n % 8) % 8);
        for (int pad = 0xEC; b.n < dataLen * 8; pad ^= 0xEC ^ 0x11) b.put(pad, 8);
        byte[] data = b.bytes();

        // Виправлення Ріда — Соломона для кожного блоку й переплетення.
        int per = dataLen / blocks;
        byte[] divisor = divisor(ecLen);
        byte[][] dataBlocks = new byte[blocks][], ecBlocks = new byte[blocks][];
        for (int i = 0; i < blocks; i++) {
            dataBlocks[i] = java.util.Arrays.copyOfRange(data, i * per, (i + 1) * per);
            ecBlocks[i] = remainder(dataBlocks[i], divisor);
        }
        byte[] all = new byte[dataLen + ecLen * blocks];
        int k = 0;
        for (int i = 0; i < per; i++) for (int j = 0; j < blocks; j++) all[k++] = dataBlocks[j][i];
        for (int i = 0; i < ecLen; i++) for (int j = 0; j < blocks; j++) all[k++] = ecBlocks[j][i];

        int size = version * 4 + 17;
        boolean[][] dark = new boolean[size][size], fixed = new boolean[size][size];
        // Службові візерунки: лінії відліку, три «ока», вирівнювання, місце для формату.
        for (int i = 0; i < size; i++) {
            set(dark, fixed, 6, i, i % 2 == 0);
            set(dark, fixed, i, 6, i % 2 == 0);
        }
        finder(dark, fixed, 3, 3);
        finder(dark, fixed, size - 4, 3);
        finder(dark, fixed, 3, size - 4);
        if (version >= 2) {
            int at = size - 7;
            for (int dy = -2; dy <= 2; dy++) for (int dx = -2; dx <= 2; dx++) set(dark, fixed, at + dx, at + dy, Math.max(Math.abs(dx), Math.abs(dy)) != 1);
        }
        format(dark, fixed, size);

        // Дані змійкою знизу справа, оминаючи службове; маска 0 — інвертувати, де (x + y) парне.
        int bit = 0;
        for (int right = size - 1; right >= 1; right -= 2) {
            if (right == 6) right = 5;
            for (int vert = 0; vert < size; vert++) {
                for (int j = 0; j < 2; j++) {
                    int x = right - j;
                    boolean upward = ((right + 1) & 2) == 0;
                    int y = upward ? size - 1 - vert : vert;
                    if (fixed[y][x]) continue;
                    boolean on = bit < all.length * 8 && ((all[bit >>> 3] >>> (7 - (bit & 7))) & 1) != 0;
                    bit++;
                    dark[y][x] = on ^ ((x + y) % 2 == 0);
                }
            }
        }
        return dark;
    }

    private static void set(boolean[][] dark, boolean[][] fixed, int x, int y, boolean on) {
        dark[y][x] = on;
        fixed[y][x] = true;
    }

    private static void finder(boolean[][] dark, boolean[][] fixed, int cx, int cy) {
        int size = dark.length;
        for (int dy = -4; dy <= 4; dy++) {
            for (int dx = -4; dx <= 4; dx++) {
                int x = cx + dx, y = cy + dy, d = Math.max(Math.abs(dx), Math.abs(dy));
                if (x >= 0 && x < size && y >= 0 && y < size) set(dark, fixed, x, y, d != 2 && d != 4);
            }
        }
    }

    /// Рядок формату: рівень L (01), маска 0, код BCH, дві копії; і завжди темний модуль.
    private static void format(boolean[][] dark, boolean[][] fixed, int size) {
        int data = 1 << 3;
        int rem = data;
        for (int i = 0; i < 10; i++) rem = (rem << 1) ^ ((rem >>> 9) * 0x537);
        int bits = (data << 10 | rem) ^ 0x5412;
        for (int i = 0; i <= 5; i++) set(dark, fixed, 8, i, bit(bits, i));
        set(dark, fixed, 8, 7, bit(bits, 6));
        set(dark, fixed, 8, 8, bit(bits, 7));
        set(dark, fixed, 7, 8, bit(bits, 8));
        for (int i = 9; i < 15; i++) set(dark, fixed, 14 - i, 8, bit(bits, i));
        for (int i = 0; i < 8; i++) set(dark, fixed, size - 1 - i, 8, bit(bits, i));
        for (int i = 8; i < 15; i++) set(dark, fixed, 8, size - 15 + i, bit(bits, i));
        set(dark, fixed, 8, size - 8, true);
    }

    private static boolean bit(int x, int i) { return ((x >>> i) & 1) != 0; }

    private static byte[] divisor(int degree) {
        byte[] result = new byte[degree];
        result[degree - 1] = 1;
        int root = 1;
        for (int i = 0; i < degree; i++) {
            for (int j = 0; j < degree; j++) {
                result[j] = (byte) multiply(result[j] & 0xFF, root);
                if (j + 1 < degree) result[j] ^= result[j + 1];
            }
            root = multiply(root, 0x02);
        }
        return result;
    }

    private static byte[] remainder(byte[] data, byte[] divisor) {
        byte[] result = new byte[divisor.length];
        for (byte b : data) {
            int factor = (b ^ result[0]) & 0xFF;
            System.arraycopy(result, 1, result, 0, result.length - 1);
            result[result.length - 1] = 0;
            for (int i = 0; i < result.length; i++) result[i] ^= (byte) multiply(divisor[i] & 0xFF, factor);
        }
        return result;
    }

    private static int multiply(int x, int y) {
        int z = 0;
        for (int i = 7; i >= 0; i--) {
            z = (z << 1) ^ ((z >>> 7) * 0x11D);
            z ^= ((y >>> i) & 1) * x;
        }
        return z & 0xFF;
    }

    private static final class Bits {
        private final byte[] buf;
        int n;

        Bits(int capacity) { buf = new byte[(capacity + 7) / 8 + 1]; }

        void put(int value, int count) {
            for (int i = count - 1; i >= 0; i--) {
                if (((value >>> i) & 1) != 0) buf[n >>> 3] |= (byte) (0x80 >>> (n & 7));
                n++;
            }
        }

        byte[] bytes() { return java.util.Arrays.copyOf(buf, n / 8); }
    }

    /// Перевірка на комп'ютері: `java … Qr "http://192.168.1.23:8090/" out.png`.
    public static void main(String[] args) throws Exception {
        boolean[][] m = encode(args[0]);
        int scale = 8, quiet = 4, size = (m.length + quiet * 2) * scale;
        java.awt.image.BufferedImage img = new java.awt.image.BufferedImage(size, size, java.awt.image.BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < size; y++) {
            for (int x = 0; x < size; x++) {
                int mx = x / scale - quiet, my = y / scale - quiet;
                boolean on = mx >= 0 && my >= 0 && mx < m.length && my < m.length && m[my][mx];
                img.setRGB(x, y, on ? 0x000000 : 0xFFFFFF);
            }
        }
        javax.imageio.ImageIO.write(img, "png", new java.io.File(args[1]));
        System.out.println("версія " + (m.length - 17) / 4 + ", " + m.length + "×" + m.length);
    }
}
