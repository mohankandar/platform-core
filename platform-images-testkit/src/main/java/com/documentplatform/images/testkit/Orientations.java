package com.documentplatform.images.testkit;

import java.awt.image.BufferedImage;

/**
 * The eight EXIF / TIFF orientations as pixel operations. Orientation {@code n} means: to show the stored pixels the
 * right way, apply {@link #show}; a camera stores {@link #stored} of what it saw.
 */
public final class Orientations {

    private Orientations() {
    }

    /** The stored pixels for a picture that should be shown as {@code shown} under {@code orientation}. */
    public static BufferedImage stored(BufferedImage shown, int orientation) {
        return switch (orientation) {
            case 1 -> shown;
            case 2, 3, 4, 5, 7 -> show(shown, orientation); // these are their own inverse
            case 6 -> show(shown, 8);
            case 8 -> show(shown, 6);
            default -> throw new IllegalArgumentException("orientation " + orientation);
        };
    }

    /** The stored pixels turned the way the orientation says, as a viewer shows them. */
    public static BufferedImage show(BufferedImage in, int orientation) {
        int w = in.getWidth();
        int h = in.getHeight();
        boolean swap = orientation >= 5;
        BufferedImage out = new BufferedImage(swap ? h : w, swap ? w : h, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int rgb = in.getRGB(x, y);
                switch (orientation) {
                    case 1 -> out.setRGB(x, y, rgb);
                    case 2 -> out.setRGB(w - 1 - x, y, rgb);
                    case 3 -> out.setRGB(w - 1 - x, h - 1 - y, rgb);
                    case 4 -> out.setRGB(x, h - 1 - y, rgb);
                    case 5 -> out.setRGB(y, x, rgb);
                    case 6 -> out.setRGB(h - 1 - y, x, rgb);
                    case 7 -> out.setRGB(h - 1 - y, w - 1 - x, rgb);
                    case 8 -> out.setRGB(y, w - 1 - x, rgb);
                    default -> throw new IllegalArgumentException("orientation " + orientation);
                }
            }
        }
        return out;
    }
}
