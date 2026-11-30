// This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was not distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/.
// Java-порт розпакування з libeot (Copyright (c) 2013 Brennan T. Vincent <brennanv@email.arizona.edu>): EOT → TrueType,
// зі стисненням MicroType Express (MTX, LZCOMP) і XOR-шифруванням. Оригінальна ліцензія (LICENSE) і файл PATENTS
// лежать у `Исходники/Sources/CLibEOT`.

package ua.church.slovo.android;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/// Розпаковує вбудований шрифт EOT (`ppt/fonts/*.fntdata`) у звичайний TrueType — байт у байт так, як libeot.
///
/// Шлях той самий, що в C (`EOT2ttf_buffer`): заголовок EOT (`EOTfillMetadata`) → зняти XOR (ключ 0x50) → розпакувати
/// три блоки LZCOMP (`unpackMtx`) → відновити таблиці з CTF (`parseCTF`: glyf і loca з трійкового кодування точок,
/// push-інструкції з хоп-кодами, cvt) → записати контейнер SFNT з контрольними сумами (`dumpContainer`). Таблиці hdmx і
/// VDMX libeot відкидає — тут так само. Перенесено лише розпакування: стиснення, файли й друк повідомлень лишилися в C.
///
/// Будь-яка помилка (пошкоджений чи обрізаний файл, брак пам'яті) — `null`, винятків назовні немає. Попередження libeot
/// (коди від `EOT_WARN`, наприклад невірна версія заголовка) розпакування не зупиняють — як і там.
final class EotDecoder {

    private EotDecoder() { }

    /// Байти TTF з байтів EOT або `null`, якщо розпакувати не вдалося.
    static byte[] toTtf(byte[] eot) {
        if (eot == null) return null;
        try {
            return convert(eot);
        } catch (Throwable e) {
            // Пошкоджені дані, вихід за межі масиву чи брак пам'яті — для виклику це однаково «не вийшло».
            return null;
        }
    }

    // ---------------------------------------------------------------------------------------------------------------
    // Загальний хід (libeot.c, writeFontFile.c)
    // ---------------------------------------------------------------------------------------------------------------

    private static final int TTEMBED_TTCOMPRESSED = 0x00000004;
    private static final int TTEMBED_XORENCRYPTDATA = 0x10000000;
    private static final int ENCRYPTION_KEY = 0x50;

    /// `EOT2ttf_buffer` + `writeFontBuffer`.
    private static byte[] convert(byte[] eot) {
        Header header = new Header();
        int result = fillMetadata(eot, header);
        if (result != EOT_SUCCESS && result < EOT_WARN) return null;

        int offset = (int) header.fontDataOffset;
        int size = (int) header.fontDataSize;
        boolean encrypted = (header.flags & TTEMBED_XORENCRYPTDATA) != 0;
        byte[] buf = new byte[size];
        for (int i = 0; i < size; i++) {
            buf[i] = encrypted ? (byte) (eot[offset + i] ^ ENCRYPTION_KEY) : eot[offset + i];
        }
        if ((header.flags & TTEMBED_TTCOMPRESSED) == 0) return buf;

        byte[][] ctfs = unpackMtx(buf);
        Stream[] streams = new Stream[3];
        for (int i = 0; i < 3; i++) streams[i] = new Stream(ctfs[i], ctfs[i].length);
        Container container = parseCtf(streams);
        return dumpContainer(container);
    }

    /// Помилка розпакування (у C — код `EOTError`, `StreamResult` чи `longjmp`). `toTtf` перетворює її на `null`.
    private static final class DecodeError extends RuntimeException {
        private static final long serialVersionUID = 1L;

        DecodeError(String what) {
            super(what);
        }
    }

    private static DecodeError fail(String what) {
        return new DecodeError(what);
    }

    // ---------------------------------------------------------------------------------------------------------------
    // Заголовок EOT (EOT.c)
    // ---------------------------------------------------------------------------------------------------------------

    // Коди результату з `enum EOTError` — потрібні лише тут: від них залежить, яку версію заголовка пробувати далі.
    private static final int EOT_SUCCESS = 0;
    private static final int EOT_INSUFFICIENT_BYTES = 1;
    private static final int EOT_HEADER_TOO_BIG = 2;
    private static final int EOT_BOGUS_STRING_SIZE = 3;
    private static final int EOT_CORRUPT_FILE = 4;
    private static final int EOT_WARN = 1000;
    private static final int EOT_WARN_BAD_VERSION = 1001;

    /// Те з `struct EOTMetadata`, що потрібне для розпакування.
    private static final class Header {
        long totalSize;
        long fontDataSize;
        int flags;
        long fontDataOffset;
    }

    private static long u32le(byte[] b, long at) {
        int i = (int) at;
        return (b[i] & 0xFFL) | ((b[i + 1] & 0xFFL) << 8) | ((b[i + 2] & 0xFFL) << 16) | ((b[i + 3] & 0xFFL) << 24);
    }

    private static int u16le(byte[] b, long at) {
        int i = (int) at;
        return (b[i] & 0xFF) | ((b[i + 1] & 0xFF) << 8);
    }

    /// `EOTfillMetadata`: читає заголовок; якщо записана версія не сходиться з розміром заголовка, пробує сусідню
    /// (вгору, коли розібраний заголовок коротший за очікуваний, і вниз, коли байтів забракло), як libeot.
    private static int fillMetadata(byte[] bytes, Header out) {
        long length = bytes.length;
        if (length < 8 || length < ((u32le(bytes, 0) - u32le(bytes, 4)) & 0xFFFFFFFFL)) return EOT_INSUFFICIENT_BYTES;
        if (12 > length) return EOT_INSUFFICIENT_BYTES;
        long totalSize = u32le(bytes, 0);
        long fontDataSize = u32le(bytes, 4);
        long versionMagic = u32le(bytes, 8);
        int codedVersion;
        if (versionMagic == 0x00010000L) codedVersion = 1;
        else if (versionMagic == 0x00020001L) codedVersion = 2;
        else if (versionMagic == 0x00020002L) codedVersion = 3;
        else return EOT_CORRUPT_FILE;

        int tryVersion = codedVersion;
        boolean bumpedUp = false;
        boolean knockedDown = false;
        while (true) {
            out.totalSize = totalSize;
            out.fontDataSize = fontDataSize;
            if (fontDataSize > length - 12) return EOT_CORRUPT_FILE;
            HeaderParser parser = new HeaderParser(bytes, 12, length - fontDataSize - 12);
            int result = parser.parse(out, tryVersion);
            if (result == EOT_SUCCESS) return tryVersion == codedVersion ? EOT_SUCCESS : EOT_WARN_BAD_VERSION;
            if (result == EOT_HEADER_TOO_BIG) {
                if (knockedDown || tryVersion == 3) return EOT_CORRUPT_FILE;
                knockedDown = false;
                bumpedUp = true;
                ++tryVersion;
            } else if (result == EOT_INSUFFICIENT_BYTES) {
                if (bumpedUp || tryVersion == 1) return EOT_CORRUPT_FILE;
                knockedDown = true;
                bumpedUp = false;
                --tryVersion;
            } else {
                return result;
            }
        }
    }

    /// `EOTfillMetadataSpecifyingVersion`: розбір полів заголовка після перших 12 байтів. Межа `limit` — це заголовок
    /// без даних шрифту; позиції рахуються від `base`, як вказівник `scanner` у C.
    private static final class HeaderParser {
        private final byte[] b;
        private final int base;
        private final long limit;
        private long sc;

        HeaderParser(byte[] b, int base, long limit) {
            this.b = b;
            this.base = base;
            this.limit = limit;
        }

        /// `EOT_ENSURE_SCANNER(n)`.
        private boolean fits(long n) {
            return sc + n <= limit;
        }

        /// `EOTgetString`: рядок UTF-16 з розміром (uint16) спереду; вміст не потрібен — лише пропустити.
        private int skipString() {
            if (sc + 2 > limit) return EOT_INSUFFICIENT_BYTES;
            int size = u16le(b, base + sc);
            sc += 2;
            if (size % 2 != 0) return EOT_BOGUS_STRING_SIZE;
            if (size > limit - sc) return EOT_INSUFFICIENT_BYTES;
            sc += size;
            return EOT_SUCCESS;
        }

