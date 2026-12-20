package com.documentplatform.fields;

import com.documentplatform.crypto.CustomerId;
import com.documentplatform.crypto.KeyScope;
import com.documentplatform.crypto.KeyScopes;
import com.documentplatform.crypto.envelope.RecordCipher;
import com.documentplatform.crypto.testkit.InMemoryKeyService;
import com.documentplatform.fields.inmemory.InMemoryFieldStore;
import com.documentplatform.fields.inmemory.InMemoryValueStore;
import com.documentplatform.fields.values.FieldValues;
import com.documentplatform.fields.values.RecordRef;
import com.documentplatform.fields.values.SensitiveRead;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** Case field values under each entity's own key, once the app passes per-entity key scopes. */
class FieldValuesEntityKeysTest {

    static final UUID EA = UUID.fromString("00000000-0000-0000-0000-0000000000a1");
    static final UUID EB = UUID.fromString("00000000-0000-0000-0000-0000000000b2");
    static final FieldScope A = FieldScope.of(EA, "PRODUCT_A");
    static final FieldScope B = FieldScope.of(EB, "PRODUCT_A");
    static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-20T10:00:00Z"), ZoneOffset.UTC);
    static final CustomerId CUSTOMER = CustomerId.fromTenantId("TEN-TEST-0001");
    static final String CASE = "business_record";

    private final InMemoryFieldStore fieldStore = new InMemoryFieldStore();
    private final InMemoryValueStore store = new InMemoryValueStore();
    private final InMemoryKeyService keys = new InMemoryKeyService();
    private final FieldValues customerKeys;
    private final FieldValues entityKeys;

    FieldValuesEntityKeysTest() {
        keys.createKeys(CUSTOMER);
        keys.createKeys(KeyScope.entity(CUSTOMER, EA));
        keys.createKeys(KeyScope.entity(CUSTOMER, EB));
        FieldDefinitions definitions = new FieldDefinitions(fieldStore, store, CLOCK);
        for (FieldScope s : List.of(A, B)) {
            definitions.create(s, FieldSpec.builder("loan_number", "Loan number", FieldType.TEXT).required(true)
                    .primary(true).sensitive(false).build(), "u");
            definitions.create(s, FieldSpec.builder("borrower_name", "Borrower name", FieldType.TEXT).build(), "u");
        }
        customerKeys = new FieldValues(CUSTOMER, fieldStore, store, keys, CLOCK);
        entityKeys = customerKeys.withKeyScopes(KeyScopes.perEntity());
    }

    static Map<String, List<FieldValue>> vals(String loan, String name) {
        return Map.of("loan_number", List.of(FieldValue.text(loan)), "borrower_name", List.of(FieldValue.text(name)));
    }

    private KeyScope keyOf(RecordRef ref) {
        return RecordCipher.keyOf(store.find(ref).orElseThrow().envelope());
    }

    @Test
    void withoutPerEntityScopesNothingChanges() {
        RecordRef r = RecordRef.of(A, CASE, "c1");
        customerKeys.claim(r, vals("LN-1", "Ada Example"));
        assertEquals(KeyScope.customer(CUSTOMER), keyOf(r));
    }

    @Test
    void aNewRecordIsSealedUnderItsEntitysKey() {
        RecordRef r = RecordRef.of(A, CASE, "c1");
        entityKeys.claim(r, vals("LN-1", "Ada Example"));
        assertEquals(KeyScope.entity(CUSTOMER, EA), keyOf(r));
        assertEquals("Ada Example", entityKeys.readSensitive(r).values("borrower_name").get(0).normalisedText());
    }

    @Test
    void anOldRecordStillOpensAndMovesOnceToItsEntitysKey() {
        RecordRef r = RecordRef.of(A, CASE, "c1");
        customerKeys.claim(r, vals("LN-1", "Ada Example"));
        assertEquals("Ada Example", entityKeys.readSensitive(r).values("borrower_name").get(0).normalisedText());

        assertTrue(entityKeys.rewrap(r));
        assertEquals(KeyScope.entity(CUSTOMER, EA), keyOf(r));
        assertEquals("Ada Example", entityKeys.readSensitive(r).values("borrower_name").get(0).normalisedText());
        assertFalse(entityKeys.rewrap(r), "a second run finds nothing to do");

        keys.rotate(KeyScope.entity(CUSTOMER, EA));
        assertTrue(entityKeys.rewrap(r), "a new version of the entity's key");
        assertFalse(entityKeys.rewrap(r));
    }

    @Test
    void valuesAddedToAnOldRecordKeepItsKeyUntilItMoves() {
        RecordRef r = RecordRef.of(A, CASE, "c1");
        customerKeys.claim(r, Map.of("loan_number", List.of(FieldValue.text("LN-1"))));
        entityKeys.claim(r, vals("LN-1", "Ada Example"));
        assertEquals(KeyScope.entity(CUSTOMER, EA), keyOf(r), "a record without an envelope gets its entity's key");

        RecordRef old = RecordRef.of(A, CASE, "c2");
        customerKeys.claim(old, vals("LN-2", "Bo Example"));
        entityKeys.update(old, Map.of("borrower_name", List.of(FieldValue.text("Bo Changed"))));
        assertEquals(KeyScope.customer(CUSTOMER), keyOf(old), "the record's own key is kept until it is moved");
        assertEquals("Bo Changed", entityKeys.readSensitive(old).values("borrower_name").get(0).normalisedText());
    }

    @Test
    void aPageOverTwoEntitiesOpensEachUnderItsOwnKey() {
        RecordRef a = RecordRef.of(A, CASE, "c1");
        RecordRef b = RecordRef.of(B, CASE, "c2");
        RecordRef old = RecordRef.of(B, CASE, "c3");
        entityKeys.claim(a, vals("LN-1", "Ada Example"));
        entityKeys.claim(b, vals("LN-2", "Bo Example"));
        customerKeys.claim(old, vals("LN-3", "Cy Example"));
        List<SensitiveRead> got = entityKeys.readSensitive(List.of(a, b, old));
        assertEquals(List.of("Ada Example", "Bo Example", "Cy Example"), got.stream()
                .map(s -> s.values().values("borrower_name").get(0).normalisedText()).toList());
    }
}
