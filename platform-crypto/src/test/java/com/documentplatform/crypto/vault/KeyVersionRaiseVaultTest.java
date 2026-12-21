package com.documentplatform.crypto.vault;

import com.documentplatform.crypto.CryptoError;
import com.documentplatform.crypto.CryptoException;
import com.documentplatform.crypto.CustomerId;
import com.documentplatform.crypto.KeyScope;
import com.documentplatform.crypto.envelope.ValueCipher;
import com.documentplatform.crypto.versions.KeyVersionRaise;
import com.documentplatform.crypto.versions.KeyVersionsInUse;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Raising a key's lowest usable version through a real Vault with exactly the documented raise policy: it may change
 * min_decryption_version and nothing else, and the app's own policy may not change it at all.
 */
class KeyVersionRaiseVaultTest {

    static VaultClient setupClient;
    static VaultKeyService setup;
    static String raiseToken;
    static VaultClient raiseClient;
    static VaultKeyService raise;
    static VaultClient appClient;
    static VaultKeyService app;

    @BeforeAll
    static void start() {
        setupClient = new VaultClient(VaultDev.address(), VaultAuth.token(VaultDev.token("platform-crypto-setup")));
        setup = new VaultKeyService(setupClient);
        raiseToken = VaultDev.token("platform-crypto-raise");
        raiseClient = new VaultClient(VaultDev.address(), VaultAuth.token(raiseToken));
        raise = new VaultKeyService(raiseClient);
        appClient = new VaultClient(VaultDev.address(), VaultAuth.token(VaultDev.token("platform-crypto-app")));
        app = new VaultKeyService(appClient);
    }

    @AfterAll
    static void stop() {
        setupClient.close();
        raiseClient.close();
        appClient.close();
    }

    private static KeyScope threeVersions() {
        CustomerId c = CustomerId.of(UUID.randomUUID());
        KeyScope k = KeyScope.entity(c, UUID.randomUUID());
        setup.createKeys(c);
        setup.createKeys(k);
        setup.rotate(k);
        setup.rotate(k);
        return k;
    }

    private static int config(String name, String body) {
        return VaultDev.statusWithToken("POST", "/v1/transit/keys/" + name + "/config", raiseToken, body);
    }

    @Test
    void theRaisePolicyRaisesTheLowestVersionAndDataOnTheLatestStillOpens() {
        KeyScope k = threeVersions();
        ValueCipher appCipher = new ValueCipher(app);
        // Sealed under version 3 (the latest), so nothing in use is older than 3.
        String sealed = appCipher.seal(k, "test:raise", "Ada Example");
        KeyVersionsInUse store = new KeyVersionsInUse() {
            public String name() {
                return "test-store";
            }

            public Report report() {
                return new Report(List.of(new InUse(k, appCipher.keyVersion(sealed), 1)), 0);
            }
        };
        KeyVersionRaise r = new KeyVersionRaise(raise, List.of(store), Clock.systemUTC());
        KeyVersionRaise.Plan plan = r.plan(k, 3, LocalDate.now(Clock.systemUTC()).minusDays(60), 35);
        assertTrue(plan.refusals().isEmpty(), plan.toString());
        r.apply(plan);
        assertEquals(3, app.wrappingKey(k).lowestUsable());
        assertEquals("Ada Example", appCipher.openText(k, "test:raise", sealed));
    }

    @Test
    void theRaisePolicyMayChangeNoOtherSettingAndDoNothingElse() {
        KeyScope k = threeVersions();
        String name = setup.wrappingKeyName(k);
        assertEquals(403, config(name, "{\"deletion_allowed\":true}"));
        assertEquals(403, config(name, "{\"exportable\":true}"));
        assertEquals(403, config(name, "{\"min_encryption_version\":3}"));
        assertEquals(403, config(name, "{\"min_decryption_version\":2,\"deletion_allowed\":true}"));
        assertEquals(403, VaultDev.statusWithToken("POST", "/v1/transit/keys/" + name + "/rotate", raiseToken));
        assertEquals(403, VaultDev.statusWithToken("POST", "/v1/transit/keys/" + name + "/trim", raiseToken,
                "{\"min_available_version\":2}"));
        assertEquals(403, VaultDev.statusWithToken("DELETE", "/v1/transit/keys/" + name, raiseToken));
        assertEquals(403, VaultDev.statusWithToken("POST", "/v1/transit/datakey/wrapped/" + name, raiseToken));
        assertEquals(1, setup.wrappingKey(k).lowestUsable(), "nothing changed");
    }

    @Test
    void theAppsOwnPolicyCannotRaiseIt() {
        KeyScope k = threeVersions();
        CryptoException e = assertThrows(CryptoException.class, () -> app.raiseLowestUsable(k, 2));
        assertEquals(CryptoError.CRYPTO_PERMISSION_DENIED, e.code(), e.getMessage());
        assertEquals(1, app.wrappingKey(k).lowestUsable());
    }
}