        /// `EOTgetByteArray`: масив байтів з розміром (uint32) спереду.
        private int skipByteArray() {
            if (sc + 4 > limit) return EOT_INSUFFICIENT_BYTES;
            long size = u32le(b, base + sc);
            sc += 4;
            if (size > limit - sc) return EOT_INSUFFICIENT_BYTES;
            sc += size;
            return EOT_SUCCESS;
        }

        int parse(Header out, int version) {
            sc = 0;
            if (!fits(4)) return EOT_INSUFFICIENT_BYTES;
            out.flags = (int) u32le(b, base + sc);
            sc += 4;
            // PANOSE (10), Charset (1), Italic (1), Weight (4), fsType (2).
            int[] fields = {10, 1, 1, 4, 2};
            for (int n : fields) {
                if (!fits(n)) return EOT_INSUFFICIENT_BYTES;
                sc += n;
            }
            if (!fits(2)) return EOT_INSUFFICIENT_BYTES;
            if (u16le(b, base + sc) != 0x504C) return EOT_CORRUPT_FILE; // MagicNumber
            sc += 2;
            // UnicodeRange1..4 і CodePageRange1..2.
            for (int i = 0; i < 6; ++i) {
                if (!fits(4)) return EOT_INSUFFICIENT_BYTES;
                sc += 4;
            }
            // CheckSumAdjustment (4), Reserved1..4 (16), Padding1 (2) — межу C перевіряє лише для першого.
            if (!fits(4)) return EOT_INSUFFICIENT_BYTES;
            sc += 22;
            int r = skipString(); // FamilyName
            if (r != EOT_SUCCESS) return r;
            sc += 2;
            r = skipString(); // StyleName
            if (r != EOT_SUCCESS) return r;
            sc += 2;
            r = skipString(); // VersionName
            if (r != EOT_SUCCESS) return r;
            sc += 2;
            r = skipString(); // FullName
            if (r != EOT_SUCCESS) return r;
            if (version > 1) {
                sc += 2;
                r = skipString(); // RootString
                if (r != EOT_SUCCESS) return r;
                if (version == 3) {
                    if (!fits(4)) return EOT_INSUFFICIENT_BYTES;
                    sc += 4; // RootStringCheckSum
                    if (!fits(4)) return EOT_INSUFFICIENT_BYTES;
                    sc += 6; // EUDCCodePage + Padding6
                    if (!fits(2)) return EOT_INSUFFICIENT_BYTES;
                    int signatureSize = u16le(b, base + sc);
                    sc += 2;
                    if (!fits(signatureSize)) return EOT_INSUFFICIENT_BYTES;
                    sc += signatureSize;
                    if (!fits(4)) return EOT_INSUFFICIENT_BYTES;
                    sc += 4; // EUDCFlags
                    r = skipByteArray(); // EUDCFontData
                    if (r != EOT_SUCCESS) return r;
                }
            }
            out.fontDataOffset = (sc + base) & 0xFFFFFFFFL;
            // У C порівнюються unsigned і int, тож int стає unsigned: від'ємний очікуваний розмір — «дуже великий».
            int expectedHeaderSize = (int) out.totalSize - (int) out.fontDataSize;
            if (out.fontDataOffset < (expectedHeaderSize & 0xFFFFFFFFL)) return EOT_HEADER_TOO_BIG;
            return EOT_SUCCESS;
        }
    }

    // ---------------------------------------------------------------------------------------------------------------
    // Потік байтів (util/stream.c)
    // ---------------------------------------------------------------------------------------------------------------

    /// Потік, як `struct Stream`: `size` — скільки даних є, `reserved` — скільки місця дозволено (запис за межу —
    /// помилка, як у C). Масив росте лише в міру запису, тож велике «резервування» не забирає пам'ять наперед.
    /// Побітового читання (`bitPos`) тут немає: у розпакуванні воно потрібне лише для координат точок, і ті читає
    /// `readBits` прямо з байтів.
    private static final class Stream {
        byte[] buf;
        int size;
        long reserved;
        int pos;

        /// `constructStream`: потік для читання готових даних.
        Stream(byte[] buf, int size) {
            this.buf = buf;
            this.size = size;
            this.reserved = size;
        }

        /// `constructStream(NULL, 0)` + `reserve`: порожній потік для запису.
        static Stream forWriting(long reserved) {
            Stream s = new Stream(new byte[(int) Math.min(reserved, 4096)], 0);
            s.reserved = reserved;
            return s;
        }

        int readU8() {
            if (pos >= size) throw fail("кінець даних");
            return buf[pos++] & 0xFF;
        }

        int peekU8() {
            if (pos >= size) throw fail("кінець даних");
            return buf[pos] & 0xFF;
        }

        int readU16() {
            if (pos + 2 > size) throw fail("кінець даних");
            int v = ((buf[pos] & 0xFF) << 8) | (buf[pos + 1] & 0xFF);
            pos += 2;
            return v;
        }

        short readS16() {
            return (short) readU16();
        }

        int readU24() {
            if (pos + 3 > size) throw fail("кінець даних");
            int v = ((buf[pos] & 0xFF) << 16) | ((buf[pos + 1] & 0xFF) << 8) | (buf[pos + 2] & 0xFF);
            pos += 3;
            return v;
        }

        long readU32() {
            if (pos + 4 > size) throw fail("кінець даних");
            long v = ((buf[pos] & 0xFFL) << 24) | ((buf[pos + 1] & 0xFFL) << 16) | ((buf[pos + 2] & 0xFFL) << 8)
                    | (buf[pos + 3] & 0xFFL);
            pos += 4;
            return v;
        }

        void seekRelative(int offset) {
            long newPos = (long) pos + offset;
            if (newPos < 0 || newPos > size) throw fail("перехід за межі даних");
            pos = (int) newPos;
        }

        void seekAbsolute(long newPos) {
            if (newPos < 0 || newPos > size) throw fail("перехід за межі даних");
            pos = (int) newPos;
        }

        /// Пропуск місця, яке заповниться пізніше (усі виклики — вперед).
        void seekRelativeThroughReserve(int offset) {
            if (offset > reserved - pos) throw fail("перехід за межі місця");
            pos += offset;
        }

        void seekAbsoluteThroughReserve(int newPos) {
            if (newPos > reserved) throw fail("перехід за межі місця");
            pos = newPos;
        }

        /// `CHK_RES`: чи вміщається `n` байтів у зарезервоване; масив дорощується до потрібного.
        void room(int n) {
            if (n > reserved - pos) throw fail("бракує зарезервованого місця");
            int need = pos + n;
            if (need > buf.length) {
                long grown = Math.max((long) need, Math.min(reserved, buf.length * 2L));
                if (grown > Integer.MAX_VALUE - 8) throw fail("завеликий вихід");
                buf = Arrays.copyOf(buf, (int) grown);
            }
        }

        /// `FIX_SIZE`.
        void wrote() {
            if (pos > size) size = pos;
        }

        void writeU8(int v) {
            room(1);
            buf[pos++] = (byte) v;
            wrote();
        }

        void writeU16(int v) {
            room(2);
            buf[pos++] = (byte) (v >> 8);
            buf[pos++] = (byte) v;
            wrote();
        }

        void writeU32(int v) {
            room(4);
            buf[pos++] = (byte) (v >>> 24);
            buf[pos++] = (byte) (v >> 16);
            buf[pos++] = (byte) (v >> 8);
            buf[pos++] = (byte) v;
            wrote();
        }

        byte[] toByteArray() {
            return Arrays.copyOf(buf, size);
        }
    }

    /// `streamCopy`: `length` байтів з поточного місця `in` у поточне місце `out`.
    private static void streamCopy(Stream in, Stream out, long length) {
        if (length > in.size || in.pos > in.size - length) throw fail("кінець даних");
        if (length > out.reserved || out.pos > out.reserved - length) throw fail("бракує зарезервованого місця");
        int n = (int) length;
        out.room(n);
        System.arraycopy(in.buf, in.pos, out.buf, out.pos, n);
        out.pos += n;
        in.pos += n;
        out.wrote();
    }

