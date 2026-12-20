# Images to PDF (design note, release 1.6.0)

Status: approved 20 Dec 2026 (questions 1 to 6 answered as recommended). Built: `platform-images` and its testkit.
Changes while building are marked **(built)**.

Scanned documents reach the apps as TIFF (often multi-page, black and white, CCITT Group 4), JPEG (phone photos,
colour scans) and PNG (screenshots, exported pages). The apps store, show, sign and export PDF. `platform-images`
turns one image file, or several in order, into one PDF, in the app's own process, with limits that a damaged or
hostile file cannot get around, and a code for every file it refuses.

It never logs or returns image content, file names, EXIF or other metadata: only page counts, sizes in pixels and
bytes, the format and a code.

## 1. Modules

| Module | What | Depends on |
|---|---|---|
| `platform-images` (new) | plain Java, no Spring, package `com.documentplatform.images`: format detection, limits, the conversion, `IMG_*` codes | `platform-errors`; Apache PDFBox 3.0.8 (already in the build for the model pack); the JDK's own `javax.imageio` readers (TIFF, JPEG, PNG) |
| `platform-images-testkit` (new) | `TestImages`: made-up images built at run time (multi-page bilevel G4 TIFF, LZW and Deflate TIFF, JPEG with each EXIF orientation, CMYK JPEG, PNG with alpha, 16-bit and palette PNG), and `Damaged`: the same files truncated, with a looping or out-of-range IFD offset, a header claiming 10^5 x 10^5 pixels, a zero-length strip; holds the module's tests | test scope only |

No Spring module (question 1): the limits are a value the app builds from its own settings. Both new modules go
into the root module list and the BOM.

## 2. Library and licence

- **Reading:** the JDK's `javax.imageio` (JDK 9+ has a TIFF reader: CCITT T.4 / T.6, LZW, PackBits, Deflate,
  "new-style" JPEG; plus JPEG and PNG). Nothing to add, GPL-free, patched with the JDK.
- **Writing:** Apache PDFBox 3.0.8, Apache-2.0, already a dependency of `platform-model-governance`, so one version
  in the root `pom.xml` and no new licence to clear.
  - JPEG goes in **as it is** (`JPEGFactory.createFromStream`: the original DCT data, no re-compression, no loss).
  - Bilevel pages go in as CCITT Group 4 (`CCITTFactory`), 1 bit per pixel; a 300 dpi Letter page stays about
    50 KB.
  - Everything else goes in losslessly with Flate (`LosslessFactory`); PNG alpha becomes a soft mask.
- **Not proposed:** TwelveMonkeys ImageIO (BSD-3) would add old-style JPEG-in-TIFF (compression 6) and better CMYK
  and YCbCr TIFF support. Without it those files are refused with `IMG_FORMAT_UNSUPPORTED` naming the compression
  (question 2).

## 3. API

```java
ImageLimits limits = ImageLimits.defaults().withMaxPages(300);   // section 4
ImagesToPdf images = new ImagesToPdf(limits);

PdfResult r = images.convert(List.of(ImageInput.of(path1), ImageInput.of(stream2)), out);
// r.pages(), r.inputs(): per input its Format, page count, pixel size of each page; never a name or metadata
```

- `convert` writes one PDF to the app's `OutputStream`. Several inputs become one PDF, in the order given.
- If any input is refused, the call throws `ImageException` (`HasPlatformCode`) and has written nothing the app
  should keep. It writes to a temporary file first (section 5) and copies to `out` only when every page succeeded,
  so a refused call never leaves half a PDF in `out`. The exception names the input's position (0-based) and, for
  a page, its number, never the file's name.
- `ImagesToPdf.detect(InputStream)` returns `Format` (TIFF, JPEG, PNG) from the first bytes, for an upload screen
  that wants to refuse early. The file's name and the declared content type are never trusted.
