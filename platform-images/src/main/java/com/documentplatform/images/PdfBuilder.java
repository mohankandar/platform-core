package com.documentplatform.images;

import org.apache.pdfbox.cos.COSArray;
import org.apache.pdfbox.cos.COSInteger;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.cos.COSString;
import org.apache.pdfbox.io.MemoryUsageSetting;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDDocumentInformation;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDMetadata;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.graphics.color.PDColorSpace;
import org.apache.pdfbox.pdmodel.graphics.color.PDDeviceCMYK;
import org.apache.pdfbox.pdmodel.graphics.color.PDDeviceGray;
import org.apache.pdfbox.pdmodel.graphics.color.PDDeviceRGB;
import org.apache.pdfbox.pdmodel.graphics.color.PDOutputIntent;
import org.apache.pdfbox.pdmodel.graphics.image.CCITTFactory;
import org.apache.pdfbox.pdmodel.graphics.image.LosslessFactory;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;
import org.apache.pdfbox.util.Matrix;

import java.awt.color.ColorSpace;
import java.awt.color.ICC_Profile;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.Closeable;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.Calendar;
import java.util.GregorianCalendar;
import java.util.TimeZone;

/**
 * The PDF being built: one page per image, sized from the resolution or fitted into a fixed page, turned by the
 * image's orientation through the page's matrix (the image itself is never turned, so a JPEG stays as it was). The
 * document info holds only the producer and the creation time; PDF/A-2b adds the sRGB output intent and matching XMP.
 * Its stream cache lives in the temporary folder and is deleted on {@link #close()}.
 */
final class PdfBuilder implements Closeable {

    static final String PRODUCER = "platform-images";
    private static final double DEFAULT_DPI = 200;
    private static final double MIN_DPI = 50;
    private static final double MAX_DPI = 1200;
    static final float MIN_UNITS = 3;
    static final float MAX_UNITS = 14_400;

    private final PDDocument doc;
    private final PageSize size;
    private final boolean pdfA;
    private final Instant created = Instant.now().truncatedTo(ChronoUnit.SECONDS);

    PdfBuilder(Path tempFolder, PageSize size, boolean pdfA) {
        this.doc = new PDDocument(MemoryUsageSetting.setupTempFileOnly().setTempDir(tempFolder.toFile()).streamCache);
        this.size = size;
        this.pdfA = pdfA;
    }

    /** A decoded page: CCITT G4 when bilevel, else lossless (alpha as a soft mask). */
    void add(BufferedImage img, Page p) throws IOException {
        PDImageXObject x = Decode.bilevel(img) ? CCITTFactory.createFromImage(doc, Decode.binary(img))
                : LosslessFactory.createFromImage(doc, Decode.eightBit(img));
        place(x, p);
    }

    /** A JPEG as it is (its metadata segments already dropped). */
    void addJpeg(JpegScan.Jpeg j) throws IOException {
        PDColorSpace cs = switch (j.components()) {
            case 1 -> PDDeviceGray.INSTANCE;
            case 3 -> PDDeviceRGB.INSTANCE;
            default -> PDDeviceCMYK.INSTANCE;
        };
        PDImageXObject x = new PDImageXObject(doc, new ByteArrayInputStream(j.embedded()), COSName.DCT_DECODE,
                (int) j.page().width(), (int) j.page().height(), 8, cs);
        if (j.components() == 4 && j.adobe()) {
            // Adobe CMYK JPEGs store their inks inverted
            COSArray decode = new COSArray();
            for (int k = 0; k < 4; k++) {
                decode.add(COSInteger.ONE);
                decode.add(COSInteger.ZERO);
            }
            x.getCOSObject().setItem(COSName.DECODE, decode);
        }
        place(x, j.page());
    }

    private void place(PDImageXObject x, Page p) throws IOException {
        boolean turned = p.orientation() >= 5;
        double dx = dpi(p.dpiX(), p.dpiY());
        double dy = dpi(p.dpiY(), p.dpiX());
        // the page as shown, in points at the image's own resolution
        float w = (float) ((turned ? p.height() / dy : p.width() / dx) * 72);
        float h = (float) ((turned ? p.width() / dx : p.height() / dy) * 72);
        PDRectangle box;
        float left = 0;
        float bottom = 0;
        if (size.fromResolution()) {
            // PDF limits a page to 3 .. 14400 units (PDF/A-2 6.1.13; viewers refuse larger pages)
            float down = Math.min(1, MAX_UNITS / Math.max(w, h));
            w *= down;
            h *= down;
            float bw = Math.max(w, MIN_UNITS);
            float bh = Math.max(h, MIN_UNITS);
            box = new PDRectangle(bw, bh);
            left = (bw - w) / 2;
            bottom = (bh - h) / 2;
        } else {
            box = new PDRectangle(size.width(), size.height());
            float scale = Math.min(1, Math.min((size.width() - 2 * size.margin()) / w,
                    (size.height() - 2 * size.margin()) / h));
            w *= scale;
            h *= scale;
            left = (size.width() - w) / 2;
            bottom = (size.height() - h) / 2;
        }
        PDPage page = new PDPage(box);
        doc.addPage(page);
        try (PDPageContentStream c = new PDPageContentStream(doc, page)) {
            c.drawImage(x, matrix(p.orientation(), w, h, left, bottom));
        }
    }

