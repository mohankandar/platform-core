package com.documentplatform.monitoring.spring;

import com.documentplatform.outbound.Outbound;
import io.micrometer.core.instrument.Tag;
import io.micrometer.core.instrument.config.MeterFilter;
import io.micrometer.registry.otlp.OtlpMetricsSender;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * The rules on exported meters (Spring Boot does the exporting: Prometheus scrape, OTLP push): the tag rules on every
 * meter ({@link PlatformMeterRules}), the installation's common tags, the OTLP push through platform-outbound when
 * {@code otlp.via-outbound=true}, and a notice when the prometheus endpoint is on the app's own port.
 */
@AutoConfiguration(beforeName = {
        "org.springframework.boot.micrometer.metrics.autoconfigure.MetricsAutoConfiguration",
        "org.springframework.boot.micrometer.metrics.autoconfigure.export.otlp.OtlpMetricsExportAutoConfiguration"},
        afterName = "com.documentplatform.outbound.spring.OutboundAutoConfiguration")
@ConditionalOnClass(name = "io.micrometer.core.instrument.MeterRegistry")
@EnableConfigurationProperties(MetricsProperties.class)
public class MetricsExportAutoConfiguration {

    private static final System.Logger LOG = System.getLogger(MetricsExportAutoConfiguration.class.getName());

    @Bean
    MeterFilter platformMeterRules(MetricsProperties p) {
        check(p);
        return new PlatformMeterRules(p.getDeniedTags(), p.getMaxTagValues());
    }

    @Bean
    MeterFilter platformCommonTags(MetricsProperties p) {
        List<Tag> tags = new ArrayList<>();
        p.getCommonTags().forEach((k, v) -> tags.add(Tag.of(k, v)));
        return MeterFilter.commonTags(tags);
    }

    @Bean
    SmartInitializingSingleton platformMetricsPortNotice(Environment env) {
        return () -> {
            if (onAppPort(env)) {
                LOG.log(System.Logger.Level.INFO, "code=" + MetricsCode.MON_METRICS_ON_APP_PORT.code()
                        + " cause=\"" + MetricsCode.MON_METRICS_ON_APP_PORT.cause() + "\"");
            }
        };
    }

    /** Whether the prometheus endpoint is exposed over the web on the app's own port. */
    static boolean onAppPort(Environment env) {
        // a comma list or a YAML list (include[0]) alike
        List<String> include = Binder.get(env).bind("management.endpoints.web.exposure.include",
                Bindable.listOf(String.class)).orElse(List.of());
        boolean exposed = include.stream().map(String::trim).anyMatch(e -> e.equals("prometheus") || e.equals("*"));
        if (!exposed) return false;
        String management = env.getProperty("management.server.port");
        return management == null || Objects.equals(management.trim(), env.getProperty("server.port", "8080").trim());
    }

    static void check(MetricsProperties p) {
        List<String> problems = new ArrayList<>();
        String pre = MetricsProperties.PREFIX + ".";
        if (p.getMaxTagValues() < 10 || p.getMaxTagValues() > 100_000) {
            problems.add(pre + "max-tag-values must be 10 to 100000");
        }
        PlatformMeterRules rules = new PlatformMeterRules(p.getDeniedTags(), 10);
        for (Map.Entry<String, String> t : p.getCommonTags().entrySet()) {
            if (rules.denied(t.getKey())) {
                problems.add(pre + "common-tags." + t.getKey() + " is a name for a person's tag, which is never exported");
            } else if (!PlatformMeterRules.NAME.matcher(t.getKey()).matches()
                    || t.getValue() == null || !PlatformMeterRules.NAME.matcher(t.getValue()).matches()) {
                problems.add(pre + "common-tags." + t.getKey() + " must be a plain name of letters, digits and . _ : -");
            }
        }
        if (!problems.isEmpty()) throw new MonitoringConfigException(problems);
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = {"io.micrometer.registry.otlp.OtlpMetricsSender",
            "com.documentplatform.outbound.Outbound"})
    @ConditionalOnProperty(prefix = MetricsProperties.PREFIX, name = "otlp.via-outbound", havingValue = "true")
    static class OtlpViaOutbound {

        @Bean
        @ConditionalOnMissingBean
        OtlpMetricsSender platformOtlpSender(ObjectProvider<Outbound> outbound) {
            Outbound o = outbound.getIfUnique();
            if (o == null) {
                throw new MonitoringConfigException(List.of(MetricsProperties.PREFIX + ".otlp.via-outbound needs "
                        + "platform-outbound-spring with platform.outbound.installation set (the Outbound bean)"));
            }
            return new OutboundOtlpSender(o);
        }
    }
}