    /// Сума 32-бітних слів (big-endian) у `[begin, end)`; неповне останнє слово доповнюється нулями справа —
    /// `BEcheckSum32` / `BEReadRestAsU32`.
    private static int checkSum32(byte[] buf, int begin, int end) {
        int sum = 0;
        for (int p = begin; p < end; p += 4) sum += wordPaddedWithZeros(buf, p, end);
        return sum;
    }

    private static int wordPaddedWithZeros(byte[] buf, int p, int end) {
        int word = 0;
        for (int k = 0; k < 4; k++) {
            int b = p + k < end ? buf[p + k] & 0xFF : 0;
            word = (word << 8) | b;
        }
        return word;
    }

    // ---------------------------------------------------------------------------------------------------------------
    // MTX: заголовок і три блоки LZCOMP (lzcomp/liblzcomp.c)
    // ---------------------------------------------------------------------------------------------------------------

    /// `unpackMtx`: заголовок MTX (версія, copyLimit, зсуви блоків 2 і 3; блок 1 починається з 10) і три розпаковані
    /// потоки CTF.
    private static byte[][] unpackMtx(byte[] buf) {
        Stream s = new Stream(buf, buf.length);
        int versionMagic = s.readU8();
        s.readU24(); // copyLimit — для розпакування не потрібен
        long[] offsets = {10, s.readU24(), s.readU24()};
        if (offsets[1] < offsets[0] || offsets[2] < offsets[1] || offsets[2] > s.size) throw fail("зсуви блоків MTX");
        long[] sizes = {offsets[1] - offsets[0], offsets[2] - offsets[1], s.size - offsets[2]};
        byte[][] out = new byte[3][];
        for (int i = 0; i < 3; ++i) {
            out[i] = unpackLzcomp(buf, (int) offsets[i], (int) sizes[i], versionMagic);
        }
        return out;
    }

    // ---------------------------------------------------------------------------------------------------------------
    // LZCOMP (lzcomp/lzcomp.c, гілка DECOMPRESS_ON)
    // ---------------------------------------------------------------------------------------------------------------

    private static final int LEN_MIN = 2;
    private static final int LEN_WIDTH = 3;
    private static final int BIT_RANGE = LEN_WIDTH - 1;
    private static final int DIST_MIN = 1;
    private static final int DIST_WIDTH = 3;
    private static final int MAX_2BYTE_DIST = 512;
    /// Найбільший розпакований блок (з RLE), далеко за межами справжніх шрифтів.
    private static final int MAX_DECODED_BLOCK_SIZE = 256 * 1024 * 1024;
    /// Скільки байтів «попереднього словника» стоїть перед даними, щоб копіювати можна було від самого початку.
    private static final int PRELOAD_SIZE = 2 * 32 * 96 + 4 * 256;

    /// `MTX_LZCOMP_UnPackMemory` + `Decode`.
    ///
    /// Об'єкт LZCOMP у libeot створено через `MTX_LZCOMP_Create1` (maxCopyDistance = 0x7fffffff), тож буфер копій
    /// ніколи не обмежений за розміром і гілка `ptr1_IsSizeLimited` (кільцевий буфер) недосяжна — її не перенесено.
    private static byte[] unpackLzcomp(byte[] data, int offset, int length, int version) {
        BitReader bits = new BitReader(data, offset, length);
        // Версія 1 — без RLE; інакше перший біт каже, чи вихід додатково стиснутий RLE.
        boolean usingRunLength = version != 1 && bits.inputBit();
        AdaptiveHuffman distCoder = new AdaptiveHuffman(bits, 1 << DIST_WIDTH);
        AdaptiveHuffman lenCoder = new AdaptiveHuffman(bits, 1 << LEN_WIDTH);
        int outLen = bits.readValue(24);

        // SetDistRange: скільки трійок бітів потрібно на відстань, і звідси — розмір алфавіту символів.
        int numDistRanges = 1;
        long distMax = DIST_MIN + (1L << (DIST_WIDTH * numDistRanges)) - 1;
        while (distMax < outLen) {
            numDistRanges++;
            distMax = DIST_MIN + (1L << (DIST_WIDTH * numDistRanges)) - 1;
        }
        int dup2 = 256 + (1 << LEN_WIDTH) * numDistRanges;
        int dup4 = dup2 + 1;
        int dup6 = dup4 + 1;
        int numSyms = dup6 + 1;

        byte[] window = new byte[outLen + PRELOAD_SIZE];
        AdaptiveHuffman symCoder = new AdaptiveHuffman(bits, numSyms);

        initializeModel(window);
        RunLengthOutput runLength = usingRunLength ? new RunLengthOutput(outLen) : null;
        final int base = PRELOAD_SIZE; // window[base + pos] — це ptr1[pos] у C
        int pos = 0;
        while (pos < outLen) {
            int symbol = symCoder.readSymbol();
            int value;
            if (symbol < 256) {
                value = symbol; // літерал
            } else if (symbol == dup2) {
                value = window[base + pos - 2] & 0xFF; // однобайтова копія
            } else if (symbol == dup4) {
                value = window[base + pos - 4] & 0xFF;
            } else if (symbol == dup6) {
                value = window[base + pos - 6] & 0xFF;
            } else {
                // Копія: довжина (символ + продовження з lenCoder), потім відстань.
                int ranges = (symbol - 256) / (1 << LEN_WIDTH) + 1;
                int copyLength = decodeLength(symbol, lenCoder, outLen);
                int distance = decodeDistance(distCoder, ranges);
                if (distance >= MAX_2BYTE_DIST) copyLength++;
                int start = pos - distance - copyLength + 1;
                if (copyLength > outLen - pos) throw fail("копія LZCOMP за межами");
                if ((long) distance + copyLength - 1 > (long) pos + PRELOAD_SIZE) throw fail("копія LZCOMP за межами");
                for (int j = 0; j < copyLength; j++) {
                    byte v = window[base + start + j];
                    window[base + pos++] = v;
                    if (runLength != null) runLength.save(v & 0xFF);
                }
                continue;
            }
            window[base + pos++] = (byte) value;
            if (runLength != null) runLength.save(value);
        }
        if (runLength != null) return runLength.toByteArray();
        return Arrays.copyOfRange(window, base, base + outLen);
    }

    /// `InitializeModel` для розпакування: пари (k, j) для k < 32, j < 96, а далі кожен байт 0..255 чотири рази.
    private static void initializeModel(byte[] window) {
        int i = 0;
        for (int k = 0; k < 32; k++) {
            for (int j = 0; j < 96; j++) {
                window[i++] = (byte) k;
                window[i++] = (byte) j;
            }
        }
        for (int j = 0; i < PRELOAD_SIZE && j < 256; j++) {
            window[i++] = (byte) j;
            window[i++] = (byte) j;
            window[i++] = (byte) j;
            window[i++] = (byte) j;
        }
    }

    /// `DecodeLength`: перші біти — з самого символу, далі по `BIT_RANGE` бітів з `lenCoder`, доки старший біт
    /// групи каже «є ще».
    private static int decodeLength(int symbol, AdaptiveHuffman lenCoder, int outLen) {
        final int mask = 1 << BIT_RANGE;
        int bits = (symbol - 256) % (1 << LEN_WIDTH);
        long value = 0;
        while (true) {
            boolean done = (bits & mask) == 0;
            bits &= ~mask;
            value <<= BIT_RANGE;
            value |= bits;
            if (value > outLen) throw fail("довжина LZCOMP за межами");
            if (done) break;
            bits = lenCoder.readSymbol();
        }
        return (int) value + LEN_MIN;
    }

    /// `DecodeDistance2`: `ranges` символів по `DIST_WIDTH` бітів, старші першими.
    private static int decodeDistance(AdaptiveHuffman distCoder, int ranges) {
        int value = 0;
        for (int i = ranges; i > 0; i--) {
            value <<= DIST_WIDTH;
            value |= distCoder.readSymbol();
        }
        return value + DIST_MIN;
    }

    /// `MTX_RUNLENGTHCOMP_SaveBytes`: розгортання RLE на льоту. Перший байт — це байт-«втеча»; далі «втеча, 0» —
    /// сам байт-втеча, «втеча, n, b» — n байтів b.
    private static final class RunLengthOutput {
        private static final int NORMAL = 0;
        private static final int SEEN_ESCAPE = 1;
        private static final int NEED_BYTE = 2;
        private static final int INITIAL = 100;

        private byte[] out;
        private int index;
        private int state = INITIAL;
        private int escape;
        private int count;

