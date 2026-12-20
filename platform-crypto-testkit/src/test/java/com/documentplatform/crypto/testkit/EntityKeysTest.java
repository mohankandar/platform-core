package com.documentplatform.crypto.testkit;

import com.documentplatform.crypto.CryptoError;
import com.documentplatform.crypto.CryptoException;
import com.documentplatform.crypto.CustomerId;
import com.documentplatform.crypto.KeyDestruction;
import com.documentplatform.crypto.KeyScope;
import com.documentplatform.crypto.KeyService;
import com.documentplatform.crypto.envelope.EnvelopeInfo;
import com.documentplatform.crypto.envelope.RecordCipher;
import com.documentplatform.crypto.envelope.StreamCipher;
import com.documentplatform.crypto.envelope.ValueCipher;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** A wrapping key per entity: the stored form, the checks before any key is used, the move, and customer exit. */
class EntityKeysTest {

    static final CustomerId C = CustomerId.of(UUID.randomUUID());
    static final UUID A = UUID.randomUUID();
    static final UUID B = UUID.randomUUID();
    static final KeyScope CUSTOMER = KeyScope.customer(C);
    static final KeyScope EA = KeyScope.entity(C, A);
    static final KeyScope EB = KeyScope.entity(C, B);

    private final InMemoryKeyService keys = new InMemoryKeyService();
    private final ValueCipher values = new ValueCipher(keys);
    private final RecordCipher records = new RecordCipher(keys);
    private final StreamCipher streams = new StreamCipher(keys);

    EntityKeysTest() {
        keys.createKeys(C);
        keys.createKeys(EA);
        keys.createKeys(EB);
    }

    static void assertCode(CryptoError code, Executable call) {
        CryptoException e = assertThrows(CryptoException.class, call);
        assertEquals(code, e.code(), e.getMessage());
    }

    // ---- the stored form ----

    @Test
    void dataUnderAnEntityKeyNamesTheEntityInFrontOfTheWrappedKey() {
        KeyService.DataKey dk = keys.newDataKey(EA);
        try (dk) {
            assertTrue(dk.wrapped().startsWith("en1." + A.toString().replace("-", "") + ".mem:v1:"), dk.wrapped());
            assertEquals(EA, KeyScope.of(C, dk.wrapped()));
            assertEquals(1, keys.keyVersion(dk.wrapped()));
        }
        KeyService.DataKey old = keys.newDataKey(CUSTOMER);
        try (old) {
            assertTrue(old.wrapped().startsWith("mem:v1:"), "the customer's key keeps today's form");
            assertEquals(CUSTOMER, KeyScope.of(C, old.wrapped()));
        }
    }

    @Test
    void eachFormatOpensUnderItsEntity() throws Exception {
        String v = values.seal(EA, "case:1:field:name", "Ada Example");
        assertEquals("Ada Example", values.openText(EA, "case:1:field:name", v));
        assertEquals(EA, ValueCipher.keyOf(v));

        String envelope;
        String item;
        try (RecordCipher.RecordKey k = records.newKey(EA, "case:1")) {
            envelope = k.envelope();
            item = k.seal("field:name", "Ada Example");
        }
        try (RecordCipher.RecordKey k = records.openKey(EA, "case:1", envelope)) {
            assertEquals("Ada Example", k.openText("field:name", item));
        }
        assertEquals(EA, RecordCipher.keyOf(envelope));

        byte[] doc = "a made-up document".getBytes(StandardCharsets.UTF_8);
        ByteArrayOutputStream sealed = new ByteArrayOutputStream();
        EnvelopeInfo info = streams.encrypt(EA, new ByteArrayInputStream(doc), sealed);
        ByteArrayOutputStream clear = new ByteArrayOutputStream();
        streams.decrypt(EA, info, new ByteArrayInputStream(sealed.toByteArray()), clear);
        assertArrayEquals(doc, clear.toByteArray());
        assertEquals(EA, StreamCipher.keyOf(info));
        assertEquals(1, info.keyVersion());
    }

    // ---- a wrong entity is refused before any key is used ----

