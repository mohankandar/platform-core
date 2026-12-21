package com.documentplatform.identity.signin;

import java.util.Objects;
import java.util.regex.Pattern;

/**
 * What an LDAP test sign-in checks: the directory server (ldaps, or ldap with StartTLS; plain ldap only on this
 * machine for a local test), the service account's bind DN, where and how the test user is found (a filter with one
 * {@code {0}}, which is the test user's name, escaped), and where the user's groups come from.
 */
public final class LdapTarget {

    /** How the connection is secured. */
    public enum Security {
        /** TLS from the first byte ({@code ldaps://}, usually port 636). */
        LDAPS,
        /** Plain ldap, then StartTLS before the bind (usually port 389). */
        START_TLS,
        /** No TLS: only on this machine, for a local test directory under a development licence. */
        PLAIN
    }

    private static final Pattern PLACEHOLDER = Pattern.compile("\\{(\\d+)}");

    private final Security security;
    private final String host;
    private final int port;
    private final String bindDn;
    private final String baseDn;
    private final String userFilter;
    private final String testUser;
    private final Groups groups;

    private LdapTarget(Security security, String host, int port, String bindDn, String baseDn, String userFilter,
                       String testUser, Groups groups) {
        this.security = Objects.requireNonNull(security, "security");
        this.host = required(host, "host");
        if (port < 1 || port > 65535) throw new IllegalArgumentException("port is not 1-65535.");
        this.port = port;
        this.bindDn = required(bindDn, "bindDn");
        this.baseDn = required(baseDn, "baseDn");
        this.userFilter = oneArgument(userFilter, "userFilter");
        this.testUser = required(testUser, "testUser");
        this.groups = Objects.requireNonNull(groups, "groups");
    }

    public static LdapTarget ldaps(String host, int port, String bindDn, String baseDn, String userFilter,
                                   String testUser, Groups groups) {
        return new LdapTarget(Security.LDAPS, host, port, bindDn, baseDn, userFilter, testUser, groups);
    }

    public static LdapTarget startTls(String host, int port, String bindDn, String baseDn, String userFilter,
                                      String testUser, Groups groups) {
        return new LdapTarget(Security.START_TLS, host, port, bindDn, baseDn, userFilter, testUser, groups);
    }

    /** Plain ldap: the test refuses it unless the host is this machine and the test is a local one. */
    public static LdapTarget plain(String host, int port, String bindDn, String baseDn, String userFilter,
                                   String testUser, Groups groups) {
        return new LdapTarget(Security.PLAIN, host, port, bindDn, baseDn, userFilter, testUser, groups);
    }

    public LdapTarget withTestUser(String user) {
        return new LdapTarget(security, host, port, bindDn, baseDn, userFilter, user, groups);
    }

    public LdapTarget withGroups(Groups g) {
        return new LdapTarget(security, host, port, bindDn, baseDn, userFilter, testUser, g);
    }

    public Security security() {
        return security;
    }

    public String host() {
        return host;
    }

    public int port() {
        return port;
    }

    public String bindDn() {
        return bindDn;
    }

    public String baseDn() {
        return baseDn;
    }

    public String userFilter() {
        return userFilter;
    }

    public String testUser() {
        return testUser;
    }

    public Groups groups() {
        return groups;
    }

    /** Never the names: the security, the port and how groups are read. */
    @Override
    public String toString() {
        return "LdapTarget[" + security + ", port " + port + ", groups " + groups + "]";
    }

    /**
     * Where a user's groups come from: an attribute of the user's entry holding the groups' DNs (for example
     * {@code memberOf}), or a search for the groups whose filter names the user's DN as {@code {0}} (for example
     * {@code (member={0})}). {@link #nested()} also counts the groups those groups are in, step by step (at most
     * {@link #MAX_DEPTH} levels and {@link #MAX_GROUPS} groups), which works on any directory.
     */
    public static final class Groups {

        public static final int MAX_DEPTH = 10;
        public static final int MAX_GROUPS = 1000;

        private final String attribute;
        private final String searchBase;
        private final String searchFilter;
        private final boolean nested;

        private Groups(String attribute, String searchBase, String searchFilter, boolean nested) {
            this.attribute = attribute;
            this.searchBase = searchBase;
            this.searchFilter = searchFilter;
            this.nested = nested;
        }

        public static Groups attribute(String name) {
            return new Groups(required(name, "attribute"), null, null, false);
        }

        public static Groups search(String baseDn, String filter) {
            return new Groups(null, required(baseDn, "baseDn"), oneArgument(filter, "filter"), false);
        }

        /** The same, also counting groups of groups. */
        public Groups nested() {
            return new Groups(attribute, searchBase, searchFilter, true);
        }

        /** The attribute, or null for a group search. */
        public String attributeName() {
            return attribute;
        }

        public String searchBase() {
            return searchBase;
        }

        public String searchFilter() {
            return searchFilter;
        }

        public boolean isNested() {
            return nested;
        }

        @Override
        public String toString() {
            return (attribute != null ? "by attribute" : "by search") + (nested ? ", nested" : "");
        }
    }

    private static String required(String value, String name) {
        Objects.requireNonNull(value, name);
        if (value.isBlank()) throw new IllegalArgumentException(name + " is empty.");
        return value;
    }

    /** A filter in parentheses with exactly one {@code {0}} and no other placeholder. */
    private static String oneArgument(String filter, String name) {
        required(filter, name);
        var m = PLACEHOLDER.matcher(filter);
        int count = 0;
        while (m.find()) {
            if (!"0".equals(m.group(1))) throw new IllegalArgumentException(name + " may only use {0}.");
            count++;
        }
        if (count != 1) throw new IllegalArgumentException(name + " must name {0} exactly once.");
        if (!filter.startsWith("(") || !filter.endsWith(")")) {
            throw new IllegalArgumentException(name + " is not an LDAP filter in parentheses.");
        }
        return filter;
    }
}
