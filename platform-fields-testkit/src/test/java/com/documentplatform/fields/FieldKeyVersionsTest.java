package com.documentplatform.fields;

import com.documentplatform.crypto.CustomerId;
import com.documentplatform.crypto.KeyScope;
import com.documentplatform.crypto.KeyScopes;
import com.documentplatform.crypto.testkit.InMemoryKeyService;
import com.documentplatform.crypto.versions.KeyVersionsInUse;
import com.documentplatform.fields.inmemory.InMemoryFieldStore;
import com.documentplatform.fields.inmemory.InMemoryValueStore;
import com.documentplatform.fields.values.FieldValues;
import com.documentplatform.fields.values.RecordRef;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** Case fields say which key versions their record envelopes still use, so no version they need is switched off. */
class FieldKeyVersionsTest {

    static final UUID EA = UUID.fromString("00000000-0000-0000-0000-0000000000a1");
    static final FieldScope A = FieldScope.of(EA, "PRODUCT_A");
    static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-20T10:00:00Z"), ZoneOffset.UTC);
    static final CustomerId CUSTOMER = CustomerId.fromTenantId("TEN-TEST-0001");
    static final KeyScope CK = KeyScope.customer(CUSTOMER);
    static final KeyScope AK = KeyScope.entity(CUSTOMER, EA);
    static final String CASE = "business_record";

    private final InMemoryFieldStore fieldStore = new InMemoryFieldStore();
    private final InMemoryValueStore store = new InMemoryValueStore();
    private final InMemoryKeyService keys = new InMemoryKeyService();
    private final FieldValues customerKeys;
    private final FieldValues entityKeys;

    FieldKeyVersionsTest() {
        keys.createKeys(CUSTOMER);
        keys.createKeys(AK);
        FieldDefinitions definitions = new FieldDefinitions(fieldStore, store, CLOCK);
        definitions.create(A, FieldSpec.builder("loan_number", "Loan number", FieldType.TEXT).required(true)
                .primary(true).sensitive(false).build(), "u");
        definitions.create(A, FieldSpec.builder("borrower_name", "Borrower name", FieldType.TEXT).build(), "u");
        customerKeys = new FieldValues(CUSTOMER, fieldStore, store, keys, CLOCK);
        entityKeys = customerKeys.withKeyScopes(KeyScopes.perEntity());
    }

    static Map<String, List<FieldValue>> vals(String loan, String name) {
        return Map.of("loan_number", List.of(FieldValue.text(loan)), "borrower_name", List.of(FieldValue.text(name)));
    }

    private KeyVersionsInUse.Report report() {
        KeyVersionsInUse inUse = customerKeys.keyVersionsInUse();
        assertEquals("case-fields", inUse.name());
        return inUse.report();
    }

    @Test
    void nothingSealedNothingInUse() {
        customerKeys.claim(RecordRef.of(A, CASE, "c1"), Map.of("loan_number", List.of(FieldValue.text("LN-1"))));
        assertEquals(KeyVersionsInUse.Report.empty(), report());
    }

    @Test
    void eachKeyWithItsOldestVersionAndHowManyItemsUseIt() {
        customerKeys.claim(RecordRef.of(A, CASE, "c1"), vals("LN-1", "Ada Example"));
        customerKeys.claim(RecordRef.of(A, CASE, "c2"), vals("LN-2", "Bo Example"));
        keys.rotate(CK);
        customerKeys.claim(RecordRef.of(A, CASE, "c3"), vals("LN-3", "Cy Example"));
        entityKeys.claim(RecordRef.of(A, CASE, "c4"), vals("LN-4", "Di Example"));
        KeyVersionsInUse.Report r = report();
        assertEquals(0, r.unknown());
        assertEquals(List.of(new KeyVersionsInUse.InUse(CK, 1, 2), new KeyVersionsInUse.InUse(AK, 1, 1)),
                r.keys().stream().sorted((x, y) -> Boolean.compare(x.key().isEntity(), y.key().isEntity())).toList());
    }

    @Test
    void aRewrapMovesTheOldestVersionOn() {
        RecordRef c1 = RecordRef.of(A, CASE, "c1");
        customerKeys.claim(c1, vals("LN-1", "Ada Example"));
        keys.rotate(CK);
        assertTrue(customerKeys.rewrap(c1));
        assertEquals(List.of(new KeyVersionsInUse.InUse(CK, 2, 1)), report().keys());
        assertTrue(entityKeys.rewrap(c1));
        assertEquals(List.of(new KeyVersionsInUse.InUse(AK, 1, 1)), report().keys());
    }

    @Test
    void anUpdateKeepsTheRecordsKeyAndVersion() {
        RecordRef c1 = RecordRef.of(A, CASE, "c1");
        customerKeys.claim(c1, vals("LN-1", "Ada Example"));
        keys.rotate(CK);
        entityKeys.update(c1, Map.of("borrower_name", List.of(FieldValue.text("Ada Changed"))));
        assertEquals(List.of(new KeyVersionsInUse.InUse(CK, 1, 1)), report().keys());
    }

    @Test
    void recordsFromBeforeTheKeyColumnsAreUnknownUntilRewrapped() {
        RecordRef c1 = RecordRef.of(A, CASE, "c1");
        customerKeys.claim(c1, vals("LN-1", "Ada Example"));
        store.forgetKeyColumns(c1);
        KeyVersionsInUse.Report r = report();
        assertEquals(1, r.unknown());
        assertEquals(List.of(), r.keys());
        customerKeys.rewrap(c1);
        assertEquals(new KeyVersionsInUse.Report(List.of(new KeyVersionsInUse.InUse(CK, 1, 1)), 0), report());
    }
}
