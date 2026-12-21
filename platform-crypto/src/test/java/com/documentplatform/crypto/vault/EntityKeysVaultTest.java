package com.documentplatform.crypto.vault;

import com.documentplatform.crypto.CryptoError;
import com.documentplatform.crypto.CryptoException;
import com.documentplatform.crypto.CustomerId;
import com.documentplatform.crypto.KeyDestruction;
import com.documentplatform.crypto.KeyScope;
import com.documentplatform.crypto.envelope.EnvelopeInfo;
import com.documentplatform.crypto.envelope.RecordCipher;
import com.documentplatform.crypto.envelope.StreamCipher;
import com.documentplatform.crypto.envelope.ValueCipher;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * A wrapping key per entity through a real Vault, each step with exactly the documented policy: the set-up policy
 * creates the keys, the app's policy uses and moves data, the offboard policy finds and destroys every key of the
 * customer.
 */
class EntityKeysVaultTest {

    static final String PLAIN = "Ada Example, 1 Made-up Road";

    static VaultClient setupClient;
    static VaultKeyService setup;
    static VaultClient appClient;
    static VaultKeyService app;
    static VaultClient offboardClient;
    static VaultKeyService offboard;

    @BeforeAll
    static void start() {
        setupClient = new VaultClient(VaultDev.address(), VaultAuth.token(VaultDev.token("platform-crypto-setup")));
        setup = new VaultKeyService(setupClient);
        offboardClient = new VaultClient(VaultDev.address(),
                VaultAuth.token(VaultDev.token("platform-crypto-offboard")));
        offboard = new VaultKeyService(offboardClient);
        appClient = new VaultClient(VaultDev.address(), null,
                VaultAuth.appRole("approle", VaultDev.roleId(), VaultDev.newSecretId()), Duration.ofSeconds(10));
        app = new VaultKeyService(appClient);
    }

    @AfterAll
    static void stop() {
        appClient.close();
        setupClient.close();
        offboardClient.close();
    }

    static void assertCode(CryptoError code, Executable call) {
        CryptoException e = assertThrows(CryptoException.class, call);
        assertEquals(code, e.code(), e.getMessage());
    }

    private static int keyStatus(String name) {
        return VaultDev.statusWithToken("GET", "/v1/transit/keys/" + name, VaultDev.ROOT_TOKEN);
    }

    @Test
    void theEntityKeyIsNamedAfterCustomerAndEntityAndUsedByTheApp() throws Exception {
        CustomerId c = CustomerId.of(UUID.randomUUID());
        UUID a = UUID.randomUUID();
        KeyScope ea = KeyScope.entity(c, a);
        setup.createKeys(c);
        setup.createKeys(ea);
        String name = setup.wrappingKeyName(ea);
        assertEquals("customer-" + c.hex() + "-e-" + a.toString().replace("-", ""), name);
        assertEquals(200, keyStatus(name));

        ValueCipher values = new ValueCipher(app);
        String v = values.seal(ea, "case:1:field:name", PLAIN);
        assertEquals(PLAIN, values.openText(ea, "case:1:field:name", v));
        assertEquals(ea, ValueCipher.keyOf(v));

        StreamCipher streams = new StreamCipher(app);
        ByteArrayOutputStream sealed = new ByteArrayOutputStream();
        EnvelopeInfo info = streams.encrypt(ea, new ByteArrayInputStream(PLAIN.getBytes(StandardCharsets.UTF_8)),
                sealed);
        ByteArrayOutputStream clear = new ByteArrayOutputStream();
        streams.decrypt(ea, info, new ByteArrayInputStream(sealed.toByteArray()), clear);
        assertEquals(PLAIN, clear.toString(StandardCharsets.UTF_8));

        // Without the entity in front, the customer's key cannot open what the entity's key wrapped.
        String bare = info.wrappedKey().substring(info.wrappedKey().indexOf(".vault:") + 1);
        assertCode(CryptoError.CRYPTO_CIPHERTEXT_INVALID, () -> app.unwrap(KeyScope.customer(c), bare));
    }

