package com.documentplatform.images;

import com.documentplatform.images.testkit.TestImages;
import com.documentplatform.images.testkit.TestImages.Colour;
import com.documentplatform.images.testkit.TestImages.PngKind;
import com.documentplatform.images.testkit.TestImages.TiffCompression;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDDocumentInformation;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.verapdf.gf.foundry.VeraGreenfieldFoundryProvider;
import org.verapdf.pdfa.Foundries;
import org.verapdf.pdfa.PDFAParser;
import org.verapdf.pdfa.PDFAValidator;
import org.verapdf.pdfa.flavours.PDFAFlavour;
import org.verapdf.pdfa.results.TestAssertion;
import org.verapdf.pdfa.results.ValidationResult;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Set;
import java.util.stream.Collectors;

import static com.documentplatform.images.Pdfs.open;
import static com.documentplatform.images.Pdfs.pdf;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MetadataAndPdfATest {

    static final String PLANTED = "MADE-UP-CAMERA-7731";

    @TempDir
    Path temp;

    @BeforeAll
    static void vera() {
        VeraGreenfieldFoundryProvider.initialise();
    }

    @Test
    void noMetadataOfAnImageReachesThePdf() throws IOException {
        byte[] pdf = pdf(Pdfs.images(temp), TestImages.jpegWithMetadata(PLANTED),
                TestImages.png(PngKind.RGB, 200, 100, 72, PLANTED));
        assertFalse(Pdfs.everything(pdf).contains(PLANTED), "EXIF, XMP, comments and PNG text are left out");
        try (PDDocument doc = open(pdf)) {
            PDDocumentInformation info = doc.getDocumentInformation();
            assertEquals(Set.of("Producer", "CreationDate"), info.getMetadataKeys());
            assertEquals("platform-images", info.getProducer());
            assertNotNull(info.getCreationDate());
            assertEquals(null, doc.getDocumentCatalog().getMetadata(), "no XMP unless PDF/A");
            assertTrue(doc.getDocumentCatalog().getOutputIntents().isEmpty());
        }
    }

    @Test
    void pdfAOutputPassesVeraPdfForEveryKindOfPage() throws Exception {
        ImagesToPdf images = new ImagesToPdf(ImageLimits.defaults().withTempFolder(temp).withPdfA(true));
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        PdfResult r = images.convert(Pdfs.inputs(TestImages.tiff(TiffCompression.CCITT_T6, Colour.BILEVEL, 2),
                TestImages.jpegWithMetadata(PLANTED), TestImages.jpegOriented(6), TestImages.png(PngKind.RGB_ALPHA),
                TestImages.png(PngKind.GREY_16), TestImages.tiff(TiffCompression.LZW, Colour.GREY, 1),
                TestImages.tiff(TiffCompression.CCITT_T6, Colour.BILEVEL, 1, 20_000, 1000, 50, 1),
                TestImages.png(PngKind.GREY, 4, 4, 1200, null)), out);
        assertTrue(r.pdfA());
        assertEquals(9, r.pages());
        assertPdfA2b(out.toByteArray());
        assertFalse(Pdfs.everything(out.toByteArray()).contains(PLANTED));
    }

    @Test
    void aCmykJpegCannotGoIntoPdfA() throws IOException {
        ImagesToPdf images = new ImagesToPdf(ImageLimits.defaults().withTempFolder(temp).withPdfA(true));
        ImageException e = Pdfs.refused(images, temp, TestImages.cmykJpeg());
        assertEquals(ImageCode.IMG_FORMAT_UNSUPPORTED, e.platformCode());
        assertEquals("CMYK JPEG in PDF/A", e.what());
    }

    static void assertPdfA2b(byte[] pdf) throws Exception {
        try (PDFAParser parser = Foundries.defaultInstance().createParser(new ByteArrayInputStream(pdf),
                PDFAFlavour.PDFA_2_B);
             PDFAValidator validator = Foundries.defaultInstance().createValidator(PDFAFlavour.PDFA_2_B, false)) {
            ValidationResult result = validator.validate(parser);
            String failed = result.getTestAssertions().stream()
                    .filter(a -> a.getStatus() == TestAssertion.Status.FAILED)
                    .map(a -> a.getRuleId().getClause() + "-" + a.getRuleId().getTestNumber() + " " + a.getMessage())
                    .distinct().collect(Collectors.joining("\n"));
            assertTrue(result.isCompliant(), failed);
        }
    }
}
