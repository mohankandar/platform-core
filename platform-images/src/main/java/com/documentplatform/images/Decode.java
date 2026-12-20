package com.documentplatform.images;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.event.IIOReadWarningListener;
import javax.imageio.stream.ImageInputStream;
import javax.imageio.stream.MemoryCacheImageInputStream;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.awt.image.ColorModel;
import java.awt.image.IndexColorModel;
import java.awt.image.Raster;
import java.awt.image.WritableRaster;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.Iterator;

/**
 * Decoding with the JDK's own readers only, never a plug-in an app has on its class path, and never a cache file
 * (the stream is held in memory). Anything a reader throws, or warns about where a warning means lost data (JPEG,
 * PNG), is {@code IMG_DAMAGED}; the reader's text is never kept.
 */
final class Decode {

    private Decode() {
    }

    /** One input's reader, opened once for all its pages. */
    static final class Pages implements AutoCloseable {
        private final ImageReader r;
        private final ImageInputStream in;
        private final boolean[] warned = {false};
        private final boolean warningsAreDamage;

        Pages(byte[] b, String format, boolean warningsAreDamage) {
            this.r = jdkReader(format);
            this.in = new MemoryCacheImageInputStream(new ByteArrayInputStream(b));
            this.warningsAreDamage = warningsAreDamage;
            r.setInput(in, false, true);
            if (warningsAreDamage) r.addIIOReadWarningListener(listener(warned));
        }

        /** Page {@code page} (from 1). */
        BufferedImage read(int page) {
            try {
                BufferedImage img = r.read(page - 1, r.getDefaultReadParam());
                if (warningsAreDamage && warned[0]) throw Refusal.damaged(page);
                return img;
            } catch (Refusal x) {
                throw x;
            } catch (IOException | RuntimeException e) {
                throw Refusal.damaged(page); // the reader's text can hold offsets or names: never passed on
            }
        }

        @Override
        public void close() {
            r.dispose();
            try {
                in.close();
            } catch (IOException ignored) {
                // in memory
            }
        }
    }

    /** Decodes a JPEG's scans without colour conversion, to know its coded data is whole before it is embedded. */
    static void checkJpeg(byte[] jpeg) {
        ImageReader r = jdkReader("jpeg");
        boolean[] warned = {false};
        try (ImageInputStream in = new MemoryCacheImageInputStream(new ByteArrayInputStream(jpeg))) {
            r.setInput(in, false, true);
            r.addIIOReadWarningListener(listener(warned));
            Raster ignored = r.readRaster(0, null);
            if (warned[0] || ignored == null) throw Refusal.damaged(1);
        } catch (Refusal x) {
            throw x;
        } catch (IOException | RuntimeException e) {
            throw Refusal.damaged(1);
        } finally {
            r.dispose();
        }
    }

    private static IIOReadWarningListener listener(boolean[] warned) {
        return (source, warning) -> warned[0] = true;
    }

    /** A 1-bit, one-colour page: goes in as CCITT Group 4. */
    static boolean bilevel(BufferedImage img) {
        ColorModel cm = img.getColorModel();
        if (cm.getPixelSize() != 1 || cm.hasAlpha()) return false;
        if (!(cm instanceof IndexColorModel icm)) return cm.getNumComponents() == 1;
        // a two-entry palette of greys (black and white, either way round); a two-colour palette stays in colour
        for (int k = 0; k < icm.getMapSize(); k++) {
            if (icm.getRed(k) != icm.getGreen(k) || icm.getGreen(k) != icm.getBlue(k)) return false;
        }
        return true;
    }

    /** As 8 bits a sample: 16-bit grey by its high byte, any other deep or unusual layout drawn into 8-bit RGB(A). */
    static BufferedImage eightBit(BufferedImage img) {
        int depth = img.getColorModel().getComponentSize(0);
        boolean standard = switch (img.getType()) {
            case BufferedImage.TYPE_BYTE_GRAY, BufferedImage.TYPE_3BYTE_BGR, BufferedImage.TYPE_4BYTE_ABGR,
                 BufferedImage.TYPE_INT_RGB, BufferedImage.TYPE_INT_ARGB, BufferedImage.TYPE_BYTE_INDEXED,
                 BufferedImage.TYPE_BYTE_BINARY -> true;
            default -> false;
        };
        if (standard && depth <= 8) return img;
        ColorModel cm = img.getColorModel();
        if (cm.getNumColorComponents() == 1 && !cm.hasAlpha()) {
            BufferedImage grey = new BufferedImage(img.getWidth(), img.getHeight(), BufferedImage.TYPE_BYTE_GRAY);
            Raster from = img.getRaster();
            WritableRaster to = grey.getRaster();
            int shift = Math.max(0, depth - 8);
            int[] row = new int[img.getWidth()];
            for (int y = 0; y < img.getHeight(); y++) {
                from.getSamples(0, y, img.getWidth(), 1, 0, row);
                for (int x = 0; x < row.length; x++) row[x] >>>= shift;
                to.setSamples(0, y, img.getWidth(), 1, 0, row);
            }
            return grey;
        }
        BufferedImage out = new BufferedImage(img.getWidth(), img.getHeight(),
                cm.hasAlpha() ? BufferedImage.TYPE_INT_ARGB : BufferedImage.TYPE_INT_RGB);
        Graphics2D g = out.createGraphics();
        g.drawImage(img, 0, 0, null);
        g.dispose();
        return out;
    }

    /** A 1-bit page as the CCITT encoder takes it. */
    static BufferedImage binary(BufferedImage img) {
        if (img.getType() == BufferedImage.TYPE_BYTE_BINARY && img.getColorModel().getPixelSize() == 1) return img;
        BufferedImage out = new BufferedImage(img.getWidth(), img.getHeight(), BufferedImage.TYPE_BYTE_BINARY);
        Graphics2D g = out.createGraphics();
        g.drawImage(img, 0, 0, null);
        g.dispose();
        return out;
    }

    static ImageReader jdkReader(String format) {
        Iterator<ImageReader> it = ImageIO.getImageReadersByFormatName(format);
        while (it.hasNext()) {
            ImageReader r = it.next();
            if (r.getClass().getName().startsWith("com.sun.imageio.plugins.")) return r;
            r.dispose();
        }
        throw new IllegalStateException("the JDK has no " + format + " reader");
    }
}
