package com.documentplatform.fields.jdbc;

import com.documentplatform.crypto.CustomerId;
import com.documentplatform.crypto.KeyScope;
import com.documentplatform.crypto.KeyScopes;
import com.documentplatform.crypto.testkit.InMemoryKeyService;
import com.documentplatform.crypto.versions.KeyVersionsInUse;
import com.documentplatform.fields.FieldDefinitions;
import com.documentplatform.fields.FieldScope;
import com.documentplatform.fields.FieldSpec;
import com.documentplatform.fields.FieldType;
import com.documentplatform.fields.FieldValue;
import com.documentplatform.fields.values.FieldValues;
import com.documentplatform.fields.values.RecordRef;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** Schema V4: each record's wrap key and version beside its envelope, counted without opening any envelope. */
class FieldKeyVersionsPostgresTest {

    static final UUID EA = UUID.fromString("00000000-0000-0000-0000-0000000000a1");
    static final FieldScope A = FieldScope.of(EA, "PRODUCT_A");
    static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-20T10:00:00Z"), ZoneOffset.UTC);
    static final CustomerId CUSTOMER = CustomerId.fromTenantId("TEN-TEST-0001");
    static final KeyScope CK = KeyScope.customer(CUSTOMER);
    static final KeyScope AK = KeyScope.entity(CUSTOMER, EA);

    private static FieldValues values(Pg db, InMemoryKeyService keys) {
        DataSource app = db.appUser("select, insert, update, delete");
        PostgresFieldStore fields = new PostgresFieldStore(app);
        PostgresValueStore store = new PostgresValueStore(app);
        FieldDefinitions definitions = new FieldDefinitions(fields, store, CLOCK);
        definitions.create(A, FieldSpec.builder("loan_number", "Loan number", FieldType.TEXT).required(true)
                .primary(true).sensitive(false).build(), "u");
        definitions.create(A, FieldSpec.builder("borrower_name", "Borrower name", FieldType.TEXT).build(), "u");
        return new FieldValues(CUSTOMER, fields, store, keys, CLOCK);
    }

    private static Map<String, List<FieldValue>> vals(String loan, String name) {
        return Map.of("loan_number", List.of(FieldValue.text(loan)), "borrower_name", List.of(FieldValue.text(name)));
    }

    @Test
    void writesAndRewrapsKeepTheColumnsBesideTheEnvelope() {
        Pg db = Pg.migrated();
        InMemoryKeyService keys = new InMemoryKeyService();
        keys.createKeys(CUSTOMER);
        keys.createKeys(AK);
        FieldValues values = values(db, keys);
        RecordRef c1 = RecordRef.of(A, "business_record", "c1");
        values.claim(c1, vals("LN-1", "Ada Example"));
        values.claim(RecordRef.of(A, "business_record", "c2"), Map.of("loan_number", List.of(FieldValue.text("LN-2"))));
        assertEquals(List.of("customer|1"), db.strings("select concat_ws('|', coalesce(wrap_entity::text, 'customer'), wrap_version) from fld_record "
                + "where envelope is not null"));
        assertEquals(1, db.count("select count(*) from fld_record where envelope is null and wrap_version is null"));

        values.withKeyScopes(KeyScopes.perEntity()).rewrap(c1);
        assertEquals(new KeyVersionsInUse.Report(List.of(new KeyVersionsInUse.InUse(AK, 1, 1)), 0),
                values.keyVersionsInUse().report());
        assertEquals("Ada Example", values.withKeyScopes(KeyScopes.perEntity()).readSensitive(c1)
                .values("borrower_name").get(0).normalisedText());
    }

    @Test
    void aRecordFromBeforeV4CountsAsUnknownUntilRewrapped() {
        Pg db = Pg.empty();
        List<String> scripts = FieldSchema.scripts();
        for (String script : scripts.subList(0, scripts.size() - 1)) {
            db.exec(FieldSchema.script(script));
        }
        db.exec("insert into fld_record (record_uuid, customer_id, entity_uuid, product_code, record_type, record_id, "
                + "envelope, version, created_at, updated_at) values ('" + UUID.randomUUID() + "', '"
                + CUSTOMER.value() + "', '" + EA + "', 'PRODUCT_A', 'business_record', 'old', 'pck1.AAAA', 1, now(), now())");
        db.exec(FieldSchema.script(scripts.get(scripts.size() - 1)));
        assertEquals(List.of("4"), db.strings("select version from fld_schema_version"));

        InMemoryKeyService keys = new InMemoryKeyService();
        keys.createKeys(CUSTOMER);
        KeyVersionsInUse.Report r = values(db, keys).keyVersionsInUse().report();
        assertEquals(1, r.unknown());
        assertEquals(List.of(), r.keys());
    }

    @Test
    void theDatabaseRefusesAWrapVersionWithoutAnEnvelope() {
        Pg db = Pg.migrated();
        assertThrows(IllegalStateException.class, () -> db.exec("insert into fld_record (record_uuid, customer_id, "
                + "entity_uuid, product_code, record_type, record_id, version, created_at, updated_at, wrap_version) "
                + "values ('" + UUID.randomUUID() + "', '" + CUSTOMER.value() + "', '" + EA + "', 'PRODUCT_A', "
                + "'business_record', 'x', 1, now(), now(), 1)"));
    }
}
