package com.documentplatform.syslog.spring;

import com.documentplatform.notifications.secret.SecretResolver;
import com.documentplatform.outbound.Installation;
import com.documentplatform.syslog.Syslog;
import com.documentplatform.syslog.SyslogEventType;
import com.documentplatform.syslog.SyslogException;
import com.documentplatform.syslog.SyslogSettings;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;

import java.util.ArrayList;
import java.util.List;

/**
 * Syslog out from {@code platform.syslog.*} when {@code enabled=true}: the {@link Syslog} bean on the app's
 * {@link SyslogCatalogue} beans and platform-core's own event types, under the {@link Installation} of
 * platform-outbound-spring. Every problem is listed at start-up ({@code SYSLOG_SETTINGS_INVALID}). With monitoring:
 * one check per destination, and the check-change bridge when {@code send.check-changes=true}; with Micrometer: the
 * {@code platform.syslog.*} meters. The Syslog bean backs off for the app's own.
 */
@AutoConfiguration(afterName = "com.documentplatform.outbound.spring.OutboundAutoConfiguration")
@ConditionalOnProperty(prefix = SyslogProperties.PREFIX, name = "enabled", havingValue = "true")
@EnableConfigurationProperties(SyslogProperties.class)
public class SyslogAutoConfiguration {

    private static final System.Logger LOG = System.getLogger(SyslogAutoConfiguration.class.getName());

    @Bean(destroyMethod = "close")
    @ConditionalOnMissingBean
    Syslog syslog(SyslogProperties properties, ObjectProvider<Installation> installation,
                  ObjectProvider<SecretResolver> secrets, ObjectProvider<SyslogCatalogue> catalogues) {
        SyslogSettings settings = SyslogSettingsReader.read(properties, installation.getIfUnique(),
                secrets.getIfUnique());
        List<SyslogEventType> types = new ArrayList<>(PlatformEvents.ALL);
        catalogues.orderedStream().forEach(c -> types.addAll(c.types()));
        try {
            Syslog s = Syslog.start(settings, types);
            LOG.log(System.Logger.Level.INFO, "Syslog out: {0}", settings.destinations().stream()
                    .map(d -> d.name() + " (" + d.transport() + ")").toList());
            return s;
        } catch (SyslogException e) {
            throw new SyslogConfigException(List.of(e.platformCode().code() + " (" + e.what() + ")"));
        }
    }

    @Bean(destroyMethod = "close")
    @ConditionalOnProperty(prefix = SyslogProperties.PREFIX, name = "send.failures", havingValue = "true")
    FailureFeed syslogFailureFeed(Syslog syslog) {
        FailureFeed f = new FailureFeed(syslog);
        f.start();
        return f;
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = "com.documentplatform.monitoring.spring.MonitoringListener")
    @Import(DestinationChecksRegistrar.class)
    static class WithMonitoring {

        @Bean
        @ConditionalOnProperty(prefix = SyslogProperties.PREFIX, name = "send.check-changes", havingValue = "true")
        CheckChanges syslogCheckChanges(Syslog syslog) {
            return new CheckChanges(syslog);
        }
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = "io.micrometer.core.instrument.MeterRegistry")
    static class WithMeters {

        @Bean
        SyslogMeters syslogMeters(Syslog syslog) {
            return new SyslogMeters(syslog);
        }
    }
}
