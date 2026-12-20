package com.documentplatform.images;

/** The image formats that become PDF pages, told from a file's first bytes (never its name or declared type). */
public enum Format {
    /** TIFF, one page per image file directory; baseline and the compressions the JDK reads. */
    TIFF,
    /** JPEG (JFIF or EXIF), baseline or progressive; embedded as it is. */
    JPEG,
    /** PNG, any colour type and bit depth; not animated. */
    PNG
}
