package com.documentplatform.images.testkit;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.zip.CRC32;

/**
 * Good made-up files broken on purpose, one way each, the way scanners, transfers and attackers break them. Every
 * method takes a file from {@link TestImages} and returns a changed copy.
 */
public final class Damaged {

    private Damaged() {
    }

    /** The first {@code keep} bytes only. */
    public static byte[] truncated(byte[] file, int keep) {
        return Arrays.copyOf(file, keep);
    }

    /** Not an image at all (made-up text). */
    public static byte[] notAnImage() {
        return "Made-up notes, not an image.\n".getBytes(StandardCharsets.US_ASCII);
    }

    /** A BigTIFF header (not supported) and nothing else of use. */
    public static byte[] bigTiff() {
        return new byte[] {'I', 'I', 43, 0, 8, 0, 0, 0, 16, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0};
    }

    // ---- TIFF ----

    /** The last page's next-IFD offset points back to the first page: an endless page chain. */
    public static byte[] tiffIfdLoop(byte[] tiff) {
        Tiff t = new Tiff(tiff);
        int first = t.firstIfd();
        int ifd = first;
        while (t.next(ifd) != 0) ifd = t.next(ifd);
        t.setNext(ifd, first);
        return t.bytes();
    }

    /** The first page's next-IFD offset points beyond the end of the file. */
    public static byte[] tiffOffsetBeyondEnd(byte[] tiff) {
        Tiff t = new Tiff(tiff);
        t.setNext(t.firstIfd(), tiff.length + 1000);
        return t.bytes();
    }

    /** The first page claims {@code w} x {@code h} pixels (the data stays as it was). */
    public static byte[] tiffClaimingSize(byte[] tiff, long w, long h) {
        Tiff t = new Tiff(tiff);
        t.setLong(t.firstIfd(), 256, w);
        t.setLong(t.firstIfd(), 257, h);
        return t.bytes();
    }

    /** The first page of a tiled TIFF claims tiles of {@code w} x {@code h} pixels (the data stays as it was). */
    public static byte[] tiffClaimingTile(byte[] tiledTiff, long w, long h) {
        Tiff t = new Tiff(tiledTiff);
        t.setLong(t.firstIfd(), 322, w);
        t.setLong(t.firstIfd(), 323, h);
        return t.bytes();
    }

    /** The first page's first BitsPerSample value set to {@code bits}. */
    public static byte[] tiffBits(byte[] tiff, int bits) {
        Tiff t = new Tiff(tiff);
        t.setFirstValue(t.firstIfd(), 258, bits);
        return t.bytes();
    }

    /**
     * The first page says its samples are floating point (SampleFormat 3), by turning its ResolutionUnit entry into a
     * SampleFormat entry.
     */
    public static byte[] tiffFloatSamples(byte[] tiff) {
        Tiff t = new Tiff(tiff);
        int e = t.entry(t.firstIfd(), 296);
        t.buf.putShort(e, (short) 339);
        t.setShort(t.firstIfd(), 339, 3);
        return t.bytes();
    }

    /** The first page's compression tag set to {@code compression} (6 = old-style JPEG). */
    public static byte[] tiffCompression(byte[] tiff, int compression) {
        Tiff t = new Tiff(tiff);
        t.setShort(t.firstIfd(), 259, compression);
        return t.bytes();
    }

    /** The first page's first strip has a byte count of zero. */
    public static byte[] tiffZeroStrip(byte[] tiff) {
        Tiff t = new Tiff(tiff);
        t.setFirstValue(t.firstIfd(), 279, 0);
        return t.bytes();
    }

    /** The first page's first strip starts beyond the end of the file. */
    public static byte[] tiffStripBeyondEnd(byte[] tiff) {
        Tiff t = new Tiff(tiff);
        t.setFirstValue(t.firstIfd(), 273, tiff.length + 5000L);
        return t.bytes();
    }

    // ---- JPEG ----

    /** The end-of-image marker removed (a transfer cut short just at the end). */
    public static byte[] jpegWithoutEnd(byte[] jpeg) {
        return Arrays.copyOf(jpeg, jpeg.length - 2);
    }

    /** The baseline frame marker (SOF0) changed to arithmetic coding (SOF9). */
    public static byte[] jpegArithmetic(byte[] jpeg) {
        return jpegFrame(jpeg, 0xC9);
    }

    /** The baseline frame marker (SOF0) changed to lossless (SOF3). */
    public static byte[] jpegLossless(byte[] jpeg) {
        return jpegFrame(jpeg, 0xC3);
    }

    /** The frame header claims {@code w} x {@code h} pixels (each at most 65535). */
    public static byte[] jpegClaimingSize(byte[] jpeg, int w, int h) {
        byte[] j = jpeg.clone();
        int sof = jpegSegment(j, 0xC0);
        j[sof + 5] = (byte) (h >> 8);
        j[sof + 6] = (byte) h;
        j[sof + 7] = (byte) (w >> 8);
        j[sof + 8] = (byte) w;
        return j;
    }

    /** Bytes in the middle of the scan replaced by restart markers that do not belong there. */
    public static byte[] jpegGarbledScan(byte[] jpeg) {
        byte[] j = jpeg.clone();
        int sos = jpegSegment(j, 0xDA);
        int start = sos + 2 + (((j[sos + 2] & 0xFF) << 8) | (j[sos + 3] & 0xFF));
        for (int i = start + 20; i < j.length - 40; i += 2) {
            j[i] = (byte) 0xFF;
            j[i + 1] = (byte) 0xD3;
        }
        return j;
    }

