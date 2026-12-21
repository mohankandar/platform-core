package com.documentplatform.identity.jdbc;

import com.documentplatform.identity.IdentityConnectionStatus;
import com.documentplatform.identity.IdentityProviderType;
import com.documentplatform.identity.store.ChangeSource;
import com.documentplatform.identity.store.ConnectionChange;
import com.documentplatform.identity.store.ConnectionValues;
import com.documentplatform.identity.store.LoginConnection;
import com.documentplatform.identity.store.LoginConnectionStore;

import javax.sql.DataSource;
import java.net.URI;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * {@link LoginConnectionStore} on tables {@code idn_login_connection} and {@code idn_login_connection_history}. Every
 * write adds a history row in the same transaction. DML only; never deletes. The database allows at most one ACTIVE
 * and at most one DRAFT or VALIDATED connection per customer and product (partial unique indexes).
 */
public final class PostgresLoginConnectionStore implements LoginConnectionStore {

    private static final String COLUMNS = "connection_id, tenant_id, product_code, provider_id, provider_type, "
            + "issuer_uri, browser_client_id, api_audience, secret_reference, status, configuration_version";

    private final Db db;

    public PostgresLoginConnectionStore(DataSource ds) {
        this.db = Db.of(ds);
    }

    private PostgresLoginConnectionStore(Db db) {
        this.db = db;
    }

    /** A store on a connection the caller owns (for example the setup command's single transaction). */
    public static PostgresLoginConnectionStore onConnection(Connection c) {
        return new PostgresLoginConnectionStore(Db.of(c));
    }

    @Override
    public Optional<LoginConnection> active(String tenantId, String productCode) {
        return db.read("read active login connection", c -> {
            try (PreparedStatement ps = c.prepareStatement("select " + COLUMNS + " from idn_login_connection "
                    + "where tenant_id = ? and product_code = ? and status = 'ACTIVE'")) {
                ps.setString(1, tenantId);
                ps.setString(2, productCode);
                return one(ps);
            }
        });
    }

    @Override
    public Optional<LoginConnection> find(UUID connectionId) {
        return db.read("read login connection", c -> read(c, connectionId));
    }

    @Override
    public List<LoginConnection> connections(String tenantId, String productCode) {
        return db.read("read login connections", c -> all(c, tenantId, productCode, false));
    }

    @Override
    public LoginConnection insert(LoginConnection connection, ChangeSource source, String changedBy) {
        requireChange(source, changedBy);
        LoginConnection v1 = connection.withVersion(1);
        return db.inTransaction("insert login connection", c -> {
            requireCustomer(c, v1.tenantId());
            if (read(c, v1.connectionId()).isPresent()) {
                throw new IllegalStateException("login connection " + v1.connectionId() + " already exists");
            }
            requireNoOther(c, v1);
            requireKeyFree(c, v1);
            try (PreparedStatement ps = c.prepareStatement("insert into idn_login_connection (" + COLUMNS
                    + ") values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")) {
                bind(ps, v1);
                ps.executeUpdate();
            }
            history(c, v1, source, changedBy);
            return v1;
        });
    }

    @Override
    public Optional<LoginConnection> update(LoginConnection connection, long expectedVersion, ChangeSource source,
                                            String changedBy) {
        return update(connection, expectedVersion, source, changedBy, false);
    }

    @Override
    public Optional<LoginConnection> updateTested(LoginConnection connection, long expectedVersion,
                                                  ChangeSource source, String changedBy) {
        return update(connection, expectedVersion, source, changedBy, true);
    }

