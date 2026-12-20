package com.documentplatform.images;

import com.documentplatform.images.testkit.TestImages;
import com.documentplatform.images.testkit.TestImages.Colour;
import com.documentplatform.images.testkit.TestImages.PngKind;
import com.documentplatform.images.testkit.TestImages.TiffCompression;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;

import static com.documentplatform.images.Pdfs.dark;
import static com.documentplatform.images.Pdfs.image;
import static com.documentplatform.images.Pdfs.open;
import static com.documentplatform.images.Pdfs.pdf;
import static com.documentplatform.images.Pdfs.red;
import static com.documentplatform.images.Pdfs.render;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ConvertTest {

    @TempDir
    Path temp;

    ImagesToPdf images() {
        return Pdfs.images(temp);
    }

    static void assertSize(PDPage page, double w, double h) {
        PDRectangle box = page.getMediaBox();
        assertEquals(w, box.getWidth(), 0.5, "page width");
        assertEquals(h, box.getHeight(), 0.5, "page height");
    }

    @Test
    void aMultiPageBilevelTiffBecomesOnePagePerImageInCcittG4() throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        PdfResult r = images().convert(Pdfs.inputs(TestImages.tiff(TiffCompression.CCITT_T6, Colour.BILEVEL, 3)), out);
        assertEquals(3, r.pages());
        assertEquals(Format.TIFF, r.inputs().get(0).format());
        assertEquals(List.of(new PdfResult.Pixels(425, 550), new PdfResult.Pixels(425, 550),
                new PdfResult.Pixels(425, 550)), r.inputs().get(0).pages());
        assertFalse(r.pdfA());
        try (PDDocument doc = open(out.toByteArray())) {
            assertEquals(3, doc.getNumberOfPages());
            for (PDPage p : doc.getPages()) {
                assertSize(p, 612, 792); // 425 x 550 pixels at 50 dpi: Letter
                PDImageXObject img = image(p);
                assertEquals(COSName.CCITTFAX_DECODE, img.getCOSObject().getFilters());
                assertEquals(1, img.getBitsPerComponent());
            }
            assertTrue(dark(render(doc, 0, 36), 0.2, 0.2), "the marker top-left");
            assertFalse(dark(render(doc, 0, 36), 0.8, 0.2));
        }
        assertEquals(List.of(), Pdfs.left(temp));
    }

    @ParameterizedTest
    @EnumSource(TiffCompression.class)
    void everyTiffCompressionTheJdkReadsIsConverted(TiffCompression c) throws IOException {
        Colour colour = c.bilevelOnly() ? Colour.BILEVEL : Colour.RGB;
        try (PDDocument doc = open(pdf(images(), TestImages.tiff(c, colour, 2)))) {
            assertEquals(2, doc.getNumberOfPages());
            BufferedImage page = render(doc, 1, 36);
            if (colour == Colour.RGB) {
                assertTrue(red(page, 0.2, 0.2), "the red marker top-left");
                assertFalse(red(page, 0.8, 0.8));
            } else {
                assertTrue(dark(page, 0.2, 0.2), "the marker top-left");
            }
        }
    }

    @Test
    void greyPagesStayGreyAndColourPagesAreLossless() throws IOException {
        try (PDDocument doc = open(pdf(images(), TestImages.tiff(TiffCompression.LZW, Colour.GREY, 1),
                TestImages.png(PngKind.RGB)))) {
            PDImageXObject grey = image(doc.getPage(0));
            assertEquals("DeviceGray", grey.getColorSpace().getName());
            assertEquals(COSName.FLATE_DECODE, grey.getCOSObject().getFilters());
            PDImageXObject rgb = image(doc.getPage(1));
            assertEquals("DeviceRGB", rgb.getColorSpace().getName());
            assertEquals(COSName.FLATE_DECODE, rgb.getCOSObject().getFilters());
        }
    }

    @Test
    void aJpegGoesInAsItIsWithoutBeingCompressedAgain() throws IOException {
        byte[] jpeg = TestImages.jpeg();
        try (PDDocument doc = open(pdf(images(), jpeg))) {
            PDImageXObject img = image(doc.getPage(0));
            assertEquals(COSName.DCT_DECODE, img.getCOSObject().getFilters());
            assertEquals("DeviceRGB", img.getColorSpace().getName());
            byte[] stored;
            try (InputStream in = img.getCOSObject().createRawInputStream()) {
                stored = in.readAllBytes();
            }
            // the coded picture, from the start of the scan to the end, is byte for byte the original
            int scan = indexOf(jpeg, new byte[] {(byte) 0xFF, (byte) 0xDA});
            byte[] tail = Arrays.copyOfRange(jpeg, scan, jpeg.length);
            assertArrayEquals(tail, Arrays.copyOfRange(stored, stored.length - tail.length, stored.length));
            assertTrue(red(render(doc, 0, 36), 0.2, 0.2));
        }
    }

    @Test
    void aCmykJpegKeepsItsInksTheRightWayRound() throws IOException {
        try (PDDocument doc = open(pdf(images(), TestImages.cmykJpeg()))) {
            PDImageXObject img = image(doc.getPage(0));
            assertEquals(COSName.DCT_DECODE, img.getCOSObject().getFilters());
            assertEquals("DeviceCMYK", img.getColorSpace().getName());
            BufferedImage page = render(doc, 0, 72);
            assertTrue(red(page, 0.2, 0.2), "magenta and yellow ink make the red marker");
            assertFalse(red(page, 0.8, 0.8));
            assertTrue(page.getRGB(page.getWidth() * 4 / 5, page.getHeight() * 4 / 5) == 0xFFFFFFFF
                    || ((page.getRGB(page.getWidth() * 4 / 5, page.getHeight() * 4 / 5) >> 8) & 0xFF) > 200,
                    "no ink is white, not black");
        }
    }

    @Test
    void pngKindsAreConverted() throws IOException {
        try (PDDocument doc = open(pdf(images(), TestImages.png(PngKind.RGB_ALPHA), TestImages.png(PngKind.GREY_16),
                TestImages.png(PngKind.RGB_16), TestImages.png(PngKind.PALETTE), TestImages.png(PngKind.BILEVEL)))) {
            assertEquals(5, doc.getNumberOfPages());
            assertNotNull(image(doc.getPage(0)).getCOSObject().getCOSDictionary(COSName.SMASK), "alpha as a soft mask");
            assertEquals(8, image(doc.getPage(1)).getBitsPerComponent(), "16-bit grey as 8-bit");
            assertEquals("DeviceGray", image(doc.getPage(1)).getColorSpace().getName());
            assertEquals(8, image(doc.getPage(2)).getBitsPerComponent(), "16-bit colour as 8-bit");
            assertTrue(red(render(doc, 2, 36), 0.2, 0.2));
            assertTrue(red(render(doc, 3, 36), 0.2, 0.2), "the palette's red");
            assertEquals(COSName.CCITTFAX_DECODE, image(doc.getPage(4)).getCOSObject().getFilters());
            assertTrue(dark(render(doc, 1, 36), 0.2, 0.2));
            assertFalse(dark(render(doc, 1, 36), 0.8, 0.2));
        }
    }

    @Test
    void severalInputsBecomeOnePdfInTheOrderGiven() throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        PdfResult r = images().convert(Pdfs.inputs(TestImages.tiff(TiffCompression.CCITT_T4, Colour.BILEVEL, 2),
                TestImages.jpeg(), TestImages.png(PngKind.GREY)), out);
        assertEquals(4, r.pages());
        assertEquals(List.of(Format.TIFF, Format.JPEG, Format.PNG),
                r.inputs().stream().map(PdfResult.Input::format).toList());
        assertEquals(List.of(2, 1, 1), r.inputs().stream().map(i -> i.pages().size()).toList());
        try (PDDocument doc = open(out.toByteArray())) {
            assertEquals(COSName.CCITTFAX_DECODE, image(doc.getPage(1)).getCOSObject().getFilters());
            assertEquals(COSName.DCT_DECODE, image(doc.getPage(2)).getCOSObject().getFilters());
            assertEquals(COSName.FLATE_DECODE, image(doc.getPage(3)).getCOSObject().getFilters());
        }
    }

    @Test
    void thePageSizeComesFromTheImagesResolution() throws IOException {
        BufferedImage wide = TestImages.page(Colour.RGB, 400, 200);
        try (PDDocument doc = open(pdf(images(), TestImages.jpeg(wide, 100), TestImages.jpeg(wide, 0),
                TestImages.png(PngKind.RGB, 400, 200, 0, null),
                TestImages.tiff(TiffCompression.LZW, Colour.RGB, 1, 400, 200, 10, 1),
                TestImages.tiff(TiffCompression.LZW, Colour.RGB, 1, 400, 200, 300, 1)))) {
            assertSize(doc.getPage(0), 288, 144);   // 100 dpi
            assertSize(doc.getPage(1), 144, 72);    // none: 200 dpi
            assertSize(doc.getPage(2), 144, 72);    // none: 200 dpi
            assertSize(doc.getPage(3), 144, 72);    // 10 dpi is outside 50 to 1200: 200 dpi
            assertSize(doc.getPage(4), 96, 48);     // 300 dpi
        }
    }

    @Test
    void fittedPagesAreTheFixedSizeAndSmallImagesAreNotEnlarged() throws IOException {
        ImagesToPdf a4 = new ImagesToPdf(ImageLimits.defaults().withTempFolder(temp).withPageSize(PageSize.A4));
        BufferedImage small = TestImages.page(Colour.RGB, 100, 50);
        try (PDDocument doc = open(pdf(a4, TestImages.jpeg(small, 100), TestImages.tiff(TiffCompression.LZW,
                Colour.RGB, 1, 1700, 2200, 200, 1)))) {
            assertSize(doc.getPage(0), 595.28, 841.89);
            assertSize(doc.getPage(1), 595.28, 841.89);
            BufferedImage page = render(doc, 0, 72);
            int reds = 0;
            for (int y = 0; y < page.getHeight(); y++) {
                for (int x = 0; x < page.getWidth(); x++) {
                    if (red(page, (double) x / page.getWidth(), (double) y / page.getHeight())) reds++;
                }
            }
            // 100 x 50 pixels at 100 dpi = 72 x 36 points; its red quarter about 36 x 18 = 648 at 72 dpi
            assertTrue(reds > 400 && reds < 1000, "the small image keeps its size: " + reds);
            assertTrue(red(page, 0.47, 0.49), "and sits in the middle");
            BufferedImage big = render(doc, 1, 36);
            assertTrue(red(big, 0.2, 0.2), "a Letter-shaped page shrinks to fit A4");
            assertFalse(red(big, 0.6, 0.6));
        }
    }

    @Test
    void aTiledTiffIsConverted() throws IOException {
        try (PDDocument doc = open(pdf(images(), TestImages.tiff(TiffCompression.DEFLATE, Colour.RGB, 2, 400, 300,
                100, 1, 128)))) {
            assertEquals(2, doc.getNumberOfPages());
            assertTrue(red(render(doc, 1, 36), 0.2, 0.2));
        }
    }

    @Test
    void thePageStaysWithinTheSizesPdfAllows() throws IOException {
        // 20000 pixels at 50 dpi would be 28800 points wide; 4 pixels at 1200 dpi would be 0.24 points
        try (PDDocument doc = open(pdf(images(), TestImages.tiff(TiffCompression.CCITT_T6, Colour.BILEVEL, 1, 20_000,
                1000, 50, 1), TestImages.png(PngKind.GREY, 4, 4, 1200, null)))) {
            assertSize(doc.getPage(0), 14_400, 720);
            assertSize(doc.getPage(1), 3, 3);
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 2, 3, 4, 5, 6, 7, 8})
    void aJpegIsTurnedTheWayItsExifSays(int orientation) throws IOException {
        try (PDDocument doc = open(pdf(images(), TestImages.jpegOriented(orientation)))) {
            assertSize(doc.getPage(0), 288, 144); // shown 400 x 200 pixels at 100 dpi, landscape
            BufferedImage page = render(doc, 0, 50);
            assertTrue(red(page, 0.25, 0.25), "marker top-left");
            assertFalse(red(page, 0.75, 0.25), "not top-right");
            assertFalse(red(page, 0.25, 0.75), "not bottom-left");
            assertFalse(red(page, 0.75, 0.75), "not bottom-right");
            assertEquals(COSName.DCT_DECODE, image(doc.getPage(0)).getCOSObject().getFilters(), "still as it was");
        }
    }

    @Test
    void aTiffIsTurnedTheWayItsOrientationTagSays() throws IOException {
        // stored upright with the marker top-left and tag 6 (turn 90 degrees clockwise to show)
        try (PDDocument doc = open(pdf(images(), TestImages.tiff(TiffCompression.LZW, Colour.RGB, 1, 400, 200, 100,
                6)))) {
            assertSize(doc.getPage(0), 144, 288);
            BufferedImage page = render(doc, 0, 50);
            assertTrue(red(page, 0.75, 0.25), "the stored top-left is shown top-right");
            assertFalse(red(page, 0.25, 0.25));
        }
    }

    @Test
    void anInputCanBeAFileOrAStream() throws IOException {
        Path file = Files.write(Files.createTempFile("made-up-", ".bin"), TestImages.png(PngKind.GREY));
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            PdfResult r = images().convert(List.of(ImageInput.of(file),
                    ImageInput.of(new ByteArrayInputStream(TestImages.jpeg()))), out);
            assertEquals(2, r.pages());
        } finally {
            Files.delete(file);
        }
    }

    @Test
    void theFormatIsToldFromTheFirstBytesOnly() throws IOException {
        assertEquals(Format.TIFF, ImagesToPdf.detect(new ByteArrayInputStream(
                TestImages.tiff(TiffCompression.LZW, Colour.GREY, 1))));
        assertEquals(Format.JPEG, ImagesToPdf.detect(new ByteArrayInputStream(TestImages.jpeg())));
        assertEquals(Format.PNG, ImagesToPdf.detect(new ByteArrayInputStream(TestImages.png(PngKind.GREY))));
        ImageException e = org.junit.jupiter.api.Assertions.assertThrows(ImageException.class,
                () -> ImagesToPdf.detect(new ByteArrayInputStream("GIF89a made-up".getBytes())));
        assertEquals(ImageCode.IMG_FORMAT_UNSUPPORTED, e.platformCode());
    }

    static int indexOf(byte[] a, byte[] b) {
        outer:
        for (int i = 2; i <= a.length - b.length; i++) {
            for (int j = 0; j < b.length; j++) if (a[i + j] != b[j]) continue outer;
            return i;
        }
        return -1;
    }

}