        RunLengthOutput(int initialSize) {
            out = new byte[Math.max(initialSize, 1)];
        }

        void save(int value) {
            if (state == NORMAL) {
                if (value == escape) {
                    state = SEEN_ESCAPE;
                } else {
                    grow(index + 1L);
                    out[index++] = (byte) value;
                }
            } else if (state == SEEN_ESCAPE) {
                count = value;
                if (count == 0) {
                    grow(index + 1L);
                    out[index++] = (byte) escape;
                    state = NORMAL;
                } else {
                    state = NEED_BYTE;
                }
            } else if (state == NEED_BYTE) {
                grow(index + (long) count);
                for (int i = count; i > 0; i--) out[index++] = (byte) value;
                state = NORMAL;
            } else {
                escape = value;
                state = NORMAL;
            }
        }

        /// `GrowOutput`: понад `MAX_DECODED_BLOCK_SIZE` — помилка; ріст кроками, що збільшуються в півтора раза.
        private void grow(long needed) {
            if (needed > MAX_DECODED_BLOCK_SIZE) throw fail("завеликий блок RLE");
            if (needed <= out.length) return;
            long size = Math.min(needed + (out.length >> 1), MAX_DECODED_BLOCK_SIZE);
            out = Arrays.copyOf(out, (int) size);
        }

        byte[] toByteArray() {
            return Arrays.copyOf(out, index);
        }
    }

    // ---------------------------------------------------------------------------------------------------------------
    // Біти й адаптивний Хаффман (lzcomp/bitio.c, lzcomp/ahuff.c)
    // ---------------------------------------------------------------------------------------------------------------

    /// `BITIO` у режимі читання: біти від старшого до молодшого.
    private static final class BitReader {
        private final byte[] data;
        private final int end;
        private int index;
        private int bitCount;
        private int bitBuffer;

        BitReader(byte[] data, int offset, int length) {
            this.data = data;
            this.index = offset;
            this.end = offset + length;
        }

        /// `MTX_BITIO_input_bit`.
        boolean inputBit() {
            if (bitCount-- == 0) {
                if (index >= end) throw fail("кінець даних LZCOMP");
                bitBuffer = data[index++] & 0xFF;
                bitCount = 7;
            }
            bitBuffer <<= 1;
            return (bitBuffer & 0x100) != 0;
        }

        /// `MTX_BITIO_ReadValue`.
        int readValue(int numberOfBits) {
            int value = 0;
            for (int i = numberOfBits - 1; i >= 0; i--) {
                value <<= 1;
                if (inputBit()) value |= 1;
            }
            return value;
        }
    }

    /// `AHUFF`: адаптивне дерево Хаффмана з правилом сусідів. Вузли 1..2·range−1 (1 — корінь), листя спершу на
    /// range..2·range−1; вага вузлів спадає з номером, після кожного символу вага на шляху до кореня зростає, а вузол
    /// міняється місцями з першим вузлом тієї ж ваги — точно як у C, бо від цього залежить кожен наступний код.
    private static final class AdaptiveHuffman {
        private static final int ROOT = 1;

        private final BitReader bits;
        private final int[] up;
        private final int[] left;
        private final int[] right;
        private final int[] code; // < 0 — внутрішній вузол, інакше символ
        private final int[] weight;
        private final int[] symbolIndex;

        /// `MTX_AHUFF_Create`: символи 0..range−1.
        AdaptiveHuffman(BitReader bits, int range) {
            this.bits = bits;
            int nodes = 2 * range;
            up = new int[nodes];
            left = new int[nodes];
            right = new int[nodes];
            code = new int[nodes];
            weight = new int[nodes];
            symbolIndex = new int[range];
            for (int i = 2; i < nodes; i++) {
                up[i] = i / 2;
                weight[i] = 1;
            }
            for (int i = 1; i < range; i++) {
                left[i] = 2 * i;
                right[i] = 2 * i + 1;
            }
            for (int i = 0; i < range; i++) {
                code[i] = -1;
                code[range + i] = i;
                left[range + i] = -1;
                right[range + i] = -1;
                symbolIndex[i] = range + i;
            }
            // init_weight(ROOT): у початковому дереві діти вузла i — це 2i і 2i+1, тож досить пройти знизу вгору.
            for (int i = range - 1; i >= ROOT; i--) weight[i] = weight[left[i]] + weight[right[i]];

            if (range > 256 && range < 512) {
                // Алфавіт символів LZCOMP: наперед «підігріти» 256, 257 і DUP2, DUP4 (DUP6 — range−1 — ні).
                updateWeight(symbolIndex[256]);
                updateWeight(symbolIndex[257]);
                for (int i = 0; i < 12; i++) updateWeight(symbolIndex[range - 3]);
                for (int i = 0; i < 6; i++) updateWeight(symbolIndex[range - 2]);
            } else {
                for (int j = 0; j < 2; j++) {
                    for (int i = 0; i < range; i++) updateWeight(symbolIndex[i]);
                }
            }
        }

        /// `SwapNodes`: міняє вузли місцями, лишаючи кожному місцю його батька.
        private void swapNodes(int a, int b) {
            int upa = up[a];
            int upb = up[b];
            int t = left[a];
            left[a] = left[b];
            left[b] = t;
            t = right[a];
            right[a] = right[b];
            right[b] = t;
            t = code[a];
            code[a] = code[b];
            code[b] = t;
            t = weight[a];
            weight[a] = weight[b];
            weight[b] = t;
            up[a] = upa;
            up[b] = upb;

            int c = code[a];
            if (c < 0) {
                up[left[a]] = a;
                up[right[a]] = a;
            } else {
                symbolIndex[c] = a;
            }
            c = code[b];
            if (c < 0) {
                up[left[b]] = b;
                up[right[b]] = b;
            } else {
                symbolIndex[c] = b;
            }
        }

        /// `UpdateWeight`: +1 до ваги вузла `a` і всіх його предків, зберігаючи правило сусідів.
        private void updateWeight(int a) {
            while (a != ROOT) {
                int weightA = weight[a];
                int b = a - 1;
                if (weight[b] == weightA) {
                    do {
                        b--;
                    } while (weight[b] == weightA);
                    b++;
                    if (b > ROOT) {
                        swapNodes(a, b);
                        a = b;
                    }
                }
                weight[a] = ++weightA;
                a = up[a];
            }
            weight[a]++;
        }

        /// `MTX_AHUFF_ReadSymbol`: від кореня біт за бітом до листка (1 — праворуч), потім оновити ваги.
        int readSymbol() {
            int a = ROOT;
            int symbol;
            do {
                a = bits.inputBit() ? right[a] : left[a];
                symbol = code[a];
            } while (symbol < 0);
            updateWeight(a);
            return symbol;
        }
    }

    // ---------------------------------------------------------------------------------------------------------------
    // Таблиці шрифту (ctf/SFNTContainer.c, ctf/parseTTF.c)
    // ---------------------------------------------------------------------------------------------------------------

    /// Одна таблиця (`struct SFNTTable`).
    private static final class Table {
        final byte[] tag;
        /// `null` — таблицю не заповнено (у C — `buf == NULL`).
        byte[] buf;
        int bufSize;
        /// У CTF — звідки читати; під час запису TTF — де таблиця лягла.
        long offset;
        int checksum;

        Table(byte[] tag) {
            this.tag = tag;
        }
    }

    /// `struct SFNTContainer`: таблиці в порядку каталогу CTF.
    private static final class Container {
        final List<Table> tables = new ArrayList<>();
        boolean isTtf;
    }

    private static boolean isTag(byte[] tag, String name) {
        for (int i = 0; i < 4; i++) {
            if (tag[i] != (byte) name.charAt(i)) return false;
        }
        return true;
    }

    private static byte[] tagBytes(String name) {
        byte[] tag = new byte[4];
        for (int i = 0; i < 4; i++) tag[i] = (byte) name.charAt(i);
        return tag;
    }

    /// `loadTableFromStream`: копія таблиці з потоку CTF як є.
    private static void loadTable(Table tbl, Stream s) {
        s.seekAbsolute(tbl.offset);
        tbl.buf = new byte[tbl.bufSize];
        Stream out = new Stream(tbl.buf, 0);
        out.reserved = tbl.bufSize;
        streamCopy(s, out, tbl.bufSize);
    }

