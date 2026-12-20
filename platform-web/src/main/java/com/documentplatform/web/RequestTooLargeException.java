package com.documentplatform.web;

import com.documentplatform.errors.HasPlatformCode;
import com.documentplatform.errors.PlatformCode;

import java.io.IOException;

/**
 * A request body (not a file) is larger than the limit: {@link WebCode#WEB_REQUEST_TOO_LARGE}, answered with HTTP 413.
 * Raised before the body is read when its announced length is over the limit, or while it is read once more than the
 * limit has come in. An app's error handler finds the code with {@link HasPlatformCode#codeOf(Throwable)}, also when
 * the framework wrapped this exception.
 */
public final class RequestTooLargeException extends IOException implements HasPlatformCode {

    private final long limit;

    public RequestTooLargeException(long limit) {
        super(WebCode.WEB_REQUEST_TOO_LARGE.name() + ": the request body is larger than the limit of " + limit + " bytes");
        this.limit = limit;
    }

    /** The limit in bytes. */
    public long limit() {
        return limit;
    }

    @Override
    public PlatformCode platformCode() {
        return WebCode.WEB_REQUEST_TOO_LARGE;
    }
}