- `PageSize`: `FROM_RESOLUTION` (default: the size the image says, from TIFF X/YResolution, JFIF density or PNG
  pHYs; 200 dpi when missing or outside 50 to 1200 dpi) or `FIT` to a fixed page (`LETTER`, `A4`) with margins.
  The image is never upscaled. **(built)** A page from the resolution stays within the 3 to 14400 units PDF allows
  (PDF/A-2 6.1.13): a larger one is scaled down to fit, a smaller one gets a 3-unit page with the image centred.
- Orientation: the EXIF orientation of a JPEG and the TIFF `Orientation` tag are applied (a phone photo comes out
  upright). For a JPEG this is done with the page's transformation matrix, not by decoding, so the JPEG still goes
  in as it is.
- Metadata: none is carried over. No EXIF, GPS, XMP, ICC beyond what the colours need, author or software names.
  The PDF's own info has only the producer `platform-images` and the creation time.

## 4. Limits

Checked **before decoding** wherever the header can tell, so a file that claims to be huge is refused without
allocating its pixels.

| Limit | Default | Bounds | Refused with |
|---|---|---|---|
| bytes per input | 50 MiB | 1 MiB to 500 MiB | `IMG_TOO_LARGE` |
| inputs per call | 100 | 1 to 1000 | `IMG_TOO_MANY_INPUTS` |
| pages per call (all inputs) | 500 | 1 to 5000 | `IMG_TOO_MANY_PAGES` |
| pixels per page | 150 megapixels (A3 at 600 dpi colour is about 70) | 1 to 400 megapixels | `IMG_PAGE_TOO_LARGE` |
| width or height | 30,000 pixels | 1,000 to 65,535 | `IMG_PAGE_TOO_LARGE` |
| decoded bytes in memory for one page | width x height x bands x bytes per sample, at most 600 MiB | 16 MiB up | `IMG_PAGE_TOO_LARGE` |

- The bytes limit is counted while reading (a stream that is longer than it said is cut off and refused), not taken
  from the caller.
- TIFF pages are counted by walking the IFD chain with a set of offsets seen: a loop, an offset beyond the file or
  more IFDs than the page limit stops at once (`IMG_DAMAGED` or `IMG_TOO_MANY_PAGES`). The JDK reader is never asked
  for "all pages".
- **(built)** A tiled TIFF's tile size is checked like a page (side, pixels, decoded bytes; over a limit is
  `IMG_DAMAGED`): the decoder sizes its buffers from the tile. Samples of more than 16 bits and floating-point samples
  are refused by name. Decoded bytes count whole bytes per sample.
- A page is decoded, written and dropped before the next one is read: memory is one page at a time. **(built)** Peak
  memory is about twice the decoded page (an 8-bit copy, progressive JPEG buffers) plus the input itself; apps size
  the heap from `maxPageBytes` and `maxInputBytes`.
- Bounds are checked when `ImageLimits` is built (`IMG_LIMITS_INVALID` naming the limit).
- No time limit inside the library: with the pixel limits, the worst page decodes in seconds. An app that converts
  on a request thread can run `convert` on its own executor with a timeout; `convert` stops between pages when its
  thread is interrupted (`IMG_INTERRUPTED`).

## 5. Damaged files

- Every exception from a reader (`IIOException`, `IndexOutOfBounds`, `NegativeArraySize`, `IllegalArgument`,
  `ArrayIndexOutOfBounds` and other `RuntimeException`s) becomes `IMG_DAMAGED` with
  the input's position and the page number. `OutOfMemoryError` is not caught: the limits of section 4 are what keep a
  page's memory bounded. The reader's text is never passed on (it can hold offsets and names).
- A truncated JPEG, which the JDK reader would otherwise pad with grey, is refused: the end-of-image marker must be
  there, and the JPEG is parsed up to it before it is embedded.
- A PNG with a wrong CRC is refused (the JDK checks it); a PNG after `IEND` with more data is refused.
- Formats inside the formats that are not supported are refused by name, never guessed: `IMG_FORMAT_UNSUPPORTED`
  with "TIFF compression 6 (old-style JPEG)", "JPEG arithmetic coding", "JPEG lossless", "PNG APNG animation" and so on.
