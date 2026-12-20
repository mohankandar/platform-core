package com.documentplatform.web;

/**
 * The codes of the shared web pieces. The texts are in {@code WebCode.codes.properties}.
 */
public enum WebCode implements com.documentplatform.errors.PlatformCode {
    /** A request body that is not a file is larger than {@code platform.web.max-request-body} (HTTP 413). */
    WEB_REQUEST_TOO_LARGE
}
