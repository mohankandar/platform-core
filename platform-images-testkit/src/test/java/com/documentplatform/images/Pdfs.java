package com.documentplatform.images;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.cos.COSBase;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.cos.COSObject;
import org.apache.pdfbox.cos.COSObjectKey;
import org.apache.pdfbox.cos.COSStream;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.graphics.PDXObject;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;
import org.apache.pdfbox.rendering.ImageType;
import org.apache.pdfbox.rendering.PDFRenderer;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.fail;

/** Helpers for the tests: convert, refuse, open, render, search. */
final class Pdfs {

    private Pdfs() {
    }

    static ImagesToPdf images(Path temp) {
        return new ImagesToPdf(ImageLimits.defaults().withTempFolder(temp));
    }

    static List<ImageInput> inputs(byte[]... files) {
        return Arrays.stream(files).map(ImageInput::of).toList();
    }

    /** The PDF of the files. */
    static byte[] pdf(ImagesToPdf images, byte[]... files) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        images.convert(inputs(files), out);
        return out.toByteArray();
    }

    /** The refusal of the files; nothing written to the output and nothing left in the temporary folder. */
    static ImageException refused(ImagesToPdf images, Path temp, byte[]... files) {
        return refused(images, temp, inputs(files));
    }

    static ImageException refused(ImagesToPdf images, Path temp, List<ImageInput> inputs) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageException e = assertThrows(ImageException.class, () -> images.convert(inputs, out));
        assertEquals(0, out.size(), "nothing written for a refused call");
        assertEquals(List.of(), left(temp), "the temporary files are gone");
        return e;
    }

    static List<Path> left(Path temp) {
        try (Stream<Path> s = Files.list(temp)) {
            return s.toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static PDDocument open(byte[] pdf) {
        try {
            return Loader.loadPDF(pdf);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** The one image drawn on the page. */
    static PDImageXObject image(PDPage page) {
        try {
            List<PDImageXObject> found = new ArrayList<>();
            for (COSName n : page.getResources().getXObjectNames()) {
                PDXObject x = page.getResources().getXObject(n);
                if (x instanceof PDImageXObject i) found.add(i);
            }
            if (found.size() != 1) fail("expected one image on the page, found " + found.size());
            return found.get(0);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** The page rendered at {@code dpi}. */
    static BufferedImage render(PDDocument doc, int page, float dpi) {
        try {
            return new PDFRenderer(doc).renderImageWithDPI(page, dpi, ImageType.RGB);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Whether the pixel at the fraction (fx, fy) of the rendering is red (the colour pages' marker). */
    static boolean red(BufferedImage img, double fx, double fy) {
        int rgb = img.getRGB((int) (img.getWidth() * fx), (int) (img.getHeight() * fy));
        int r = (rgb >> 16) & 0xFF;
        int g = (rgb >> 8) & 0xFF;
        int b = rgb & 0xFF;
        return r > 170 && g < 100 && b < 100;
    }

    /** Whether the pixel at the fraction (fx, fy) is dark (the bilevel and grey pages' marker). */
    static boolean dark(BufferedImage img, double fx, double fy) {
        int rgb = img.getRGB((int) (img.getWidth() * fx), (int) (img.getHeight() * fy));
        return ((rgb >> 16) & 0xFF) < 80 && ((rgb >> 8) & 0xFF) < 80 && (rgb & 0xFF) < 80;
    }

    /**
     * Every string the PDF holds: each object, each stream as stored and, where it can be decoded, decoded (image
     * data stays as stored). For searching for planted text.
     */
    static String everything(byte[] pdf) {
        StringBuilder all = new StringBuilder(new String(pdf, StandardCharsets.ISO_8859_1));
        try (PDDocument doc = open(pdf)) {
            for (COSObjectKey key : doc.getDocument().getXrefTable().keySet()) {
                COSObject o = doc.getDocument().getObjectFromPool(key);
                COSBase b = o.getObject();
                all.append(' ').append(b);
                if (b instanceof COSStream s) {
                    try (InputStream raw = s.createRawInputStream()) {
                        all.append(new String(raw.readAllBytes(), StandardCharsets.ISO_8859_1));
                    }
                    COSBase filter = s.getFilters();
                    boolean image = COSName.DCT_DECODE.equals(filter) || COSName.CCITTFAX_DECODE.equals(filter)
                            || String.valueOf(filter).contains("DCTDecode");
                    if (!image) {
                        try (InputStream in = s.createInputStream()) {
                            all.append(new String(in.readAllBytes(), StandardCharsets.ISO_8859_1));
                        }
                    }
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return all.toString();
    }
}