- The temporary PDF (PDFBox `MemoryUsageSetting.setupTempFileOnly`, in the folder the app names or `java.io.tmpdir`)
  is deleted when `convert` returns, whatever happened.

## 6. Colour

- Bilevel (1-bit, or TIFF photometric 0/1 with 1 bit): CCITT G4, `DeviceGray` with the right decode array for
  white-is-zero.
- Grey and RGB: as decoded, `DeviceGray` / `DeviceRGB`. **(built)** An embedded ICC profile is always dropped, with
  the other metadata; colours are `DeviceGray` / `DeviceRGB` (keeping valid profiles can follow if a customer needs it).
- CMYK JPEG (Adobe APP14): embedded as is with `DeviceCMYK`; Adobe stores the inks inverted, so the image gets the
  decode array `[1 0 1 0 1 0 1 0]` (tested by rendering the page).
- 16-bit samples: reduced to 8 bits (PDF can hold 16, but viewers differ; question 3).
- Palette PNG and TIFF: expanded to RGB, or kept indexed when there are 256 colours or fewer.

## 7. PDF/A

Question 4: whether the output should be PDF/A-2b. That needs an output intent (the JDK's built-in sRGB profile
`ICC_Profile.getInstance(CS_sRGB)`, no file to ship) and XMP metadata, and would keep embedded ICC profiles out
unless they are valid for PDF/A. It is little work with PDFBox; it matters if an app archives the result for
records keeping. Proposed: `PdfResult` always PDF 1.7, and `ImageLimits.withPdfA(true)` producing PDF/A-2b,
checked in the tests with veraPDF (dual GPL / MPL licence, test scope only; question 5).

## 8. Codes (`ImageCode`, `IMG_*`)

| Code | Kind | When |
|---|---|---|
| `IMG_FORMAT_UNSUPPORTED` | REFUSED | not TIFF / JPEG / PNG by its first bytes, or a variant named in section 5 |
| `IMG_DAMAGED` | REFUSED | the file cannot be read as what it says it is (input position, page) |
| `IMG_TOO_LARGE` | REFUSED | the input is longer than the bytes limit |
| `IMG_TOO_MANY_INPUTS` | REFUSED | more inputs than allowed |
| `IMG_TOO_MANY_PAGES` | REFUSED | more pages than allowed, across all inputs |
| `IMG_PAGE_TOO_LARGE` | REFUSED | a page's width, height, pixels or decoded size is over its limit |
| `IMG_EMPTY` | REFUSED | no inputs, or an input with no pages |
| `IMG_INPUT_FAILED` | FAILED | **(built)** the app's file or stream could not be read (nothing about the image itself) |
| `IMG_INTERRUPTED` | FAILED | the thread was interrupted; nothing written to `out` |
| `IMG_OUTPUT_FAILED` | FAILED | the temporary file or `out` could not be written (disk full, closed stream) |
| `IMG_LIMITS_INVALID` | REFUSED | a limit outside its bounds (names it) |

Texts in `ImageCode.codes.properties`, catalogue regenerated, names added to `code-names.txt`, as for every code.

## 9. Questions for the design chat

1. **No Spring module** for 1.6.0: the app builds `ImageLimits` from its own settings. Yes / no? (Proposed: yes, no
   Spring module; one can follow if two apps need the same `platform.images.*`.)
2. **JDK readers only, no TwelveMonkeys**: old-style JPEG-in-TIFF and some CMYK TIFFs are refused with a named code.
   Yes / no? (Proposed: yes; add TwelveMonkeys only when a customer's scanner produces such files.)
3. **16-bit samples reduced to 8 bits.** Yes / no? (Proposed: yes.)
4. **PDF/A-2b as an option**, off by default. Yes / no / always on?
5. **veraPDF in tests only** to check the PDF/A output (MPL-2.0 option of its dual licence, test scope, never
   shipped). Yes / no? (Proposed: yes if question 4 is yes; else not needed.)
6. **Default limits** of section 4 (50 MiB, 100 inputs, 500 pages, 150 megapixels a page). Yes / other numbers?
