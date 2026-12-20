package com.documentplatform.images;

/** A refusal found inside one input; {@link ImagesToPdf} adds the input's position. No stack trace, no reader text. */
final class Refusal extends RuntimeException {

    final ImageCode code;
    final int page;
    final String what;

    Refusal(ImageCode code, int page, String what) {
        super(code.code(), null, false, false);
        this.code = code;
        this.page = page;
        this.what = what;
    }

    static Refusal damaged(int page) {
        return new Refusal(ImageCode.IMG_DAMAGED, page, null);
    }

    static Refusal unsupported(int page, String what) {
        return new Refusal(ImageCode.IMG_FORMAT_UNSUPPORTED, page, what);
    }
}
