package com.documentplatform.errors;

import org.junit.jupiter.api.Test;

import java.net.URI;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** The form of a configured URL that may be logged or shown in a start-up error. Made-up addresses only. */
class SafeUrlTest {

    @Test
    void schemeHostPortAndPathStay() {
        assertEquals("http://localhost:11434/v1", SafeText.url("http://localhost:11434/v1"));
        assertEquals("https://api.example/v2/items", SafeText.url(" HTTPS://api.example/v2/items "));
        assertEquals("https://[::1]:8443/x", SafeText.url("https://[::1]:8443/x"));
        assertEquals("https://api.example", SafeText.url("https://api.example"));
    }

    @Test
    void userQueryAndFragmentGo() {
        assertEquals("https://api.example/in", SafeText.url("https://made_up:pw-for-tests@api.example/in?key=abc#top"));
        assertEquals("https://flows.example/workflows/run", SafeText.url(
                "https://flows.example/workflows/run?api-version=1&sp=%2Ftriggers&sig=AbCdEf0123456789xyz"));
    }

    @Test
    void aPathSegmentThatLooksLikeASecretGoes() {
        // An incoming-webhook URL whose last segment is the secret itself.
        assertEquals("https://hooks.example/services/T0AB12CD3/B0EF45GH6/[removed]",
                SafeText.url("https://hooks.example/services/T0AB12CD3/B0EF45GH6/a1B2c3D4e5F6g7H8i9J0k1L2"));
        assertEquals("https://api.example/[removed]/status", SafeText.url("https://api.example/0123456789abcdefXY/status"));
        // Long words, ids of letters only, and short mixed parts stay.
        assertEquals("https://api.example/documentation-pages/v1/item42", SafeText.url(
                "https://api.example/documentation-pages/v1/item42"));
    }

    @Test
    void whatIsNotAnAbsoluteUrlIsNeverEchoed() {
        for (String v : new String[] {null, "", "   ", "not a url", "/relative/path", "mailto:someone@example.test",
                "http://exa mple/x", "https:///nohost"}) {
            assertEquals(SafeText.UNREADABLE_URL, SafeText.url(v), String.valueOf(v));
        }
        assertEquals(SafeText.UNREADABLE_URL, SafeText.url((URI) null));
        assertEquals("https://api.example/v1", SafeText.url(URI.create("https://api.example/v1?token=x")));
    }
}
