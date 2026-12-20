package com.documentplatform.images;

import java.util.List;

/**
 * What a conversion made: the page count and, per input in order, its format and the pixel size of each page. Never a
 * name, metadata or content.
 *
 * @param pages  pages in the PDF
 * @param inputs one entry per input, in the order given
 * @param pdfA   whether the PDF is PDF/A-2b
 */
public record PdfResult(int pages, List<Input> inputs, boolean pdfA) {

    public PdfResult {
        inputs = List.copyOf(inputs);
    }

    /** One input: its format and its pages' sizes, as stored (before any turn by its orientation). */
    public record Input(Format format, List<Pixels> pages) {
        public Input {
            pages = List.copyOf(pages);
        }
    }

    /** A page's size in pixels. */
    public record Pixels(int width, int height) {
    }
}
