package com.documentplatform.syslog;

import com.documentplatform.errors.PlatformCode;

/** The codes of syslog out. Texts in {@code SyslogCode.codes.properties}. */
public enum SyslogCode implements PlatformCode {
    SYS_EVENT_INVALID,
    SYS_EVENT_TOO_LONG,
    SYS_CATALOGUE_INVALID,
    SYS_COLLECTOR_UNREACHABLE,
    SYS_ADDRESS_REFUSED,
    SYS_PLAIN_NOT_ALLOWED,
    SYS_TLS_REFUSED,
    SYS_WRITE_FAILED,
    SYS_BUFFER_FILLING,
    SYS_EVENTS_DROPPED,
    SYS_STOPPED,
    SYSLOG_SETTINGS_INVALID
}
