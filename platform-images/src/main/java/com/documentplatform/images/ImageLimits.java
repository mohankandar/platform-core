package com.documentplatform.images;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;

/**
 * The limits of a conversion, checked before decoding wherever a file's header can tell, so a file that claims to be
 * huge is refused without its pixels being made. Each wither checks its bounds ({@code IMG_LIMITS_INVALID} naming the
 * limit). Build it once from the app's own settings.
 *
 * @param maxInputBytes bytes per input, counted while reading: 1 MiB to 500 MiB, default 50 MiB
 * @param maxInputs     inputs per call: 1 to 1000, default 100
 * @param maxPages      pages per call, all inputs together: 1 to 5000, default 500
 * @param maxPagePixels pixels per page: 1 to 400 million, default 150 million
 * @param maxSide       width or height of a page in pixels: 1000 to 65535, default 30000
 * @param maxPageBytes  a page's decoded size (width x height x samples x bytes per sample): 16 MiB up, default 600 MiB
 * @param pageSize      the size of each PDF page, default {@link PageSize#FROM_RESOLUTION}
 * @param pdfA          PDF/A-2b instead of plain PDF 1.7, default off
 * @param tempFolder    where the PDF is built before it is copied out; null for {@code java.io.tmpdir}
 */
public record ImageLimits(long maxInputBytes, int maxInputs, int maxPages, long maxPagePixels, int maxSide,
                          long maxPageBytes, PageSize pageSize, boolean pdfA, Path tempFolder) {

    private static final long MIB = 1024 * 1024;

    public ImageLimits {
        check("maxInputBytes", maxInputBytes, MIB, 500 * MIB);
        check("maxInputs", maxInputs, 1, 1000);
        check("maxPages", maxPages, 1, 5000);
        check("maxPagePixels", maxPagePixels, 1, 400_000_000L);
        check("maxSide", maxSide, 1000, 65_535);
        check("maxPageBytes", maxPageBytes, 16 * MIB, Long.MAX_VALUE);
        Objects.requireNonNull(pageSize, "pageSize");
        if (tempFolder != null && !Files.isDirectory(tempFolder)) invalid("tempFolder");
    }

    private static void check(String name, long value, long min, long max) {
        if (value < min || value > max) invalid(name);
    }

    private static void invalid(String name) {
        throw new ImageException(ImageCode.IMG_LIMITS_INVALID, -1, 0, name);
    }

    /** The approved defaults: 50 MiB, 100 inputs, 500 pages, 150 megapixels, 30000 pixels a side, 600 MiB a page. */
    public static ImageLimits defaults() {
        return new ImageLimits(50 * MIB, 100, 500, 150_000_000L, 30_000, 600 * MIB, PageSize.FROM_RESOLUTION, false,
                null);
    }

    public ImageLimits withMaxInputBytes(long v) {
        return new ImageLimits(v, maxInputs, maxPages, maxPagePixels, maxSide, maxPageBytes, pageSize, pdfA, tempFolder);
    }

    public ImageLimits withMaxInputs(int v) {
        return new ImageLimits(maxInputBytes, v, maxPages, maxPagePixels, maxSide, maxPageBytes, pageSize, pdfA,
                tempFolder);
    }

    public ImageLimits withMaxPages(int v) {
        return new ImageLimits(maxInputBytes, maxInputs, v, maxPagePixels, maxSide, maxPageBytes, pageSize, pdfA,
                tempFolder);
    }

    public ImageLimits withMaxPagePixels(long v) {
        return new ImageLimits(maxInputBytes, maxInputs, maxPages, v, maxSide, maxPageBytes, pageSize, pdfA, tempFolder);
    }

    public ImageLimits withMaxSide(int v) {
        return new ImageLimits(maxInputBytes, maxInputs, maxPages, maxPagePixels, v, maxPageBytes, pageSize, pdfA,
                tempFolder);
    }

    public ImageLimits withMaxPageBytes(long v) {
        return new ImageLimits(maxInputBytes, maxInputs, maxPages, maxPagePixels, maxSide, v, pageSize, pdfA, tempFolder);
    }

    public ImageLimits withPageSize(PageSize v) {
        return new ImageLimits(maxInputBytes, maxInputs, maxPages, maxPagePixels, maxSide, maxPageBytes, v, pdfA,
                tempFolder);
    }

    public ImageLimits withPdfA(boolean v) {
        return new ImageLimits(maxInputBytes, maxInputs, maxPages, maxPagePixels, maxSide, maxPageBytes, pageSize, v,
                tempFolder);
    }

    /** The folder for the PDF being built (it holds the pages until they are copied out); it must exist. */
    public ImageLimits withTempFolder(Path v) {
        return new ImageLimits(maxInputBytes, maxInputs, maxPages, maxPagePixels, maxSide, maxPageBytes, pageSize, pdfA,
                v);
    }
}
