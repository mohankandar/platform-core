package com.documentplatform.identity.signin;

import com.documentplatform.identity.signin.TestReport.Code;
import com.documentplatform.identity.signin.internal.DirectorySocketFactory;

import javax.naming.AuthenticationException;
import javax.naming.Context;
import javax.naming.NameNotFoundException;
import javax.naming.NamingEnumeration;
import javax.naming.NamingException;
import javax.naming.PartialResultException;
import javax.naming.SizeLimitExceededException;
import javax.naming.directory.Attribute;
import javax.naming.directory.Attributes;
import javax.naming.directory.SearchControls;
import javax.naming.directory.SearchResult;
import javax.naming.ldap.InitialLdapContext;
import javax.naming.ldap.LdapContext;
import javax.naming.ldap.LdapName;
import javax.naming.ldap.StartTlsRequest;
import javax.naming.ldap.StartTlsResponse;
import javax.net.ssl.SSLException;
import java.io.IOException;
import java.net.SocketTimeoutException;
import java.security.cert.CertificateException;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Deque;
import java.util.HashSet;
import java.util.Hashtable;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

/**
 * The test sign-in of an LDAP directory (for example Active Directory): before a connection is used, the IT Admin
 * proves that the directory answers and finds people the way the connection says. The checks, in order; the first
 * failure ends the test with its own {@link Code}:
 * <ol>
 *   <li>TLS: ldaps, or ldap with StartTLS before the bind; plain ldap only on this machine for a local test.</li>
 *   <li>The connection through the {@link DirectorySockets} (the installation's outbound rules), within the connect
 *       timeout; every answer within the read timeout.</li>
 *   <li>The server's certificate trusted and issued to the configured name.</li>
 *   <li>The service account's bind.</li>
 *   <li>Exactly one user for the filter with the test user's name (escaped).</li>
 *   <li>The user's groups read (from an attribute or a search; groups of groups only when asked). None is a pass
 *       with the note {@code NO_GROUPS}.</li>
 * </ol>
 * Referrals are never followed, and nothing is stored. The password is used for the one bind and never kept, logged
 * or shown; reports hold counts only, never a name, DN, address or group.
 */
public final class LdapTestSignIn {

    public static final Duration DEFAULT_CONNECT_TIMEOUT = Duration.ofSeconds(10);
    public static final Duration DEFAULT_READ_TIMEOUT = Duration.ofSeconds(15);
    /** The note when the user is in no group. */
    public static final String NO_GROUPS = "NO_GROUPS";

    private static final String TIMED_OUT = "LDAP response read timed out";

    private final DirectorySockets sockets;
    private final Duration connectTimeout;
    private final Duration readTimeout;

    public LdapTestSignIn(DirectorySockets sockets) {
        this(sockets, DEFAULT_CONNECT_TIMEOUT, DEFAULT_READ_TIMEOUT);
    }

    public LdapTestSignIn(DirectorySockets sockets, Duration connectTimeout, Duration readTimeout) {
        this.sockets = Objects.requireNonNull(sockets, "sockets");
        this.connectTimeout = positive(connectTimeout, "connectTimeout");
        this.readTimeout = positive(readTimeout, "readTimeout");
    }

    /** Runs the test; plain ldap is refused. */
    public TestReport test(LdapTarget target, char[] bindPassword) {
        return test(target, bindPassword, false);
    }

