package com.documentplatform.syslog.spring;

import com.documentplatform.syslog.Param;
import com.documentplatform.syslog.Severity;
import com.documentplatform.syslog.SyslogEventType;

import java.util.List;

/** The event types platform-core sends on its own (each behind a {@code platform.syslog.send.*} setting). */
public final class PlatformEvents {

    public static final SyslogEventType CHECK_DOWN = SyslogEventType.of("CHECK_DOWN", Severity.ERROR,
            "A dependency check is down", Param.id("check"), Param.id("group"), Param.code("code"));
    public static final SyslogEventType CHECK_HAVING_PROBLEMS = SyslogEventType.of("CHECK_HAVING_PROBLEMS",
            Severity.WARNING, "A dependency check is having problems", Param.id("check"), Param.id("group"),
            Param.code("code"));
    public static final SyslogEventType CHECK_RECOVERED = SyslogEventType.of("CHECK_RECOVERED", Severity.NOTICE,
            "A dependency check is working again", Param.id("check"), Param.id("group"), Param.code("code"));
    public static final SyslogEventType PLATFORM_FAILURE = SyslogEventType.of("PLATFORM_FAILURE", Severity.WARNING,
            "A platform failure was recorded", Param.code("code"), Param.id("reference").optional());

    static final List<SyslogEventType> ALL = List.of(CHECK_DOWN, CHECK_HAVING_PROBLEMS, CHECK_RECOVERED,
            PLATFORM_FAILURE);

    private PlatformEvents() {
    }
}
