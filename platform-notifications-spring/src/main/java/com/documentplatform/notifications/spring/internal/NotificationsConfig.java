package com.documentplatform.notifications.spring.internal;

import com.documentplatform.notifications.TenantId;
import java.util.LinkedHashSet;
import java.util.Set;
import com.documentplatform.notifications.AppLink;
import com.documentplatform.notifications.DestinationId;
import com.documentplatform.notifications.RetryPolicy;
import com.documentplatform.notifications.email.MailAuth;
import com.documentplatform.notifications.email.MailSecurity;
import com.documentplatform.notifications.email.MailServer;
import com.documentplatform.notifications.email.MicrosoftOAuth;
import com.documentplatform.notifications.secret.SecretRef;
import com.documentplatform.notifications.webhook.WebhookOptions;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

import com.documentplatform.notifications.spring.NotificationsConfigException;
import com.documentplatform.notifications.spring.NotificationsProperties;

import static com.documentplatform.notifications.spring.NotificationsProperties.PREFIX;

/**
 * The checked install config: {@link NotificationsProperties} turned into the module's own types, or a
 * {@link NotificationsConfigException} listing every wrong value with its key. Values that may be secrets (anything
 * given as a secret reference, which someone may have filled with the secret itself) are never repeated in a message.
 *
 * <p>Internal (P041): a bean of notifications-spring that monitoring-spring reads for its mail check (P039); may change
 * in any release, not for apps.
 */