    /**
     * Runs the test.
     *
     * @param bindPassword the service account's password, used for the one bind; the caller's array is left as it is
     *                     (the caller wipes it)
     * @param localTest    the directory is an allowed local test server (on this machine under a development
     *                     licence; the caller checked it as {@link LocalTestIssuers} does)
     */
    public TestReport test(LdapTarget target, char[] bindPassword, boolean localTest) {
        Objects.requireNonNull(target, "target");
        Objects.requireNonNull(bindPassword, "bindPassword");
        if (target.security() == LdapTarget.Security.PLAIN && !(localTest
                && LocalTestIssuers.LOOPBACK_HOSTS.contains(target.host().toLowerCase(Locale.ROOT)))) {
            return fail(Code.IDN_TEST_LDAP_TLS_REQUIRED, "The directory connection has no TLS. Use ldaps, or ldap "
                    + "with StartTLS.", null);
        }
        if (bindPassword.length == 0) {
            return fail(Code.IDN_TEST_LDAP_BIND_REFUSED, "The service account's password is empty (an empty password "
                    + "is an anonymous bind, refused).", null);
        }
        char[] password = bindPassword.clone();
        DirectorySocketFactory.Call call = new DirectorySocketFactory.Call(sockets,
                target.security() == LdapTarget.Security.LDAPS, connectTimeout, readTimeout);
        LdapContext ctx = null;
        StartTlsResponse startTls = null;
        String stage = "connect";
        try {
            Hashtable<String, Object> env = environment(target);
            if (target.security() != LdapTarget.Security.START_TLS) bindSettings(env, target, password);
            ctx = DirectorySocketFactory.with(call, () -> new InitialLdapContext(env, null));
            if (target.security() == LdapTarget.Security.START_TLS) {
                stage = "starttls";
                try {
                    startTls = (StartTlsResponse) ctx.extendedOperation(new StartTlsRequest());
                } catch (NamingException e) {
                    TestReport timeout = timeout(e);
                    if (timeout != null) return timeout;
                    return fail(Code.IDN_TEST_LDAP_TLS_REQUIRED, "The directory server does not offer StartTLS. Use "
                            + "ldaps, or turn StartTLS on at the server.", null);
                }
                startTls.negotiate(call.startTls());
                stage = "bind";
                ctx.addToEnvironment(Context.SECURITY_AUTHENTICATION, "simple");
                ctx.addToEnvironment(Context.SECURITY_PRINCIPAL, target.bindDn());
                ctx.addToEnvironment(Context.SECURITY_CREDENTIALS, password);
                ctx.getAttributes("", new String[]{"1.1"});
            }

            stage = "user";
            LdapTarget.Groups groups = target.groups();
            SearchControls users = new SearchControls(SearchControls.SUBTREE_SCOPE, 2, timeLimit(),
                    groups.attributeName() == null ? new String[]{"1.1"} : new String[]{groups.attributeName()},
                    false, false);
            List<SearchResult> found = new ArrayList<>();
            boolean more = false;
            try {
                NamingEnumeration<SearchResult> r = ctx.search(new LdapName(target.baseDn()), target.userFilter(),
                        new Object[]{target.testUser()}, users);
                while (r.hasMore()) found.add(r.next());
            } catch (SizeLimitExceededException e) {
                more = true;
            } catch (PartialResultException e) {
                // a referral, not followed: what was found here counts
            } catch (NameNotFoundException e) {
                return fail(Code.IDN_TEST_LDAP_USER_NOT_FOUND, "The user search's base DN is not in the directory.",
                        null);
            }
            if (found.isEmpty()) {
                return fail(Code.IDN_TEST_LDAP_USER_NOT_FOUND, "No user matches the user filter for the test user. "
                        + "Check the base DN, the filter and the test user's name.", null);
            }
            if (more || found.size() > 1) {
                return fail(Code.IDN_TEST_LDAP_USER_NOT_UNIQUE, "More than one user matches the user filter for the "
                        + "test user. Use a filter on an attribute that is unique, such as the sign-in name.", null);
            }

            stage = "groups";
            SearchResult user = found.getFirst();
            int[] counted;
            try {
                counted = countGroups(ctx, user, groups);
            } catch (NamingException e) {
                TestReport other = classify(e, stage);
                if (other != null) return other;
                return fail(Code.IDN_TEST_LDAP_GROUPS_UNREADABLE, "The user's groups could not be read. Check the "
                        + "group settings and that the service account may read them.", null);
            }
            String how = switch (target.security()) {
                case LDAPS -> "over ldaps";
                case START_TLS -> "with StartTLS";
                case PLAIN -> "without TLS (local test only)";
            };
            String groupsText = counted[0] + " group(s)" + (groups.isNested() ? " including groups of groups, "
                    + counted[1] + " level(s)" : "");
            String checked = target.security() == LdapTarget.Security.PLAIN ? "" : ", certificate and name checked";
            return new TestReport(null, "The directory fits the connection: connected " + how + checked
                    + ", bound as the service account, found exactly one user and read " + groupsText + ".",
                    counted[0] == 0 ? NO_GROUPS : null, false);
        } catch (NamingException | IOException | RuntimeException e) {
            TestReport r = classify(e, stage);
            return r != null ? r : fail(Code.IDN_TEST_LDAP_UNREACHABLE, "The directory server could not be reached "
                    + "or answered unexpectedly.", "CANT_CONNECT");
        } finally {
            Arrays.fill(password, '\0');
            if (startTls != null) {
                try {
                    startTls.close();
                } catch (IOException ignored) {
                    // closing only
                }
            }
            if (ctx != null) {
                try {
                    ctx.close();
                } catch (NamingException ignored) {
                    // closing only
                }
            }
        }
    }

