package com.documentplatform.images.testkit;

import org.w3c.dom.Node;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageTypeSpecifier;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.metadata.IIOMetadata;
import javax.imageio.metadata.IIOMetadataNode;
import javax.imageio.stream.ImageOutputStream;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.awt.image.DataBuffer;
import java.awt.image.IndexColorModel;
import java.awt.image.Raster;
import java.awt.image.WritableRaster;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.Iterator;

/**
 * Made-up images, built at run time with the JDK's own writers: shapes and colours only, never a real document.
 * Every page has a marker in its top-left quarter (red, or black for bilevel and grey), so a test can tell how the
 * page came out by rendering it.
 */
public final class TestImages {

    /** Width and height of a default page in pixels: Letter at 50 dpi. */
    public static final int WIDTH = 425;
    public static final int HEIGHT = 550;
    public static final int DPI = 50;

    /** The JDK TIFF writer's compression names. */
    public enum TiffCompression {
        NONE(null), CCITT_RLE("CCITT RLE"), CCITT_T4("CCITT T.4"), CCITT_T6("CCITT T.6"), LZW("LZW"),
        PACKBITS("PackBits"), DEFLATE("Deflate"), JPEG("JPEG");

        final String jdkName;

        TiffCompression(String jdkName) {
            this.jdkName = jdkName;
        }

        /** The CCITT kinds take bilevel pages only. */
        public boolean bilevelOnly() {
            return name().startsWith("CCITT");
        }
    }

    public enum Colour { BILEVEL, GREY, RGB }

    private TestImages() {
    }

    // ---- Pages ----

    /** A page of the given kind with the marker in its top-left quarter. */
    public static BufferedImage page(Colour colour, int w, int h) {
        int type = switch (colour) {
            case BILEVEL -> BufferedImage.TYPE_BYTE_BINARY;
            case GREY -> BufferedImage.TYPE_BYTE_GRAY;
            case RGB -> BufferedImage.TYPE_INT_RGB;
        };
        BufferedImage img = new BufferedImage(w, h, type);
        Graphics2D g = img.createGraphics();
        g.setColor(Color.WHITE);
        g.fillRect(0, 0, w, h);
        g.setColor(colour == Colour.RGB ? Color.RED : Color.BLACK);
        g.fillRect(0, 0, w / 2, h / 2);
        g.setColor(colour == Colour.RGB ? Color.BLUE : Color.BLACK);
        g.drawLine(w / 2, h / 2, w - 1, h - 1);
        g.dispose();
        return img;
    }

    // ---- TIFF ----

    /** A TIFF of {@code pages} default pages at {@value #DPI} dpi. */
    public static byte[] tiff(TiffCompression c, Colour colour, int pages) {
        return tiff(c, colour, pages, WIDTH, HEIGHT, DPI, 1);
    }

    /** A TIFF with its resolution and {@code Orientation} tag (1 to 8; 1 is not written). */
    public static byte[] tiff(TiffCompression c, Colour colour, int pages, int w, int h, int dpi, int orientation) {
        return tiff(c, colour, pages, w, h, dpi, orientation, 0);
    }

