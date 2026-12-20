package com.documentplatform.syslog.spring;

import com.documentplatform.monitoring.MonitoringEvent;
import com.documentplatform.monitoring.spring.MonitoringListener;
import com.documentplatform.syslog.Syslog;
import com.documentplatform.syslog.SyslogCode;
import com.documentplatform.syslog.SyslogEventType;

import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;

/** Sends each change of a check's state: its name, group and code (never the cause text). */
final class CheckChanges implements MonitoringListener {

    private static final System.Logger LOG = System.getLogger(CheckChanges.class.getName());

    private final Syslog syslog;
    private final AtomicBoolean warned = new AtomicBoolean();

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
        Optional<SyslogCode> refused = syslog.send(type.event().with("check", e.now().name()).with("group", e.now().group())
                .with("code", e.now().code().code()));
        if (refused.equals(Optional.of(SyslogCode.SYS_EVENT_INVALID)) && warned.compareAndSet(false, true)) {
            LOG.log(System.Logger.Level.WARNING, "code=SYS_EVENT_INVALID: a check's name or group is not an ID "
                    + "(letters, digits, . _ : -, at most 64); its changes are not sent to syslog");
        }
    }
}
