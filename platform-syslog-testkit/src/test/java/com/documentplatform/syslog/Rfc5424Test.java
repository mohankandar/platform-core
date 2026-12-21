package com.documentplatform.syslog;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class Rfc5424Test {

    static final Rfc5424.Header HEADER = new Rfc5424.Header(Facility.LOCAL0, "app-host-01", "docapp", "4242",
            "platform@32473");
    static final Instant AT = Instant.parse("2026-12-20T21:14:03.120Z");

    @Test
    void a_message_is_written_exactly_as_rfc_5424_says() {
        String m = Rfc5424.format(HEADER, EventTypesTest.complete().with("attempts", 2), null, 1832, AT);
        assertEquals("<132>1 2026-12-20T21:14:03.120Z app-host-01 docapp 4242 SIGN_IN_REFUSED"
                + " [meta sequenceId=\"1832\"][platform@32473 entity=\"slot-0001\" user=\"u-1\" code=\"IDN_X\""
                + " method=\"LOCAL\" attempts=\"2\"] A sign-in was refused", m);
    }

    @Test
    void the_request_reference_is_added_when_there_is_one() {
        String m = Rfc5424.format(HEADER, EventTypesTest.complete(), "R-0A1B2C3D4E5F", 7, AT);
        assertEquals(true, m.contains(" method=\"LOCAL\" ref=\"R-0A1B2C3D4E5F\"]"), m);
    }

    @Test
    void an_event_without_params_has_only_the_meta_element() {
        SyslogEventType t = SyslogEventType.of("STARTED", Severity.INFORMATIONAL, "The app started");
        assertEquals("<134>1 2026-12-20T21:14:03.120Z app-host-01 docapp 4242 STARTED [meta sequenceId=\"1\"]"
                + " The app started", Rfc5424.format(HEADER, t.event(), null, 1, AT));
    }

    @Test
    void priority_is_facility_times_eight_plus_severity() {
        Rfc5424.Header auth = new Rfc5424.Header(Facility.AUTHPRIV, "h", "a", "1", "x@1");
        SyslogEventType t = SyslogEventType.of("E", Severity.EMERGENCY, "t");
        assertEquals("<80>1", Rfc5424.format(auth, t.event(), null, 1, AT).substring(0, 5));
        SyslogEventType d = SyslogEventType.of("E", Severity.DEBUG, "t");
        assertEquals("<87>1", Rfc5424.format(auth, d.event(), null, 1, AT).substring(0, 5));
    }

    @Test
    void times_are_written_in_utc_with_milliseconds() {
        SyslogEventType t = SyslogEventType.of("E", Severity.NOTICE, "t", Param.time("at"));
        String m = Rfc5424.format(HEADER, t.event().with("at", Instant.parse("2026-01-02T03:04:05Z")), null, 1, AT);
        assertEquals(true, m.contains("at=\"2026-01-02T03:04:05.000Z\""), m);
    }

    @Test
    void the_sequence_number_wraps_to_one_after_its_maximum() {
        assertEquals(2147483647, Rfc5424.sequenceId(2147483647L));
        assertEquals(1, Rfc5424.sequenceId(2147483648L));
        assertEquals(1, Rfc5424.sequenceId(1));
    }

    @Test
    void param_values_are_escaped_even_though_the_kinds_never_need_it() {
        assertEquals("a\\\"b\\\\c\\]d", Rfc5424.escape("a\"b\\c]d"));
    }

    @Test
    void a_message_longer_than_2048_octets_is_refused_never_cut() {
        Param[] many = new Param[40];
        for (int i = 0; i < many.length; i++) many[i] = Param.id("p" + i);
        SyslogEventType t = SyslogEventType.of("BIG", Severity.NOTICE, "t", many);
        SyslogEvent e = t.event();
        for (int i = 0; i < many.length; i++) e = e.with("p" + i, "x".repeat(64));
        SyslogEvent big = e;
        SyslogException ex = assertThrows(SyslogException.class, () -> Rfc5424.format(HEADER, big, null, 1, AT));
        assertEquals(SyslogCode.SYS_EVENT_TOO_LONG, ex.platformCode());
        assertEquals(true, Rfc5424.MAX_OCTETS == 2048);
        assertEquals(true, Rfc5424.format(HEADER, EventTypesTest.complete(), null, 1, AT)
                .getBytes(StandardCharsets.US_ASCII).length < 2048);
    }
}
