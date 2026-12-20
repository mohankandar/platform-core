package com.documentplatform.syslog.spring;

import com.documentplatform.syslog.SyslogEventType;

import java.util.List;

/** The app's event types, as a bean (several are joined; two types with one name stop the app). */
@FunctionalInterface
public interface SyslogCatalogue {
    List<SyslogEventType> types();
}