    Hashtable<String, Object> environment(LdapTarget t) {
        Hashtable<String, Object> env = new Hashtable<>();
        env.put(Context.INITIAL_CONTEXT_FACTORY, "com.sun.jndi.ldap.LdapCtxFactory");
        String scheme = t.security() == LdapTarget.Security.LDAPS ? "ldaps://" : "ldap://";
        env.put(Context.PROVIDER_URL, scheme + t.host() + ":" + t.port());
        env.put("java.naming.ldap.factory.socket", DirectorySocketFactory.class.getName());
        env.put(Context.REFERRAL, "ignore");
        env.put("java.naming.ldap.version", "3");
        env.put("java.naming.ldap.derefAliases", "never");
        env.put("com.sun.jndi.ldap.connect.pool", "false");
        env.put("com.sun.jndi.ldap.read.timeout", Long.toString(readTimeout.toMillis()));
        // Never com.sun.jndi.ldap.connect.timeout: with it JNDI asks the factory for an unconnected socket and
        // connects it itself, past DirectorySockets. The connect timeout comes from DirectorySockets.open.
        env.put(Context.SECURITY_AUTHENTICATION, "none");
        return env;
    }

    private static void bindSettings(Hashtable<String, Object> env, LdapTarget t, char[] password) {
        env.put(Context.SECURITY_AUTHENTICATION, "simple");
        env.put(Context.SECURITY_PRINCIPAL, t.bindDn());
        env.put(Context.SECURITY_CREDENTIALS, password);
    }

    private int timeLimit() {
        return (int) Math.min(Integer.MAX_VALUE, readTimeout.toMillis());
    }

    /** {count, levels}: the distinct groups and how many levels were read. */
    private int[] countGroups(LdapContext ctx, SearchResult user, LdapTarget.Groups g) throws NamingException {
        Set<LdapName> seen = new HashSet<>();
        Deque<LdapName> level = new ArrayDeque<>();
        if (g.attributeName() != null) {
            level.addAll(names(user.getAttributes().get(g.attributeName())));
        } else {
            level.addAll(searchGroups(ctx, g, user.getNameInNamespace()));
        }
        int levels = 0;
        while (!level.isEmpty() && levels < LdapTarget.Groups.MAX_DEPTH && seen.size() < LdapTarget.Groups.MAX_GROUPS) {
            levels++;
            Deque<LdapName> next = new ArrayDeque<>();
            for (LdapName group : level) {
                if (seen.size() >= LdapTarget.Groups.MAX_GROUPS) break;
                if (!seen.add(group) || !g.isNested()) continue;
                if (g.attributeName() != null) {
                    Attributes a;
                    try {
                        a = ctx.getAttributes(group, new String[]{g.attributeName()});
                    } catch (NameNotFoundException e) {
                        continue;
                    }
                    next.addAll(names(a.get(g.attributeName())));
                } else {
                    next.addAll(searchGroups(ctx, g, group.toString()));
                }
            }
            if (!g.isNested()) break;
            next.removeIf(seen::contains);
            level = next;
        }
        return new int[]{seen.size(), levels};
    }

