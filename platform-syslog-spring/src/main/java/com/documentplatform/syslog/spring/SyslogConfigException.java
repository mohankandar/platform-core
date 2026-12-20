package com.documentplatform.syslog.spring;

import com.documentplatform.errors.HasPlatformCode;
import com.documentplatform.errors.PlatformCode;
import com.documentplatform.syslog.SyslogCode;

import java.util.List;

/** The syslog settings, or a bean they need, are not usable; every problem is listed, never a value. */
public final class SyslogConfigException extends RuntimeException implements HasPlatformCode {

    private final List<String> problems;

    public SyslogConfigException(List<String> problems) {
        super(SyslogCode.SYSLOG_SETTINGS_INVALID.code() + ": the syslog settings are not valid: "
                + String.join("; ", problems), null, false, true);
        this.problems = List.copyOf(problems);
    }

    public List<String> problems() {
        return problems;
    }

    @Override
    public PlatformCode platformCode() {
        return SyslogCode.SYSLOG_SETTINGS_INVALID;
    }
}
