package com.documentplatform.syslog;

import java.util.Locale;

/** RFC 5424's facilities, in numeric order (kern 0 to local7 23). */
public enum Facility {
    KERN, USER, MAIL, DAEMON, AUTH, SYSLOG, LPR, NEWS, UUCP, CRON, AUTHPRIV, FTP, NTP, AUDIT, ALERT, CLOCK,
    LOCAL0, LOCAL1, LOCAL2, LOCAL3, LOCAL4, LOCAL5, LOCAL6, LOCAL7;

    public int value() {
        return ordinal();
    }

    /** The facility by its usual lower-case name, for example {@code local0} or {@code authpriv}. */
    public static Facility named(String name) {
        try {
            return valueOf(name.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException | NullPointerException e) {
            throw new SyslogException(SyslogCode.SYSLOG_SETTINGS_INVALID, "facility");
        }
    }
}
