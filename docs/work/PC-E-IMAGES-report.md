# PC-E-IMAGES report · images to PDF

Built from the approved design note `docs/design/images.md` (release 1.6.0), in pull request #124 into `next`:
head `1b048c6`, merge commit `7d0bd33`. Session D looked at it. It passed after the fixes below, and `verify` was
green.

## Done

New modules `platform-images` and `platform-images-testkit`. There is no Spring module, by the design chat's answer
to question 1.

- `ImagesToPdf(ImageLimits).convert(List<ImageInput>, OutputStream)` turns TIFF (every page), JPEG and PNG into one
  PDF, in the order given. `detect(InputStream)` reads the first bytes only.
- Only the JDK's own `javax.imageio` readers are used, never a plug-in, and no cache file is made. PDFBox 3.0.8
  writes the PDF.
- Each file's structure is walked before anything is decoded:
  - TIFF: the page chain, with a loop guard and every offset in the file; strips and tiles inside the file and not
    empty;
  - JPEG: the markers, up to the end-of-image marker;
  - PNG: the chunks, with every CRC checked and nothing after IEND.
- Sizes are checked from the headers: bytes, inputs, pages, width or height, pixels, decoded bytes.
- JPEG is embedded as it is, without its APPn and comment segments. An Adobe CMYK JPEG gets its inverted inks.
  Bilevel pages go in as CCITT G4. Everything else is Flate, with alpha as a soft mask and 16-bit as 8-bit.
- Orientation is applied through the page matrix.
- Page size comes from the resolution (200 dpi when it is missing or outside 50 to 1200), or Letter, A4 or a custom
  fit, never enlarged.
- No metadata is carried over. The info holds only the producer and the creation time.
- `withPdfA(true)` makes PDF/A-2b.
- The PDF is built in `tempFolder` and copied out only when every page has succeeded. The temporary files are always
  deleted.
- `IMG_*` codes carry the input's position and page, never the reader's text.

## Changes from the design note (marked "(built)" in it)

- New code `IMG_INPUT_FAILED`: the app's own file or stream could not be read.
- Embedded ICC profiles are always dropped.
- `ImageInput.of(stream)` takes no size argument.

## Fixes from D's look

- The page box is kept within 3 to 14400 units: scaled down on the longer side, grown on either side, with the image
  centred.
- TIFF tile sizes are read and checked against the same limits as a page, before the reader sees them.
- Decoded bytes are counted as `(bits + 7) / 8` per sample. More than 16 bits and floating-point samples are refused
  by name.
- A runtime failure in PDFBox maps to `IMG_DAMAGED`, or to `IMG_OUTPUT_FAILED` while saving.
- The document is closed before the copy out.
- The javadoc says a failed copy can leave part of the PDF in the app's stream.
- The design note says how much memory to plan for.

## Proofs

- 58 tests in `platform-images-testkit`, made-up images only, built at run time. The tests came first, in
  `c676465`, before the code.
  - `ConvertTest` 29: every JDK TIFF compression; the JPEG bytes identical; CMYK; alpha, 16-bit, palette and
    bilevel; the 8 orientations; page sizes; detection.
  - `LimitsTest` 11: each limit; huge claimed sizes refused in under 10 s; interrupted; output failure; nothing
    written to `out` and no temporary file left after a refusal.
  - `DamagedTest` 15: truncated files; page-chain loops and offsets; empty strips; tiles; deep samples; old-style,
    arithmetic and lossless JPEG; bad CRC; APNG.
  - `MetadataAndPdfATest` 3: planted text never reaches the PDF; veraPDF 1.30.4 (test scope only) passes PDF/A-2b,
    an alpha PNG and a large page at low resolution included.
- Without the tile check, a one-tile page declaring a 20000 × 20000 tile was accepted, which shows the check is
  needed.
- The catalogue, public-API record, stable API and names, dependencies and the product-name guard are green.
