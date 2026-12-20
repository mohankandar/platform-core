package com.documentplatform.images;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Walks a TIFF's page chain itself, never asking the JDK reader for "all pages": a loop, an offset outside the file,
 * a page whose strips or tiles lie outside the file or are empty, or more pages than allowed stop at once. Each page's
 * size is checked against the limits here, before anything is decoded.
 */
final class TiffScan {

    private static final int MAX_ENTRIES = 1000;
    private static final long MAX_STRIPS = 1_000_000;
    private static final Set<Integer> COMPRESSIONS = Set.of(1, 2, 3, 4, 5, 7, 8, 32773, 32946);

    private final byte[] b;
    private final ByteBuffer buf;

    private TiffScan(byte[] b) {
        this.b = b;
        this.buf = ByteBuffer.wrap(b).order(b[0] == 'I' ? ByteOrder.LITTLE_ENDIAN : ByteOrder.BIG_ENDIAN);
    }

    /** The pages, at most {@code room} of them (more is {@code IMG_TOO_MANY_PAGES} at the first one too many). */
    static List<Page> pages(byte[] b, int room, ImageLimits limits) {
        if (b.length < 8) throw Refusal.damaged(0);
        TiffScan t = new TiffScan(b);
        if ((t.buf.getShort(2) & 0xFFFF) == 43) throw Refusal.unsupported(0, "BigTIFF");
        List<Page> pages = new ArrayList<>();
        Set<Long> seen = new HashSet<>();
        long ifd = t.u32(4, 0);
        int number = 1;
        while (ifd != 0) {
            if (number > room) throw new Refusal(ImageCode.IMG_TOO_MANY_PAGES, number, null);
            if (ifd < 8 || ifd + 2 > b.length || !seen.add(ifd)) throw Refusal.damaged(number);
            Page p = t.page((int) ifd, number, limits);
            p.check(limits);
            pages.add(p);
            ifd = t.u32(ifd + 2 + 12L * t.u16(ifd, number), number);
            number++;
        }
        if (pages.isEmpty()) throw Refusal.damaged(1);
        return pages;
    }

    private Page page(int ifd, int number, ImageLimits limits) {
        int n = u16(ifd, number);
        if (n == 0 || n > MAX_ENTRIES || ifd + 2 + 12L * n + 4 > b.length) throw Refusal.damaged(number);
        long width = -1;
        long height = -1;
        int bits = 1;
        int samples = 1;
        int compression = 1;
        int orientation = 1;
        double xres = 0;
        double yres = 0;
        int unit = 2;
        long[] stripOffsets = null;
        long[] stripCounts = null;
        long[] tileOffsets = null;
        long[] tileCounts = null;
        long tileWidth = 0;
        long tileLength = 0;
        boolean floating = false;
        for (int i = 0; i < n; i++) {
            int e = ifd + 2 + i * 12;
            int tag = u16(e, number);
            switch (tag) {
                case 256 -> width = first(e, number);
                case 257 -> height = first(e, number);
                case 258 -> {
                    for (long v : values(e, number)) bits = (int) Math.max(bits, Math.min(v, 64));
                }
                case 259 -> compression = (int) first(e, number);
                case 274 -> orientation = (int) first(e, number);
                case 277 -> samples = (int) Math.min(first(e, number), 64);
                case 282 -> xres = rational(e, number);
                case 283 -> yres = rational(e, number);
                case 296 -> unit = (int) first(e, number);
                case 273 -> stripOffsets = values(e, number);
                case 279 -> stripCounts = values(e, number);
                case 322 -> tileWidth = first(e, number);
                case 323 -> tileLength = first(e, number);
                case 339 -> {
                    for (long v : values(e, number)) floating |= v == 3;
                }
                case 324 -> tileOffsets = values(e, number);
                case 325 -> tileCounts = values(e, number);
                default -> {
                }
            }
        }
        if (compression == 6) throw Refusal.unsupported(number, "TIFF compression 6 (old-style JPEG)");
        if (!COMPRESSIONS.contains(compression)) throw Refusal.unsupported(number, "TIFF compression " + compression);
        if (width <= 0 || height <= 0) throw Refusal.damaged(number);
        if (floating) throw Refusal.unsupported(number, "TIFF floating-point samples");
        if (bits > 16) throw Refusal.unsupported(number, "TIFF " + bits + "-bit samples");
        if (tileOffsets != null) {
            // the decoder sizes its buffers from the tile: a huge tile on a small page is refused before it is made
            if (tileWidth <= 0 || tileLength <= 0) throw Refusal.damaged(number);
            Page tile = new Page(number, tileWidth, tileLength, samples, bits, 1, 0, 0);
            try {
                tile.check(limits);
            } catch (Refusal tooLarge) {
                throw Refusal.damaged(number);
            }
        }
        boolean strips = stripOffsets != null;
        long[] offsets = strips ? stripOffsets : tileOffsets;
        long[] counts = strips ? stripCounts : tileCounts;
        if (offsets == null || counts == null || offsets.length == 0 || offsets.length != counts.length) {
            throw Refusal.damaged(number);
        }
        for (int i = 0; i < offsets.length; i++) {
            if (counts[i] <= 0 || offsets[i] < 8 || offsets[i] + counts[i] > b.length) throw Refusal.damaged(number);
        }
        double scale = unit == 3 ? 2.54 : unit == 2 ? 1 : 0; // per centimetre, per inch, none
        if (orientation < 1 || orientation > 8) orientation = 1;
        int decodedSamples = samples;
        return new Page(number, width, height, decodedSamples, bits, orientation, xres * scale, yres * scale);
    }

    // ---- Field reading, every access checked ----

    private int u16(long at, int page) {
        if (at < 0 || at + 2 > b.length) throw Refusal.damaged(page);
        return buf.getShort((int) at) & 0xFFFF;
    }

    private long u32(long at, int page) {
        if (at < 0 || at + 4 > b.length) throw Refusal.damaged(page);
        return buf.getInt((int) at) & 0xFFFFFFFFL;
    }

    private long first(int e, int page) {
        long[] v = values(e, page);
        if (v.length == 0) throw Refusal.damaged(page);
        return v[0];
    }

    /** BYTE, SHORT or LONG values of an entry, inline or at its offset. */
    private long[] values(int e, int page) {
        int type = u16(e + 2, page);
        long count = u32(e + 4, page);
        int size = switch (type) {
            case 1 -> 1;
            case 3 -> 2;
            case 4 -> 4;
            default -> throw Refusal.damaged(page);
        };
        if (count > MAX_STRIPS) throw Refusal.damaged(page);
        long at = count * size <= 4 ? e + 8 : u32(e + 8, page);
        if (at + count * size > b.length) throw Refusal.damaged(page);
        long[] out = new long[(int) count];
        for (int i = 0; i < count; i++) {
            long p = at + (long) i * size;
            out[i] = switch (size) {
                case 1 -> b[(int) p] & 0xFF;
                case 2 -> u16(p, page);
                default -> u32(p, page);
            };
        }
        return out;
    }

    /** A RATIONAL (numerator / denominator); 0 when it is not one or the denominator is 0. */
    private double rational(int e, int page) {
        if (u16(e + 2, page) != 5 || u32(e + 4, page) < 1) return 0;
        long at = u32(e + 8, page);
        long num = u32(at, page);
        long den = u32(at + 4, page);
        return den == 0 ? 0 : (double) num / den;
    }
}