    /** Maps the image's unit square to the shown rectangle, turned and mirrored as the orientation says. */
    static Matrix matrix(int orientation, float w, float h, float x, float y) {
        return switch (orientation) {
            case 2 -> new Matrix(-w, 0, 0, h, x + w, y);
            case 3 -> new Matrix(-w, 0, 0, -h, x + w, y + h);
            case 4 -> new Matrix(w, 0, 0, -h, x, y + h);
            case 5 -> new Matrix(0, -h, -w, 0, x + w, y + h);
            case 6 -> new Matrix(0, -h, w, 0, x, y + h);
            case 7 -> new Matrix(0, h, w, 0, x, y);
            case 8 -> new Matrix(0, h, -w, 0, x + w, y);
            default -> new Matrix(w, 0, 0, h, x, y);
        };
    }

    private static double dpi(double own, double other) {
        if (own >= MIN_DPI && own <= MAX_DPI) return own;
        if (other >= MIN_DPI && other <= MAX_DPI) return other;
        return DEFAULT_DPI;
    }

    /** Info, PDF/A parts and the file identifier, then the whole PDF to {@code file}. */
    void save(Path file) throws IOException {
        Calendar when = GregorianCalendar.from(created.atZone(ZoneOffset.UTC));
        when.setTimeZone(TimeZone.getTimeZone("UTC"));
        PDDocumentInformation info = new PDDocumentInformation();
        info.setProducer(PRODUCER);
        info.setCreationDate(when);
        doc.setDocumentInformation(info);
        doc.getDocument().setVersion(1.7f);
        doc.getDocumentCatalog().getCOSObject().setName(COSName.VERSION, "1.7");
        byte[] id = new byte[16];
        new SecureRandom().nextBytes(id);
        COSArray ids = new COSArray();
        ids.add(new COSString(id));
        ids.add(new COSString(id));
        doc.getDocument().getTrailer().setItem(COSName.ID, ids);
        if (pdfA) pdfA();
        doc.save(file.toFile());
    }

    private void pdfA() throws IOException {
        byte[] srgb = ICC_Profile.getInstance(ColorSpace.CS_sRGB).getData();
        PDOutputIntent intent = new PDOutputIntent(doc, new ByteArrayInputStream(srgb));
        intent.setInfo("sRGB IEC61966-2.1");
        intent.setOutputCondition("sRGB IEC61966-2.1");
        intent.setOutputConditionIdentifier("sRGB IEC61966-2.1");
        intent.setRegistryName("http://www.color.org");
        doc.getDocumentCatalog().addOutputIntent(intent);
        String date = DateTimeFormatter.ISO_INSTANT.format(created);
        String xmp = "<?xpacket begin=\"\uFEFF\" id=\"W5M0MpCehiHzreSzNTczkc9d\"?>\n"
                + "<x:xmpmeta xmlns:x=\"adobe:ns:meta/\">\n"
                + " <rdf:RDF xmlns:rdf=\"http://www.w3.org/1999/02/22-rdf-syntax-ns#\">\n"
                + "  <rdf:Description rdf:about=\"\" xmlns:pdfaid=\"http://www.aiim.org/pdfa/ns/id/\""
                + " xmlns:pdf=\"http://ns.adobe.com/pdf/1.3/\" xmlns:xmp=\"http://ns.adobe.com/xap/1.0/\">\n"
                + "   <pdfaid:part>2</pdfaid:part>\n"
                + "   <pdfaid:conformance>B</pdfaid:conformance>\n"
                + "   <pdf:Producer>" + PRODUCER + "</pdf:Producer>\n"
                + "   <xmp:CreateDate>" + date + "</xmp:CreateDate>\n"
                + "  </rdf:Description>\n"
                + " </rdf:RDF>\n"
                + "</x:xmpmeta>\n"
                + "<?xpacket end=\"w\"?>";
        PDMetadata meta = new PDMetadata(doc);
        meta.importXMPMetadata(xmp.getBytes(StandardCharsets.UTF_8));
        doc.getDocumentCatalog().setMetadata(meta);
    }

    int pages() {
        return doc.getNumberOfPages();
    }

    @Override
    public void close() throws IOException {
        doc.close();
    }
}
