package com.documentplatform.images;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Turns image files into one PDF, in the app's own process: TIFF (each page), JPEG and PNG, in the order given.
 *
 * <p>Each input is read up to the byte limit, its format told from its first bytes, its structure walked and its
 * pages' sizes checked against the limits before anything is decoded; then page by page decoded, written and dropped.
 * The PDF is built in the temporary folder and copied to the app's stream only when every page succeeded, so a refused
 * call leaves nothing in it; the temporary files are deleted whatever happens. Nothing is logged.
 *
 * <p>Thread-safe: one instance can serve concurrent calls.
 */
public final class ImagesToPdf {

    private static final byte[] TIFF_LE = {'I', 'I', 42, 0};
    private static final byte[] TIFF_BE = {'M', 'M', 0, 42};
    private static final byte[] BIGTIFF_LE = {'I', 'I', 43, 0};
    private static final byte[] BIGTIFF_BE = {'M', 'M', 0, 43};
    private static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A};

    private final ImageLimits limits;

    public ImagesToPdf(ImageLimits limits) {
        this.limits = Objects.requireNonNull(limits, "limits");
    }

    /**
     * The format of a file from its first bytes (at most 8 are read), for an upload that should be refused early.
     *
     * @throws ImageException {@code IMG_FORMAT_UNSUPPORTED} when it is not TIFF, JPEG or PNG
     */
    public static Format detect(InputStream in) throws IOException {
        try {
            return format(in.readNBytes(8));
        } catch (Refusal r) {
            throw new ImageException(r.code, -1, 0, r.what);
        }
    }

    /**
     * Converts the inputs, in order, into one PDF written to {@code out} (not closed).
     *
     * @throws ImageException with the input's position and page: {@code IMG_EMPTY}, {@code IMG_TOO_MANY_INPUTS},
     *                        {@code IMG_TOO_LARGE}, {@code IMG_FORMAT_UNSUPPORTED}, {@code IMG_DAMAGED},
     *                        {@code IMG_TOO_MANY_PAGES}, {@code IMG_PAGE_TOO_LARGE}, {@code IMG_INPUT_FAILED},
     *                        {@code IMG_INTERRUPTED} or {@code IMG_OUTPUT_FAILED}
     */
    public PdfResult convert(List<ImageInput> inputs, OutputStream out) {
        Objects.requireNonNull(out, "out");
        if (inputs == null || inputs.isEmpty()) throw new ImageException(ImageCode.IMG_EMPTY, -1, 0, null);
        if (inputs.size() > limits.maxInputs()) {
            throw new ImageException(ImageCode.IMG_TOO_MANY_INPUTS, -1, 0, "maxInputs");
        }
        Path folder = limits.tempFolder() != null ? limits.tempFolder()
                : Path.of(System.getProperty("java.io.tmpdir"));
        Path pdf = null;
        List<PdfResult.Input> done = new ArrayList<>();
        try (PdfBuilder builder = new PdfBuilder(folder, limits.pageSize(), limits.pdfA())) {
            for (int i = 0; i < inputs.size(); i++) {
                done.add(one(inputs.get(i), i, builder));
            }
            pdf = Files.createTempFile(folder, "platform-images-", ".pdf");
            builder.save(pdf);
            int pages = builder.pages();
            try {
                Files.copy(pdf, out);
            } catch (IOException e) {
                throw new ImageException(ImageCode.IMG_OUTPUT_FAILED, -1, 0, null);
            }
            return new PdfResult(pages, done, limits.pdfA());
        } catch (IOException e) {
            throw new ImageException(ImageCode.IMG_OUTPUT_FAILED, -1, 0, null);
        } finally {
            if (pdf != null) {
                try {
                    Files.deleteIfExists(pdf);
                } catch (IOException ignored) {
                    // the folder is the app's temporary folder; nothing in the file is readable without the inputs
                }
            }
        }
    }

    private PdfResult.Input one(ImageInput input, int i, PdfBuilder builder) throws IOException {
        interrupted(i, 0);
        byte[] b;
        try {
            b = input.read(limits.maxInputBytes());
        } catch (IOException | RuntimeException e) {
            throw new ImageException(ImageCode.IMG_INPUT_FAILED, i, 0, null);
        }
        if (b == null) throw new ImageException(ImageCode.IMG_TOO_LARGE, i, 0, "maxInputBytes");
        int room = limits.maxPages() - builder.pages();
        try {
            Format f = format(b);
            List<PdfResult.Pixels> sizes = new ArrayList<>();
            switch (f) {
                case TIFF -> {
                    List<Page> pages = TiffScan.pages(b, room, limits);
                    // TIFF readers warn about tags they do not know; only failures count as damage
                    try (Decode.Pages reader = new Decode.Pages(b, "tiff", false)) {
                        for (Page p : pages) {
                            interrupted(i, p.number());
                            BufferedImage img = reader.read(p.number());
                            if (img.getWidth() != p.width() || img.getHeight() != p.height()) {
                                throw Refusal.damaged(p.number());
                            }
                            builder.add(img, p);
                            sizes.add(new PdfResult.Pixels((int) p.width(), (int) p.height()));
                        }
                    }
                }
                case JPEG -> {
                    if (room < 1) throw new Refusal(ImageCode.IMG_TOO_MANY_PAGES, 1, null);
                    JpegScan.Jpeg j = JpegScan.scan(b, limits);
                    if (limits.pdfA() && j.components() == 4) throw Refusal.unsupported(1, "CMYK JPEG in PDF/A");
                    interrupted(i, 1);
                    Decode.checkJpeg(j.embedded());
                    builder.addJpeg(j);
                    sizes.add(new PdfResult.Pixels((int) j.page().width(), (int) j.page().height()));
                }
                case PNG -> {
                    if (room < 1) throw new Refusal(ImageCode.IMG_TOO_MANY_PAGES, 1, null);
                    Page p = PngScan.scan(b, limits);
                    interrupted(i, 1);
                    BufferedImage img;
                    try (Decode.Pages reader = new Decode.Pages(b, "png", true)) {
                        img = reader.read(1);
                    }
                    builder.add(img, p);
                    sizes.add(new PdfResult.Pixels((int) p.width(), (int) p.height()));
                }
            }
            return new PdfResult.Input(f, sizes);
        } catch (Refusal r) {
            throw new ImageException(r.code, i, r.page, r.what);
        }
    }

    private static void interrupted(int input, int page) {
        if (Thread.currentThread().isInterrupted()) {
            throw new ImageException(ImageCode.IMG_INTERRUPTED, input, page, null);
        }
    }

    static Format format(byte[] b) {
        if (starts(b, BIGTIFF_LE) || starts(b, BIGTIFF_BE)) throw Refusal.unsupported(0, "BigTIFF");
        if (starts(b, TIFF_LE) || starts(b, TIFF_BE)) return Format.TIFF;
        if (b.length >= 3 && (b[0] & 0xFF) == 0xFF && (b[1] & 0xFF) == 0xD8 && (b[2] & 0xFF) == 0xFF) return Format.JPEG;
        if (starts(b, PNG)) return Format.PNG;
        throw Refusal.unsupported(0, "not TIFF, JPEG or PNG");
    }

    private static boolean starts(byte[] b, byte[] prefix) {
        if (b.length < prefix.length) return false;
        for (int k = 0; k < prefix.length; k++) if (b[k] != prefix[k]) return false;
        return true;
    }
}