    @Test
    void theAppMovesOldDataToTheEntityKey() throws Exception {
        CustomerId c = CustomerId.of(UUID.randomUUID());
        KeyScope ea = KeyScope.entity(c, UUID.randomUUID());
        setup.createKeys(c);
        setup.createKeys(ea);
        ValueCipher values = new ValueCipher(app);
        RecordCipher records = new RecordCipher(app);
        StreamCipher streams = new StreamCipher(app);

        String v = values.rewrap(ea, values.seal(c, "f", PLAIN));
        assertEquals(ea, ValueCipher.keyOf(v));
        assertEquals(PLAIN, values.openText(ea, "f", v));

        String envelope;
        String item;
        try (RecordCipher.RecordKey k = records.newKey(c, "rec-1")) {
            envelope = k.envelope();
            item = k.seal("name", PLAIN);
        }
        String moved = records.rewrap(ea, envelope);
        try (RecordCipher.RecordKey k = records.openKey(ea, "rec-1", moved)) {
            assertEquals(PLAIN, k.openText("name", item));
        }

        ByteArrayOutputStream sealed = new ByteArrayOutputStream();
        EnvelopeInfo info = streams.encrypt(c, new ByteArrayInputStream(PLAIN.getBytes(StandardCharsets.UTF_8)),
                sealed);
        EnvelopeInfo infoMoved = streams.rewrap(ea, info);
        assertEquals(info.ciphertextSha256(), infoMoved.ciphertextSha256());
        ByteArrayOutputStream clear = new ByteArrayOutputStream();
        streams.decrypt(ea, infoMoved, new ByteArrayInputStream(sealed.toByteArray()), clear);
        assertEquals(PLAIN, clear.toString(StandardCharsets.UTF_8));

        setup.rotate(ea);
        String again = values.rewrap(ea, v);
        assertEquals(2, values.keyVersion(again), "data already under the entity key is rewrapped in Vault");
    }

    @Test
    void aMissingEntityKeyIsNeverCreatedByTheApp() {
        CustomerId c = CustomerId.of(UUID.randomUUID());
        KeyScope newcomer = KeyScope.entity(c, UUID.randomUUID());
        setup.createKeys(c);
        ValueCipher values = new ValueCipher(app);
        assertCode(CryptoError.CRYPTO_KEY_MISSING, () -> values.seal(newcomer, "f", PLAIN));
        String old = values.seal(c, "f", PLAIN);
        assertCode(CryptoError.CRYPTO_KEY_MISSING, () -> values.rewrap(newcomer, old));
        assertEquals(404, keyStatus(app.wrappingKeyName(newcomer)), "neither data key nor encrypt created it");
    }

    @Test
    void customerExitFindsAndDestroysEveryEntityKey() {
        CustomerId c = CustomerId.of(UUID.randomUUID());
        CustomerId other = CustomerId.of(UUID.randomUUID());
        List<KeyScope> entities = List.of(KeyScope.entity(c, UUID.randomUUID()), KeyScope.entity(c, UUID.randomUUID()),
                KeyScope.entity(c, UUID.randomUUID()));
        KeyScope otherEntity = KeyScope.entity(other, UUID.randomUUID());
        setup.createKeys(c);
        setup.createKeys(other);
        setup.createKeys(otherEntity);
        entities.forEach(setup::createKeys);
        ValueCipher values = new ValueCipher(app);
        String otherSealed = values.seal(otherEntity, "f", PLAIN);

        KeyDestruction d = offboard.destroyCustomerKeys(c);
        assertEquals(5, d.keys().size());
        assertEquals(3, d.keys().stream().filter(k -> k.role() == KeyDestruction.Role.ENTITY_WRAPPING).count());
        assertTrue(d.keys().stream().allMatch(k -> k.state() == KeyDestruction.State.DESTROYED));
        for (KeyScope e : entities) {
            assertEquals(404, keyStatus(app.wrappingKeyName(e)));
        }
        assertEquals(PLAIN, values.openText(otherEntity, "f", otherSealed), "other customers are untouched");
        assertFalse(offboard.destroyCustomerKeys(c).destroyedAny(), "a rerun finds nothing left");
    }

    @Test
    void withoutTheRightToListKeysCustomerExitRefusesAndDestroysNothing() {
        VaultDev.root("PUT", "/v1/sys/policies/acl/offboard-without-list", VaultJson.write(Map.of("policy",
                "path \"transit/keys/+\" { capabilities = [\"read\", \"delete\"] }\n"
                        + "path \"transit/keys/+/config\" { capabilities = [\"update\"] }\n")));
        CustomerId c = CustomerId.of(UUID.randomUUID());
        KeyScope ea = KeyScope.entity(c, UUID.randomUUID());
        setup.createKeys(c);
        setup.createKeys(ea);
        try (VaultClient client = new VaultClient(VaultDev.address(),
                VaultAuth.token(VaultDev.token("offboard-without-list")))) {
            assertCode(CryptoError.CRYPTO_PERMISSION_DENIED, () -> new VaultKeyService(client).destroyCustomerKeys(c));
        }
        assertEquals(200, keyStatus(setup.wrappingKeyName(KeyScope.customer(c))));
        assertEquals(200, keyStatus(setup.wrappingKeyName(ea)));
    }
}
