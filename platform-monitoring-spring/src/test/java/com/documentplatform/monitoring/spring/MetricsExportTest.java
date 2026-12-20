package com.documentplatform.monitoring.spring;

import com.documentplatform.outbound.Installation;
import com.documentplatform.outbound.Outbound;
import com.sun.net.httpserver.HttpServer;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.config.MeterFilter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.micrometer.prometheusmetrics.PrometheusMeterRegistry;
import io.micrometer.registry.otlp.OtlpConfig;
import io.micrometer.registry.otlp.OtlpMeterRegistry;
import io.micrometer.registry.otlp.OtlpMetricsSender;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.mock.env.MockEnvironment;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MetricsExportTest {

    static MeterRegistry withRules(PlatformMeterRules rules) {
        MeterRegistry r = new SimpleMeterRegistry();
        r.config().meterFilter(rules);
        return r;
    }

    @Test
    void tags_that_name_people_are_removed_from_every_meter() {
        MeterRegistry r = withRules(new PlatformMeterRules(List.of("customer.name"), 500));
        Counter.builder("app.exports").tag("user", "pat.doe").tag("email", "pat@example.com")
                .tag("customer.name", "Doe").tag("outcome", "SENT").register(r).increment();
        var c = r.get("app.exports").counter();
        assertNull(c.getId().getTag("user"));
        assertNull(c.getId().getTag("email"));
        assertNull(c.getId().getTag("customer.name"));
        assertEquals("SENT", c.getId().getTag("outcome"));
    }

    @Test
    void the_usual_spellings_of_people_tags_are_removed_too() {
        MeterRegistry r = withRules(new PlatformMeterRules(List.of("customer.name"), 500));
        Counter.builder("app.logins").tag("user_id", "u-17").tag("userId", "u-17").tag("E-Mail", "pat@example.com")
                .tag("email.address", "pat@example.com").tag("customer_name", "Doe").tag("result", "ok")
                .register(r).increment();
        var id = r.get("app.logins").counter().getId();
        assertEquals(List.of("result"), id.getTags().stream().map(io.micrometer.core.instrument.Tag::getKey).toList());
    }

    @Test
    void a_series_refused_at_one_tag_takes_no_room_in_another() {
        MeterRegistry r = withRules(new PlatformMeterRules(List.of(), 10));
        for (int i = 0; i < 10; i++) {
            Counter.builder("platform.integration.attempts").tag("target", "i" + i).tag("outcome", "SENT")
                    .register(r);
        }
        // the target tag (sorted after outcome) is full: these series are refused, and their outcome values must not be counted
        for (int i = 0; i < 20; i++) {
            Counter.builder("platform.integration.attempts").tag("target", "new" + i).tag("outcome", "o" + i)
                    .register(r);
        }
        Counter.builder("platform.integration.attempts").tag("target", "i1").tag("outcome", "BUSY").register(r);
        assertEquals(1, r.find("platform.integration.attempts").tag("outcome", "BUSY").counters().size(),
                "the outcome tag still has room");
    }

    @Test
    void a_platform_tag_value_that_is_not_a_name_is_exported_as_invalid() {
        MeterRegistry r = withRules(new PlatformMeterRules(List.of(), 500));
        Counter.builder("platform.integration.attempts").tag("integration", "Pat Doe's export")
                .tag("outcome", "SENT").register(r).increment();
        assertEquals("invalid", r.get("platform.integration.attempts").counter().getId().getTag("integration"));
        Counter.builder("app.things").tag("kind", "two words").register(r);
        assertEquals("two words", r.get("app.things").counter().getId().getTag("kind"), "the app's own values stay");
    }

    @Test
    void a_platform_tag_takes_a_limited_number_of_values() {
        MeterRegistry r = withRules(new PlatformMeterRules(List.of(), 10));
        for (int i = 0; i < 15; i++) {
            Counter.builder("platform.integration.attempts").tag("integration", "i" + i).register(r).increment();
        }
        assertEquals(10, r.find("platform.integration.attempts").counters().size());
        Counter.builder("platform.integration.attempts").tag("integration", "i3").register(r).increment();
        assertEquals(2.0, r.get("platform.integration.attempts").tag("integration", "i3").counter().count(),
                "a known value still counts");
    }

    ApplicationContextRunner runner(String... properties) {
        return new ApplicationContextRunner().withConfiguration(AutoConfigurations.of(
                        MetricsExportAutoConfiguration.class,
                        org.springframework.boot.micrometer.metrics.autoconfigure.MetricsAutoConfiguration.class,
                        org.springframework.boot.micrometer.metrics.autoconfigure.export.prometheus
                                .PrometheusMetricsExportAutoConfiguration.class))
                .withPropertyValues(properties);
    }

    @Test
    void the_prometheus_scrape_shows_platform_meters_with_the_common_tags_and_no_names_of_people() {
        runner("platform.monitoring.metrics.common-tags.installation=plant-7").run(ctx -> {
            assertNull(ctx.getStartupFailure(), () -> String.valueOf(ctx.getStartupFailure()));
            PrometheusMeterRegistry r = ctx.getBean(PrometheusMeterRegistry.class);
            Counter.builder(MonitoringMetrics.ATTEMPTS).tag("integration", "12").tag("outcome", "SENT")
                    .tag("user", "pat.doe").register(r).increment();
            String scrape = r.scrape();
            assertTrue(scrape.contains("platform_integration_attempts_total{installation=\"plant-7\",integration=\"12\","
                    + "outcome=\"SENT\"} 1.0"), scrape);
            assertFalse(scrape.contains("pat.doe"), scrape);
        });
    }

    @Test
    void wrong_settings_are_listed() {
        runner("platform.monitoring.metrics.common-tags.installation=plant 7",
                "platform.monitoring.metrics.max-tag-values=1").run(ctx -> {
            Throwable t = ctx.getStartupFailure();
            while (t != null && !(t instanceof MonitoringConfigException)) t = t.getCause();
            MonitoringConfigException e = assertInstanceOf(MonitoringConfigException.class, t);
            assertTrue(e.getMessage().contains("common-tags.installation must be a plain name"), e.getMessage());
            assertTrue(e.getMessage().contains("max-tag-values must be 10 to 100000"), e.getMessage());
            assertFalse(e.getMessage().contains("plant 7"), e.getMessage());
        });
    }

    @Test
    void a_common_tag_named_for_a_person_is_refused() {
        runner("platform.monitoring.metrics.common-tags.user_name=ops").run(ctx -> {
            Throwable t = ctx.getStartupFailure();
            while (t != null && !(t instanceof MonitoringConfigException)) t = t.getCause();
            MonitoringConfigException e = assertInstanceOf(MonitoringConfigException.class, t);
            assertTrue(e.getMessage().contains("common-tags.user_name is a name for a person's tag"), e.getMessage());
        });
    }

    @Test
    void the_otlp_push_goes_through_outbound_when_asked() throws Exception {
        List<String> got = new CopyOnWriteArrayList<>();
        HttpServer collector = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        collector.createContext("/v1/metrics", x -> {
            byte[] body = x.getRequestBody().readAllBytes();
            got.add(x.getRequestMethod() + " " + x.getRequestHeaders().getFirst("Content-Type") + " " + body.length);
            x.sendResponseHeaders(200, -1);
            x.close();
        });
        collector.start();
        String url = "http://127.0.0.1:" + collector.getAddress().getPort() + "/v1/metrics";
        try (Outbound outbound = new Outbound(Installation.onPremises().withInternalAddresses(true))) {
            new ApplicationContextRunner().withConfiguration(AutoConfigurations.of(MetricsExportAutoConfiguration.class))
                    .withBean(Outbound.class, () -> outbound)
                    .withPropertyValues("platform.monitoring.metrics.otlp.via-outbound=true").run(ctx -> {
                        assertNull(ctx.getStartupFailure(), () -> String.valueOf(ctx.getStartupFailure()));
                        OtlpMetricsSender sender = ctx.getBean(OtlpMetricsSender.class);
                        OtlpConfig config = Map.of("otlp.url", url, "otlp.step", "1h")::get;
                        OtlpMeterRegistry r = OtlpMeterRegistry.builder(config).metricsSender(sender).build();
                        Counter.builder("platform.integration.attempts").tag("outcome", "SENT").register(r).increment();
                        r.close();
                    });
            assertEquals(1, got.size(), got.toString());
            assertTrue(got.get(0).startsWith("POST application/x-protobuf "), got.get(0));
        } finally {
            collector.stop(0);
        }
        new ApplicationContextRunner().withConfiguration(AutoConfigurations.of(MetricsExportAutoConfiguration.class))
                .withPropertyValues("platform.monitoring.metrics.otlp.via-outbound=true")
                .run(ctx -> assertTrue(String.valueOf(ctx.getStartupFailure()).contains("needs platform-outbound-spring")));
        new ApplicationContextRunner().withConfiguration(AutoConfigurations.of(MetricsExportAutoConfiguration.class))
                .run(ctx -> assertTrue(ctx.getBeansOfType(OtlpMetricsSender.class).isEmpty()));
    }

    @Test
    void the_prometheus_endpoint_on_the_apps_own_port_is_noticed() {
        assertTrue(MetricsExportAutoConfiguration.onAppPort(new MockEnvironment()
                .withProperty("management.endpoints.web.exposure.include", "health,prometheus")));
        assertTrue(MetricsExportAutoConfiguration.onAppPort(new MockEnvironment()
                .withProperty("management.endpoints.web.exposure.include", "*").withProperty("server.port", "8443")
                .withProperty("management.server.port", "8443")));
        assertFalse(MetricsExportAutoConfiguration.onAppPort(new MockEnvironment()
                .withProperty("management.endpoints.web.exposure.include", "prometheus")
                .withProperty("management.server.port", "9090")));
        assertFalse(MetricsExportAutoConfiguration.onAppPort(new MockEnvironment()
                .withProperty("management.endpoints.web.exposure.include", "health")));
        assertTrue(MetricsExportAutoConfiguration.onAppPort(new MockEnvironment()
                .withProperty("management.endpoints.web.exposure.include[0]", "health")
                .withProperty("management.endpoints.web.exposure.include[1]", "prometheus")), "a YAML list too");
    }

    @Test
    void meter_rules_are_beans_boot_applies() {
        new ApplicationContextRunner().withConfiguration(AutoConfigurations.of(MetricsExportAutoConfiguration.class))
                .run(ctx -> assertEquals(2, ctx.getBeansOfType(MeterFilter.class).size()));
    }
}