    @Test
    void anotherEntitysDataIsRefusedWithoutAKeyServiceCall() throws Exception {
        String v = values.seal(EA, "ctx", "x");
        String envelope;
        try (RecordCipher.RecordKey k = records.newKey(EA, "case:1")) {
            envelope = k.envelope();
        }
        ByteArrayOutputStream sealed = new ByteArrayOutputStream();
        EnvelopeInfo info = streams.encrypt(EA, new ByteArrayInputStream(new byte[10]), sealed);

        int before = keys.calls();
        assertCode(CryptoError.CRYPTO_WRONG_ENTITY, () -> values.open(EB, "ctx", v));
        assertCode(CryptoError.CRYPTO_WRONG_ENTITY, () -> records.openKey(EB, "case:1", envelope));
        assertCode(CryptoError.CRYPTO_WRONG_ENTITY, () -> streams.decrypt(EB, info,
                new ByteArrayInputStream(sealed.toByteArray()), new ByteArrayOutputStream()));
        assertCode(CryptoError.CRYPTO_WRONG_ENTITY, () -> values.rewrap(EB, v));
        assertCode(CryptoError.CRYPTO_WRONG_ENTITY, () -> keys.unwrap(EB, info.wrappedKey()));
        assertEquals(before, keys.calls(), "nothing was asked of the key service");
    }

    @Test
    void theCustomerScopeDoesNotOpenAnEntitysData() {
        String v = values.seal(EA, "ctx", "x");
        int before = keys.calls();
        assertCode(CryptoError.CRYPTO_WRONG_ENTITY, () -> values.open(CUSTOMER, "ctx", v));
        assertCode(CryptoError.CRYPTO_WRONG_ENTITY, () -> values.open(C, "ctx", v));
        assertEquals(before, keys.calls());
    }

    @Test
    void removingOrSwappingTheEntityDoesNotHelp() {
        String wrapped;
        try (KeyService.DataKey dk = keys.newDataKey(EA)) {
            wrapped = dk.wrapped();
        }
        String bare = wrapped.substring(wrapped.indexOf(".mem:") + 1);
        String swapped = "en1." + B.toString().replace("-", "") + "." + bare;
        assertCode(CryptoError.CRYPTO_CIPHERTEXT_INVALID, () -> keys.unwrap(CUSTOMER, bare));
        assertCode(CryptoError.CRYPTO_CIPHERTEXT_INVALID, () -> keys.unwrap(EB, swapped));
        assertCode(CryptoError.CRYPTO_CIPHERTEXT_INVALID, () -> keys.unwrap(EA, "en1.zz." + bare));
    }

    // ---- old data, not moved yet ----

    @Test
    void theCustomersDataStillOpensUnderAnEntityScope() {
        String v = values.seal(C, "ctx", "x");
        assertEquals("x", values.openText(EA, "ctx", v));
        assertEquals(CUSTOMER, ValueCipher.keyOf(v));
    }

    // ---- the move ----

    @Test
    void movingAValueToItsEntityKeepsItsCiphertextAndIsDoneOnce() {
        String v = values.seal(C, "ctx", "x");
        String moved = values.rewrap(EA, v);
        assertEquals(EA, ValueCipher.keyOf(moved));
        assertEquals("x", values.openText(EA, "ctx", moved));
        assertCode(CryptoError.CRYPTO_WRONG_ENTITY, () -> values.open(C, "ctx", moved));

        keys.rotate(EA);
        String again = values.rewrap(EA, moved);
        assertEquals(EA, ValueCipher.keyOf(again));
        assertEquals(2, values.keyVersion(again), "a second move only takes the entity key's latest version");
    }

    @Test
    void movingARecordKeepsItsItems() {
        String envelope;
        String item;
        try (RecordCipher.RecordKey k = records.newKey(C, "case:1")) {
            envelope = k.envelope();
            item = k.seal("field:name", "Ada Example");
        }
        String moved = records.rewrap(EA, envelope);
        assertEquals(EA, RecordCipher.keyOf(moved));
        try (RecordCipher.RecordKey k = records.openKey(EA, "case:1", moved)) {
            assertEquals("Ada Example", k.openText("field:name", item));
        }
    }

    @Test
    void movingAStreamLeavesItsBytesAndChecksum() throws Exception {
        byte[] doc = new byte[200_000];
        new java.util.Random(7).nextBytes(doc);
        ByteArrayOutputStream sealed = new ByteArrayOutputStream();
        EnvelopeInfo info = streams.encrypt(C, new ByteArrayInputStream(doc), sealed);
        EnvelopeInfo moved = streams.rewrap(EA, info);
        assertEquals(info.ciphertextSha256(), moved.ciphertextSha256());
        assertEquals(info.encryptedBytes(), moved.encryptedBytes());
        assertEquals(EA, StreamCipher.keyOf(moved));
        ByteArrayOutputStream clear = new ByteArrayOutputStream();
        streams.decrypt(EA, moved, new ByteArrayInputStream(sealed.toByteArray()), clear);
        assertArrayEquals(doc, clear.toByteArray());
    }

