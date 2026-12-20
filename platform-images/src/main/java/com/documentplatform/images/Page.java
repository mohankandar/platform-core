package com.documentplatform.images;

/**
 * One page as its header describes it, before decoding.
 *
 * @param number      the page within its input, from 1
 * @param width       stored width in pixels
 * @param height      stored height in pixels
 * @param samples     samples per pixel as decoded (a palette counts 1)
 * @param bits        bits per sample
 * @param orientation EXIF / TIFF orientation 1 to 8
 * @param dpiX        horizontal resolution, 0 when not given
 * @param dpiY        vertical resolution, 0 when not given
 */
record Page(int number, long width, long height, int samples, int bits, int orientation, double dpiX, double dpiY) {

    /** The decoded size in bytes, as the JDK readers hold it (1-bit pages packed, up to 8 bits a byte, else 2). */
    long decodedBytes() {
        if (bits == 1 && samples == 1) return (width + 7) / 8 * height;
        return width * height * samples * (bits <= 8 ? 1 : 2);
    }

    /** Refuses the page when it is over a limit, naming the limit. */
    void check(ImageLimits limits) {
        if (width > limits.maxSide() || height > limits.maxSide()) throw tooLarge("maxSide");
        if (width * height > limits.maxPagePixels()) throw tooLarge("maxPagePixels");
        if (decodedBytes() > limits.maxPageBytes()) throw tooLarge("maxPageBytes");
    }

    private Refusal tooLarge(String limit) {
        return new Refusal(ImageCode.IMG_PAGE_TOO_LARGE, number, limit);
    }
}