    @Override
    public boolean testSignInPassed(UUID connectionId, long version) {
        return db.read("read login connection", c -> {
            try (PreparedStatement ps = c.prepareStatement("select 1 from idn_login_connection where connection_id = ? "
                    + "and configuration_version = ? and test_sign_in_version = ?")) {
                ps.setObject(1, connectionId);
                ps.setLong(2, version);
                ps.setLong(3, version);
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next();
                }
            }
        });
    }

    private Optional<LoginConnection> update(LoginConnection connection, long expectedVersion, ChangeSource source,
                                             String changedBy, boolean tested) {
        requireChange(source, changedBy);
        LoginConnection next = connection.withVersion(expectedVersion + 1);
        return db.inTransaction("update login connection", c -> {
            Optional<LoginConnection> stored = lock(c, next.connectionId());
            if (stored.isEmpty() || stored.get().configurationVersion() != expectedVersion) {
                return Optional.empty();
            }
            if (!stored.get().tenantId().equals(next.tenantId()) || !stored.get().productCode().equals(next.productCode())) {
                throw new IllegalArgumentException("a login connection keeps its customer and product");
            }
            requireNoOther(c, next);
            requireKeyFree(c, next);
            write(c, next);
            if (tested) {
                try (PreparedStatement ps = c.prepareStatement("update idn_login_connection set test_sign_in_version "
                        + "= configuration_version where connection_id = ?")) {
                    ps.setObject(1, next.connectionId());
                    ps.executeUpdate();
                }
            }
            history(c, next, source, changedBy);
            return Optional.of(next);
        });
    }

    @Override
    public Optional<LoginConnection> activate(UUID connectionId, long expectedVersion, ChangeSource source,
                                              String changedBy) {
        requireChange(source, changedBy);
        return db.inTransaction("activate login connection", c -> {
            Optional<LoginConnection> target = read(c, connectionId);
            if (target.isEmpty()) throw new IllegalStateException("login connection " + connectionId + " is not stored");
            List<LoginConnection> rows = all(c, target.get().tenantId(), target.get().productCode(), true);
            LoginConnection t = rows.stream().filter(r -> r.connectionId().equals(connectionId)).findFirst()
                    .orElseThrow();
            if (t.configurationVersion() != expectedVersion) return Optional.empty();
            if (t.status() == IdentityConnectionStatus.ACTIVE) {
                throw new IllegalStateException("login connection " + connectionId + " is already ACTIVE");
            }
            for (LoginConnection r : rows) {
                if (r.status() == IdentityConnectionStatus.ACTIVE) {
                    LoginConnection off = with(r, IdentityConnectionStatus.DISABLED, r.configurationVersion() + 1);
                    write(c, off);
                    history(c, off, source, changedBy);
                }
            }
            LoginConnection on = with(t, IdentityConnectionStatus.ACTIVE, t.configurationVersion() + 1);
            requireKeyFree(c, on);
            write(c, on);
            history(c, on, source, changedBy);
            return Optional.of(on);
        });
    }

    @Override
    public boolean keyActiveForAnotherCustomer(LoginConnection connection) {
        return db.read("read login connections", c -> otherCustomerHasKey(c, connection));
    }

    @Override
    public Optional<LoginConnection> rollbackCandidate(String tenantId, String productCode) {
        return db.read("read login connection history", c -> candidate(c, tenantId, productCode, false));
    }

    @Override
    public Optional<LoginConnection> rollback(String tenantId, String productCode, ChangeSource source,
                                              String changedBy) {
        requireChange(source, changedBy);
        return db.inTransaction("roll back login connection", c -> {
            Optional<LoginConnection> pick = candidate(c, tenantId, productCode, true);
            if (pick.isEmpty()) return Optional.empty();
            LoginConnection restore = pick.get();
            Optional<LoginConnection> current = all(c, tenantId, productCode, false).stream()
                    .filter(r -> r.status() == IdentityConnectionStatus.ACTIVE).findFirst();
            if (current.isPresent() && !current.get().connectionId().equals(restore.connectionId())) {
                LoginConnection off = with(current.get(), IdentityConnectionStatus.DISABLED,
                        current.get().configurationVersion() + 1);
                write(c, off);
                history(c, off, source, changedBy);
            }
            LoginConnection on = with(restore, IdentityConnectionStatus.ACTIVE, restore.configurationVersion() + 1);
            requireKeyFree(c, on);
            write(c, on);
            history(c, on, source, changedBy);
            return Optional.of(on);
        });
    }

    @Override
    public List<ConnectionChange> history(UUID connectionId) {
        return db.read("read login connection history", c -> {
            List<ConnectionChange> out = new ArrayList<>();
            try (PreparedStatement ps = c.prepareStatement("select configuration_version, status, change_source, "
                    + "changed_by, changed_at from idn_login_connection_history where connection_id = ? "
                    + "order by configuration_version")) {
                ps.setObject(1, connectionId);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        out.add(new ConnectionChange(rs.getLong(1), IdentityConnectionStatus.valueOf(rs.getString(2)),
                                ChangeSource.valueOf(rs.getString(3)), rs.getString(4), Sql.instant(rs, "changed_at")));
                    }
                }
            }
            return List.copyOf(out);
        });
    }

    /**
     * The previous ACTIVE values: the newest ACTIVE history row of the customer and product whose values differ from
     * the ACTIVE connection's, carried by its connection at the connection's stored version.
     */
    private Optional<LoginConnection> candidate(Connection c, String tenantId, String productCode, boolean lock)
            throws SQLException {
        List<LoginConnection> rows = all(c, tenantId, productCode, lock);
        Optional<LoginConnection> current = rows.stream()
                .filter(r -> r.status() == IdentityConnectionStatus.ACTIVE).findFirst();
        try (PreparedStatement ps = c.prepareStatement("select " + COLUMNS + " from idn_login_connection_history "
                + "where tenant_id = ? and product_code = ? and status = 'ACTIVE' order by history_id desc")) {
            ps.setString(1, tenantId);
            ps.setString(2, productCode);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    LoginConnection h = row(rs);
                    if (current.isPresent() && ConnectionValues.same(h, current.get())) continue;
                    LoginConnection now = rows.stream().filter(r -> r.connectionId().equals(h.connectionId()))
                            .findFirst().orElse(null);
                    if (now == null) continue;
                    return Optional.of(new LoginConnection(now.connectionId(), now.tenantId(), now.productCode(),
                            h.providerId(), h.providerType(), h.issuer(), h.browserClientId(), h.apiAudience(),
                            h.secretReference(), now.status(), now.configurationVersion()));
                }
            }
        }
        return Optional.empty();
    }

    private static List<LoginConnection> all(Connection c, String tenantId, String productCode, boolean lock)
            throws SQLException {
        List<LoginConnection> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement("select " + COLUMNS + " from idn_login_connection "
                + "where tenant_id = ? and product_code = ? order by created_at, connection_id"
                + (lock ? " for update" : ""))) {
            ps.setString(1, tenantId);
            ps.setString(2, productCode);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) out.add(row(rs));
            }
        }
        return List.copyOf(out);
    }

    private static Optional<LoginConnection> lock(Connection c, UUID id) throws SQLException {
        try (PreparedStatement lock = c.prepareStatement("select " + COLUMNS + " from idn_login_connection "
                + "where connection_id = ? for update")) {
            lock.setObject(1, id);
            return one(lock);
        }
    }

    private static void write(Connection c, LoginConnection next) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("update idn_login_connection set provider_id = ?, "
                + "provider_type = ?, issuer_uri = ?, browser_client_id = ?, api_audience = ?, secret_reference = ?, "
                + "status = ?, configuration_version = ?, updated_at = now() where connection_id = ?")) {
            ps.setString(1, next.providerId());
            ps.setString(2, next.providerType().name());
            ps.setString(3, next.issuer().toString());
            ps.setString(4, next.browserClientId());
            ps.setString(5, next.apiAudience());
            ps.setString(6, next.secretReference());
            ps.setString(7, next.status().name());
            ps.setLong(8, next.configurationVersion());
            ps.setObject(9, next.connectionId());
            ps.executeUpdate();
        }
    }

    private static LoginConnection with(LoginConnection c, IdentityConnectionStatus status, long version) {
        return new LoginConnection(c.connectionId(), c.tenantId(), c.productCode(), c.providerId(), c.providerType(),
                c.issuer(), c.browserClientId(), c.apiAudience(), c.secretReference(), status, version);
    }

    private static void requireChange(ChangeSource source, String changedBy) {
        Objects.requireNonNull(source, "source");
        if (changedBy == null || changedBy.isBlank()) throw new IllegalArgumentException("changedBy is required");
    }

    private static void requireCustomer(Connection c, String tenantId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("select 1 from idn_customer where tenant_id = ? for update")) {
            ps.setString(1, tenantId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) throw new IllegalStateException("customer " + tenantId + " is not stored");
            }
        }
    }

    /**
     * One customer per key: an ACTIVE connection's provider ID, issuer and API audience for the product are no other
     * customer's ACTIVE ones. Under a transaction-scoped advisory lock on the (normalised) key, so two customers' writes
     * on one key run one after the other and the second sees the first; that holds under READ COMMITTED (and
     * SERIALIZABLE fails one of them), so a write under REPEATABLE READ is refused.
     */
    private static void requireKeyFree(Connection c, LoginConnection conn) throws SQLException {
        if (conn.status() != IdentityConnectionStatus.ACTIVE) return;
        try (PreparedStatement ps = c.prepareStatement("select pg_advisory_xact_lock(hashtextextended(?, 0))")) {
            ps.setString(1, "idn_login_connection_key|" + conn.productCode() + "|" + conn.providerId() + "|"
                    + issuerKey(conn.issuer().toString()) + "|" + conn.apiAudience());
            ps.execute();
        }
        // Under REPEATABLE READ the check could read a snapshot taken before the lock and miss the other customer's
        // write; READ COMMITTED sees it, and SERIALIZABLE fails one of the two. Anything else is refused.
        try (PreparedStatement ps = c.prepareStatement("select current_setting('transaction_isolation')");
             ResultSet rs = ps.executeQuery()) {
            rs.next();
            String isolation = rs.getString(1);
            if (!isolation.equals("read committed") && !isolation.equals("serializable")) {
                throw new IllegalStateException("an ACTIVE login connection is written only under READ COMMITTED or "
                        + "SERIALIZABLE, not " + isolation);
            }
        }
        if (otherCustomerHasKey(c, conn)) {
            throw new IllegalStateException("another customer's ACTIVE login connection for " + conn.productCode()
                    + " has this provider, issuer and API audience");
        }
    }

    /** Another customer's ACTIVE connection for the product has the connection's provider, audience and issuer. */
    private static boolean otherCustomerHasKey(Connection c, LoginConnection conn) throws SQLException {
        String issuer = issuerKey(conn.issuer().toString());
        try (PreparedStatement ps = c.prepareStatement("select issuer_uri from idn_login_connection "
                + "where status = 'ACTIVE' and product_code = ? and provider_id = ? and api_audience = ? "
                + "and tenant_id <> ?")) {
            ps.setString(1, conn.productCode());
            ps.setString(2, conn.providerId());
            ps.setString(3, conn.apiAudience());
            ps.setString(4, conn.tenantId());
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    if (issuerKey(rs.getString(1)).equals(issuer)) return true;
                }
            }
        }
        return false;
    }

    /**
     * The issuer as the one-customer-per-key rule compares it: scheme and host in lower case, the default port dropped,
     * trailing slashes ignored; the path keeps its case (another path is another issuer).
     */
    private static String issuerKey(String issuer) {
        java.net.URI u;
        try {
            u = java.net.URI.create(issuer);
        } catch (IllegalArgumentException e) {
            return issuer;
        }
        String scheme = u.getScheme() == null ? "" : u.getScheme().toLowerCase(java.util.Locale.ROOT);
        String host = u.getHost() == null ? "" : u.getHost().toLowerCase(java.util.Locale.ROOT);
        int port = u.getPort();
        if (port == 443 && scheme.equals("https") || port == 80 && scheme.equals("http")) port = -1;
        String path = u.getRawPath() == null ? "" : u.getRawPath();
        while (path.endsWith("/")) path = path.substring(0, path.length() - 1);
        return scheme + "://" + host + (port == -1 ? "" : ":" + port) + path;
    }

    /** At most one ACTIVE, and at most one DRAFT or VALIDATED, per customer and product. */
    private static void requireNoOther(Connection c, LoginConnection conn) throws SQLException {
        String statuses = switch (conn.status()) {
            case ACTIVE -> "('ACTIVE')";
            case DRAFT, VALIDATED -> "('DRAFT', 'VALIDATED')";
            case DISABLED -> null;
        };
        if (statuses == null) return;
        try (PreparedStatement ps = c.prepareStatement("select status from idn_login_connection where tenant_id = ? "
                + "and product_code = ? and status in " + statuses + " and connection_id <> ?")) {
            ps.setString(1, conn.tenantId());
            ps.setString(2, conn.productCode());
            ps.setObject(3, conn.connectionId());
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    throw new IllegalStateException("customer " + conn.tenantId() + " already has "
                            + (conn.status() == IdentityConnectionStatus.ACTIVE ? "an ACTIVE" : "a DRAFT or VALIDATED")
                            + " login connection for " + conn.productCode());
                }
            }
        }
    }

    private static void history(Connection c, LoginConnection conn, ChangeSource source, String changedBy)
            throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("insert into idn_login_connection_history (" + COLUMNS
                + ", change_source, changed_by) values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")) {
            bind(ps, conn);
            ps.setString(12, source.name());
            ps.setString(13, changedBy);
            ps.executeUpdate();
        }
    }

    private static void bind(PreparedStatement ps, LoginConnection conn) throws SQLException {
        ps.setObject(1, conn.connectionId());
        ps.setString(2, conn.tenantId());
        ps.setString(3, conn.productCode());
        ps.setString(4, conn.providerId());
        ps.setString(5, conn.providerType().name());
        ps.setString(6, conn.issuer().toString());
        ps.setString(7, conn.browserClientId());
        ps.setString(8, conn.apiAudience());
        ps.setString(9, conn.secretReference());
        ps.setString(10, conn.status().name());
        ps.setLong(11, conn.configurationVersion());
    }

    private static Optional<LoginConnection> read(Connection c, UUID connectionId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "select " + COLUMNS + " from idn_login_connection where connection_id = ?")) {
            ps.setObject(1, connectionId);
            return one(ps);
        }
    }

    private static Optional<LoginConnection> one(PreparedStatement ps) throws SQLException {
        try (ResultSet rs = ps.executeQuery()) {
            if (!rs.next()) return Optional.empty();
            return Optional.of(row(rs));
        }
    }

    private static LoginConnection row(ResultSet rs) throws SQLException {
        return new LoginConnection(rs.getObject("connection_id", UUID.class), rs.getString("tenant_id"),
                rs.getString("product_code"), rs.getString("provider_id"),
                IdentityProviderType.valueOf(rs.getString("provider_type")), URI.create(rs.getString("issuer_uri")),
                rs.getString("browser_client_id"), rs.getString("api_audience"), rs.getString("secret_reference"),
                IdentityConnectionStatus.valueOf(rs.getString("status")), rs.getLong("configuration_version"));
    }
}
