package com.documentplatform.identity.jdbc;

import com.documentplatform.identity.admission.ConnectionCustomers;
import com.documentplatform.identity.admission.ConnectionKey;
import com.documentplatform.identity.admission.CustomerEntities;
import com.documentplatform.identity.admission.EntityId;
import com.documentplatform.identity.store.LoginConnection;

import javax.sql.DataSource;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * The lookups of {@code ConnectionCustomerAdmission} for one product, on the {@code idn_} tables, SELECT only:
 * <ul>
 *   <li>{@link ConnectionCustomers}: the customers with an ACTIVE connection for this product that matches provider
 *       ID, issuer and audience exactly (the schema lets customers share an issuer);</li>
 *   <li>{@link CustomerEntities}: one customer's ACTIVE entities.</li>
 * </ul>
 * Values are compared exactly as given; a blank provider ID, audience or customer gives no result. When the tables
 * cannot be read, both return null (the library then refuses).
 */
public final class PostgresConnectionCustomers implements ConnectionCustomers, CustomerEntities {

    private static final System.Logger LOG = System.getLogger(PostgresConnectionCustomers.class.getName());

    private final DataSource ds;
    private final String productCode;

    public PostgresConnectionCustomers(DataSource ds, String productCode) {
        this.ds = Objects.requireNonNull(ds, "ds");
        this.productCode = LoginConnection.requireProductCode(productCode);
    }

    @Override
    public Set<String> customersOf(ConnectionKey key) {
        if (key == null || key.issuer() == null || blank(key.providerId()) || blank(key.audience())) return Set.of();
        try {
            return Sql.run(ds, "read the connection's customers", c -> {
                Set<String> out = new LinkedHashSet<>();
                try (PreparedStatement ps = c.prepareStatement("select distinct c.tenant_id from idn_login_connection c "
                        + "where c.status = 'ACTIVE' and c.product_code = ? and c.provider_id = ? and c.issuer_uri = ? "
                        + "and c.api_audience = ? order by 1")) {
                    ps.setString(1, productCode);
                    ps.setString(2, key.providerId());
                    ps.setString(3, key.issuer().toString());
                    ps.setString(4, key.audience());
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) out.add(rs.getString(1));
                    }
                }
                return Set.copyOf(out);
            });
        } catch (IdentityStoreException e) {
            LOG.log(System.Logger.Level.ERROR, "The connection's customers could not be read; sign-in is refused: {0}",
                    e.getMessage());
            return null;
        }
    }

    @Override
    public Set<EntityId> entitiesOf(String tenantId) {
        if (blank(tenantId)) return Set.of();
        try {
            return Sql.run(ds, "read the customer's entities", c -> {
                Set<EntityId> out = new LinkedHashSet<>();
                try (PreparedStatement ps = c.prepareStatement("select e.entity_uuid from idn_entity e "
                        + "where e.tenant_id = ? and e.status = 'ACTIVE' order by e.slot_id")) {
                    ps.setString(1, tenantId);
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) out.add(EntityId.of(rs.getObject(1, UUID.class)));
                    }
                }
                return Set.copyOf(out);
            });
        } catch (IdentityStoreException e) {
            LOG.log(System.Logger.Level.ERROR, "The customer's entities could not be read; sign-in is refused: {0}",
                    e.getMessage());
            return null;
        }
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }
}
