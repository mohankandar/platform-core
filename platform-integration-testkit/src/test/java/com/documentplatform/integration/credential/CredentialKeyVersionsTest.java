package com.documentplatform.integration.credential;

import com.documentplatform.crypto.CustomerId;
import com.documentplatform.crypto.KeyScope;
import com.documentplatform.crypto.envelope.ValueCipher;
import com.documentplatform.crypto.testkit.InMemoryKeyService;
import com.documentplatform.crypto.versions.KeyVersionsInUse;
import com.documentplatform.outbound.CertificateInfo;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** Uploaded client certificates say which versions of the customer's key their sealed private keys still use. */
class CredentialKeyVersionsTest {

    static final CustomerId CUSTOMER = CustomerId.fromTenantId("TEN-TEST-1");
    static final KeyScope CK = KeyScope.customer(CUSTOMER);
    static final UUID ENTITY = UUID.fromString("00000000-0000-0000-0000-0000000000a1");
    static final Instant AT = Instant.parse("2026-12-20T10:00:00Z");
    static final CertificateInfo INFO = new CertificateInfo("CN=client", "CN=ca", "01", "ab".repeat(32), AT,
            AT.plusSeconds(86_400));

    private final InMemoryKeyService keys = new InMemoryKeyService();
    private final ValueCipher cipher = new ValueCipher(keys);
    private final List<StoredCredential> rows = new ArrayList<>();
    private boolean down;

    private final CredentialStore store = new CredentialStore() {
        public List<StoredCredential> list(UUID integrationId) { throw new UnsupportedOperationException(); }
        public int version(UUID integrationId) { throw new UnsupportedOperationException(); }
        public void save(int v, CredentialChange c, List<StoredCredential> r) { throw new UnsupportedOperationException(); }
        public List<CredentialChange> history(UUID integrationId) { throw new UnsupportedOperationException(); }
        public List<StoredCredential> active() {
            if (down) throw new IllegalStateException("store down");
            return List.copyOf(rows);
        }
    };

    CredentialKeyVersionsTest() {
        keys.createKeys(CUSTOMER);
    }

    private void uploaded(CredentialState state) {
        UUID integration = UUID.randomUUID();
        UUID id = UUID.randomUUID();
        String sealed = cipher.seal(CUSTOMER, "integration-credential:" + integration + ":" + id,
                "-----BEGIN MADE-UP-----".getBytes(StandardCharsets.US_ASCII));
        rows.add(new StoredCredential(id, integration, ENTITY, "PRODUCT_A", state, CredentialSource.UPLOADED, INFO,
                sealed, null, null, "u", AT, null));
    }

    private KeyVersionsInUse.Report report() {
        KeyVersionsInUse inUse = new CredentialKeyVersions(store, cipher);
        assertEquals("integration-certificates", inUse.name());
        return inUse.report();
    }

    @Test
    void noUploadedCertificateNothingInUse() {
        assertEquals(KeyVersionsInUse.Report.empty(), report());
    }

    @Test
    void theOldestVersionTheSealedCertificatesUseAndHowMany() {
        uploaded(CredentialState.CURRENT);
        uploaded(CredentialState.NEXT);
        keys.rotate(CK);
        uploaded(CredentialState.CURRENT);
        assertEquals(new KeyVersionsInUse.Report(List.of(new KeyVersionsInUse.InUse(CK, 1, 2)), 0), report());
    }

    @Test
    void aStoreThatCannotAnswerThrowsSoTheCallerNamesIt() {
        down = true;
        assertThrows(IllegalStateException.class, this::report);
    }
}