    private static byte[] jpegFrame(byte[] jpeg, int marker) {
        byte[] j = jpeg.clone();
        j[jpegSegment(j, 0xC0) + 1] = (byte) marker;
        return j;
    }

    /** The position of the first segment with this marker (its FF byte). */
    static int jpegSegment(byte[] j, int marker) {
        int i = 2;
        while (i + 4 <= j.length && (j[i] & 0xFF) == 0xFF) {
            if ((j[i + 1] & 0xFF) == marker) return i;
            i += 2 + (((j[i + 2] & 0xFF) << 8) | (j[i + 3] & 0xFF));
        }
        throw new IllegalArgumentException("no segment " + Integer.toHexString(marker));
    }

    // ---- PNG ----

    /** One byte of the image data changed, so its chunk's CRC no longer matches. */
    public static byte[] pngBadCrc(byte[] png) {
        byte[] p = png.clone();
        int idat = pngChunk(p, "IDAT");
        p[idat + 8 + 4] ^= 0x55;
        return p;
    }

    /** Made-up bytes after the end chunk. */
    public static byte[] pngTrailing(byte[] png) {
        byte[] out = Arrays.copyOf(png, png.length + 16);
        Arrays.fill(out, png.length, out.length, (byte) 0x42);
        return out;
    }

    /** An animation control chunk (APNG) after the header. */
    public static byte[] apng(byte[] png) {
        byte[] data = ByteBuffer.allocate(8).putInt(2).putInt(0).array();
        return pngInsertAfterHeader(png, chunk("acTL", data));
    }

    /** The header claims {@code w} x {@code h} pixels, with a correct CRC. */
    public static byte[] pngClaimingSize(byte[] png, int w, int h) {
        byte[] p = png.clone();
        int ihdr = pngChunk(p, "IHDR");
        ByteBuffer.wrap(p, ihdr + 8, 8).putInt(w).putInt(h);
        CRC32 crc = new CRC32();
        crc.update(p, ihdr + 4, 4 + 13);
        ByteBuffer.wrap(p, ihdr + 8 + 13, 4).putInt((int) crc.getValue());
        return p;
    }

    private static byte[] pngInsertAfterHeader(byte[] png, byte[] chunk) {
        int at = pngChunk(png, "IHDR") + 8 + 13 + 4;
        byte[] out = new byte[png.length + chunk.length];
        System.arraycopy(png, 0, out, 0, at);
        System.arraycopy(chunk, 0, out, at, chunk.length);
        System.arraycopy(png, at, out, at + chunk.length, png.length - at);
        return out;
    }

    private static byte[] chunk(String type, byte[] data) {
        ByteBuffer b = ByteBuffer.allocate(12 + data.length);
        b.putInt(data.length);
        byte[] t = type.getBytes(StandardCharsets.US_ASCII);
        b.put(t).put(data);
        CRC32 crc = new CRC32();
        crc.update(t);
        crc.update(data);
        b.putInt((int) crc.getValue());
        return b.array();
    }

    /** The position of the first chunk of this type (its length field). */
    static int pngChunk(byte[] p, String type) {
        int i = 8;
        while (i + 8 <= p.length) {
            int len = ByteBuffer.wrap(p, i, 4).getInt();
            if (new String(p, i + 4, 4, StandardCharsets.US_ASCII).equals(type)) return i;
            i += 12 + len;
        }
        throw new IllegalArgumentException("no chunk " + type);
    }

    // ---- A small TIFF editor ----

    private static final class Tiff {
        private final byte[] b;
        final ByteBuffer buf;

        Tiff(byte[] tiff) {
            b = tiff.clone();
            buf = ByteBuffer.wrap(b).order(b[0] == 'I' ? ByteOrder.LITTLE_ENDIAN : ByteOrder.BIG_ENDIAN);
        }

        byte[] bytes() {
            return b;
        }

        int firstIfd() {
            return buf.getInt(4);
        }

        int count(int ifd) {
            return buf.getShort(ifd) & 0xFFFF;
        }

        int next(int ifd) {
            return buf.getInt(ifd + 2 + count(ifd) * 12);
        }

        void setNext(int ifd, int to) {
            buf.putInt(ifd + 2 + count(ifd) * 12, to);
        }

        int entry(int ifd, int tag) {
            for (int i = 0; i < count(ifd); i++) {
                int e = ifd + 2 + i * 12;
                if ((buf.getShort(e) & 0xFFFF) == tag) return e;
            }
            throw new IllegalArgumentException("no tag " + tag);
        }

        /** The tag made a single LONG with this value. */
        void setLong(int ifd, int tag, long value) {
            int e = entry(ifd, tag);
            buf.putShort(e + 2, (short) 4);
            buf.putInt(e + 4, 1);
            buf.putInt(e + 8, (int) value);
        }

        /** The tag made a single SHORT with this value. */
        void setShort(int ifd, int tag, int value) {
            int e = entry(ifd, tag);
            buf.putShort(e + 2, (short) 3);
            buf.putInt(e + 4, 1);
            buf.putInt(e + 8, 0);
            buf.putShort(e + 8, (short) value);
        }

        /** The first value of a SHORT or LONG tag, inline or at its offset. */
        void setFirstValue(int ifd, int tag, long value) {
            int e = entry(ifd, tag);
            int type = buf.getShort(e + 2) & 0xFFFF;
            int n = buf.getInt(e + 4);
            int size = type == 3 ? 2 : 4;
            int at = n * size <= 4 ? e + 8 : buf.getInt(e + 8);
            if (type == 3) buf.putShort(at, (short) value);
            else buf.putInt(at, (int) value);
        }
    }
}
