package com.documentplatform.syslog.spring;

import com.documentplatform.errors.FailureLog;
import com.documentplatform.errors.ReferenceId;
import com.documentplatform.integration.testkit.TestCertificates;
import com.documentplatform.monitoring.CheckResult;
import com.documentplatform.monitoring.CheckState;
import com.documentplatform.monitoring.DependencyCheck;
import com.documentplatform.monitoring.MonitoringCode;
import com.documentplatform.monitoring.MonitoringEvent;
import com.documentplatform.monitoring.spring.MonitoringListener;
import com.documentplatform.notifications.inmemory.InMemorySecretResolver;
import com.documentplatform.notifications.secret.SecretRef;
import com.documentplatform.notifications.secret.SecretResolver;
import com.documentplatform.outbound.spring.OutboundAutoConfiguration;
import com.documentplatform.syslog.Param;
import com.documentplatform.syslog.Severity;
import com.documentplatform.syslog.Syslog;
import com.documentplatform.syslog.SyslogEventType;
import com.documentplatform.syslog.testkit.MockCollector;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SyslogWiringTest {

    static final SyslogEventType EXPORTED = SyslogEventType.of("EXPORT_SENT", Severity.NOTICE, "An export was sent",
            Param.id("entity"), Param.count("documents"));
    static final Duration WAIT = Duration.ofSeconds(10);

    MockCollector collector;

    @TempDir
    Path dir;

    @BeforeEach
    void start() throws Exception {
        collector = MockCollector.tcp().start();
    }

    @AfterEach
    void stop() {
        collector.close();
    }

    ApplicationContextRunner runner(String... properties) {
        return new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(OutboundAutoConfiguration.class, SyslogAutoConfiguration.class))
                .withBean(SyslogCatalogue.class, () -> () -> List.of(EXPORTED))
                .withPropertyValues(properties);
    }

    String[] local(String... more) {
        List<String> all = new java.util.ArrayList<>(List.of("platform.outbound.installation=ON_PREMISES",
                "platform.outbound.allow-internal-addresses=true", "platform.syslog.enabled=true",
                "platform.syslog.app-name=docapp", "platform.syslog.destinations.local.host=127.0.0.1",
                "platform.syslog.destinations.local.port=" + collector.port(),
                "platform.syslog.destinations.local.transport=TCP",
                "platform.syslog.destinations.local.allow-plain=true",
                "platform.syslog.destinations.local.reconnect-min=20ms",
                "platform.syslog.destinations.local.reconnect-max=100ms"));
        all.addAll(List.of(more));
        return all.toArray(String[]::new);
    }

    static SyslogConfigException refusal(Throwable t) {
        while (t != null && !(t instanceof SyslogConfigException)) t = t.getCause();
        return assertInstanceOf(SyslogConfigException.class, t);
    }

    @Test
    void off_unless_enabled() {
        runner("platform.outbound.installation=ON_PREMISES").run(ctx -> {
            assertNull(ctx.getStartupFailure());
            assertTrue(ctx.getBeansOfType(Syslog.class).isEmpty());
            assertTrue(ctx.getBeansOfType(DependencyCheck.class).isEmpty());
        });
    }

    @Test
    void the_apps_events_reach_the_collector() {
        runner(local()).run(ctx -> {
            assertNull(ctx.getStartupFailure(), () -> String.valueOf(ctx.getStartupFailure()));
            Syslog s = ctx.getBean(Syslog.class);
            assertTrue(s.send(EXPORTED.event().with("entity", "slot-0001").with("documents", 12)).isEmpty());
            String m = collector.awaitMessages(1, WAIT).get(0);
            assertTrue(m.contains(" docapp ") && m.contains(" EXPORT_SENT ") && m.contains("documents=\"12\""), m);
        });
    }

    @Test
    void one_check_per_destination_required_only_when_set() {
        runner(local("platform.syslog.destinations.local.required=true")).run(ctx -> {
            assertNull(ctx.getStartupFailure(), () -> String.valueOf(ctx.getStartupFailure()));
            DependencyCheck c = ctx.getBean("syslogCheck.local", DependencyCheck.class);
            assertEquals("syslog:local", c.name());
            assertTrue(c.requiredAtStartup());
            assertNotNull(c.check());
        });
    }

    @Test
    void every_problem_is_listed_and_no_value_repeated() {
        runner("platform.outbound.installation=ON_PREMISES", "platform.syslog.enabled=true",
                "platform.syslog.facility=nowhere-facility",
                "platform.syslog.destinations.a.transport=TCP",
                "platform.syslog.destinations.b.host=collector.example", "platform.syslog.destinations.b.port=99999",
                "platform.syslog.destinations.c.host=collector.example", "platform.syslog.destinations.c.transport=SMOKE",
                "platform.syslog.destinations.d.host=collector.example",
                "platform.syslog.destinations.d.client-certificate.keystore=" + dir.resolve("none.p12"),
                "platform.syslog.destinations.d.client-certificate.password-secret=syslog/keystore")
                .withBean(SecretResolver.class, InMemorySecretResolver::new)
                .run(ctx -> {
                    SyslogConfigException e = refusal(ctx.getStartupFailure());
                    String all = String.join("\n", e.problems());
                    for (String expected : List.of("platform.syslog.app-name is missing",
                            "platform.syslog.facility is not",
                            "platform.syslog.destinations.a.host is missing",
                            "platform.syslog.destinations.a.transport TCP needs allow-plain=true",
                            "platform.syslog.destinations.b.port is not valid",
                            "platform.syslog.destinations.c.transport is not TLS, TCP or UDP",
                            "platform.syslog.destinations.d.client-certificate.keystore cannot be read")) {
                        assertTrue(all.contains(expected), expected + " in\n" + all);
                    }
                    assertFalse(all.contains("nowhere-facility") || all.contains("SMOKE") || all.contains("99999"), all);
                    assertTrue(e.getMessage().startsWith("SYSLOG_SETTINGS_INVALID: "), e.getMessage());
                });
    }

    @Test
    void the_installation_is_required_and_the_hosted_service_never_sends_plain() {
        new ApplicationContextRunner().withConfiguration(AutoConfigurations.of(SyslogAutoConfiguration.class))
                .withPropertyValues("platform.syslog.enabled=true", "platform.syslog.app-name=docapp",
                        "platform.syslog.destinations.a.host=collector.example")
                .run(ctx -> assertTrue(String.join("\n", refusal(ctx.getStartupFailure()).problems())
                        .contains("platform.outbound.installation is not set")));
        runner("platform.outbound.installation=HOSTED", "platform.syslog.enabled=true", "platform.syslog.app-name=docapp",
                "platform.syslog.destinations.a.host=collector.example", "platform.syslog.destinations.a.transport=UDP",
                "platform.syslog.destinations.a.allow-plain=true")
                .run(ctx -> assertTrue(String.join("\n", refusal(ctx.getStartupFailure()).problems())
                        .contains("platform.syslog.destinations.a.transport UDP is not allowed on the hosted service")));
    }

    @Test
    void the_client_certificate_comes_from_a_keystore_with_its_password_by_reference() throws Exception {
        TestCertificates.Credential cred = TestCertificates.credential(dir, "app", 0, 30);
        Path ks = TestCertificates.keystore(cred, dir.resolve("client.p12"), "client", "keystore-pass-1");
        InMemorySecretResolver secrets = new InMemorySecretResolver().put(SecretRef.of("syslog/keystore"),
                "keystore-pass-1");
        String[] tls = {"platform.outbound.installation=ON_PREMISES", "platform.outbound.allow-internal-addresses=true",
                "platform.syslog.enabled=true", "platform.syslog.app-name=docapp",
                "platform.syslog.destinations.siem.host=localhost", "platform.syslog.destinations.siem.port=6514",
                "platform.syslog.destinations.siem.client-certificate.keystore=" + ks,
                "platform.syslog.destinations.siem.client-certificate.password-secret=syslog/keystore"};
        runner(tls).withBean(SecretResolver.class, () -> secrets).run(ctx -> {
            assertNull(ctx.getStartupFailure(), () -> String.valueOf(ctx.getStartupFailure()));
            assertNotNull(ctx.getBean(Syslog.class).settings().get(0).clientCertificate());
        });
        InMemorySecretResolver wrong = new InMemorySecretResolver().put(SecretRef.of("syslog/keystore"), "nope");
        runner(tls).withBean(SecretResolver.class, () -> wrong).run(ctx -> {
            String all = String.join("\n", refusal(ctx.getStartupFailure()).problems());
            assertTrue(all.contains("keystore could not be opened with the password"), all);
            assertFalse(all.contains("nope"), all);
        });
        runner(tls).withBean(SecretResolver.class, InMemorySecretResolver::new).run(ctx -> assertTrue(
                String.join("\n", refusal(ctx.getStartupFailure()).problems()).contains("names no secret")));
        runner(tls).run(ctx -> assertTrue(String.join("\n", refusal(ctx.getStartupFailure()).problems())
                .contains("SecretResolver bean is missing")));
    }

    @Test
    void check_changes_are_sent_when_asked() {
        runner(local("platform.syslog.send.check-changes=true")).run(ctx -> {
            assertNull(ctx.getStartupFailure(), () -> String.valueOf(ctx.getStartupFailure()));
            MonitoringListener l = ctx.getBean(MonitoringListener.class);
            CheckResult down = new CheckResult("database", "platform", true, CheckState.DOWN,
                    MonitoringCode.MON_CHECK_FAILED, "cause text with db01.corp.example", "fix", Instant.now(),
                    Duration.ofMillis(3));
            l.changed(new MonitoringEvent(MonitoringEvent.Kind.BECAME_DOWN, null, down));
            String m = collector.awaitMessages(1, WAIT).get(0);
            assertTrue(m.contains(" CHECK_DOWN ") && m.contains("check=\"database\"")
                    && m.contains("code=\"MON_CHECK_FAILED\""), m);
            assertFalse(m.contains("db01"), m);
        });
        runner(local()).run(ctx -> assertTrue(ctx.getBeansOfType(MonitoringListener.class).isEmpty()));
    }

    @Test
    void failures_are_sent_with_code_and_reference_only_when_asked() {
        runner(local("platform.syslog.send.failures=true")).run(ctx -> {
            assertNull(ctx.getStartupFailure(), () -> String.valueOf(ctx.getStartupFailure()));
            String ref = ReferenceId.next();
            ReferenceId.setCurrent(ref);
            try {
                FailureLog.record(MonitoringCode.MON_CHECK_FAILED, Map.of("host", "db01.corp.example"));
            } finally {
                ReferenceId.setCurrent(null);
            }
            ctx.getBean(FailureFeed.class).sendNew();
            String m = collector.awaitMessages(1, WAIT).get(0);
            assertTrue(m.contains(" PLATFORM_FAILURE ") && m.contains("code=\"MON_CHECK_FAILED\"")
                    && m.contains("reference=\"" + ref + "\""), m);
            assertFalse(m.contains("db01"), m);
            ctx.getBean(FailureFeed.class).sendNew();
            Thread.sleep(200);
            assertEquals(1, collector.messages().size(), "each failure once");
        });
    }

    @Test
    void meters_per_destination() {
        runner(local()).run(ctx -> {
            MeterRegistry registry = new SimpleMeterRegistry();
            ctx.getBean(SyslogMeters.class).bindTo(registry);
            Syslog s = ctx.getBean(Syslog.class);
            s.send(EXPORTED.event().with("entity", "slot-0001").with("documents", 1));
            s.send(EXPORTED.event().with("entity", "pat@example.com").with("documents", 1));
            collector.awaitMessages(1, WAIT);
            Thread.sleep(100);
            assertEquals(1.0, registry.get(SyslogMeters.EVENTS).tags("destination", "local", "result", "sent")
                    .functionCounter().count());
            assertEquals(1.0, registry.get(SyslogMeters.EVENTS).tags("destination", "local", "result", "refused")
                    .functionCounter().count());
            assertEquals(1.0, registry.get(SyslogMeters.CONNECTED).tags("destination", "local").gauge().value());
            assertEquals(0.0, registry.get(SyslogMeters.BUFFERED).tags("destination", "local").gauge().value());
        });
    }

    @Test
    void the_failure_analyzer_is_registered() throws Exception {
        String factories = new String(getClass().getResourceAsStream("/META-INF/spring.factories").readAllBytes());
        assertTrue(factories.contains(SyslogFailureAnalyzer.class.getName()));
        SyslogConfigException e = new SyslogConfigException(List.of("platform.syslog.app-name is missing"));
        assertNotNull(new SyslogFailureAnalyzer().analyze(new IllegalStateException(e)));
    }
}