    /** A tiled TIFF (tiles of {@code tile} x {@code tile} pixels, a multiple of 16); 0 writes strips. */
    public static byte[] tiff(TiffCompression c, Colour colour, int pages, int w, int h, int dpi, int orientation,
                              int tile) {
        if (c.bilevelOnly() && colour != Colour.BILEVEL) throw new IllegalArgumentException("CCITT is bilevel only");
        try {
            ImageWriter writer = jdkWriter("tiff");
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (ImageOutputStream out = ImageIO.createImageOutputStream(bytes)) {
                writer.setOutput(out);
                ImageWriteParam p = writer.getDefaultWriteParam();
                if (c.jdkName != null) {
                    p.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
                    p.setCompressionType(c.jdkName);
                }
                if (tile > 0) {
                    p.setTilingMode(ImageWriteParam.MODE_EXPLICIT);
                    p.setTiling(tile, tile, 0, 0);
                }
                writer.prepareWriteSequence(null);
                for (int i = 0; i < pages; i++) {
                    BufferedImage img = page(colour, w, h);
                    IIOMetadata meta = writer.getDefaultImageMetadata(ImageTypeSpecifier.createFromRenderedImage(img), p);
                    IIOMetadataNode ifd = new IIOMetadataNode("TIFFIFD");
                    ifd.appendChild(rational(282, "XResolution", dpi));
                    ifd.appendChild(rational(283, "YResolution", dpi));
                    ifd.appendChild(shortField(296, "ResolutionUnit", 2));
                    if (orientation != 1) ifd.appendChild(shortField(274, "Orientation", orientation));
                    IIOMetadataNode root = new IIOMetadataNode("javax_imageio_tiff_image_1.0");
                    root.appendChild(ifd);
                    meta.mergeTree("javax_imageio_tiff_image_1.0", root);
                    writer.writeToSequence(new IIOImage(img, null, meta), p);
                }
                writer.endWriteSequence();
            }
            writer.dispose();
            return bytes.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static IIOMetadataNode rational(int number, String name, int value) {
        IIOMetadataNode f = field(number, name);
        IIOMetadataNode list = new IIOMetadataNode("TIFFRationals");
        IIOMetadataNode r = new IIOMetadataNode("TIFFRational");
        r.setAttribute("value", value + "/1");
        list.appendChild(r);
        f.appendChild(list);
        return f;
    }

    private static IIOMetadataNode shortField(int number, String name, int value) {
        IIOMetadataNode f = field(number, name);
        IIOMetadataNode list = new IIOMetadataNode("TIFFShorts");
        IIOMetadataNode s = new IIOMetadataNode("TIFFShort");
        s.setAttribute("value", Integer.toString(value));
        list.appendChild(s);
        f.appendChild(list);
        return f;
    }

    private static IIOMetadataNode field(int number, String name) {
        IIOMetadataNode f = new IIOMetadataNode("TIFFField");
        f.setAttribute("number", Integer.toString(number));
        f.setAttribute("name", name);
        return f;
    }

    // ---- JPEG ----

    /** A colour JPEG of the default page at {@value #DPI} dpi (JFIF density). */
    public static byte[] jpeg() {
        return jpeg(page(Colour.RGB, WIDTH, HEIGHT), DPI);
    }

    /** A JPEG of the image; {@code dpi} 0 writes no density (aspect ratio only). */
    public static byte[] jpeg(BufferedImage img, int dpi) {
        try {
            ImageWriter writer = jdkWriter("jpeg");
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (ImageOutputStream out = ImageIO.createImageOutputStream(bytes)) {
                writer.setOutput(out);
                ImageWriteParam p = writer.getDefaultWriteParam();
                p.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
                p.setCompressionQuality(0.9f);
                IIOMetadata meta = writer.getDefaultImageMetadata(ImageTypeSpecifier.createFromRenderedImage(img), p);
                if (dpi > 0) {
                    Node tree = meta.getAsTree("javax_imageio_jpeg_image_1.0");
                    IIOMetadataNode jfif = (IIOMetadataNode) ((IIOMetadataNode) tree).getElementsByTagName("app0JFIF").item(0);
                    jfif.setAttribute("resUnits", "1");
                    jfif.setAttribute("Xdensity", Integer.toString(dpi));
                    jfif.setAttribute("Ydensity", Integer.toString(dpi));
                    meta.setFromTree("javax_imageio_jpeg_image_1.0", tree);
                }
                writer.write(null, new IIOImage(img, null, meta), p);
            }
            writer.dispose();
            return bytes.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * A JPEG with an EXIF orientation (1 to 8) whose page, shown the right way, is 400 x 200 pixels with a red
     * top-left quarter: the pixels are stored turned the other way, as a camera stores them.
     */
    public static byte[] jpegOriented(int orientation) {
        BufferedImage shown = page(Colour.RGB, 400, 200);
        BufferedImage stored = Orientations.stored(shown, orientation);
        return withSegment(jpeg(stored, 100), exif(orientation, null));
    }

    /**
     * A JPEG carrying made-up metadata: {@code planted} in an EXIF camera-model field, in an XMP packet and in a
     * comment. None of it may reach the PDF.
     */
    public static byte[] jpegWithMetadata(String planted) {
        byte[] j = withSegment(jpeg(), exif(1, planted));
        byte[] xmp = ("http://ns.adobe.com/xap/1.0/\0<x:xmpmeta><dc:creator>" + planted + "</dc:creator></x:xmpmeta>")
                .getBytes(StandardCharsets.ISO_8859_1);
        j = withSegment(j, segment(0xE1, xmp));
        return withSegment(j, segment(0xFE, planted.getBytes(StandardCharsets.ISO_8859_1)));
    }

    /** A CMYK JPEG (four components, Adobe APP14 marker), as print workflows write them. */
    public static byte[] cmykJpeg() {
        try {
            int w = 200;
            int h = 100;
            WritableRaster r = Raster.createInterleavedRaster(DataBuffer.TYPE_BYTE, w, h, 4, null);
            for (int y = 0; y < h; y++) {
                for (int x = 0; x < w; x++) {
                    boolean marker = x < w / 2 && y < h / 2;
                    // Adobe CMYK JPEGs are stored inverted: 255 = no ink.
                    r.setPixel(x, y, marker ? new int[] {255, 0, 0, 255} : new int[] {255, 255, 255, 255});
                }
            }
            ImageWriter writer = jdkWriter("jpeg");
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (ImageOutputStream out = ImageIO.createImageOutputStream(bytes)) {
                writer.setOutput(out);
                writer.write(null, new IIOImage(r, null, null), writer.getDefaultWriteParam());
            }
            writer.dispose();
            byte[] j = bytes.toByteArray();
            if (!hasSegment(j, 0xEE)) {
                // Adobe, version 100, flags 0, 0, transform 0 (CMYK).
                byte[] adobe = {'A', 'd', 'o', 'b', 'e', 0, 100, 0, 0, 0, 0, 0};
                j = withSegment(j, segment(0xEE, adobe));
            }
            return j;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    // ---- PNG ----

    public enum PngKind { RGB, RGB_ALPHA, GREY, GREY_16, RGB_16, PALETTE, BILEVEL }

    /** A PNG of the default page at {@value #DPI} dpi (pHYs). */
    public static byte[] png(PngKind kind) {
        return png(kind, WIDTH, HEIGHT, DPI, null);
    }

    /** A PNG; {@code dpi} 0 writes no pHYs; {@code planted} non-null adds it as a made-up tEXt "Author". */
    public static byte[] png(PngKind kind, int w, int h, int dpi, String planted) {
        BufferedImage img = switch (kind) {
            case RGB -> page(Colour.RGB, w, h);
            case GREY -> page(Colour.GREY, w, h);
            case BILEVEL -> page(Colour.BILEVEL, w, h);
            case RGB_ALPHA -> {
                BufferedImage a = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
                Graphics2D g = a.createGraphics();
                g.drawImage(page(Colour.RGB, w, h), 0, 0, null);
                g.setComposite(java.awt.AlphaComposite.Clear);
                g.fillRect(w / 2, 0, w / 2, h / 2); // a transparent top-right quarter
                g.dispose();
                yield a;
            }
            case GREY_16 -> {
                BufferedImage g16 = new BufferedImage(w, h, BufferedImage.TYPE_USHORT_GRAY);
                WritableRaster r = g16.getRaster();
                for (int y = 0; y < h; y++) {
                    for (int x = 0; x < w; x++) r.setSample(x, y, 0, x < w / 2 && y < h / 2 ? 0 : 65535);
                }
                yield g16;
            }
            case RGB_16 -> {
                java.awt.color.ColorSpace cs = java.awt.color.ColorSpace.getInstance(java.awt.color.ColorSpace.CS_sRGB);
                java.awt.image.ComponentColorModel cm = new java.awt.image.ComponentColorModel(cs, false, false,
                        java.awt.Transparency.OPAQUE, DataBuffer.TYPE_USHORT);
                WritableRaster r = cm.createCompatibleWritableRaster(w, h);
                for (int y = 0; y < h; y++) {
                    for (int x = 0; x < w; x++) {
                        boolean m = x < w / 2 && y < h / 2;
                        r.setPixel(x, y, m ? new int[] {65535, 0, 0} : new int[] {65535, 65535, 65535});
                    }
                }
                yield new BufferedImage(cm, r, false, null);
            }
            case PALETTE -> {
                byte[] red = {(byte) 255, (byte) 255, 0};
                byte[] green = {(byte) 255, 0, 0};
                byte[] blue = {(byte) 255, 0, (byte) 255};
                BufferedImage p = new BufferedImage(w, h, BufferedImage.TYPE_BYTE_INDEXED,
                        new IndexColorModel(8, 3, red, green, blue));
                Graphics2D g = p.createGraphics();
                g.drawImage(page(Colour.RGB, w, h), 0, 0, null);
                g.dispose();
                yield p;
            }
        };
        try {
            ImageWriter writer = jdkWriter("png");
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (ImageOutputStream out = ImageIO.createImageOutputStream(bytes)) {
                writer.setOutput(out);
                ImageWriteParam p = writer.getDefaultWriteParam();
                IIOMetadata meta = writer.getDefaultImageMetadata(ImageTypeSpecifier.createFromRenderedImage(img), p);
                IIOMetadataNode root = new IIOMetadataNode("javax_imageio_png_1.0");
                if (dpi > 0) {
                    IIOMetadataNode phys = new IIOMetadataNode("pHYs");
                    String perMetre = Long.toString(Math.round(dpi / 0.0254));
                    phys.setAttribute("pixelsPerUnitXAxis", perMetre);
                    phys.setAttribute("pixelsPerUnitYAxis", perMetre);
                    phys.setAttribute("unitSpecifier", "meter");
                    root.appendChild(phys);
                }
                if (planted != null) {
                    IIOMetadataNode text = new IIOMetadataNode("tEXt");
                    IIOMetadataNode entry = new IIOMetadataNode("tEXtEntry");
                    entry.setAttribute("keyword", "Author");
                    entry.setAttribute("value", planted);
                    text.appendChild(entry);
                    root.appendChild(text);
                }
                meta.mergeTree("javax_imageio_png_1.0", root);
                writer.write(null, new IIOImage(img, null, meta), p);
            }
            writer.dispose();
            return bytes.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    // ---- JPEG segments ----

    /** A marker segment: FF, marker, length, data. */
    static byte[] segment(int marker, byte[] data) {
        int len = data.length + 2;
        byte[] s = new byte[len + 2];
        s[0] = (byte) 0xFF;
        s[1] = (byte) marker;
        s[2] = (byte) (len >> 8);
        s[3] = (byte) len;
        System.arraycopy(data, 0, s, 4, data.length);
        return s;
    }

    /** The segment inserted right after SOI (and after a JFIF APP0 when there is one). */
    static byte[] withSegment(byte[] jpeg, byte[] seg) {
        int at = 2;
        if ((jpeg[2] & 0xFF) == 0xFF && (jpeg[3] & 0xFF) == 0xE0) {
            at = 4 + (((jpeg[4] & 0xFF) << 8) | (jpeg[5] & 0xFF));
        }
        byte[] out = new byte[jpeg.length + seg.length];
        System.arraycopy(jpeg, 0, out, 0, at);
        System.arraycopy(seg, 0, out, at, seg.length);
        System.arraycopy(jpeg, at, out, at + seg.length, jpeg.length - at);
        return out;
    }

    static boolean hasSegment(byte[] jpeg, int marker) {
        int i = 2;
        while (i + 4 <= jpeg.length && (jpeg[i] & 0xFF) == 0xFF) {
            int m = jpeg[i + 1] & 0xFF;
            if (m == marker) return true;
            if (m == 0xDA) return false;
            i += 2 + (((jpeg[i + 2] & 0xFF) << 8) | (jpeg[i + 3] & 0xFF));
        }
        return false;
    }

    /** An APP1 EXIF segment (big-endian TIFF) with Orientation and, when given, a made-up camera Model. */
    static byte[] exif(int orientation, String model) {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        b.writeBytes("Exif\0\0".getBytes(StandardCharsets.ISO_8859_1));
        byte[] modelBytes = model == null ? null : (model + "\0").getBytes(StandardCharsets.ISO_8859_1);
        int entries = model == null ? 1 : 2;
        int ifdEnd = 8 + 2 + entries * 12 + 4;
        b.writeBytes(new byte[] {'M', 'M', 0, 42, 0, 0, 0, 8});
        b.write(0);
        b.write(entries);
        // 0x0110 Model, ASCII (2), count, offset (sorted: 0x0110 < 0x0112)
        if (model != null) {
            b.writeBytes(new byte[] {0x01, 0x10, 0, 2});
            b.writeBytes(int32(modelBytes.length));
            b.writeBytes(int32(ifdEnd));
        }
        // 0x0112 Orientation, SHORT (3), count 1, value
        b.writeBytes(new byte[] {0x01, 0x12, 0, 3, 0, 0, 0, 1, 0, (byte) orientation, 0, 0});
        b.writeBytes(int32(0));
        if (modelBytes != null) b.writeBytes(modelBytes);
        return segment(0xE1, b.toByteArray());
    }

    static byte[] int32(int v) {
        return new byte[] {(byte) (v >> 24), (byte) (v >> 16), (byte) (v >> 8), (byte) v};
    }

    /** The JDK's own writer, never a plug-in that happens to be on the class path. */
    static ImageWriter jdkWriter(String format) {
        Iterator<ImageWriter> it = ImageIO.getImageWritersByFormatName(format);
        while (it.hasNext()) {
            ImageWriter w = it.next();
            if (w.getClass().getName().startsWith("com.sun.imageio.plugins.")) return w;
        }
        throw new IllegalStateException("no JDK writer for " + format);
    }
}
