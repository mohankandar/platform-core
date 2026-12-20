package com.documentplatform.images;

import com.documentplatform.images.testkit.Damaged;
import com.documentplatform.images.testkit.TestImages;
import com.documentplatform.images.testkit.TestImages.Colour;
import com.documentplatform.images.testkit.TestImages.PngKind;
import com.documentplatform.images.testkit.TestImages.TiffCompression;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Duration;
import java.util.Locale;

import static com.documentplatform.images.Pdfs.refused;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DamagedTest {

    @TempDir
    Path temp;

    static final byte[] TIFF = TestImages.tiff(TiffCompression.LZW, Colour.RGB, 2);
    static final byte[] G4 = TestImages.tiff(TiffCompression.CCITT_T6, Colour.BILEVEL, 2);
    static final byte[] JPEG = TestImages.jpeg();
    static final byte[] PNG = TestImages.png(PngKind.RGB);

    ImageException refusedAlone(byte[] file) {
        ImageException e = refused(Pdfs.images(temp), temp, file);
        assertEquals(0, e.input());
        assertOwnTextOnly(e);
        return e;
    }

    /** The message is our code's text and the position; never a reader's text, an offset or a class name. */
    static void assertOwnTextOnly(ImageException e) {
        String m = e.getMessage().toLowerCase(Locale.ROOT);
        for (String inner : new String[] {"exception", "javax", "offset", "iio", "eof", "index", "null"}) {
            assertFalse(m.contains(inner), "message holds '" + inner + "': " + e.getMessage());
        }
        assertTrue(e.getMessage().startsWith(e.platformCode().code()), e.getMessage());
    }

    void assertDamaged(byte[] file, int page) {
        ImageException e = refusedAlone(file);
        assertEquals(ImageCode.IMG_DAMAGED, e.platformCode(), e::getMessage);
        assertEquals(page, e.page(), e::getMessage);
    }

    void assertUnsupported(byte[] file, String named) {
        ImageException e = refusedAlone(file);
        assertEquals(ImageCode.IMG_FORMAT_UNSUPPORTED, e.platformCode(), e::getMessage);
        assertTrue(e.what().contains(named), e.what());
    }

    // ---- TIFF ----

    @Test
    void aTruncatedTiffIsDamaged() {
        assertDamaged(Damaged.truncated(TIFF, TIFF.length / 2), 1);
        assertDamaged(Damaged.truncated(G4, 6), 0);
    }

    @Test
    void anEndlessPageChainStopsAtOnce() {
        assertTimeoutPreemptively(Duration.ofSeconds(10), () -> assertDamaged(Damaged.tiffIfdLoop(G4), 3));
    }

    @Test
    void aPageOffsetBeyondTheFileIsDamaged() {
        assertDamaged(Damaged.tiffOffsetBeyondEnd(TIFF), 2);
    }

    @Test
    void anEmptyOrMissingStripIsDamaged() {
        assertDamaged(Damaged.tiffZeroStrip(TIFF), 1);
        assertDamaged(Damaged.tiffStripBeyondEnd(G4), 1);
    }

    @Test
    void aTileClaimingAHugeSizeIsRefusedBeforeItIsMade() {
        byte[] tiled = TestImages.tiff(TiffCompression.DEFLATE, Colour.RGB, 1, 400, 300, 100, 1, 128);
        assertTimeoutPreemptively(Duration.ofSeconds(10), () -> {
            assertDamaged(Damaged.tiffClaimingTile(tiled, 60_000, 60_000), 1);
            assertDamaged(Damaged.tiffClaimingTile(tiled, 29_984, 29_984), 1); // each side allowed, the area not
            // one tile on the page, so the tile count still fits the claim: the reader would size its buffer from it
            byte[] oneTile = TestImages.tiff(TiffCompression.DEFLATE, Colour.RGB, 1, 100, 100, 100, 1, 128);
            assertDamaged(Damaged.tiffClaimingTile(oneTile, 20_000, 20_000), 1);
        });
    }

    @Test
    void deepAndFloatingPointSamplesAreRefusedByName() {
        assertUnsupported(Damaged.tiffBits(TestImages.tiff(TiffCompression.LZW, Colour.GREY, 1), 32),
                "TIFF 32-bit samples");
        assertUnsupported(Damaged.tiffFloatSamples(TIFF), "TIFF floating-point samples");
    }

    @Test
    void oldStyleJpegInTiffAndBigTiffAreRefusedByName() {
        assertUnsupported(Damaged.tiffCompression(TIFF, 6), "TIFF compression 6 (old-style JPEG)");
        assertUnsupported(Damaged.tiffCompression(TIFF, 34712), "TIFF compression 34712");
        assertUnsupported(Damaged.bigTiff(), "BigTIFF");
    }

    // ---- JPEG ----

    @Test
    void aTruncatedJpegIsDamagedNotPaddedWithGrey() {
        assertDamaged(Damaged.truncated(JPEG, JPEG.length * 3 / 5), 1);
        assertDamaged(Damaged.jpegWithoutEnd(JPEG), 1);
        assertDamaged(Damaged.truncated(JPEG, 40), 1);
    }

    @Test
    void aJpegWithAGarbledScanIsDamaged() {
        assertDamaged(Damaged.jpegGarbledScan(JPEG), 1);
    }

    @Test
    void jpegCodingsTheJdkCannotReadAreRefusedByName() {
        assertUnsupported(Damaged.jpegArithmetic(JPEG), "JPEG arithmetic coding");
        assertUnsupported(Damaged.jpegLossless(JPEG), "JPEG lossless");
    }

    // ---- PNG ----

    @Test
    void aTruncatedPngIsDamaged() {
        assertDamaged(Damaged.truncated(PNG, PNG.length / 2), 1);
        assertDamaged(Damaged.truncated(PNG, 20), 1);
    }

    @Test
    void aPngWithAWrongChecksumOrDataAfterItsEndIsDamaged() {
        assertDamaged(Damaged.pngBadCrc(PNG), 1);
        assertDamaged(Damaged.pngTrailing(PNG), 1);
    }

    @Test
    void anAnimatedPngIsRefusedByName() {
        assertUnsupported(Damaged.apng(PNG), "APNG");
    }

    // ---- Any ----

    @Test
    void aFileThatIsNoImageIsRefusedWhateverItIsCalled() {
        assertUnsupported(Damaged.notAnImage(), "not TIFF, JPEG or PNG");
        assertUnsupported(new byte[0], "not TIFF, JPEG or PNG");
    }

    @Test
    void theRefusalNamesWhichInputItWas() {
        ImageException e = refused(Pdfs.images(temp), temp, G4, JPEG, Damaged.pngBadCrc(PNG));
        assertEquals(ImageCode.IMG_DAMAGED, e.platformCode());
        assertEquals(2, e.input());
        assertEquals(1, e.page());
        assertTrue(e.getMessage().contains("input 3"), e.getMessage());
    }
}