    @Test
    void movingBackFromAnEntityToTheCustomerIsRefused() {
        String v = values.seal(EA, "ctx", "x");
        assertCode(CryptoError.CRYPTO_WRONG_ENTITY, () -> values.rewrap(C, v));
    }

    // ---- a page of records ----

    @Test
    void aPageUnderOneKeyIsOneCallAndAMixedPageTwo() {
        List<RecordCipher.StoredKey> same = List.of(stored(EA, "case:1"), stored(EA, "case:2"));
        int before = keys.calls();
        List<RecordCipher.OpenedKey> opened = records.openKeys(EA, same);
        opened.forEach(o -> assertNull(o.failure()));
        opened.forEach(RecordCipher.OpenedKey::close);
        assertEquals(before + 1, keys.calls());

        List<RecordCipher.StoredKey> mixed = List.of(stored(EA, "case:1"), stored(CUSTOMER, "case:2"),
                stored(EB, "case:3"));
        before = keys.calls();
        opened = records.openKeys(EA, mixed);
        assertNull(opened.get(0).failure());
        assertNull(opened.get(1).failure());
        assertEquals(CryptoError.CRYPTO_WRONG_ENTITY, opened.get(2).failure().code());
        opened.forEach(RecordCipher.OpenedKey::close);
        assertEquals(before + 2, keys.calls(), "one call for the entity's key, one for the customer's");
    }

    private RecordCipher.StoredKey stored(KeyScope scope, String context) {
        try (RecordCipher.RecordKey k = records.newKey(scope, context)) {
            return new RecordCipher.StoredKey(context, k.envelope());
        }
    }

    // ---- keys that are not there ----

    @Test
    void anEntityWithoutItsKeyCannotSeal() {
        KeyScope newcomer = KeyScope.entity(C, UUID.randomUUID());
        assertCode(CryptoError.CRYPTO_KEY_MISSING, () -> values.seal(newcomer, "ctx", "x"));
    }

    @Test
    void aKeyServiceWithoutEntityKeysFailsAndNeverFallsBack() {
        KeyService plain = (KeyService) Proxy.newProxyInstance(KeyService.class.getClassLoader(),
                new Class<?>[]{KeyService.class}, (proxy, m, args) -> {
                    if (m.isDefault()) {
                        return InvocationHandler.invokeDefault(proxy, m, args);
                    }
                    try {
                        return m.invoke(keys, args);
                    } catch (InvocationTargetException e) {
                        throw e.getCause();
                    }
                });
        ValueCipher cipher = new ValueCipher(plain);
        String old = cipher.seal(C, "ctx", "x");
        assertCode(CryptoError.CRYPTO_ENTITY_KEYS_UNSUPPORTED, () -> cipher.seal(EA, "ctx", "x"));
        assertCode(CryptoError.CRYPTO_ENTITY_KEYS_UNSUPPORTED, () -> cipher.open(EA, "ctx", old));
        assertCode(CryptoError.CRYPTO_ENTITY_KEYS_UNSUPPORTED, () -> cipher.rewrap(EA, old));
        assertEquals("x", cipher.openText(C, "ctx", old), "the customer's key works as before");
    }

    // ---- customer exit ----

    @Test
    void customerExitDestroysTheEntityKeysToo() {
        String v = values.seal(EA, "ctx", "x");
        KeyDestruction d = keys.destroyCustomerKeys(C);
        assertEquals(List.of(KeyDestruction.Role.WRAPPING, KeyDestruction.Role.FINGERPRINT,
                KeyDestruction.Role.ENTITY_WRAPPING, KeyDestruction.Role.ENTITY_WRAPPING),
                d.keys().stream().map(KeyDestruction.Key::role).toList());
        assertTrue(d.keys().stream().allMatch(k -> k.state() == KeyDestruction.State.DESTROYED));
        assertCode(CryptoError.CRYPTO_KEY_MISSING, () -> values.open(EA, "ctx", v));
        assertCode(CryptoError.CRYPTO_KEY_MISSING, () -> keys.wrappingKey(EB));
    }
}