    /// `TTFParseHead`: лише indexToLocFormat (зсув 50).
    private static int parseIndexToLocFormat(Table head) {
        if (head.bufSize < 52) throw fail("таблиця head закоротка");
        Stream s = new Stream(head.buf, head.bufSize);
        s.seekAbsolute(50);
        return s.readS16();
    }

    /// Те з `struct TTFmaxpData`, що потрібне для glyf.
    private static final class Maxp {
        int numGlyphs;
        int maxPoints;
        int maxContours;
        int maxSizeOfInstructions;
    }

    /// `TTFParseMaxp`: для версії 1.0 читаються всі 13 полів — закоротка таблиця теж помилка, як у C.
    private static Maxp parseMaxp(Table maxp) {
        Maxp m = new Maxp();
        Stream s = new Stream(maxp.buf, maxp.bufSize);
        long version = s.readU32();
        m.numGlyphs = s.readU16();
        if (version == 0x00010000L) {
            m.maxPoints = s.readU16();
            m.maxContours = s.readU16();
            s.readU16(); // maxComponentPoints
            s.readU16(); // maxComponentContours
            s.readU16(); // maxZones
            s.readU16(); // maxTwilightPoints
            s.readU16(); // maxStorage
            s.readU16(); // maxFunctionDefs
            s.readU16(); // maxInstructionDefs
            s.readU16(); // maxStackElements
            m.maxSizeOfInstructions = s.readU16();
            s.readU16(); // maxComponentElements
            s.readU16(); // maxComponentDepth
        }
        return m;
    }

    /// `dumpContainer`: заголовок SFNT, каталог, таблиці (кожна доповнена нулями до 4 байтів) і checkSumAdjustment у
    /// head = 0xB1B0AFBA − сума всього файла. Контрольна сума самої head у каталозі лишається порахованою з нулями на
    /// місці checkSumAdjustment — так робить libeot.
    private static byte[] dumpContainer(Container ctr) {
        List<Table> tables = ctr.tables;
        int numTables = tables.size();
        long requiredSize = 12 + 16L * numTables;
        for (Table tbl : tables) requiredSize += ((tbl.bufSize + 3L) / 4) * 4;
        Stream s = Stream.forWriting(requiredSize);

        // _writeOffsetTable
        int searchRange = (maxPowerOfTwo(numTables) * 16) & 0xFFFF;
        s.writeU32(ctr.isTtf ? 0x00010000 : 0x4F54544F);
        s.writeU16(numTables);
        s.writeU16(searchRange);
        s.writeU16(log2Floor(numTables));
        s.writeU16((numTables & 0xFFFF) * 16 - searchRange);

        int tableDirectoryOffset = s.pos;
        s.seekRelativeThroughReserve(16 * numTables);
        Table head = null;
        int chk = 0;
        for (Table tbl : tables) {
            if (isTag(tbl.tag, "head")) head = tbl;
            writeTableCheckingSum(tbl, s);
            chk += tbl.checksum;
        }
        if (head == null) throw fail("немає таблиці head");

        // _writeTableDirectory
        s.seekAbsolute(tableDirectoryOffset);
        for (Table tbl : tables) {
            for (int i = 0; i < 4; i++) s.writeU8(tbl.tag[i]);
            s.writeU32(tbl.checksum);
            s.writeU32((int) tbl.offset);
            s.writeU32(tbl.bufSize);
        }
        chk += checkSum32(s.buf, 0, s.pos);

        int finalChecksum = 0xB1B0AFBA - chk;
        s.seekAbsolute(head.offset + 8);
        s.writeU32(finalChecksum);
        return s.toByteArray();
    }

    /// `_writeTblCheckingSum`: таблиця словами по 4 байти (хвіст доповнено нулями) і їхня сума.
    private static void writeTableCheckingSum(Table tbl, Stream out) {
        tbl.checksum = 0;
        tbl.offset = out.pos;
        if (tbl.buf == null && tbl.bufSize != 0) throw fail("таблицю не заповнено");
        for (int p = 0; p < tbl.bufSize; p += 4) {
            int word = wordPaddedWithZeros(tbl.buf, p, tbl.bufSize);
            tbl.checksum += word;
            out.writeU32(word);
        }
    }

    /// `_maxpw`: найбільший степінь двійки, що не перевищує n (для 0 — 1).
    private static int maxPowerOfTwo(int n) {
        int ret = 1;
        while (n > 1) {
            ret *= 2;
            n /= 2;
        }
        return ret;
    }

    /// `_lgflr`: log₂ від `_maxpw(n)`.
    private static int log2Floor(int n) {
        int ret = 0;
        while (n > 1) {
            n /= 2;
            ++ret;
        }
        return ret;
    }

    // ---------------------------------------------------------------------------------------------------------------
    // CTF → таблиці TrueType (ctf/parseCTF.c)
    // ---------------------------------------------------------------------------------------------------------------

    /// `parseCTF`: потік 0 — каталог і таблиці (glyf у стисненому вигляді), потік 1 — дані push-інструкцій, потік 2 —
    /// решта інструкцій гліфів.
    private static Container parseCtf(Stream[] streams) {
        Container ctr = new Container();
        Stream s0 = streams[0];
        s0.readU32(); // scalarType
        int numTables = s0.readU16();
        s0.readU16(); // searchRange
        s0.readU16(); // entrySelector
        s0.readU16(); // rangeShift
        // Запис каталогу — 16 байтів: тег, контрольна сума, зсув, довжина.
        if (numTables > (s0.size - s0.pos) / 16) throw fail("каталог CTF");

        long totalTableSize = 0;
        for (int i = 0; i < numTables; ++i) {
            byte[] tag = new byte[4];
            for (int j = 0; j < 4; ++j) tag[j] = (byte) s0.readU8();
            if (isTag(tag, "hdmx") || isTag(tag, "VDMX")) {
                // libeot ці таблиці відкидає (пропускає контрольну суму, зсув і довжину).
                s0.seekRelative(12);
                continue;
            }
            Table tbl = new Table(tag);
            ctr.tables.add(tbl);
            s0.seekRelative(4); // контрольна сума з CTF не потрібна
            tbl.offset = s0.readU32();
            long length = s0.readU32();
            // Таблиці лежать у потоці 0 без перекриття, тож разом не довші за нього.
            if (length > s0.size - totalTableSize) throw fail("таблиця CTF довша за потік");
            tbl.bufSize = (int) length;
            totalTableSize += length;
        }

        Table glyf = null;
        Table loca = null;
        Table maxp = null;
        Table head = null;
        Table hmtx = null;
        for (Table tbl : ctr.tables) {
            boolean load = true;
            if (isTag(tbl.tag, "loca")) {
                loca = tbl;
                load = false;
            } else if (isTag(tbl.tag, "glyf")) {
                glyf = tbl;
                load = false;
            } else if (isTag(tbl.tag, "maxp")) {
                maxp = tbl;
            } else if (isTag(tbl.tag, "head")) {
                head = tbl;
            } else if (isTag(tbl.tag, "hmtx")) {
                hmtx = tbl;
            } else if (isTag(tbl.tag, "cvt ")) {
                unpackCvt(tbl, s0);
                load = false;
            }
            if (load) {
                loadTable(tbl, s0);
                if (isTag(tbl.tag, "head")) {
                    // checkSumAdjustment обнуляється: його буде пораховано наново.
                    if (tbl.bufSize < 12) throw fail("таблиця head закоротка");
                    for (int i = 8; i < 12; ++i) tbl.buf[i] = 0;
                }
            }
        }
        if (glyf != null && loca == null) {
            loca = new Table(tagBytes("loca"));
            ctr.tables.add(loca);
        }
        if (maxp == null) throw fail("немає таблиці maxp");
        if (head == null) throw fail("немає таблиці head");
        if (hmtx == null) throw fail("немає таблиці hmtx");
        int indexToLocFormat = parseIndexToLocFormat(head);
        Maxp maxpData = parseMaxp(maxp);
        if (glyf != null) {
            ctr.isTtf = true;
            populateGlyfAndLoca(glyf, loca, indexToLocFormat, maxpData, streams);
        }
        return ctr;
    }

