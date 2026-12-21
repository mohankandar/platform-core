package com.documentplatform.crypto.spring;

import com.documentplatform.crypto.CryptoError;
import com.documentplatform.crypto.CryptoException;
import com.documentplatform.crypto.CustomerId;
import com.documentplatform.crypto.KeyScope;
import com.documentplatform.crypto.KeyScopes;
import com.documentplatform.crypto.KeyService;
import com.documentplatform.identity.store.EntityReadiness;
import com.documentplatform.identity.store.EntityRecord;
import com.documentplatform.identity.store.EntityStatus;
import com.documentplatform.identity.store.EntityStore;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * {@code platform.crypto.entity-keys.enabled}: which key new data of an entity goes under ({@link KeyScopes}), and,
 * when switched on, the guards that keep an entity without its key from being used:
 * <ul>
 *   <li>{@link EntityReadiness} for the app's {@code SlotActivation}: an entity whose key cannot be read is not
 *       activated or resumed (read only, the app's own login);</li>
 *   <li>at start-up, with identity-jdbc on the classpath (or the app's own {@link EntityStore} bean): an ACTIVE entity
 *       whose key the key service says is missing stops the app ({@code CRYPTO_ENTITY_KEY_MISSING_AT_START}). A key
 *       service that does not answer does not stop it: as everywhere in this module, an outage shows in health.</li>
 * </ul>
 * A key service without keys per entity stops the app when the switch is on ({@code CRYPTO_ENTITY_KEYS_UNSUPPORTED}).
 */
@Configuration(proxyBeanMethods = false)
class EntityKeysConfiguration {

    @Bean
    @ConditionalOnMissingBean
    KeyScopes keyScopes(CryptoProperties properties, KeyService keys) {
        if (!properties.getEntityKeys().isEnabled()) {
            return KeyScopes.customerOnly();
        }
        if (keys.entityKeys().isEmpty()) {
            throw new EntityKeysStartupException(CryptoError.CRYPTO_ENTITY_KEYS_UNSUPPORTED, CryptoProperties.PREFIX
                    + ".entity-keys.enabled=true, but key service " + keys.id() + " has no keys per entity; switch it "
                    + "off or use a key service that has them");
        }
        return KeyScopes.perEntity();
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(EntityReadiness.class)
    static class Readiness {

        @Bean
        @ConditionalOnMissingBean
        EntityReadiness entityReadiness(CryptoProperties properties, KeyService keys, KeyScopes scopes,
                                        ObjectProvider<CustomerId> customer) {
            if (!properties.getEntityKeys().isEnabled()) {
                return EntityReadiness.ALWAYS;
            }
            CustomerId c = requireCustomer(customer);
            return entity -> {
                try {
                    keys.wrappingKey(scopes.forEntity(c, entity));
                    return Optional.empty();
                } catch (CryptoException e) {
                    String fix = e.code() == CryptoError.CRYPTO_KEY_MISSING
                            ? "the entity's key is not made yet; IT runs setup apply with the licence, which makes it"
                            : "the entity's key cannot be read now (" + e.reason() + ")";
                    return Optional.of(e.code().name() + ": " + fix);
                }
            };
        }
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(EntityStore.class)
    static class StartupCheck {

        /** Runs while the context starts; a failure stops the app with its code. */
        @Bean
        EntityKeysStartupCheck entityKeysStartupCheck(CryptoProperties properties, KeyService keys,
                                                      KeyScopes scopes, ObjectProvider<CustomerId> customer,
                                                      ObjectProvider<EntityStore> stores,
                                                      ObjectProvider<javax.sql.DataSource> dataSources,
                                                      org.springframework.core.env.Environment env) {
            EntityKeysStartupCheck check = new EntityKeysStartupCheck();
            if (!properties.getEntityKeys().isEnabled()) {
                return check;
            }
            CustomerId c = requireCustomer(customer);
            EntityStore store = stores.getIfUnique(() -> postgres(dataSources.getIfUnique()));
            if (store == null) {
                return check;
            }
            String tenant = properties.getTenantId() != null && !properties.getTenantId().isBlank()
                    ? properties.getTenantId().strip() : env.getProperty("platform.licensing.tenant-id", "").strip();
            List<String> missing = new ArrayList<>();
            for (EntityRecord e : active(store, tenant)) {
                try {
                    keys.wrappingKey(scopes.forEntity(c, e.entityUuid()));
                } catch (CryptoException x) {
                    if (x.code() != CryptoError.CRYPTO_KEY_MISSING) {
                        // The key service cannot answer: it shows in health. Waiting a full timeout for each further
                        // entity would only hold the start up; the keys found missing so far still count.
                        break;
                    }
                    missing.add(e.slotId());
                }
            }
            if (!missing.isEmpty()) {
                throw new EntityKeysStartupException(CryptoError.CRYPTO_ENTITY_KEY_MISSING_AT_START, "entity keys "
                        + "are switched on, and these active entities have no key: " + String.join(", ", missing)
                        + ". Run setup apply with the licence, then start again.");
            }
            return check;
        }

        private static EntityStore postgres(javax.sql.DataSource ds) {
            if (ds == null) {
                return null;
            }
            try {
                Class.forName("com.documentplatform.identity.jdbc.PostgresEntityStore");
            } catch (ClassNotFoundException e) {
                return null;
            }
            // Identity's own schema check first, so tables at the wrong version stop the start with identity's code.
            com.documentplatform.identity.jdbc.IdentitySchema.verify(ds);
            return new com.documentplatform.identity.jdbc.PostgresEntityStore(ds);
        }

        /** The customer's ACTIVE entities. */
        private static List<EntityRecord> active(EntityStore store, String tenant) {
            return store.entities(tenant).stream().filter(e -> e.status() == EntityStatus.ACTIVE).toList();
        }
    }

    static CustomerId requireCustomer(ObjectProvider<CustomerId> customer) {
        CustomerId c = customer.getIfAvailable();
        if (c == null) {
            throw new CryptoConfigException(List.of(CryptoProperties.PREFIX + ".entity-keys.enabled=true needs the "
                    + "customer: set " + CryptoProperties.PREFIX + ".tenant-id or platform.licensing.tenant-id"));
        }
        return c;
    }

    /** A marker bean: its creation is the start-up check. */
    static final class EntityKeysStartupCheck {
    }

    /** The daily key versions check over the app's {@code KeyVersionsInUse} beans, when monitoring is there. */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = "com.documentplatform.monitoring.DependencyCheck")
    static class KeyVersionsMonitoring {

        @Bean
        @org.springframework.boot.autoconfigure.condition.ConditionalOnBean(
                com.documentplatform.crypto.versions.KeyVersionsInUse.class)
        @ConditionalOnMissingBean(KeyVersionsCheck.class)
        KeyVersionsCheck keyVersionsCheck(KeyService keys,
                                          ObjectProvider<com.documentplatform.crypto.versions.KeyVersionsInUse> stores) {
            return new KeyVersionsCheck(new com.documentplatform.crypto.versions.KeyVersionAudit(keys,
                    stores.orderedStream().toList()));
        }
    }
}