public record NotificationsConfig(Optional<MailServer> mail, Map<String, MailFor> mailServers, Map<DestinationId, SecretRef> teams,
                                  Map<DestinationId, SecretRef> slack, WebhookOptions webhookOptions,
                                  RetryPolicy retry, Duration lease, Duration retention, Duration tickInterval,
                                  Duration pollInterval, int batchSize, Optional<ApprovalLinksConfig> approvals,
                                  Map<String, MicrosoftOAuth> outboundSignIns, boolean webhooksViaOutbound,
                                  Map<String, OutboundMail> outboundMail, List<String> notes) {

    /**
     * A mail server whose connection follows platform.outbound.*, with whether it may be on port 25.
     *
     * @param setting the setting's name, {@code mail} or {@code mail-servers.<name>}
     */
    public record OutboundMail(String setting, MailServer server, boolean allowPort25) {
    }

    /** The outbound settings of this server's connection, if its setting says via-outbound. */
    public Optional<OutboundMail> outboundMail(MailServer server) {
        for (OutboundMail m : outboundMail.values()) {
            if (m.server() == server) return Optional.of(m);
        }
        return Optional.empty();
    }

    /**
     * P059: the Microsoft sign-ins whose token requests go through platform-outbound, by the setting's name
     * ({@code mail} or {@code mail-servers.<name>}).
     */
    public boolean viaOutbound(MicrosoftOAuth oauth) {
        return outboundSignIns.containsValue(oauth);
    }

    /** Whether any setting asks for platform-outbound. */
    public boolean anyViaOutbound() {
        return webhooksViaOutbound || !outboundSignIns.isEmpty() || !outboundMail.isEmpty();
    }

    /** A further mail server and what it serves; an empty set means every one. */
    public record MailFor(MailServer server, Set<TenantId> tenants, Set<DestinationId> destinations) {
        public MailFor {
            tenants = Set.copyOf(tenants);
            destinations = Set.copyOf(destinations);
        }
    }

    /** The server of a message: naming its tenant and destination, else its tenant, else its destination, else mail. */
    public Optional<MailServer> mailServer(TenantId tenant, DestinationId destination) {
        MailServer byTenant = null;
        MailServer byDestination = null;
        for (MailFor m : mailServers.values()) {
            boolean t = m.tenants.contains(tenant);
            boolean d = m.destinations.contains(destination);
            if (t && d) {
                return Optional.of(m.server);
            }
            if (t && m.destinations.isEmpty()) {
                byTenant = m.server;
            }
            if (d && m.tenants.isEmpty()) {
                byDestination = m.server;
            }
        }
        return byTenant != null ? Optional.of(byTenant) : byDestination != null ? Optional.of(byDestination) : mail;
    }

    /** Whether any mail server is configured. */
    public boolean anyMail() {
        return mail.isPresent() || !mailServers.isEmpty();
    }

    /**
     * Approval links: the key's secret reference, the app's page path, and whether the recipient list may stand in for
     * a missing {@code ApproverCheck}.
     */
    public record ApprovalLinksConfig(SecretRef keySecret, AppLink pagePath, boolean recipientsAreApprovers) {
    }

    private static final Pattern HOST = Pattern.compile("[A-Za-z0-9.:\\[\\]_-]{1,253}");
    private static final Pattern ADDRESS = Pattern.compile("[^@\\s]+@[^@\\s]+");
    private static final Pattern ID = Pattern.compile("[A-Za-z0-9._-]{1,128}");
    private static final Duration SECOND = Duration.ofSeconds(1);
    private static final Duration FIVE_MINUTES = Duration.ofMinutes(5);
    private static final String REF_SHAPE = "not a valid secret reference (letters, digits and . _ : / -, no \"//\")";

    public NotificationsConfig {
        mailServers = java.util.Collections.unmodifiableMap(new LinkedHashMap<>(mailServers));
        outboundSignIns = java.util.Collections.unmodifiableMap(new LinkedHashMap<>(outboundSignIns));
        outboundMail = java.util.Collections.unmodifiableMap(new LinkedHashMap<>(outboundMail));
        notes = List.copyOf(notes);
        teams = Map.copyOf(teams);
        slack = Map.copyOf(slack);
    }

    /** Every destination id the config names, with its channel's name. */
    public Map<DestinationId, String> webhookDestinations() {
        Map<DestinationId, String> all = new LinkedHashMap<>();
        teams.keySet().stream().sorted((a, b) -> a.value().compareTo(b.value())).forEach(id -> all.put(id, "Teams"));
        slack.keySet().stream().sorted((a, b) -> a.value().compareTo(b.value())).forEach(id -> all.put(id, "Slack"));
        return all;
    }

    /** Checks the properties and builds the config. */
    public static NotificationsConfig from(NotificationsProperties p) {
        List<String> problems = new ArrayList<>();
        Optional<MailServer> mail = mail("mail", p.getMail(), problems);
        Map<String, MailFor> mailServers = mailServers(p.getMailServers(), problems);
        Map<DestinationId, SecretRef> teams = webhooks("teams", p.getTeams(), problems);
        Map<DestinationId, SecretRef> slack = webhooks("slack", p.getSlack(), problems);
        teams.keySet().stream().filter(slack::containsKey).forEach(id -> problems.add(PREFIX + ".slack." + id
                + ": the id is also used under " + PREFIX + ".teams; each destination id names one destination"));

        NotificationsProperties.Webhook w = p.getWebhook();
        boolean webhookOk = positive("webhook.connect-timeout", w.getConnectTimeout(), problems)
                & positive("webhook.request-timeout", w.getRequestTimeout(), problems);
        WebhookOptions webhookOptions = webhookOk
                ? WebhookOptions.DEFAULT.withTimeouts(w.getConnectTimeout(), w.getRequestTimeout()) : null;

        RetryPolicy retry = retry(p.getRetry(), problems);

        Duration lease = p.getLease();
        if (atLeast("lease", lease, SECOND, problems)) {
            Duration longest = Duration.ZERO;
            String which = null;
            if (mail.isPresent()) {
                longest = mail.get().connectTimeout().plus(mail.get().readTimeout());
                which = "mail.connect-timeout + mail.read-timeout";
            }
            for (Map.Entry<String, MailFor> e : mailServers.entrySet()) {
                Duration send = e.getValue().server().connectTimeout().plus(e.getValue().server().readTimeout());
                if (send.compareTo(longest) > 0) {
                    longest = send;
                    which = "mail-servers." + e.getKey() + ".connect-timeout + read-timeout";
                }
            }
            if (webhookOptions != null && !(teams.isEmpty() && slack.isEmpty())) {
                Duration hook = webhookOptions.connectTimeout().plus(webhookOptions.requestTimeout());
                if (hook.compareTo(longest) > 0) {
                    longest = hook;
                    which = "webhook.connect-timeout + webhook.request-timeout";
                }
            }
            if (which != null && lease.compareTo(longest) <= 0) {
                problems.add(PREFIX + ".lease: must be longer than the longest send (" + which + " = "
                        + longest.toSeconds() + "s), was " + lease.toSeconds() + "s; otherwise a slow send is taken "
                        + "for a stopped one and sent twice");
            }
        }
        Duration retention = p.getRetention();
        if (retention == null) {
            problems.add(PREFIX + ".retention: missing");
        } else if (retention.isNegative()) {
            problems.add(PREFIX + ".retention: must not be negative");
        }
        between("tick-interval", p.getTickInterval(), SECOND, FIVE_MINUTES, problems);
        between("sender.poll-interval", p.getSender().getPollInterval(), SECOND, FIVE_MINUTES, problems);
        int batch = p.getSender().getBatchSize();
        if (batch < 1 || batch > 1000) {
            problems.add(PREFIX + ".sender.batch-size: must be between 1 and 1000, was " + batch);
        }

        Optional<ApprovalLinksConfig> approvals = approvals(p.getApprovals(), problems);

        // P059 (LV-24.3 step 1): which calls follow platform.outbound.*
        Map<String, MicrosoftOAuth> outboundSignIns = new LinkedHashMap<>();
        Map<String, OutboundMail> outboundMail = new LinkedHashMap<>();
        List<String> notes = new ArrayList<>();
        viaOutbound("mail", p.getMail(), mail, outboundSignIns, outboundMail, problems);
        if (p.getMailServers() != null) {
            p.getMailServers().forEach((name, s) -> viaOutbound("mail-servers." + name, s,
                    Optional.ofNullable(mailServers.get(name)).map(MailFor::server), outboundSignIns, outboundMail,
                    problems));
        }
        mail.ifPresent(s -> clearLogin("mail", s, outboundMail.containsKey("mail"), notes));
        mailServers.forEach((name, f) -> clearLogin("mail-servers." + name, f.server(),
                outboundMail.containsKey("mail-servers." + name), notes));

        if (!problems.isEmpty()) {
            throw new NotificationsConfigException(problems);
        }
        return new NotificationsConfig(mail, mailServers, teams, slack, webhookOptions, retry, lease, retention,
                p.getTickInterval(), p.getSender().getPollInterval(), batch, approvals, outboundSignIns,
                w.isViaOutbound(), outboundMail, notes);
    }

    private static void viaOutbound(String name, NotificationsProperties.Mail m, Optional<MailServer> server,
                                    Map<String, MicrosoftOAuth> signIns, Map<String, OutboundMail> connections,
                                    List<String> problems) {
        if (m.isAllowPort25() && !m.isViaOutbound()) {
            problems.add(PREFIX + "." + name + ".allow-port-25: only with " + PREFIX + "." + name
                    + ".via-outbound=true (without it the connection does not follow the outbound settings)");
        }
        if (!m.isViaOutbound() || server.isEmpty()) {
            return;
        }
        if (server.get().oauth() != null) {
            signIns.put(name, server.get().oauth());
        }
        if (server.get().port() == 25 && !m.isAllowPort25()) {
            problems.add(PREFIX + "." + name + ".port: 25 (plain SMTP to a relay) through the outbound settings needs "
                    + PREFIX + "." + name + ".allow-port-25=true (on premises only); or use 587 with STARTTLS");
        }
        connections.put(name, new OutboundMail(name, server.get(), m.isAllowPort25()));
    }

    private static Optional<ApprovalLinksConfig> approvals(NotificationsProperties.Approvals a, List<String> problems) {
        String key = PREFIX + ".approvals.";
        boolean pathChanged = a.getLinkPath() != null && !a.getLinkPath().trim().equals("/approvals/link");
        if (blank(a.getLinkKeySecret())) {
            if (pathChanged) {
                problems.add(key + "link-key-secret: missing; approval links need the secret reference of the key "
                        + "that signs them (or remove " + key + "link-path)");
            }
            return Optional.empty();
        }
        SecretRef ref = ref(key + "link-key-secret", a.getLinkKeySecret(), "the approval link key", problems);
        AppLink path = null;
        try {
            path = AppLink.of(a.getLinkPath() == null ? "" : a.getLinkPath().trim());
        } catch (RuntimeException e) {
            problems.add(key + "link-path: must be a path in the app such as /approvals/link (letters, digits and "
                    + "/ _ . -, no query string)");
        }
        return ref == null || path == null ? Optional.empty() : Optional.of(new ApprovalLinksConfig(ref, path,
                a.isRecipientsAreApprovers()));
    }

    private static Map<String, MailFor> mailServers(Map<String, NotificationsProperties.MailServerSettings> config,
                                                    List<String> problems) {
        Map<String, MailFor> out = new LinkedHashMap<>();
        if (config == null) {
            return out;
        }
        Map<String, String> served = new LinkedHashMap<>();
        for (Map.Entry<String, NotificationsProperties.MailServerSettings> e : config.entrySet()) {
            String name = e.getKey();
            if (name == null || !ID.matcher(name).matches()) {
                problems.add(PREFIX + ".mail-servers: a server's name has letters, digits, '.', '_' and '-', at most 128");
                continue;
            }
            String key = PREFIX + ".mail-servers." + name;
            NotificationsProperties.MailServerSettings s = e.getValue();
            int before = problems.size();
            Set<TenantId> tenants = new LinkedHashSet<>();
            ids(key + ".tenants", "a tenant ID", s.getTenants(), problems).forEach(v -> tenants.add(TenantId.of(v)));
            Set<DestinationId> destinations = new LinkedHashSet<>();
            ids(key + ".destinations", "a destination ID", s.getDestinations(), problems)
                    .forEach(v -> destinations.add(DestinationId.of(v)));
            if (problems.size() == before && tenants.isEmpty() && destinations.isEmpty()) {
                problems.add(key + ": give tenants, destinations or both (which messages it sends); the server for all "
                        + "others is " + PREFIX + ".mail.*");
            }
            for (String t : tenants.isEmpty() ? List.of("*") : tenants.stream().map(TenantId::value).toList()) {
                for (String d : destinations.isEmpty() ? List.of("*")
                        : destinations.stream().map(DestinationId::value).toList()) {
                    String other = served.putIfAbsent(t + "/" + d, key);
                    if (other != null && problems.size() == before) {
                        problems.add(key + ": serves the same tenant and destination as " + other);
                    }
                }
            }
            Optional<MailServer> server = mail("mail-servers." + name, s, problems);
            if (problems.size() == before && server.isEmpty()) {
                problems.add(key + ".host: missing; give the mail server's host name");
            }
            server.ifPresent(m -> out.put(name, new MailFor(m, tenants, destinations)));
        }
        return out;
    }

    private static List<String> ids(String key, String what, List<String> values, List<String> problems) {
        List<String> out = new ArrayList<>();
        for (String v : values == null ? List.<String>of() : values) {
            if (v == null || !ID.matcher(v.trim()).matches()) {
                problems.add(key + ": not " + what + " (letters, digits, '.', '_' and '-', at most 128 characters)");
            } else {
                out.add(v.trim());
            }
        }
        return out;
    }

    private static Optional<MailServer> mail(String name, NotificationsProperties.Mail m, List<String> problems) {
        String key = PREFIX + "." + name + ".";
        NotificationsProperties.Oauth o = m.getOauth();
        boolean authSet = m.getAuth() != null && !m.getAuth().trim().equalsIgnoreCase(MailAuth.PASSWORD.name());
        boolean anySet = m.getHost() != null || m.getPort() != null || m.getUsername() != null
                || m.getPasswordSecret() != null || m.getFromAddress() != null || m.getFromName() != null
                || authSet || oauthSet(o);
        if (!anySet) {
            return Optional.empty();
        }
        int before = problems.size();
        MailAuth auth = null;
        try {
            auth = MailAuth.valueOf(m.getAuth() == null ? "" : m.getAuth().trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            problems.add(key + "auth: must be PASSWORD (user name and password, or a relay) or OAUTH2_MICROSOFT "
                    + "(Microsoft 365)");
        }
        boolean microsoft = auth == MailAuth.OAUTH2_MICROSOFT;
        String host = microsoft && blank(m.getHost()) ? MicrosoftOAuth.SMTP_HOST : m.getHost();
        if (blank(host)) {
            problems.add(key + "host: missing; give the mail server's host name, or remove the other "
                    + key + (name.equals("mail") ? "* settings to switch e-mail off" : "* settings"));
        } else if (!HOST.matcher(host.trim()).matches()) {
            problems.add(key + "host: not a valid host name or address");
        }
        MailSecurity security = null;
        try {
            security = MailSecurity.valueOf(m.getSecurity() == null ? "" : m.getSecurity().trim()
                    .toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            problems.add(key + "security: must be STARTTLS, TLS or NONE");
        }
        if (microsoft && security == MailSecurity.NONE) {
            problems.add(key + "security: NONE is not allowed with auth OAUTH2_MICROSOFT; the token must travel "
                    + "encrypted (Microsoft 365 uses STARTTLS on port 587)");
        }
        int port = m.getPort() != null ? m.getPort()
                : security == null ? 0 : switch (security) {
                    case STARTTLS -> 587;
                    case TLS -> 465;
                    case NONE -> 25;
                };
        if (m.getPort() != null && (port < 1 || port > 65535)) {
            problems.add(key + "port: must be between 1 and 65535, was " + port);
        }

        String username = null;
        SecretRef password = null;
        MicrosoftOAuth oauth = null;
        String fromAddress = m.getFromAddress();
        if (microsoft) {
            if (m.getUsername() != null) {
                problems.add(key + "username: not used with auth OAUTH2_MICROSOFT; remove it (the app signs in as "
                        + key + "oauth.sender-mailbox)");
            }
            if (m.getPasswordSecret() != null) {
                problems.add(key + "password-secret: not used with auth OAUTH2_MICROSOFT; remove it (the app signs in "
                        + "with " + key + "oauth.credential-secret)");
            }
            oauth = oauth(o, key + "oauth.", problems);
            String mailbox = o.getSenderMailbox();
            if (blank(mailbox)) {
                problems.add(key + "oauth.sender-mailbox: missing; give the mailbox the app sends as, for example "
                        + "notifications@yourcompany.com");
            } else if (!ADDRESS.matcher(mailbox.trim()).matches()) {
                problems.add(key + "oauth.sender-mailbox: not a valid e-mail address");
            } else {
                username = mailbox.trim();
                if (blank(fromAddress)) {
                    fromAddress = username; // Microsoft 365 sends from the mailbox unless told otherwise
                }
            }
        } else {
            if (oauthSet(o)) {
                problems.add(key + "oauth.*: only used with " + key + "auth=OAUTH2_MICROSOFT; remove these settings or "
                        + "set " + key + "auth");
            }
            boolean user = !blank(m.getUsername());
            boolean pw = !blank(m.getPasswordSecret());
            if (m.getUsername() != null && !user) {
                problems.add(key + "username: empty; leave it out for a relay that takes mail without a login");
            }
            if (user && !pw) {
                problems.add(key + "password-secret: missing; a login (" + key + "username) needs the secret "
                        + "reference of its password");
            }
            if (pw && !user) {
                problems.add(key + "username: missing; " + key + "password-secret is set, so the login needs its "
                        + "user name");
            }
            if (pw) {
                password = ref(key + "password-secret", m.getPasswordSecret(), "the mail password", problems);
            }
            username = user ? m.getUsername().trim() : null;
        }
        if (blank(fromAddress) && microsoft) {
            // Already reported as oauth.sender-mailbox missing or wrong; the sender address follows the mailbox.
        } else if (blank(fromAddress)) {
            problems.add(key + "from-address: missing; give the sender address, for example "
                    + "notifications@yourcompany.com");
        } else if (!ADDRESS.matcher(fromAddress.trim()).matches()) {
            problems.add(key + "from-address: not a valid e-mail address");
        }
        if (m.getFromName() != null && (m.getFromName().isBlank()
                || m.getFromName().chars().anyMatch(Character::isISOControl))) {
            problems.add(key + "from-name: must be a non-empty display name without control characters");
        }
        boolean timeouts = positive(name + ".connect-timeout", m.getConnectTimeout(), problems)
                & positive(name + ".read-timeout", m.getReadTimeout(), problems);
        if (problems.size() > before || !timeouts) {
            return Optional.empty();
        }
        MailServer server = new MailServer(host.trim(), port, security, username, password, fromAddress.trim(),
                m.getFromName(), m.getConnectTimeout(), m.getReadTimeout(), oauth);
        return Optional.of(server);
    }

    /** A login over a connection without TLS: allowed (some internal relays need it), but IT should know. */
    private static void clearLogin(String name, MailServer server, boolean throughTunnel, List<String> notes) {
        if (server.security() == MailSecurity.NONE && server.username() != null) {
            String key = PREFIX + "." + name + ".";
            notes.add(key + "security is NONE with a login (" + key + "username): the mail server's login and "
                    + "password travel unencrypted" + (throughTunnel ? ", through the proxy tunnel too" : "")
                    + ". Use STARTTLS or TLS, or a relay that takes mail without a login.");
        }
    }

    /**
     * The Entra app's settings. Values are not repeated in messages: a client secret pasted into the wrong field
     * would otherwise reach the startup log.
     */
    private static MicrosoftOAuth oauth(NotificationsProperties.Oauth o, String key, List<String> problems) {
        int before = problems.size();
        String directory = o.getDirectoryId() == null ? null : o.getDirectoryId().trim();
        if (blank(directory)) {
            problems.add(key + "directory-id: missing; give the Microsoft Entra directory (tenant) ID of your "
                    + "organisation (Entra admin center, Overview)");
        } else if (!MicrosoftOAuth.isDirectoryId(directory)) {
            problems.add(key + "directory-id: not a directory (tenant) ID; it is a GUID such as "
                    + "00000000-0000-0000-0000-000000000000, or your onmicrosoft.com domain");
        }
        String client = o.getClientId() == null ? null : o.getClientId().trim();
        if (blank(client)) {
            problems.add(key + "client-id: missing; give the app registration's application (client) ID");
        } else if (!MicrosoftOAuth.isClientId(client)) {
            problems.add(key + "client-id: not an application (client) ID; it is a GUID such as "
                    + "00000000-0000-0000-0000-000000000000 (never the client secret)");
        }
        MicrosoftOAuth.CredentialType type = null;
        if (blank(o.getCredentialType())) {
            problems.add(key + "credential-type: missing; CERTIFICATE (recommended) or SECRET");
        } else {
            try {
                type = MicrosoftOAuth.CredentialType.valueOf(o.getCredentialType().trim().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException e) {
                problems.add(key + "credential-type: must be CERTIFICATE (recommended) or SECRET");
            }
        }
        SecretRef credential = null;
        if (blank(o.getCredentialSecret())) {
            problems.add(key + "credential-secret: missing; give the secret reference of the app's certificate "
                    + "(with its private key) or client secret");
        } else {
            credential = ref(key + "credential-secret", o.getCredentialSecret(),
                    "the app's certificate or client secret", problems);
        }
        java.net.URI authority = MicrosoftOAuth.GLOBAL;
        if (o.getAuthority() != null) {
            try {
                authority = java.net.URI.create(o.getAuthority().trim());
                if (!"https".equals(authority.getScheme()) || authority.getHost() == null
                        || authority.getRawQuery() != null || authority.getRawUserInfo() != null) {
                    throw new IllegalArgumentException();
                }
            } catch (IllegalArgumentException e) {
                problems.add(key + "authority: must be Microsoft's https sign-in address, for example "
                        + MicrosoftOAuth.GLOBAL + "; leave it out unless you use a national cloud");
            }
        }
        if (problems.size() > before) {
            return null;
        }
        return new MicrosoftOAuth(directory, client, type, credential, authority);
    }

    private static Map<DestinationId, SecretRef> webhooks(String channel, Map<String, String> config,
                                                         List<String> problems) {
        Map<DestinationId, SecretRef> out = new LinkedHashMap<>();
        if (config == null) {
            return out;
        }
        int n = 0;
        for (Map.Entry<String, String> e : config.entrySet()) {
            n++;
            String id = e.getKey();
            if (id == null || !ID.matcher(id).matches()) {
                problems.add(PREFIX + "." + channel + ": destination id number " + n + " is not valid (letters, "
                        + "digits, '.', '_' and '-', at most 128 characters)");
                continue;
            }
            String key = PREFIX + "." + channel + "." + id;
            if (blank(e.getValue())) {
                problems.add(key + ": missing the secret reference of the webhook address");
                continue;
            }
            SecretRef ref = ref(key, e.getValue(), "the webhook address", problems);
            if (ref != null) {
                out.put(DestinationId.of(id), ref);
            }
        }
        return out;
    }

    private static RetryPolicy retry(NotificationsProperties.Retry r, List<String> problems) {
        boolean ok = atLeast("retry.first-delay", r.getFirstDelay(), SECOND, problems)
                & atLeast("retry.max-delay", r.getMaxDelay(), SECOND, problems)
                & positive("retry.give-up-after", r.getGiveUpAfter(), problems);
        if (ok && r.getMaxDelay().compareTo(r.getFirstDelay()) < 0) {
            problems.add(PREFIX + ".retry.max-delay: must not be shorter than retry.first-delay ("
                    + r.getFirstDelay().toSeconds() + "s), was " + r.getMaxDelay().toSeconds() + "s");
            ok = false;
        }
        return ok ? new RetryPolicy(r.getFirstDelay(), r.getMaxDelay(), r.getGiveUpAfter()) : null;
    }

    /** The value is not repeated: someone may have put the secret itself here. */
    private static SecretRef ref(String key, String value, String what, List<String> problems) {
        String v = value.trim();
        try {
            return SecretRef.of(v);
        } catch (IllegalArgumentException e) {
            problems.add(key + ": " + REF_SHAPE + "; give the path of the secret that holds " + what
                    + ", never " + what + " itself" + (v.contains("//") || v.contains("@")
                    ? " (this value looks like an address: store it in the secret store and give its path here)"
                    : ""));
            return null;
        }
    }

    private static boolean positive(String name, Duration d, List<String> problems) {
        if (d == null) {
            problems.add(PREFIX + "." + name + ": missing");
            return false;
        }
        if (d.isNegative() || d.isZero()) {
            problems.add(PREFIX + "." + name + ": must be positive");
            return false;
        }
        return true;
    }

    private static boolean atLeast(String name, Duration d, Duration min, List<String> problems) {
        if (d == null) {
            problems.add(PREFIX + "." + name + ": missing");
            return false;
        }
        if (d.compareTo(min) < 0) {
            problems.add(PREFIX + "." + name + ": must be at least " + min.toSeconds() + "s, was " + d);
            return false;
        }
        return true;
    }

    private static void between(String name, Duration d, Duration min, Duration max, List<String> problems) {
        if (atLeast(name, d, min, problems) && d.compareTo(max) > 0) {
            problems.add(PREFIX + "." + name + ": must be at most " + max.toMinutes() + " minutes, was " + d);
        }
    }

    /** Whether any {@code mail.oauth.*} setting is given. */
    private static boolean oauthSet(NotificationsProperties.Oauth o) {
        return o.getDirectoryId() != null || o.getClientId() != null || o.getCredentialType() != null
                || o.getCredentialSecret() != null || o.getSenderMailbox() != null || o.getAuthority() != null;
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }
}
