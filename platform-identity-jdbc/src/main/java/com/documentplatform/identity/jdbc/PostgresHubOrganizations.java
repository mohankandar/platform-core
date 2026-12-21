package com.documentplatform.identity.jdbc;

import com.documentplatform.identity.admission.ConnectionKey;
import com.documentplatform.identity.admission.HubOrganization;
import com.documentplatform.identity.admission.HubOrganizations;
import com.documentplatform.identity.store.LoginConnection;

import javax.sql.DataSource;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.Objects;
import java.util.Optional;

/**
 * The product's registry of login-hub organizations from {@code idn_hub_organization} (identity V7), read with the
 * app's DML-only user (SELECT only on this table). Written by the setup command, never by the app.
 */
public final class PostgresHubOrganizations implements HubOrganizations {

    private static final System.Logger LOG = System.getLogger(PostgresHubOrganizations.class.getName());

    private final DataSource ds;
    private final String productCode;

    public PostgresHubOrganizations(DataSource ds, String productCode) {
        this.ds = Objects.requireNonNull(ds, "ds");
        this.productCode = LoginConnection.requireProductCode(productCode);
    }

    @Override
    public Optional<HubOrganization> find(ConnectionKey key, String alias) {
        if (key == null || key.issuer() == null || alias == null || alias.isBlank()) return Optional.empty();
        try {
            return Sql.run(ds, "read hub organization", c -> {
                try (PreparedStatement ps = c.prepareStatement("select organization_alias, tenant_id, kind "
                        + "from idn_hub_organization where product_code = ? and issuer_uri = ? "
                        + "and organization_alias = ?")) {
                    ps.setString(1, productCode);
                    ps.setString(2, key.issuer().toString());
                    ps.setString(3, alias);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) return Optional.empty();
                        return Optional.of(new HubOrganization(rs.getString(1), rs.getString(2),
                                HubOrganization.Kind.valueOf(rs.getString(3))));
                    }
                }
            });
        } catch (IdentityStoreException e) {
            LOG.log(System.Logger.Level.ERROR, "The hub organization registry could not be read; sign-in is "
                    + "refused: {0}", e.getMessage());
            return null;
        }
    }
}
