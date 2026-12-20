package com.documentplatform.syslog;

/** RFC 5424's eight severities, with their numeric values. */
public enum Severity {
    EMERGENCY, ALERT, CRITICAL, ERROR, WARNING, NOTICE, INFORMATIONAL, DEBUG;

    /** The value in the message's priority (0 emergency to 7 debug). */
    public int value() {
        return ordinal();
    }
}
