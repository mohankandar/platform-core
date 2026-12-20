package com.documentplatform.images;

/**
 * How big each PDF page is: the size the image says ({@link #FROM_RESOLUTION}), or a fixed page the image is fitted
 * into, centred, inside the margins. An image is never enlarged beyond the size its resolution gives.
 *
 * @param fromResolution true: the page is the image's own size
 * @param width          fixed page width in points (1/72 inch)
 * @param height         fixed page height in points
 * @param margin         space kept free on each side, in points
 */
public record PageSize(boolean fromResolution, float width, float height, float margin) {

    /** The size from TIFF X/YResolution, JFIF density or PNG pHYs; 200 dpi when missing or outside 50 to 1200. */
    public static final PageSize FROM_RESOLUTION = new PageSize(true, 0, 0, 0);
    /** US Letter, 8.5 x 11 inches, with a quarter-inch margin. */
    public static final PageSize LETTER = new PageSize(false, 612, 792, 18);
    /** A4, 210 x 297 mm, with a quarter-inch margin. */
    public static final PageSize A4 = new PageSize(false, 595.28f, 841.89f, 18);

    public PageSize {
        if (!fromResolution && (!(width >= 72 && width <= 14_400) || !(height >= 72 && height <= 14_400)
                || !(margin >= 0) || margin * 2 >= Math.min(width, height))) {
            throw new ImageException(ImageCode.IMG_LIMITS_INVALID, -1, 0, "pageSize");
        }
    }

    /** A fixed page of {@code width} x {@code height} points (1 to 200 inches) with {@code margin} on each side. */
    public static PageSize fit(float width, float height, float margin) {
        return new PageSize(false, width, height, margin);
    }
}
