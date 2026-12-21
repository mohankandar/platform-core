package com.documentplatform.identity.signin;

import java.util.Objects;
import java.util.Optional;

/**
 * The result of a test sign-in: passed, or the first check that failed with its specific cause. Messages are neutral:
 * they name the check and the field, never a token, claim value or key.
 *
 * @param failure      the failed check, or null when it passed
 * @param message      for the IT Admin: what was checked, or what failed and what to look at
 * @param reason       for a fetch that was refused, the outbound rule's code (for example {@code OUT_TLS_FAILED} or
 *                     {@code HTTP_404}); for a SAML test that passed, its note ({@code UNSIGNED},
 *                     {@code SIGNED_BY_ITSELF}, {@code GROUPS_ATTRIBUTE_NOT_LISTED}); for an LDAP test that passed with no group,
 *                     {@code NO_GROUPS}; else null
 * @param tokenChecked whether a token was checked too (else only the discovery document and keys)
 */
public record TestReport(Code failure, String message, String reason, boolean tokenChecked) {

    /** Why a test sign-in failed. */
    public enum Code implements com.documentplatform.errors.PlatformCode {
        /** The issuer's discovery document could not be fetched (connection, outbound rule, or an HTTP error). */
        IDN_TEST_ISSUER_UNREACHABLE,
        /** The discovery document is not valid JSON, or its {@code issuer} is not exactly the connection's issuer. */
        IDN_TEST_DISCOVERY_MISMATCH,
        /** No {@code jwks_uri}, the key set could not be fetched, or it holds no usable signing key. */
        IDN_TEST_KEYS_MISSING,
        /** The pasted text is not a signed JWT (three parts, readable header and claims). */
        IDN_TEST_TOKEN_UNREADABLE,
        /** The token's signature does not verify with the issuer's keys (or its algorithm is not accepted). */
        IDN_TEST_TOKEN_SIGNATURE,
        /** The token's {@code iss} is not the connection's issuer. */
        IDN_TEST_TOKEN_ISSUER,
        /** The token's {@code aud} does not name the API audience the product expects. */
        IDN_TEST_AUDIENCE,
        /** The token has expired, is not valid yet, or has no expiry. */
        IDN_TEST_EXPIRED,
        /** The token has no groups claim (under the claim name the app reads). */
        IDN_TEST_GROUPS_CLAIM_MISSING,
        /** The SAML metadata could not be fetched (connection, outbound rule, an HTTP error, or an http address). */
        IDN_TEST_SAML_METADATA_UNREACHABLE,
        /** The SAML metadata is too large, not readable XML, has a document type, or lacks a part the test needs. */
        IDN_TEST_SAML_METADATA_INVALID,
        /** The SAML metadata names another entity ID than the connection's. */
        IDN_TEST_SAML_ENTITY_ID_MISMATCH,
        /** The SAML metadata's signature does not verify, covers less than the whole document, or is weak. */
        IDN_TEST_SAML_SIGNATURE_INVALID,
        /** None of the SAML metadata's signing certificates is within its dates. */
        IDN_TEST_SAML_CERTIFICATE_EXPIRED,
        /** The SAML single sign-on address is not https. */
        IDN_TEST_SAML_SSO_NOT_HTTPS,
        /** The directory server could not be reached (connection, outbound rule) or answered unexpectedly. */
        IDN_TEST_LDAP_UNREACHABLE,
        /** The directory connection has no TLS (plain ldap off this machine), or the server does not offer StartTLS. */
        IDN_TEST_LDAP_TLS_REQUIRED,
        /** The directory server's certificate is not trusted or not issued to the configured name. */
        IDN_TEST_LDAP_CERTIFICATE_REFUSED,
        /** The directory refused the service account's bind (or its password is empty). */
        IDN_TEST_LDAP_BIND_REFUSED,
        /** No user matches the user filter for the test user, or the base DN is not in the directory. */
        IDN_TEST_LDAP_USER_NOT_FOUND,
        /** More than one user matches the user filter for the test user. */
        IDN_TEST_LDAP_USER_NOT_UNIQUE,
        /** The user's groups could not be read. */
        IDN_TEST_LDAP_GROUPS_UNREADABLE,
        /** The directory server did not connect or answer in time. */
        IDN_TEST_LDAP_TIMEOUT
    }

    public TestReport {
        Objects.requireNonNull(message, "message");
    }

    static TestReport pass(String message, boolean tokenChecked) {
        return new TestReport(null, message, null, tokenChecked);
    }

    static TestReport fail(Code code, String message, String reason, boolean tokenChecked) {
        return new TestReport(Objects.requireNonNull(code, "code"), message, reason, tokenChecked);
    }

    public boolean passed() {
        return failure == null;
    }

    public Optional<Code> failureCode() {
        return Optional.ofNullable(failure);
    }
}
