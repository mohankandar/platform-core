package com.documentplatform.syslog.spring;

import com.documentplatform.monitoring.DependencyCheck;
import com.documentplatform.monitoring.Verdict;
import com.documentplatform.syslog.Syslog;
import com.documentplatform.syslog.monitoring.SyslogChecks;
import org.springframework.beans.factory.BeanFactory;

/** The monitoring check of one destination, as a bean of its own (the monitoring module runs every check bean). */
final class DestinationCheck implements DependencyCheck {

    private final String destination;
    private final boolean required;
    private final BeanFactory beans;

    DestinationCheck(String destination, boolean required, BeanFactory beans) {
        this.destination = destination;
        this.required = required;
        this.beans = beans;
    }

    @Override
    public String name() {
        return "syslog:" + destination;
    }

    @Override
    public boolean requiredAtStartup() {
        return required;
    }

    @Override
    public Verdict check() throws Exception {
        for (DependencyCheck c : SyslogChecks.of(beans.getBean(Syslog.class))) {
            if (c.name().equals(name())) return c.check();
        }
        throw new IllegalStateException("no syslog destination " + destination);
    }
}
