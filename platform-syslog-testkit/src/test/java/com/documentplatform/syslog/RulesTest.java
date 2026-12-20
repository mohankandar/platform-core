package com.documentplatform.syslog;

import com.documentplatform.outbound.Installation;
import com.documentplatform.syslog.testkit.MockCollector;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RulesTest {

    static final List<SyslogEventType> CATALOGUE = List.of(EventTypesTest.SIGN_IN_REFUSED);

    @Test
    void plain_tcp_and_udp_need_allow_plain() {
        for (Destination d : List.of(Destination.tcp("a", "127.0.0.1", 601), Destination.udp("a", "127.0.0.1", 514))) {
            SyslogException e = assertThrows(SyslogException.class,
                    () -> Syslog.start(SendingTest.settings(SendingTest.ON_PREMISES, d), CATALOGUE));
            assertEquals(SyslogCode.SYS_PLAIN_NOT_ALLOWED, e.platformCode());
        }
    }

    @Test
    void the_hosted_service_never_sends_plain() {
        Destination d = Destination.tcp("a", "collector.example", 601).withAllowPlain(true);
        SyslogException e = assertThrows(SyslogException.class,
                () -> Syslog.start(SendingTest.settings(Installation.hostedService(), d), CATALOGUE));
        assertEquals(SyslogCode.SYS_PLAIN_NOT_ALLOWED, e.platformCode());
    }

    @Test
    void cloud_metadata_addresses_are_always_refused() {
        try (Syslog s = Syslog.start(SendingTest.settings(SendingTest.ON_PREMISES,
                Destination.tls("a", "169.254.169.254", 6514)), CATALOGUE)) {
            assertEquals(SyslogCode.SYS_ADDRESS_REFUSED, Await.lastCode(s, "a", Duration.ofSeconds(5)));
        }
    }

    @Test
    void internal_addresses_are_refused_unless_the_installation_allows_them() throws Exception {
        try (MockCollector c = MockCollector.tcp().start();
             Syslog s = Syslog.start(SendingTest.settings(Installation.onPremises(),
                     Destination.tcp("a", "127.0.0.1", c.port()).withAllowPlain(true)), CATALOGUE)) {
            s.send(EventTypesTest.complete());
            assertEquals(SyslogCode.SYS_ADDRESS_REFUSED, Await.lastCode(s, "a", Duration.ofSeconds(5)));
            Thread.sleep(200);
            assertEquals(0, c.connections());
        }
    }

    @Test
    void settings_are_checked() {
        assertThrows(SyslogException.class, () -> SyslogSettings.of("doc app", SendingTest.ON_PREMISES, List.of()));
        assertThrows(SyslogException.class, () -> SyslogSettings.of("a".repeat(49), SendingTest.ON_PREMISES, List.of()));
        assertThrows(SyslogException.class, () -> SyslogSettings.of("docapp", SendingTest.ON_PREMISES, List.of())
                .withSdId("platform"));
        assertThrows(SyslogException.class, () -> SyslogSettings.of("docapp", SendingTest.ON_PREMISES, List.of())
                .withHostname("two words"));
        assertThrows(SyslogException.class, () -> Destination.tls("Bad Name", "h", 1));
        assertThrows(SyslogException.class, () -> Destination.tls("a", "h", 0));
        assertThrows(SyslogException.class, () -> Destination.tls("a", "h", 1).withBufferEvents(99));
        assertThrows(SyslogException.class, () -> Destination.tls("a", "h", 1).withFraming(Framing.LF));
        Destination d = Destination.tls("a", "h", 6514);
        assertThrows(SyslogException.class, () -> SyslogSettings.of("docapp", SendingTest.ON_PREMISES,
                List.of(d, d)));
        assertThrows(SyslogException.class, () -> SyslogSettings.of("docapp", SendingTest.ON_PREMISES,
                List.of(d, Destination.tls("b", "h", 1), Destination.tls("c", "h", 1), Destination.tls("e", "h", 1),
                        Destination.tls("f", "h", 1))));
        assertEquals("platform@32473", SyslogSettings.of("docapp", SendingTest.ON_PREMISES, List.of()).sdId());
        assertEquals(Facility.LOCAL0, SyslogSettings.of("docapp", SendingTest.ON_PREMISES, List.of()).facility());
    }

    @Test
    void two_types_with_one_name_in_a_catalogue_are_refused() {
        SyslogEventType again = SyslogEventType.of("SIGN_IN_REFUSED", Severity.NOTICE, "Another text");
        SyslogException e = assertThrows(SyslogException.class, () -> Syslog.start(
                SendingTest.settings(SendingTest.ON_PREMISES), List.of(EventTypesTest.SIGN_IN_REFUSED, again)));
        assertEquals(SyslogCode.SYS_CATALOGUE_INVALID, e.platformCode());
    }

    @Test
    void an_event_of_a_type_outside_the_catalogue_or_invalid_is_refused_and_counted() {
        try (Syslog s = Syslog.start(SendingTest.settings(SendingTest.ON_PREMISES,
                Destination.tls("a", "localhost", 6514)), CATALOGUE)) {
            SyslogEventType other = SyslogEventType.of("OTHER", Severity.NOTICE, "Other");
            assertEquals(Optional.of(SyslogCode.SYS_EVENT_INVALID), s.send(other.event()));
            assertEquals(Optional.of(SyslogCode.SYS_EVENT_INVALID),
                    s.send(EventTypesTest.complete().with("user", "a@b.example")));
            assertEquals(2, Await.status(s, "a").refused());
            assertEquals(0, Await.status(s, "a").buffered());
        }
    }

    @Test
    void an_app_cannot_send_a_drop_notice_of_its_own() {
        try (Syslog s = Syslog.start(SendingTest.settings(SendingTest.ON_PREMISES,
                Destination.tls("a", "localhost", 6514)), CATALOGUE)) {
            SyslogEvent fake = Syslog.DROPPED.event().with("count", 1).with("firstSequence", 1)
                    .with("lastSequence", 1);
            assertEquals(Optional.of(SyslogCode.SYS_EVENT_INVALID), s.send(fake));
            assertEquals(0, Await.status(s, "a").buffered());
        }
    }

    @Test
    void an_event_too_long_is_refused_for_every_destination_alike() {
        Param[] many = new Param[30];
        for (int i = 0; i < many.length; i++) many[i] = Param.id("p" + i);
        SyslogEventType big = SyslogEventType.of("BIG", Severity.NOTICE, "t", many);
        SyslogEvent e = big.event();
        for (int i = 0; i < many.length; i++) e = e.with("p" + i, "x".repeat(60));
        try (Syslog s = Syslog.start(SendingTest.settings(SendingTest.ON_PREMISES,
                Destination.tls("a", "localhost", 6514), Destination.tls("b", "localhost", 6515)), List.of(big))) {
            assertEquals(Optional.of(SyslogCode.SYS_EVENT_TOO_LONG), s.send(e));
            for (String d : List.of("a", "b")) {
                assertEquals(0, Await.status(s, d).buffered(), d);
                assertEquals(1, Await.status(s, d).refused(), d);
            }
        }
    }

    @Test
    void host_names_get_sni_and_address_literals_do_not() {
        assertEquals(Optional.of("siem01"), Link.sniName("siem01"));
        assertEquals(Optional.of("collector2.corp.example"), Link.sniName("collector2.corp.example"));
        assertEquals(Optional.of("localhost"), Link.sniName("localhost"));
        assertEquals(Optional.empty(), Link.sniName("10.0.0.5"));
        assertEquals(Optional.empty(), Link.sniName("::1"));
        assertEquals(Optional.empty(), Link.sniName("fd00:ec2::254"));
    }

    @Test
    void the_platform_dropped_notice_type_is_always_known() {
        assertTrue(Syslog.DROPPED.name().equals("SYS_EVENTS_DROPPED"));
        assertFalse(CATALOGUE.contains(Syslog.DROPPED));
    }
}