    private List<LdapName> searchGroups(LdapContext ctx, LdapTarget.Groups g, String memberDn)
            throws NamingException {
        SearchControls sc = new SearchControls(SearchControls.SUBTREE_SCOPE, LdapTarget.Groups.MAX_GROUPS, timeLimit(),
                new String[]{"1.1"}, false, false);
        List<LdapName> out = new ArrayList<>();
        try {
            NamingEnumeration<SearchResult> r = ctx.search(new LdapName(g.searchBase()), g.searchFilter(),
                    new Object[]{memberDn}, sc);
            while (r.hasMore()) out.add(new LdapName(r.next().getNameInNamespace()));
        } catch (SizeLimitExceededException | PartialResultException e) {
            // at the limit, or a referral that is not followed: what was found counts
        }
        return out;
    }

    private static Collection<LdapName> names(Attribute a) throws NamingException {
        List<LdapName> out = new ArrayList<>();
        if (a == null) return out;
        NamingEnumeration<?> values = a.getAll();
        while (values.hasMore()) {
            Object v = values.next();
            if (v instanceof String s) {
                try {
                    out.add(new LdapName(s));
                } catch (NamingException | IllegalArgumentException e) {
                    // a value that is not a DN is not a group
                }
            }
        }
        return out;
    }

    private static TestReport timeout(Throwable e) {
        for (Throwable t : chain(e)) {
            if (t instanceof SocketTimeoutException || (t instanceof NamingException && t.getMessage() != null
                    && t.getMessage().startsWith(TIMED_OUT))) {
                return fail(Code.IDN_TEST_LDAP_TIMEOUT, "The directory server did not answer in time.", null);
            }
        }
        return null;
    }

    /** The report for a failure, or null when it is none of the known kinds. */
    private static TestReport classify(Throwable e, String stage) {
        List<Throwable> chain = chain(e);
        for (Throwable t : chain) {
            if (t instanceof DirectorySockets.Refused r) {
                if ("OUT_TIMEOUT".equals(r.reason())) {
                    return fail(Code.IDN_TEST_LDAP_TIMEOUT, "The directory server did not answer in time.", null);
                }
                return fail(Code.IDN_TEST_LDAP_UNREACHABLE, "The connection to the directory server failed under "
                        + "the installation's outbound settings (" + r.reason() + "). Check its name and port, and "
                        + "platform.outbound.*.", r.reason());
            }
        }
        for (Throwable t : chain) {
            if (t instanceof SSLException || t instanceof CertificateException) {
                return fail(Code.IDN_TEST_LDAP_CERTIFICATE_REFUSED, "The directory server's certificate was refused: "
                        + "it is not trusted, or not issued to the configured name.", null);
            }
        }
        TestReport timeout = timeout(e);
        if (timeout != null) return timeout;
        for (Throwable t : chain) {
            if (t instanceof AuthenticationException) {
                return fail(Code.IDN_TEST_LDAP_BIND_REFUSED, "The directory refused the service account's bind. "
                        + "Check the bind DN and its password.", null);
            }
        }
        if ("connect".equals(stage) || "starttls".equals(stage)) {
            for (Throwable t : chain) {
                if (t instanceof IOException) {
                    return fail(Code.IDN_TEST_LDAP_UNREACHABLE, "The directory server could not be reached. Check "
                            + "its name and port, and that this server may reach it.", "CANT_CONNECT");
                }
            }
        }
        return null;
    }

    private static List<Throwable> chain(Throwable e) {
        List<Throwable> out = new ArrayList<>();
        Set<Throwable> seen = java.util.Collections.newSetFromMap(new IdentityHashMap<>());
        Throwable t = e;
        while (t != null && out.size() < 16 && seen.add(t)) {
            out.add(t);
            Throwable next = t instanceof NamingException n && n.getRootCause() != null ? n.getRootCause()
                    : t.getCause();
            t = next;
        }
        return out;
    }

    private static TestReport fail(Code code, String message, String reason) {
        return TestReport.fail(code, message, reason, false);
    }

    private static Duration positive(Duration d, String name) {
        Objects.requireNonNull(d, name);
        if (d.isNegative() || d.isZero()) throw new IllegalArgumentException(name + " must be positive.");
        return d;
    }
}