    /// `unpackCVT`: кількість значень (uint16), далі кожне — різниця з попереднім у стислому записі.
    private static void unpackCvt(Table tbl, Stream in) {
        in.seekAbsolute(tbl.offset);
        int tableLength = in.readU16();
        // Кожне значення займає щонайменше байт.
        if (tableLength > in.size - in.pos) throw fail("таблиця cvt");
        Stream out = Stream.forWriting(tableLength * 2L);
        short lastValue = 0;
        for (int i = 0; i < tableLength; ++i) {
            int code = in.readU8();
            int val;
            if (code >= 248) {
                val = (short) (238 * (code - 247) + in.readU8());
            } else if (code >= 239) {
                val = (short) -(238 * (code - 239) + in.readU8());
            } else if (code == 238) {
                val = in.readS16();
            } else {
                val = code;
            }
            lastValue = (short) (lastValue + val); // переповнення тут задумане форматом
            out.writeU16(lastValue);
        }
        tbl.buf = out.buf;
        tbl.bufSize = out.size;
    }

    /// 255UShort (http://www.w3.org/Submission/MTX/#id_255USHORT).
    private static int read255UShort(Stream in) {
        int code = in.readU8();
        switch (code) {
            case 253:
                return in.readU16();
            case 255:
                return (253 + in.readU8()) & 0xFFFF;
            case 254:
                return (506 + in.readU8()) & 0xFFFF;
            default:
                return code;
        }
    }

    /// 255Short (http://www.w3.org/Submission/MTX/#id_255SHORT).
    private static short read255Short(Stream in) {
        int code = in.readU8();
        if (code == 253) return in.readS16();
        int sign = 1;
        if (code == 250) {
            sign = -1;
            code = in.readU8();
        }
        short out;
        switch (code) {
            case 255:
                out = (short) (250 + in.readU8());
                break;
            case 254:
                out = (short) (250 * 2 + in.readU8());
                break;
            default:
                out = (short) code;
        }
        return (short) (out * sign);
    }

    // ---------------------------------------------------------------------------------------------------------------
    // Push-інструкції з хоп-кодами (decodePushInstructions, _dpi_put, _dpi_dump)
    // ---------------------------------------------------------------------------------------------------------------

    private static final int NPUSHB = 0x40;
    private static final int NPUSHW = 0x41;
    private static final int PUSHB = 0xB0;
    private static final int PUSHW = 0xB8;

    /// Збирач значень для push: однотипні значення (байт 0..255 чи слово) йдуть одним PUSHB/PUSHW (до 8) або
    /// NPUSHB/NPUSHW (до 255).
    private static final class PushWriter {
        private final Stream out;
        private final short[] data;
        private int dataIndex;
        private boolean lastIsByte = true; // початкове значення ні на що не впливає — як і в C
        private int typeLastReadCount;

        PushWriter(Stream out, int capacity) {
            this.out = out;
            this.data = new short[capacity];
        }

        /// `_dpi_put`.
        void put(short value) {
            boolean isByte = value >= 0 && value < 256;
            if (isByte != lastIsByte || typeLastReadCount == 255) {
                dump();
                lastIsByte = isByte;
                typeLastReadCount = 0;
            }
            data[dataIndex++] = value;
            ++typeLastReadCount;
        }

        /// `_dpi_dump`.
        void dump() {
            if (typeLastReadCount <= 0) return;
            if (typeLastReadCount < 8) {
                out.writeU8((lastIsByte ? PUSHB : PUSHW) | (typeLastReadCount - 1));
            } else {
                out.writeU8(lastIsByte ? NPUSHB : NPUSHW);
                out.writeU8(typeLastReadCount);
            }
            for (int i = 0; i < typeLastReadCount; ++i) {
                short v = data[dataIndex - typeLastReadCount + i];
                if (lastIsByte) out.writeU8(v);
                else out.writeU16(v);
            }
        }

        short at(int index) {
            return data[index];
        }

        int count() {
            return dataIndex;
        }
    }

    /// `decodePushInstructions` (http://www.w3.org/Submission/MTX/#HopCodes): `pushCount` значень з потоку 1;
    /// 0xFB: A B 0xFB C → A B A C A, 0xFC: A B 0xFC C D → A B A C A D A.
    private static void decodePushInstructions(Stream in, Stream out, int pushCount) {
        int remaining = pushCount;
        // Щонайбільше п'ять значень із трьох байтів (хоп-код 0xFC).
        if (3L * pushCount > 5L * (in.size - in.pos)) throw fail("потік push-даних неповний");
        PushWriter w = new PushWriter(out, pushCount);
        while (remaining != 0) {
            int code = in.peekU8();
            switch (code) {
                case 0xFB: {
                    if (remaining < 3) throw fail("хоп-код 0xFB");
                    remaining -= 3;
                    if (w.count() < 2) throw fail("хоп-код 0xFB");
                    short prev = w.at(w.count() - 2);
                    in.readU8();
                    w.put(prev);
                    w.put(read255Short(in));
                    w.put(prev);
                    break;
                }
                case 0xFC: {
                    if (remaining < 5) throw fail("хоп-код 0xFC");
                    remaining -= 5;
                    if (w.count() < 2) throw fail("хоп-код 0xFC");
                    short prev = w.at(w.count() - 2);
                    in.readU8();
                    w.put(prev);
                    w.put(read255Short(in));
                    w.put(prev);
                    w.put(read255Short(in));
                    w.put(prev);
                    break;
                }
                default:
                    w.put(read255Short(in));
                    --remaining;
                    break;
            }
        }
        w.dump();
    }

    // ---------------------------------------------------------------------------------------------------------------
    // Гліфи (decodeGlyph, decodeSimpleGlyph, decodeCompositeGlyph, populateGlyfAndLoca)
    // ---------------------------------------------------------------------------------------------------------------

