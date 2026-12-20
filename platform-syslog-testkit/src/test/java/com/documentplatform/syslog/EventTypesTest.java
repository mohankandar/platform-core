package com.documentplatform.syslog;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static com.documentplatform.syslog.Param.choice;
import static com.documentplatform.syslog.Param.code;
import static com.documentplatform.syslog.Param.count;
import static com.documentplatform.syslog.Param.id;
import static com.documentplatform.syslog.Param.time;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EventTypesTest {

    static final SyslogEventType SIGN_IN_REFUSED = SyslogEventType.of("SIGN_IN_REFUSED", Severity.WARNING,
            "A sign-in was refused", id("entity"), id("user"), code("code"), choice("method", "OIDC", "LOCAL"),
            count("attempts").optional(), time("at").optional());

    @Test
    void a_type_with_a_name_that_is_not_a_message_id_is_refused() {
        for (String bad : List.of("sign_in", "SIGN IN", "", "A".repeat(33), "1ST")) {
            SyslogException e = assertThrows(SyslogException.class,
                    () -> SyslogEventType.of(bad, Severity.NOTICE, "text"));
            assertEquals(SyslogCode.SYS_CATALOGUE_INVALID, e.platformCode());
        }
    }

    @Test
    void a_type_text_must_be_plain_ascii() {
        SyslogException e = assertThrows(SyslogException.class,
                () -> SyslogEventType.of("SIGNED_IN", Severity.NOTICE, "Sign-in r\u00e9ussi"));
        assertEquals(SyslogCode.SYS_CATALOGUE_INVALID, e.platformCode());
        assertThrows(SyslogException.class, () -> SyslogEventType.of("SIGNED_IN", Severity.NOTICE, "two\nlines"));
        assertThrows(SyslogException.class, () -> SyslogEventType.of("SIGNED_IN", Severity.NOTICE, ""));
    }

    @Test
    void two_params_with_one_name_are_refused() {
        assertThrows(SyslogException.class,
                () -> SyslogEventType.of("SIGNED_IN", Severity.NOTICE, "Signed in", id("user"), code("user")));
    }

    @Test
    void param_names_and_choices_must_be_safe_names() {
        assertThrows(SyslogException.class, () -> id("user name"));
        assertThrows(SyslogException.class, () -> id("user=x"));
        assertThrows(SyslogException.class, () -> choice("method", "a b"));
        assertThrows(SyslogException.class, () -> choice("method"));
    }

    @Test
    void a_complete_event_is_accepted() {
        SyslogEvent e = SIGN_IN_REFUSED.event().with("entity", "slot-0001").with("user", "5b2e7c1a-0f00-4f00-8000-000000000001")
                .with("code", "IDN_TEST_TOKEN_EXPIRED").with("method", "OIDC").with("attempts", 3)
                .with("at", Instant.parse("2026-12-20T21:14:03.120Z"));
        assertTrue(e.problem().isEmpty());
    }

    @Test
    void an_email_address_never_passes_as_an_id() {
        SyslogEvent e = complete().with("user", "pat.doe@example.com");
        assertEquals(SyslogEvent.Problem.of("user"), e.problem().orElseThrow());
    }

    @Test
    void every_wrong_value_is_refused_naming_the_param_only() {
        assertEquals("entity", complete().with("entity", "two words").problem().orElseThrow().param());
        assertEquals("code", complete().with("code", "not a code").problem().orElseThrow().param());
        assertEquals("method", complete().with("method", "SAML").problem().orElseThrow().param());
        assertEquals("attempts", complete().with("attempts", -1).problem().orElseThrow().param());
        assertEquals("attempts", complete().with("attempts", "3").problem().orElseThrow().param());
        assertEquals("at", complete().with("at", "2026-12-20").problem().orElseThrow().param());
        assertEquals("note", complete().with("note", "anything").problem().orElseThrow().param());
        assertEquals("user", SIGN_IN_REFUSED.event().with("entity", "e").with("code", "X_Y").with("method", "OIDC")
                .problem().orElseThrow().param());
    }

    @Test
    void a_refusal_never_carries_the_value() {
        SyslogEvent e = complete().with("user", "Pat Doe, 12 High Street");
        String shown = e.problem().orElseThrow().toString() + e;
        assertFalse(shown.contains("Pat"), shown);
        assertFalse(shown.contains("High"), shown);
    }

    static SyslogEvent complete() {
        return SIGN_IN_REFUSED.event().with("entity", "slot-0001").with("user", "u-1").with("code", "IDN_X")
                .with("method", "LOCAL");
    }
}
