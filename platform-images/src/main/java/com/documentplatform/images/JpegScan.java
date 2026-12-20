package com.documentplatform.images;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * Walks a JPEG's markers up to its end-of-image marker: the frame (size, components, coding), the JFIF density, the
 * EXIF orientation and the Adobe marker. A JPEG cut short is refused (the JDK reader would pad it with grey). The
 * copy to embed keeps what decoding needs (tables, frame, Adobe colour transform, scans) and drops every APPn and
 * comment segment: no EXIF, GPS, XMP, ICC profile or thumbnail reaches the PDF.
 */
final class JpegScan {

    /** What the scan found, and the JPEG to embed. */
    record Jpeg(Page page, int components, boolean adobe, byte[] embedded) {
    }

    private JpegScan() {
    }

    static Jpeg scan(byte[] b, ImageLimits limits) {
        ByteArrayOutputStream keep = new ByteArrayOutputStream(b.length);
        keep.write(0xFF);
        keep.write(0xD8);
        int i = 2;
        long width = -1;
        long height = -1;
        int components = 0;
        int orientation = 1;
        double dpiX = 0;
        double dpiY = 0;
        boolean adobe = false;
        boolean frame = false;
        while (true) {
            if (i + 2 > b.length || (b[i] & 0xFF) != 0xFF) throw Refusal.damaged(1);
            int m = b[i + 1] & 0xFF;
            if (m == 0xFF) { // fill byte
                i++;
                continue;
            }
            if (m == 0xD9) break; // end of image, reached only between scans
            if (i + 4 > b.length) throw Refusal.damaged(1);
            int len = u16(b, i + 2);
            if (len < 2 || i + 2 + len > b.length) throw Refusal.damaged(1);
            int data = i + 4;
            int end = i + 2 + len;
            switch (m) {
                case 0xC3, 0xC7, 0xCB, 0xCF -> throw Refusal.unsupported(1, (m == 0xC3 ? "JPEG lossless"
                        : m == 0xC7 ? "JPEG lossless (hierarchical)" : "JPEG arithmetic coding"));
                case 0xC5, 0xC6 -> throw Refusal.unsupported(1, "JPEG hierarchical");
                case 0xC9, 0xCA, 0xCD, 0xCE -> throw Refusal.unsupported(1, "JPEG arithmetic coding");
                case 0xC0, 0xC1, 0xC2 -> {
                    if (len < 8) throw Refusal.damaged(1);
                    if ((b[data] & 0xFF) != 8) throw Refusal.unsupported(1, "JPEG " + (b[data] & 0xFF) + "-bit");
                    height = u16(b, data + 1);
                    width = u16(b, data + 3);
                    components = b[data + 5] & 0xFF;
                    if (width == 0 || height == 0 || !(components == 1 || components == 3 || components == 4)) {
                        throw Refusal.damaged(1);
                    }
                    frame = true;
                    new Page(1, width, height, components, 8, 1, 0, 0).check(limits);
                }
                case 0xE0 -> {
                    if (len >= 16 && ascii(b, data, "JFIF\0")) {
                        int units = b[data + 7] & 0xFF;
                        int x = u16(b, data + 8);
                        int y = u16(b, data + 10);
                        double scale = units == 1 ? 1 : units == 2 ? 2.54 : 0;
                        dpiX = x * scale;
                        dpiY = y * scale;
                    }
                }
                case 0xE1 -> {
                    if (len >= 8 && ascii(b, data, "Exif\0\0")) orientation = exifOrientation(b, data + 6, end);
                }
                case 0xEE -> adobe = len >= 14 && ascii(b, data, "Adobe");
                default -> {
                }
            }
            boolean metadata = (m >= 0xE0 && m <= 0xEF && m != 0xEE) || m == 0xFE;
            if (!metadata) keep.write(b, i, end - i);
            if (m == 0xDA) {
                if (!frame) throw Refusal.damaged(1);
                int after = entropyEnd(b, end);
                keep.write(b, end, after - end);
                i = after;
            } else {
                i = end;
            }
        }
        if (!frame) throw Refusal.damaged(1);
        keep.write(0xFF);
        keep.write(0xD9);
        Page page = new Page(1, width, height, components, 8, orientation, dpiX, dpiY);
        return new Jpeg(page, components, adobe, keep.toByteArray());
    }

    /** The position of the marker that ends a scan's coded data; a scan that runs to the end of the file is cut short. */
    private static int entropyEnd(byte[] b, int j) {
        while (j + 1 < b.length) {
            if ((b[j] & 0xFF) != 0xFF) {
                j++;
                continue;
            }
            int k = b[j + 1] & 0xFF;
            if (k == 0x00 || (k >= 0xD0 && k <= 0xD7) || k == 0xFF) {
                j += k == 0xFF ? 1 : 2;
                continue;
            }
            return j;
        }
        throw Refusal.damaged(1);
    }

    /** The orientation in an EXIF block (a TIFF structure); 1 when it is missing or the block is malformed. */
    private static int exifOrientation(byte[] b, int base, int end) {
        try {
            if (base + 8 > end) return 1;
            ByteBuffer t = ByteBuffer.wrap(b, 0, end).order(b[base] == 'I' ? ByteOrder.LITTLE_ENDIAN
                    : ByteOrder.BIG_ENDIAN);
            long ifd = base + (t.getInt(base + 4) & 0xFFFFFFFFL);
            if (ifd + 2 > end) return 1;
            int n = t.getShort((int) ifd) & 0xFFFF;
            for (int k = 0; k < n && ifd + 2 + 12L * (k + 1) <= end; k++) {
                int e = (int) ifd + 2 + 12 * k;
                if ((t.getShort(e) & 0xFFFF) == 0x0112 && (t.getShort(e + 2) & 0xFFFF) == 3) {
                    int v = t.getShort(e + 8) & 0xFFFF;
                    return v >= 1 && v <= 8 ? v : 1;
                }
            }
            return 1;
        } catch (IndexOutOfBoundsException e) {
            return 1; // metadata only: a broken EXIF block never refuses the picture
        }
    }

    static int u16(byte[] b, int at) {
        if (at + 2 > b.length) throw Refusal.damaged(1);
        return ((b[at] & 0xFF) << 8) | (b[at + 1] & 0xFF);
    }

    private static boolean ascii(byte[] b, int at, String s) {
        if (at + s.length() > b.length) return false;
        for (int k = 0; k < s.length(); k++) if (b[at + k] != (byte) s.charAt(k)) return false;
        return true;
    }
}
