package com.documentplatform.images;

import com.documentplatform.errors.HasPlatformCode;
import com.documentplatform.errors.PlatformCode;

/**
 * Why a conversion (or a limit) was refused: the code, which input (by position, never by name), which page, and
 * what was wrong (a limit's name or a format variant), never anything read from the file.
 */
public final class ImageException extends RuntimeException implements HasPlatformCode {

    private final ImageCode code;
    private final int input;
    private final int page;
    private final String what;

    ImageException(ImageCode code, int input, int page, String what) {
        super(message(code, input, page, what), null, false, false);
        this.code = code;
        this.input = input;
        this.page = page;
        this.what = what == null ? "" : what;
    }

    private static String message(ImageCode code, int input, int page, String what) {
        StringBuilder m = new StringBuilder(code.code());
        StringBuilder where = new StringBuilder();
        if (input >= 0) where.append("input ").append(input + 1);
        if (page > 0) where.append(where.isEmpty() ? "" : ", ").append("page ").append(page);
        if (what != null && !what.isEmpty()) where.append(where.isEmpty() ? "" : ", ").append(what);
        if (!where.isEmpty()) m.append(" (").append(where).append(')');
        return m.append(": ").append(code.cause()).toString();
    }

    @Override
    public PlatformCode platformCode() {
        return code;
    }

    /** The input's position in the list given, from 0; -1 when the refusal is not about one input. */
    public int input() {
        return input;
    }

    /** The page within the input, from 1; 0 when the refusal is about the file as a whole. */
    public int page() {
        return page;
    }

    /** The limit's name ({@code maxPages}) or the variant that is not supported; empty when there is none. */
    public String what() {
        return what;
    }
}
