package com.documentplatform.images;

import com.documentplatform.errors.PlatformCode;

/** The codes of images to PDF. Texts in {@code ImageCode.codes.properties}. */
public enum ImageCode implements PlatformCode {
    IMG_FORMAT_UNSUPPORTED,
    IMG_DAMAGED,
    IMG_TOO_LARGE,
    IMG_TOO_MANY_INPUTS,
    IMG_TOO_MANY_PAGES,
    IMG_PAGE_TOO_LARGE,
    IMG_EMPTY,
    IMG_INPUT_FAILED,
    IMG_INTERRUPTED,
    IMG_OUTPUT_FAILED,
    IMG_LIMITS_INVALID
}