    /// Трійкове кодування точок (http://www.w3.org/Submission/MTX/#TripletEncoding), індекс — 7 молодших бітів
    /// прапорця: {байтів разом із прапорцем, бітів X, бітів Y, додаток X, додаток Y, знак X, знак Y}.
    private static final int[][] TRIPLET_ENCODINGS = {
            {2, 0, 8, 0, 0, 0, -1}, {2, 0, 8, 0, 0, 0, 1}, {2, 0, 8, 0, 256, 0, -1}, {2, 0, 8, 0, 256, 0, 1},
            {2, 0, 8, 0, 512, 0, -1}, {2, 0, 8, 0, 512, 0, 1}, {2, 0, 8, 0, 768, 0, -1}, {2, 0, 8, 0, 768, 0, 1},
            {2, 0, 8, 0, 1024, 0, -1}, {2, 0, 8, 0, 1024, 0, 1}, {2, 8, 0, 0, 0, -1, 0}, {2, 8, 0, 0, 0, 1, 0},
            {2, 8, 0, 256, 0, -1, 0}, {2, 8, 0, 256, 0, 1, 0}, {2, 8, 0, 512, 0, -1, 0}, {2, 8, 0, 512, 0, 1, 0},
            {2, 8, 0, 768, 0, -1, 0}, {2, 8, 0, 768, 0, 1, 0}, {2, 8, 0, 1024, 0, -1, 0}, {2, 8, 0, 1024, 0, 1, 0},
            {2, 4, 4, 1, 1, -1, -1}, {2, 4, 4, 1, 1, 1, -1}, {2, 4, 4, 1, 1, -1, 1}, {2, 4, 4, 1, 1, 1, 1},
            {2, 4, 4, 1, 17, -1, -1}, {2, 4, 4, 1, 17, 1, -1}, {2, 4, 4, 1, 17, -1, 1}, {2, 4, 4, 1, 17, 1, 1},
            {2, 4, 4, 1, 33, -1, -1}, {2, 4, 4, 1, 33, 1, -1}, {2, 4, 4, 1, 33, -1, 1}, {2, 4, 4, 1, 33, 1, 1},
            {2, 4, 4, 1, 49, -1, -1}, {2, 4, 4, 1, 49, 1, -1}, {2, 4, 4, 1, 49, -1, 1}, {2, 4, 4, 1, 49, 1, 1},
            {2, 4, 4, 17, 1, -1, -1}, {2, 4, 4, 17, 1, 1, -1}, {2, 4, 4, 17, 1, -1, 1}, {2, 4, 4, 17, 1, 1, 1},
            {2, 4, 4, 17, 17, -1, -1}, {2, 4, 4, 17, 17, 1, -1}, {2, 4, 4, 17, 17, -1, 1}, {2, 4, 4, 17, 17, 1, 1},
            {2, 4, 4, 17, 33, -1, -1}, {2, 4, 4, 17, 33, 1, -1}, {2, 4, 4, 17, 33, -1, 1}, {2, 4, 4, 17, 33, 1, 1},
            {2, 4, 4, 17, 49, -1, -1}, {2, 4, 4, 17, 49, 1, -1}, {2, 4, 4, 17, 49, -1, 1}, {2, 4, 4, 17, 49, 1, 1},
            {2, 4, 4, 33, 1, -1, -1}, {2, 4, 4, 33, 1, 1, -1}, {2, 4, 4, 33, 1, -1, 1}, {2, 4, 4, 33, 1, 1, 1},
            {2, 4, 4, 33, 17, -1, -1}, {2, 4, 4, 33, 17, 1, -1}, {2, 4, 4, 33, 17, -1, 1}, {2, 4, 4, 33, 17, 1, 1},
            {2, 4, 4, 33, 33, -1, -1}, {2, 4, 4, 33, 33, 1, -1}, {2, 4, 4, 33, 33, -1, 1}, {2, 4, 4, 33, 33, 1, 1},
            {2, 4, 4, 33, 49, -1, -1}, {2, 4, 4, 33, 49, 1, -1}, {2, 4, 4, 33, 49, -1, 1}, {2, 4, 4, 33, 49, 1, 1},
            {2, 4, 4, 49, 1, -1, -1}, {2, 4, 4, 49, 1, 1, -1}, {2, 4, 4, 49, 1, -1, 1}, {2, 4, 4, 49, 1, 1, 1},
            {2, 4, 4, 49, 17, -1, -1}, {2, 4, 4, 49, 17, 1, -1}, {2, 4, 4, 49, 17, -1, 1}, {2, 4, 4, 49, 17, 1, 1},
            {2, 4, 4, 49, 33, -1, -1}, {2, 4, 4, 49, 33, 1, -1}, {2, 4, 4, 49, 33, -1, 1}, {2, 4, 4, 49, 33, 1, 1},
            {2, 4, 4, 49, 49, -1, -1}, {2, 4, 4, 49, 49, 1, -1}, {2, 4, 4, 49, 49, -1, 1}, {2, 4, 4, 49, 49, 1, 1},
            {3, 8, 8, 1, 1, -1, -1}, {3, 8, 8, 1, 1, 1, -1}, {3, 8, 8, 1, 1, -1, 1}, {3, 8, 8, 1, 1, 1, 1},
            {3, 8, 8, 1, 257, -1, -1}, {3, 8, 8, 1, 257, 1, -1}, {3, 8, 8, 1, 257, -1, 1}, {3, 8, 8, 1, 257, 1, 1},
            {3, 8, 8, 1, 513, -1, -1}, {3, 8, 8, 1, 513, 1, -1}, {3, 8, 8, 1, 513, -1, 1}, {3, 8, 8, 1, 513, 1, 1},
            {3, 8, 8, 257, 1, -1, -1}, {3, 8, 8, 257, 1, 1, -1}, {3, 8, 8, 257, 1, -1, 1}, {3, 8, 8, 257, 1, 1, 1},
            {3, 8, 8, 257, 257, -1, -1}, {3, 8, 8, 257, 257, 1, -1}, {3, 8, 8, 257, 257, -1, 1},
            {3, 8, 8, 257, 257, 1, 1},
            {3, 8, 8, 257, 513, -1, -1}, {3, 8, 8, 257, 513, 1, -1}, {3, 8, 8, 257, 513, -1, 1},
            {3, 8, 8, 257, 513, 1, 1},
            {3, 8, 8, 513, 1, -1, -1}, {3, 8, 8, 513, 1, 1, -1}, {3, 8, 8, 513, 1, -1, 1}, {3, 8, 8, 513, 1, 1, 1},
            {3, 8, 8, 513, 257, -1, -1}, {3, 8, 8, 513, 257, 1, -1}, {3, 8, 8, 513, 257, -1, 1},
            {3, 8, 8, 513, 257, 1, 1},
            {3, 8, 8, 513, 513, -1, -1}, {3, 8, 8, 513, 513, 1, -1}, {3, 8, 8, 513, 513, -1, 1},
            {3, 8, 8, 513, 513, 1, 1},
            {4, 12, 12, 0, 0, -1, -1}, {4, 12, 12, 0, 0, 1, -1}, {4, 12, 12, 0, 0, -1, 1}, {4, 12, 12, 0, 0, 1, 1},
            {5, 16, 16, 0, 0, -1, -1}, {5, 16, 16, 0, 0, 1, -1}, {5, 16, 16, 0, 0, -1, 1}, {5, 16, 16, 0, 0, 1, 1},
    };

    /// `readNBits`: `n` бітів (старший перший) з байтів, що починаються з `start`, від біта `bitOffset`.
    private static int readBits(byte[] buf, int start, int bitOffset, int n) {
        int value = 0;
        for (int i = 0; i < n; i++) {
            int bit = bitOffset + i;
            value = (value << 1) | ((buf[start + (bit >> 3)] >> (7 - (bit & 7))) & 1);
        }
        return value;
    }

    /// `populateGlyfAndLoca`: відновлює glyf із потоку 0 (з push-даними з потоку 1 та інструкціями з потоку 2) і
    /// будує loca. Місце для glyf «резервується» так само, як у C: запис понад межу, яку дає maxp, — помилка.
    private static void populateGlyfAndLoca(Table glyf, Table loca, int indexToLocFormat, Maxp maxp,
                                            Stream[] streams) {
        Stream s0 = streams[0];
        s0.seekAbsolute(glyf.offset);
        streams[1].pos = 0;
        streams[2].pos = 0;
        long maxSimpleGlyphSize = 10 + 2L * maxp.maxContours + 2 + maxp.maxSizeOfInstructions + maxp.maxPoints * 5L;
        long maxCompoundGlyphSize = 26 + maxp.maxSizeOfInstructions;
        long maxGlyphSize = Math.max(maxSimpleGlyphSize, maxCompoundGlyphSize);
        long maxTableSize = maxp.numGlyphs * maxGlyphSize;
        if (maxTableSize > 0xFFFFFFFFL) throw fail("завелика таблиця glyf");
        // Жоден вхідний байт не дає більше п'яти байтів glyf.
        long maxFromInput = 5 * ((long) streams[0].size + streams[1].size + streams[2].size);
        if (maxTableSize > maxFromInput) maxTableSize = maxFromInput;

        Stream out = Stream.forWriting(maxTableSize);
        boolean shortLoca = indexToLocFormat == 0;
        Stream locaOut = Stream.forWriting((shortLoca ? 2L : 4L) * (maxp.numGlyphs + 1));
        if (shortLoca) locaOut.writeU16(0);
        else locaOut.writeU32(0);
        for (int i = 0; i < maxp.numGlyphs; ++i) {
            decodeGlyph(streams, out);
            if (out.pos % 2 != 0) out.writeU8(0); // гліфи вирівняно на 2 байти
            if (shortLoca) locaOut.writeU16(out.pos / 2);
            else locaOut.writeU32(out.pos);
        }
        glyf.buf = out.buf;
        glyf.bufSize = out.size;
        loca.buf = locaOut.buf;
        loca.bufSize = locaOut.size;
    }

    /// `decodeGlyph`: від'ємна кількість контурів — складений гліф; 0x7FFF — далі справжня кількість і рамка,
    /// інакше рамку рахуємо самі.
    private static void decodeGlyph(Stream[] streams, Stream out) {
        Stream in = streams[0];
        int numContours = in.readS16();
        if (numContours < 0) {
            decodeCompositeGlyph(streams, out);
            return;
        }
        int xMin = 0;
        int yMin = 0;
        int xMax = 0;
        int yMax = 0;
        boolean calculateBoundingBox = false;
        if (numContours == 0x7FFF) {
            numContours = in.readS16();
            xMin = in.readS16();
            yMin = in.readS16();
            xMax = in.readS16();
            yMax = in.readS16();
        } else {
            calculateBoundingBox = true;
        }
        decodeSimpleGlyph(numContours, streams, out, calculateBoundingBox, xMin, yMin, xMax, yMax);
    }

