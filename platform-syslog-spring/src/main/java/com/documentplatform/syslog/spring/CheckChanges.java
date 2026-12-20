package com.documentplatform.syslog.spring;

import com.documentplatform.monitoring.MonitoringEvent;
import com.documentplatform.monitoring.spring.MonitoringListener;
import com.documentplatform.syslog.Syslog;
import com.documentplatform.syslog.SyslogEventType;

/** Sends each change of a check's state: its name, group and code (never the cause text). */
final class CheckChanges implements MonitoringListener {

    private final Syslog syslog;

    CheckChanges(Syslog syslog) {
        this.syslog = syslog;
    }

    @Override
    public void changed(MonitoringEvent e) {
        SyslogEventType type = switch (e.kind()) {
            case BECAME_DOWN -> PlatformEvents.CHECK_DOWN;
            case BECAME_HAVING_PROBLEMS -> PlatformEvents.CHECK_HAVING_PROBLEMS;
            case RECOVERED -> PlatformEvents.CHECK_RECOVERED;
        };
        syslog.send(type.event().with("check", e.now().name()).with("group", e.now().group())
                .with("code", e.now().code().code()));
    }
}
