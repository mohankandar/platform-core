package com.documentplatform.syslog;

import com.documentplatform.errors.HasPlatformCode;
import com.documentplatform.errors.PlatformCode;

/**
 * A refusal of a declaration or a setting, with its code and the name of what was wrong (a param, a setting);
 * never a value.
 */
public final class SyslogException extends RuntimeException implements HasPlatformCode {

    private final SyslogCode code;
    private final String what;

    public SyslogException(SyslogCode code, String what) {
        super(code.code() + " (" + what + "): " + code.cause());
        this.code = code;
        this.what = what;
    }

    @Override
    public PlatformCode platformCode() {
        return code;
    }

    /** The name of the param, type or setting that was wrong. */
    public String what() {
        return what;
    }
}
