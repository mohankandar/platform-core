package com.documentplatform.identity.jdbc;

import com.documentplatform.identity.admission.CustomerEntities;
import com.documentplatform.identity.admission.EntityId;

import javax.sql.DataSource;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/** One customer's entities from {@code idn_entity}, any status, read with the app's DML-only user. */
public final class PostgresCustomerEntities implements CustomerEntities {

    private static final System.Logger LOG = System.getLogger(PostgresCustomerEntities.class.getName());

    private final DataSource ds;

    public PostgresCustomerEntities(DataSource ds) {
        this.ds = Objects.requireNonNull(ds, "ds");
    }

    @Override
    public Set<EntityId> entitiesOf(String tenantId) {
        if (tenantId == null || tenantId.isBlank()) return Set.of();
        try {
            return Sql.run(ds, "read customer entities", c -> {
                Set<EntityId> out = new LinkedHashSet<>();
                try (PreparedStatement ps = c.prepareStatement(
                        "select entity_uuid from idn_entity where tenant_id = ? order by slot_id")) {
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
}
