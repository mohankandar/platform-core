package com.documentplatform.images;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.zip.CRC32;

/**
 * Walks a PNG's chunks: every chunk's CRC checked, the header first, at least one image data chunk, the end chunk
 * last and nothing after it; an animation control chunk (APNG) is refused by name. The size is checked against the
 * limits from the header, before decoding.
 */
final class PngScan {

    private PngScan() {
    }

    static Page scan(byte[] b, ImageLimits limits) {
        if (b.length < 8 + 12 + 13) throw Refusal.damaged(1);
        ByteBuffer buf = ByteBuffer.wrap(b);
        int i = 8;
        Page header = null;
        boolean data = false;
        double dpiX = 0;
        double dpiY = 0;
        CRC32 crc = new CRC32();
        while (true) {
            if (i + 12 > b.length) throw Refusal.damaged(1); // no end chunk: cut short
            long len = buf.getInt(i) & 0xFFFFFFFFL;
            if (len > Integer.MAX_VALUE || i + 12 + len > b.length) throw Refusal.damaged(1);
            String type = new String(b, i + 4, 4, StandardCharsets.ISO_8859_1);
            crc.reset();
            crc.update(b, i + 4, 4 + (int) len);
            if ((int) crc.getValue() != buf.getInt(i + 8 + (int) len)) throw Refusal.damaged(1);
            int d = i + 8;
            if (header == null && !type.equals("IHDR")) throw Refusal.damaged(1);
            switch (type) {
                case "IHDR" -> {
                    if (header != null || len != 13) throw Refusal.damaged(1);
                    long w = buf.getInt(d) & 0xFFFFFFFFL;
                    long h = buf.getInt(d + 4) & 0xFFFFFFFFL;
                    int depth = b[d + 8] & 0xFF;
                    int colour = b[d + 9] & 0xFF;
                    int samples = switch (colour) {
                        case 0, 3 -> 1;
                        case 2 -> 3;
                        case 4 -> 2;
                        case 6 -> 4;
                        default -> throw Refusal.damaged(1);
                    };
                    if (w == 0 || h == 0 || !(depth == 1 || depth == 2 || depth == 4 || depth == 8 || depth == 16)) {
                        throw Refusal.damaged(1);
                    }
                    header = new Page(1, w, h, samples, depth, 1, 0, 0);
                    header.check(limits);
                }
                case "acTL" -> throw Refusal.unsupported(1, "PNG APNG animation");
                case "IDAT" -> data = true;
                case "pHYs" -> {
                    if (len == 9 && b[d + 8] == 1) { // per metre
                        dpiX = (buf.getInt(d) & 0xFFFFFFFFL) * 0.0254;
                        dpiY = (buf.getInt(d + 4) & 0xFFFFFFFFL) * 0.0254;
                    }
                }
                case "IEND" -> {
                    if (!data || i + 12 + len != b.length) throw Refusal.damaged(1); // nothing may follow the end
                    return new Page(1, header.width(), header.height(), header.samples(), header.bits(), 1, dpiX, dpiY);
                }
                default -> {
                }
            }
            i += 12 + (int) len;
        }
    }
}