    /// `_dsg_makeFlags`: прапорець точки TrueType без повторів (ON_CURVE, X/Y_SHORT, X/Y_SAME).
    private static int makeFlags(int x, int y, boolean onCurve, boolean firstTime) {
        int ret = 0;
        if (onCurve) ret |= 0x01;
        if (!firstTime && x == 0) {
            ret |= 0x10;
        } else if (-256 < x && x < 0) {
            ret |= 0x02;
        } else if (0 <= x && x < 256) {
            ret |= 0x02 | 0x10; // тут 0x10 означає «X додатний»
        }
        if (!firstTime && y == 0) {
            ret |= 0x20;
        } else if (-256 < y && y < 0) {
            ret |= 0x04;
        } else if (0 <= y && y < 256) {
            ret |= 0x04 | 0x20; // тут 0x20 означає «Y додатний»
        }
        return ret;
    }

    /// Координата точки в glyf: 0 для не першої точки не пишеться, коротка — байт модуля, інша — int16.
    private static void writeCoordinate(Stream out, int v, boolean first) {
        if (first || v != 0) {
            if (-256 < v && v < 0) v = -v;
            if (0 <= v && v < 256) out.writeU8(v);
            else out.writeU16(v);
        }
    }

    /// `decodeSimpleGlyph`: кінці контурів, прапорці й координати з трійкового кодування, інструкції; рамка — з точок
    /// або та, що прийшла.
    private static void decodeSimpleGlyph(int numContours, Stream[] streams, Stream out, boolean calculateBoundingBox,
                                          int minX, int minY, int maxX, int maxY) {
        if (numContours == 0) return;
        Stream in = streams[0];
        // Кожен контур — щонайменше байт кількості точок (від'ємне число в C стає величезним unsigned).
        if ((numContours & 0xFFFFFFFFL) > in.size - in.pos) throw fail("кількість контурів");
        out.writeU16(numContours);
        int boundingBoxLocation = 0;
        if (calculateBoundingBox) {
            boundingBoxLocation = out.pos;
            out.seekRelativeThroughReserve(8);
            minX = Short.MAX_VALUE;
            minY = Short.MAX_VALUE;
            maxX = Short.MIN_VALUE;
            maxY = Short.MIN_VALUE;
        } else {
            out.writeU16(minX);
            out.writeU16(minY);
            out.writeU16(maxX);
            out.writeU16(maxY);
        }
        long totalPoints = 0;
        for (int i = 0; i < numContours; ++i) {
            if (i == 0) totalPoints = 1;
            totalPoints += read255UShort(in);
            out.writeU16((int) (totalPoints - 1)); // endPtsOfContours
        }
        // Кожна точка — щонайменше байт прапорця.
        if (totalPoints > in.size - in.pos) throw fail("кількість точок");
        int points = (int) totalPoints;
        int[] flags = new int[points];
        short[] xCoords = new short[points];
        short[] yCoords = new short[points];
        for (int i = 0; i < points; ++i) flags[i] = in.readU8();

        int currX = 0;
        int currY = 0;
        for (int i = 0; i < points; ++i) {
            int[] enc = TRIPLET_ENCODINGS[flags[i] & 0x7F];
            int moreBytes = enc[0] - 1;
            if ((long) in.pos + moreBytes > in.size) throw fail("координати точок");
            // У C біти читаються з окремого під-потоку довжиною moreBytes і мають вичерпати його рівно.
            if (enc[1] + enc[2] != 8 * moreBytes) throw fail("трійкове кодування");
            int dx = readBits(in.buf, in.pos, 0, enc[1]);
            int dy = readBits(in.buf, in.pos, enc[1], enc[2]);
            in.seekRelative(moreBytes);
            xCoords[i] = (short) (enc[5] * (dx + enc[3]));
            currX += xCoords[i];
            yCoords[i] = (short) (enc[6] * (dy + enc[4]));
            currY += yCoords[i];
            // Координати в glyf — int16.
            if (currX < Short.MIN_VALUE || currX > Short.MAX_VALUE || currY < Short.MIN_VALUE
                    || currY > Short.MAX_VALUE) {
                throw fail("координата поза int16");
            }
            minX = Math.min(minX, currX);
            maxX = Math.max(maxX, currX);
            minY = Math.min(minY, currY);
            maxY = Math.max(maxY, currY);
        }

        // Довжина інструкцій стане відома лише після них: місце під неї пропускаємо й заповнюємо потім.
        int codeSizeLocation = out.pos;
        out.seekRelativeThroughReserve(2);
        int pushCount = read255UShort(in);
        decodePushInstructions(streams[1], out, pushCount);
        int codeSize = read255UShort(in);
        streamCopy(streams[2], out, codeSize);
        long unpackedCodeSize = out.pos - (codeSizeLocation + 2L);
        if (unpackedCodeSize > 0xFFFF) throw fail("задовгі інструкції");

        for (int i = 0; i < points; ++i) {
            out.writeU8(makeFlags(xCoords[i], yCoords[i], (flags[i] & 0x80) == 0, i == 0));
        }
        for (int i = 0; i < points; ++i) writeCoordinate(out, xCoords[i], i == 0);
        for (int i = 0; i < points; ++i) writeCoordinate(out, yCoords[i], i == 0);

        int currPos = out.pos;
        out.seekAbsoluteThroughReserve(codeSizeLocation);
        out.writeU16((int) unpackedCodeSize);
        out.seekAbsoluteThroughReserve(currPos);
        if (calculateBoundingBox) {
            int endPos = out.pos;
            out.seekAbsoluteThroughReserve(boundingBoxLocation);
            out.writeU16(minX);
            out.writeU16(minY);
            out.writeU16(maxX);
            out.writeU16(maxY);
            out.seekAbsoluteThroughReserve(endPos);
        }
    }

    private static final int FLG_ARGS_WORDS = 0x1;
    private static final int FLG_HAVE_SCALE = 0x8;
    private static final int FLG_MORE_COMPONENTS = 0x20;
    private static final int FLG_HAVE_XY_SCALE = 0x40;
    private static final int FLG_HAVE_2_BY_2 = 0x80;
    private static final int FLG_HAVE_INSTR = 0x100;

    /// `decodeCompositeGlyph`: складений гліф переноситься майже як є; кількість контурів у виході завжди −1, а
    /// інструкції (якщо є) розгортаються так само, як у простого.
    private static void decodeCompositeGlyph(Stream[] streams, Stream out) {
        Stream in = streams[0];
        out.writeU16(-1);
        int minX = in.readS16();
        int minY = in.readS16();
        int maxX = in.readS16();
        int maxY = in.readS16();
        out.writeU16(minX);
        out.writeU16(minY);
        out.writeU16(maxX);
        out.writeU16(maxY);
        int flags;
        do {
            flags = in.readU16();
            out.writeU16(flags);
            streamCopy(in, out, 2); // індекс гліфа
            int argsLength = (flags & FLG_ARGS_WORDS) != 0 ? 4 : 2;
            streamCopy(in, out, argsLength);
            int transformBytes = 0;
            if ((flags & FLG_HAVE_2_BY_2) != 0) {
                transformBytes = 8;
            } else if ((flags & FLG_HAVE_XY_SCALE) != 0) {
                transformBytes = 4;
            } else if ((flags & FLG_HAVE_SCALE) != 0) {
                transformBytes = 2;
            }
            streamCopy(in, out, transformBytes);
        } while ((flags & FLG_MORE_COMPONENTS) != 0);
        if ((flags & FLG_HAVE_INSTR) != 0) {
            int numInstrLocation = out.pos;
            out.seekRelativeThroughReserve(2);
            int pushCount = read255UShort(in);
            decodePushInstructions(streams[1], out, pushCount);
            int codeSize = read255UShort(in);
            streamCopy(streams[2], out, codeSize);
            long numInstr = out.pos - (numInstrLocation + 2L);
            if (numInstr > 0xFFFF) throw fail("задовгі інструкції");
            int currPos = out.pos;
            out.seekAbsoluteThroughReserve(numInstrLocation);
            out.writeU16((int) numInstr);
            out.seekAbsoluteThroughReserve(currPos);
        }
    }
}
