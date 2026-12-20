package com.documentplatform.images;

import com.documentplatform.images.testkit.Damaged;
import com.documentplatform.images.testkit.TestImages;
import com.documentplatform.images.testkit.TestImages.Colour;
import com.documentplatform.images.testkit.TestImages.PngKind;
import com.documentplatform.images.testkit.TestImages.TiffCompression;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

import static com.documentplatform.images.Pdfs.refused;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LimitsTest {

    @TempDir
    Path temp;

    ImageLimits limits() {
        return ImageLimits.defaults().withTempFolder(temp);
    }

    @Test
    void theDefaultsAreTheApprovedOnes() {
        ImageLimits d = ImageLimits.defaults();
        assertEquals(50L * 1024 * 1024, d.maxInputBytes());
        assertEquals(100, d.maxInputs());
        assertEquals(500, d.maxPages());
        assertEquals(150_000_000L, d.maxPagePixels());
        assertEquals(30_000, d.maxSide());
        assertEquals(600L * 1024 * 1024, d.maxPageBytes());
        assertEquals(PageSize.FROM_RESOLUTION, d.pageSize());
        assertEquals(false, d.pdfA());
    }

    @Test
    void anInputLongerThanTheLimitIsRefusedWhileReading() {
        ImagesToPdf images = new ImagesToPdf(limits().withMaxInputBytes(1024 * 1024));
        byte[] big = new byte[1024 * 1024 + 1];
        System.arraycopy(TestImages.jpeg(), 0, big, 0, 100);
        ImageException e = refused(images, temp, List.of(ImageInput.of(TestImages.jpeg()),
                ImageInput.of(new ByteArrayInputStream(big))));
        assertEquals(ImageCode.IMG_TOO_LARGE, e.platformCode());
        assertEquals(1, e.input());
    }

    @Test
    void tooManyInputsAreRefusedBeforeAnyIsRead() {
        ImagesToPdf images = new ImagesToPdf(limits().withMaxInputs(2));
        byte[] j = TestImages.jpeg();
        assertEquals(ImageCode.IMG_TOO_MANY_INPUTS, refused(images, temp, j, j, j).platformCode());
    }

    @Test
    void pagesAreCountedAcrossInputs() {
        ImagesToPdf images = new ImagesToPdf(limits().withMaxPages(4));
        byte[] three = TestImages.tiff(TiffCompression.CCITT_T6, Colour.BILEVEL, 3);
        ImageException e = refused(images, temp, three, three);
        assertEquals(ImageCode.IMG_TOO_MANY_PAGES, e.platformCode());
        assertEquals(1, e.input());
        assertEquals(2, e.page(), "the fifth page in all is the second of the second input");
    }

    @Test
    void aPageClaimingAHugeSizeIsRefusedBeforeItIsDecoded() {
        ImagesToPdf images = new ImagesToPdf(limits());
        assertTimeoutPreemptively(Duration.ofSeconds(10), () -> {
            for (byte[] f : List.of(
                    Damaged.tiffClaimingSize(TestImages.tiff(TiffCompression.LZW, Colour.RGB, 1), 100_000, 100_000),
                    Damaged.jpegClaimingSize(TestImages.jpeg(), 65_000, 65_000),
                    Damaged.pngClaimingSize(TestImages.png(PngKind.RGB), 100_000, 100_000))) {
                ImageException e = refused(images, temp, f);
                assertEquals(ImageCode.IMG_PAGE_TOO_LARGE, e.platformCode());
                assertEquals(0, e.input());
                assertEquals(1, e.page());
            }
        });
    }

    @Test
    void aPageWiderOrTallerThanTheSideLimitIsRefused() {
        ImagesToPdf images = new ImagesToPdf(limits().withMaxSide(1000));
        ImageException e = refused(images, temp, TestImages.png(PngKind.BILEVEL, 1200, 10, 0, null));
        assertEquals(ImageCode.IMG_PAGE_TOO_LARGE, e.platformCode());
        assertEquals("maxSide", e.what());
    }

    @Test
    void aPageTooBigToHoldInMemoryIsRefused() {
        ImagesToPdf images = new ImagesToPdf(limits().withMaxPageBytes(16L * 1024 * 1024));
        // 2500 x 2500 RGB = 18.75 MB decoded, though the file is small
        ImageException e = refused(images, temp, TestImages.png(PngKind.RGB, 2500, 2500, 0, null));
        assertEquals(ImageCode.IMG_PAGE_TOO_LARGE, e.platformCode());
        assertEquals("maxPageBytes", e.what());
        ImagesToPdf pixels = new ImagesToPdf(limits().withMaxPagePixels(1_000_000));
        assertEquals("maxPagePixels", refused(pixels, temp, TestImages.png(PngKind.GREY, 1100, 1000, 0, null)).what());
    }

    @Test
    void nothingToConvertIsRefused() {
        assertEquals(ImageCode.IMG_EMPTY, refused(new ImagesToPdf(limits()), temp, List.of()).platformCode());
    }

    @Test
    void limitsOutsideTheirBoundsAreRefusedByName() {
        ImageLimits d = ImageLimits.defaults();
        assertInvalid("maxInputBytes", () -> d.withMaxInputBytes(1024 * 1024 - 1));
        assertInvalid("maxInputBytes", () -> d.withMaxInputBytes(500L * 1024 * 1024 + 1));
        assertInvalid("maxInputs", () -> d.withMaxInputs(0));
        assertInvalid("maxInputs", () -> d.withMaxInputs(1001));
        assertInvalid("maxPages", () -> d.withMaxPages(0));
        assertInvalid("maxPages", () -> d.withMaxPages(5001));
        assertInvalid("maxPagePixels", () -> d.withMaxPagePixels(0));
        assertInvalid("maxPagePixels", () -> d.withMaxPagePixels(400_000_001));
        assertInvalid("maxSide", () -> d.withMaxSide(999));
        assertInvalid("maxSide", () -> d.withMaxSide(65_536));
        assertInvalid("maxPageBytes", () -> d.withMaxPageBytes(16L * 1024 * 1024 - 1));
        assertInvalid("tempFolder", () -> d.withTempFolder(temp.resolve("not-there")));
    }

    static void assertInvalid(String what, org.junit.jupiter.api.function.Executable e) {
        ImageException x = assertThrows(ImageException.class, e);
        assertEquals(ImageCode.IMG_LIMITS_INVALID, x.platformCode());
        assertEquals(what, x.what());
    }

    @Test
    void anInterruptedConversionStopsAndWritesNothing() {
        ImagesToPdf images = new ImagesToPdf(limits());
        Thread.currentThread().interrupt();
        try {
            ImageException e = refused(images, temp, TestImages.jpeg());
            assertEquals(ImageCode.IMG_INTERRUPTED, e.platformCode());
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    void anOutputThatCannotBeWrittenIsItsOwnCode() {
        ImagesToPdf images = new ImagesToPdf(limits());
        OutputStream broken = new OutputStream() {
            @Override
            public void write(int b) throws IOException {
                throw new IOException("made-up disk full");
            }

            @Override
            public void write(byte[] b, int off, int len) throws IOException {
                throw new IOException("made-up disk full");
            }
        };
        ImageException e = assertThrows(ImageException.class,
                () -> images.convert(Pdfs.inputs(TestImages.jpeg()), broken));
        assertEquals(ImageCode.IMG_OUTPUT_FAILED, e.platformCode());
        assertTrue(!e.getMessage().contains("made-up disk full"), "never the stream's own text");
        assertEquals(List.of(), Pdfs.left(temp));
    }
}
